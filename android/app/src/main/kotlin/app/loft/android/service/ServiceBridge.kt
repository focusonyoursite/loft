package app.loft.android.service

import app.loft.android.core.LoftLog
import app.loft.android.core.LoftStep
import app.loft.android.core.SessionState
import java.lang.ref.WeakReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ControlOwner {
    IDLE,
    LOFT,
    USER_PAUSED,
}

data class ServiceStatus(
    val connected: Boolean = false,
    val owner: ControlOwner = ControlOwner.IDLE,
    val activePackage: String = "",
    val isSecureWindow: Boolean = false,
    val epoch: Long = 1L,
    val lastEvent: String = "Wachten op AccessibilityService",
    val overlayVisible: Boolean = true,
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

    @Volatile
    private var serviceRef: WeakReference<LoftAccessibilityService>? = null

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
        _status.update {
            it.copy(
                connected = false,
                owner = ControlOwner.IDLE,
                epoch = it.epoch + 1,
                lastEvent = "AccessibilityService ontkoppeld",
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
