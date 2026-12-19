package app.loft.android.providers

import app.loft.android.core.NetworkMode

enum class ProviderKind(val id: String) {
    GOOGLE("google"),
    GEMINI_LIVE("gemini"),
    LOCAL("local"),
    LAN("lan"),
    OPENAI("openai"),
    OPENROUTER("openrouter"),
    DEEPSEEK("deepseek"),
}

data class ProviderProfile(
    val id: String,
    val name: String,
    val shortLabel: String,
    val provider: ProviderKind,
    val model: String,
    val deepModel: String? = null,
    val networkMode: NetworkMode,
    val supportsLiveAudio: Boolean = false,
    val supportsVision: Boolean = true,
    val isLocalOnly: Boolean = false,
    val requiresApiKey: Boolean = true,
    val defaultEndpoint: String,
    val description: String,
)

/**
 * Mirrors Loft Desktop provider profiles with explicit NetworkMode boundaries.
 */
object ProfileCatalog {
    const val DEFAULT_PROFILE_ID = "google-ultra-auto"

    const val GOOGLE_OPENAI_ENDPOINT =
        "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
    const val GOOGLE_LIVE_ENDPOINT =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    const val GOOGLE_MODELS_VERIFY_URL =
        "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1"
    const val LOCAL_OLLAMA_ENDPOINT =
        "http://127.0.0.1:11434/v1/chat/completions"
    const val LAN_DEFAULT_ENDPOINT =
        "http://192.168.1.100:11434/v1/chat/completions"
    const val OPENAI_ENDPOINT =
        "https://api.openai.com/v1/chat/completions"
    const val OPENROUTER_ENDPOINT =
        "https://openrouter.ai/api/v1/chat/completions"
    const val DEEPSEEK_ENDPOINT =
        "https://api.deepseek.com/v1/chat/completions"

    val all: List<ProviderProfile> = listOf(
        ProviderProfile(
            id = "google-ultra-auto",
            name = "Google AI Ultra · Auto",
            shortLabel = "Auto",
            provider = ProviderKind.GOOGLE,
            model = "gemini-4-neon",
            deepModel = "gemini-4-carbon",
            networkMode = NetworkMode.GOOGLE_ULTRA,
            supportsLiveAudio = false,
            supportsVision = true,
            isLocalOnly = false,
            requiresApiKey = true,
            defaultEndpoint = GOOGLE_OPENAI_ENDPOINT,
            description = "Routes fast actions to Gemini 4 Neon and complex analysis to Gemini 4 Carbon.",
        ),
        ProviderProfile(
            id = "google-ultra-live",
            name = "Google AI Ultra · Live",
            shortLabel = "Live",
            provider = ProviderKind.GEMINI_LIVE,
            model = "gemini-4-live",
            deepModel = null,
            networkMode = NetworkMode.GOOGLE_ULTRA,
            supportsLiveAudio = true,
            supportsVision = true,
            isLocalOnly = false,
            requiresApiKey = true,
            defaultEndpoint = GOOGLE_LIVE_ENDPOINT,
            description = "Real-time bidirectional audio and 1 fps screen session with Gemini 4 Live.",
        ),
        ProviderProfile(
            id = "google-ultra-fast",
            name = "Google AI Ultra · Fast",
            shortLabel = "Fast",
            provider = ProviderKind.GOOGLE,
            model = "gemini-4-neon",
            deepModel = null,
            networkMode = NetworkMode.GOOGLE_ULTRA,
            supportsLiveAudio = false,
            supportsVision = true,
            isLocalOnly = false,
            requiresApiKey = true,
            defaultEndpoint = GOOGLE_OPENAI_ENDPOINT,
            description = "Low-latency Gemini 4 Neon via Google AI.",
        ),
        ProviderProfile(
            id = "google-ultra-deep",
            name = "Google AI Ultra · Deep",
            shortLabel = "Deep",
            provider = ProviderKind.GOOGLE,
            model = "gemini-4-carbon",
            deepModel = null,
            networkMode = NetworkMode.GOOGLE_ULTRA,
            supportsLiveAudio = false,
            supportsVision = true,
            isLocalOnly = false,
            requiresApiKey = true,
            defaultEndpoint = GOOGLE_OPENAI_ENDPOINT,
            description = "Deep reasoning with Gemini 4 Carbon via Google AI.",
        ),
        ProviderProfile(
            id = "local-private",
            name = "100% Lokaal",
            shortLabel = "100% Lokaal",
            provider = ProviderKind.LOCAL,
            model = "qwen3-vl:2b-instruct",
            deepModel = null,
            networkMode = NetworkMode.AIR_GAPPED,
            supportsLiveAudio = false,
            supportsVision = true,
            isLocalOnly = true,
            requiresApiKey = false,
            defaultEndpoint = LOCAL_OLLAMA_ENDPOINT,
            description = "Runs completely on-device / loopback with zero external network traffic.",
        ),
        ProviderProfile(
            id = "lan-server",
            name = "LAN Server",
            shortLabel = "LAN",
            provider = ProviderKind.LAN,
            model = "qwen3-vl:2b-instruct",
            deepModel = null,
            networkMode = NetworkMode.LAN_ONLY,
            supportsLiveAudio = false,
            supportsVision = true,
            isLocalOnly = false,
            requiresApiKey = false,
            defaultEndpoint = LAN_DEFAULT_ENDPOINT,
            description = "Connects to an Ollama or OpenAI-compatible server on your private LAN.",
        ),
        ProviderProfile(
            id = "openai",
            name = "OpenAI",
            shortLabel = "OpenAI",
            provider = ProviderKind.OPENAI,
            model = "gpt-6.1-terra",
            deepModel = null,
            networkMode = NetworkMode.FULL_CLOUD,
            supportsLiveAudio = false,
            supportsVision = true,
            isLocalOnly = false,
            requiresApiKey = true,
            defaultEndpoint = OPENAI_ENDPOINT,
            description = "OpenAI Chat Completions API.",
        ),
        ProviderProfile(
            id = "openrouter",
            name = "OpenRouter",
            shortLabel = "OpenRouter",
            provider = ProviderKind.OPENROUTER,
            model = "openai/gpt-6.1-terra",
            deepModel = null,
            networkMode = NetworkMode.FULL_CLOUD,
            supportsLiveAudio = false,
            supportsVision = true,
            isLocalOnly = false,
            requiresApiKey = true,
            defaultEndpoint = OPENROUTER_ENDPOINT,
            description = "Routes requests through OpenRouter.",
        ),
        ProviderProfile(
            id = "deepseek",
            name = "DeepSeek",
            shortLabel = "DeepSeek",
            provider = ProviderKind.DEEPSEEK,
            model = "deepseek-flash",
            deepModel = null,
            networkMode = NetworkMode.FULL_CLOUD,
            supportsLiveAudio = false,
            supportsVision = false,
            isLocalOnly = false,
            requiresApiKey = true,
            defaultEndpoint = DEEPSEEK_ENDPOINT,
            description = "DeepSeek Chat Completions API.",
        ),
    )

    private val byIdMap: Map<String, ProviderProfile> = all.associateBy { it.id }

    val default: ProviderProfile
        get() = byIdMap.getValue(DEFAULT_PROFILE_ID)

    fun byId(id: String): ProviderProfile? = byIdMap[id.trim().lowercase()]

    fun resolve(id: String?): ProviderProfile {
        val clean = id?.trim()?.lowercase().orEmpty()
        return byIdMap[clean] ?: default
    }

    fun byNetworkMode(mode: NetworkMode): List<ProviderProfile> =
        all.filter { it.networkMode == mode }

    fun selectModel(profile: ProviderProfile, preferDeep: Boolean = false): String {
        if (preferDeep && !profile.deepModel.isNullOrBlank()) {
            return profile.deepModel
        }
        return profile.model
    }

    private val googleSwitchableIds = setOf(
        "google-ultra-live",
        "google-ultra-fast",
        "google-ultra-auto",
    )

    /**
     * Switches strictly within Google profiles (Live <-> Fast); never moves out of Local/LAN/other providers.
     */
    fun autoSwitchTarget(
        currentProfileId: String,
        autoSwitchEnabled: Boolean,
        isLiveVoice: Boolean,
    ): String? {
        if (!autoSwitchEnabled) return null
        val active = resolve(currentProfileId).id
        if (active !in googleSwitchableIds) return null
        val target = if (isLiveVoice) "google-ultra-live" else "google-ultra-fast"
        return if (target == active) null else target
    }
}

/**
 * Pure Kotlin JSON encoder and recursive-descent parser shared across provider clients.
 * Avoids Android org.json stubs so all provider logic is 100% testable on the local JVM.
 */
internal object ProviderJson {
    private const val MAX_DEPTH = 64

    fun escape(value: String): String {
        val out = StringBuilder(value.length + 16)
        for (ch in value) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        out.append("\\u")
                        out.append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        out.append(ch)
                    }
                }
            }
        }
        return out.toString()
    }

    fun quote(value: String): String = "\"${escape(value)}\""

    fun stringify(value: Any?): String {
        val sb = StringBuilder()
        appendJson(sb, value, 0)
        return sb.toString()
    }

    private fun appendJson(sb: StringBuilder, value: Any?, depth: Int) {
        if (depth > MAX_DEPTH) throw IllegalArgumentException("JSON nesting depth exceeded")
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (value) "true" else "false")
            is Number -> {
                val str = value.toString()
                if (str == "NaN" || str == "Infinity" || str == "-Infinity") {
                    sb.append("null")
                } else {
                    sb.append(str)
                }
            }
            is String -> sb.append(quote(value))
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (k == null) continue
                    if (!first) sb.append(',')
                    first = false
                    sb.append(quote(k.toString()))
                    sb.append(':')
                    appendJson(sb, v, depth + 1)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (item in value) {
                    if (!first) sb.append(',')
                    first = false
                    appendJson(sb, item, depth + 1)
                }
                sb.append(']')
            }
            is Array<*> -> {
                sb.append('[')
                for (i in value.indices) {
                    if (i > 0) sb.append(',')
                    appendJson(sb, value[i], depth + 1)
                }
                sb.append(']')
            }
            else -> sb.append(quote(value.toString()))
        }
    }

    fun parse(json: String): Any? {
        if (json.isBlank()) return null
        return try {
            val reader = Reader(json)
            val parsed = reader.readValue(0)
            reader.skipWhitespace()
            if (reader.hasMore()) null else parsed
        } catch (_: Throwable) {
            null
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun parseObject(json: String): Map<String, Any?>? = parse(json) as? Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    fun asObject(value: Any?): Map<String, Any?>? = value as? Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    fun asList(value: Any?): List<Any?>? = value as? List<Any?>

    fun asString(value: Any?): String? = value as? String

    fun asInt(value: Any?): Int? = when (value) {
        is Int -> value
        is Long -> value.toInt()
        is Double -> value.toInt()
        is Number -> value.toInt()
        is String -> value.trim().toIntOrNull()
        else -> null
    }

    fun asLong(value: Any?): Long? = when (value) {
        is Long -> value
        is Int -> value.toLong()
        is Double -> value.toLong()
        is Number -> value.toLong()
        is String -> value.trim().toLongOrNull()
        else -> null
    }

    fun asBoolean(value: Any?): Boolean? = value as? Boolean

    private class Reader(private val src: String) {
        private var pos = 0

        fun hasMore(): Boolean = pos < src.length

        fun skipWhitespace() {
            while (pos < src.length) {
                when (src[pos]) {
                    ' ', '\t', '\n', '\r' -> pos++
                    else -> return
                }
            }
        }

        fun readValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw IllegalArgumentException("Max JSON depth exceeded")
            skipWhitespace()
            if (pos >= src.length) throw IllegalArgumentException("Unexpected end of JSON")
            return when (src[pos]) {
                '{' -> readObject(depth + 1)
                '[' -> readArray(depth + 1)
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                '-', in '0'..'9' -> readNumber()
                else -> throw IllegalArgumentException("Unexpected character at $pos")
            }
        }

        private fun readObject(depth: Int): Map<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (pos >= src.length || src[pos] != '"') {
                    throw IllegalArgumentException("Expected string key at $pos")
                }
                val key = readString()
                skipWhitespace()
                if (pos >= src.length || src[pos] != ':') {
                    throw IllegalArgumentException("Expected ':' at $pos")
                }
                pos++
                val value = readValue(depth)
                map[key] = value
                skipWhitespace()
                if (pos >= src.length) throw IllegalArgumentException("Unterminated object")
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun readArray(depth: Int): List<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(readValue(depth))
                skipWhitespace()
                if (pos >= src.length) throw IllegalArgumentException("Unterminated array")
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun readString(): String {
            pos++ // opening '"'
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) throw IllegalArgumentException("Unterminated escape")
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) throw IllegalArgumentException("Short unicode escape")
                                val hex = src.substring(pos, pos + 4)
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("Invalid escape: \\$esc")
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun readLiteral(expected: String, result: Any?): Any? {
            if (!src.startsWith(expected, pos)) {
                throw IllegalArgumentException("Expected '$expected' at $pos")
            }
            pos += expected.length
            return result
        }

        private fun readNumber(): Number {
            val start = pos
            if (src[pos] == '-') pos++
            if (pos >= src.length || src[pos] !in '0'..'9') {
                throw IllegalArgumentException("Invalid number at $start")
            }
            while (pos < src.length && src[pos] in '0'..'9') pos++
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                if (pos >= src.length || src[pos] !in '0'..'9') {
                    throw IllegalArgumentException("Invalid decimal at $pos")
                }
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                if (pos >= src.length || src[pos] !in '0'..'9') {
                    throw IllegalArgumentException("Invalid exponent at $pos")
                }
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            val token = src.substring(start, pos)
            return if (isFloat) {
                token.toDouble()
            } else {
                token.toLongOrNull() ?: token.toDouble()
            }
        }
    }
}
