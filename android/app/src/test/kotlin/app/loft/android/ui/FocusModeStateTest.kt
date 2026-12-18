package app.loft.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FocusModeStateTest {
    @Before
    fun setUp() {
        FocusModeBridge.resetForTest()
    }

    @Test
    fun bridgeUpdatesConversationAudioLevelWordProgressAndRedactsSecrets() {
        FocusModeBridge.setActive(true)
        assertTrue(FocusModeBridge.state.value.isActive)

        FocusModeBridge.updateConversation(
            speaker = FocusSpeaker.LOFT,
            liveText = "Ik open de mail voor user@example.com met sleutel AIzaSySecretToken123456.",
            userSubtitle = "Jij: open mail",
            modelName = "gemini-4-neon",
        )
        val afterUpdate = FocusModeBridge.state.value
        assertEquals(FocusSpeaker.LOFT, afterUpdate.speaker)
        assertEquals("Jij: open mail", afterUpdate.userSubtitle)
        assertEquals("gemini-4-neon", afterUpdate.modelName)
        assertFalse(afterUpdate.liveText.contains("AIzaSySecretToken123456"))
        assertFalse(afterUpdate.liveText.contains("user@example.com"))
        assertEquals(-1, afterUpdate.activeWordIndex)

        FocusModeBridge.setAudioLevel(1.85f)
        assertEquals(1.0f, FocusModeBridge.state.value.audioLevel, 0.0001f)

        FocusModeBridge.setAudioLevel(-0.5f)
        assertEquals(0.0f, FocusModeBridge.state.value.audioLevel, 0.0001f)

        FocusModeBridge.setAudioLevel(Float.NaN)
        assertEquals(0.0f, FocusModeBridge.state.value.audioLevel, 0.0001f)

        FocusModeBridge.setAudioLevel(0.62f)
        assertEquals(0.62f, FocusModeBridge.state.value.audioLevel, 0.0001f)

        FocusModeBridge.setWordProgress(2)
        assertEquals(2, FocusModeBridge.state.value.activeWordIndex)

        FocusModeBridge.setWordProgress(999)
        val wordCount = FocusModeBridge.splitWords(FocusModeBridge.state.value.liveText).size
        assertEquals(wordCount - 1, FocusModeBridge.state.value.activeWordIndex)

        FocusModeBridge.setActive(false)
        assertFalse(FocusModeBridge.state.value.isActive)
        assertEquals(0.0f, FocusModeBridge.state.value.audioLevel, 0.0001f)
    }

    @Test
    fun wordSplittingCharOffsetsAndRevealedWordCountsWorkCleanly() {
        val text = "Hallo  Loft,   hoe gaat het?"
        val words = FocusModeBridge.splitWords(text)
        assertEquals(listOf("Hallo", "Loft,", "hoe", "gaat", "het?"), words)

        assertEquals(0, FocusModeBridge.wordIndexForCharOffset(text, 0))
        assertEquals(1, FocusModeBridge.wordIndexForCharOffset(text, 7))
        assertEquals(2, FocusModeBridge.wordIndexForCharOffset(text, 15))
        assertEquals(4, FocusModeBridge.wordIndexForCharOffset(text, 24))
        assertEquals(-1, FocusModeBridge.wordIndexForCharOffset("", 0))
        assertEquals(-1, FocusModeBridge.wordIndexForCharOffset(text, -1))

        assertEquals(3, FocusModeBridge.computeRevealedWordCount(5, 2, FocusSpeaker.LOFT))
        assertEquals(5, FocusModeBridge.computeRevealedWordCount(5, -1, FocusSpeaker.LOFT))
        assertEquals(0, FocusModeBridge.computeRevealedWordCount(0, 0, FocusSpeaker.IDLE))
    }

    @Test
    fun normalizersHandleAllValidAndInvalidPreferenceValues() {
        val defaults = FocusModeUiState()
        assertEquals(FocusBackdropTheme.BRAUN_ORANGE, defaults.theme)
        assertEquals(FocusVisualizerMode.DOT_MATRIX, defaults.visualizer)
        assertEquals(FocusTextStyle.SUBTITLES_CHIPS, defaults.textStyle)

        assertEquals(FocusBackdropTheme.BRAUN_ORANGE, FocusModeBridge.normalizeTheme("braun_orange"))
        assertEquals(FocusBackdropTheme.EMERALD_GLASS, FocusModeBridge.normalizeTheme("emerald_glass"))
        assertEquals(FocusBackdropTheme.AURORA, FocusModeBridge.normalizeTheme("AURORA"))
        assertEquals(FocusBackdropTheme.MIDNIGHT, FocusModeBridge.normalizeTheme("midnight"))
        assertEquals(FocusBackdropTheme.AMBER_PULSE, FocusModeBridge.normalizeTheme("amber_pulse"))
        assertEquals(FocusBackdropTheme.BRAUN_ORANGE, FocusModeBridge.normalizeTheme("unknown"))
        assertEquals(FocusBackdropTheme.BRAUN_ORANGE, FocusModeBridge.normalizeTheme(null))

        assertEquals(FocusVisualizerMode.DOT_MATRIX, FocusModeBridge.normalizeVisualizer("dot_matrix"))
        assertEquals(FocusVisualizerMode.KINETIC_HALO, FocusModeBridge.normalizeVisualizer("kinetic_halo"))
        assertEquals(FocusVisualizerMode.GLOW_ORB, FocusModeBridge.normalizeVisualizer("glow_orb"))
        assertEquals(FocusVisualizerMode.EQUALIZER, FocusModeBridge.normalizeVisualizer("equalizer"))
        assertEquals(FocusVisualizerMode.RIPPLE_RING, FocusModeBridge.normalizeVisualizer("ripple_ring"))
        assertEquals(FocusVisualizerMode.HORIZON, FocusModeBridge.normalizeVisualizer("horizon"))
        assertEquals(FocusVisualizerMode.DOT_MATRIX, FocusModeBridge.normalizeVisualizer("bad"))

        assertEquals(FocusTextStyle.SUBTITLES_CHIPS, FocusModeBridge.normalizeTextStyle("subtitles_chips"))
        assertEquals(FocusTextStyle.KARAOKE, FocusModeBridge.normalizeTextStyle("karaoke"))
        assertEquals(FocusTextStyle.TICKER, FocusModeBridge.normalizeTextStyle("ticker"))
        assertEquals(FocusTextStyle.CINEMA, FocusModeBridge.normalizeTextStyle("cinema"))
        assertEquals(FocusTextStyle.SUBTITLES_CHIPS, FocusModeBridge.normalizeTextStyle("invalid"))

        assertEquals(0, FocusModeBridge.normalizeIdleSec(-5))
        assertEquals(0, FocusModeBridge.normalizeIdleSec(0))
        assertEquals(3, FocusModeBridge.normalizeIdleSec(2))
        assertEquals(3, FocusModeBridge.normalizeIdleSec(3))
        assertEquals(5, FocusModeBridge.normalizeIdleSec(5))
        assertEquals(10, FocusModeBridge.normalizeIdleSec(10))
        assertEquals(10, FocusModeBridge.normalizeIdleSec(99))

        assertEquals("Uit", FocusModeBridge.formatIdleSecLabel(0))
        assertEquals("3s", FocusModeBridge.formatIdleSecLabel(3))
        assertEquals("5s", FocusModeBridge.formatIdleSecLabel(5))
        assertEquals("10s", FocusModeBridge.formatIdleSecLabel(10))

        FocusModeBridge.applyPreferences("aurora", "horizon", "cinema", 10)
        val s = FocusModeBridge.state.value
        assertEquals(FocusBackdropTheme.AURORA, s.theme)
        assertEquals(FocusVisualizerMode.HORIZON, s.visualizer)
        assertEquals(FocusTextStyle.CINEMA, s.textStyle)
        assertEquals(10, s.idleSec)
    }

    @Test
    fun autoFocusIdleLogicTriggersOnlyWhenActiveConversationExceedsThreshold() {
        assertFalse(
            FocusModeBridge.shouldAutoLaunchFocus(
                isConversationActive = false,
                isFocusAlreadyActive = false,
                idleSec = 5,
                nowMs = 20_000L,
                lastUserInteractionMs = 1_000L,
            ),
        )
        assertFalse(
            FocusModeBridge.shouldAutoLaunchFocus(
                isConversationActive = true,
                isFocusAlreadyActive = true,
                idleSec = 5,
                nowMs = 20_000L,
                lastUserInteractionMs = 1_000L,
            ),
        )
        assertFalse(
            FocusModeBridge.shouldAutoLaunchFocus(
                isConversationActive = true,
                isFocusAlreadyActive = false,
                idleSec = 0,
                nowMs = 20_000L,
                lastUserInteractionMs = 1_000L,
            ),
        )
        assertFalse(
            FocusModeBridge.shouldAutoLaunchFocus(
                isConversationActive = true,
                isFocusAlreadyActive = false,
                idleSec = 5,
                nowMs = 5_999L,
                lastUserInteractionMs = 1_000L,
            ),
        )
        assertTrue(
            FocusModeBridge.shouldAutoLaunchFocus(
                isConversationActive = true,
                isFocusAlreadyActive = false,
                idleSec = 5,
                nowMs = 6_000L,
                lastUserInteractionMs = 1_000L,
            ),
        )
    }

    @Test
    fun extractIntentChipsAndContextUpdateWorkAndRedactSecrets() {
        val chips = FocusModeBridge.extractIntentChips("Open Gmail en zoek het bericht")
        assertTrue(chips.contains("Openen"))
        assertTrue(chips.contains("Zoeken"))
        assertTrue(chips.contains("Mail"))
        assertTrue(chips.size <= 3)

        assertEquals(emptyList<String>(), FocusModeBridge.extractIntentChips("   "))

        FocusModeBridge.updateContext(
            scopeBadge = "Google AI",
            traceLabel = "gemini-4-neon · fast (AIzaSySecret1234567890)",
            intentChips = listOf("Openen", "Spotify", "Openen"),
        )
        val ctx = FocusModeBridge.state.value
        assertEquals("Google AI", ctx.scopeBadge)
        assertFalse(ctx.traceLabel.contains("AIzaSySecret1234567890"))
        assertEquals(listOf("Openen", "Spotify"), ctx.intentChips)
    }

    @Test
    fun providerSettingsCatalogValidatesVoiceIdAndFormatsAudioFxBadges() {
        assertTrue(ProviderSettingsCatalog.isValidElevenLabsVoiceId(""))
        assertTrue(ProviderSettingsCatalog.isValidElevenLabsVoiceId("JBFqnCBsd6RMkjVDRZzb"))
        assertTrue(ProviderSettingsCatalog.isValidElevenLabsVoiceId("voice_id-1234"))
        assertFalse(ProviderSettingsCatalog.isValidElevenLabsVoiceId("short"))
        assertFalse(ProviderSettingsCatalog.isValidElevenLabsVoiceId("has spaces in id"))
        assertFalse(ProviderSettingsCatalog.isValidElevenLabsVoiceId("bad/slash/id"))

        assertEquals("160% · +4 dB", ProviderSettingsCatalog.formatVolumeBadge(160))
        assertEquals("100% · 0 dB", ProviderSettingsCatalog.formatVolumeBadge(100))
        assertEquals("50% · -6 dB", ProviderSettingsCatalog.formatVolumeBadge(10))
        assertEquals("250% · +8 dB", ProviderSettingsCatalog.formatVolumeBadge(999))

        assertEquals("+2 dB", ProviderSettingsCatalog.formatTrebleBadge(2))
        assertEquals("0 dB", ProviderSettingsCatalog.formatTrebleBadge(0))
        assertEquals("-6 dB", ProviderSettingsCatalog.formatTrebleBadge(-9))

        assertEquals("Uit", ProviderSettingsCatalog.reverbLabel(0))
        assertEquals("Klein", ProviderSettingsCatalog.reverbLabel(1))
        assertEquals("Hal", ProviderSettingsCatalog.reverbLabel(2))
        assertEquals("Studio", ProviderSettingsCatalog.reverbLabel(3))
    }
}
