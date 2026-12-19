package app.loft.android.service

import app.loft.android.core.LoftLog
import app.loft.android.core.LoftStep
import app.loft.android.core.SessionState
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ControlOwner {
    IDLE,
    LOFT,
    USER_PAUSED,
}

data class UndoAction(
    val id: String,
    val label: String,
    val expiresAtMs: Long,
)

data class ServiceStatus(
    val connected: Boolean = false,
    val owner: ControlOwner = ControlOwner.IDLE,
    val activePackage: String = "",
    val isSecureWindow: Boolean = false,
    val epoch: Long = 1L,
    val lastEvent: String = "Wachten op AccessibilityService",
    val overlayVisible: Boolean = true,
    val lastTrace: String = "",
    val pendingUndo: UndoAction? = null,
) {
    fun toSessionState(): SessionState = SessionState(
        epoch = epoch,
        userTookOver = owner == ControlOwner.USER_PAUSED,
        isSecureWindow = isSecureWindow,
        activePackage = activePackage,
    )
}

/**
 * Coordinates live state and safe cancellation between `LoftAccessibilityService` and Compose UI.
 */
object ServiceBridge {
    private val _status = MutableStateFlow(ServiceStatus())
    val status: StateFlow<ServiceStatus> = _status.asStateFlow()

    private val _focusOverlaySuppressed = MutableStateFlow(false)

    /** True while FocusMode covers the screen; the floating bar hides without changing `overlayVisible`. */
    val focusOverlaySuppressed: StateFlow<Boolean> = _focusOverlaySuppressed.asStateFlow()

    @Volatile
    private var serviceRef: WeakReference<LoftAccessibilityService>? = null

    private val undoLock = Any()
    private val undoSequence = AtomicLong(0L)
    private var pendingUndoCallback: (() -> Unit)? = null

    @Volatile
    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    fun attachService(service: LoftAccessibilityService) {
        serviceRef = WeakReference(service)
        _status.update {
            it.copy(
                connected = true,
                owner = ControlOwner.IDLE,
                lastEvent = "AccessibilityService verbonden",
            )
        }
        LoftLog.info("bridge", "AccessibilityService attached")
    }

    fun detachService() {
        serviceRef = null
        _focusOverlaySuppressed.value = false
        synchronized(undoLock) {
            pendingUndoCallback = null
        }
        _status.update {
            it.copy(
                connected = false,
                owner = ControlOwner.IDLE,
                epoch = it.epoch + 1,
                lastEvent = "AccessibilityService ontkoppeld",
                pendingUndo = null,
            )
        }
        LoftLog.warn("bridge", "AccessibilityService detached")
    }

    fun currentService(): LoftAccessibilityService? = serviceRef?.get()

    fun updateForeground(packageName: String, isSecure: Boolean) {
        _status.update { current ->
            if (current.activePackage == packageName && current.isSecureWindow == isSecure) {
                current
            } else {
                current.copy(activePackage = packageName, isSecureWindow = isSecure)
            }
        }
    }

    fun beginLoftControl(): Long {
        var nextEpoch = 1L
        _status.update { current ->
            nextEpoch = current.epoch + 1
            current.copy(
                owner = ControlOwner.LOFT,
                epoch = nextEpoch,
                lastEvent = "Loft actief",
            )
        }
        return nextEpoch
    }

    fun finishLoftControl() {
        _status.update { current ->
            if (current.owner == ControlOwner.LOFT) {
                current.copy(owner = ControlOwner.IDLE, lastEvent = "Klaar")
            } else {
                current
            }
        }
    }

    fun stopActiveSession(reason: String = "Gestopt"): Long {
        var nextEpoch = 1L
        _status.update { current ->
            nextEpoch = current.epoch + 1
            current.copy(
                owner = ControlOwner.IDLE,
                epoch = nextEpoch,
                lastEvent = "Gestopt · $reason",
            )
        }
        LoftLog.info("stop", "Session stopped cleanly: $reason")
        return nextEpoch
    }

    fun interruptByUser(reason: String = "Jij hebt het scherm aangeraakt"): Long {
        var nextEpoch = 1L
        _status.update { current ->
            nextEpoch = current.epoch + 1
            current.copy(
                owner = ControlOwner.USER_PAUSED,
                epoch = nextEpoch,
                lastEvent = "Gepauzeerd · $reason",
            )
        }
        LoftLog.info("takeover", "User takeover detected: $reason")
        return nextEpoch
    }

    fun clearPause() {
        _status.update { current ->
            current.copy(
                owner = ControlOwner.IDLE,
                epoch = current.epoch + 1,
                lastEvent = "Klaar voor opdracht",
            )
        }
    }

    fun updateOverlayVisibility(visible: Boolean) {
        _status.update { current ->
            if (current.overlayVisible == visible) current else current.copy(overlayVisible = visible)
        }
    }

    fun updateTrace(trace: String) {
        val clean = LoftLog.sanitize(trace.trim())
        _status.update { current ->
            if (current.lastTrace == clean) current else current.copy(lastTrace = clean)
        }
    }

    fun offerUndo(
        label: String,
        ttlMs: Long = 4_000L,
        onUndo: () -> Unit,
    ) {
        val cleanLabel = LoftLog.sanitize(label.trim()).ifEmpty { "Actie" }
        val safeTtl = ttlMs.coerceIn(500L, 30_000L)
        val action = UndoAction(
            id = "undo-${undoSequence.incrementAndGet()}",
            label = cleanLabel,
            expiresAtMs = clockMs() + safeTtl,
        )
        synchronized(undoLock) {
            pendingUndoCallback = onUndo
            _status.update { it.copy(pendingUndo = action) }
        }
        LoftLog.debug("undo", "Offered undo '${action.label}' (ttl=${safeTtl}ms)")
    }

    fun executeUndo(): Boolean {
        val callback: (() -> Unit)?
        val action: UndoAction?
        synchronized(undoLock) {
            action = _status.value.pendingUndo
            callback = pendingUndoCallback
            pendingUndoCallback = null
            _status.update { it.copy(pendingUndo = null) }
        }
        if (action == null || callback == null) return false
        if (clockMs() > action.expiresAtMs) {
            LoftLog.debug("undo", "Skipped expired undo '${action.label}'")
            return false
        }
        return try {
            callback.invoke()
            LoftLog.info("undo", "Executed undo '${action.label}'")
            true
        } catch (t: Throwable) {
            LoftLog.warn("undo", "Undo '${action.label}' failed: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    fun clearUndo() {
        synchronized(undoLock) {
            pendingUndoCallback = null
            _status.update { current ->
                if (current.pendingUndo == null) current else current.copy(pendingUndo = null)
            }
        }
    }

    fun setFocusModeOverlaySuppressed(suppressed: Boolean) {
        _focusOverlaySuppressed.value = suppressed
        currentService()?.setFocusModeOverlaySuppressed(suppressed)
    }

    fun toggleOverlayVisibility(): Boolean {
        val svc = currentService() ?: return false
        return svc.toggleOverlayVisibility()
    }

    fun setOverlayVisible(visible: Boolean): Boolean {
        val svc = currentService() ?: return false
        svc.setOverlayVisible(visible)
        return true
    }

    fun speakTestPhrase(
        text: String = DEFAULT_TEST_PHRASE,
    ): Boolean {
        val svc = currentService() ?: return false
        svc.speakTestPhrase(text)
        return true
    }

    suspend fun snapshotUiTree(): UiSnapshot? = currentService()?.snapshotUiTree()

    suspend fun captureFrame(): CaptureResult {
        val svc = currentService() ?: return CaptureResult.Failed("AccessibilityService niet actief")
        return svc.captureFrame()
    }

    suspend fun executeBatch(
        steps: List<LoftStep>,
        expectedPackage: String? = null,
    ): StepExecutionResult {
        val svc = currentService() ?: return StepExecutionResult.Failed("AccessibilityService niet actief")
        return svc.executeValidatedBatch(steps, expectedPackage)
    }

    const val DEFAULT_TEST_PHRASE =
        "Loft klinkt nu zo. Volume, bas, treble en galm staan ingesteld."
}
