package app.loft.android.engine

/**
 * Pure-Kotlin perceived-latency pacer (Doherty Threshold + Occupied Time psychology).
 *
 * Replaces static "Denken..." silence with progressive micro-status phases and an
 * optional ultra-short Dutch spoken backchannel filler after [FILLER_DELAY_MS] so waits
 * feel alive, responsive, and noticeably shorter.
 */
object LatencyPacer {
    const val PHASE_TICK_MS = 320L
    const val FILLER_DELAY_MS = 1_050L
    const val FAST_CAPTURE_MAX_EDGE = 768
    const val DEEP_CAPTURE_MAX_EDGE = 1_024

    val THINKING_FILLERS_NL: List<String> = listOf(
        "Even kijken…",
        "Momentje…",
        "Eens zien…",
        "Ik kijk mee…",
    )

    fun captureMaxEdge(isDeep: Boolean): Int =
        if (isDeep) DEEP_CAPTURE_MAX_EDGE else FAST_CAPTURE_MAX_EDGE

    fun phaseLabel(elapsedMs: Long, round: Int = 1, maxRounds: Int = 3): String {
        val safeElapsed = elapsedMs.coerceAtLeast(0L)
        if (round > 1) {
            return when {
                safeElapsed < 1_000L -> "Vervolgstap $round/$maxRounds…"
                safeElapsed < 2_500L -> "Controleren…"
                else -> "Bijna klaar…"
            }
        }
        return when {
            safeElapsed < 350L -> "Even kijken…"
            safeElapsed < 1_100L -> "Scherm lezen…"
            safeElapsed < 2_400L -> "Actie plannen…"
            safeElapsed < 4_500L -> "Bijna klaar…"
            else -> "Nog een tel…"
        }
    }

    fun focusLabel(elapsedMs: Long, round: Int = 1, maxRounds: Int = 3): String {
        val safeElapsed = elapsedMs.coerceAtLeast(0L)
        if (round > 1) return "Loft voert vervolgstap $round/$maxRounds uit…"
        return when {
            safeElapsed < 350L -> "Gehoord · even kijken…"
            safeElapsed < 1_100L -> "Loft leest je scherm…"
            safeElapsed < 2_400L -> "Loft plant de actie…"
            safeElapsed < 4_500L -> "Bijna klaar…"
            else -> "Nog een tel, laatste check…"
        }
    }

    fun shouldSpeakFiller(
        elapsedMs: Long,
        alreadySpoken: Boolean,
        isMuted: Boolean,
        round: Int = 1,
    ): Boolean {
        if (alreadySpoken || isMuted || round > 1) return false
        return elapsedMs >= FILLER_DELAY_MS
    }

    fun pickFiller(seed: Int): String {
        val idx = ((seed % THINKING_FILLERS_NL.size) + THINKING_FILLERS_NL.size) % THINKING_FILLERS_NL.size
        return THINKING_FILLERS_NL[idx]
    }
}
