package app.loft.android.ui

import app.loft.android.core.LoftLog
import java.util.concurrent.atomic.AtomicBoolean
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
    BRAUN_ORANGE("braun_orange", "Braun"),
    EMERALD_GLASS("emerald_glass", "Emerald"),
    AURORA("aurora", "Aurora"),
    MIDNIGHT("midnight", "Midnight"),
    AMBER_PULSE("amber_pulse", "Amber"),
}

enum class FocusVisualizerMode(val id: String, val label: String) {
    DOT_MATRIX("dot_matrix", "LED Grid"),
    KINETIC_HALO("kinetic_halo", "Randgloed"),
    GLOW_ORB("glow_orb", "Gloed"),
    EQUALIZER("equalizer", "Bars"),
    RIPPLE_RING("ripple_ring", "Ring"),
    HORIZON("horizon", "Golf"),
}

enum class FocusTextStyle(val id: String, val label: String) {
    SUBTITLES_CHIPS("subtitles_chips", "Ondertitel"),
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
    val scopeBadge: String = "",
    val traceLabel: String = "",
    val intentChips: List<String> = emptyList(),
    val audioLevel: Float = 0f,
    val activeWordIndex: Int = -1,
    val theme: FocusBackdropTheme = FocusBackdropTheme.BRAUN_ORANGE,
    val visualizer: FocusVisualizerMode = FocusVisualizerMode.DOT_MATRIX,
    val textStyle: FocusTextStyle = FocusTextStyle.SUBTITLES_CHIPS,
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

    private val mutedFlag = AtomicBoolean(false)

    @Volatile
    private var dismissHandler: (() -> Unit)? = null

    val isMuted: Boolean
        get() = mutedFlag.get()

    internal fun registerDismissHandler(handler: (() -> Unit)?) {
        dismissHandler = handler
    }

    /**
     * Latches or clears the privacy hard-mute guard for FocusMode.
     * Enabling mute immediately dismisses any open FocusMode activity and clears live state.
     */
    fun setMuted(muted: Boolean) {
        if (muted) {
            mutedFlag.set(true)
            dismissForPrivacyOrQuit("Privacy-pauze")
        } else {
            val wasMuted = mutedFlag.getAndSet(false)
            if (wasMuted) {
                LoftLog.debug("focus", "FocusModeBridge unmuted")
            }
        }
    }

    /**
     * Cleanly resets FocusMode live state to IDLE, marks it inactive, and triggers any attached
     * [FocusModeActivity] to finish immediately (safe from main or background threads).
     */
    fun dismiss(reason: String = "Dismissed") {
        LoftLog.debug("focus", "FocusMode dismissed: ${LoftLog.sanitize(reason)}")
        _state.update { current ->
            current.copy(
                isActive = false,
                speaker = FocusSpeaker.IDLE,
                liveText = FocusModeUiState.DEFAULT_IDLE_TEXT,
                userSubtitle = "",
                intentChips = emptyList(),
                audioLevel = 0f,
                activeWordIndex = -1,
            )
        }
        try {
            dismissHandler?.invoke()
        } catch (_: Throwable) {
            // Ignore activity finish callback errors during teardown.
        }
    }

    /**
     * Alias for [dismiss] invoked when entering Privacy Pause or quitting Loft.
     */
    fun dismissForPrivacyOrQuit(reason: String = "Privacy-pauze") {
        dismiss(reason)
    }

    private val knownAppChips: List<Pair<Regex, String>> = listOf(
        Regex("""\bgmail\b|\bmail\b""", RegexOption.IGNORE_CASE) to "Mail",
        Regex("""\bwhatsapp\b""", RegexOption.IGNORE_CASE) to "WhatsApp",
        Regex("""\bspotify\b""", RegexOption.IGNORE_CASE) to "Spotify",
        Regex("""\byoutube\b""", RegexOption.IGNORE_CASE) to "YouTube",
        Regex("""\bchrome\b|\bbrowser\b""", RegexOption.IGNORE_CASE) to "Chrome",
        Regex("""\bmaps\b|\bnavigatie\b""", RegexOption.IGNORE_CASE) to "Maps",
        Regex("""\binstellingen\b|\bsettings\b""", RegexOption.IGNORE_CASE) to "Instellingen",
        Regex("""\bagenda\b|\bcalendar\b""", RegexOption.IGNORE_CASE) to "Agenda",
        Regex("""\bcamera\b""", RegexOption.IGNORE_CASE) to "Camera",
    )

    private val knownActionChips: List<Pair<Regex, String>> = listOf(
        Regex("""\bopen(?:en|t)?\b""", RegexOption.IGNORE_CASE) to "Openen",
        Regex("""\btik(?:ken|t)?\b|\bklik(?:ken|t)?\b|\btap\b""", RegexOption.IGNORE_CASE) to "Tikken",
        Regex("""\btyp(?:en|t)?\b|\bschrijf\b|\btype\b""", RegexOption.IGNORE_CASE) to "Typen",
        Regex("""\bscroll(?:en)?\b|\bveeg\b|\bswipe\b""", RegexOption.IGNORE_CASE) to "Scrollen",
        Regex("""\bzoek(?:en|t)?\b|\bsearch\b""", RegexOption.IGNORE_CASE) to "Zoeken",
        Regex("""\bverstuur\b|\bstuur\b|\bverzend\b|\bsend\b""", RegexOption.IGNORE_CASE) to "Verzenden",
        Regex("""\bterug\b|\bback\b""", RegexOption.IGNORE_CASE) to "Terug",
        Regex("""\bstartscherm\b|\bhome\b""", RegexOption.IGNORE_CASE) to "Home",
        Regex("""\bsamenvat|\bvat\b.+\bsamen\b|\bsummar""", RegexOption.IGNORE_CASE) to "Samenvatten",
        Regex("""\bverberg\b|\btoon\b|\bbalk\b""", RegexOption.IGNORE_CASE) to "Balk",
    )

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
        val autoChips = if (speaker == FocusSpeaker.IDLE) {
            emptyList()
        } else {
            extractIntentChips("$cleanSub $cleanText")
        }
        _state.update { current ->
            val textChanged = current.liveText != cleanText
            current.copy(
                speaker = speaker,
                liveText = cleanText,
                userSubtitle = if (userSubtitle.isNotEmpty() || speaker == FocusSpeaker.IDLE) cleanSub else current.userSubtitle,
                modelName = if (cleanModel.isNotEmpty()) cleanModel else current.modelName,
                intentChips = if (autoChips.isNotEmpty() || speaker == FocusSpeaker.IDLE) autoChips else current.intentChips,
                activeWordIndex = if (textChanged) -1 else current.activeWordIndex,
            )
        }
    }

    fun updateContext(
        scopeBadge: String,
        traceLabel: String,
        intentChips: List<String> = emptyList(),
    ) {
        val cleanScope = LoftLog.sanitize(scopeBadge.trim())
        val cleanTrace = LoftLog.sanitize(traceLabel.trim())
        val cleanChips = intentChips
            .map { LoftLog.sanitize(it.trim()) }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(4)
        _state.update { current ->
            current.copy(
                scopeBadge = cleanScope.ifEmpty { current.scopeBadge },
                traceLabel = cleanTrace.ifEmpty { current.traceLabel },
                intentChips = if (cleanChips.isNotEmpty()) cleanChips else current.intentChips,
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
        if (active && mutedFlag.get()) {
            LoftLog.debug("focus", "FocusModeBridge.setActive(true) rejected: muted")
            return
        }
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
        mutedFlag.set(false)
        dismissHandler = null
        _state.value = FocusModeUiState()
    }

    // Pure-JVM helpers
    fun extractIntentChips(text: String): List<String> {
        val clean = LoftLog.sanitize(text.trim())
        if (clean.isEmpty()) return emptyList()
        val chips = LinkedHashSet<String>()
        for ((pattern, label) in knownActionChips) {
            if (pattern.containsMatchIn(clean)) {
                chips.add(label)
                if (chips.size >= 3) break
            }
        }
        for ((pattern, label) in knownAppChips) {
            if (chips.size >= 3) break
            if (pattern.containsMatchIn(clean)) {
                chips.add(label)
            }
        }
        return chips.take(3)
    }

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
            ?: FocusBackdropTheme.BRAUN_ORANGE
    }

    fun normalizeVisualizer(id: String?): FocusVisualizerMode {
        val clean = id?.trim()?.lowercase().orEmpty()
        return FocusVisualizerMode.entries.firstOrNull { it.id == clean }
            ?: FocusVisualizerMode.DOT_MATRIX
    }

    fun normalizeTextStyle(id: String?): FocusTextStyle {
        val clean = id?.trim()?.lowercase().orEmpty()
        return FocusTextStyle.entries.firstOrNull { it.id == clean }
            ?: FocusTextStyle.SUBTITLES_CHIPS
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
        isMuted: Boolean = false,
    ): Boolean {
        if (isMuted) return false
        val normalizedIdle = normalizeIdleSec(idleSec)
        if (!isConversationActive || isFocusAlreadyActive || normalizedIdle <= 0) return false
        val elapsedMs = nowMs - lastUserInteractionMs
        return elapsedMs >= normalizedIdle * 1_000L
    }
}
