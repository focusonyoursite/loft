package app.loft.android.core

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class LogLevel {
    TRACE,
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

enum class LogVerbosity(val label: String) {
    BASIS("Basis"),
    PRO("Pro"),
    NERD("Nerd"),
}

data class LogEntry(
    val timestampMs: Long,
    val level: LogLevel,
    val tag: String,
    val message: String,
) {
    fun format(): String {
        val time = formatter.format(Instant.ofEpochMilli(timestampMs))
        return "[$time] [${level.name}] [$tag] $message"
    }

    companion object {
        private val formatter: DateTimeFormatter =
            DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault())
    }
}

/**
 * Structured in-memory ring-buffer logger with automatic secret redaction,
 * verbosity filtering, export formatting, and optional file sink.
 */
object LoftLog {
    const val MAX_ENTRIES = 1500
    private val entries = ArrayDeque<LogEntry>(MAX_ENTRIES)

    @Volatile
    private var logFile: File? = null
    private val lock = Any()

    private val apiKeyPattern = Regex("""\b(?:AIza[0-9A-Za-z_-]{10,}|sk-[0-9A-Za-z_-]{10,}|vck_[0-9A-Za-z_-]{8,})""")
    private val bearerPattern = Regex("""(?i)\bBearer\s+[0-9A-Za-z._~+/=-]+""")
    private val querySecretPattern = Regex("""(?i)([?&](?:key|api_key|token|secret)=)[^&\s]+""")
    private val headerSecretPattern = Regex(
        """(?i)\b((?:x-goog-api-key|xi-api-key|x-api-key|authorization)\s*:\s*)(?!Bearer\b)[^\s,;]+""",
    )
    private val emailPattern = Regex("""\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b""")

    fun configureFileSink(file: File?) {
        synchronized(lock) {
            logFile = file
            file?.parentFile?.mkdirs()
        }
    }

    fun currentLogFile(): File? = synchronized(lock) { logFile }

    fun sanitize(text: String): String {
        if (text.isEmpty()) return text
        return text
            .replace(apiKeyPattern, "[REDACTED]")
            .replace(bearerPattern, "Bearer [REDACTED]")
            .replace(querySecretPattern, "$1[REDACTED]")
            .replace(headerSecretPattern, "$1[REDACTED]")
            .replace(emailPattern, "[EMAIL]")
    }

    fun log(level: LogLevel, tag: String, message: String) {
        val entry = LogEntry(
            timestampMs = System.currentTimeMillis(),
            level = level,
            tag = tag,
            message = sanitize(message),
        )
        val line = entry.format()
        synchronized(lock) {
            if (entries.size >= MAX_ENTRIES) {
                entries.removeFirst()
            }
            entries.addLast(entry)
            try {
                logFile?.appendText(line + "\n")
            } catch (_: Throwable) {
                // Logging failure must never crash the accessibility or main service.
            }
        }
    }

    fun trace(tag: String, message: String) = log(LogLevel.TRACE, tag, message)
    fun debug(tag: String, message: String) = log(LogLevel.DEBUG, tag, message)
    fun info(tag: String, message: String) = log(LogLevel.INFO, tag, message)
    fun warn(tag: String, message: String) = log(LogLevel.WARN, tag, message)
    fun error(tag: String, message: String) = log(LogLevel.ERROR, tag, message)

    fun snapshot(limit: Int = 100): List<LogEntry> {
        synchronized(lock) {
            return entries.takeLast(limit.coerceAtLeast(1))
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    /**
     * Filters log entries according to the active console verbosity level:
     * - BASIS: INFO, WARN, ERROR
     * - PRO: DEBUG, INFO, WARN, ERROR
     * - NERD: TRACE, DEBUG, INFO, WARN, ERROR
     */
    fun filterByVerbosity(entries: List<LogEntry>, verbosity: LogVerbosity): List<LogEntry> {
        return when (verbosity) {
            LogVerbosity.BASIS -> entries.filter {
                it.level == LogLevel.INFO || it.level == LogLevel.WARN || it.level == LogLevel.ERROR
            }

            LogVerbosity.PRO -> entries.filter { it.level != LogLevel.TRACE }
            LogVerbosity.NERD -> entries
        }
    }

    /**
     * Builds a compact, secret-redacted system info header for the IDE console and exported logs.
     */
    fun systemInfoSummary(
        deviceModel: String,
        sdkInt: Int,
        appVersion: String,
        profileId: String,
        networkMode: String,
        accessibilityConnected: Boolean,
        wakewordPhrase: String,
        wakewordEnabled: Boolean,
    ): String {
        val runtime = Runtime.getRuntime()
        val usedMb = ((runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L)).coerceAtLeast(0L)
        val maxMb = (runtime.maxMemory() / (1024L * 1024L)).coerceAtLeast(1L)
        val a11yStatus = if (accessibilityConnected) "connected" else "disconnected"
        val wakeStatus = if (wakewordEnabled) "enabled" else "disabled"
        val cleanWakeword = wakewordPhrase.trim().ifBlank { LoftPrefs.DEFAULT_WAKEWORD }

        val raw = buildString {
            appendLine("=== Loft Diagnostic Header ===")
            appendLine("Device: ${deviceModel.ifBlank { "unknown" }} (SDK $sdkInt) · App v${appVersion.ifBlank { "unknown" }}")
            appendLine("Heap: ${usedMb} MB / ${maxMb} MB · Accessibility: $a11yStatus")
            appendLine("Profile: ${profileId.ifBlank { "unknown" }} · NetworkMode: ${networkMode.ifBlank { "unknown" }}")
            append("Wakeword: \"$cleanWakeword\" ($wakeStatus)")
        }
        return sanitize(raw)
    }

    /**
     * Formats a complete, secret-redacted diagnostic export suitable for saving, sharing, or copying.
     */
    fun exportText(systemHeader: String, entries: List<LogEntry>): String {
        val cleanHeader = sanitize(systemHeader.trim())
        return buildString {
            if (cleanHeader.isNotEmpty()) {
                appendLine(cleanHeader)
                appendLine("---")
            }
            if (entries.isEmpty()) {
                append("(no log entries)")
            } else {
                entries.forEachIndexed { index, entry ->
                    append(sanitize(entry.format()))
                    if (index < entries.lastIndex) {
                        appendLine()
                    }
                }
            }
        }
    }
}
