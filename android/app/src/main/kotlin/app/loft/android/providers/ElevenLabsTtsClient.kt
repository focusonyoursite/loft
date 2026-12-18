package app.loft.android.providers

import app.loft.android.core.LoftLog
import app.loft.android.core.NetworkGate
import app.loft.android.core.NetworkMode
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

data class TtsAudioResult(
    val audioBytes: ByteArray,
    val mimeType: String,
    val modelUsed: String,
    val fallbackUsed: Boolean,
    val durationMs: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TtsAudioResult) return false
        return audioBytes.contentEquals(other.audioBytes) &&
            mimeType == other.mimeType &&
            modelUsed == other.modelUsed &&
            fallbackUsed == other.fallbackUsed &&
            durationMs == other.durationMs
    }

    override fun hashCode(): Int {
        var result = audioBytes.contentHashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + modelUsed.hashCode()
        result = 31 * result + fallbackUsed.hashCode()
        result = 31 * result + durationMs.hashCode()
        return result
    }
}

/**
 * ElevenLabs TTS client mirroring Loft Desktop's model allowlist and automatic
 * fallback to eleven_flash_v2_5 on HTTP 400/404/422.
 * Strictly gated by NetworkGate with explicit allowElevenLabs opt-in.
 */
class ElevenLabsTtsClient(
    private val transport: ProviderHttpTransport = OkHttpProviderTransport(),
) {
    constructor(httpClient: OkHttpClient) : this(OkHttpProviderTransport(httpClient))

    suspend fun synthesize(
        apiKey: String,
        voiceId: String,
        text: String,
        networkMode: NetworkMode = NetworkMode.GOOGLE_ULTRA,
        model: String = DEFAULT_MODEL,
        outputFormat: String = DEFAULT_OUTPUT_FORMAT,
        allowElevenLabs: Boolean = true,
    ): TtsAudioResult = withContext(Dispatchers.IO) {
        val cleanVoice = voiceId.trim()
        val url = buildSynthesizeUrl(
            voiceId = cleanVoice.ifEmpty { "invalid" },
            outputFormat = outputFormat,
        )
        val decision = NetworkGate.evaluate(url, networkMode, allowElevenLabs = allowElevenLabs)
        if (!decision.allowed) {
            LoftLog.warn(TAG, "Blocked ElevenLabs TTS in ${networkMode.name}: ${decision.reason}")
            throw SecurityException("NetworkGate blocked ElevenLabs TTS: ${decision.reason}")
        }

        val cleanKey = apiKey.trim()
        require(cleanKey.isNotEmpty()) { "Add your ElevenLabs API key first." }
        require(VOICE_ID_REGEX.matches(cleanVoice)) { "Choose a valid ElevenLabs voice first." }
        require(model in ALLOWED_MODELS) { "Unsupported ElevenLabs model: $model" }

        val cleanText = cleanForSpeech(text)
        require(cleanText.isNotEmpty()) { "Nothing to speak." }

        val acceptMime = mimeTypeForFormat(outputFormat)
        val startedAt = System.currentTimeMillis()

        fun postSpeech(modelId: String): HttpExchangeResponse {
            val payload = buildSynthesizePayload(cleanText, modelId)
            return transport.execute(
                HttpExchangeRequest(
                    method = "POST",
                    url = url,
                    headers = mapOf(
                        "xi-api-key" to cleanKey,
                        "Content-Type" to "application/json",
                        "Accept" to acceptMime,
                    ),
                    body = payload,
                ),
            )
        }

        var activeModel = model
        var fallbackUsed = false
        var response = postSpeech(activeModel)

        if (!response.isSuccessful && shouldFallback(response.code, activeModel)) {
            LoftLog.warn(
                TAG,
                "ElevenLabs model=$activeModel failed (HTTP ${response.code}); falling back to $FALLBACK_MODEL",
            )
            activeModel = FALLBACK_MODEL
            fallbackUsed = true
            response = postSpeech(activeModel)
        }

        if (!response.isSuccessful) {
            LoftLog.warn(TAG, "ElevenLabs synthesis failed (HTTP ${response.code})")
            throw mapHttpError(response.code, "ElevenLabs could not generate speech.")
        }

        if (response.bodyBytes.isEmpty()) {
            throw IOException("ElevenLabs returned empty audio.")
        }

        TtsAudioResult(
            audioBytes = response.bodyBytes,
            mimeType = acceptMime,
            modelUsed = activeModel,
            fallbackUsed = fallbackUsed,
            durationMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L),
        )
    }

    companion object {
        private const val TAG = "elevenlabs-tts"

        const val ELEVENLABS_BASE = "https://api.elevenlabs.io/v1"
        const val DEFAULT_MODEL = "eleven_v4_turbo"
        const val FALLBACK_MODEL = "eleven_flash_v2_5"
        const val DEFAULT_OUTPUT_FORMAT = "pcm_24000"
        const val DEFAULT_OPTIMIZE_STREAMING_LATENCY = 3
        const val MAX_SPEECH_CHARS = 1500

        val ALLOWED_MODELS: Set<String> = setOf(
            "eleven_v4_turbo",
            "eleven_v4",
            "eleven_flash_v2_5",
            "eleven_multilingual_v2",
        )

        val FALLBACK_HTTP_STATUSES: Set<Int> = setOf(400, 404, 422)

        private val VOICE_ID_REGEX = Regex("^[a-zA-Z0-9_-]{8,64}$")
        private val MARKDOWN_LINK_REGEX = Regex("""\[([^\]]+)]\(https?://[^\s)]+\)""")
        private val URL_REGEX = Regex("""https?://\S+""")
        private val LIST_PREFIX_REGEX = Regex("""(?m)^\s*[-*+>#]+\s+""")
        private val MARKDOWN_CHARS_REGEX = Regex("""[`*_~]+""")
        private val WHITESPACE_REGEX = Regex("""\s+""")

        private val TRIVIAL_STATUSES: Set<String> = setOf(
            "done",
            "klaar",
            "listening…",
            "listening...",
            "listening",
            "luisteren…",
            "luisteren...",
            "luisteren",
            "marked",
            "working",
            "thinking",
            "thinking…",
            "paused",
            "gepauzeerd",
        )

        fun shouldFallback(httpStatus: Int, currentModel: String): Boolean {
            return httpStatus in FALLBACK_HTTP_STATUSES && currentModel != FALLBACK_MODEL
        }

        fun buildSynthesizeUrl(
            voiceId: String,
            outputFormat: String = DEFAULT_OUTPUT_FORMAT,
            optimizeStreamingLatency: Int = DEFAULT_OPTIMIZE_STREAMING_LATENCY,
        ): String {
            val encodedVoice = URLEncoder.encode(voiceId, StandardCharsets.UTF_8.name())
            val encodedFormat = URLEncoder.encode(outputFormat, StandardCharsets.UTF_8.name())
            val latencyParam = optimizeStreamingLatency.coerceIn(0, 4)
            return "$ELEVENLABS_BASE/text-to-speech/$encodedVoice?output_format=$encodedFormat&optimize_streaming_latency=$latencyParam"
        }

        fun buildSynthesizePayload(text: String, modelId: String): String {
            return ProviderJson.stringify(
                linkedMapOf(
                    "text" to text,
                    "model_id" to modelId,
                ),
            )
        }

        fun cleanForSpeech(text: String): String {
            val cleaned = text
                .replace(MARKDOWN_LINK_REGEX, "$1")
                .replace(URL_REGEX, "")
                .replace(LIST_PREFIX_REGEX, "")
                .replace(MARKDOWN_CHARS_REGEX, "")
                .replace(WHITESPACE_REGEX, " ")
                .trim()
            if (cleaned.isEmpty()) return ""
            return if (cleaned.length > MAX_SPEECH_CHARS) {
                cleaned.substring(0, MAX_SPEECH_CHARS).trim()
            } else {
                cleaned
            }
        }

        fun shouldSpeak(text: String): Boolean {
            val clean = cleanForSpeech(text)
            if (clean.isEmpty()) return false
            val lower = clean.lowercase()
            if (lower in TRIVIAL_STATUSES) return false
            if (lower.startsWith("paused · ") || lower.startsWith("gepauzeerd")) return false
            if (lower.startsWith("marked · ")) return false
            return true
        }

        private fun mimeTypeForFormat(outputFormat: String): String {
            return if (outputFormat.startsWith("mp3")) "audio/mpeg" else "application/octet-stream"
        }

        private fun mapHttpError(status: Int, fallback: String): IOException = when (status) {
            401, 403 -> IOException("ElevenLabs did not accept this key (HTTP $status).")
            429 -> IOException("ElevenLabs rate limit reached (HTTP 429). Try again shortly.")
            else -> IOException("$fallback (HTTP $status)")
        }
    }
}
