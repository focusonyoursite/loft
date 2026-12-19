package app.loft.android

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.projection.MediaProjectionManager
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.loft.android.core.AndroidKeystoreVault
import app.loft.android.core.LoftLog
import app.loft.android.core.LoftPrefs
import app.loft.android.core.LogVerbosity
import app.loft.android.core.MemorySyncCrypto
import app.loft.android.core.NetworkGate
import app.loft.android.core.NetworkMode
import app.loft.android.core.PairingPayload
import app.loft.android.engine.SpeechDiagnostics
import app.loft.android.providers.ChatCompletionsClient
import app.loft.android.providers.ProfileCatalog
import app.loft.android.providers.ProviderProfile
import app.loft.android.service.ControlOwner
import app.loft.android.service.ServiceBridge
import app.loft.android.service.ServiceStatus
import app.loft.android.service.TurboLiveProjectionService
import app.loft.android.service.UiTreeFilter
import app.loft.android.ui.ConsoleLogCard
import app.loft.android.ui.ConsoleSystemInfo
import app.loft.android.ui.FocusModeActivity
import app.loft.android.ui.FocusModeBridge
import app.loft.android.ui.LoftCard
import app.loft.android.ui.LoftMetricTile
import app.loft.android.ui.LoftPrimaryButton
import app.loft.android.ui.LoftSecondaryButton
import app.loft.android.ui.LoftSectionHeader
import app.loft.android.ui.LoftSegmentedControl
import app.loft.android.ui.LoftStatusPill
import app.loft.android.ui.OnboardingChecklistState
import app.loft.android.ui.OnboardingScreen
import app.loft.android.ui.ProviderSettingsCatalog
import app.loft.android.ui.ProviderSettingsSheet
import app.loft.android.ui.theme.LoftAppTheme
import app.loft.android.ui.theme.LoftPalettes
import app.loft.android.ui.theme.LoftTheme
import app.loft.android.ui.theme.LoftTokens
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val chatClient = ChatCompletionsClient()
    private val showDiagnosticsState = mutableStateOf(false)
    private val showProviderSettingsState = mutableStateOf(false)
    private val pendingPairingState = mutableStateOf<PairingPayload?>(null)
    private val accessibilityEnabledInSystemState = mutableStateOf(false)
    private val overlayVisibleState = mutableStateOf(true)
    private val privacyPausedState = mutableStateOf(false)
    private val batteryUnrestrictedState = mutableStateOf(false)
    private val microphoneGrantedState = mutableStateOf(false)
    private val speechServiceNeedingMicState = mutableStateOf<String?>(null)
    private val storedKeyStatusState = mutableStateOf<Map<String, Boolean>>(emptyMap())
    private val selectedProfileIdState = mutableStateOf(ProfileCatalog.DEFAULT_PROFILE_ID)
    private val appThemeIdState = mutableStateOf(LoftPrefs.APP_THEME_A2_BRAUN)
    private val networkModeOverrideState = mutableStateOf<NetworkMode?>(null)
    private val customLanBaseUrlState = mutableStateOf("")
    private val ttsEngineState = mutableStateOf(LoftPrefs.TTS_ANDROID)
    private val audioVolumePercentState = mutableIntStateOf(ProviderSettingsCatalog.DEFAULT_VOLUME_PERCENT)
    private val audioBassPercentState = mutableIntStateOf(ProviderSettingsCatalog.DEFAULT_BASS_PERCENT)
    private val audioTrebleDbState = mutableIntStateOf(ProviderSettingsCatalog.DEFAULT_TREBLE_DB)
    private val audioReverbPresetState = mutableIntStateOf(ProviderSettingsCatalog.DEFAULT_REVERB_PRESET)
    private val earconsEnabledState = mutableStateOf(false)
    private val hapticsEnabledState = mutableStateOf(true)
    private val elevenLabsVoiceIdState = mutableStateOf("")
    private val wakewordModeState = mutableStateOf(LoftPrefs.WAKEWORD_SILENT_VAD)
    private val wakewordEnabledState = mutableStateOf(true)
    private val wakewordPhraseState = mutableStateOf(LoftPrefs.DEFAULT_WAKEWORD)
    private val focusIdleSecState = mutableIntStateOf(5)
    private val logVerbosityState = mutableStateOf(LogVerbosity.PRO)
    private val logSaveFeedbackState = mutableStateOf<String?>(null)
    private val logRefreshTickState = mutableIntStateOf(0)

    private lateinit var vault: AndroidKeystoreVault
    private lateinit var prefs: LoftPrefs
    private var rawPrefs: SharedPreferences? = null
    private var quitReceiver: BroadcastReceiver? = null
    private var pendingExportPayload: String = ""
    private var pendingExportFilename: String = "loft-android.log"

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (!::prefs.isInitialized) return@OnSharedPreferenceChangeListener
        when (key) {
            "app_theme_id" -> appThemeIdState.value = prefs.appThemeId
            "overlay_visible" -> overlayVisibleState.value = prefs.overlayVisible
            LoftPrefs.KEY_PRIVACY_PAUSED -> privacyPausedState.value = prefs.privacyPaused
            "tts_engine" -> ttsEngineState.value = prefs.ttsEngine
            "custom_lan_base_url" -> customLanBaseUrlState.value = prefs.customLanBaseUrl
            "audio_volume_percent" -> audioVolumePercentState.intValue = prefs.audioVolumePercent
            "audio_bass_percent" -> audioBassPercentState.intValue = prefs.audioBassPercent
            "audio_treble_db" -> audioTrebleDbState.intValue = prefs.audioTrebleDb
            "audio_reverb_preset" -> audioReverbPresetState.intValue = prefs.audioReverbPreset
            "earcons_enabled" -> earconsEnabledState.value = prefs.earconsEnabled
            "haptics_enabled" -> hapticsEnabledState.value = prefs.hapticsEnabled
            "elevenlabs_voice_id" -> elevenLabsVoiceIdState.value = prefs.elevenLabsVoiceId
            "wakeword_mode", "wakeword_enabled" -> {
                wakewordModeState.value = prefs.wakewordMode
                wakewordEnabledState.value = prefs.wakewordEnabled
            }
            "focus_idle_sec" -> focusIdleSecState.intValue = prefs.focusIdleSec
        }
    }

    private val requestMicrophoneLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        microphoneGrantedState.value = granted
        LoftLog.info("perm", "RECORD_AUDIO permission granted=$granted")
        logRefreshTickState.intValue++
    }

    private val saveLogDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        writeExportToUri(uri)
    }

    private val pickSyncFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (_: Throwable) {
            // Provider may omit persistable grants; still store URI for current session.
        }
        prefs.syncFileUri = uri.toString()
        LoftLog.info("sync", "Selected shared sync file URI")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        LoftLog.configureFileSink(File(filesDir, "loft-android.log"))
        LoftLog.info("main", "Loft Android started (SDK ${Build.VERSION.SDK_INT}, ${Build.MODEL})")

        vault = AndroidKeystoreVault(applicationContext)
        prefs = LoftPrefs(applicationContext)

        selectedProfileIdState.value = ProfileCatalog.resolve(prefs.selectedProfileId).id
        appThemeIdState.value = prefs.appThemeId
        networkModeOverrideState.value = prefs.networkModeOverride
        customLanBaseUrlState.value = prefs.customLanBaseUrl
        ttsEngineState.value = prefs.ttsEngine
        audioVolumePercentState.intValue = prefs.audioVolumePercent
        audioBassPercentState.intValue = prefs.audioBassPercent
        audioTrebleDbState.intValue = prefs.audioTrebleDb
        audioReverbPresetState.intValue = prefs.audioReverbPreset
        earconsEnabledState.value = prefs.earconsEnabled
        hapticsEnabledState.value = prefs.hapticsEnabled
        elevenLabsVoiceIdState.value = prefs.elevenLabsVoiceId
        wakewordModeState.value = prefs.wakewordMode
        wakewordEnabledState.value = prefs.wakewordEnabled
        wakewordPhraseState.value = prefs.wakewordPhrase
        focusIdleSecState.intValue = prefs.focusIdleSec
        logVerbosityState.value = prefs.logVerbosity
        overlayVisibleState.value = prefs.overlayVisible
        privacyPausedState.value = prefs.privacyPaused

        rawPrefs = applicationContext.getSharedPreferences(LoftPrefs.PREFS_NAME, Context.MODE_PRIVATE).also {
            it.registerOnSharedPreferenceChangeListener(prefsListener)
        }
        registerQuitReceiver()
        ServiceBridge.currentService()?.onUserReopenedApp()

        refreshDeviceStates()

        val openDiagnosticsExtra = intent?.getBooleanExtra(EXTRA_OPEN_DIAGNOSTICS, false) == true
        showDiagnosticsState.value = openDiagnosticsExtra ||
            ServiceBridge.status.value.connected ||
            accessibilityEnabledInSystemState.value ||
            prefs.onboardingCompleted
        handlePairingIntent(intent)

        setContent {
            val appThemeId by appThemeIdState
            val activeAppTheme = LoftAppTheme.fromId(appThemeId)
            val activePalette = LoftPalettes.forTheme(activeAppTheme)

            SideEffect {
                try {
                    window.decorView.setBackgroundColor(activePalette.canvas.toArgb())
                    val controller = WindowInsetsControllerCompat(window, window.decorView)
                    controller.isAppearanceLightStatusBars = activeAppTheme.isLight
                    controller.isAppearanceLightNavigationBars = activeAppTheme.isLight
                } catch (_: Throwable) {
                    // Ignore window controller errors on non-standard hosts.
                }
            }

            LoftTheme(appTheme = activeAppTheme) {
                val status by ServiceBridge.status.collectAsState()
                val speechDiag by SpeechDiagnostics.state.collectAsState()
                val showDiagnostics by showDiagnosticsState
                val showProviderSettings by showProviderSettingsState
                val pendingPairing by pendingPairingState
                val accessibilityEnabled = status.connected || accessibilityEnabledInSystemState.value
                val overlayVisible by overlayVisibleState
                val privacyPaused by privacyPausedState
                val selectedProfileId by selectedProfileIdState
                val networkModeOverride by networkModeOverrideState
                val customLanBaseUrl by customLanBaseUrlState
                val ttsEngine by ttsEngineState
                val audioVolumePercent by audioVolumePercentState
                val audioBassPercent by audioBassPercentState
                val audioTrebleDb by audioTrebleDbState
                val audioReverbPreset by audioReverbPresetState
                val earconsEnabled by earconsEnabledState
                val hapticsEnabled by hapticsEnabledState
                val elevenLabsVoiceId by elevenLabsVoiceIdState
                val storedKeys by storedKeyStatusState
                val wakewordMode by wakewordModeState
                val wakewordEnabled by wakewordEnabledState
                val wakewordPhrase by wakewordPhraseState
                val focusIdleSec by focusIdleSecState
                val logVerbosity by logVerbosityState
                val activeProfile = ProfileCatalog.resolve(selectedProfileId)
                val effectiveNetworkMode = networkModeOverride ?: activeProfile.networkMode
                val effectiveSpeechServiceNeedingMic = speechDiag.speechServicePackage
                    ?.takeIf { speechDiag.speechServiceNeedsMic }
                    ?: speechServiceNeedingMicState.value

                if (showDiagnostics) {
                    LoftDashboardScreen(
                        activeAppTheme = activeAppTheme,
                        activeProfile = activeProfile,
                        effectiveNetworkMode = effectiveNetworkMode,
                        storedKeyCount = storedKeys.values.count { it },
                        hasGoogleKey = storedKeys["google"] == true,
                        customLanBaseUrl = customLanBaseUrl,
                        ttsEngine = ttsEngine,
                        audioVolumePercent = audioVolumePercent,
                        audioBassPercent = audioBassPercent,
                        audioTrebleDb = audioTrebleDb,
                        audioReverbPreset = audioReverbPreset,
                        accessibilityEnabled = accessibilityEnabled,
                        overlayVisible = overlayVisible,
                        privacyPaused = privacyPaused,
                        batteryUnrestricted = batteryUnrestrictedState.value,
                        microphoneGranted = microphoneGrantedState.value,
                        speechServiceNeedingMic = effectiveSpeechServiceNeedingMic,
                        wakewordMode = wakewordMode,
                        wakewordEnabled = wakewordEnabled,
                        wakewordPhrase = wakewordPhrase,
                        focusIdleSec = focusIdleSec,
                        logVerbosity = logVerbosity,
                        appVersion = readAppVersion(),
                        externalLogTick = logRefreshTickState.intValue,
                        saveStatusMessage = logSaveFeedbackState.value,
                        onBackToOnboarding = { showDiagnosticsState.value = false },
                        onAppThemeChange = { nextThemeId ->
                            prefs.appThemeId = nextThemeId
                            appThemeIdState.value = prefs.appThemeId
                            LoftLog.info("theme", "App theme switched to ${prefs.appThemeId}")
                            logRefreshTickState.intValue++
                        },
                        onOpenProviderSettings = {
                            refreshStoredKeys()
                            showProviderSettingsState.value = true
                        },
                        onToggleOverlayVisible = {
                            val next = !prefs.overlayVisible
                            prefs.overlayVisible = next
                            overlayVisibleState.value = next
                            LoftLog.info("overlay", "Dashboard toggled overlayVisible=$next")
                            logRefreshTickState.intValue++
                        },
                        onPrivacyPauseToggle = { paused ->
                            prefs.privacyPaused = paused
                            privacyPausedState.value = paused
                            ServiceBridge.currentService()?.setPrivacyPaused(paused)
                            LoftLog.info("privacy", "Dashboard set privacyPaused=$paused")
                            logRefreshTickState.intValue++
                        },
                        onQuitLoft = {
                            LoftLog.info("privacy", "Dashboard requested clean Loft quit (Accessibility stays ON)")
                            val svc = ServiceBridge.currentService()
                            if (svc != null) {
                                svc.quitLoft()
                            } else {
                                finishLoftTask()
                            }
                        },
                        onOpenAppInfo = ::openAppInfoSettings,
                        onOpenAccessibility = ::openAccessibilitySettings,
                        onOpenBattery = ::openBatterySettings,
                        onRequestMicrophone = ::requestMicrophonePermission,
                        onOpenSpeechServiceSettings = ::openPackageAppInfoSettings,
                        onProfileSelected = { profileId ->
                            val resolved = ProfileCatalog.resolve(profileId)
                            prefs.selectedProfileId = resolved.id
                            prefs.networkModeOverride = null
                            selectedProfileIdState.value = resolved.id
                            networkModeOverrideState.value = null
                            LoftLog.info(
                                "profile",
                                "Selected profile=${resolved.id} (${resolved.networkMode.name})",
                            )
                            logRefreshTickState.intValue++
                        },
                        onModeSelected = { selected ->
                            prefs.networkModeOverride = selected
                            networkModeOverrideState.value = selected
                            val check = NetworkGate.evaluate(
                                activeProfile.defaultEndpoint,
                                selected,
                            )
                            LoftLog.info("net-gate", "Mode=${selected.name}: ${check.reason}")
                            logRefreshTickState.intValue++
                        },
                        onWakewordModeChange = { nextMode ->
                            prefs.wakewordMode = nextMode
                            wakewordModeState.value = prefs.wakewordMode
                            wakewordEnabledState.value = prefs.wakewordEnabled
                            LoftLog.info("wakeword", "Wakeword mode set to ${prefs.wakewordMode}")
                            logRefreshTickState.intValue++
                        },
                        onOpenFocusMode = { openFocusMode() },
                        onTtsEngineChange = { nextEngine ->
                            prefs.ttsEngine = nextEngine
                            ttsEngineState.value = prefs.ttsEngine
                            LoftLog.info("tts", "TTS engine set to ${prefs.ttsEngine}")
                            logRefreshTickState.intValue++
                        },
                        onVerbosityChange = { next ->
                            prefs.logVerbosity = next
                            logVerbosityState.value = next
                            LoftLog.debug("log", "Console verbosity set to ${next.name}")
                            logRefreshTickState.intValue++
                        },
                        onSaveLog = { exportPayload -> launchLogSave(exportPayload) },
                        onShareLog = { exportPayload -> shareLogPayload(exportPayload) },
                        onCopyLog = { exportPayload -> copyLogToClipboard(exportPayload) },
                    )

                    if (showProviderSettings) {
                        ProviderSettingsSheet(
                            appThemeId = appThemeId,
                            selectedProfileId = selectedProfileId,
                            autoSwitchMode = prefs.autoSwitchMode,
                            onQuickModeSelect = { targetId ->
                                val target = ProfileCatalog.resolve(targetId)
                                prefs.selectedProfileId = target.id
                                selectedProfileIdState.value = target.id
                                if (target.id != "local-private") {
                                    prefs.replyLanguage = "nl"
                                    prefs.addressStyle = "direct"
                                }
                                prefs.networkModeOverride = null
                                networkModeOverrideState.value = null
                                LoftLog.info("profile", "Quick mode switched to ${target.id}")
                                logRefreshTickState.intValue++
                            },
                            onAutoSwitchToggle = { enabled ->
                                prefs.autoSwitchMode = enabled
                                app.loft.android.core.LoftMemoryStore(File(filesDir, "loft-memory.json")).setPref("autoSwitch", enabled)
                                LoftLog.info("profile", "Auto-switch (Live<->Fast) enabled=$enabled")
                                logRefreshTickState.intValue++
                            },
                            customLanBaseUrl = customLanBaseUrl,
                            pendingPairing = pendingPairing,
                            onPendingPairingConsumed = { pendingPairingState.value = null },
                            onPickSyncFile = {
                                pickSyncFileLauncher.launch(arrayOf("application/json", "application/octet-stream", "*/*"))
                            },
                            ttsEngine = ttsEngine,
                            audioVolumePercent = audioVolumePercent,
                            audioBassPercent = audioBassPercent,
                            audioTrebleDb = audioTrebleDb,
                            audioReverbPreset = audioReverbPreset,
                            earconsEnabled = earconsEnabled,
                            hapticsEnabled = hapticsEnabled,
                            elevenLabsVoiceId = elevenLabsVoiceId,
                            storedKeyStatus = storedKeys,
                            onAppThemeChange = { nextThemeId ->
                                prefs.appThemeId = nextThemeId
                                appThemeIdState.value = prefs.appThemeId
                                app.loft.android.core.LoftMemoryStore(File(filesDir, "loft-memory.json")).setPref("appThemeId", prefs.appThemeId)
                                LoftLog.info("theme", "App theme switched to ${prefs.appThemeId}")
                                logRefreshTickState.intValue++
                            },
                            onSaveLanBaseUrl = { url ->
                                prefs.customLanBaseUrl = url
                                customLanBaseUrlState.value = prefs.customLanBaseUrl
                                LoftLog.info(
                                    "lan",
                                    if (prefs.customLanBaseUrl.isBlank()) {
                                        "Cleared custom LAN Server URL"
                                    } else {
                                        "Updated custom LAN Server URL"
                                    },
                                )
                                logRefreshTickState.intValue++
                            },
                            onTtsEngineChange = { nextEngine ->
                                prefs.ttsEngine = nextEngine
                                ttsEngineState.value = prefs.ttsEngine
                                LoftLog.info("tts", "TTS engine set to ${prefs.ttsEngine}")
                                logRefreshTickState.intValue++
                            },
                            onAudioVolumeChange = { nextVolume ->
                                prefs.audioVolumePercent = nextVolume
                                audioVolumePercentState.intValue = prefs.audioVolumePercent
                            },
                            onAudioBassChange = { nextBass ->
                                prefs.audioBassPercent = nextBass
                                audioBassPercentState.intValue = prefs.audioBassPercent
                            },
                            onAudioTrebleChange = { nextTreble ->
                                prefs.audioTrebleDb = nextTreble
                                audioTrebleDbState.intValue = prefs.audioTrebleDb
                            },
                            onAudioReverbChange = { nextReverb ->
                                prefs.audioReverbPreset = nextReverb
                                audioReverbPresetState.intValue = prefs.audioReverbPreset
                                LoftLog.debug("audio-fx", "Reverb preset=${prefs.audioReverbPreset}")
                            },
                            onEarconsToggle = { enabled ->
                                prefs.earconsEnabled = enabled
                                earconsEnabledState.value = prefs.earconsEnabled
                                LoftLog.info("feedback", "Sonic earcons enabled=${prefs.earconsEnabled}")
                                logRefreshTickState.intValue++
                            },
                            onHapticsToggle = { enabled ->
                                prefs.hapticsEnabled = enabled
                                hapticsEnabledState.value = prefs.hapticsEnabled
                                LoftLog.info("feedback", "Haptic rhythms enabled=${prefs.hapticsEnabled}")
                                logRefreshTickState.intValue++
                            },
                            onResetAudioFx = {
                                prefs.audioVolumePercent = ProviderSettingsCatalog.DEFAULT_VOLUME_PERCENT
                                prefs.audioBassPercent = ProviderSettingsCatalog.DEFAULT_BASS_PERCENT
                                prefs.audioTrebleDb = ProviderSettingsCatalog.DEFAULT_TREBLE_DB
                                prefs.audioReverbPreset = ProviderSettingsCatalog.DEFAULT_REVERB_PRESET
                                audioVolumePercentState.intValue = prefs.audioVolumePercent
                                audioBassPercentState.intValue = prefs.audioBassPercent
                                audioTrebleDbState.intValue = prefs.audioTrebleDb
                                audioReverbPresetState.intValue = prefs.audioReverbPreset
                                LoftLog.info("audio-fx", "Reset audio FX to defaults")
                                logRefreshTickState.intValue++
                            },
                            onTestVoice = {
                                LoftLog.info(
                                    "audio-fx",
                                    "Testing voice (engine=${prefs.ttsEngine}, vol=${prefs.audioVolumePercent}%, bass=${prefs.audioBassPercent}%, treble=${prefs.audioTrebleDb}dB, reverb=${prefs.audioReverbPreset})",
                                )
                                ServiceBridge.speakTestPhrase(TEST_VOICE_PHRASE)
                                logRefreshTickState.intValue++
                            },
                            onSaveElevenLabsVoiceId = { voiceId ->
                                prefs.elevenLabsVoiceId = voiceId
                                elevenLabsVoiceIdState.value = prefs.elevenLabsVoiceId
                                app.loft.android.core.LoftMemoryStore(File(filesDir, "loft-memory.json")).setPref("elevenLabsVoiceId", prefs.elevenLabsVoiceId)
                                LoftLog.info(
                                    "tts",
                                    if (prefs.elevenLabsVoiceId.isBlank()) {
                                        "Reset ElevenLabs Voice ID to default"
                                    } else {
                                        "Updated ElevenLabs Voice ID"
                                    },
                                )
                                logRefreshTickState.intValue++
                            },
                            onSaveProviderKey = { providerId, rawKey ->
                                vault.saveKey(providerId, rawKey)
                                refreshStoredKeys()
                                logRefreshTickState.intValue++
                            },
                            onDeleteProviderKey = { providerId ->
                                vault.deleteKey(providerId)
                                refreshStoredKeys()
                                logRefreshTickState.intValue++
                            },
                            onDismiss = { showProviderSettingsState.value = false },
                        )
                    }
                } else {
                    OnboardingScreen(
                        initialKeyPresent = storedKeys["google"] == true,
                        initialProfileId = selectedProfileId,
                        checklist = OnboardingChecklistState(
                            restrictedSettingsAcknowledged = accessibilityEnabled,
                            accessibilityEnabled = accessibilityEnabled,
                            batteryUnrestricted = batteryUnrestrictedState.value,
                            microphoneGranted = microphoneGrantedState.value,
                        ),
                        wakewordEnabled = wakewordEnabled,
                        wakewordPhrase = wakewordPhrase,
                        onWakewordToggle = { enabled ->
                            prefs.wakewordEnabled = enabled
                            wakewordModeState.value = prefs.wakewordMode
                            wakewordEnabledState.value = prefs.wakewordEnabled
                            LoftLog.info("wakeword", "Wakeword \"${prefs.wakewordPhrase}\" enabled=$enabled (mode=${prefs.wakewordMode})")
                        },
                        onVerifyKey = { candidate ->
                            chatClient.verifyGoogleKey(candidate, effectiveNetworkMode)
                        },
                        onSaveKey = { verifiedKey ->
                            vault.saveKey("google", verifiedKey)
                            refreshStoredKeys()
                        },
                        onProfileSelected = { profileId ->
                            val resolved = ProfileCatalog.resolve(profileId)
                            prefs.selectedProfileId = resolved.id
                            prefs.networkModeOverride = null
                            selectedProfileIdState.value = resolved.id
                            networkModeOverrideState.value = null
                            LoftLog.info(
                                "profile",
                                "Selected profile=${resolved.id} (${resolved.networkMode.name})",
                            )
                        },
                        onStartLoft = { profileId ->
                            val resolved = ProfileCatalog.resolve(profileId)
                            prefs.selectedProfileId = resolved.id
                            prefs.onboardingCompleted = true
                            selectedProfileIdState.value = resolved.id
                            LoftLog.info("main", "Starting Loft with profile=${resolved.id}")
                            if (!ServiceBridge.status.value.connected) {
                                openAccessibilitySettings()
                            } else {
                                showDiagnosticsState.value = true
                            }
                        },
                        onOpenAppInfo = ::openAppInfoSettings,
                        onOpenAccessibility = ::openAccessibilitySettings,
                        onOpenBattery = ::openBatterySettings,
                        onRequestMicrophone = ::requestMicrophonePermission,
                        onOpenDiagnostics = {
                            prefs.onboardingCompleted = true
                            showDiagnosticsState.value = true
                        },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ServiceBridge.currentService()?.onUserReopenedApp()
        refreshDeviceStates()
    }

    override fun onDestroy() {
        unregisterQuitReceiver()
        rawPrefs?.unregisterOnSharedPreferenceChangeListener(prefsListener)
        rawPrefs = null
        super.onDestroy()
    }

    private fun registerQuitReceiver() {
        if (quitReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == ACTION_LOFT_QUIT) {
                    finishLoftTask()
                }
            }
        }
        try {
            ContextCompat.registerReceiver(
                this,
                receiver,
                IntentFilter(ACTION_LOFT_QUIT),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            quitReceiver = receiver
        } catch (t: Throwable) {
            LoftLog.warn("main", "Could not register quit receiver: ${t.javaClass.simpleName}")
        }
    }

    private fun unregisterQuitReceiver() {
        val receiver = quitReceiver ?: return
        quitReceiver = null
        try {
            unregisterReceiver(receiver)
        } catch (_: Throwable) {
            // Receiver may already be unregistered.
        }
    }

    private fun finishLoftTask() {
        try {
            finishAndRemoveTask()
        } catch (_: Throwable) {
            finishAffinity()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_DIAGNOSTICS, false)) {
            showDiagnosticsState.value = true
        }
        handlePairingIntent(intent)
    }

    private fun handlePairingIntent(intent: Intent?) {
        val payload = MemorySyncCrypto.parsePairingUri(intent?.dataString) ?: return
        pendingPairingState.value = payload
        showDiagnosticsState.value = true
        showProviderSettingsState.value = true
        LoftLog.info("sync", "Pairing QR opened for ${payload.host}:${payload.port}")
    }

    private fun refreshDeviceStates() {
        accessibilityEnabledInSystemState.value = isLoftAccessibilityEnabledInSystem()
        val powerManager = getSystemService(PowerManager::class.java)
        batteryUnrestrictedState.value = try {
            powerManager?.isIgnoringBatteryOptimizations(packageName) == true
        } catch (_: Throwable) {
            false
        }
        microphoneGrantedState.value = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        speechServiceNeedingMicState.value = detectSpeechServiceNeedingMic()
        refreshStoredKeys()
        if (::prefs.isInitialized) {
            selectedProfileIdState.value = ProfileCatalog.resolve(prefs.selectedProfileId).id
            appThemeIdState.value = prefs.appThemeId
            networkModeOverrideState.value = prefs.networkModeOverride
            customLanBaseUrlState.value = prefs.customLanBaseUrl
            ttsEngineState.value = prefs.ttsEngine
            audioVolumePercentState.intValue = prefs.audioVolumePercent
            audioBassPercentState.intValue = prefs.audioBassPercent
            audioTrebleDbState.intValue = prefs.audioTrebleDb
            audioReverbPresetState.intValue = prefs.audioReverbPreset
            earconsEnabledState.value = prefs.earconsEnabled
            hapticsEnabledState.value = prefs.hapticsEnabled
            elevenLabsVoiceIdState.value = prefs.elevenLabsVoiceId
            wakewordModeState.value = prefs.wakewordMode
            wakewordEnabledState.value = prefs.wakewordEnabled
            wakewordPhraseState.value = prefs.wakewordPhrase
            focusIdleSecState.intValue = prefs.focusIdleSec
            logVerbosityState.value = prefs.logVerbosity
            overlayVisibleState.value = prefs.overlayVisible
            privacyPausedState.value = prefs.privacyPaused
        }
    }

    private fun refreshStoredKeys() {
        if (!::vault.isInitialized) return
        storedKeyStatusState.value = ProviderSettingsCatalog.keySpecs.associate { spec ->
            spec.id to vault.hasKey(spec.id)
        }
    }

    private fun isLoftAccessibilityEnabledInSystem(): Boolean {
        val managerEnabled = try {
            val am = getSystemService(AccessibilityManager::class.java)
            am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                ?.any { info ->
                    val svc = info.resolveInfo?.serviceInfo
                    svc?.packageName == packageName ||
                        info.id.contains("LoftAccessibilityService", ignoreCase = true)
                } == true
        } catch (_: Throwable) {
            false
        }
        if (managerEnabled) return true

        return try {
            val enabledRaw = Settings.Secure.getString(
                contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty()
            enabledRaw.split(':').any { entry ->
                val trimmed = entry.trim()
                trimmed.equals("$packageName/app.loft.android.service.LoftAccessibilityService", ignoreCase = true) ||
                    trimmed.equals("$packageName/.service.LoftAccessibilityService", ignoreCase = true)
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun readAppVersion(): String = try {
        val info = packageManager.getPackageInfo(packageName, 0)
        info.versionName ?: "0.9.0"
    } catch (_: Throwable) {
        "0.9.0"
    }

    private fun launchLogSave(exportPayload: String) {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val filename = "loft-android-$stamp.log"
        pendingExportPayload = exportPayload
        pendingExportFilename = filename
        try {
            saveLogDocumentLauncher.launch(filename)
        } catch (_: Throwable) {
            saveExportToFallbackFile(filename, exportPayload)
        }
    }

    private fun writeExportToUri(uri: Uri) {
        try {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(pendingExportPayload.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            val displayName = resolveDisplayName(uri) ?: pendingExportFilename
            logSaveFeedbackState.value = "Opgeslagen: $displayName"
            LoftLog.info("log-export", "Saved console log to $displayName")
            logRefreshTickState.intValue++
        } catch (t: Throwable) {
            LoftLog.warn("log-export", "SAF save failed (${t.javaClass.simpleName}); using app storage")
            saveExportToFallbackFile(pendingExportFilename, pendingExportPayload)
        }
    }

    private fun saveExportToFallbackFile(filename: String, payload: String) {
        try {
            val target = File(filesDir, filename)
            target.writeText(payload, Charsets.UTF_8)
            logSaveFeedbackState.value = "Opgeslagen: ${target.name}"
            LoftLog.info("log-export", "Saved console log to app storage: ${target.name}")
            logRefreshTickState.intValue++
        } catch (t: Throwable) {
            logSaveFeedbackState.value = "Opslaan mislukt: ${t.javaClass.simpleName}"
            LoftLog.error("log-export", "Failed to save log file: ${t.javaClass.simpleName}")
        }
    }

    private fun resolveDisplayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (_: Throwable) {
        null
    }

    private fun shareLogPayload(exportPayload: String) {
        try {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Loft Android Console Log")
                putExtra(Intent.EXTRA_TEXT, exportPayload)
            }
            startActivity(Intent.createChooser(sendIntent, "Deel Loft console log"))
            LoftLog.debug("log-export", "Opened share sheet for console log (${exportPayload.length} chars)")
        } catch (t: Throwable) {
            LoftLog.warn("log-export", "Could not open share sheet: ${t.javaClass.simpleName}")
        }
    }

    private fun copyLogToClipboard(exportPayload: String) {
        try {
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("Loft Console Log", exportPayload))
            LoftLog.debug("log-export", "Copied console log to clipboard (${exportPayload.length} chars)")
        } catch (t: Throwable) {
            LoftLog.warn("log-export", "Clipboard copy failed: ${t.javaClass.simpleName}")
        }
    }

    private fun requestMicrophonePermission() {
        if (microphoneGrantedState.value) {
            LoftLog.info("perm", "RECORD_AUDIO already granted")
            return
        }
        requestMicrophoneLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun openAppInfoSettings() {
        openPackageAppInfoSettings(packageName)
    }

    private fun openPackageAppInfoSettings(targetPackage: String) {
        val cleanPkg = targetPackage.trim()
        if (cleanPkg.isEmpty()) return
        openSettingsIntent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", cleanPkg, null),
        )
    }

    private fun detectSpeechServiceNeedingMic(): String? = try {
        val raw = Settings.Secure.getString(contentResolver, "voice_recognition_service").orEmpty().trim()
        val pkg = raw.substringBefore('/').trim()
        if (pkg.isEmpty() || pkg == packageName) {
            null
        } else {
            val granted = packageManager.checkPermission(Manifest.permission.RECORD_AUDIO, pkg) ==
                PackageManager.PERMISSION_GRANTED
            if (granted) null else pkg
        }
    } catch (_: Throwable) {
        null
    }

    private fun openAccessibilitySettings() {
        openSettingsIntent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    }

    private fun openBatterySettings() {
        openSettingsIntent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    }

    private fun openFocusMode() {
        try {
            if (::prefs.isInitialized) {
                FocusModeBridge.applyPreferences(
                    themeId = prefs.focusTheme,
                    visualizerId = prefs.focusVisualizer,
                    textStyleId = prefs.focusTextStyle,
                    idleSec = prefs.focusIdleSec,
                )
            }
            val intent = Intent(this, FocusModeActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
        } catch (t: Throwable) {
            LoftLog.warn("focus", "Could not open FocusModeActivity: ${t.javaClass.simpleName}")
        }
    }

    private fun openSettingsIntent(action: String, data: Uri? = null) {
        try {
            val intent = Intent(action).apply {
                if (data != null) setData(data)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (t: Throwable) {
            LoftLog.warn("settings", "Could not open $action: ${t.message}")
        }
    }

    companion object {
        const val EXTRA_OPEN_DIAGNOSTICS = "app.loft.android.OPEN_DIAGNOSTICS"
        const val ACTION_LOFT_QUIT = "app.loft.android.ACTION_QUIT_APP"
        private const val TEST_VOICE_PHRASE =
            "Loft klinkt nu zo. Volume, bas, treble en galm staan ingesteld."
    }
}

private sealed interface UiTreeProbeState {
    data object Idle : UiTreeProbeState
    data object Loading : UiTreeProbeState
    data class Success(
        val nodeCount: Int,
        val packageName: String,
        val elapsedMs: Long,
        val topLabels: List<String>,
    ) : UiTreeProbeState

    data class SelfForegroundHint(val elapsedMs: Long) : UiTreeProbeState
    data class Error(val message: String) : UiTreeProbeState
}

@Composable
private fun LoftDashboardScreen(
    activeAppTheme: LoftAppTheme,
    activeProfile: ProviderProfile,
    effectiveNetworkMode: NetworkMode,
    storedKeyCount: Int,
    hasGoogleKey: Boolean,
    customLanBaseUrl: String,
    ttsEngine: String,
    audioVolumePercent: Int,
    audioBassPercent: Int,
    audioTrebleDb: Int,
    audioReverbPreset: Int,
    accessibilityEnabled: Boolean,
    overlayVisible: Boolean,
    privacyPaused: Boolean,
    batteryUnrestricted: Boolean,
    microphoneGranted: Boolean,
    speechServiceNeedingMic: String?,
    wakewordMode: String,
    wakewordEnabled: Boolean,
    wakewordPhrase: String,
    focusIdleSec: Int,
    logVerbosity: LogVerbosity,
    appVersion: String,
    externalLogTick: Int,
    saveStatusMessage: String?,
    onBackToOnboarding: () -> Unit,
    onAppThemeChange: (String) -> Unit,
    onOpenProviderSettings: () -> Unit,
    onToggleOverlayVisible: () -> Unit,
    onPrivacyPauseToggle: (Boolean) -> Unit,
    onQuitLoft: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenBattery: () -> Unit,
    onRequestMicrophone: () -> Unit,
    onOpenSpeechServiceSettings: (String) -> Unit,
    onProfileSelected: (String) -> Unit,
    onModeSelected: (NetworkMode) -> Unit,
    onWakewordModeChange: (String) -> Unit,
    onOpenFocusMode: () -> Unit,
    onTtsEngineChange: (String) -> Unit,
    onVerbosityChange: (LogVerbosity) -> Unit,
    onSaveLog: (String) -> Unit,
    onShareLog: (String) -> Unit,
    onCopyLog: (String) -> Unit,
) {
    val status by ServiceBridge.status.collectAsState()
    var logTick by remember { mutableIntStateOf(0) }
    var probeState by remember { mutableStateOf<UiTreeProbeState>(UiTreeProbeState.Idle) }
    val logs = remember(logTick, externalLogTick, status) { LoftLog.snapshot(1500) }
    val scope = rememberCoroutineScope()

    val runtime = remember(logTick, externalLogTick) { Runtime.getRuntime() }
    val heapUsedMb = remember(logTick, externalLogTick) {
        ((runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L)).coerceAtLeast(1L)
    }
    val heapMaxMb = remember {
        (runtime.maxMemory() / (1024L * 1024L)).coerceAtLeast(1L)
    }

    val systemInfo = ConsoleSystemInfo(
        deviceModel = Build.MODEL ?: "Android",
        sdkInt = Build.VERSION.SDK_INT,
        appVersion = appVersion,
        heapUsedMb = heapUsedMb,
        heapMaxMb = heapMaxMb,
        profileName = activeProfile.name,
        profileId = activeProfile.id,
        networkMode = effectiveNetworkMode,
        accessibilityConnected = accessibilityEnabled,
        wakewordPhrase = wakewordPhrase,
        wakewordEnabled = wakewordEnabled,
        perfSummary = ServiceBridge.currentService()?.perfChipText(),
    )

    val buildExportText: () -> String = {
        val filtered = LoftLog.filterByVerbosity(LoftLog.snapshot(1500), logVerbosity)
        LoftLog.exportText(systemInfo.toExportHeader(), filtered)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(LoftTokens.Canvas, LoftTokens.SurfaceBottom),
                ),
            )
            .safeDrawingPadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            DashboardHeroHeader(
                isConnected = accessibilityEnabled,
                privacyPaused = privacyPaused,
                onBackToOnboarding = onBackToOnboarding,
            )

            ThemeQuickStrip(
                activeTheme = activeAppTheme,
                onSelectTheme = { theme -> onAppThemeChange(theme.id) },
            )

            if (privacyPaused) {
                PrivacyPausedBannerCard(
                    onResumeLoft = { onPrivacyPauseToggle(false) },
                )
            }

            TurboLiveStreamCard(
                privacyPaused = privacyPaused,
            )

            HeroStatusControlCard(
                status = status,
                activeProfile = activeProfile,
                effectiveNetworkMode = effectiveNetworkMode,
                accessibilityEnabled = accessibilityEnabled,
                overlayVisible = overlayVisible,
                privacyPaused = privacyPaused,
                probeState = probeState,
                onToggleOverlayVisible = onToggleOverlayVisible,
                onPrivacyPauseToggle = onPrivacyPauseToggle,
                onQuitLoft = onQuitLoft,
                onRefreshTree = {
                    if (probeState is UiTreeProbeState.Loading) return@HeroStatusControlCard
                    probeState = UiTreeProbeState.Loading
                    scope.launch {
                        val startedAt = SystemClock.elapsedRealtime()
                        val snap = ServiceBridge.snapshotUiTree()
                        val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(1L)
                        probeState = when {
                            snap == null -> {
                                LoftLog.warn("ui-tree", "AccessibilityService niet verbonden")
                                UiTreeProbeState.Error("AccessibilityService is niet verbonden.")
                            }
                            snap.isSecure -> {
                                LoftLog.info("ui-tree", "Snapshot geblokkeerd: FLAG_SECURE (${snap.packageName})")
                                UiTreeProbeState.Error("Actief scherm is beveiligd (FLAG_SECURE) en wordt bewust geblokkeerd.")
                            }
                            snap.nodes.isEmpty() &&
                                (snap.packageName.isBlank() || snap.packageName == UiTreeFilter.SELF_PACKAGE) -> {
                                LoftLog.debug("ui-tree", "Self-foreground snapshot (${elapsedMs}ms); filtered for safety")
                                UiTreeProbeState.SelfForegroundHint(elapsedMs)
                            }
                            else -> {
                                val topLabels = snap.nodes
                                    .map { node -> node.text.ifBlank { node.contentDescription } }
                                    .map { it.trim() }
                                    .filter { it.isNotEmpty() }
                                    .distinct()
                                    .take(5)
                                LoftLog.info(
                                    "ui-tree",
                                    "Snapshot ${snap.packageName}: ${snap.nodes.size} nodes in ${elapsedMs}ms",
                                )
                                UiTreeProbeState.Success(
                                    nodeCount = snap.nodes.size,
                                    packageName = snap.packageName.ifBlank { "actieve app" },
                                    elapsedMs = elapsedMs,
                                    topLabels = topLabels,
                                )
                            }
                        }
                        logTick++
                    }
                },
            )

            SmartSetupCard(
                accessibilityEnabled = accessibilityEnabled,
                batteryUnrestricted = batteryUnrestricted,
                microphoneGranted = microphoneGranted,
                onOpenAppInfo = onOpenAppInfo,
                onOpenAccessibility = onOpenAccessibility,
                onOpenBattery = onOpenBattery,
                onRequestMicrophone = onRequestMicrophone,
            )

            VoiceAndTtsCard(
                wakewordMode = wakewordMode,
                wakewordPhrase = wakewordPhrase,
                focusIdleSec = focusIdleSec,
                ttsEngine = ttsEngine,
                audioVolumePercent = audioVolumePercent,
                audioBassPercent = audioBassPercent,
                audioTrebleDb = audioTrebleDb,
                audioReverbPreset = audioReverbPreset,
                microphoneGranted = microphoneGranted,
                speechServiceNeedingMic = speechServiceNeedingMic,
                onWakewordModeChange = onWakewordModeChange,
                onOpenFocusMode = onOpenFocusMode,
                onOpenAudioSettings = onOpenProviderSettings,
                onTtsEngineChange = onTtsEngineChange,
                onRequestMicrophone = onRequestMicrophone,
                onOpenSpeechServiceSettings = onOpenSpeechServiceSettings,
            )

            AiProfilePrivacyCard(
                activeProfile = activeProfile,
                storedKeyCount = storedKeyCount,
                hasGoogleKey = hasGoogleKey,
                customLanBaseUrl = customLanBaseUrl,
                networkMode = effectiveNetworkMode,
                onOpenProviderSettings = onOpenProviderSettings,
                onProfileSelected = { profileId ->
                    onProfileSelected(profileId)
                    logTick++
                },
                onModeSelected = { selected ->
                    onModeSelected(selected)
                    logTick++
                },
            )

            ConsoleLogCard(
                entries = logs,
                verbosity = logVerbosity,
                systemInfo = systemInfo,
                saveStatusMessage = saveStatusMessage,
                onVerbosityChange = { next ->
                    onVerbosityChange(next)
                    logTick++
                },
                onSaveLog = { onSaveLog(buildExportText()) },
                onShareLog = { onShareLog(buildExportText()) },
                onCopyLog = { onCopyLog(buildExportText()) },
                onRefresh = { logTick++ },
                onClear = {
                    LoftLog.clear()
                    logTick++
                },
            )

            // Calm architectural footer
            Text(
                text = "Loft Android v$appVersion · BYOK · Privacy-first",
                style = MaterialTheme.typography.bodySmall,
                color = LoftTokens.Text3,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 18.dp),
            )
        }
    }
}

@Composable
private fun DashboardHeroHeader(
    isConnected: Boolean,
    privacyPaused: Boolean,
    onBackToOnboarding: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_loft_mark),
            contentDescription = "Loft",
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(11.dp)),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Loft",
                style = MaterialTheme.typography.titleLarge,
                color = LoftTokens.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${Build.MODEL} · SDK ${Build.VERSION.SDK_INT}",
                style = MaterialTheme.typography.bodySmall,
                color = LoftTokens.Text3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val pillLabel = when {
            privacyPaused -> "Gepauzeerd"
            isConnected -> "Actief"
            else -> "Uit"
        }
        val pillDot = when {
            privacyPaused -> LoftTokens.Warn
            isConnected -> LoftTokens.Ok
            else -> LoftTokens.Warn
        }
        val pillBorder = when {
            privacyPaused -> LoftTokens.Warn
            isConnected -> LoftTokens.OkHairline
            else -> LoftTokens.Hairline
        }
        val pillFill = when {
            privacyPaused -> LoftTokens.WarnSoft
            isConnected -> LoftTokens.OkSoft
            else -> LoftTokens.Fill
        }
        LoftStatusPill(
            label = pillLabel,
            dotColor = pillDot,
            pulsing = isConnected && !privacyPaused,
            borderColor = pillBorder,
            fillColor = pillFill,
        )
        TextButton(onClick = onBackToOnboarding) {
            Text(
                text = "Instellen",
                style = MaterialTheme.typography.labelMedium,
                color = LoftTokens.Ice,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun PrivacyPausedBannerCard(
    onResumeLoft: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = LoftTokens.WarnSoft,
        border = BorderStroke(1.25.dp, LoftTokens.Warn),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(LoftTokens.Warn),
                )
                Text(
                    text = "Privacy-pauze actief · Alle sensoren uit",
                    style = MaterialTheme.typography.titleSmall,
                    color = LoftTokens.Text,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                text = "Microfoon, wakeword, spraakuitvoer, schermopname en UI-lezen staan volledig geblokkeerd totdat je Loft hervat.",
                style = MaterialTheme.typography.bodySmall,
                color = LoftTokens.Text2,
            )
            LoftPrimaryButton(
                text = "Hervat Loft",
                onClick = onResumeLoft,
                useEmerald = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ThemeQuickStrip(
    activeTheme: LoftAppTheme,
    onSelectTheme: (LoftAppTheme) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LoftAppTheme.entries.forEach { theme ->
            val selected = theme == activeTheme
            Surface(
                onClick = { onSelectTheme(theme) },
                shape = RoundedCornerShape(999.dp),
                color = if (selected) LoftTokens.OrangeSoft else LoftTokens.Card,
                border = BorderStroke(
                    width = if (selected) 1.25.dp else 1.dp,
                    color = if (selected) theme.previewAccent else LoftTokens.Hairline,
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(theme.previewBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(theme.previewAccent),
                        )
                    }
                    Text(
                        text = "${theme.code} ${theme.label}",
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) LoftTokens.Text else LoftTokens.Text2,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

@Composable
private fun TurboLiveStreamCard(
    privacyPaused: Boolean,
) {
    val context = LocalContext.current
    val turboActive by TurboLiveProjectionService.active.collectAsState()
    val consentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK && result.data != null && !privacyPaused) {
            TurboLiveProjectionService.start(context, result.resultCode, result.data!!)
        }
    }

    LoftCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (turboActive) "Turbo Live actief (2–4 fps)" else "Turbo Live (opt-in)",
                    color = LoftTokens.Text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (turboActive) {
                        "Diff-gestuurde MediaProjection stroomt live frames."
                    } else {
                        "Standaard: takeScreenshot + FrameDiff (0 popups). Zet aan voor snellere 2–4 fps stream."
                    },
                    color = LoftTokens.Text2,
                    fontSize = 12.sp,
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            LoftSecondaryButton(
                text = if (turboActive) "Stop" else "Start",
                onClick = {
                    if (turboActive) {
                        TurboLiveProjectionService.stop(context)
                    } else if (!privacyPaused) {
                        val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
                        if (mgr != null) {
                            consentLauncher.launch(mgr.createScreenCaptureIntent())
                        }
                    }
                },
                enabled = !privacyPaused || turboActive,
            )
        }
    }
}

@Composable
private fun HeroStatusControlCard(
    status: ServiceStatus,
    activeProfile: ProviderProfile,
    effectiveNetworkMode: NetworkMode,
    accessibilityEnabled: Boolean,
    overlayVisible: Boolean,
    privacyPaused: Boolean,
    probeState: UiTreeProbeState,
    onToggleOverlayVisible: () -> Unit,
    onPrivacyPauseToggle: (Boolean) -> Unit,
    onQuitLoft: () -> Unit,
    onRefreshTree: () -> Unit,
) {
    var traceExpanded by rememberSaveable { mutableStateOf(false) }

    val activeAppLabel = when {
        status.isSecureWindow -> "FLAG_SECURE"
        status.activePackage.isBlank() -> "Stand-by"
        status.activePackage == UiTreeFilter.SELF_PACKAGE -> "Loft"
        else -> status.activePackage.substringAfterLast('.')
    }
    val statusPillLabel = when {
        status.owner == ControlOwner.LOFT -> "Loft actief"
        status.connected -> "Verbonden"
        accessibilityEnabled -> "Ingeschakeld"
        else -> "Uitgeschakeld"
    }
    val (scopeLabel, scopeDot) = when (effectiveNetworkMode) {
        NetworkMode.AIR_GAPPED -> "100% Lokaal" to LoftTokens.Ok
        NetworkMode.LOCAL_ONLY -> "Alleen toestel" to LoftTokens.Ok
        NetworkMode.LAN_ONLY -> "LAN Server" to LoftTokens.Ice
        NetworkMode.GOOGLE_ULTRA -> "Google AI" to LoftTokens.SignalOrange
        NetworkMode.FULL_CLOUD -> "Cloud" to LoftTokens.Ice
    }
    val traceSummary = status.lastTrace.ifBlank {
        "${activeProfile.id} · ${activeProfile.model} · ${effectiveNetworkMode.name.lowercase()}"
    }

    LoftCard(
        accentBorder = accessibilityEnabled,
        elevated = true,
    ) {
        LoftSectionHeader(
            eyebrow = "BEDIENING",
            title = "Scherm & Guard",
            trailing = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LoftStatusPill(
                        label = statusPillLabel,
                        dotColor = if (accessibilityEnabled) LoftTokens.Ok else LoftTokens.Warn,
                        pulsing = status.connected,
                        borderColor = if (accessibilityEnabled) LoftTokens.OkHairline else LoftTokens.Hairline,
                    )
                    // S4 "Waarom dit?" Trace Dot (ⓘ)
                    Surface(
                        onClick = { traceExpanded = !traceExpanded },
                        shape = CircleShape,
                        color = if (traceExpanded) LoftTokens.OrangeSoft else LoftTokens.Fill,
                        border = BorderStroke(
                            1.dp,
                            if (traceExpanded) LoftTokens.SignalOrange else LoftTokens.Hairline,
                        ),
                        modifier = Modifier.size(28.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "i",
                                color = if (traceExpanded) LoftTokens.Ice else LoftTokens.Text2,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.5.sp,
                            )
                        }
                    }
                }
            },
        )

        // S3 Scoped Context Chip row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LoftStatusPill(
                label = scopeLabel,
                dotColor = scopeDot,
                borderColor = LoftTokens.Hairline,
                fillColor = LoftTokens.Well,
            )
            Text(
                text = if (traceExpanded) "Trace open" else "Tik op ⓘ voor \"Waarom dit?\"",
                style = MaterialTheme.typography.bodySmall,
                color = LoftTokens.Text3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (traceExpanded) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = LoftTokens.Terminal,
                border = BorderStroke(1.dp, LoftTokens.HairlineAccent),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = "WAAROM DIT? · ROUTING TRACE",
                        style = MaterialTheme.typography.labelSmall,
                        color = LoftTokens.Ice,
                    )
                    Text(
                        text = traceSummary,
                        color = LoftTokens.Text,
                        fontSize = 12.5.sp,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LoftMetricTile(
                label = "Actieve app",
                value = activeAppLabel,
                valueColor = if (status.isSecureWindow) LoftTokens.Stop else LoftTokens.Text,
                accentDotColor = if (status.isSecureWindow) LoftTokens.Stop else LoftTokens.Ice,
                modifier = Modifier.weight(1f),
            )
            LoftMetricTile(
                label = "Model",
                value = activeProfile.model,
                accentDotColor = LoftTokens.SignalEmerald,
                modifier = Modifier.weight(1f),
            )
        }

        if (accessibilityEnabled) {
            Text(
                text = if (overlayVisible) {
                    "Zwevende balk zichtbaar · wissel via de toegankelijkheidsknop zonder Loft uit te zetten."
                } else {
                    "Zwevende balk verborgen · tik op Toon balk of de toegankelijkheidsknop."
                },
                style = MaterialTheme.typography.bodySmall,
                color = LoftTokens.Text2,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LoftPrimaryButton(
                text = if (probeState is UiTreeProbeState.Loading) "Lezen…" else "Test UI-tree",
                onClick = onRefreshTree,
                enabled = !privacyPaused,
                loading = probeState is UiTreeProbeState.Loading,
                useEmerald = true,
                modifier = Modifier.weight(1f),
            )
            LoftSecondaryButton(
                text = if (overlayVisible) "Verberg balk" else "Toon balk",
                onClick = onToggleOverlayVisible,
                enabled = accessibilityEnabled,
                accent = accessibilityEnabled && !overlayVisible,
                modifier = Modifier.weight(1f),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LoftSecondaryButton(
                text = if (privacyPaused) "Hervat Loft" else "Privacy-pauze",
                onClick = { onPrivacyPauseToggle(!privacyPaused) },
                accent = privacyPaused,
                modifier = Modifier.weight(1f),
            )
            LoftSecondaryButton(
                text = "Sluit Loft",
                onClick = onQuitLoft,
                modifier = Modifier.weight(1f),
            )
        }

        when (probeState) {
            UiTreeProbeState.Idle -> Unit
            UiTreeProbeState.Loading -> {
                Text(
                    text = "UI-tree wordt uitgelezen…",
                    style = MaterialTheme.typography.bodySmall,
                    color = LoftTokens.Ice,
                )
            }
            is UiTreeProbeState.Success -> {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = LoftTokens.Well,
                    border = BorderStroke(1.dp, LoftTokens.HairlineAccent),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "✓ ${probeState.nodeCount} elementen gelezen (${probeState.packageName}) · ${probeState.elapsedMs} ms",
                            color = LoftTokens.Ok,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        if (probeState.topLabels.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                probeState.topLabels.forEach { label ->
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = LoftTokens.Fill,
                                        border = BorderStroke(1.dp, LoftTokens.Hairline),
                                    ) {
                                        Text(
                                            text = label.take(28),
                                            color = LoftTokens.Text2,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            is UiTreeProbeState.SelfForegroundHint -> {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = LoftTokens.Well,
                    border = BorderStroke(1.dp, LoftTokens.Hairline),
                ) {
                    Text(
                        text = "UI-tree actief (${probeState.elapsedMs} ms) · Loft filtert eigen vensters voor veiligheid. Test via de zwevende balk boven een andere app.",
                        color = LoftTokens.Ice,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
            is UiTreeProbeState.Error -> {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = LoftTokens.WarnSoft,
                    border = BorderStroke(1.dp, LoftTokens.Warn),
                ) {
                    Text(
                        text = probeState.message,
                        color = LoftTokens.Warn,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SmartSetupCard(
    accessibilityEnabled: Boolean,
    batteryUnrestricted: Boolean,
    microphoneGranted: Boolean,
    onOpenAppInfo: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenBattery: () -> Unit,
    onRequestMicrophone: () -> Unit,
) {
    var restrictedTapped by rememberSaveable { mutableStateOf(false) }
    val step1Done = accessibilityEnabled || restrictedTapped
    val allComplete = step1Done && accessibilityEnabled && batteryUnrestricted && microphoneGranted
    var expandedWhenComplete by rememberSaveable { mutableStateOf(false) }

    if (allComplete && !expandedWhenComplete) {
        Surface(
            onClick = { expandedWhenComplete = true },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = LoftTokens.OkSoft,
            border = BorderStroke(1.dp, LoftTokens.OkHairline),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(LoftTokens.Ok),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("✓", color = LoftTokens.OnLight, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                Text(
                    text = "Alle systeemrechten in orde",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    color = LoftTokens.Text,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "Toon",
                    style = MaterialTheme.typography.labelMedium,
                    color = LoftTokens.Ok,
                )
            }
        }
        return
    }

    LoftCard {
        LoftSectionHeader(
            eyebrow = "SYSTEEMRECHTEN",
            title = "Samsung One UI / Android 17",
            trailing = if (allComplete) {
                {
                    TextButton(onClick = { expandedWhenComplete = false }) {
                        Text("Inklappen", color = LoftTokens.Ice, fontSize = 13.sp)
                    }
                }
            } else {
                null
            },
        )

        DashboardChecklistRow(
            stepNumber = "1",
            title = "App-info · Beperkte instellingen",
            subtitle = "Alleen zichtbaar als Android een sideloaded APK blokkeert (niet bij ADB of zodra toegestaan).",
            done = step1Done,
            pendingLabel = "Open",
            onClick = {
                restrictedTapped = true
                onOpenAppInfo()
            },
        )
        HorizontalDivider(color = LoftTokens.Hairline)
        DashboardChecklistRow(
            stepNumber = "2",
            title = "Toegankelijkheid inschakelen",
            subtitle = "Zet de hoofd-Loft-schakelaar permanent aan. De sneltoets verbergt of toont alleen de balk.",
            done = accessibilityEnabled,
            pendingLabel = "Nodig",
            onClick = onOpenAccessibility,
        )
        HorizontalDivider(color = LoftTokens.Hairline)
        DashboardChecklistRow(
            stepNumber = "3",
            title = "Batterij op Onbeperkt",
            subtitle = "Voorkomt dat One UI de zwevende balk op de achtergrond stopt.",
            done = batteryUnrestricted,
            pendingLabel = "Aanbevolen",
            onClick = onOpenBattery,
        )
        HorizontalDivider(color = LoftTokens.Hairline)
        DashboardChecklistRow(
            stepNumber = "4",
            title = "Microfoonpermissie",
            subtitle = "Nodig voor spraakopdrachten en hands-free wakeword \"Loft\".",
            done = microphoneGranted,
            pendingLabel = "Nodig",
            onClick = onRequestMicrophone,
        )
    }
}

@Composable
private fun DashboardChecklistRow(
    stepNumber: String,
    title: String,
    subtitle: String,
    done: Boolean,
    pendingLabel: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        color = Color.Transparent,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (done) 0.58f else 1f)
                .padding(vertical = 8.dp, horizontal = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(if (done) LoftTokens.Ok else LoftTokens.Fill),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (done) "✓" else stepNumber,
                    color = if (done) LoftTokens.OnLight else LoftTokens.Text,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = LoftTokens.Text,
                    textDecoration = if (done) TextDecoration.LineThrough else TextDecoration.None,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = LoftTokens.Text2,
                )
            }
            LoftStatusPill(
                label = if (done) "Klaar" else pendingLabel,
                dotColor = if (done) LoftTokens.Ok else LoftTokens.Warn,
            )
        }
    }
}

@Composable
private fun VoiceAndTtsCard(
    wakewordMode: String,
    wakewordPhrase: String,
    focusIdleSec: Int,
    ttsEngine: String,
    audioVolumePercent: Int,
    audioBassPercent: Int,
    audioTrebleDb: Int,
    audioReverbPreset: Int,
    microphoneGranted: Boolean,
    speechServiceNeedingMic: String?,
    onWakewordModeChange: (String) -> Unit,
    onOpenFocusMode: () -> Unit,
    onOpenAudioSettings: () -> Unit,
    onTtsEngineChange: (String) -> Unit,
    onRequestMicrophone: () -> Unit,
    onOpenSpeechServiceSettings: (String) -> Unit,
) {
    val wakewordActive = wakewordMode != LoftPrefs.WAKEWORD_OFF
    val wakewordOptions = remember {
        listOf(
            LoftPrefs.WAKEWORD_OFF to "Uit",
            LoftPrefs.WAKEWORD_SILENT_VAD to "Stil (VAD)",
            LoftPrefs.WAKEWORD_CONTINUOUS to "Continue",
        )
    }
    val wakewordNote = when (wakewordMode) {
        LoftPrefs.WAKEWORD_OFF -> "Geen microfoon actief op achtergrond."
        LoftPrefs.WAKEWORD_CONTINUOUS -> "Continue herkenning voor \"$wakewordPhrase\" · kan systeempiepjes geven op Samsung."
        else -> "Geen piepjes · stille spraakdetectie (aanbevolen op Samsung)."
    }

    LoftCard {
        LoftSectionHeader(
            eyebrow = "SPRAAK",
            title = "Wakeword & FocusMode",
            trailing = {
                LoftStatusPill(
                    label = when {
                        !wakewordActive -> "Uit"
                        !microphoneGranted -> "Mic nodig"
                        wakewordMode == LoftPrefs.WAKEWORD_SILENT_VAD -> "Stil actief"
                        else -> "Luistert"
                    },
                    dotColor = when {
                        !wakewordActive -> LoftTokens.Text3
                        !microphoneGranted -> LoftTokens.Warn
                        else -> LoftTokens.Ok
                    },
                    pulsing = wakewordActive && microphoneGranted,
                )
            },
        )

        Text(
            text = "ACHTERGROND-LUISTERMODUS",
            style = MaterialTheme.typography.labelSmall,
            color = LoftTokens.Text3,
        )
        LoftSegmentedControl(
            options = wakewordOptions,
            selected = wakewordMode,
            onSelect = onWakewordModeChange,
        )
        Text(
            text = wakewordNote,
            style = MaterialTheme.typography.bodySmall,
            color = if (wakewordMode == LoftPrefs.WAKEWORD_SILENT_VAD && microphoneGranted) {
                LoftTokens.Ok
            } else {
                LoftTokens.Text2
            },
        )

        HorizontalDivider(color = LoftTokens.Hairline)

        Text(
            text = "SPRAAKFEEDBACK (TTS)",
            style = MaterialTheme.typography.labelSmall,
            color = LoftTokens.Text3,
        )
        LoftSegmentedControl(
            options = ProviderSettingsCatalog.ttsOptions,
            selected = ttsEngine,
            onSelect = onTtsEngineChange,
        )

        // Compact clickable Geluid & Stem summary strip linking straight to ProviderSettingsSheet
        val trebleLabel = ProviderSettingsCatalog.formatTrebleBadge(audioTrebleDb)
        val reverbLabel = ProviderSettingsCatalog.reverbLabel(audioReverbPreset)
        Surface(
            onClick = onOpenAudioSettings,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = LoftTokens.Well,
            border = BorderStroke(1.dp, LoftTokens.Hairline),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Geluid & Stem",
                        style = MaterialTheme.typography.titleSmall,
                        color = LoftTokens.Text,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "$audioVolumePercent% · Bas $audioBassPercent% · Treble $trebleLabel · Galm $reverbLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = LoftTokens.Text2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = "Instellen",
                    style = MaterialTheme.typography.labelMedium,
                    color = LoftTokens.Ice,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        HorizontalDivider(color = LoftTokens.Hairline)

        // FocusMode launcher + Auto-Focus indicator pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LoftSecondaryButton(
                text = "FocusMode openen",
                accent = true,
                height = 44.dp,
                modifier = Modifier.weight(1f),
                onClick = onOpenFocusMode,
            )
            LoftStatusPill(
                label = "Auto-Focus: ${FocusModeBridge.formatIdleSecLabel(focusIdleSec)}",
                dotColor = if (focusIdleSec > 0) LoftTokens.Ice else LoftTokens.Text3,
            )
        }

        if (wakewordActive && !microphoneGranted) {
            LoftSecondaryButton(
                text = "Microfoon toestaan",
                accent = true,
                height = 42.dp,
                modifier = Modifier.fillMaxWidth(),
                onClick = onRequestMicrophone,
            )
        }

        if (wakewordMode == LoftPrefs.WAKEWORD_CONTINUOUS && !speechServiceNeedingMic.isNullOrBlank()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = LoftTokens.Well,
                border = BorderStroke(1.dp, LoftTokens.Hairline),
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Tip: standaard spraakdienst ($speechServiceNeedingMic) mist microfoonrechten voor Continue-modus:",
                        style = MaterialTheme.typography.bodySmall,
                        color = LoftTokens.Text2,
                    )
                    LoftSecondaryButton(
                        text = "Spraakdienst App-info openen",
                        height = 40.dp,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onOpenSpeechServiceSettings(speechServiceNeedingMic) },
                    )
                }
            }
        }
    }
}

@Composable
private fun AiProfilePrivacyCard(
    activeProfile: ProviderProfile,
    storedKeyCount: Int,
    hasGoogleKey: Boolean,
    customLanBaseUrl: String,
    networkMode: NetworkMode,
    onOpenProviderSettings: () -> Unit,
    onProfileSelected: (String) -> Unit,
    onModeSelected: (NetworkMode) -> Unit,
) {
    val allProfiles = remember { ProfileCatalog.all }
    val (capabilityText, capabilityColor) = when (networkMode) {
        NetworkMode.AIR_GAPPED ->
            "100% privé actief · Tier 0/1 bediening, UI-tree en offline spraak werken lokaal zonder cloud-verkeer." to LoftTokens.Ok
        NetworkMode.LOCAL_ONLY ->
            "Lokaal op toestel · Alleen loopback (127.0.0.1) toegestaan; nul extern dataverkeer." to LoftTokens.Ok
        NetworkMode.LAN_ONLY ->
            "Lokaal netwerk (LAN) · Werkt met je eigen Ollama- of OpenAI-server op wifi zonder publieke cloud." to LoftTokens.Ice
        NetworkMode.GOOGLE_ULTRA ->
            "Google-first actief · Alleen Google AI (en optioneel ElevenLabs) via versleutelde verbinding." to LoftTokens.Ok
        NetworkMode.FULL_CLOUD ->
            "Cloud-allowlist actief · Google AI, OpenAI, OpenRouter, DeepSeek en ElevenLabs beschikbaar." to LoftTokens.Ice
    }

    LoftCard {
        LoftSectionHeader(
            eyebrow = "INTELLIGENTIE",
            title = "AI, Profiel & Privacy",
            trailing = {
                LoftStatusPill(
                    label = if (storedKeyCount > 0) "$storedKeyCount sleutel${if (storedKeyCount == 1) "" else "s"}" else "BYOK",
                    dotColor = if (hasGoogleKey || storedKeyCount > 0) LoftTokens.Ok else LoftTokens.Text3,
                )
            },
        )

        Text(
            text = "${activeProfile.name} · ${activeProfile.model}",
            style = MaterialTheme.typography.bodySmall,
            color = LoftTokens.Text2,
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            allProfiles.forEach { profile ->
                val selected = activeProfile.id == profile.id
                FilterChip(
                    selected = selected,
                    onClick = { onProfileSelected(profile.id) },
                    label = {
                        Text(
                            text = profile.shortLabel,
                            fontSize = 12.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            softWrap = false,
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = LoftTokens.Fill,
                        selectedContainerColor = LoftTokens.Accent,
                        selectedLabelColor = LoftTokens.OnAccent,
                        labelColor = LoftTokens.Text2,
                    ),
                )
            }
        }

        HorizontalDivider(color = LoftTokens.Hairline)

        Text(
            text = "NETWERKMODUS",
            style = MaterialTheme.typography.labelSmall,
            color = LoftTokens.Text3,
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            NetworkMode.entries.forEach { mode ->
                val selected = networkMode == mode
                FilterChip(
                    selected = selected,
                    onClick = { onModeSelected(mode) },
                    label = {
                        Text(
                            text = mode.name,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            softWrap = false,
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = LoftTokens.Fill,
                        selectedContainerColor = LoftTokens.Accent,
                        selectedLabelColor = LoftTokens.OnAccent,
                        labelColor = LoftTokens.Text2,
                    ),
                )
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = LoftTokens.Well,
            border = BorderStroke(1.dp, LoftTokens.Hairline),
        ) {
            Column(
                modifier = Modifier.padding(11.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = capabilityText,
                    style = MaterialTheme.typography.bodySmall,
                    color = capabilityColor,
                )
                if (customLanBaseUrl.isNotBlank()) {
                    Text(
                        text = "LAN URL: $customLanBaseUrl",
                        style = MaterialTheme.typography.bodySmall,
                        color = LoftTokens.Text3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        LoftSecondaryButton(
            text = "Keys & Server",
            accent = !hasGoogleKey && activeProfile.requiresApiKey,
            height = 44.dp,
            modifier = Modifier.fillMaxWidth(),
            onClick = onOpenProviderSettings,
        )
    }
}
