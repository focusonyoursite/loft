package app.loft.android.service

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Rect
import android.os.Build
import android.os.PowerManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import app.loft.android.MainActivity
import app.loft.android.core.ActionGuard
import app.loft.android.core.AndroidKeystoreVault
import app.loft.android.core.GuardOutcome
import app.loft.android.core.LoftLog
import app.loft.android.core.LoftMemoryStore
import app.loft.android.core.LoftPrefs
import app.loft.android.core.LoftStep
import app.loft.android.core.MemorySyncManager
import app.loft.android.core.NetworkMode
import app.loft.android.engine.AddressStyle
import app.loft.android.engine.AudioBridge
import app.loft.android.engine.AudioFxSettings
import app.loft.android.engine.CommandRouter
import app.loft.android.engine.ControlSignal
import app.loft.android.engine.EchoGate
import app.loft.android.engine.FeedbackEngine
import app.loft.android.engine.FeedbackKind
import app.loft.android.engine.FrameAgeGate
import app.loft.android.engine.InstructionRevision
import app.loft.android.engine.LatencyPacer
import app.loft.android.engine.LatencyTracker
import app.loft.android.engine.PersonaPolicy
import app.loft.android.engine.ReplyLanguage
import app.loft.android.engine.RouteDecision
import app.loft.android.engine.SpeechOutputEngine
import app.loft.android.engine.SpeechWakewordController
import app.loft.android.engine.ToolIdempotencyCache
import app.loft.android.engine.TransientEventRing
import app.loft.android.engine.VoiceForegroundNotifier
import app.loft.android.engine.VoiceSignal
import app.loft.android.providers.ChatCompletionsClient
import app.loft.android.providers.ElevenLabsTtsClient
import app.loft.android.providers.GeminiLiveClient
import app.loft.android.providers.LoftHttpClient
import app.loft.android.providers.ProfileCatalog
import app.loft.android.providers.ProviderKind
import app.loft.android.providers.ProviderProfile
import app.loft.android.providers.Tier2Executor
import app.loft.android.providers.Tier2Result
import app.loft.android.ui.ApprovalOverlayController
import app.loft.android.ui.ApprovalRequest
import app.loft.android.ui.FocusModeActivity
import app.loft.android.ui.FocusModeBridge
import app.loft.android.ui.FocusModeUiState
import app.loft.android.ui.FocusSpeaker
import java.io.File
import java.util.Base64
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class LoftAccessibilityService : AccessibilityService() {
    private val capturer = ScreenCapturer()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val approvalOverlay = ApprovalOverlayController()
    private val geminiLiveClient = GeminiLiveClient()
    private val voiceForegroundNotifier = VoiceForegroundNotifier()

    private lateinit var prefs: LoftPrefs
    private lateinit var vault: AndroidKeystoreVault
    private lateinit var tier2Executor: Tier2Executor
    private lateinit var speechController: SpeechWakewordController
    private lateinit var speechOutput: SpeechOutputEngine
    private lateinit var overlayBar: OverlayBarController
    private lateinit var audioBridge: AudioBridge
    private lateinit var feedbackEngine: FeedbackEngine

    private var rawPrefs: SharedPreferences? = null
    private var statusCollectorJob: Job? = null
    private var liveFrameJob: Job? = null
    private var directAudioFallbackJob: Job? = null
    private var silentVadCommandJob: Job? = null
    private var ttsJob: Job? = null
    private var focusIdleJob: Job? = null
    private var undoExpiryJob: Job? = null
    private var screenStateReceiver: BroadcastReceiver? = null
    private var accessibilityButtonCallback: AccessibilityButtonController.AccessibilityButtonCallback? = null

    @Volatile
    private var lastSelectedProfileId: String = ""

    @Volatile
    private var applyingProfileUndo: Boolean = false

    @Volatile
    private var manualMicActive: Boolean = false

    @Volatile
    private var liveSessionActive: Boolean = false

    @Volatile
    private var commandInFlight: Boolean = false

    @Volatile
    private var ttsSpeaking: Boolean = false

    @Volatile
    private var lastUserInteractionMs: Long = System.currentTimeMillis()

    @Volatile
    private var lastConversationActivityMs: Long = 0L

    @Volatile
    private var lastExternalPackage: String = ""

    @Volatile
    private var isManuallyQuit: Boolean = false

    val isPrivacyPaused: Boolean
        get() = ::prefs.isInitialized && prefs.privacyPaused

    val isQuitActive: Boolean
        get() = isManuallyQuit

    private fun isSensorsHardBlocked(): Boolean =
        isManuallyQuit || (::prefs.isInitialized && prefs.privacyPaused)

    private val instructionRevision = InstructionRevision()
    private val toolIdempotency = ToolIdempotencyCache()
    private val latencyTracker = LatencyTracker()
    private val transientEvents = TransientEventRing()
    private val echoGate = EchoGate(EchoGate.DEFAULT_COOLDOWN_MS)
    private lateinit var memoryStore: LoftMemoryStore
    private lateinit var memorySync: MemorySyncManager
    private var lastCommandPrompt: String = ""

    private fun buildCurrentPersonaDirective(): String {
        if (!::prefs.isInitialized) return ""
        val memBlock = if (::memoryStore.isInitialized) memoryStore.formatForPrompt(1200) else ""
        return PersonaPolicy.buildDirective(
            language = ReplyLanguage.fromId(prefs.replyLanguage),
            addressStyle = AddressStyle.fromId(prefs.addressStyle),
            memoryBlock = memBlock,
        )
    }

    fun perfChipText(): String? = latencyTracker.summary().compactChipText

    private fun logPerfSummaryIfNeeded(round: Int) {
        val m = latencyTracker.summary()
        if (m.decision.count == 0 && m.capture.count == 0) return
        LoftLog.debug(
            "perf",
            "round=$round dec(p50=${m.decision.p50Ms},p95=${m.decision.p95Ms},p99=${m.decision.p99Ms}) cap(p95=${m.capture.p95Ms}) age(p95=${m.frameAgeAtDispatch.p95Ms}) stale=${m.staleRejects} revCancel=${m.revisionCancels} idem=${m.idempotencyHits} skip=${m.skippedUnchangedFrames}",
        )
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        try {
            when (key) {
                "wakeword_mode", "wakeword_enabled", "wakeword_phrase" -> {
                    LoftLog.debug("a11y", "Wakeword preference updated ($key); syncing loop")
                    if (prefs.wakewordMode != LoftPrefs.WAKEWORD_OFF && ::speechController.isInitialized) {
                        speechController.resetPermissionBlock()
                    }
                    syncWakewordLoop()
                }
                "audio_volume_percent",
                "audio_bass_percent",
                "audio_treble_db",
                "audio_reverb_preset",
                "elevenlabs_voice_id",
                -> {
                    syncAudioPreferences()
                }
                "focus_theme", "focus_visualizer", "focus_text_style", "focus_idle_sec" -> {
                    FocusModeBridge.applyPreferences(
                        themeId = prefs.focusTheme,
                        visualizerId = prefs.focusVisualizer,
                        textStyleId = prefs.focusTextStyle,
                        idleSec = prefs.focusIdleSec,
                    )
                }
                "overlay_visible" -> {
                    val visible = prefs.overlayVisible
                    if (::overlayBar.isInitialized && overlayBar.state.value.isVisible != visible) {
                        overlayBar.setVisible(visible)
                    }
                    ServiceBridge.updateOverlayVisibility(visible)
                }
                "selected_profile_id" -> {
                    val nextId = prefs.selectedProfileId
                    val prevId = lastSelectedProfileId
                    lastSelectedProfileId = nextId
                    syncContextMetadata()
                    if (!applyingProfileUndo && prevId.isNotBlank() && prevId != nextId) {
                        val nextProfile = ProfileCatalog.resolve(nextId)
                        offerUndoWithAutoClear("Profiel → ${nextProfile.name}") {
                            applyingProfileUndo = true
                            try {
                                prefs.selectedProfileId = prevId
                            } finally {
                                applyingProfileUndo = false
                            }
                        }
                    }
                }
                "network_mode_override" -> {
                    syncContextMetadata()
                }
                "app_theme_id" -> {
                    val themeId = prefs.appThemeId
                    if (::overlayBar.isInitialized) {
                        overlayBar.applyTheme(themeId)
                    }
                    LoftLog.debug("a11y", "Synced overlay bar theme -> $themeId")
                }
                LoftPrefs.KEY_PRIVACY_PAUSED -> {
                    applyPrivacyPauseState(prefs.privacyPaused)
                }
            }
        } catch (t: Throwable) {
            LoftLog.error("a11y", "Preference sync error ($key): ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        LoftLog.configureFileSink(File(filesDir, "loft-android.log"))
        LoftLog.info("a11y", "LoftAccessibilityService connected")
        ServiceBridge.attachService(this)

        prefs = LoftPrefs(applicationContext)
        vault = AndroidKeystoreVault(applicationContext)
        tier2Executor = Tier2Executor(secretStore = vault)
        warmNetworkConnections()
        speechController = SpeechWakewordController(applicationContext)
        speechOutput = SpeechOutputEngine(applicationContext, vault).also {
            it.echoGate = echoGate
            it.replyLanguage = ReplyLanguage.fromId(prefs.replyLanguage)
        }
        audioBridge = AudioBridge(applicationContext).also {
            it.echoGate = echoGate
        }
        memoryStore = LoftMemoryStore(File(filesDir, "loft-memory.json")).also { it.load() }
        memorySync = MemorySyncManager(
            context = applicationContext,
            store = memoryStore,
            secretStore = vault,
            networkModeProvider = {
                prefs.networkModeOverride ?: ProfileCatalog.resolve(prefs.selectedProfileId).networkMode
            },
            mutedProvider = { isSensorsHardBlocked() },
        ).also { if (!isSensorsHardBlocked()) it.start() }
        feedbackEngine = FeedbackEngine(applicationContext, audioBridge)
        lastSelectedProfileId = prefs.selectedProfileId
        syncAudioPreferences()
        syncContextMetadata()

        FocusModeBridge.applyPreferences(
            themeId = prefs.focusTheme,
            visualizerId = prefs.focusVisualizer,
            textStyleId = prefs.focusTextStyle,
            idleSec = prefs.focusIdleSec,
        )
        audioBridge.onCaptureAudioLevel = { level -> FocusModeBridge.setAudioLevel(level) }
        audioBridge.onPlaybackAudioLevel = { level -> FocusModeBridge.setAudioLevel(level) }
        speechOutput.onSpeakingStateChanged = { speaking, text ->
            markConversationActivity()
            if (speaking) {
                val modelName = ProfileCatalog.resolve(prefs.selectedProfileId).model
                FocusModeBridge.updateConversation(
                    speaker = FocusSpeaker.LOFT,
                    liveText = text,
                    modelName = modelName,
                )
                scheduleAutoFocusCheck()
            } else {
                FocusModeBridge.setAudioLevel(0f)
                scheduleAutoFocusCheck()
            }
        }
        speechOutput.onAudioLevel = { level -> FocusModeBridge.setAudioLevel(level) }
        speechOutput.onWordRange = { startChar, _ ->
            FocusModeBridge.setWordProgressFromCharOffset(startChar)
        }

        overlayBar = OverlayBarController(
            callbacks = OverlayBarCallbacks(
                onMicToggle = { active ->
                    markUserInteraction()
                    handleMicToggle(active)
                },
                onTextSubmit = { command ->
                    markUserInteraction()
                    serviceScope.launch {
                        handleCommand(command)
                    }
                },
                onStopClick = {
                    markUserInteraction()
                    handleStopRequested("Stop-knop op balk")
                },
                onOpenLog = {
                    markUserInteraction()
                    openDiagnosticsScreen()
                },
                onOwnerBadgeClick = { owner ->
                    markUserInteraction()
                    if (owner == ControlOwner.USER_PAUSED) {
                        ServiceBridge.clearPause()
                        overlayBar.showError(null)
                        syncWakewordLoop()
                    }
                },
                onUndoClick = {
                    markUserInteraction()
                    undoExpiryJob?.cancel()
                    undoExpiryJob = null
                    if (ServiceBridge.executeUndo()) {
                        triggerFeedback(FeedbackKind.UNDO)
                    }
                },
                onPrivacyPauseToggle = { paused ->
                    markUserInteraction()
                    setPrivacyPaused(paused)
                },
                onQuitLoft = {
                    markUserInteraction()
                    quitLoft()
                },
                onFullQuit = {
                    markUserInteraction()
                    fullQuitLoft()
                },
                onHoldTickHaptic = {
                    triggerHapticOnly(FeedbackKind.DONE)
                },
                onLongPressHaptic = {
                    triggerHapticOnly(FeedbackKind.APPROVAL)
                },
            ),
            prefs = prefs,
        )
        try {
            overlayBar.attach(this)
            overlayBar.applyTheme(prefs.appThemeId)
            overlayBar.setPrivacyPaused(prefs.privacyPaused)
            overlayBar.setFocusModeOverlaySuppressed(ServiceBridge.focusOverlaySuppressed.value)
            val initialVisible = prefs.overlayVisible
            overlayBar.setVisible(initialVisible)
            ServiceBridge.updateOverlayVisibility(initialVisible)
        } catch (t: Throwable) {
            LoftLog.error("a11y", "Failed to attach overlay bar safely: ${t.javaClass.simpleName}: ${t.message}")
        }

        registerAccessibilityButton()
        registerScreenStateReceiver()

        val sharedPrefs = applicationContext.getSharedPreferences(LoftPrefs.PREFS_NAME, Context.MODE_PRIVATE)
        rawPrefs = sharedPrefs
        sharedPrefs.registerOnSharedPreferenceChangeListener(prefsListener)

        statusCollectorJob?.cancel()
        statusCollectorJob = serviceScope.launch {
            ServiceBridge.status.collect { status ->
                try {
                    overlayBar.updateFromServiceStatus(status)
                    if (isSensorsHardBlocked()) {
                        if (speechController.isWakewordActive) {
                            speechController.hardMute()
                        }
                        overlayBar.setWakewordListening(false, prefs.wakewordPhrase)
                    } else if (status.owner == ControlOwner.USER_PAUSED) {
                        if (speechController.isWakewordActive) {
                            speechController.stop()
                        }
                        overlayBar.setWakewordListening(false, prefs.wakewordPhrase)
                    } else if (!manualMicActive && !liveSessionActive && !commandInFlight && !ttsSpeaking) {
                        syncWakewordLoop()
                    }
                } catch (t: Throwable) {
                    LoftLog.error("a11y", "Status collector error: ${t.javaClass.simpleName}: ${t.message}")
                }
            }
        }

        if (prefs.privacyPaused) {
            applyPrivacyPauseState(paused = true, reason = "Privacy-pauze actief bij opstart")
        } else {
            syncWakewordLoop()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || isSensorsHardBlocked()) return
        try {
            val status = ServiceBridge.status.value
            if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED && !status.isSecureWindow) {
                val msg = event.text.joinToString(" ").trim()
                if (msg.isNotEmpty()) transientEvents.push("toast", LoftLog.sanitize(msg))
            }

            val root = try {
                rootInActiveWindow
            } catch (_: Throwable) {
                null
            }
            val pkg = root?.packageName?.toString()
                ?: event.packageName?.toString()
                ?: status.activePackage

            if (pkg == UiTreeFilter.SELF_PACKAGE) {
                ServiceBridge.updateForeground(pkg, isSecure = false)
                return
            }
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                pkg.isNotBlank() &&
                !isSystemOrImePackage(pkg) &&
                pkg != lastExternalPackage
            ) {
                lastExternalPackage = pkg
                markUserInteraction()
                LoftLog.trace("focus", "External foreground app switched to $pkg; reset auto-focus idle timer")
            }
            val isSecure = detectSecureWindow(root)
            ServiceBridge.updateForeground(pkg, isSecure)
        } catch (t: Throwable) {
            LoftLog.error("a11y", "onAccessibilityEvent error: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    override fun onInterrupt() {
        handleStopRequested("Systeem-onderbreking")
    }

    override fun onDestroy() {
        unregisterAccessibilityButton()
        unregisterScreenStateReceiver()
        rawPrefs?.unregisterOnSharedPreferenceChangeListener(prefsListener)
        rawPrefs = null
        statusCollectorJob?.cancel()
        statusCollectorJob = null
        directAudioFallbackJob?.cancel()
        directAudioFallbackJob = null
        silentVadCommandJob?.cancel()
        silentVadCommandJob = null
        ttsJob?.cancel()
        ttsJob = null
        focusIdleJob?.cancel()
        focusIdleJob = null
        undoExpiryJob?.cancel()
        undoExpiryJob = null
        FocusModeBridge.setActive(false)
        stopLiveSession(reason = "AccessibilityService gestopt")
        approvalOverlay.dismiss("AccessibilityService gestopt")
        if (::feedbackEngine.isInitialized) {
            try {
                feedbackEngine.release()
            } catch (t: Throwable) {
                LoftLog.error("a11y", "feedbackEngine.release error: ${t.javaClass.simpleName}")
            }
        }
        if (::speechOutput.isInitialized) {
            try {
                speechOutput.release()
            } catch (t: Throwable) {
                LoftLog.error("a11y", "speechOutput.release error: ${t.javaClass.simpleName}")
            }
        }
        if (::speechController.isInitialized) {
            try {
                speechController.release()
            } catch (t: Throwable) {
                LoftLog.error("a11y", "speechController.release error: ${t.javaClass.simpleName}")
            }
        }
        if (::overlayBar.isInitialized) {
            try {
                overlayBar.detach()
            } catch (t: Throwable) {
                LoftLog.error("a11y", "overlayBar.detach error: ${t.javaClass.simpleName}")
            }
        }
        if (::audioBridge.isInitialized) {
            try {
                audioBridge.stopSilentWakewordLoop()
                audioBridge.release()
            } catch (t: Throwable) {
                LoftLog.error("a11y", "audioBridge.release error: ${t.javaClass.simpleName}")
            }
        }
        voiceForegroundNotifier.stop(this)
        serviceScope.cancel()
        ServiceBridge.detachService()
        super.onDestroy()
    }

    fun toggleOverlayVisibility(): Boolean {
        if (!::overlayBar.isInitialized) return false
        return try {
            val wasVisible = overlayBar.state.value.isVisible
            val visible = overlayBar.toggleVisibility()
            if (::prefs.isInitialized) {
                prefs.overlayVisible = visible
            }
            ServiceBridge.updateOverlayVisibility(visible)
            if (wasVisible && !visible) {
                offerUndoWithAutoClear("Balk verborgen") {
                    setOverlayVisible(true)
                }
            }
            LoftLog.info("overlay", "Floating bar visibility toggled -> visible=$visible")
            visible
        } catch (t: Throwable) {
            LoftLog.error("overlay", "toggleOverlayVisibility failed: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    fun setOverlayVisible(visible: Boolean) {
        if (!::overlayBar.isInitialized) return
        try {
            val wasVisible = overlayBar.state.value.isVisible
            overlayBar.setVisible(visible)
            if (::prefs.isInitialized) {
                prefs.overlayVisible = visible
            }
            ServiceBridge.updateOverlayVisibility(visible)
            if (wasVisible && !visible) {
                offerUndoWithAutoClear("Balk verborgen") {
                    setOverlayVisible(true)
                }
            }
            LoftLog.info("overlay", "Floating bar visibility set -> visible=$visible")
        } catch (t: Throwable) {
            LoftLog.error("overlay", "setOverlayVisible($visible) failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    fun setPrivacyPaused(paused: Boolean) {
        if (::prefs.isInitialized && prefs.privacyPaused != paused) {
            prefs.privacyPaused = paused
        }
        applyPrivacyPauseState(paused)
    }

    fun quitLoft() {
        isManuallyQuit = true
        teardownAllSensorsAndJobs(reason = "Loft gesloten", latchMute = true)
        if (::overlayBar.isInitialized) {
            try {
                overlayBar.dismissIconSubmenu()
                overlayBar.setVisible(false)
                overlayBar.detach()
            } catch (t: Throwable) {
                LoftLog.warn("a11y", "overlayBar detach during quitLoft failed: ${t.javaClass.simpleName}")
            }
        }
        ServiceBridge.updateOverlayVisibility(false)
        ServiceBridge.stopActiveSession("Loft gesloten")
        // Notify MainActivity (if open) to finish cleanly without calling disableSelf().
        try {
            val quitIntent = Intent(MainActivity.ACTION_LOFT_QUIT).apply {
                setPackage(packageName)
            }
            sendBroadcast(quitIntent)
        } catch (t: Throwable) {
            LoftLog.warn("a11y", "Failed to broadcast quit intent: ${t.javaClass.simpleName}")
        }
        LoftLog.info("privacy", "Loft cleanly quit without disableSelf(); AccessibilityService stays enabled")
    }

    /**
     * Full shutdown: same teardown as [quitLoft], then asks Android to switch the AccessibilityService
     * off. The user has to re-enable Loft in system settings afterwards.
     */
    fun fullQuitLoft() {
        quitLoft()
        if (::prefs.isInitialized) {
            // quitLoft() hides the bar; make sure it comes back after the user re-enables Loft.
            prefs.overlayVisible = true
        }
        LoftLog.info("privacy", "Full quit requested; disabling AccessibilityService via disableSelf()")
        try {
            disableSelf()
        } catch (t: Throwable) {
            LoftLog.warn("a11y", "disableSelf failed: ${t.javaClass.simpleName}")
        }
    }

    /** Hides the floating bar while FocusMode is on screen; never touches persisted `overlayVisible`. */
    fun setFocusModeOverlaySuppressed(suppressed: Boolean) {
        if (!::overlayBar.isInitialized) return
        try {
            overlayBar.setFocusModeOverlaySuppressed(suppressed)
        } catch (t: Throwable) {
            LoftLog.warn("overlay", "setFocusModeOverlaySuppressed failed: ${t.javaClass.simpleName}")
        }
    }

    fun onUserReopenedApp() {
        restoreFromManualQuit("App geopend")
    }

    private fun restoreFromManualQuit(source: String): Boolean {
        if (!isManuallyQuit) return false
        isManuallyQuit = false
        val privacyStillPaused = ::prefs.isInitialized && prefs.privacyPaused
        if (::overlayBar.isInitialized) {
            try {
                overlayBar.attach(this)
                if (::prefs.isInitialized) {
                    overlayBar.applyTheme(prefs.appThemeId)
                    prefs.overlayVisible = true
                }
                overlayBar.setPrivacyPaused(privacyStillPaused)
                overlayBar.setVisible(true)
            } catch (t: Throwable) {
                LoftLog.error("a11y", "Failed to re-attach overlay bar after quit: ${t.javaClass.simpleName}")
            }
        }
        ServiceBridge.updateOverlayVisibility(true)
        if (privacyStillPaused) {
            applyPrivacyPauseState(paused = true, reason = "Privacy-pauze actief")
        } else {
            unlockAllEngines()
            ServiceBridge.clearPause()
            syncWakewordLoop()
        }
        LoftLog.info("privacy", "Loft restored from manual quit via $source (privacyPaused=$privacyStillPaused)")
        return true
    }

    private fun applyPrivacyPauseState(
        paused: Boolean,
        reason: String = if (paused) "Privacy-pauze" else "Hervat",
    ) {
        if (paused) {
            teardownAllSensorsAndJobs(reason = reason, latchMute = true)
            if (::overlayBar.isInitialized) {
                overlayBar.setPrivacyPaused(true)
            }
            ServiceBridge.stopActiveSession("Privacy-pauze · Alles uit")
            LoftLog.info("privacy", "Privacy pause ENABLED: all sensors, mic, speech, live, and screen capture hard-muted")
        } else {
            if (!isManuallyQuit) {
                unlockAllEngines()
            }
            if (::overlayBar.isInitialized) {
                overlayBar.setPrivacyPaused(false)
            }
            if (!isManuallyQuit) {
                ServiceBridge.clearPause()
                syncWakewordLoop()
            }
            LoftLog.info("privacy", "Privacy pause DISABLED: sensors unlocked (manuallyQuit=$isManuallyQuit)")
        }
    }

    private fun teardownAllSensorsAndJobs(reason: String, latchMute: Boolean) {
        commandInFlight = false
        ttsSpeaking = false
        manualMicActive = false
        liveSessionActive = false
        lastConversationActivityMs = 0L

        directAudioFallbackJob?.cancel()
        directAudioFallbackJob = null
        silentVadCommandJob?.cancel()
        silentVadCommandJob = null
        liveFrameJob?.cancel()
        liveFrameJob = null
        focusIdleJob?.cancel()
        focusIdleJob = null
        ttsJob?.cancel()
        ttsJob = null
        undoExpiryJob?.cancel()
        undoExpiryJob = null

        approvalOverlay.dismiss(reason)
        ServiceBridge.clearUndo()
        instructionRevision.bump()
        TurboLiveProjectionService.stop(this)
        if (::memorySync.isInitialized) memorySync.stop()

        if (latchMute) {
            geminiLiveClient.hardMute(reason)
            if (::audioBridge.isInitialized) audioBridge.hardMute()
            if (::speechController.isInitialized) speechController.hardMute()
            if (::speechOutput.isInitialized) speechOutput.hardMute()
            voiceForegroundNotifier.hardMute(this)
            FocusModeBridge.setMuted(true)
        } else {
            geminiLiveClient.stopAll(reason)
            if (::audioBridge.isInitialized) audioBridge.stopAll()
            if (::speechController.isInitialized) speechController.stopAll()
            if (::speechOutput.isInitialized) speechOutput.stopAll()
            voiceForegroundNotifier.stopAll(this)
            FocusModeBridge.dismiss(reason)
        }
    }

    private fun unlockAllEngines() {
        geminiLiveClient.setMuted(false)
        if (::audioBridge.isInitialized) audioBridge.setMuted(false)
        if (::speechController.isInitialized) speechController.setMuted(false)
        if (::speechOutput.isInitialized) speechOutput.setMuted(false)
        voiceForegroundNotifier.setMuted(false)
        FocusModeBridge.setMuted(false)
        if (::memorySync.isInitialized && !isSensorsHardBlocked()) memorySync.start()
        warmNetworkConnections()
    }

    private fun warmNetworkConnections() {
        if (!::prefs.isInitialized || isSensorsHardBlocked()) return
        val profile = ProfileCatalog.resolve(prefs.selectedProfileId)
        val effectiveNetworkMode = prefs.networkModeOverride ?: profile.networkMode
        if (effectiveNetworkMode == NetworkMode.AIR_GAPPED || effectiveNetworkMode == NetworkMode.LOCAL_ONLY) return
        val customBaseUrl = prefs.customLanBaseUrl.ifBlank { null }
        val endpoint = ChatCompletionsClient.resolveEndpoint(profile, customBaseUrl)
        LoftHttpClient.preconnect(endpoint, effectiveNetworkMode)
        if (LoftPrefs.normalizeTtsEngine(prefs.ttsEngine) == LoftPrefs.TTS_ELEVENLABS) {
            LoftHttpClient.preconnect(
                "${ElevenLabsTtsClient.ELEVENLABS_BASE}/voices",
                effectiveNetworkMode,
                allowElevenLabs = true,
            )
        }
    }

    private fun triggerHapticOnly(kind: FeedbackKind) {
        if (!::feedbackEngine.isInitialized || !::prefs.isInitialized) return
        try {
            feedbackEngine.trigger(
                kind = kind,
                earconsEnabled = false,
                hapticsEnabled = prefs.hapticsEnabled,
            )
        } catch (t: Throwable) {
            LoftLog.debug("feedback", "Haptic-only trigger ($kind) failed: ${t.javaClass.simpleName}")
        }
    }

    private fun triggerFeedback(kind: FeedbackKind) {
        if (isSensorsHardBlocked()) return
        if (!::feedbackEngine.isInitialized || !::prefs.isInitialized) return
        try {
            feedbackEngine.trigger(
                kind = kind,
                earconsEnabled = prefs.earconsEnabled,
                hapticsEnabled = prefs.hapticsEnabled,
            )
        } catch (t: Throwable) {
            LoftLog.debug("feedback", "Feedback trigger ($kind) failed: ${t.javaClass.simpleName}")
        }
    }

    private fun offerUndoWithAutoClear(
        label: String,
        ttlMs: Long = UNDO_TTL_MS,
        onUndo: () -> Unit,
    ) {
        ServiceBridge.offerUndo(label = label, ttlMs = ttlMs, onUndo = onUndo)
        undoExpiryJob?.cancel()
        undoExpiryJob = serviceScope.launch {
            delay(ttlMs + 150L)
            ServiceBridge.clearUndo()
            undoExpiryJob = null
        }
    }

    private fun scopeBadgeFor(
        profile: ProviderProfile,
        effectiveMode: NetworkMode,
    ): String = when (effectiveMode) {
        NetworkMode.AIR_GAPPED -> "100% Privé"
        NetworkMode.LOCAL_ONLY -> "100% Lokaal"
        NetworkMode.LAN_ONLY -> "LAN Server"
        NetworkMode.GOOGLE_ULTRA -> "Google AI"
        NetworkMode.FULL_CLOUD -> profile.name
    }

    private fun publishTraceAndContext(
        traceLabel: String,
        intentText: String = "",
        profile: ProviderProfile? = null,
        effectiveMode: NetworkMode? = null,
    ) {
        if (!::prefs.isInitialized) return
        val resolvedProfile = profile ?: ProfileCatalog.resolve(prefs.selectedProfileId)
        val resolvedMode = effectiveMode ?: (prefs.networkModeOverride ?: resolvedProfile.networkMode)
        val scopeBadge = scopeBadgeFor(resolvedProfile, resolvedMode)
        ServiceBridge.updateTrace(traceLabel)
        val chips = if (intentText.isNotBlank()) {
            FocusModeBridge.extractIntentChips(intentText)
        } else {
            emptyList()
        }
        FocusModeBridge.updateContext(
            scopeBadge = scopeBadge,
            traceLabel = traceLabel,
            intentChips = chips,
        )
    }

    private fun syncContextMetadata() {
        if (!::prefs.isInitialized) return
        val profile = ProfileCatalog.resolve(prefs.selectedProfileId)
        val effectiveMode = prefs.networkModeOverride ?: profile.networkMode
        publishTraceAndContext(
            traceLabel = "${profile.model} · gereed",
            profile = profile,
            effectiveMode = effectiveMode,
        )
    }

    private fun registerAccessibilityButton() {
        try {
            val callback = object : AccessibilityButtonController.AccessibilityButtonCallback() {
                override fun onClicked(controller: AccessibilityButtonController?) {
                    if (restoreFromManualQuit("Accessibility-knop")) {
                        return
                    }
                    LoftLog.info("a11y", "Accessibility button clicked -> toggling floating bar")
                    toggleOverlayVisibility()
                }

                override fun onAvailabilityChanged(
                    controller: AccessibilityButtonController?,
                    available: Boolean,
                ) {
                    LoftLog.debug("a11y", "Accessibility button availability changed: available=$available")
                }
            }
            accessibilityButtonController.registerAccessibilityButtonCallback(callback)
            accessibilityButtonCallback = callback
            LoftLog.info("a11y", "Registered AccessibilityButtonCallback (service stays ON on shortcut tap)")
        } catch (t: Throwable) {
            LoftLog.error("a11y", "Could not register AccessibilityButtonCallback: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun unregisterAccessibilityButton() {
        val callback = accessibilityButtonCallback ?: return
        accessibilityButtonCallback = null
        try {
            accessibilityButtonController.unregisterAccessibilityButtonCallback(callback)
        } catch (t: Throwable) {
            LoftLog.warn("a11y", "Failed to unregister AccessibilityButtonCallback: ${t.javaClass.simpleName}")
        }
    }

    private fun registerScreenStateReceiver() {
        if (screenStateReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        LoftLog.debug("a11y", "Screen OFF -> pausing wakeword loop to save battery")
                        syncWakewordLoop()
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        if (isSensorsHardBlocked()) {
                            LoftLog.debug("a11y", "Screen ON ignored while privacyPaused/manuallyQuit")
                            return
                        }
                        LoftLog.debug("a11y", "Screen ON -> syncing wakeword loop")
                        syncWakewordLoop()
                    }
                }
            }
        }
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            screenStateReceiver = receiver
        } catch (t: Throwable) {
            LoftLog.warn("a11y", "Could not register screen state receiver: ${t.javaClass.simpleName}")
        }
    }

    private fun unregisterScreenStateReceiver() {
        val receiver = screenStateReceiver ?: return
        screenStateReceiver = null
        try {
            unregisterReceiver(receiver)
        } catch (_: Throwable) {
            // Receiver may already be unregistered during teardown.
        }
    }

    private fun isScreenInteractive(): Boolean {
        return try {
            getSystemService(PowerManager::class.java)?.isInteractive != false
        } catch (_: Throwable) {
            true
        }
    }

    private fun syncAudioPreferences() {
        if (!::prefs.isInitialized) return
        val fx = AudioFxSettings(
            volumePercent = prefs.audioVolumePercent,
            bassPercent = prefs.audioBassPercent,
            trebleDb = prefs.audioTrebleDb,
            reverbPreset = prefs.audioReverbPreset,
        )
        if (::audioBridge.isInitialized) {
            audioBridge.updateFxSettings(fx)
        }
        if (::speechOutput.isInitialized) {
            speechOutput.elevenLabsVoiceId = prefs.elevenLabsVoiceId
            speechOutput.updateFxSettings(fx)
        }
        LoftLog.debug(
            "audio-fx",
            "Synced FX: vol=${fx.volumePercent}% bass=${fx.bassPercent}% treble=${fx.trebleDb}dB reverb=${fx.reverbPreset} customVoice=${prefs.elevenLabsVoiceId.isNotBlank()}",
        )
    }

    fun speakTestPhrase(text: String = ServiceBridge.DEFAULT_TEST_PHRASE) {
        if (isSensorsHardBlocked()) {
            LoftLog.debug("tts", "Blocked speakTestPhrase while privacyPaused/manuallyQuit")
            return
        }
        if (!::prefs.isInitialized || !::speechOutput.isInitialized) return
        syncAudioPreferences()
        val profile = ProfileCatalog.resolve(prefs.selectedProfileId)
        val effectiveNetworkMode = prefs.networkModeOverride ?: profile.networkMode
        val engine = if (prefs.ttsEngine == LoftPrefs.TTS_OFF) {
            LoftPrefs.TTS_ANDROID
        } else {
            prefs.ttsEngine
        }
        LoftLog.info("tts", "Playing voice test phrase via engine=$engine mode=${effectiveNetworkMode.name}")
        speakFeedback(text, effectiveNetworkMode, engineOverride = engine)
    }

    private fun markUserInteraction() {
        lastUserInteractionMs = System.currentTimeMillis()
    }

    private fun markConversationActivity() {
        lastConversationActivityMs = System.currentTimeMillis()
    }

    private fun isConversationActive(): Boolean =
        liveSessionActive || commandInFlight || ttsSpeaking || manualMicActive

    private fun isEligibleForAutoFocus(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (isConversationActive()) return true
        val last = lastConversationActivityMs
        return last > 0L && (nowMs - last) < FOCUS_POST_REPLY_GRACE_MS
    }

    private fun isSystemOrImePackage(pkg: String): Boolean {
        val lower = pkg.lowercase()
        return lower == "com.android.systemui" ||
            lower == "android" ||
            lower == "com.samsung.android.honeyboard" ||
            lower.contains("inputmethod") ||
            lower.contains("keyboard") ||
            lower.contains("gboard") ||
            lower.contains("swiftkey")
    }

    private fun scheduleAutoFocusCheck() {
        if (isSensorsHardBlocked() || !::prefs.isInitialized) return
        val idleSec = prefs.focusIdleSec
        if (idleSec <= 0 || FocusModeBridge.state.value.isActive) return
        if (focusIdleJob?.isActive == true) return

        LoftLog.debug("focus", "Auto-Focus armed (idleSec=${idleSec}s, grace=${FOCUS_POST_REPLY_GRACE_MS / 1000L}s)")
        focusIdleJob = serviceScope.launch {
            var lastLoggedSec = -1L
            while (isActive && !FocusModeBridge.state.value.isActive) {
                val nowMs = System.currentTimeMillis()
                if (!isEligibleForAutoFocus(nowMs)) {
                    LoftLog.debug("focus", "Auto-Focus disarmed: conversation & grace window ended")
                    break
                }
                val configuredIdle = prefs.focusIdleSec
                if (configuredIdle <= 0) break
                val elapsedMs = (nowMs - lastUserInteractionMs).coerceAtLeast(0L)
                val elapsedSec = elapsedMs / 1000L
                if (elapsedSec != lastLoggedSec && (elapsedSec == 1L || elapsedSec % 2L == 0L)) {
                    lastLoggedSec = elapsedSec
                    LoftLog.debug(
                        "focus",
                        "Auto-Focus idle ${elapsedSec}s/${configuredIdle}s (active=${isConversationActive()}, grace=true)",
                    )
                }
                val shouldLaunch = FocusModeBridge.shouldAutoLaunchFocus(
                    isConversationActive = true,
                    isFocusAlreadyActive = FocusModeBridge.state.value.isActive,
                    idleSec = configuredIdle,
                    nowMs = nowMs,
                    lastUserInteractionMs = lastUserInteractionMs,
                )
                if (shouldLaunch && isScreenInteractive() && !ServiceBridge.status.value.isSecureWindow) {
                    launchFocusModeActivity(elapsedSec, configuredIdle)
                    break
                }
                delay(500L)
            }
            focusIdleJob = null
        }
    }

    private fun launchFocusModeActivity(elapsedSec: Long, targetSec: Int) {
        try {
            val intent = Intent(this, FocusModeActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
            LoftLog.info("focus", "Auto-launched FocusModeActivity after ${elapsedSec}s idle (target=${targetSec}s)")
        } catch (t: Throwable) {
            LoftLog.warn("focus", "Could not launch FocusModeActivity: ${t.javaClass.simpleName}")
        }
    }

    private fun speakFeedback(
        text: String,
        networkMode: NetworkMode,
        engineOverride: String? = null,
    ) {
        if (isSensorsHardBlocked() || liveSessionActive || !::speechOutput.isInitialized || !::prefs.isInitialized) return
        val clean = text.trim()
        if (clean.isEmpty()) return
        val engine = engineOverride ?: prefs.ttsEngine
        if (engine == LoftPrefs.TTS_OFF) return
        syncAudioPreferences()
        markConversationActivity()
        ttsJob?.cancel()
        ttsSpeaking = true
        if (::speechController.isInitialized && speechController.isWakewordActive) {
            speechController.stop()
        }
        if (::overlayBar.isInitialized) {
            overlayBar.setWakewordListening(false, prefs.wakewordPhrase)
        }
        ttsJob = serviceScope.launch {
            try {
                speechOutput.speak(clean, engine, networkMode)
            } catch (t: Throwable) {
                LoftLog.warn("tts", "Speech feedback failed: ${t.javaClass.simpleName}")
            } finally {
                ttsSpeaking = false
                markConversationActivity()
                syncWakewordLoop()
            }
        }
    }

    suspend fun handleCommand(input: String): StepExecutionResult {
        if (isSensorsHardBlocked()) {
            LoftLog.debug("privacy", "Blocked handleCommand while privacyPaused/manuallyQuit")
            return StepExecutionResult.Failed("Loft staat in Privacy-pauze. Hervat eerst Loft.")
        }
        val cleanInput = input.trim()
        if (cleanInput.isEmpty()) {
            return StepExecutionResult.Failed("Lege opdracht.")
        }

        commandInFlight = true
        val planRev = instructionRevision.bump()
        LoftLog.trace("revision", "Instruction revision bumped to $planRev")
        if (::speechOutput.isInitialized && ::prefs.isInitialized) {
            speechOutput.replyLanguage = ReplyLanguage.fromId(prefs.replyLanguage)
        }
        when (val signal = CommandRouter.matchVoiceSignal(cleanInput)) {
            is VoiceSignal.Remember -> {
                val saved = if (::memoryStore.isInitialized) memoryStore.remember(signal.text) else null
                val reply = if (saved != null) "Onthouden: ${saved.text}" else "Dat kan ik niet veilig opslaan."
                commandInFlight = false
                val nm = prefs.networkModeOverride ?: ProfileCatalog.resolve(prefs.selectedProfileId).networkMode
                speakFeedback(reply, nm)
                return StepExecutionResult.Executed
            }
            is VoiceSignal.Forget -> {
                val count = if (::memoryStore.isInitialized) memoryStore.forget(signal.query) else 0
                val reply = if (count > 0) "Vergeten." else "Niet gevonden in het geheugen."
                commandInFlight = false
                val nm = prefs.networkModeOverride ?: ProfileCatalog.resolve(prefs.selectedProfileId).networkMode
                speakFeedback(reply, nm)
                return StepExecutionResult.Executed
            }
            VoiceSignal.WhatDoYouKnow -> {
                val facts = if (::memoryStore.isInitialized) memoryStore.activeFacts() else emptyList()
                val reply = if (facts.isEmpty()) "Nog niets opgeslagen." else facts.take(3).joinToString("; ") { it.text }
                commandInFlight = false
                val nm = prefs.networkModeOverride ?: ProfileCatalog.resolve(prefs.selectedProfileId).networkMode
                speakFeedback(reply, nm)
                return StepExecutionResult.Executed
            }
            VoiceSignal.Retry -> {
                val prev = lastCommandPrompt
                if (prev.isNotEmpty() && prev != cleanInput) {
                    commandInFlight = false
                    return handleCommand(prev)
                }
            }
            VoiceSignal.Skip -> {
                commandInFlight = false
                val nm = prefs.networkModeOverride ?: ProfileCatalog.resolve(prefs.selectedProfileId).networkMode
                speakFeedback("Oké, overgeslagen.", nm)
                return StepExecutionResult.Executed
            }
            VoiceSignal.Continue -> Unit
            null -> Unit
        }
        lastCommandPrompt = cleanInput
        if (::memoryStore.isInitialized) {
            memoryStore.addTurn("user", cleanInput)
            memoryStore.setActiveGoal(cleanInput)
        }
        markConversationActivity()
        // 0ms perceived acknowledgement: instant tactile pulse + immediate listening/looking state.
        triggerHapticOnly(FeedbackKind.WAKE)
        if (::audioBridge.isInitialized && audioBridge.isSilentWakewordActive) {
            audioBridge.stopSilentWakewordLoop()
        }
        if (::speechController.isInitialized && speechController.isWakewordActive) {
            speechController.stop()
        }
        if (::overlayBar.isInitialized && ::prefs.isInitialized) {
            overlayBar.setWakewordListening(false, prefs.wakewordPhrase)
            overlayBar.updateState { it.copy(hudText = LatencyPacer.phaseLabel(0L)) }
        }
        FocusModeBridge.updateConversation(
            speaker = FocusSpeaker.USER,
            liveText = cleanInput,
            userSubtitle = cleanInput,
            modelName = ProfileCatalog.resolve(prefs.selectedProfileId).model,
        )
        scheduleAutoFocusCheck()

        return try {
            LoftLog.debug("router", "Routing command (${cleanInput.length} chars)")
            val snapshot = snapshotUiTree()
            when (val decision = CommandRouter.route(cleanInput, snapshot)) {
                is RouteDecision.Control -> {
                    when (decision.signal) {
                        ControlSignal.USER_TAKEOVER -> {
                            handleStopRequested("Spraakcommando: stop")
                            StepExecutionResult.Executed
                        }
                        ControlSignal.RESUME_LOFT -> {
                            ServiceBridge.clearPause()
                            if (::overlayBar.isInitialized) {
                                overlayBar.showError(null)
                                overlayBar.updateState { it.copy(hudText = "Loft hervat") }
                            }
                            StepExecutionResult.Executed
                        }
                    }
                }

                is RouteDecision.Tier0 -> {
                    LoftLog.info("router", "Tier0 matched (${decision.steps.size} steps)")
                    publishTraceAndContext("tier0 · lokaal", cleanInput)
                    if (::overlayBar.isInitialized) {
                        overlayBar.showError(null)
                        overlayBar.updateState { it.copy(hudText = decision.spokenReply) }
                    }
                    val outcome = executeValidatedBatch(
                        steps = decision.steps,
                        expectedPackage = snapshot.packageName.ifBlank { null },
                    )
                    if (outcome is StepExecutionResult.Executed) {
                        triggerFeedback(FeedbackKind.DONE)
                    }
                    outcome
                }

                is RouteDecision.Tier1 -> {
                    val targetLabel = decision.matchedNode.text
                        .ifBlank { decision.matchedNode.contentDescription }
                        .ifBlank { decision.step.label }
                    LoftLog.info("router", "Tier1 matched unique node=${decision.matchedNode.id}")
                    publishTraceAndContext("tier1 · ui-node", "$cleanInput $targetLabel")
                    if (::overlayBar.isInitialized) {
                        overlayBar.showError(null)
                        overlayBar.updateState { it.copy(hudText = "Tik: $targetLabel") }
                    }
                    val outcome = executeValidatedBatch(
                        steps = listOf(decision.step),
                        expectedPackage = snapshot.packageName.ifBlank { null },
                        targetLabels = listOf(targetLabel),
                    )
                    if (outcome is StepExecutionResult.Executed) {
                        triggerFeedback(FeedbackKind.DONE)
                    }
                    outcome
                }

                is RouteDecision.Tier2 -> executeTier2Command(decision.prompt, snapshot)
            }
        } finally {
            commandInFlight = false
            markConversationActivity()
            scheduleAutoFocusCheck()
            syncWakewordLoop()
        }
    }

    private suspend fun executeTier2Command(
        prompt: String,
        snapshot: UiSnapshot,
        audioBase64Wav: String? = null,
    ): StepExecutionResult {
        if (isSensorsHardBlocked()) {
            LoftLog.debug("privacy", "Blocked executeTier2Command while privacyPaused/manuallyQuit")
            return StepExecutionResult.Failed("Loft staat in Privacy-pauze.")
        }
        if (!::prefs.isInitialized || !::tier2Executor.isInitialized) {
            return StepExecutionResult.Failed("Tier 2 engine is nog niet klaar.")
        }

        val profile = ProfileCatalog.resolve(prefs.selectedProfileId)
        val effectiveNetworkMode = prefs.networkModeOverride ?: profile.networkMode
        val customBaseUrl = prefs.customLanBaseUrl.ifBlank { null }

        var currentSnapshot = snapshot
        var currentPrompt = prompt
        var currentAudio = audioBase64Wav
        var lastOutcome: StepExecutionResult = StepExecutionResult.Executed

        for (round in 1..MAX_TIER2_ROUNDS) {
            if (!coroutineContext.isActive) {
                return StepExecutionResult.Failed("Opdracht geannuleerd.")
            }

            val modelOverride = if (profile.provider == ProviderKind.GEMINI_LIVE) {
                ProfileCatalog.byId("google-ultra-fast")?.model ?: "gemini-4-neon"
            } else {
                null
            }
            val useDeepModel = !profile.deepModel.isNullOrBlank() &&
                CommandRouter.isComplexReasoningPrompt(currentPrompt)
            val selectedModel = modelOverride ?: ProfileCatalog.selectModel(profile, preferDeep = useDeepModel)
            val isDeep = (useDeepModel && !profile.deepModel.isNullOrBlank()) ||
                profile.id == "google-ultra-deep" ||
                selectedModel.contains("carbon", ignoreCase = true)
            val traceLabel = "$selectedModel · ${if (isDeep) "deep" else "fast"}"
            publishTraceAndContext(
                traceLabel = traceLabel,
                intentText = currentPrompt,
                profile = profile,
                effectiveMode = effectiveNetworkMode,
            )

            if (::overlayBar.isInitialized) {
                overlayBar.showError(null)
                overlayBar.updateState {
                    it.copy(hudText = if (round == 1) "Denken…" else "Vervolgstap $round/$MAX_TIER2_ROUNDS…")
                }
            }
            FocusModeBridge.updateConversation(
                speaker = FocusSpeaker.THINKING,
                liveText = if (round == 1) "Loft denkt na…" else "Vervolgstap $round/$MAX_TIER2_ROUNDS…",
                userSubtitle = currentPrompt,
                modelName = selectedModel,
            )
            scheduleAutoFocusCheck()

            val captureEdge = LatencyPacer.captureMaxEdge(isDeep)
            val captureStartedNanos = System.nanoTime()
            var capturedAtNanos = 0L
            val screenshotBase64 = if (effectiveNetworkMode != NetworkMode.AIR_GAPPED &&
                !currentSnapshot.isSecure &&
                profile.supportsVision
            ) {
                val turboSlot = TurboLiveProjectionService.latestFrame.value
                if (TurboLiveProjectionService.active.value && turboSlot != null) {
                    capturedAtNanos = turboSlot.capturedAtNanos
                    Base64.getEncoder().encodeToString(turboSlot.jpegBytes)
                } else {
                    when (val frame = captureFrame(maxEdge = captureEdge)) {
                        is CaptureResult.Success -> {
                            capturedAtNanos = frame.capturedAtNanos
                            latencyTracker.record("capture", (System.nanoTime() - captureStartedNanos) / 1_000_000L)
                            Base64.getEncoder().encodeToString(frame.jpegBytes)
                        }
                        else -> null
                    }
                }
            } else {
                null
            }

            val epochBeforeRequest = ServiceBridge.status.value.epoch
            val revBeforeRequest = instructionRevision.current
            val roundStartMs = System.currentTimeMillis()
            val pacerSeed = roundStartMs.toInt()
            var fillerSpoken = false
            val pacerJob = serviceScope.launch {
                while (isActive && !isSensorsHardBlocked()) {
                    delay(LatencyPacer.PHASE_TICK_MS)
                    val elapsed = System.currentTimeMillis() - roundStartMs
                    if (::overlayBar.isInitialized) {
                        overlayBar.updateState {
                            it.copy(hudText = LatencyPacer.phaseLabel(elapsed, round, MAX_TIER2_ROUNDS))
                        }
                    }
                    FocusModeBridge.updateConversation(
                        speaker = FocusSpeaker.THINKING,
                        liveText = LatencyPacer.focusLabel(elapsed, round, MAX_TIER2_ROUNDS),
                        userSubtitle = currentPrompt,
                        modelName = selectedModel,
                    )
                    if (LatencyPacer.shouldSpeakFiller(
                            elapsedMs = elapsed,
                            alreadySpoken = fillerSpoken,
                            isMuted = isSensorsHardBlocked() ||
                                LoftPrefs.normalizeTtsEngine(prefs.ttsEngine) == LoftPrefs.TTS_OFF,
                            round = round,
                        )
                    ) {
                        fillerSpoken = true
                        val filler = LatencyPacer.pickFiller(pacerSeed)
                        LoftLog.debug("latency", "Speaking micro-filler after ${elapsed}ms: $filler")
                        if (::speechOutput.isInitialized) {
                            speechOutput.speak(filler, LoftPrefs.TTS_ANDROID, effectiveNetworkMode)
                        }
                    }
                }
            }
            val result = try {
                tier2Executor.execute(
                    prompt = currentPrompt,
                    profile = profile,
                    networkMode = effectiveNetworkMode,
                    snapshot = currentSnapshot,
                    screenshotBase64Jpeg = screenshotBase64,
                    audioBase64Wav = currentAudio,
                    customBaseUrl = customBaseUrl,
                    personaDirective = buildCurrentPersonaDirective(),
                )
            } finally {
                pacerJob.cancel()
                if (fillerSpoken && ::speechOutput.isInitialized) {
                    speechOutput.stop()
                }
            }

            // Abort immediately if Stop, a newer instruction revision, or session change happened.
            if (!coroutineContext.isActive ||
                ServiceBridge.status.value.epoch != epochBeforeRequest ||
                !instructionRevision.isCurrent(revBeforeRequest)
            ) {
                if (!instructionRevision.isCurrent(revBeforeRequest)) {
                    latencyTracker.recordRevisionCancel()
                }
                LoftLog.info("tier2", "Discarded Tier 2 round $round result after session stop/revision change")
                return StepExecutionResult.Failed("Gestopt door nieuwere opdracht.")
            }
            latencyTracker.record("decision", (System.currentTimeMillis() - roundStartMs).coerceAtLeast(0L))
            if (result is Tier2Result.ActionPlan && result.steps.isNotEmpty() && capturedAtNanos > 0L) {
                val actionNames = result.steps.map { it.javaClass.simpleName }
                val ageCheck = FrameAgeGate.check(actionNames, capturedAtNanos)
                latencyTracker.record("frameAgeAtDispatch", ageCheck.frameAgeMs)
                if (!ageCheck.fresh) {
                    latencyTracker.recordStaleReject()
                    LoftLog.warn("guard", "Stale frame rejected (${ageCheck.frameAgeMs}ms > ${ageCheck.limitMs}ms) — replanning")
                    logPerfSummaryIfNeeded(round)
                    return StepExecutionResult.Failed("Schermbeeld was verouderd (${ageCheck.frameAgeMs}ms). Probeer opnieuw.")
                }
            }
            logPerfSummaryIfNeeded(round)

            when (result) {
                is Tier2Result.ActionPlan -> {
                    val replyText = result.spokenReply.ifBlank { "Actie uitvoeren…" }
                    publishTraceAndContext(
                        traceLabel = traceLabel,
                        intentText = "$currentPrompt $replyText",
                        profile = profile,
                        effectiveMode = effectiveNetworkMode,
                    )
                    if (::overlayBar.isInitialized) {
                        overlayBar.showError(null)
                        overlayBar.updateState { it.copy(hudText = replyText) }
                    }
                    FocusModeBridge.updateConversation(
                        speaker = FocusSpeaker.LOFT,
                        liveText = replyText,
                        modelName = selectedModel,
                    )
                    lastOutcome = executeValidatedBatch(
                        steps = result.steps,
                        expectedPackage = currentSnapshot.packageName.ifBlank { null },
                        targetLabels = result.targetLabels,
                    )
                    if (lastOutcome is StepExecutionResult.Failed) {
                        return lastOutcome
                    }
                    if (!result.needsFollowUp || round >= MAX_TIER2_ROUNDS) {
                        triggerFeedback(FeedbackKind.DONE)
                        speakFeedback(result.spokenReply, effectiveNetworkMode)
                        return lastOutcome
                    }

                    // Prepare next bounded continuation round with full Stop/epoch/cancel recheck.
                    val epochAfterBatch = ServiceBridge.status.value.epoch
                    delay(TIER2_FOLLOWUP_SETTLE_MS)
                    if (!coroutineContext.isActive ||
                        ServiceBridge.status.value.epoch != epochAfterBatch ||
                        ServiceBridge.status.value.owner == ControlOwner.USER_PAUSED
                    ) {
                        LoftLog.info("tier2", "Aborted Tier 2 continuation before round ${round + 1}")
                        return StepExecutionResult.Failed("Vervolgstap gestopt.")
                    }
                    currentSnapshot = snapshotUiTree()
                    if (currentSnapshot.isSecure) {
                        LoftLog.warn("tier2", "Stopped Tier 2 continuation: active screen is FLAG_SECURE")
                        return StepExecutionResult.Failed("Gestopt: beveiligd scherm actief.")
                    }
                    currentAudio = null
                    currentPrompt = if (prompt.isNotBlank()) {
                        "Vervolg op opdracht: $prompt (ronde ${round + 1}/$MAX_TIER2_ROUNDS)"
                    } else {
                        "Vervolg op spraakopdracht (ronde ${round + 1}/$MAX_TIER2_ROUNDS)"
                    }
                }

                is Tier2Result.ReplyOnly -> {
                    publishTraceAndContext(
                        traceLabel = traceLabel,
                        intentText = "$currentPrompt ${result.spokenReply}",
                        profile = profile,
                        effectiveMode = effectiveNetworkMode,
                    )
                    if (::overlayBar.isInitialized) {
                        overlayBar.showError(null)
                        overlayBar.updateState { it.copy(hudText = result.spokenReply) }
                    }
                    FocusModeBridge.updateConversation(
                        speaker = FocusSpeaker.LOFT,
                        liveText = result.spokenReply,
                        modelName = selectedModel,
                    )
                    triggerFeedback(FeedbackKind.DONE)
                    speakFeedback(result.spokenReply, effectiveNetworkMode)
                    return StepExecutionResult.Executed
                }

                is Tier2Result.Blocked -> {
                    triggerFeedback(FeedbackKind.ERROR)
                    if (::overlayBar.isInitialized) {
                        overlayBar.updateState {
                            it.copy(hudText = if (result.needsKey) "Sleutel vereist" else "Lokaal actief")
                        }
                        overlayBar.showError(result.userMessage)
                    }
                    return StepExecutionResult.Failed(result.userMessage)
                }

                is Tier2Result.Error -> {
                    triggerFeedback(FeedbackKind.ERROR)
                    if (::overlayBar.isInitialized) {
                        overlayBar.updateState { it.copy(hudText = "Fout") }
                        overlayBar.showError(result.userMessage)
                    }
                    return StepExecutionResult.Failed(result.userMessage)
                }
            }
        }
        return lastOutcome
    }

    private fun handleMicToggle(active: Boolean) {
        if (!::speechController.isInitialized || !::audioBridge.isInitialized) return
        if (active && isSensorsHardBlocked()) {
            manualMicActive = false
            if (::overlayBar.isInitialized) {
                overlayBar.updateState { it.copy(micActive = false) }
            }
            LoftLog.debug("privacy", "Blocked manual mic activation while privacyPaused/manuallyQuit")
            return
        }

        if (!active) {
            if (audioBridge.isRecordingUtterance) {
                LoftLog.info("speech", "2nd Mic tap detected during AudioRecord capture -> stopping early and sending")
                audioBridge.stopUtteranceEarly()
                if (::overlayBar.isInitialized) {
                    overlayBar.updateState { it.copy(micActive = false, hudText = "Verwerken…") }
                }
                return
            }
            manualMicActive = false
            directAudioFallbackJob?.cancel()
            directAudioFallbackJob = null
            stopLiveSession(reason = "Gebruiker zette microfoon uit")
            speechController.stop()
            if (::overlayBar.isInitialized) {
                overlayBar.updateState {
                    it.copy(micActive = false, hudText = OverlayUiState.IDLE_PROMPT_TEXT)
                }
            }
            syncWakewordLoop()
            return
        }

        if (!speechController.hasRecordPermission()) {
            manualMicActive = false
            if (::overlayBar.isInitialized) {
                overlayBar.updateState { it.copy(micActive = false) }
                overlayBar.showError("Microfoonpermissie vereist om te luisteren.")
            }
            return
        }

        // Pause wakeword loop cleanly while manual Mic capture or Live session owns the microphone.
        audioBridge.stopSilentWakewordLoop()
        speechController.resetPermissionBlock()
        speechController.stop()
        if (::overlayBar.isInitialized) {
            overlayBar.setWakewordListening(false, prefs.wakewordPhrase)
            overlayBar.showError(null)
        }

        val profile = ProfileCatalog.resolve(prefs.selectedProfileId)
        val effectiveNetworkMode = prefs.networkModeOverride ?: profile.networkMode
        val googleKey = vault.readKey("google")?.trim().orEmpty()

        if (profile.supportsLiveAudio &&
            effectiveNetworkMode != NetworkMode.AIR_GAPPED &&
            googleKey.isNotEmpty()
        ) {
            startGeminiLiveSession(googleKey, profile.model, effectiveNetworkMode)
            return
        }

        startOneShotVoiceCapture()
    }

    private fun startOneShotVoiceCapture() {
        if (isSensorsHardBlocked()) return
        manualMicActive = true
        markConversationActivity()
        voiceForegroundNotifier.start(this, "Luisteren naar spraakopdracht")
        if (::overlayBar.isInitialized) {
            overlayBar.updateState { it.copy(micActive = true, hudText = "Luisteren…") }
        }
        FocusModeBridge.updateConversation(
            speaker = FocusSpeaker.LISTENING,
            liveText = "Luisteren…",
            modelName = ProfileCatalog.resolve(prefs.selectedProfileId).model,
        )
        scheduleAutoFocusCheck()
        speechController.listenOnce(
            onResult = { transcript ->
                manualMicActive = false
                if (::overlayBar.isInitialized) {
                    overlayBar.updateState { it.copy(micActive = false, hudText = transcript) }
                }
                FocusModeBridge.updateConversation(
                    speaker = FocusSpeaker.USER,
                    liveText = transcript,
                    userSubtitle = transcript,
                )
                serviceScope.launch {
                    handleCommand(transcript)
                    syncWakewordLoop()
                }
            },
            onFallbackAudioNeeded = { reason, speechServicePkg ->
                startDirectAudioFallback(reason, speechServicePkg)
            },
            onError = { errorMsg ->
                manualMicActive = false
                if (::overlayBar.isInitialized) {
                    overlayBar.updateState {
                        it.copy(micActive = false, hudText = OverlayUiState.IDLE_PROMPT_TEXT)
                    }
                    overlayBar.showError(errorMsg)
                }
                FocusModeBridge.setAudioLevel(0f)
                syncWakewordLoop()
            },
        )
    }

    private fun startDirectAudioFallback(
        reason: String,
        speechServicePkg: String?,
    ) {
        if (isSensorsHardBlocked()) return
        if (!::prefs.isInitialized || !::audioBridge.isInitialized) {
            manualMicActive = false
            syncWakewordLoop()
            return
        }

        val profile = ProfileCatalog.resolve(prefs.selectedProfileId)
        val effectiveNetworkMode = prefs.networkModeOverride ?: profile.networkMode
        if (effectiveNetworkMode == NetworkMode.AIR_GAPPED) {
            manualMicActive = false
            val pkgHint = speechServicePkg?.let { " ($it)" }.orEmpty()
            val message = "Android spraakdienst mist microfoonrechten$pkgHint — open Instellen voor 1-tap herstel."
            LoftLog.warn("speech", "Direct audio cloud fallback skipped in AIR_GAPPED: $reason")
            if (::overlayBar.isInitialized) {
                overlayBar.updateState {
                    it.copy(micActive = false, hudText = "Spraakdienst geblokkeerd")
                }
                overlayBar.showError(message)
            }
            syncWakewordLoop()
            return
        }

        LoftLog.info("speech", "Switching manual mic to direct AudioRecord WAV fallback ($reason)")
        voiceForegroundNotifier.start(this, "Directe microfoonopname actief")
        if (::overlayBar.isInitialized) {
            overlayBar.updateState { it.copy(micActive = true, hudText = "Direct opnemen…") }
        }
        FocusModeBridge.updateConversation(
            speaker = FocusSpeaker.LISTENING,
            liveText = "Spreek nu…",
            modelName = profile.model,
        )
        scheduleAutoFocusCheck()

        directAudioFallbackJob?.cancel()
        directAudioFallbackJob = serviceScope.launch {
            try {
                val wavBytes = audioBridge.recordUtteranceWav()
                manualMicActive = false
                if (wavBytes == null || wavBytes.isEmpty()) {
                    if (::overlayBar.isInitialized) {
                        overlayBar.updateState {
                            it.copy(micActive = false, hudText = OverlayUiState.IDLE_PROMPT_TEXT)
                        }
                        overlayBar.showError("Geen spraak gehoord via directe microfoon.")
                    }
                    FocusModeBridge.setAudioLevel(0f)
                    return@launch
                }

                if (::overlayBar.isInitialized) {
                    overlayBar.updateState { it.copy(micActive = false, hudText = "Verwerken…") }
                }
                val audioBase64Wav = Base64.getEncoder().encodeToString(wavBytes)
                val snapshot = snapshotUiTree()
                commandInFlight = true
                try {
                    executeTier2Command(
                        prompt = "",
                        snapshot = snapshot,
                        audioBase64Wav = audioBase64Wav,
                    )
                } finally {
                    commandInFlight = false
                }
            } catch (t: Throwable) {
                manualMicActive = false
                val safe = LoftLog.sanitize(t.message ?: t.javaClass.simpleName)
                LoftLog.error("speech", "Direct audio fallback failed: $safe")
                if (::overlayBar.isInitialized) {
                    overlayBar.updateState { it.copy(micActive = false, hudText = "Fout") }
                    overlayBar.showError("Directe spraakopname mislukt: $safe")
                }
            } finally {
                directAudioFallbackJob = null
                syncWakewordLoop()
            }
        }
    }

    private fun handleSilentVadUtterance(wavBytes: ByteArray) {
        if (isSensorsHardBlocked()) return
        if (wavBytes.isEmpty() || commandInFlight || manualMicActive || liveSessionActive) return
        if (!::prefs.isInitialized || !::audioBridge.isInitialized) return

        val profile = ProfileCatalog.resolve(prefs.selectedProfileId)
        val effectiveNetworkMode = prefs.networkModeOverride ?: profile.networkMode

        // Security invariant: never upload recorded audio to cloud in AIR_GAPPED mode.
        if (effectiveNetworkMode == NetworkMode.AIR_GAPPED) {
            LoftLog.info("wakeword", "Silent VAD utterance ignored in AIR_GAPPED (no cloud audio upload)")
            if (::overlayBar.isInitialized) {
                overlayBar.updateState { it.copy(hudText = "100% privé · gebruik Typ") }
            }
            return
        }

        commandInFlight = true
        markConversationActivity()
        triggerFeedback(FeedbackKind.WAKE)
        audioBridge.stopSilentWakewordLoop()
        if (::overlayBar.isInitialized) {
            overlayBar.setWakewordListening(false, prefs.wakewordPhrase)
            overlayBar.updateState { it.copy(hudText = "Verwerken…") }
        }
        FocusModeBridge.updateConversation(
            speaker = FocusSpeaker.THINKING,
            liveText = "Loft luistert en verwerkt…",
            modelName = profile.model,
        )
        scheduleAutoFocusCheck()

        silentVadCommandJob?.cancel()
        silentVadCommandJob = serviceScope.launch {
            try {
                val audioBase64Wav = Base64.getEncoder().encodeToString(wavBytes)
                val snapshot = snapshotUiTree()
                executeTier2Command(
                    prompt = "",
                    snapshot = snapshot,
                    audioBase64Wav = audioBase64Wav,
                )
            } catch (t: Throwable) {
                val safe = LoftLog.sanitize(t.message ?: t.javaClass.simpleName)
                LoftLog.error("wakeword", "Silent VAD utterance handling failed: $safe")
                if (::overlayBar.isInitialized) {
                    overlayBar.showError("Spraakverwerking mislukt: $safe")
                }
            } finally {
                commandInFlight = false
                silentVadCommandJob = null
                markConversationActivity()
                scheduleAutoFocusCheck()
                FocusModeBridge.setAudioLevel(0f)
                syncWakewordLoop()
            }
        }
    }

    private fun startGeminiLiveSession(
        apiKey: String,
        model: String,
        networkMode: NetworkMode,
    ) {
        if (isSensorsHardBlocked()) return
        liveSessionActive = true
        manualMicActive = true
        markConversationActivity()
        publishTraceAndContext(
            traceLabel = "$model · live",
            profile = ProfileCatalog.resolve(prefs.selectedProfileId),
            effectiveMode = networkMode,
        )
        voiceForegroundNotifier.start(this, "Gemini Live spraak actief")
        if (::overlayBar.isInitialized) {
            overlayBar.updateState { it.copy(micActive = true, hudText = "Live verbinden…") }
        }
        FocusModeBridge.updateConversation(
            speaker = FocusSpeaker.THINKING,
            liveText = "Gemini Live verbinden…",
            modelName = model,
        )
        scheduleAutoFocusCheck()

        try {
            geminiLiveClient.connect(
                apiKey = apiKey,
                model = model,
                networkMode = networkMode,
                personaDirective = buildCurrentPersonaDirective(),
                listener = object : GeminiLiveClient.Listener {
                    override fun onSetupComplete() {
                        serviceScope.launch {
                            if (!liveSessionActive) return@launch
                            val started = audioBridge.startCapture(serviceScope) { pcmChunk ->
                                if (liveSessionActive) {
                                    geminiLiveClient.sendAudioChunkPcm16(pcmChunk)
                                }
                            }
                            if (!started) {
                                stopLiveSession("Kon audio-opname niet starten")
                                if (::overlayBar.isInitialized) {
                                    overlayBar.showError("Microfoon kon niet starten voor Live.")
                                }
                                syncWakewordLoop()
                                return@launch
                            }
                            if (::overlayBar.isInitialized) {
                                overlayBar.updateState { it.copy(micActive = true, hudText = "Live luisteren…") }
                            }
                            triggerFeedback(FeedbackKind.WAKE)
                            FocusModeBridge.updateConversation(
                                speaker = FocusSpeaker.LISTENING,
                                liveText = "Live verbonden — spreek maar.",
                                modelName = model,
                            )
                            scheduleAutoFocusCheck()
                            startLiveFrameLoop()
                        }
                    }

                    override fun onInputTranscript(text: String) {
                        serviceScope.launch {
                            val clean = text.trim()
                            if (clean.isNotEmpty()) {
                                markConversationActivity()
                                if (::overlayBar.isInitialized) {
                                    overlayBar.updateState { it.copy(hudText = clean) }
                                }
                                FocusModeBridge.updateConversation(
                                    speaker = FocusSpeaker.USER,
                                    liveText = clean,
                                    userSubtitle = clean,
                                    modelName = model,
                                )
                            }
                        }
                    }

                    override fun onOutputTranscript(text: String) {
                        serviceScope.launch {
                            val clean = text.trim()
                            if (clean.isNotEmpty()) {
                                markConversationActivity()
                                if (::overlayBar.isInitialized) {
                                    overlayBar.updateState { it.copy(hudText = clean) }
                                }
                                FocusModeBridge.updateConversation(
                                    speaker = FocusSpeaker.LOFT,
                                    liveText = clean,
                                    modelName = model,
                                )
                            }
                        }
                    }

                    override fun onAudioPcm24k(pcmBytes: ByteArray) {
                        if (liveSessionActive) {
                            audioBridge.playPcm24k(pcmBytes)
                        }
                    }

                    override fun onToolCall(callId: String, name: String, steps: List<LoftStep>) {
                        serviceScope.launch {
                            val snap = snapshotUiTree()
                            val outcome = executeValidatedBatch(
                                steps = steps,
                                expectedPackage = snap.packageName.ifBlank { null },
                            )
                            val outputText = when (outcome) {
                                is StepExecutionResult.Executed -> "ok"
                                is StepExecutionResult.Failed -> "failed: ${outcome.reason}"
                            }
                            val nextFrame = if (!snap.isSecure) {
                                when (val cap = captureFrame(maxEdge = 1024)) {
                                    is CaptureResult.Success -> cap.jpegBytes
                                    else -> null
                                }
                            } else {
                                null
                            }
                            geminiLiveClient.sendToolResponse(
                                callId = callId,
                                output = outputText,
                                name = name,
                                jpegBytes = nextFrame,
                            )
                        }
                    }

                    override fun onInterrupted() {
                        audioBridge.stopPlayback()
                        FocusModeBridge.setAudioLevel(0f)
                    }

                    override fun onError(message: String, cause: Throwable?) {
                        serviceScope.launch {
                            triggerFeedback(FeedbackKind.ERROR)
                            stopLiveSession("Live fout")
                            if (::overlayBar.isInitialized) {
                                overlayBar.showError("Gemini Live: ${LoftLog.sanitize(message)}")
                            }
                            syncWakewordLoop()
                        }
                    }

                    override fun onClosed(code: Int, reason: String) {
                        serviceScope.launch {
                            stopLiveSession("Live gesloten")
                            syncWakewordLoop()
                        }
                    }
                },
            )
        } catch (t: Throwable) {
            stopLiveSession("Live geblokkeerd")
            val safe = LoftLog.sanitize(t.message ?: t.javaClass.simpleName)
            LoftLog.warn("gemini-live", "Could not start Live session: $safe")
            if (::overlayBar.isInitialized) {
                overlayBar.showError(safe)
            }
            syncWakewordLoop()
        }
    }

    private fun startLiveFrameLoop() {
        liveFrameJob?.cancel()
        TurboLiveProjectionService.onFrameListener = { slot ->
            if (liveSessionActive && geminiLiveClient.isConnected() && !ServiceBridge.status.value.isSecureWindow) {
                geminiLiveClient.sendScreenFrameJpeg(slot.jpegBytes)
            }
        }
        liveFrameJob = serviceScope.launch {
            while (isActive && liveSessionActive && geminiLiveClient.isConnected()) {
                if (TurboLiveProjectionService.active.value) {
                    delay(500L)
                    continue
                }
                val status = ServiceBridge.status.value
                if (!status.isSecureWindow) {
                    val frame = capturer.capture(
                        service = this@LoftAccessibilityService,
                        isSecureWindow = status.isSecureWindow,
                        maxEdge = LatencyPacer.FAST_CAPTURE_MAX_EDGE,
                        skipUnchanged = true,
                    )
                    when (frame) {
                        is CaptureResult.Success -> if (liveSessionActive) {
                            geminiLiveClient.sendScreenFrameJpeg(frame.jpegBytes)
                        }
                        is CaptureResult.Unchanged -> latencyTracker.recordSkippedFrame()
                        else -> Unit
                    }
                }
                delay(1_050L)
            }
        }
    }

    private fun stopLiveSession(reason: String) {
        TurboLiveProjectionService.onFrameListener = null
        liveSessionActive = false
        manualMicActive = false
        liveFrameJob?.cancel()
        liveFrameJob = null
        geminiLiveClient.close(reason)
        if (::audioBridge.isInitialized) {
            audioBridge.stopCapture()
            audioBridge.stopPlayback()
        }
        FocusModeBridge.setAudioLevel(0f)
        if (::overlayBar.isInitialized) {
            overlayBar.updateState { it.copy(micActive = false) }
        }
    }

    private fun syncWakewordLoop() {
        if (!::prefs.isInitialized ||
            !::speechController.isInitialized ||
            !::audioBridge.isInitialized ||
            !::overlayBar.isInitialized
        ) return
        try {
            val status = ServiceBridge.status.value
            val phrase = prefs.wakewordPhrase
            val wakeMode = prefs.wakewordMode
            if (isSensorsHardBlocked()) {
                audioBridge.hardMute()
                speechController.hardMute()
                overlayBar.setWakewordListening(false, phrase)
                voiceForegroundNotifier.hardMute(this)
                return
            }
            val canListenInBackground = wakeMode != LoftPrefs.WAKEWORD_OFF &&
                isScreenInteractive() &&
                speechController.hasRecordPermission() &&
                status.connected &&
                status.owner != ControlOwner.USER_PAUSED &&
                !manualMicActive &&
                !liveSessionActive &&
                !commandInFlight &&
                !ttsSpeaking

            if (!canListenInBackground) {
                if (audioBridge.isSilentWakewordActive) {
                    audioBridge.stopSilentWakewordLoop()
                }
                if (speechController.isWakewordActive) {
                    speechController.stop()
                }
                overlayBar.setWakewordListening(false, phrase)
                if (!manualMicActive && !liveSessionActive && !commandInFlight && !ttsSpeaking) {
                    voiceForegroundNotifier.stop(this)
                }
                return
            }

            when (wakeMode) {
                LoftPrefs.WAKEWORD_SILENT_VAD -> {
                    if (speechController.isWakewordActive) {
                        speechController.stop()
                    }
                    voiceForegroundNotifier.start(this, "Stil luisteren (VAD)")
                    overlayBar.setWakewordListening(true, phrase)
                    if (!audioBridge.isSilentWakewordActive) {
                        val started = audioBridge.startSilentWakewordLoop(
                            scope = serviceScope,
                            onSpeechDetected = { wavBytes ->
                                handleSilentVadUtterance(wavBytes)
                            },
                            onAudioLevel = { level ->
                                FocusModeBridge.setAudioLevel(level)
                            },
                        )
                        if (!started) {
                            overlayBar.setWakewordListening(false, phrase)
                            voiceForegroundNotifier.stop(this)
                        }
                    }
                }

                LoftPrefs.WAKEWORD_CONTINUOUS -> {
                    if (audioBridge.isSilentWakewordActive) {
                        audioBridge.stopSilentWakewordLoop()
                    }
                    if (speechController.isPermissionBlocked) {
                        overlayBar.setWakewordListening(false, phrase)
                        voiceForegroundNotifier.stop(this)
                        return
                    }
                    voiceForegroundNotifier.start(this, "Luistert naar \"$phrase\"")
                    overlayBar.setWakewordListening(true, phrase)
                    if (speechController.isWakewordActive) return

                    speechController.startWakewordLoop(
                        wakeword = phrase,
                        onWakeOnly = {
                            LoftLog.info("wakeword", "Wakeword \"$phrase\" detected; listening for command")
                            triggerFeedback(FeedbackKind.WAKE)
                            overlayBar.setWakewordListening(false, phrase)
                            startOneShotVoiceCapture()
                        },
                        onCommand = { command ->
                            triggerFeedback(FeedbackKind.WAKE)
                            overlayBar.setWakewordListening(false, phrase)
                            serviceScope.launch {
                                try {
                                    handleCommand(command)
                                } finally {
                                    syncWakewordLoop()
                                }
                            }
                        },
                        onStatus = { statusText ->
                            LoftLog.debug("wakeword", statusText)
                            if (speechController.isPermissionBlocked || !speechController.isWakewordActive) {
                                overlayBar.setWakewordListening(false, phrase)
                                if (!manualMicActive && !liveSessionActive && !commandInFlight) {
                                    voiceForegroundNotifier.stop(this)
                                }
                            }
                        },
                    )
                }

                else -> {
                    if (audioBridge.isSilentWakewordActive) audioBridge.stopSilentWakewordLoop()
                    if (speechController.isWakewordActive) speechController.stop()
                    overlayBar.setWakewordListening(false, phrase)
                    voiceForegroundNotifier.stop(this)
                }
            }
        } catch (t: Throwable) {
            LoftLog.error("wakeword", "syncWakewordLoop error: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun handleStopRequested(reason: String) {
        commandInFlight = false
        ttsSpeaking = false
        lastConversationActivityMs = 0L
        directAudioFallbackJob?.cancel()
        directAudioFallbackJob = null
        silentVadCommandJob?.cancel()
        silentVadCommandJob = null
        focusIdleJob?.cancel()
        focusIdleJob = null
        ttsJob?.cancel()
        ttsJob = null
        if (::speechOutput.isInitialized) {
            speechOutput.stop()
        }
        stopLiveSession(reason)
        if (::audioBridge.isInitialized) {
            audioBridge.stopSilentWakewordLoop()
        }
        approvalOverlay.dismiss(reason)
        if (::speechController.isInitialized) {
            speechController.stop()
        }
        voiceForegroundNotifier.stop(this)
        FocusModeBridge.setAudioLevel(0f)
        FocusModeBridge.updateConversation(FocusSpeaker.IDLE, FocusModeUiState.DEFAULT_IDLE_TEXT)
        if (::overlayBar.isInitialized) {
            overlayBar.setWakewordListening(false, if (::prefs.isInitialized) prefs.wakewordPhrase else LoftPrefs.DEFAULT_WAKEWORD)
            overlayBar.updateState { it.copy(micActive = false, textInputVisible = false) }
        }
        ServiceBridge.stopActiveSession(reason)
    }

    private fun openDiagnosticsScreen() {
        try {
            val intent = Intent(this, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_OPEN_DIAGNOSTICS, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
        } catch (t: Throwable) {
            LoftLog.warn("overlay", "Could not open diagnostics activity: ${t.javaClass.simpleName}")
        }
    }

    fun snapshotUiTree(): UiSnapshot {
        if (isSensorsHardBlocked()) {
            LoftLog.debug("privacy", "Blocked snapshotUiTree while privacyPaused/manuallyQuit")
            return UiSnapshot(
                packageName = "",
                isSecure = false,
                nodes = emptyList(),
                capturedAtMs = System.currentTimeMillis(),
            )
        }
        val root = try {
            rootInActiveWindow
        } catch (_: Throwable) {
            null
        }
        val pkg = root?.packageName?.toString().orEmpty()
        val isSecure = detectSecureWindow(root)
        val metrics = resources.displayMetrics
        val rawNodes = ArrayList<RawUiNode>()
        if (root != null && !isSecure) {
            collectRawNodes(root, rawNodes)
        }
        val filtered = UiTreeFilter.filterAndNormalize(
            rawNodes = rawNodes,
            screenWidthPx = metrics.widthPixels,
            screenHeightPx = metrics.heightPixels,
            isSecureWindow = isSecure,
        )
        return UiSnapshot(
            packageName = pkg,
            isSecure = isSecure,
            nodes = filtered,
            capturedAtMs = System.currentTimeMillis(),
        )
    }

    suspend fun captureFrame(maxEdge: Int = 1024): CaptureResult {
        if (isSensorsHardBlocked()) {
            LoftLog.debug("privacy", "Blocked captureFrame while privacyPaused/manuallyQuit")
            return CaptureResult.Failed("Schermopname geblokkeerd door Privacy-pauze.")
        }
        val isSecure = detectSecureWindow(
            try {
                rootInActiveWindow
            } catch (_: Throwable) {
                null
            },
        )
        return capturer.capture(this, isSecureWindow = isSecure, maxEdge = maxEdge)
    }

    suspend fun executeValidatedBatch(
        steps: List<LoftStep>,
        expectedPackage: String? = null,
        targetLabels: List<String> = emptyList(),
    ): StepExecutionResult {
        if (isSensorsHardBlocked()) {
            LoftLog.debug("privacy", "Blocked executeValidatedBatch while privacyPaused/manuallyQuit")
            return StepExecutionResult.Failed("Loft staat in Privacy-pauze.")
        }
        val initial = ServiceBridge.status.value.toSessionState()
        val batchCheck = ActionGuard.validateBatch(steps, initial)
        if (batchCheck is GuardOutcome.Rejected) {
            LoftLog.warn("guard", "Batch rejected: ${batchCheck.reason}")
            triggerFeedback(FeedbackKind.ERROR)
            if (::overlayBar.isInitialized) overlayBar.showError(batchCheck.reason)
            return StepExecutionResult.Failed(batchCheck.reason)
        }

        val targetPkg = expectedPackage ?: initial.activePackage.ifBlank { null }
        val risk = ActionGuard.classifyRisk(steps, targetLabels)
        if (ApprovalRequest.requiresApproval(risk)) {
            triggerFeedback(FeedbackKind.APPROVAL)
        }
        val approved = approvalOverlay.requireApprovalIfNeeded(
            service = this,
            steps = steps,
            targetLabels = targetLabels,
            activePackage = targetPkg.orEmpty(),
        )
        if (!approved) {
            val reason = "Actie geweigerd of verlopen."
            LoftLog.warn("guard", reason)
            triggerFeedback(FeedbackKind.ERROR)
            if (::overlayBar.isInitialized) overlayBar.showError(reason)
            return StepExecutionResult.Failed(reason)
        }

        val postApprovalState = ServiceBridge.status.value.toSessionState()
        val postApprovalCheck = ActionGuard.validateBatch(steps, postApprovalState)
        if (postApprovalCheck is GuardOutcome.Rejected) {
            LoftLog.warn("guard", "Batch rejected after approval: ${postApprovalCheck.reason}")
            triggerFeedback(FeedbackKind.ERROR)
            if (::overlayBar.isInitialized) overlayBar.showError(postApprovalCheck.reason)
            return StepExecutionResult.Failed(postApprovalCheck.reason)
        }

        val activeEpoch = ServiceBridge.beginLoftControl()
        val metrics = resources.displayMetrics

        try {
            for ((index, step) in steps.withIndex()) {
                val liveState = ServiceBridge.status.value.toSessionState()
                val recheck = ActionGuard.recheckBeforeStep(activeEpoch, targetPkg, step, liveState)
                if (recheck is GuardOutcome.Rejected) {
                    LoftLog.warn("guard", "Aborted before step ${index + 1}: ${recheck.reason}")
                    triggerFeedback(FeedbackKind.ERROR)
                    if (::overlayBar.isInitialized) overlayBar.showError(recheck.reason)
                    return StepExecutionResult.Failed(recheck.reason)
                }

                val stepResult = TouchExecutor.executeStep(
                    service = this,
                    step = step,
                    screenWidthPx = metrics.widthPixels,
                    screenHeightPx = metrics.heightPixels,
                )
                if (stepResult is StepExecutionResult.Failed) {
                    LoftLog.warn("executor", "Step ${index + 1} failed: ${stepResult.reason}")
                    triggerFeedback(FeedbackKind.ERROR)
                    if (::overlayBar.isInitialized) overlayBar.showError(stepResult.reason)
                    return stepResult
                }
            }
            return StepExecutionResult.Executed
        } finally {
            ServiceBridge.finishLoftControl()
        }
    }

    private fun detectSecureWindow(root: AccessibilityNodeInfo?): Boolean {
        if (root == null) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (root.isAccessibilityDataSensitive) return true
        }
        return containsSensitiveNode(root)
    }

    private fun containsSensitiveNode(node: AccessibilityNodeInfo, depth: Int = 0): Boolean {
        if (depth > 12) return false
        if (node.isPassword) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && node.isAccessibilityDataSensitive) {
            return true
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (containsSensitiveNode(child, depth + 1)) return true
        }
        return false
    }

    private fun collectRawNodes(
        node: AccessibilityNodeInfo,
        out: MutableList<RawUiNode>,
        depth: Int = 0,
    ) {
        if (out.size >= UiTreeFilter.MAX_NODES * 2 || depth > 24) return
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val viewId = node.viewIdResourceName.orEmpty()
        val sensitive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            node.isAccessibilityDataSensitive
        } else {
            false
        }
        out.add(
            RawUiNode(
                id = viewId.ifBlank { "node_${out.size}" },
                packageName = node.packageName?.toString().orEmpty(),
                className = node.className?.toString().orEmpty(),
                text = node.text?.toString().orEmpty(),
                contentDescription = node.contentDescription?.toString().orEmpty(),
                viewId = viewId,
                leftPx = rect.left,
                topPx = rect.top,
                rightPx = rect.right,
                bottomPx = rect.bottom,
                clickable = node.isClickable,
                editable = node.isEditable,
                scrollable = node.isScrollable,
                isPassword = node.isPassword,
                isSensitive = sensitive,
                visibleToUser = node.isVisibleToUser,
            ),
        )
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectRawNodes(child, out, depth + 1)
        }
    }

    companion object {
        private const val MAX_TIER2_ROUNDS = 3
        private const val TIER2_FOLLOWUP_SETTLE_MS = 350L
        private const val FOCUS_POST_REPLY_GRACE_MS = 12_000L
        private const val UNDO_TTL_MS = 4_000L
    }
}
