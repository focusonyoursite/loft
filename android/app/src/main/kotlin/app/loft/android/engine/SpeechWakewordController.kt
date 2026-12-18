package app.loft.android.engine

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import app.loft.android.core.LoftLog
import app.loft.android.core.LoftPrefs
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Active speech recognition backend selected by [SpeechWakewordController].
 */
enum class SpeechBackend(val label: String) {
    NONE("Geen"),
    ON_DEVICE("On-device (Android System)"),
    SYSTEM_DEFAULT("Systeem spraakdienst"),
    DIRECT_AUDIO_FALLBACK("Directe microfoon (AudioRecord)"),
}

/**
 * Live permission & backend status published so both the AccessibilityService and Dashboard UI
 * can distinguish app mic permissions from external Android Speech Service permissions.
 */
data class SpeechDiagnosticState(
    val activeBackend: SpeechBackend = SpeechBackend.NONE,
    val speechServiceNeedsMic: Boolean = false,
    val speechServicePackage: String? = null,
    val appNeedsMic: Boolean = false,
    val detailMessage: String = "",
)

/**
 * Shared process-wide holder for live speech backend & permission diagnostics.
 */
object SpeechDiagnostics {
    private val _state = MutableStateFlow(SpeechDiagnosticState())
    val state: StateFlow<SpeechDiagnosticState> = _state.asStateFlow()

    fun update(newState: SpeechDiagnosticState) {
        _state.value = newState
    }

    fun reset() {
        _state.value = SpeechDiagnosticState()
    }
}

/**
 * Main-thread Android [SpeechRecognizer] controller supporting:
 * 1. Preferring Android 12+ on-device recognition (`createOnDeviceSpeechRecognizer`, e.g.
 *    Android System Intelligence `com.google.android.as`) which works 100% offline and avoids
 *    broken/unpermitted external TTS/Speech services (`com.google.android.tts`).
 * 2. Automatic single failover between on-device and system default recognizers on `error=9`
 *    or language/client errors, with a strict anti-spam latch so `ERROR_INSUFFICIENT_PERMISSIONS`
 *    never triggers an infinite retry loop.
 * 3. Direct `AudioBridge` fallback callback for manual Mic tap when all SpeechRecognizers fail
 *    with `error=9` while `app.loft.android` itself holds `RECORD_AUDIO`.
 */
class SpeechWakewordController(
    private val context: Context,
) {
    private enum class Mode {
        IDLE,
        WAKEWORD_LOOP,
        LISTEN_ONCE,
    }

    private val appContext: Context = context.applicationContext ?: context
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var mode: Mode = Mode.IDLE

    @Volatile
    private var released: Boolean = false

    private val mutedFlag = AtomicBoolean(false)

    @Volatile
    private var permissionBlocked: Boolean = false

    @Volatile
    private var currentBackend: SpeechBackend = SpeechBackend.NONE

    @Volatile
    private var onDeviceLocaleOverride: String? = null

    private val failedBackends = LinkedHashSet<SpeechBackend>()
    private val triedOnDeviceLocales = LinkedHashSet<String>()

    private var recognizer: SpeechRecognizer? = null
    private var pendingRestart: Runnable? = null
    private var consecutiveErrors: Int = 0

    private var activeWakeword: String = LoftPrefs.DEFAULT_WAKEWORD
    private var wakeOnlyCallback: (() -> Unit)? = null
    private var wakeCommandCallback: ((String) -> Unit)? = null
    private var wakeStatusCallback: ((String) -> Unit)? = null

    private var onceResultCallback: ((String) -> Unit)? = null
    private var onceFallbackAudioCallback: ((reason: String, speechServicePkg: String?) -> Unit)? = null
    private var onceErrorCallback: ((String) -> Unit)? = null

    val isListening: Boolean
        get() = mode != Mode.IDLE

    val isWakewordActive: Boolean
        get() = mode == Mode.WAKEWORD_LOOP

    val isPermissionBlocked: Boolean
        get() = permissionBlocked

    val isMuted: Boolean
        get() = mutedFlag.get()

    val activeBackend: SpeechBackend
        get() = currentBackend

    val speechServiceNeedsMic: Boolean
        get() = SpeechDiagnostics.state.value.speechServiceNeedsMic

    val speechServicePackage: String?
        get() = SpeechDiagnostics.state.value.speechServicePackage

    fun hasRecordPermission(): Boolean {
        return try {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Clears the `ERROR_INSUFFICIENT_PERMISSIONS` anti-spam latch (e.g. after user toggles
     * wakeword or returns from App-info settings).
     */
    fun resetPermissionBlock() {
        runOnMain {
            permissionBlocked = false
            failedBackends.clear()
            SpeechDiagnostics.reset()
        }
    }

    /**
     * Latches or clears the privacy hard-mute guard. When muted, immediately cancels all
     * pending Handler callbacks/backoffs and destroys any active SpeechRecognizer.
     */
    fun setMuted(muted: Boolean) {
        if (muted) {
            hardMute()
        } else {
            val wasMuted = mutedFlag.getAndSet(false)
            if (wasMuted) {
                LoftLog.debug(TAG, "SpeechWakewordController unmuted")
            }
        }
    }

    /**
     * Idempotent hard-mute safe from main or background thread: immediately sets the mute latch,
     * removes all queued Handler callbacks/backoff timers, destroys the SpeechRecognizer, and
     * clears pending callbacks so nothing restarts silently in the background.
     */
    fun hardMute() {
        mutedFlag.set(true)
        stopAllInternal(logMessage = "SpeechWakewordController hard-muted")
    }

    /**
     * Stops and destroys the active SpeechRecognizer and cancels all pending Handler restart
     * callbacks without modifying the mute latch.
     */
    fun stopAll() {
        stopAllInternal(logMessage = "SpeechWakewordController stopped all sessions")
    }

    private fun stopAllInternal(logMessage: String) {
        mode = Mode.IDLE
        consecutiveErrors = 0
        try {
            mainHandler.removeCallbacksAndMessages(null)
        } catch (_: Throwable) {
            // Safe fallback on JVM test stubs.
        }
        pendingRestart = null
        runOnMain {
            cancelPendingRestart()
            mode = Mode.IDLE
            consecutiveErrors = 0
            clearOnceCallbacks()
            destroyRecognizer()
            currentBackend = SpeechBackend.NONE
            SpeechDiagnostics.reset()
            LoftLog.debug(TAG, logMessage)
        }
    }

    /**
     * Starts continuous hands-free listening for [wakeword] on the main thread with safe backoff.
     * Respects [isPermissionBlocked] so repeated service status events never cause `error=9` spam.
     */
    fun startWakewordLoop(
        wakeword: String = LoftPrefs.DEFAULT_WAKEWORD,
        onWakeOnly: () -> Unit,
        onCommand: (String) -> Unit,
        onStatus: (String) -> Unit,
    ) {
        runOnMain {
            if (!shouldAllowStart(muted = mutedFlag.get(), released = released)) {
                if (mutedFlag.get()) {
                    LoftLog.debug(TAG, "startWakewordLoop rejected: muted")
                } else {
                    onStatus("Spraakcontroller is gesloten")
                }
                return@runOnMain
            }
            if (!hasRecordPermission()) {
                LoftLog.warn(TAG, "Wakeword loop skipped: app.loft.android lacks RECORD_AUDIO")
                permissionBlocked = true
                mode = Mode.IDLE
                publishDiagnostic(
                    backend = SpeechBackend.NONE,
                    speechServiceNeedsMic = false,
                    speechServicePkg = null,
                    appNeedsMic = true,
                    detail = "Loft mist microfoonrechten (RECORD_AUDIO).",
                )
                onStatus("Microfoonrechten vereist")
                return@runOnMain
            }
            if (permissionBlocked) {
                // Already diagnosed and latched; wait for user to retry or grant speech service permission.
                return@runOnMain
            }

            cancelPendingRestart()
            clearOnceCallbacks()
            activeWakeword = wakeword.trim().ifBlank { LoftPrefs.DEFAULT_WAKEWORD }
            wakeOnlyCallback = onWakeOnly
            wakeCommandCallback = onCommand
            wakeStatusCallback = onStatus
            consecutiveErrors = 0
            mode = Mode.WAKEWORD_LOOP

            LoftLog.info(TAG, "Wakeword loop started for \"$activeWakeword\"")
            onStatus("Luistert naar \"$activeWakeword\"")
            startRecognizerSession(recreate = false)
        }
    }

    /**
     * Starts a single direct speech-to-command capture (for manual Mic tap without wakeword).
     */
    fun listenOnce(
        onResult: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        listenOnce(
            onResult = onResult,
            onFallbackAudioNeeded = null,
            onError = onError,
        )
    }

    /**
     * Starts a single direct speech-to-command capture with an optional direct-`AudioRecord`
     * fallback hook invoked if all `SpeechRecognizer` backends fail with `error=9` (or are
     * unavailable) while `app.loft.android` holds `RECORD_AUDIO`.
     */
    fun listenOnce(
        onResult: (String) -> Unit,
        onFallbackAudioNeeded: ((reason: String, speechServicePkg: String?) -> Unit)?,
        onError: (String) -> Unit,
    ) {
        runOnMain {
            if (!shouldAllowStart(muted = mutedFlag.get(), released = released)) {
                if (mutedFlag.get()) {
                    LoftLog.debug(TAG, "listenOnce rejected: muted")
                } else {
                    onError("Spraakcontroller is gesloten")
                }
                return@runOnMain
            }
            if (!hasRecordPermission()) {
                LoftLog.warn(TAG, "Manual mic capture skipped: app.loft.android lacks RECORD_AUDIO")
                publishDiagnostic(
                    backend = SpeechBackend.NONE,
                    speechServiceNeedsMic = false,
                    speechServicePkg = null,
                    appNeedsMic = true,
                    detail = "Loft mist microfoonrechten (RECORD_AUDIO).",
                )
                onError("Microfoonrechten vereist voor Loft")
                return@runOnMain
            }

            // Explicit manual Mic tap always gets a fresh backend attempt.
            permissionBlocked = false
            failedBackends.clear()
            cancelPendingRestart()
            stopActiveRecognizerOnly()
            onceResultCallback = onResult
            onceFallbackAudioCallback = onFallbackAudioNeeded
            onceErrorCallback = onError
            consecutiveErrors = 0
            mode = Mode.LISTEN_ONCE

            LoftLog.debug(TAG, "Starting one-shot speech capture")
            startRecognizerSession(recreate = false)
        }
    }

    /**
     * Stops any active recognition session or scheduled wakeword restart without releasing permanently.
     */
    fun stop() {
        runOnMain {
            cancelPendingRestart()
            mode = Mode.IDLE
            consecutiveErrors = 0
            clearOnceCallbacks()
            stopActiveRecognizerOnly()
            LoftLog.debug(TAG, "Speech recognition stopped")
        }
    }

    /**
     * Permanently stops and destroys the underlying [SpeechRecognizer] and clears all callbacks.
     */
    fun release() {
        runOnMain {
            released = true
            cancelPendingRestart()
            mode = Mode.IDLE
            consecutiveErrors = 0
            clearOnceCallbacks()
            clearWakeCallbacks()
            destroyRecognizer()
            LoftLog.info(TAG, "SpeechWakewordController released")
        }
    }

    private fun startRecognizerSession(recreate: Boolean) {
        if (!shouldAllowStart(muted = mutedFlag.get(), released = released) || mode == Mode.IDLE) {
            if (mutedFlag.get()) {
                LoftLog.debug(TAG, "startRecognizerSession skipped: muted")
            }
            return
        }
        if (recreate) {
            destroyRecognizer()
        }
        val activeRecognizer = ensureRecognizer()
        if (activeRecognizer == null) {
            val configuredPkg = resolveConfiguredSpeechServicePackage(appContext)
            LoftLog.warn(TAG, "No working SpeechRecognizer backend available (configured=$configuredPkg)")
            val previousMode = mode
            mode = Mode.IDLE
            if (previousMode == Mode.LISTEN_ONCE) {
                val fallback = onceFallbackAudioCallback
                val err = onceErrorCallback
                clearOnceCallbacks()
                if (fallback != null && hasRecordPermission()) {
                    publishDiagnostic(
                        backend = SpeechBackend.DIRECT_AUDIO_FALLBACK,
                        speechServiceNeedsMic = configuredPkg != null,
                        speechServicePkg = configuredPkg,
                        appNeedsMic = false,
                        detail = "Spraakdienst niet beschikbaar; directe microfoon-opname actief.",
                    )
                    fallback.invoke("Spraakdienst niet beschikbaar", configuredPkg)
                } else {
                    err?.invoke("Spraakherkenning niet beschikbaar")
                }
            } else {
                permissionBlocked = true
                wakeStatusCallback?.invoke("Spraakherkenning niet beschikbaar")
            }
            return
        }

        try {
            val localeTag = activeLocaleFor(currentBackend)
            activeRecognizer.startListening(buildRecognizerIntent(currentBackend))
            LoftLog.trace(
                TAG,
                "SpeechRecognizer.startListening (${mode.name}, backend=${currentBackend.name}, locale=$localeTag)",
            )
        } catch (e: SecurityException) {
            LoftLog.warn(TAG, "SpeechRecognizer SecurityException on ${currentBackend.name}: ${e.message}")
            handlePermissionError()
        } catch (e: Throwable) {
            LoftLog.warn(TAG, "SpeechRecognizer startListening failed (${currentBackend.name}): ${e.message}")
            if (tryFailoverToNextBackend("startListening exception")) {
                return
            }
            if (mode == Mode.LISTEN_ONCE) {
                val fallback = onceFallbackAudioCallback
                val err = onceErrorCallback
                clearOnceCallbacks()
                mode = Mode.IDLE
                if (fallback != null && hasRecordPermission()) {
                    fallback.invoke("Kon spraakdienst niet starten", resolveConfiguredSpeechServicePackage(appContext))
                } else {
                    err?.invoke("Kon microfoon niet starten")
                }
            } else if (mode == Mode.WAKEWORD_LOOP) {
                consecutiveErrors++
                scheduleWakewordRestart(
                    delayMs = computeBackoffMs(consecutiveErrors, SpeechRecognizer.ERROR_RECOGNIZER_BUSY),
                    recreate = true,
                )
            }
        }
    }

    private fun ensureRecognizer(): SpeechRecognizer? {
        recognizer?.let { existing ->
            if (currentBackend != SpeechBackend.NONE && currentBackend !in failedBackends) {
                return existing
            }
            destroyRecognizer()
        }

        val onDeviceAvail = isOnDeviceAvailable()
        val systemAvail = isSystemRecognitionAvailable()
        val chosen = chooseNextBackend(
            current = currentBackend,
            failed = failedBackends,
            onDeviceAvailable = onDeviceAvail,
            systemAvailable = systemAvail,
        )
        if (chosen == SpeechBackend.NONE) {
            currentBackend = SpeechBackend.NONE
            return null
        }

        val created = try {
            when (chosen) {
                SpeechBackend.ON_DEVICE -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
                    } else {
                        null
                    }
                }

                SpeechBackend.SYSTEM_DEFAULT -> SpeechRecognizer.createSpeechRecognizer(appContext)
                else -> null
            }
        } catch (e: Throwable) {
            LoftLog.warn(TAG, "Failed to create ${chosen.name} SpeechRecognizer: ${e.message}")
            failedBackends.add(chosen)
            null
        }

        if (created == null) {
            failedBackends.add(chosen)
            currentBackend = SpeechBackend.NONE
            return if (failedBackends.size < 2) ensureRecognizer() else null
        }

        currentBackend = chosen
        created.setRecognitionListener(recognitionListener)
        recognizer = created
        LoftLog.info(TAG, "SpeechRecognizer initialized on backend=${chosen.name}")
        publishDiagnostic(
            backend = chosen,
            speechServiceNeedsMic = false,
            speechServicePkg = null,
            appNeedsMic = false,
            detail = "Actieve spraakbackend: ${chosen.label}",
        )
        return created
    }

    private fun isOnDeviceAvailable(): Boolean {
        return try {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        } catch (_: Throwable) {
            false
        }
    }

    private fun isSystemRecognitionAvailable(): Boolean {
        return try {
            SpeechRecognizer.isRecognitionAvailable(appContext)
        } catch (_: Throwable) {
            false
        }
    }

    private fun activeLocaleFor(backend: SpeechBackend): String {
        val defaultLocale = Locale.getDefault().toLanguageTag().ifBlank { "nl-NL" }
        return if (backend == SpeechBackend.ON_DEVICE) {
            onDeviceLocaleOverride ?: defaultLocale
        } else {
            defaultLocale
        }
    }

    private fun buildRecognizerIntent(backend: SpeechBackend): Intent {
        val localeTag = activeLocaleFor(backend)
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, localeTag)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            if (backend == SpeechBackend.ON_DEVICE) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
        }
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            LoftLog.trace(TAG, "onReadyForSpeech (${mode.name}, backend=${currentBackend.name})")
        }

        override fun onBeginningOfSpeech() {
            LoftLog.trace(TAG, "onBeginningOfSpeech (${mode.name})")
        }

        override fun onRmsChanged(rmsdB: Float) = Unit

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            LoftLog.trace(TAG, "onEndOfSpeech (${mode.name})")
        }

        override fun onError(error: Int) {
            if (released || mutedFlag.get()) return
            LoftLog.trace(
                TAG,
                "SpeechRecognizer error=$error (${describeErrorCode(error)}) in ${mode.name} on ${currentBackend.name}",
            )

            if (mode == Mode.IDLE) return

            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                handlePermissionError()
                return
            }

            if (currentBackend == SpeechBackend.ON_DEVICE && tryOnDeviceLocaleFallback(error)) {
                return
            }

            if (isBackendFailoverError(error) && tryFailoverToNextBackend(describeErrorCode(error))) {
                return
            }

            when (mode) {
                Mode.IDLE -> Unit

                Mode.LISTEN_ONCE -> {
                    val err = onceErrorCallback
                    clearOnceCallbacks()
                    mode = Mode.IDLE
                    err?.invoke(describeErrorDutch(error))
                }

                Mode.WAKEWORD_LOOP -> {
                    consecutiveErrors++
                    val isEmptyTimeout = error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    if (isEmptyTimeout && !shouldContinueWakewordAfterEmptyError(consecutiveErrors)) {
                        LoftLog.info(
                            TAG,
                            "Continuous wakeword paused after $consecutiveErrors idle timeouts (anti-chime cap)",
                        )
                        cancelPendingRestart()
                        mode = Mode.IDLE
                        stopActiveRecognizerOnly()
                        wakeStatusCallback?.invoke("Continue-modus gepauzeerd na stilte (kies Stil VAD)")
                        return
                    }
                    val delayMs = computeBackoffMs(consecutiveErrors, error)
                    val shouldRecreate = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                        error == SpeechRecognizer.ERROR_CLIENT ||
                        error == SpeechRecognizer.ERROR_AUDIO
                    LoftLog.debug(
                        TAG,
                        "Wakeword backoff ${delayMs}ms after ${describeErrorCode(error)} (streak=$consecutiveErrors)",
                    )
                    scheduleWakewordRestart(delayMs = delayMs, recreate = shouldRecreate)
                }
            }
        }

        override fun onResults(results: Bundle?) {
            if (released || mutedFlag.get()) return
            val candidates = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()

            LoftLog.trace(TAG, "onResults (${mode.name}, backend=${currentBackend.name}): ${candidates.size} candidates")

            when (mode) {
                Mode.IDLE -> Unit

                Mode.LISTEN_ONCE -> {
                    val best = candidates.firstOrNull()
                    val onRes = onceResultCallback
                    val onErr = onceErrorCallback
                    clearOnceCallbacks()
                    mode = Mode.IDLE
                    if (best != null) {
                        LoftLog.debug(TAG, "Manual speech transcript received (${best.length} chars)")
                        onRes?.invoke(best)
                    } else {
                        onErr?.invoke("Geen spraak verstaan")
                    }
                }

                Mode.WAKEWORD_LOOP -> {
                    consecutiveErrors = 0
                    val match = WakewordEngine.extractFromCandidates(candidates, activeWakeword)
                    if (match.triggered) {
                        if (match.wakeOnly) {
                            LoftLog.info(TAG, "Wakeword \"$activeWakeword\" triggered (wake-only)")
                            wakeOnlyCallback?.invoke()
                        } else {
                            LoftLog.info(TAG, "Wakeword \"$activeWakeword\" command received (${match.command.length} chars)")
                            wakeCommandCallback?.invoke(match.command)
                        }
                        if (mode == Mode.WAKEWORD_LOOP) {
                            scheduleWakewordRestart(delayMs = POST_TRIGGER_COOLDOWN_MS, recreate = false)
                        }
                    } else if (mode == Mode.WAKEWORD_LOOP) {
                        scheduleWakewordRestart(delayMs = IDLE_RELISTEN_DELAY_MS, recreate = false)
                    }
                }
            }
        }

        override fun onPartialResults(partialResults: Bundle?) = Unit

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun tryOnDeviceLocaleFallback(errorCode: Int): Boolean {
        val currentLocale = activeLocaleFor(SpeechBackend.ON_DEVICE)
        triedOnDeviceLocales.add(currentLocale)
        val nextLocale = chooseNextOnDeviceLocale(
            currentLocale = currentLocale,
            triedLocales = triedOnDeviceLocales,
            errorCode = errorCode,
        ) ?: return false

        onDeviceLocaleOverride = nextLocale
        triedOnDeviceLocales.add(nextLocale)
        LoftLog.warn(
            TAG,
            "ON_DEVICE ${describeErrorCode(errorCode)} for $currentLocale; retrying ON_DEVICE with $nextLocale before SYSTEM_DEFAULT",
        )
        publishDiagnostic(
            backend = SpeechBackend.ON_DEVICE,
            speechServiceNeedsMic = false,
            speechServicePkg = null,
            appNeedsMic = false,
            detail = "On-device ($nextLocale) actief",
        )
        startRecognizerSession(recreate = false)
        return true
    }

    private fun tryFailoverToNextBackend(reason: String): Boolean {
        if (currentBackend != SpeechBackend.NONE) {
            failedBackends.add(currentBackend)
        }
        val next = chooseNextBackend(
            current = currentBackend,
            failed = failedBackends,
            onDeviceAvailable = isOnDeviceAvailable(),
            systemAvailable = isSystemRecognitionAvailable(),
        )
        if (next == SpeechBackend.NONE) return false

        LoftLog.warn(
            TAG,
            "Failing over SpeechRecognizer ${currentBackend.name} -> ${next.name} (reason=$reason)",
        )
        destroyRecognizer()
        currentBackend = SpeechBackend.NONE
        startRecognizerSession(recreate = false)
        return true
    }

    private fun handlePermissionError() {
        val appHasMic = hasRecordPermission()
        val configuredPkg = resolveConfiguredSpeechServicePackage(appContext)
        val failingBackend = currentBackend

        if (!appHasMic) {
            LoftLog.warn(
                TAG,
                "ERROR_INSUFFICIENT_PERMISSIONS: app.loft.android lacks RECORD_AUDIO permission",
            )
            latchPermissionFailure(
                appNeedsMic = true,
                speechServicePkg = null,
                detail = "Loft mist microfoonrechten (RECORD_AUDIO).",
                statusMessage = "Microfoonrechten voor Loft vereist",
            )
            return
        }

        LoftLog.warn(
            TAG,
            "ERROR_INSUFFICIENT_PERMISSIONS on ${failingBackend.name} while app.loft.android HAS RECORD_AUDIO " +
                "(voice_recognition_service=${configuredPkg ?: "unknown"})",
        )

        // Try the alternative recognizer backend once before giving up (e.g. ON_DEVICE <-> SYSTEM_DEFAULT).
        if (tryFailoverToNextBackend("ERROR_INSUFFICIENT_PERMISSIONS")) {
            return
        }

        val serviceLabel = configuredPkg ?: "systeem-spraakdienst"
        val detail = "Spraakdienst ($serviceLabel) mist microfoonrechten; Loft zelf heeft wel microfoonrechten."
        latchPermissionFailure(
            appNeedsMic = false,
            speechServicePkg = configuredPkg,
            detail = detail,
            statusMessage = "Spraakdienst ($serviceLabel) mist microfoonrechten",
        )
    }

    private fun latchPermissionFailure(
        appNeedsMic: Boolean,
        speechServicePkg: String?,
        detail: String,
        statusMessage: String,
    ) {
        cancelPendingRestart()
        val previousMode = mode
        mode = Mode.IDLE
        permissionBlocked = true
        destroyRecognizer()
        currentBackend = SpeechBackend.NONE

        publishDiagnostic(
            backend = if (!appNeedsMic && previousMode == Mode.LISTEN_ONCE && onceFallbackAudioCallback != null) {
                SpeechBackend.DIRECT_AUDIO_FALLBACK
            } else {
                SpeechBackend.NONE
            },
            speechServiceNeedsMic = !appNeedsMic,
            speechServicePkg = speechServicePkg,
            appNeedsMic = appNeedsMic,
            detail = detail,
        )

        if (previousMode == Mode.LISTEN_ONCE) {
            val fallback = onceFallbackAudioCallback
            val err = onceErrorCallback
            clearOnceCallbacks()
            if (!appNeedsMic && fallback != null) {
                LoftLog.info(TAG, "Switching manual Mic tap to direct AudioRecord fallback")
                fallback.invoke(detail, speechServicePkg)
            } else {
                err?.invoke(statusMessage)
            }
        } else {
            wakeStatusCallback?.invoke(statusMessage)
        }
    }

    private fun publishDiagnostic(
        backend: SpeechBackend,
        speechServiceNeedsMic: Boolean,
        speechServicePkg: String?,
        appNeedsMic: Boolean,
        detail: String,
    ) {
        SpeechDiagnostics.update(
            SpeechDiagnosticState(
                activeBackend = backend,
                speechServiceNeedsMic = speechServiceNeedsMic,
                speechServicePackage = speechServicePkg,
                appNeedsMic = appNeedsMic,
                detailMessage = detail,
            ),
        )
    }

    private fun scheduleWakewordRestart(delayMs: Long, recreate: Boolean) {
        cancelPendingRestart()
        if (!shouldScheduleRestart(mutedFlag.get(), released, mode == Mode.WAKEWORD_LOOP, permissionBlocked)) {
            if (mutedFlag.get()) {
                LoftLog.debug(TAG, "scheduleWakewordRestart suppressed: muted")
            }
            return
        }
        val task = Runnable {
            pendingRestart = null
            if (shouldScheduleRestart(mutedFlag.get(), released, mode == Mode.WAKEWORD_LOOP, permissionBlocked)) {
                startRecognizerSession(recreate = recreate)
            }
        }
        pendingRestart = task
        mainHandler.postDelayed(task, delayMs.coerceAtLeast(MIN_RESTART_DELAY_MS))
    }

    private fun cancelPendingRestart() {
        pendingRestart?.let { mainHandler.removeCallbacks(it) }
        pendingRestart = null
    }

    private fun stopActiveRecognizerOnly() {
        val current = recognizer ?: return
        try {
            current.cancel()
        } catch (_: Throwable) {
            // Ignore cancellation errors during teardown or idle state.
        }
    }

    private fun destroyRecognizer() {
        val current = recognizer ?: return
        recognizer = null
        try {
            current.setRecognitionListener(null)
            current.cancel()
        } catch (_: Throwable) {
            // Ignore cancel errors during destroy.
        }
        try {
            current.destroy()
        } catch (_: Throwable) {
            // Ignore destroy errors during teardown.
        }
    }

    private fun clearOnceCallbacks() {
        onceResultCallback = null
        onceFallbackAudioCallback = null
        onceErrorCallback = null
    }

    private fun clearWakeCallbacks() {
        wakeOnlyCallback = null
        wakeCommandCallback = null
        wakeStatusCallback = null
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    companion object {
        private const val TAG = "speech"
        private const val MIN_RESTART_DELAY_MS = 350L
        private const val IDLE_RELISTEN_DELAY_MS = 600L
        private const val POST_TRIGGER_COOLDOWN_MS = 1_200L
        const val FALLBACK_ON_DEVICE_LOCALE = "en-US"
        const val MAX_CONSECUTIVE_EMPTY_RESTARTS = 8

        /**
         * Pure JVM anti-chime safety cap for legacy continuous `SpeechRecognizer` wakeword loops:
         * stops restarting after [MAX_CONSECUTIVE_EMPTY_RESTARTS] consecutive `ERROR_NO_MATCH` /
         * `ERROR_SPEECH_TIMEOUT` errors so Samsung devices never chime endlessly in quiet rooms.
         */
        fun shouldContinueWakewordAfterEmptyError(consecutiveErrors: Int): Boolean {
            return consecutiveErrors < MAX_CONSECUTIVE_EMPTY_RESTARTS
        }

        /**
         * Pure JVM guard helper ensuring muted or released controllers reject all starts cleanly.
         */
        fun shouldAllowStart(muted: Boolean, released: Boolean): Boolean {
            return !muted && !released
        }

        /**
         * Pure JVM guard helper ensuring muted controllers never schedule backoff restarts.
         */
        fun shouldScheduleRestart(
            muted: Boolean,
            released: Boolean,
            isWakewordMode: Boolean,
            permissionBlocked: Boolean,
        ): Boolean {
            return !muted && !released && isWakewordMode && !permissionBlocked
        }

        /**
         * Pure JVM-testable on-device locale fallback policy:
         * When `ON_DEVICE` returns `ERROR_LANGUAGE_NOT_SUPPORTED` (12) or
         * `ERROR_LANGUAGE_UNAVAILABLE` (13) on a non-`en-US` locale (e.g. `nl-NL`),
         * retry `ON_DEVICE` with `en-US` before failing over to `SYSTEM_DEFAULT`.
         */
        fun chooseNextOnDeviceLocale(
            currentLocale: String,
            triedLocales: Set<String>,
            errorCode: Int,
        ): String? {
            if (errorCode != SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED &&
                errorCode != SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
            ) {
                return null
            }
            val cleanCurrent = currentLocale.trim()
            val alreadyTriedFallback = cleanCurrent.equals(FALLBACK_ON_DEVICE_LOCALE, ignoreCase = true) ||
                triedLocales.any { it.equals(FALLBACK_ON_DEVICE_LOCALE, ignoreCase = true) }
            return if (alreadyTriedFallback) null else FALLBACK_ON_DEVICE_LOCALE
        }

        /**
         * Pure JVM-testable backend selection & failover policy:
         * 1. Prefer Android 12+ [SpeechBackend.ON_DEVICE] (works offline & uses granted system recognizer)
         * 2. Fall back to [SpeechBackend.SYSTEM_DEFAULT] if on-device is unavailable or failed
         * 3. Return [SpeechBackend.NONE] once all available backends have failed (stopping spam)
         */
        fun chooseNextBackend(
            current: SpeechBackend,
            failed: Set<SpeechBackend>,
            onDeviceAvailable: Boolean,
            systemAvailable: Boolean,
        ): SpeechBackend {
            if (current != SpeechBackend.NONE && current !in failed) {
                return current
            }
            if (onDeviceAvailable && SpeechBackend.ON_DEVICE !in failed) {
                return SpeechBackend.ON_DEVICE
            }
            if (systemAvailable && SpeechBackend.SYSTEM_DEFAULT !in failed) {
                return SpeechBackend.SYSTEM_DEFAULT
            }
            return SpeechBackend.NONE
        }

        /**
         * Parses the package name from Android's `voice_recognition_service` component string
         * (e.g. `"com.google.android.tts/com.google.android.apps...Service"` -> `"com.google.android.tts"`).
         */
        fun parsePackageFromComponent(component: String?): String? {
            val clean = component?.trim().orEmpty()
            if (clean.isEmpty()) return null
            val pkg = clean.substringBefore('/').trim()
            return pkg.takeIf { it.isNotEmpty() && !it.contains(' ') }
        }

        /**
         * Resolves the currently configured Android speech recognition service package
         * (e.g. `com.google.android.tts`) so UI can offer a 1-tap App-info shortcut when it lacks mic permission.
         */
        fun resolveConfiguredSpeechServicePackage(context: Context): String? {
            val fromSettings = try {
                parsePackageFromComponent(
                    Settings.Secure.getString(context.contentResolver, "voice_recognition_service"),
                )
            } catch (_: Throwable) {
                null
            }
            if (fromSettings != null) return fromSettings

            return try {
                val intent = Intent(RecognitionService.SERVICE_INTERFACE)
                val services = context.packageManager.queryIntentServices(intent, 0)
                services.firstOrNull()?.serviceInfo?.packageName?.takeIf { it.isNotBlank() }
            } catch (_: Throwable) {
                null
            }
        }

        /**
         * Pure JVM-testable exponential backoff calculator preventing SpeechRecognizer hot-loops
         * and battery drain on repeated silence or recognizer-busy callbacks.
         */
        fun computeBackoffMs(consecutiveErrors: Int, errorCode: Int): Long {
            val streak = consecutiveErrors.coerceAtLeast(1)
            val shift = (streak - 1).coerceAtMost(5)
            return when (errorCode) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                -> (450L shl shift).coerceAtMost(8_000L)

                SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                    (1_200L shl shift).coerceAtMost(10_000L)

                else -> (2_000L shl shift).coerceAtMost(15_000L)
            }
        }

        private fun isBackendFailoverError(code: Int): Boolean = when (code) {
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
            SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
            -> true

            else -> false
        }

        private fun describeErrorCode(code: Int): String = when (code) {
            SpeechRecognizer.ERROR_AUDIO -> "ERROR_AUDIO"
            SpeechRecognizer.ERROR_CLIENT -> "ERROR_CLIENT"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "ERROR_INSUFFICIENT_PERMISSIONS"
            SpeechRecognizer.ERROR_NETWORK -> "ERROR_NETWORK"
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "ERROR_NETWORK_TIMEOUT"
            SpeechRecognizer.ERROR_NO_MATCH -> "ERROR_NO_MATCH"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "ERROR_RECOGNIZER_BUSY"
            SpeechRecognizer.ERROR_SERVER -> "ERROR_SERVER"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "ERROR_SPEECH_TIMEOUT"
            SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "ERROR_SERVER_DISCONNECTED"
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "ERROR_LANGUAGE_NOT_SUPPORTED"
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "ERROR_LANGUAGE_UNAVAILABLE"
            else -> "ERROR_$code"
        }

        private fun describeErrorDutch(code: Int): String = when (code) {
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
            -> "Geen spraak gehoord"

            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Spraakherkenning tijdelijk bezet"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Spraakdienst mist microfoonrechten"
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
            -> "Netwerkfout bij spraakherkenning"

            else -> "Spraakherkenning mislukt ($code)"
        }
    }
}
