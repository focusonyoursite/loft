package app.loft.android.ui

import app.loft.android.core.LoftLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class FocusSpeaker(val label: String) {
    IDLE("Klaar"),
    LISTENING("Luistert"),
    THINKING("Denkt na"),
    USER("Jij"),
    LOFT("Loft"),
}

enum class FocusBackdropTheme(val id: String, val label: String) {
    EMERALD_GLASS("emerald_glass", "Emerald Glow"),
    AURORA("aurora", "Aurora"),
    MIDNIGHT("midnight", "Midnight"),
    AMBER_PULSE("amber_pulse", "Warm Amber"),
}

enum class FocusVisualizerMode(val id: String, val label: String) {
    GLOW_ORB("glow_orb", "Gloed"),
    EQUALIZER("equalizer", "Bars"),
    RIPPLE_RING("ripple_ring", "Ring"),
    HORIZON("horizon", "Golf"),
}

enum class FocusTextStyle(val id: String, val label: String) {
    KARAOKE("karaoke", "Woord"),
    TICKER("ticker", "Ticker"),
    CINEMA("cinema", "Cinema"),
}

data class FocusModeUiState(
    val isActive: Boolean = false,
    val speaker: FocusSpeaker = FocusSpeaker.IDLE,
    val liveText: String = DEFAULT_IDLE_TEXT,
    val userSubtitle: String = "",
    val modelName: String = "",
    val audioLevel: Float = 0f,
    val activeWordIndex: Int = -1,
    val theme: FocusBackdropTheme = FocusBackdropTheme.EMERALD_GLASS,
    val visualizer: FocusVisualizerMode = FocusVisualizerMode.GLOW_ORB,
    val textStyle: FocusTextStyle = FocusTextStyle.KARAOKE,
    val idleSec: Int = DEFAULT_IDLE_SEC,
) {
    companion object {
        const val DEFAULT_IDLE_TEXT = "Zeg \"Loft\" of tik op Mic om te spreken."
        const val DEFAULT_IDLE_SEC = 5
        val ALLOWED_IDLE_SECONDS: List<Int> = listOf(3, 5, 10, 0)
    }
}

/**
 * Shared live-state bridge between `LoftAccessibilityService`, audio/TTS engines,
 * and `FocusModeActivity` / `FocusModeScreen`.
 */
object FocusModeBridge {
    private val _state = MutableStateFlow(FocusModeUiState())
    val state: StateFlow<FocusModeUiState> = _state.asStateFlow()

    fun updateConversation(
        speaker: FocusSpeaker,
        liveText: String,
        userSubtitle: String = "",
        modelName: String = "",
    ) {
        val cleanText = LoftLog.sanitize(liveText.trim())
            .ifBlank { FocusModeUiState.DEFAULT_IDLE_TEXT }
        val cleanSub = LoftLog.sanitize(userSubtitle.trim())
        val cleanModel = modelName.trim()
        _state.update { current ->
            val textChanged = current.liveText != cleanText
            current.copy(
                speaker = speaker,
                liveText = cleanText,
                userSubtitle = if (userSubtitle.isNotEmpty() || speaker == FocusSpeaker.IDLE) cleanSub else current.userSubtitle,
                modelName = if (cleanModel.isNotEmpty()) cleanModel else current.modelName,
                activeWordIndex = if (textChanged) -1 else current.activeWordIndex,
            )
        }
    }

    fun setAudioLevel(level: Float) {
        val clamped = clampAudioLevel(level)
        _state.update { current ->
            if (current.audioLevel == clamped) current else current.copy(audioLevel = clamped)
        }
    }

    fun setWordProgress(activeWordIndex: Int) {
        _state.update { current ->
            val words = splitWords(current.liveText)
            val bounded = if (activeWordIndex < 0 || words.isEmpty()) {
                -1
            } else {
                activeWordIndex.coerceIn(0, words.lastIndex)
            }
            if (current.activeWordIndex == bounded) current else current.copy(activeWordIndex = bounded)
        }
    }

    fun setWordProgressFromCharOffset(charStart: Int) {
        val currentText = _state.value.liveText
        val idx = wordIndexForCharOffset(currentText, charStart)
        if (idx >= 0) {
            setWordProgress(idx)
        }
    }

    fun setActive(active: Boolean) {
        _state.update { current ->
            if (current.isActive == active) {
                current
            } else {
                current.copy(
                    isActive = active,
                    audioLevel = if (active) current.audioLevel else 0f,
                )
            }
        }
    }

    fun applyPreferences(
        themeId: String,
        visualizerId: String,
        textStyleId: String,
        idleSec: Int,
    ) {
        _state.update { current ->
            current.copy(
                theme = normalizeTheme(themeId),
                visualizer = normalizeVisualizer(visualizerId),
                textStyle = normalizeTextStyle(textStyleId),
                idleSec = normalizeIdleSec(idleSec),
            )
        }
    }

    fun resetForTest() {
        _state.value = FocusModeUiState()
    }

    // Pure-JVM helpers
    fun clampAudioLevel(level: Float): Float {
        if (!level.isFinite()) return 0f
        return level.coerceIn(0f, 1f)
    }

    fun splitWords(text: String): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        return trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
    }

    fun wordIndexForCharOffset(text: String, charStart: Int): Int {
        if (text.isBlank() || charStart < 0) return -1
        val matches = Regex("\\S+").findAll(text).toList()
        if (matches.isEmpty()) return -1
        for ((index, match) in matches.withIndex()) {
            if (charStart <= match.range.last) {
                return index
            }
        }
        return matches.lastIndex
    }

    fun computeRevealedWordCount(
        totalWords: Int,
        activeWordIndex: Int,
        speaker: FocusSpeaker,
    ): Int {
        if (totalWords <= 0) return 0
        if (activeWordIndex >= 0) {
            return (activeWordIndex + 1).coerceIn(1, totalWords)
        }
        return when (speaker) {
            FocusSpeaker.IDLE, FocusSpeaker.LISTENING, FocusSpeaker.THINKING -> totalWords
            FocusSpeaker.USER, FocusSpeaker.LOFT -> totalWords
        }
    }

    fun normalizeTheme(id: String?): FocusBackdropTheme {
        val clean = id?.trim()?.lowercase().orEmpty()
        return FocusBackdropTheme.entries.firstOrNull { it.id == clean }
            ?: FocusBackdropTheme.EMERALD_GLASS
    }

    fun normalizeVisualizer(id: String?): FocusVisualizerMode {
        val clean = id?.trim()?.lowercase().orEmpty()
        return FocusVisualizerMode.entries.firstOrNull { it.id == clean }
            ?: FocusVisualizerMode.GLOW_ORB
    }

    fun normalizeTextStyle(id: String?): FocusTextStyle {
        val clean = id?.trim()?.lowercase().orEmpty()
        return FocusTextStyle.entries.firstOrNull { it.id == clean }
            ?: FocusTextStyle.KARAOKE
    }

    fun normalizeIdleSec(seconds: Int): Int = when {
        seconds <= 0 -> 0
        seconds <= 3 -> 3
        seconds <= 7 -> 5
        else -> 10
    }

    fun formatIdleSecLabel(seconds: Int): String {
        val normalized = normalizeIdleSec(seconds)
        return if (normalized == 0) "Uit" else "${normalized}s"
    }

    fun shouldAutoLaunchFocus(
        isConversationActive: Boolean,
        isFocusAlreadyActive: Boolean,
        idleSec: Int,
        nowMs: Long,
        lastUserInteractionMs: Long,
    ): Boolean {
        val normalizedIdle = normalizeIdleSec(idleSec)
        if (!isConversationActive || isFocusAlreadyActive || normalizedIdle <= 0) return false
        val elapsedMs = nowMs - lastUserInteractionMs
        return elapsedMs >= normalizedIdle * 1_000L
    }
}
