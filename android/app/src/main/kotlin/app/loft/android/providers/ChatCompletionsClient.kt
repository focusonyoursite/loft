package app.loft.android.providers

import app.loft.android.core.LoftLog
import app.loft.android.core.NetworkGate
import app.loft.android.core.NetworkMode
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class ChatMessage(
    val role: String,
    val content: String,
    val imageJpeg: ByteArray? = null,
    val imageBase64Jpeg: String? = null,
    val audioBase64Wav: String? = null,
)

data class ChatRequest(
    val profile: ProviderProfile = ProfileCatalog.default,
    val messages: List<ChatMessage>,
    val apiKey: String = "",
    val networkMode: NetworkMode = profile.networkMode,
    val modelOverride: String? = null,
    val customBaseUrl: String? = null,
    val preferDeepModel: Boolean = false,
    val temperature: Double = 0.2,
    val maxTokens: Int = 1024,
    val reasoningEffort: String? = null,
)

data class ChatResponse(
    val content: String,
    val model: String,
    val endpoint: String,
    val totalTokens: Int? = null,
    val finishReason: String? = null,
)

data class HttpExchangeRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: String? = null,
)

data class HttpExchangeResponse(
    val code: Int,
    val bodyBytes: ByteArray,
) {
    val isSuccessful: Boolean get() = code in 200..299
    fun bodyText(): String = String(bodyBytes, Charsets.UTF_8)
}

fun interface ProviderHttpTransport {
    fun execute(request: HttpExchangeRequest): HttpExchangeResponse
}

internal class OkHttpProviderTransport(
    private val client: OkHttpClient = LoftHttpClient.shared,
) : ProviderHttpTransport {
    override fun execute(request: HttpExchangeRequest): HttpExchangeResponse {
        val builder = Request.Builder().url(request.url)
        for ((k, v) in request.headers) {
            builder.header(k, v)
        }
        val method = request.method.uppercase()
        if (method == "GET" || method == "HEAD") {
            builder.method(method, null)
        } else {
            val contentType = request.headers["Content-Type"] ?: "application/json; charset=utf-8"
            val body = (request.body ?: "").toRequestBody(contentType.toMediaType())
            builder.method(method, body)
        }
        client.newCall(builder.build()).execute().use { response ->
            val bytes = response.body?.bytes() ?: ByteArray(0)
            return HttpExchangeResponse(response.code, bytes)
        }
    }
}

/**
 * Multi-provider OpenAI-compatible Chat Completions client supporting Google AI,
 * OpenAI, OpenRouter, DeepSeek, local loopback, and private LAN Ollama endpoints.
 */
class ChatCompletionsClient(
    private val transport: ProviderHttpTransport = OkHttpProviderTransport(),
) {
    constructor(httpClient: OkHttpClient) : this(OkHttpProviderTransport(httpClient))

    /**
     * Verifies a Google AI Studio / Gemini BYOK API key using the x-goog-api-key header.
     * Never includes the API key in URLs or logs.
     */
    suspend fun verifyGoogleKey(
        apiKey: String,
        networkMode: NetworkMode = NetworkMode.GOOGLE_ULTRA,
    ): Result<String> = withContext(Dispatchers.IO) {
        val decision = NetworkGate.evaluate(GOOGLE_MODELS_VERIFY_URL, networkMode)
        if (!decision.allowed) {
            LoftLog.warn(TAG, "Blocked Google key verification in ${networkMode.name}: ${decision.reason}")
            return@withContext Result.failure(
                SecurityException("NetworkGate blocked Google key verification: ${decision.reason}"),
            )
        }

        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("API-sleutel mag niet leeg zijn."))
        }

        val startedAt = System.currentTimeMillis()
        LoftLog.debug(TAG, "Verifying Google API key (mode=${networkMode.name})")
        try {
            val response = transport.execute(
                HttpExchangeRequest(
                    method = "GET",
                    url = GOOGLE_MODELS_VERIFY_URL,
                    headers = mapOf(
                        "x-goog-api-key" to cleanKey,
                        "Accept" to "application/json",
                    ),
                ),
            )
            val elapsedMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
            LoftLog.trace(TAG, "Google key verify response code=${response.code} bytes=${response.bodyBytes.size} ms=$elapsedMs")
            when {
                response.isSuccessful -> {
                    LoftLog.info(TAG, "Google API key verified successfully (${elapsedMs}ms)")
                    Result.success("Google AI-sleutel geverifieerd")
                }
                response.code == 400 || response.code == 401 || response.code == 403 -> {
                    LoftLog.warn(TAG, "Google API key rejected (HTTP ${response.code}, ${elapsedMs}ms)")
                    Result.failure(IllegalStateException("Google AI heeft deze sleutel geweigerd (HTTP ${response.code})."))
                }
                response.code == 429 -> {
                    LoftLog.warn(TAG, "Google API rate limited during verification (HTTP 429, ${elapsedMs}ms)")
                    Result.failure(IllegalStateException("Google AI rate limit bereikt (HTTP 429)."))
                }
                else -> {
                    LoftLog.warn(TAG, "Google API verification failed (HTTP ${response.code}, ${elapsedMs}ms)")
                    Result.failure(IllegalStateException("Verificatie mislukt (HTTP ${response.code})."))
                }
            }
        } catch (t: Throwable) {
            val elapsedMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
            val safe = LoftLog.sanitize(t.message ?: t.javaClass.simpleName)
            LoftLog.error(TAG, "Google API verification error (${elapsedMs}ms): $safe")
            Result.failure(IOException(safe, t))
        }
    }

    /**
     * Executes a chat completion request strictly gated by NetworkGate.
     * Throws SecurityException if the resolved endpoint is not permitted in request.networkMode.
     */
    suspend fun complete(request: ChatRequest): ChatResponse = withContext(Dispatchers.IO) {
        val endpoint = resolveEndpoint(request.profile, request.customBaseUrl)
        val decision = NetworkGate.evaluate(endpoint, request.networkMode)
        if (!decision.allowed) {
            LoftLog.warn(TAG, "Blocked chat completion in ${request.networkMode.name}: ${decision.reason}")
            throw SecurityException("NetworkGate blocked chat completion: ${decision.reason}")
        }

        val cleanKey = request.apiKey.trim()
        if (request.profile.requiresApiKey && cleanKey.isEmpty()) {
            throw IllegalArgumentException("API key is required for profile ${request.profile.id}.")
        }
        require(request.messages.isNotEmpty()) { "Chat request must include at least one message." }

        val activeModel = request.modelOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: ProfileCatalog.selectModel(request.profile, request.preferDeepModel)
        val payload = buildChatPayload(
            model = activeModel,
            messages = request.messages,
            temperature = request.temperature,
            maxTokens = request.maxTokens,
            reasoningEffort = request.reasoningEffort,
        )

        val headers = LinkedHashMap<String, String>()
        headers["Content-Type"] = "application/json"
        headers["Accept"] = "application/json"
        if (cleanKey.isNotEmpty()) {
            headers["Authorization"] = "Bearer $cleanKey"
        }
        if (request.profile.provider == ProviderKind.OPENROUTER) {
            headers["X-Title"] = "Loft"
        }

        val hasImage = request.messages.any {
            !it.imageBase64Jpeg.isNullOrBlank() || (it.imageJpeg != null && it.imageJpeg.isNotEmpty())
        }
        val hasAudio = request.messages.any { !it.audioBase64Wav.isNullOrBlank() }
        val startedAt = System.currentTimeMillis()
        LoftLog.info(TAG, "Sending chat completion for profile=${request.profile.id} model=$activeModel")
        LoftLog.debug(
            TAG,
            "Chat request mode=${request.networkMode.name} messages=${request.messages.size} hasImage=$hasImage hasAudio=$hasAudio maxTokens=${request.maxTokens}",
        )
        LoftLog.trace(TAG, "Chat endpoint=$endpoint payloadChars=${payload.length} temperature=${request.temperature}")
        val response = transport.execute(
            HttpExchangeRequest(
                method = "POST",
                url = endpoint,
                headers = headers,
                body = payload,
            ),
        )
        val elapsedMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
        if (!response.isSuccessful) {
            LoftLog.warn(TAG, "Chat completion failed for ${request.profile.id} (HTTP ${response.code}, ${elapsedMs}ms)")
            throw mapHttpError(request.profile.name, response.code)
        }

        val parsed = parseChatResponse(response.bodyText(), activeModel, endpoint)
        LoftLog.debug(
            TAG,
            "Chat response model=${parsed.model} ms=$elapsedMs tokens=${parsed.totalTokens ?: -1} chars=${parsed.content.length} finishReason=${parsed.finishReason ?: "unknown"}",
        )
        LoftLog.trace(TAG, "Chat response preview=${parsed.content.take(200)}")
        parsed
    }

    companion object {
        private const val TAG = "chat-client"

        const val GOOGLE_OPENAI_ENDPOINT = ProfileCatalog.GOOGLE_OPENAI_ENDPOINT
        const val GOOGLE_MODELS_VERIFY_URL = ProfileCatalog.GOOGLE_MODELS_VERIFY_URL
        const val OPENAI_ENDPOINT = ProfileCatalog.OPENAI_ENDPOINT
        const val OPENROUTER_ENDPOINT = ProfileCatalog.OPENROUTER_ENDPOINT
        const val DEEPSEEK_ENDPOINT = ProfileCatalog.DEEPSEEK_ENDPOINT
        const val LOCAL_OLLAMA_ENDPOINT = ProfileCatalog.LOCAL_OLLAMA_ENDPOINT

        fun resolveEndpoint(profile: ProviderProfile, customBaseUrl: String? = null): String {
            return resolveEndpoint(profile.provider, customBaseUrl, profile.defaultEndpoint)
        }

        fun resolveEndpoint(
            provider: ProviderKind,
            customBaseUrl: String? = null,
            fallbackEndpoint: String? = null,
        ): String {
            val trimmedCustom = customBaseUrl?.trim().orEmpty()
            return when (provider) {
                ProviderKind.GOOGLE, ProviderKind.GEMINI_LIVE -> GOOGLE_OPENAI_ENDPOINT
                ProviderKind.OPENAI -> OPENAI_ENDPOINT
                ProviderKind.OPENROUTER -> OPENROUTER_ENDPOINT
                ProviderKind.DEEPSEEK -> DEEPSEEK_ENDPOINT
                ProviderKind.LOCAL -> {
                    if (trimmedCustom.isNotEmpty()) normalizeOpenAiCompatibleUrl(trimmedCustom)
                    else fallbackEndpoint ?: LOCAL_OLLAMA_ENDPOINT
                }
                ProviderKind.LAN -> {
                    if (trimmedCustom.isNotEmpty()) normalizeOpenAiCompatibleUrl(trimmedCustom)
                    else fallbackEndpoint ?: ProfileCatalog.LAN_DEFAULT_ENDPOINT
                }
            }
        }

        /**
         * Normalizes a LAN/Ollama host or base URL (e.g. "http://192.168.1.42:11434" or
         * "192.168.1.42:11434") into a full OpenAI-compatible chat/completions URL.
         */
        fun normalizeOpenAiCompatibleUrl(rawBase: String): String {
            val clean = rawBase.trim().trimEnd('/')
            if (clean.isEmpty()) return LOCAL_OLLAMA_ENDPOINT
            val withScheme = if ("://" in clean) clean else "http://$clean"
            return when {
                withScheme.endsWith("/chat/completions") -> withScheme
                withScheme.endsWith("/v1") -> "$withScheme/chat/completions"
                else -> "$withScheme/v1/chat/completions"
            }
        }

        fun buildChatPayload(
            model: String,
            messages: List<ChatMessage>,
            temperature: Double = 0.2,
            maxTokens: Int = 1024,
            reasoningEffort: String? = null,
        ): String {
            val encodedMessages = messages.map { msg ->
                val base64Jpeg = msg.imageBase64Jpeg?.trim()?.takeIf { it.isNotEmpty() }
                    ?: msg.imageJpeg?.takeIf { it.isNotEmpty() }?.let { Base64.getEncoder().encodeToString(it) }
                val base64Wav = msg.audioBase64Wav
                    ?.trim()
                    ?.removePrefix("data:audio/wav;base64,")
                    ?.takeIf { it.isNotEmpty() }
                if (base64Jpeg != null || base64Wav != null) {
                    val parts = ArrayList<Map<String, Any?>>()
                    parts.add(linkedMapOf("type" to "text", "text" to msg.content))
                    if (base64Jpeg != null) {
                        val dataUrl = if (base64Jpeg.startsWith("data:image/")) {
                            base64Jpeg
                        } else {
                            "data:image/jpeg;base64,$base64Jpeg"
                        }
                        parts.add(
                            linkedMapOf(
                                "type" to "image_url",
                                "image_url" to linkedMapOf("url" to dataUrl),
                            ),
                        )
                    }
                    if (base64Wav != null) {
                        parts.add(
                            linkedMapOf(
                                "type" to "input_audio",
                                "input_audio" to linkedMapOf(
                                    "data" to base64Wav,
                                    "format" to "wav",
                                ),
                            ),
                        )
                    }
                    linkedMapOf<String, Any?>(
                        "role" to msg.role,
                        "content" to parts,
                    )
                } else {
                    linkedMapOf<String, Any?>(
                        "role" to msg.role,
                        "content" to msg.content,
                    )
                }
            }

            val body = linkedMapOf<String, Any?>(
                "model" to model,
                "messages" to encodedMessages,
                "temperature" to temperature,
                "max_tokens" to maxTokens,
            )
            if (!reasoningEffort.isNullOrBlank()) {
                body["reasoning_effort"] = reasoningEffort.trim()
            }
            return ProviderJson.stringify(body)
        }

        fun parseChatResponse(jsonText: String, fallbackModel: String, endpoint: String): ChatResponse {
            val root = ProviderJson.parseObject(jsonText)
                ?: throw IOException("Provider returned invalid JSON response.")
            val choices = ProviderJson.asList(root["choices"]).orEmpty()
            val firstChoice = ProviderJson.asObject(choices.firstOrNull())
            val message = ProviderJson.asObject(firstChoice?.get("message"))
            val rawContent = message?.get("content")
            val content = when (rawContent) {
                is String -> rawContent
                is List<*> -> rawContent.mapNotNull { part ->
                    ProviderJson.asString(ProviderJson.asObject(part)?.get("text"))
                }.joinToString("\n")
                else -> ""
            }.trim()

            val responseModel = ProviderJson.asString(root["model"]).orEmpty().ifEmpty { fallbackModel }
            val usage = ProviderJson.asObject(root["usage"])
            val totalTokens = ProviderJson.asInt(usage?.get("total_tokens"))
            val finishReason = ProviderJson.asString(firstChoice?.get("finish_reason"))
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            return ChatResponse(
                content = content,
                model = responseModel,
                endpoint = endpoint,
                totalTokens = totalTokens,
                finishReason = finishReason,
            )
        }

        private fun mapHttpError(providerName: String, code: Int): IOException = when (code) {
            401, 403 -> IOException("$providerName rejected this API key (HTTP $code).")
            429 -> IOException("$providerName rate limit reached (HTTP 429). Try again shortly.")
            else -> IOException("$providerName request failed (HTTP $code).")
        }
    }
}
