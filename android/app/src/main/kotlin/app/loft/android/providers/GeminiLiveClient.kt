package app.loft.android.providers

import app.loft.android.core.GlobalNavAction
import app.loft.android.core.LoftLog
import app.loft.android.core.LoftStep
import app.loft.android.core.NetworkGate
import app.loft.android.core.NetworkMode
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * Direct OkHttp WebSocket client for Gemini 4 Live bidirectional audio and 1 fps screen sessions.
 * Strictly enforces NetworkGate before opening any socket and never logs API credentials.
 */
class GeminiLiveClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {
    interface Listener {
        fun onConnected() {}
        fun onSetupComplete() {}
        fun onInputTranscript(text: String) {}
        fun onOutputTranscript(text: String) {}
        fun onAudioPcm24k(pcmBytes: ByteArray) {}
        fun onToolCall(callId: String, name: String, steps: List<LoftStep>) {}
        fun onToolCallCancelled(callIds: List<String>) {}
        fun onInterrupted() {}
        fun onTurnComplete() {}
        fun onSessionResumption(handle: String) {}
        fun onGoAway() {}
        fun onError(message: String, cause: Throwable? = null) {}
        fun onClosed(code: Int, reason: String) {}
    }

    private val lock = Any()
    private val mutedFlag = AtomicBoolean(false)
    private val sessionGeneration = AtomicLong(0L)

    @Volatile
    private var activeSocket: WebSocket? = null

    val isMuted: Boolean
        get() = mutedFlag.get()

    fun isConnected(): Boolean = activeSocket != null

    /**
     * Latches or clears the privacy hard-mute guard. When muted, immediately closes and cancels
     * any active Gemini Live WebSocket and suppresses all listener callbacks.
     */
    fun setMuted(muted: Boolean) {
        if (muted) {
            hardMute()
        } else {
            val wasMuted = mutedFlag.getAndSet(false)
            if (wasMuted) {
                LoftLog.debug(TAG, "GeminiLiveClient unmuted")
            }
        }
    }

    /**
     * Idempotent hard-mute safe from any thread: latches mute, invalidates session callbacks,
     * and closes + cancels any active WebSocket immediately.
     */
    fun hardMute(reason: String = "Privacy-pauze") {
        mutedFlag.set(true)
        stopAll(reason)
        LoftLog.debug(TAG, "GeminiLiveClient hard-muted: ${LoftLog.sanitize(reason)}")
    }

    /**
     * Closes and cancels any active WebSocket and invalidates pending callbacks without latching mute.
     */
    fun stopAll(reason: String = "Stopped") {
        sessionGeneration.incrementAndGet()
        synchronized(lock) {
            val socket = activeSocket
            activeSocket = null
            if (socket != null) {
                try {
                    socket.close(NORMAL_CLOSURE_CODE, reason)
                } catch (_: Throwable) {
                    // Ignore close errors during teardown.
                }
                try {
                    socket.cancel()
                } catch (_: Throwable) {
                    // Ignore cancel errors during teardown.
                }
            }
        }
    }

    /**
     * Opens a Gemini Live WebSocket session after verifying mute guard and NetworkGate approval.
     * Throws SecurityException if the active NetworkMode blocks Google endpoints.
     */
    fun connect(
        apiKey: String,
        model: String = DEFAULT_MODEL,
        networkMode: NetworkMode = NetworkMode.GOOGLE_ULTRA,
        listener: Listener,
        systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
        resumptionHandle: String? = null,
        personaDirective: String = "",
    ) {
        if (mutedFlag.get()) {
            LoftLog.debug(TAG, "GeminiLiveClient.connect rejected: muted")
            return
        }
        val cleanKey = apiKey.trim()
        val url = if (cleanKey.isNotEmpty()) buildWebSocketUrl(cleanKey) else GOOGLE_LIVE_WS_BASE
        val decision = NetworkGate.evaluate(url, networkMode)
        if (!decision.allowed) {
            LoftLog.warn(TAG, "Blocked Gemini Live WebSocket in ${networkMode.name}: ${decision.reason}")
            throw SecurityException("NetworkGate blocked Gemini Live WebSocket: ${decision.reason}")
        }
        require(cleanKey.isNotEmpty()) { "Google API key cannot be empty." }

        val normalizedModel = normalizeModelName(model)
        val effectivePrompt = if (personaDirective.isBlank()) {
            systemPrompt
        } else {
            "$systemPrompt\n\n$personaDirective"
        }
        val setupPayload = buildSetupPayload(normalizedModel, effectivePrompt, resumptionHandle)

        synchronized(lock) {
            if (mutedFlag.get()) {
                LoftLog.debug(TAG, "GeminiLiveClient.connect aborted under lock: muted")
                return
            }
            val gen = sessionGeneration.incrementAndGet()
            activeSocket?.close(NORMAL_CLOSURE_CODE, "Reconnecting")
            activeSocket = null

            LoftLog.info(TAG, "Opening Gemini Live session for model=$normalizedModel (${networkMode.name})")
            val request = Request.Builder()
                .url(url)
                .build()

            activeSocket = httpClient.newWebSocket(
                request,
                object : WebSocketListener() {
                    private fun isStale(): Boolean = mutedFlag.get() || sessionGeneration.get() != gen

                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        if (isStale()) {
                            try {
                                webSocket.cancel()
                            } catch (_: Throwable) {
                                // Ignore cancel errors on stale socket.
                            }
                            return
                        }
                        LoftLog.info(TAG, "Gemini Live socket open (HTTP ${response.code})")
                        listener.onConnected()
                        webSocket.send(setupPayload)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (isStale()) return
                        handleServerFrame(text, listener)
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        if (isStale()) return
                        handleServerFrame(bytes.utf8(), listener)
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        synchronized(lock) {
                            if (activeSocket === webSocket) {
                                activeSocket = null
                            }
                        }
                        if (isStale()) return
                        val safeReason = LoftLog.sanitize(reason)
                        LoftLog.info(TAG, "Gemini Live socket closed ($code): $safeReason")
                        listener.onClosed(code, safeReason)
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        synchronized(lock) {
                            if (activeSocket === webSocket) {
                                activeSocket = null
                            }
                        }
                        if (isStale()) return
                        val safeMessage = LoftLog.sanitize(
                            t.message ?: response?.message ?: t.javaClass.simpleName,
                        )
                        LoftLog.error(TAG, "Gemini Live socket failure: $safeMessage")
                        listener.onError(safeMessage, t)
                    }
                },
            )
        }
    }

    fun sendAudioChunkPcm16(bytes: ByteArray): Boolean {
        if (mutedFlag.get() || bytes.isEmpty()) return false
        val socket = activeSocket ?: return false
        return socket.send(buildAudioPayload(bytes))
    }

    fun sendScreenFrameJpeg(bytes: ByteArray): Boolean {
        if (mutedFlag.get() || bytes.isEmpty()) return false
        val socket = activeSocket ?: return false
        return socket.send(buildScreenFramePayload(bytes))
    }

    fun sendTextTurn(text: String, jpegBytes: ByteArray? = null): Boolean {
        if (mutedFlag.get()) return false
        val clean = text.trim()
        if (clean.isEmpty()) return false
        val socket = activeSocket ?: return false
        return socket.send(buildTextTurnPayload(clean, jpegBytes))
    }

    fun sendToolResponse(
        callId: String,
        output: String,
        name: String = TOOL_NAME,
        jpegBytes: ByteArray? = null,
        silent: Boolean = false,
    ): Boolean {
        if (mutedFlag.get()) return false
        val socket = activeSocket ?: return false
        return socket.send(buildToolResponsePayload(callId, output, name, jpegBytes, silent))
    }

    fun close(reason: String = "Client closed") {
        sessionGeneration.incrementAndGet()
        synchronized(lock) {
            val socket = activeSocket
            activeSocket = null
            socket?.close(NORMAL_CLOSURE_CODE, reason)
        }
    }

    companion object {
        private const val TAG = "gemini-live"
        private const val NORMAL_CLOSURE_CODE = 1000

        const val DEFAULT_MODEL = "gemini-4-live"
        const val TOOL_NAME = "device_control"
        const val GOOGLE_LIVE_WS_BASE =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

        const val DEFAULT_SYSTEM_PROMPT =
            "You are Loft on Android. You receive a live screen view and voice or text commands. " +
                "Never act on a screen change alone. Call device_control immediately without narration. " +
                "Wait for its result and the updated screen before the next batch. " +
                "Reply with one concise sentence after success."

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()

        fun buildWebSocketUrl(apiKey: String): String {
            val encodedKey = URLEncoder.encode(apiKey.trim(), StandardCharsets.UTF_8.name())
            return "$GOOGLE_LIVE_WS_BASE?key=$encodedKey"
        }

        fun normalizeModelName(model: String): String {
            val trimmed = model.trim().ifEmpty { DEFAULT_MODEL }
            return trimmed.removePrefix("models/")
        }

        /**
         * Builds the initial Gemini Live BidiGenerateContent setup payload using pure Kotlin JSON.
         */
        fun buildSetupPayload(
            model: String,
            systemPrompt: String,
            resumptionHandle: String? = null,
        ): String {
            val modelPath = "models/${normalizeModelName(model)}"
            val stepProperties = linkedMapOf<String, Any?>(
                "action" to linkedMapOf(
                    "type" to "string",
                    "enum" to listOf(
                        "tap",
                        "double_tap",
                        "long_press",
                        "swipe",
                        "type_text",
                        "click_node",
                        "global_nav",
                        "open_app",
                        "wait",
                    ),
                ),
                "x" to linkedMapOf("type" to "integer"),
                "y" to linkedMapOf("type" to "integer"),
                "x1" to linkedMapOf("type" to "integer"),
                "y1" to linkedMapOf("type" to "integer"),
                "x2" to linkedMapOf("type" to "integer"),
                "y2" to linkedMapOf("type" to "integer"),
                "durationMs" to linkedMapOf("type" to "integer"),
                "text" to linkedMapOf("type" to "string"),
                "nodeId" to linkedMapOf("type" to "string"),
                "label" to linkedMapOf("type" to "string"),
                "nav" to linkedMapOf(
                    "type" to "string",
                    "enum" to listOf("BACK", "HOME", "RECENTS", "NOTIFICATIONS"),
                ),
                "query" to linkedMapOf("type" to "string"),
            )

            val parametersSchema = linkedMapOf<String, Any?>(
                "type" to "object",
                "properties" to linkedMapOf(
                    "steps" to linkedMapOf(
                        "type" to "array",
                        "items" to linkedMapOf(
                            "type" to "object",
                            "properties" to stepProperties,
                            "required" to listOf("action"),
                        ),
                    ),
                ),
                "required" to listOf("steps"),
            )

            val sessionResumption = if (!resumptionHandle.isNullOrBlank()) {
                linkedMapOf<String, Any?>("handle" to resumptionHandle)
            } else {
                emptyMap<String, Any?>()
            }

            val setup = linkedMapOf<String, Any?>(
                "model" to modelPath,
                "generationConfig" to linkedMapOf(
                    "responseModalities" to listOf("AUDIO"),
                ),
                "systemInstruction" to linkedMapOf(
                    "parts" to listOf(linkedMapOf("text" to systemPrompt)),
                ),
                "inputAudioTranscription" to emptyMap<String, Any?>(),
                "outputAudioTranscription" to emptyMap<String, Any?>(),
                "realtimeInputConfig" to linkedMapOf(
                    "automaticActivityDetection" to linkedMapOf(
                        "silenceDurationMs" to 420,
                    ),
                ),
                "contextWindowCompression" to linkedMapOf(
                    "slidingWindow" to emptyMap<String, Any?>(),
                ),
                "sessionResumption" to sessionResumption,
                "tools" to listOf(
                    linkedMapOf(
                        "functionDeclarations" to listOf(
                            linkedMapOf(
                                "name" to TOOL_NAME,
                                "description" to "Execute validated Android UI actions in sequence.",
                                "parametersJsonSchema" to parametersSchema,
                                "behavior" to "NON_BLOCKING",
                            ),
                        ),
                    ),
                ),
            )

            return ProviderJson.stringify(linkedMapOf("setup" to setup))
        }

        fun buildAudioPayload(pcm16Bytes: ByteArray): String {
            val encoded = Base64.getEncoder().encodeToString(pcm16Bytes)
            return ProviderJson.stringify(
                linkedMapOf(
                    "realtimeInput" to linkedMapOf(
                        "audio" to linkedMapOf(
                            "mimeType" to "audio/pcm;rate=16000",
                            "data" to encoded,
                        ),
                    ),
                ),
            )
        }

        fun buildScreenFramePayload(jpegBytes: ByteArray): String {
            val encoded = Base64.getEncoder().encodeToString(jpegBytes)
            return ProviderJson.stringify(
                linkedMapOf(
                    "realtimeInput" to linkedMapOf(
                        "video" to linkedMapOf(
                            "mimeType" to "image/jpeg",
                            "data" to encoded,
                        ),
                    ),
                ),
            )
        }

        fun buildTextTurnPayload(text: String, jpegBytes: ByteArray? = null): String {
            val parts = ArrayList<Map<String, Any?>>()
            if (jpegBytes != null && jpegBytes.isNotEmpty()) {
                parts.add(
                    linkedMapOf(
                        "inlineData" to linkedMapOf(
                            "mimeType" to "image/jpeg",
                            "data" to Base64.getEncoder().encodeToString(jpegBytes),
                        ),
                    ),
                )
            }
            parts.add(linkedMapOf("text" to text))
            return ProviderJson.stringify(
                linkedMapOf(
                    "clientContent" to linkedMapOf(
                        "turns" to listOf(
                            linkedMapOf(
                                "role" to "user",
                                "parts" to parts,
                            ),
                        ),
                        "turnComplete" to true,
                    ),
                ),
            )
        }

        fun buildToolResponsePayload(
            callId: String,
            output: String,
            name: String = TOOL_NAME,
            jpegBytes: ByteArray? = null,
            silent: Boolean = false,
        ): String {
            val responseEntry = linkedMapOf<String, Any?>(
                "id" to callId,
                "name" to name,
                "response" to linkedMapOf("output" to output),
            )
            if (silent) {
                responseEntry["scheduling"] = "SILENT"
            } else if (jpegBytes != null && jpegBytes.isNotEmpty()) {
                responseEntry["parts"] = listOf(
                    linkedMapOf(
                        "inlineData" to linkedMapOf(
                            "mimeType" to "image/jpeg",
                            "data" to Base64.getEncoder().encodeToString(jpegBytes),
                        ),
                    ),
                )
            }
            return ProviderJson.stringify(
                linkedMapOf(
                    "toolResponse" to linkedMapOf(
                        "functionResponses" to listOf(responseEntry),
                    ),
                ),
            )
        }

        /**
         * Parses LoftStep actions from a Gemini Live toolCall payload, a tool args object,
         * or a raw JSON steps array. Pure Kotlin implementation safe for local JVM tests.
         */
        fun parseToolSteps(jsonText: String): List<LoftStep> {
            val parsed = ProviderJson.parse(jsonText) ?: return emptyList()
            return extractStepsFromNode(parsed)
        }

        internal fun handleServerFrame(jsonText: String, listener: Listener) {
            val root = ProviderJson.parseObject(jsonText) ?: return

            if (root.containsKey("setupComplete")) {
                listener.onSetupComplete()
            }

            ProviderJson.asObject(root["sessionResumptionUpdate"])?.let { update ->
                val handle = ProviderJson.asString(update["newHandle"])
                if (!handle.isNullOrBlank()) {
                    listener.onSessionResumption(handle)
                }
            }

            if (root.containsKey("goAway")) {
                listener.onGoAway()
            }

            ProviderJson.asObject(root["error"])?.let { errorObj ->
                val message = ProviderJson.asString(errorObj["message"]) ?: "Gemini Live error"
                listener.onError(LoftLog.sanitize(message))
            }

            ProviderJson.asObject(root["toolCallCancellation"])?.let { cancel ->
                val ids = ProviderJson.asList(cancel["ids"])
                    ?.mapNotNull { ProviderJson.asString(it) }
                    .orEmpty()
                if (ids.isNotEmpty()) {
                    listener.onToolCallCancelled(ids)
                }
            }

            ProviderJson.asObject(root["toolCall"])?.let { toolCall ->
                val calls = ProviderJson.asList(toolCall["functionCalls"]).orEmpty()
                for (entry in calls) {
                    val callObj = ProviderJson.asObject(entry) ?: continue
                    val callId = ProviderJson.asString(callObj["id"]).orEmpty()
                    val name = ProviderJson.asString(callObj["name"]).orEmpty().ifEmpty { TOOL_NAME }
                    val args = callObj["args"]
                    val steps = extractStepsFromNode(args)
                    listener.onToolCall(callId, name, steps)
                }
            }

            ProviderJson.asObject(root["serverContent"])?.let { content ->
                if (ProviderJson.asBoolean(content["interrupted"]) == true) {
                    listener.onInterrupted()
                }
                ProviderJson.asObject(content["inputTranscription"])?.let { input ->
                    val transcript = ProviderJson.asString(input["text"])
                    if (!transcript.isNullOrEmpty()) {
                        listener.onInputTranscript(transcript)
                    }
                }
                ProviderJson.asObject(content["outputTranscription"])?.let { output ->
                    val transcript = ProviderJson.asString(output["text"])
                    if (!transcript.isNullOrEmpty()) {
                        listener.onOutputTranscript(transcript)
                    }
                }
                ProviderJson.asObject(content["modelTurn"])?.let { turn ->
                    val parts = ProviderJson.asList(turn["parts"]).orEmpty()
                    for (part in parts) {
                        val partObj = ProviderJson.asObject(part) ?: continue
                        val inlineData = ProviderJson.asObject(partObj["inlineData"]) ?: continue
                        val mime = ProviderJson.asString(inlineData["mimeType"]).orEmpty()
                        val data = ProviderJson.asString(inlineData["data"]).orEmpty()
                        if (mime.startsWith("audio/pcm") && data.isNotEmpty()) {
                            try {
                                listener.onAudioPcm24k(Base64.getDecoder().decode(data))
                            } catch (_: IllegalArgumentException) {
                                LoftLog.warn(TAG, "Ignored invalid base64 PCM audio chunk")
                            }
                        }
                    }
                }
                val turnComplete = ProviderJson.asBoolean(content["turnComplete"]) == true
                val interactionStatus = ProviderJson.asString(content["interactionStatus"])
                if (turnComplete && interactionStatus != "IN_PROGRESS") {
                    listener.onTurnComplete()
                }
            }
        }

        private fun extractStepsFromNode(node: Any?): List<LoftStep> {
            if (node == null) return emptyList()

            ProviderJson.asList(node)?.let { list ->
                return list.mapNotNull { item ->
                    ProviderJson.asObject(item)?.let(::parseStepObject)
                }
            }

            val obj = ProviderJson.asObject(node) ?: return emptyList()

            // Shape 1: Full Gemini Live toolCall envelope
            ProviderJson.asObject(obj["toolCall"])?.let { toolCall ->
                val calls = ProviderJson.asList(toolCall["functionCalls"]).orEmpty()
                val collected = ArrayList<LoftStep>()
                for (call in calls) {
                    val callObj = ProviderJson.asObject(call) ?: continue
                    collected.addAll(extractStepsFromNode(callObj["args"]))
                }
                return collected
            }

            // Shape 2: Object containing "steps" or "actions" array
            val rawSteps = ProviderJson.asList(obj["steps"]) ?: ProviderJson.asList(obj["actions"])
            if (rawSteps != null) {
                return rawSteps.mapNotNull { item ->
                    ProviderJson.asObject(item)?.let(::parseStepObject)
                }
            }

            // Shape 3: Single step object
            return listOfNotNull(parseStepObject(obj))
        }

        private fun parseStepObject(obj: Map<String, Any?>): LoftStep? {
            val rawAction = (ProviderJson.asString(obj["action"])
                ?: ProviderJson.asString(obj["type"])
                ?: return null)
                .trim()
                .lowercase()
                .replace('-', '_')

            return when (rawAction) {
                "tap", "click" -> {
                    val x = ProviderJson.asInt(obj["x"]) ?: return null
                    val y = ProviderJson.asInt(obj["y"]) ?: return null
                    LoftStep.Tap(x, y)
                }
                "double_tap", "doubletap", "double_click" -> {
                    val x = ProviderJson.asInt(obj["x"]) ?: return null
                    val y = ProviderJson.asInt(obj["y"]) ?: return null
                    LoftStep.DoubleTap(x, y)
                }
                "long_press", "longpress" -> {
                    val x = ProviderJson.asInt(obj["x"]) ?: return null
                    val y = ProviderJson.asInt(obj["y"]) ?: return null
                    LoftStep.LongPress(x, y)
                }
                "swipe", "scroll" -> {
                    val x1 = ProviderJson.asInt(obj["x1"]) ?: ProviderJson.asInt(obj["startX"]) ?: return null
                    val y1 = ProviderJson.asInt(obj["y1"]) ?: ProviderJson.asInt(obj["startY"]) ?: return null
                    val x2 = ProviderJson.asInt(obj["x2"]) ?: ProviderJson.asInt(obj["endX"]) ?: return null
                    val y2 = ProviderJson.asInt(obj["y2"]) ?: ProviderJson.asInt(obj["endY"]) ?: return null
                    val durationMs = (ProviderJson.asLong(obj["durationMs"])
                        ?: ProviderJson.asLong(obj["duration_ms"])
                        ?: 300L).coerceAtLeast(50L)
                    LoftStep.Swipe(x1, y1, x2, y2, durationMs)
                }
                "type_text", "typetext", "type", "input" -> {
                    val text = ProviderJson.asString(obj["text"]) ?: return null
                    LoftStep.TypeText(text)
                }
                "click_node", "clicknode", "tap_node" -> {
                    val nodeId = ProviderJson.asString(obj["nodeId"])
                        ?: ProviderJson.asString(obj["node_id"])
                        ?: ""
                    val label = ProviderJson.asString(obj["label"]).orEmpty()
                    if (nodeId.isBlank() && label.isBlank()) return null
                    LoftStep.ClickNode(nodeId, label)
                }
                "global_nav", "globalnav", "nav" -> {
                    val navRaw = (ProviderJson.asString(obj["nav"])
                        ?: ProviderJson.asString(obj["key"])
                        ?: ProviderJson.asString(obj["target"])
                        ?: return null).trim().uppercase()
                    val navAction = when (navRaw) {
                        "BACK" -> GlobalNavAction.BACK
                        "HOME" -> GlobalNavAction.HOME
                        "RECENTS", "OVERVIEW" -> GlobalNavAction.RECENTS
                        "NOTIFICATIONS" -> GlobalNavAction.NOTIFICATIONS
                        else -> return null
                    }
                    LoftStep.GlobalNav(navAction)
                }
                "open_app", "openapp", "launch" -> {
                    val query = (ProviderJson.asString(obj["query"])
                        ?: ProviderJson.asString(obj["app"])
                        ?: ProviderJson.asString(obj["name"])
                        ?: return null).trim()
                    if (query.isEmpty()) return null
                    LoftStep.OpenApp(query)
                }
                "wait", "sleep" -> {
                    val durationMs = (ProviderJson.asLong(obj["durationMs"])
                        ?: ProviderJson.asLong(obj["duration_ms"])
                        ?: ProviderJson.asLong(obj["ms"])
                        ?: 300L).coerceAtLeast(1L)
                    LoftStep.Wait(durationMs)
                }
                else -> null
            }
        }
    }
}
