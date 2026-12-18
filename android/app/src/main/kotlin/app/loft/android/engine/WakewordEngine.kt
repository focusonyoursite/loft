package app.loft.android.engine

import app.loft.android.core.LoftPrefs

/**
 * Result of inspecting a speech transcript for Loft's wakeword prefix.
 */
data class WakewordMatch(
    val triggered: Boolean,
    val command: String = "",
    val wakeOnly: Boolean = false,
)

/**
 * Pure JVM-testable wakeword parser supporting Dutch and English wake phrases such as
 * "Loft ...", "hey loft ...", "hé loft ...", "oké loft ...", "loft, ...", and bare wake triggers.
 */
object WakewordEngine {
    const val DEFAULT_WAKEWORD = LoftPrefs.DEFAULT_WAKEWORD

    private val leadingSeparators = Regex("""^[\s,:;.!?-]+""")
    private val trailingPunctuationOnly = Regex("""^[\s,:;.!?-]+$""")

    fun extractCommandAfterWakeword(
        transcript: String,
        wakeword: String = DEFAULT_WAKEWORD,
    ): WakewordMatch {
        val trimmed = transcript.trim()
        if (trimmed.isEmpty()) {
            return WakewordMatch(triggered = false)
        }

        val effectiveWakeword = wakeword.trim().ifBlank { DEFAULT_WAKEWORD }
        val escapedWakeword = Regex.escape(effectiveWakeword)
        val pattern = Regex(
            """^(?:(?:hey|h[eé]|ok[eé]|okay|ok|hallo|hi)\s*,?\s*)?$escapedWakeword(?:\b|(?=$|[\s,:;.!?]))(.*)$""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )

        val match = pattern.matchEntire(trimmed) ?: return WakewordMatch(triggered = false)
        val rawRemainder = match.groupValues[1]
        val cleanedCommand = rawRemainder
            .replace(leadingSeparators, "")
            .trim()

        if (cleanedCommand.isEmpty() || trailingPunctuationOnly.matches(cleanedCommand)) {
            return WakewordMatch(
                triggered = true,
                command = "",
                wakeOnly = true,
            )
        }

        return WakewordMatch(
            triggered = true,
            command = cleanedCommand,
            wakeOnly = false,
        )
    }

    /**
     * Evaluates an ordered list of STT hypotheses, preferring the first match carrying a command
     * over a bare wake-only trigger.
     */
    fun extractFromCandidates(
        candidates: List<String>,
        wakeword: String = DEFAULT_WAKEWORD,
    ): WakewordMatch {
        var wakeOnlyMatch: WakewordMatch? = null
        for (candidate in candidates) {
            val match = extractCommandAfterWakeword(candidate, wakeword)
            if (!match.triggered) continue
            if (!match.wakeOnly) return match
            if (wakeOnlyMatch == null) {
                wakeOnlyMatch = match
            }
        }
        return wakeOnlyMatch ?: WakewordMatch(triggered = false)
    }
}
