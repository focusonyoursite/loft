package app.loft.android.core

import android.content.Context
import android.content.SharedPreferences
import app.loft.android.engine.AddressStyle
import app.loft.android.engine.ReplyLanguage
import app.loft.android.providers.ProfileCatalog

/**
 * Persistent UI, overlay, wakeword, and console preferences backed by SharedPreferences.
 */
class LoftPrefs(context: Context) {
    private val prefs: SharedPreferences =
        (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var selectedProfileId: String
        get() = prefs.getString(KEY_SELECTED_PROFILE_ID, ProfileCatalog.DEFAULT_PROFILE_ID)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: ProfileCatalog.DEFAULT_PROFILE_ID
        set(value) {
            val clean = value.trim().ifEmpty { ProfileCatalog.DEFAULT_PROFILE_ID }
            prefs.edit().putString(KEY_SELECTED_PROFILE_ID, clean).apply()
        }

    var networkModeOverride: NetworkMode?
        get() {
            val raw = prefs.getString(KEY_NETWORK_MODE_OVERRIDE, null) ?: return null
            return NetworkMode.entries.firstOrNull { it.name == raw }
        }
        set(value) {
            prefs.edit().apply {
                if (value == null) {
                    remove(KEY_NETWORK_MODE_OVERRIDE)
                } else {
                    putString(KEY_NETWORK_MODE_OVERRIDE, value.name)
                }
            }.apply()
        }

    var overlayX: Int?
        get() = if (prefs.contains(KEY_OVERLAY_X)) prefs.getInt(KEY_OVERLAY_X, 0) else null
        set(value) {
            prefs.edit().apply {
                if (value == null) {
                    remove(KEY_OVERLAY_X)
                } else {
                    putInt(KEY_OVERLAY_X, value)
                }
            }.apply()
        }

    var overlayY: Int?
        get() = if (prefs.contains(KEY_OVERLAY_Y)) prefs.getInt(KEY_OVERLAY_Y, 0) else null
        set(value) {
            prefs.edit().apply {
                if (value == null) {
                    remove(KEY_OVERLAY_Y)
                } else {
                    putInt(KEY_OVERLAY_Y, value)
                }
            }.apply()
        }

    var overlayScale: Float
        get() = sanitizeScale(prefs.getFloat(KEY_OVERLAY_SCALE, DEFAULT_OVERLAY_SCALE))
        set(value) {
            prefs.edit().putFloat(KEY_OVERLAY_SCALE, sanitizeScale(value)).apply()
        }

    var overlayVisible: Boolean
        get() = prefs.getBoolean(KEY_OVERLAY_VISIBLE, true)
        set(value) {
            prefs.edit().putBoolean(KEY_OVERLAY_VISIBLE, value).apply()
        }

    var wakewordMode: String
        get() {
            val stored = prefs.getString(KEY_WAKEWORD_MODE, null)
            if (stored != null) {
                return normalizeWakewordMode(stored)
            }
            return if (prefs.contains(KEY_WAKEWORD_ENABLED) && !prefs.getBoolean(KEY_WAKEWORD_ENABLED, true)) {
                WAKEWORD_OFF
            } else {
                WAKEWORD_SILENT_VAD
            }
        }
        set(value) {
            val clean = normalizeWakewordMode(value)
            prefs.edit()
                .putString(KEY_WAKEWORD_MODE, clean)
                .putBoolean(KEY_WAKEWORD_ENABLED, clean != WAKEWORD_OFF)
                .apply()
        }

    var wakewordEnabled: Boolean
        get() = wakewordMode != WAKEWORD_OFF
        set(value) {
            if (!value) {
                wakewordMode = WAKEWORD_OFF
            } else if (wakewordMode == WAKEWORD_OFF) {
                wakewordMode = WAKEWORD_SILENT_VAD
            }
        }

    var wakewordPhrase: String
        get() = prefs.getString(KEY_WAKEWORD_PHRASE, DEFAULT_WAKEWORD)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_WAKEWORD
        set(value) {
            val clean = value.trim().ifEmpty { DEFAULT_WAKEWORD }
            prefs.edit().putString(KEY_WAKEWORD_PHRASE, clean).apply()
        }

    var logVerbosity: LogVerbosity
        get() {
            val raw = prefs.getString(KEY_LOG_VERBOSITY, LogVerbosity.PRO.name)
            return LogVerbosity.entries.firstOrNull { it.name == raw } ?: LogVerbosity.PRO
        }
        set(value) {
            prefs.edit().putString(KEY_LOG_VERBOSITY, value.name).apply()
        }

    var onboardingCompleted: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ONBOARDING_COMPLETED, value).apply()
        }

    var customLanBaseUrl: String
        get() = prefs.getString(KEY_CUSTOM_LAN_BASE_URL, "")?.trim().orEmpty()
        set(value) {
            prefs.edit().putString(KEY_CUSTOM_LAN_BASE_URL, value.trim()).apply()
        }

    var ttsEngine: String
        get() = normalizeTtsEngine(prefs.getString(KEY_TTS_ENGINE, TTS_ANDROID))
        set(value) {
            prefs.edit().putString(KEY_TTS_ENGINE, normalizeTtsEngine(value)).apply()
        }

    var focusTheme: String
        get() = prefs.getString(KEY_FOCUS_THEME, DEFAULT_FOCUS_THEME)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_FOCUS_THEME
        set(value) {
            val clean = value.trim().ifEmpty { DEFAULT_FOCUS_THEME }
            prefs.edit().putString(KEY_FOCUS_THEME, clean).apply()
        }

    var focusVisualizer: String
        get() = prefs.getString(KEY_FOCUS_VISUALIZER, DEFAULT_FOCUS_VISUALIZER)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_FOCUS_VISUALIZER
        set(value) {
            val clean = value.trim().ifEmpty { DEFAULT_FOCUS_VISUALIZER }
            prefs.edit().putString(KEY_FOCUS_VISUALIZER, clean).apply()
        }

    var focusTextStyle: String
        get() = prefs.getString(KEY_FOCUS_TEXT_STYLE, DEFAULT_FOCUS_TEXT_STYLE)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_FOCUS_TEXT_STYLE
        set(value) {
            val clean = value.trim().ifEmpty { DEFAULT_FOCUS_TEXT_STYLE }
            prefs.edit().putString(KEY_FOCUS_TEXT_STYLE, clean).apply()
        }

    var focusIdleSec: Int
        get() = normalizeFocusIdleSec(prefs.getInt(KEY_FOCUS_IDLE_SEC, DEFAULT_FOCUS_IDLE_SEC))
        set(value) {
            prefs.edit().putInt(KEY_FOCUS_IDLE_SEC, normalizeFocusIdleSec(value)).apply()
        }

    var audioVolumePercent: Int
        get() = normalizeAudioVolume(prefs.getInt(KEY_AUDIO_VOLUME_PERCENT, DEFAULT_AUDIO_VOLUME_PERCENT))
        set(value) {
            prefs.edit().putInt(KEY_AUDIO_VOLUME_PERCENT, normalizeAudioVolume(value)).apply()
        }

    var audioBassPercent: Int
        get() = normalizeBassPercent(prefs.getInt(KEY_AUDIO_BASS_PERCENT, DEFAULT_AUDIO_BASS_PERCENT))
        set(value) {
            prefs.edit().putInt(KEY_AUDIO_BASS_PERCENT, normalizeBassPercent(value)).apply()
        }

    var audioTrebleDb: Int
        get() = normalizeTrebleDb(prefs.getInt(KEY_AUDIO_TREBLE_DB, DEFAULT_AUDIO_TREBLE_DB))
        set(value) {
            prefs.edit().putInt(KEY_AUDIO_TREBLE_DB, normalizeTrebleDb(value)).apply()
        }

    var audioReverbPreset: Int
        get() = normalizeReverbPreset(prefs.getInt(KEY_AUDIO_REVERB_PRESET, DEFAULT_AUDIO_REVERB_PRESET))
        set(value) {
            prefs.edit().putInt(KEY_AUDIO_REVERB_PRESET, normalizeReverbPreset(value)).apply()
        }

    var elevenLabsVoiceId: String
        get() = normalizeElevenLabsVoiceId(prefs.getString(KEY_ELEVENLABS_VOICE_ID, ""))
        set(value) {
            prefs.edit().putString(KEY_ELEVENLABS_VOICE_ID, normalizeElevenLabsVoiceId(value)).apply()
        }

    var earconsEnabled: Boolean
        get() = prefs.getBoolean(KEY_EARCONS_ENABLED, DEFAULT_EARCONS_ENABLED)
        set(value) {
            prefs.edit().putBoolean(KEY_EARCONS_ENABLED, value).apply()
        }

    var hapticsEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAPTICS_ENABLED, DEFAULT_HAPTICS_ENABLED)
        set(value) {
            prefs.edit().putBoolean(KEY_HAPTICS_ENABLED, value).apply()
        }

    var appThemeId: String
        get() = normalizeAppThemeId(prefs.getString(KEY_APP_THEME_ID, APP_THEME_A2_BRAUN))
        set(value) {
            prefs.edit().putString(KEY_APP_THEME_ID, normalizeAppThemeId(value)).apply()
        }

    var privacyPaused: Boolean
        get() = prefs.getBoolean(KEY_PRIVACY_PAUSED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_PRIVACY_PAUSED, value).apply()
        }

    var replyLanguage: String
        get() = normalizeReplyLanguage(prefs.getString(KEY_REPLY_LANGUAGE, ReplyLanguage.DEFAULT.id))
        set(value) {
            prefs.edit().putString(KEY_REPLY_LANGUAGE, normalizeReplyLanguage(value)).apply()
        }

    var addressStyle: String
        get() = normalizeAddressStyle(prefs.getString(KEY_ADDRESS_STYLE, AddressStyle.DEFAULT.id))
        set(value) {
            prefs.edit().putString(KEY_ADDRESS_STYLE, normalizeAddressStyle(value)).apply()
        }

    var handsFreeEnabled: Boolean
        get() = prefs.getBoolean(KEY_HANDS_FREE_ENABLED, DEFAULT_HANDS_FREE_ENABLED)
        set(value) {
            prefs.edit().putBoolean(KEY_HANDS_FREE_ENABLED, value).apply()
        }

    var autoSwitchMode: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SWITCH_MODE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_SWITCH_MODE, value).apply()
        }

    var syncPaired: Boolean
        get() = prefs.getBoolean(KEY_SYNC_PAIRED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_SYNC_PAIRED, value).apply()
        }

    var syncMode: String
        get() = normalizeSyncMode(prefs.getString(KEY_SYNC_MODE, SYNC_MODE_LAN))
        set(value) {
            prefs.edit().putString(KEY_SYNC_MODE, normalizeSyncMode(value)).apply()
        }

    var syncWebDavUrl: String
        get() = prefs.getString(KEY_SYNC_WEBDAV_URL, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_SYNC_WEBDAV_URL, value.trim().take(240)).apply()
        }

    var syncWebDavUser: String
        get() = prefs.getString(KEY_SYNC_WEBDAV_USER, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_SYNC_WEBDAV_USER, value.trim().take(120)).apply()
        }

    var syncFileUri: String
        get() = prefs.getString(KEY_SYNC_FILE_URI, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_SYNC_FILE_URI, value.trim().take(512)).apply()
        }

    var syncGdriveClientId: String
        get() = prefs.getString(KEY_SYNC_GDRIVE_CLIENT_ID, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_SYNC_GDRIVE_CLIENT_ID, value.trim().take(200)).apply()
        }

    companion object {
        const val PREFS_NAME = "loft_ui_prefs"
        const val DEFAULT_HANDS_FREE_ENABLED = true
        const val DEFAULT_WAKEWORD = "Loft"
        const val DEFAULT_OVERLAY_SCALE = 1.0f
        const val MIN_OVERLAY_SCALE = 0.75f
        const val MAX_OVERLAY_SCALE = 1.60f

        const val WAKEWORD_OFF = "off"
        const val WAKEWORD_SILENT_VAD = "silent_vad"
        const val WAKEWORD_CONTINUOUS = "continuous"

        const val TTS_OFF = "off"
        const val TTS_ANDROID = "android"
        const val TTS_ELEVENLABS = "elevenlabs"

        const val DEFAULT_FOCUS_THEME = "braun_orange"
        const val DEFAULT_FOCUS_VISUALIZER = "dot_matrix"
        const val DEFAULT_FOCUS_TEXT_STYLE = "subtitles_chips"
        const val DEFAULT_FOCUS_IDLE_SEC = 5
        val ALLOWED_FOCUS_IDLE_SECS: Set<Int> = setOf(0, 3, 5, 10)

        const val DEFAULT_EARCONS_ENABLED = false
        const val DEFAULT_HAPTICS_ENABLED = true

        const val APP_THEME_A1_EMERALD = "a1_emerald"
        const val APP_THEME_A2_BRAUN = "a2_braun"
        const val APP_THEME_A3_COBALT = "a3_cobalt"
        const val APP_THEME_A4_AMBER = "a4_amber"
        const val APP_THEME_A5_NOTHING = "a5_nothing"
        const val APP_THEME_A6_POLAR = "a6_polar"
        val ALLOWED_APP_THEME_IDS: Set<String> = setOf(
            APP_THEME_A1_EMERALD,
            APP_THEME_A2_BRAUN,
            APP_THEME_A3_COBALT,
            APP_THEME_A4_AMBER,
            APP_THEME_A5_NOTHING,
            APP_THEME_A6_POLAR,
        )

        const val DEFAULT_AUDIO_VOLUME_PERCENT = 160
        const val MIN_AUDIO_VOLUME_PERCENT = 50
        const val MAX_AUDIO_VOLUME_PERCENT = 250
        const val DEFAULT_AUDIO_BASS_PERCENT = 25
        const val DEFAULT_AUDIO_TREBLE_DB = 2
        const val DEFAULT_AUDIO_REVERB_PRESET = 0

        private val ELEVENLABS_VOICE_ID_REGEX = Regex("^[a-zA-Z0-9_-]{8,64}$")

        private const val KEY_SELECTED_PROFILE_ID = "selected_profile_id"
        private const val KEY_NETWORK_MODE_OVERRIDE = "network_mode_override"
        private const val KEY_OVERLAY_X = "overlay_x"
        private const val KEY_OVERLAY_Y = "overlay_y"
        private const val KEY_OVERLAY_SCALE = "overlay_scale"
        private const val KEY_OVERLAY_VISIBLE = "overlay_visible"
        private const val KEY_WAKEWORD_MODE = "wakeword_mode"
        private const val KEY_WAKEWORD_ENABLED = "wakeword_enabled"
        private const val KEY_WAKEWORD_PHRASE = "wakeword_phrase"
        private const val KEY_LOG_VERBOSITY = "log_verbosity"
        private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
        private const val KEY_CUSTOM_LAN_BASE_URL = "custom_lan_base_url"
        private const val KEY_TTS_ENGINE = "tts_engine"
        private const val KEY_FOCUS_THEME = "focus_theme"
        private const val KEY_FOCUS_VISUALIZER = "focus_visualizer"
        private const val KEY_FOCUS_TEXT_STYLE = "focus_text_style"
        private const val KEY_FOCUS_IDLE_SEC = "focus_idle_sec"
        private const val KEY_AUDIO_VOLUME_PERCENT = "audio_volume_percent"
        private const val KEY_AUDIO_BASS_PERCENT = "audio_bass_percent"
        private const val KEY_AUDIO_TREBLE_DB = "audio_treble_db"
        private const val KEY_AUDIO_REVERB_PRESET = "audio_reverb_preset"
        private const val KEY_ELEVENLABS_VOICE_ID = "elevenlabs_voice_id"
        private const val KEY_EARCONS_ENABLED = "earcons_enabled"
        private const val KEY_HAPTICS_ENABLED = "haptics_enabled"
        const val KEY_PRIVACY_PAUSED = "privacy_paused"
        const val KEY_REPLY_LANGUAGE = "reply_language"
        const val KEY_ADDRESS_STYLE = "address_style"
        const val KEY_HANDS_FREE_ENABLED = "hands_free_enabled"
        const val KEY_SYNC_PAIRED = "sync_paired"
        const val KEY_AUTO_SWITCH_MODE = "auto_switch_mode"
        const val KEY_SYNC_MODE = "sync_mode"
        const val KEY_SYNC_WEBDAV_URL = "sync_webdav_url"
        const val KEY_SYNC_WEBDAV_USER = "sync_webdav_user"
        const val KEY_SYNC_FILE_URI = "sync_file_uri"
        const val KEY_SYNC_GDRIVE_CLIENT_ID = "sync_gdrive_client_id"
        const val SYNC_MODE_OFF = "off"
        const val SYNC_MODE_LAN = "lan"
        const val SYNC_MODE_GDRIVE = "gdrive"
        const val SYNC_MODE_WEBDAV = "webdav"
        const val SYNC_MODE_FILE = "file"
        private const val KEY_APP_THEME_ID = "app_theme_id"

        fun normalizeSyncMode(raw: String?): String = when (raw?.trim()?.lowercase()) {
            SYNC_MODE_OFF -> SYNC_MODE_OFF
            SYNC_MODE_GDRIVE -> SYNC_MODE_GDRIVE
            SYNC_MODE_WEBDAV -> SYNC_MODE_WEBDAV
            SYNC_MODE_FILE -> SYNC_MODE_FILE
            else -> SYNC_MODE_LAN
        }

        fun normalizeReplyLanguage(raw: String?): String = ReplyLanguage.fromId(raw).id

        fun normalizeAddressStyle(raw: String?): String = AddressStyle.fromId(raw).id

        fun normalizeAppThemeId(raw: String?): String {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return if (clean in ALLOWED_APP_THEME_IDS) clean else APP_THEME_A2_BRAUN
        }

        fun normalizeWakewordMode(raw: String?): String = when (raw?.trim()?.lowercase()) {
            WAKEWORD_OFF -> WAKEWORD_OFF
            WAKEWORD_CONTINUOUS -> WAKEWORD_CONTINUOUS
            else -> WAKEWORD_SILENT_VAD
        }

        fun normalizeFocusIdleSec(raw: Int): Int {
            return if (raw in ALLOWED_FOCUS_IDLE_SECS) raw else DEFAULT_FOCUS_IDLE_SEC
        }

        fun normalizeTtsEngine(raw: String?): String = when (raw?.trim()?.lowercase()) {
            TTS_OFF -> TTS_OFF
            TTS_ELEVENLABS -> TTS_ELEVENLABS
            else -> TTS_ANDROID
        }

        fun normalizeAudioVolume(raw: Int): Int =
            raw.coerceIn(MIN_AUDIO_VOLUME_PERCENT, MAX_AUDIO_VOLUME_PERCENT)

        fun normalizeBassPercent(raw: Int): Int = raw.coerceIn(0, 100)

        fun normalizeTrebleDb(raw: Int): Int = raw.coerceIn(-6, 6)

        fun normalizeReverbPreset(raw: Int): Int = raw.coerceIn(0, 3)

        fun normalizeElevenLabsVoiceId(raw: String?): String {
            val clean = raw?.trim().orEmpty()
            if (clean.isEmpty()) return ""
            return if (ELEVENLABS_VOICE_ID_REGEX.matches(clean)) clean else ""
        }

        internal fun sanitizeScale(scale: Float): Float {
            if (!scale.isFinite()) return DEFAULT_OVERLAY_SCALE
            return scale.coerceIn(MIN_OVERLAY_SCALE, MAX_OVERLAY_SCALE)
        }
    }
}
