package app.loft.android.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoftLogTest {
    @Test
    fun redactsApiKeysBearerTokensQueryAndHeaderSecrets() {
        val raw =
            "GET https://example.com?key=AIzaSyTest1234567890&x=1 " +
                "Authorization: Bearer my_secret_token " +
                "sk-proj-abcdef123456 " +
                "x-goog-api-key: raw_header_secret_999 " +
                "xi-api-key: el_secret_key_777"
        val clean = LoftLog.sanitize(raw)
        assertFalse(clean.contains("AIzaSyTest"))
        assertFalse(clean.contains("my_secret_token"))
        assertFalse(clean.contains("sk-proj-abcdef"))
        assertFalse(clean.contains("raw_header_secret_999"))
        assertFalse(clean.contains("el_secret_key_777"))
        assertTrue(clean.contains("[REDACTED]"))
    }

    @Test
    fun filtersEntriesByVerbosityAcrossBasisProAndNerd() {
        val entries = listOf(
            LogEntry(1L, LogLevel.TRACE, "net", "payload bytes"),
            LogEntry(2L, LogLevel.DEBUG, "router", "parsed command"),
            LogEntry(3L, LogLevel.INFO, "a11y", "connected"),
            LogEntry(4L, LogLevel.WARN, "guard", "secure window"),
            LogEntry(5L, LogLevel.ERROR, "tier2", "timeout"),
        )

        val basis = LoftLog.filterByVerbosity(entries, LogVerbosity.BASIS)
        assertEquals(listOf(LogLevel.INFO, LogLevel.WARN, LogLevel.ERROR), basis.map { it.level })

        val pro = LoftLog.filterByVerbosity(entries, LogVerbosity.PRO)
        assertEquals(
            listOf(LogLevel.DEBUG, LogLevel.INFO, LogLevel.WARN, LogLevel.ERROR),
            pro.map { it.level },
        )

        val nerd = LoftLog.filterByVerbosity(entries, LogVerbosity.NERD)
        assertEquals(
            listOf(LogLevel.TRACE, LogLevel.DEBUG, LogLevel.INFO, LogLevel.WARN, LogLevel.ERROR),
            nerd.map { it.level },
        )
    }

    @Test
    fun ringBufferRetainsUpTo1500EntriesAndSupportsTraceAndCurrentLogFile() {
        LoftLog.clear()
        LoftLog.configureFileSink(null)
        assertNull(LoftLog.currentLogFile())

        val tempFile = File.createTempFile("loft-log-test-", ".log")
        try {
            LoftLog.configureFileSink(tempFile)
            assertEquals(tempFile, LoftLog.currentLogFile())

            repeat(LoftLog.MAX_ENTRIES + 25) { idx ->
                LoftLog.trace("ring", "entry-$idx")
            }

            val all = LoftLog.snapshot(LoftLog.MAX_ENTRIES + 100)
            assertEquals(LoftLog.MAX_ENTRIES, all.size)
            assertEquals("entry-25", all.first().message)
            assertEquals("entry-${LoftLog.MAX_ENTRIES + 24}", all.last().message)
            assertEquals(LogLevel.TRACE, all.last().level)
        } finally {
            LoftLog.configureFileSink(null)
            LoftLog.clear()
            tempFile.delete()
        }
    }

    @Test
    fun systemInfoSummaryAndExportTextRedactAllSecrets() {
        val header = LoftLog.systemInfoSummary(
            deviceModel = "SM-S918B",
            sdkInt = 37,
            appVersion = "0.9.0",
            profileId = "google-ultra-auto",
            networkMode = "GOOGLE_ULTRA",
            accessibilityConnected = true,
            wakewordPhrase = "Loft",
            wakewordEnabled = true,
        )
        assertTrue(header.contains("SM-S918B"))
        assertTrue(header.contains("SDK 37"))
        assertTrue(header.contains("google-ultra-auto"))
        assertTrue(header.contains("GOOGLE_ULTRA"))
        assertTrue(header.contains("\"Loft\" (enabled)"))

        val rawEntries = listOf(
            LogEntry(
                timestampMs = 1_700_000_000_000L,
                level = LogLevel.INFO,
                tag = "net",
                message = "Calling https://generativelanguage.googleapis.com/ws?key=AIzaSySecretExport12345",
            ),
            LogEntry(
                timestampMs = 1_700_000_001_000L,
                level = LogLevel.ERROR,
                tag = "auth",
                message = "Authorization: Bearer super_secret_export_token",
            ),
        )

        val exported = LoftLog.exportText(
            systemHeader = "$header\nLeak: sk-export-secret123456",
            entries = rawEntries,
        )
        assertTrue(exported.contains("SM-S918B"))
        assertTrue(exported.contains("[INFO] [net]"))
        assertTrue(exported.contains("[ERROR] [auth]"))
        assertFalse(exported.contains("AIzaSySecretExport12345"))
        assertFalse(exported.contains("super_secret_export_token"))
        assertFalse(exported.contains("sk-export-secret123456"))
        assertTrue(exported.contains("[REDACTED]"))
    }

    @Test
    fun loftPrefsScaleSanitizerClampsBoundsAndHandlesNaN() {
        assertEquals(LoftPrefs.DEFAULT_OVERLAY_SCALE, LoftPrefs.sanitizeScale(Float.NaN), 0.0001f)
        assertEquals(LoftPrefs.DEFAULT_OVERLAY_SCALE, LoftPrefs.sanitizeScale(Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(LoftPrefs.MIN_OVERLAY_SCALE, LoftPrefs.sanitizeScale(0.2f), 0.0001f)
        assertEquals(LoftPrefs.MAX_OVERLAY_SCALE, LoftPrefs.sanitizeScale(3.5f), 0.0001f)
        assertEquals(1.25f, LoftPrefs.sanitizeScale(1.25f), 0.0001f)
    }

    @Test
    fun loftPrefsNormalizesTtsEngineWithSafeDefault() {
        assertEquals(LoftPrefs.TTS_OFF, LoftPrefs.normalizeTtsEngine("off"))
        assertEquals(LoftPrefs.TTS_OFF, LoftPrefs.normalizeTtsEngine("  OFF "))
        assertEquals(LoftPrefs.TTS_ANDROID, LoftPrefs.normalizeTtsEngine("android"))
        assertEquals(LoftPrefs.TTS_ELEVENLABS, LoftPrefs.normalizeTtsEngine("ElevenLabs"))
        assertEquals(LoftPrefs.TTS_ANDROID, LoftPrefs.normalizeTtsEngine("unknown"))
        assertEquals(LoftPrefs.TTS_ANDROID, LoftPrefs.normalizeTtsEngine(null))
        assertEquals(LoftPrefs.TTS_ANDROID, LoftPrefs.normalizeTtsEngine("   "))
    }

    @Test
    fun redactsEmailAddressesWhilePreservingPackageNamesAndHosts() {
        val raw = "Gmail inbox for jan.jansen+loft@gmail.com and support@snappcar.nl in com.google.android.gm"
        val clean = LoftLog.sanitize(raw)
        assertFalse(clean.contains("jan.jansen"))
        assertFalse(clean.contains("support@snappcar.nl"))
        assertTrue(clean.contains("[EMAIL]"))
        assertTrue(clean.contains("com.google.android.gm"))

        val exported = LoftLog.exportText(
            systemHeader = "User: test@example.org",
            entries = listOf(LogEntry(1L, LogLevel.INFO, "ui", "Sender: alice@company.nl")),
        )
        assertFalse(exported.contains("test@example.org"))
        assertFalse(exported.contains("alice@company.nl"))
        assertTrue(exported.contains("[EMAIL]"))
    }

    @Test
    fun loftPrefsNormalizesWakewordModeAndFocusIdleSeconds() {
        assertEquals(LoftPrefs.WAKEWORD_OFF, LoftPrefs.normalizeWakewordMode("off"))
        assertEquals(LoftPrefs.WAKEWORD_OFF, LoftPrefs.normalizeWakewordMode(" OFF "))
        assertEquals(LoftPrefs.WAKEWORD_SILENT_VAD, LoftPrefs.normalizeWakewordMode("silent_vad"))
        assertEquals(LoftPrefs.WAKEWORD_CONTINUOUS, LoftPrefs.normalizeWakewordMode("Continuous"))
        assertEquals(LoftPrefs.WAKEWORD_SILENT_VAD, LoftPrefs.normalizeWakewordMode("invalid"))
        assertEquals(LoftPrefs.WAKEWORD_SILENT_VAD, LoftPrefs.normalizeWakewordMode(null))

        assertEquals(0, LoftPrefs.normalizeFocusIdleSec(0))
        assertEquals(3, LoftPrefs.normalizeFocusIdleSec(3))
        assertEquals(5, LoftPrefs.normalizeFocusIdleSec(5))
        assertEquals(10, LoftPrefs.normalizeFocusIdleSec(10))
        assertEquals(LoftPrefs.DEFAULT_FOCUS_IDLE_SEC, LoftPrefs.normalizeFocusIdleSec(7))
        assertEquals(LoftPrefs.DEFAULT_FOCUS_IDLE_SEC, LoftPrefs.normalizeFocusIdleSec(-1))
    }

    @Test
    fun loftPrefsNormalizesAudioFxAndElevenLabsVoiceId() {
        assertEquals(50, LoftPrefs.normalizeAudioVolume(10))
        assertEquals(160, LoftPrefs.normalizeAudioVolume(160))
        assertEquals(250, LoftPrefs.normalizeAudioVolume(400))

        assertEquals(0, LoftPrefs.normalizeBassPercent(-5))
        assertEquals(25, LoftPrefs.normalizeBassPercent(25))
        assertEquals(100, LoftPrefs.normalizeBassPercent(150))

        assertEquals(-6, LoftPrefs.normalizeTrebleDb(-12))
        assertEquals(2, LoftPrefs.normalizeTrebleDb(2))
        assertEquals(6, LoftPrefs.normalizeTrebleDb(15))

        assertEquals(0, LoftPrefs.normalizeReverbPreset(-1))
        assertEquals(2, LoftPrefs.normalizeReverbPreset(2))
        assertEquals(3, LoftPrefs.normalizeReverbPreset(9))

        assertEquals("JBFqnCBsd6RMkjVDRZzb", LoftPrefs.normalizeElevenLabsVoiceId("  JBFqnCBsd6RMkjVDRZzb  "))
        assertEquals("", LoftPrefs.normalizeElevenLabsVoiceId(""))
        assertEquals("", LoftPrefs.normalizeElevenLabsVoiceId("short"))
        assertEquals("", LoftPrefs.normalizeElevenLabsVoiceId("invalid voice!"))
    }

    @Test
    fun loftPrefsUsesBraunNextDefaultsForFocusAndFeedback() {
        assertEquals("braun_orange", LoftPrefs.DEFAULT_FOCUS_THEME)
        assertEquals("dot_matrix", LoftPrefs.DEFAULT_FOCUS_VISUALIZER)
        assertEquals("subtitles_chips", LoftPrefs.DEFAULT_FOCUS_TEXT_STYLE)
        assertFalse(LoftPrefs.DEFAULT_EARCONS_ENABLED)
        assertTrue(LoftPrefs.DEFAULT_HAPTICS_ENABLED)
    }

    @Test
    fun loftPrefsNormalizesAllSixAppThemeIdsWithBraunDefault() {
        assertEquals(LoftPrefs.APP_THEME_A1_EMERALD, LoftPrefs.normalizeAppThemeId("a1_emerald"))
        assertEquals(LoftPrefs.APP_THEME_A2_BRAUN, LoftPrefs.normalizeAppThemeId("a2_braun"))
        assertEquals(LoftPrefs.APP_THEME_A3_COBALT, LoftPrefs.normalizeAppThemeId("  A3_COBALT "))
        assertEquals(LoftPrefs.APP_THEME_A4_AMBER, LoftPrefs.normalizeAppThemeId("a4_amber"))
        assertEquals(LoftPrefs.APP_THEME_A5_NOTHING, LoftPrefs.normalizeAppThemeId("a5_nothing"))
        assertEquals(LoftPrefs.APP_THEME_A6_POLAR, LoftPrefs.normalizeAppThemeId("A6_POLAR"))

        assertEquals(LoftPrefs.APP_THEME_A2_BRAUN, LoftPrefs.normalizeAppThemeId("unknown"))
        assertEquals(LoftPrefs.APP_THEME_A2_BRAUN, LoftPrefs.normalizeAppThemeId(""))
        assertEquals(LoftPrefs.APP_THEME_A2_BRAUN, LoftPrefs.normalizeAppThemeId(null))
    }
}
