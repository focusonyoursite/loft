package app.loft.android.core

import java.net.URI

enum class NetworkMode(val label: String) {
    AIR_GAPPED("Air-gapped (0 extern verkeer)"),
    LOCAL_ONLY("100% Lokaal (alleen loopback)"),
    LAN_ONLY("LAN-server (loopback + RFC1918)"),
    GOOGLE_ULTRA("Google AI Ultra (Google-first)"),
    FULL_CLOUD("Volledige cloud (allowlist)"),
}

data class GateDecision(
    val allowed: Boolean,
    val reason: String,
)

/**
 * Enforces explicit network boundaries before any WebSocket or HTTP request leaves the device.
 */
object NetworkGate {
    private val googleHosts = setOf("generativelanguage.googleapis.com")
    private val elevenLabsHosts = setOf("api.elevenlabs.io")
    private val cloudAllowlist = setOf(
        "generativelanguage.googleapis.com",
        "api.openai.com",
        "openrouter.ai",
        "api.deepseek.com",
        "api.elevenlabs.io",
    )

    fun evaluate(
        rawUrl: String,
        mode: NetworkMode,
        allowElevenLabs: Boolean = false,
    ): GateDecision {
        val uri = try {
            URI(rawUrl.trim())
        } catch (_: Throwable) {
            return GateDecision(false, "Invalid URL")
        }

        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase()?.trimEnd('.')?.removePrefix("[")?.removeSuffix("]").orEmpty()
        if (host.isEmpty() || !uri.userInfo.isNullOrEmpty()) {
            return GateDecision(false, "URL missing host or contains embedded credentials")
        }
        if (scheme !in setOf("https", "wss", "http", "ws")) {
            return GateDecision(false, "Unsupported URL scheme: $scheme")
        }

        val isLoopback = isLoopbackHost(host)
        val isLan = isPrivateLanHost(host)

        return when (mode) {
            NetworkMode.AIR_GAPPED, NetworkMode.LOCAL_ONLY -> {
                if (isLoopback) {
                    GateDecision(true, "Loopback permitted in ${mode.name}")
                } else {
                    GateDecision(false, "Blocked external host in ${mode.name}: $host")
                }
            }

            NetworkMode.LAN_ONLY -> {
                if (isLoopback || isLan) {
                    GateDecision(true, "Local/LAN host permitted")
                } else {
                    GateDecision(false, "Blocked public internet host in LAN_ONLY: $host")
                }
            }

            NetworkMode.GOOGLE_ULTRA -> {
                if (isLoopback || isLan) {
                    return GateDecision(true, "Local/LAN host permitted")
                }
                if (scheme !in setOf("https", "wss")) {
                    return GateDecision(false, "Cleartext transport blocked for external host: $host")
                }
                if (host in googleHosts) {
                    GateDecision(true, "Google AI host permitted")
                } else if (allowElevenLabs && host in elevenLabsHosts) {
                    GateDecision(true, "ElevenLabs TTS explicitly enabled")
                } else {
                    GateDecision(false, "Non-Google external host blocked in GOOGLE_ULTRA: $host")
                }
            }

            NetworkMode.FULL_CLOUD -> {
                if (isLoopback || isLan) {
                    return GateDecision(true, "Local/LAN host permitted")
                }
                if (scheme !in setOf("https", "wss")) {
                    return GateDecision(false, "Cleartext transport blocked for external host: $host")
                }
                if (host in cloudAllowlist) {
                    GateDecision(true, "Allowlisted cloud host permitted")
                } else {
                    GateDecision(false, "Host not on cloud allowlist: $host")
                }
            }
        }
    }

    fun isLoopbackHost(host: String): Boolean {
        return host == "127.0.0.1" || host == "localhost" || host == "::1"
    }

    fun isPrivateLanHost(host: String): Boolean {
        if (host.endsWith(".local")) return true
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        val a = octets[0]
        val b = octets[1]
        return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
    }
}
