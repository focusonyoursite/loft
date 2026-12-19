package app.loft.android.service

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.animation.ValueAnimator
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import app.loft.android.core.LoftLog
import app.loft.android.core.LoftPrefs
import app.loft.android.ui.theme.LoftAppTheme
import app.loft.android.ui.theme.LoftPalettes
import app.loft.android.ui.theme.LoftTokens
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class OwnerAccentRole {
    EMERALD,
    AMBER,
    NEUTRAL,
}

data class OwnerBadgeSpec(
    val owner: ControlOwner,
    val label: String,
    val isActive: Boolean,
    val accentRole: OwnerAccentRole,
)

data class OverlayPosition(
    val xPx: Int,
    val yPx: Int,
)

/**
 * Pure-Kotlin layout dimensions computed for a given viewport width, density, and scale factor.
 * Guarantees the floating bar never exceeds `screenWidth - 24dp` and icon targets never crush.
 */
data class OverlayBarLayoutMetrics(
    val windowWidthPx: Int,
    val horizontalPaddingPx: Int,
    val verticalPaddingPx: Int,
    val itemGapPx: Int,
    val badgeSizePx: Int,
    val iconButtonSizePx: Int,
    val iconGlyphSizePx: Int,
    val ownerTextSp: Float,
    val statusTextSp: Float,
    val inputTextSp: Float,
    val cornerRadiusPx: Float,
)

enum class LoftIconMenuAction {
    PRIVACY_PAUSE,
    RESUME_LOFT,
    QUIT_LOFT,
    FULL_QUIT,
}

data class LoftIconMenuItem(
    val action: LoftIconMenuAction,
    val title: String,
    val subtitle: String,
    val destructive: Boolean = false,
)

data class OverlayUiState(
    val owner: ControlOwner = ControlOwner.IDLE,
    val micActive: Boolean = false,
    val wakewordListening: Boolean = false,
    val wakewordPhrase: String = LoftPrefs.DEFAULT_WAKEWORD,
    val textInputVisible: Boolean = false,
    val hudExpanded: Boolean = false,
    val isVisible: Boolean = true,
    val privacyPaused: Boolean = false,
    val focusSuppressed: Boolean = false,
    val hudText: String = IDLE_PROMPT_TEXT,
    val activePackage: String = "",
    val pendingUndo: UndoAction? = null,
    val errorMessage: String? = null,
    val errorRecoverable: Boolean = false,
    val scale: Float = DEFAULT_SCALE,
    val position: OverlayPosition = OverlayPosition(DEFAULT_X_PX, DEFAULT_Y_PX),
    val isAttached: Boolean = false,
    val themeId: String = LoftAppTheme.DEFAULT.id,
) {
    val ownerBadge: OwnerBadgeSpec
        get() = if (privacyPaused) {
            OwnerBadgeSpec(
                owner = ControlOwner.USER_PAUSED,
                label = "Uit",
                isActive = false,
                accentRole = OwnerAccentRole.AMBER,
            )
        } else {
            ownerBadgeSpec(owner)
        }

    val isStopHighlighted: Boolean
        get() = !privacyPaused && (micActive || owner == ControlOwner.LOFT)

    /** True when the bar is actually drawn: user wants it visible AND FocusMode is not covering the screen. */
    val isBarShown: Boolean
        get() = isVisible && !focusSuppressed

    val displayStatusText: String
        get() {
            if (privacyPaused) return PRIVACY_PAUSED_STATUS_TEXT
            if (owner == ControlOwner.IDLE &&
                wakewordListening &&
                !micActive &&
                (hudText.isBlank() || hudText == IDLE_PROMPT_TEXT)
            ) {
                val cleanPhrase = wakewordPhrase.trim().ifBlank { LoftPrefs.DEFAULT_WAKEWORD }
                return "Zeg \"$cleanPhrase\"…"
            }
            return hudText.ifBlank { ownerBadge.label }
        }

    fun withClampedScale(newScale: Float): OverlayUiState =
        copy(scale = clampScale(newScale))

    fun withClampedPosition(
        xPx: Int,
        yPx: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
        barWidthPx: Int,
        barHeightPx: Int,
        marginPx: Int = DEFAULT_MARGIN_PX,
    ): OverlayUiState = copy(
        position = clampPosition(
            xPx = xPx,
            yPx = yPx,
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx,
            barWidthPx = barWidthPx,
            barHeightPx = barHeightPx,
            marginPx = marginPx,
        ),
    )

    fun withOwner(
        newOwner: ControlOwner,
        hudLabel: String? = null,
    ): OverlayUiState = copy(
        owner = newOwner,
        hudText = hudLabel?.takeIf { it.isNotBlank() } ?: defaultHudForOwner(newOwner),
    )

    fun withServiceStatus(status: ServiceStatus): OverlayUiState {
        val nextHud = when {
            status.isSecureWindow -> "Beveiligd scherm"
            status.owner == ControlOwner.IDLE && isIdleBoilerplateEvent(status.lastEvent) -> IDLE_PROMPT_TEXT
            status.lastEvent.isNotBlank() -> status.lastEvent
            else -> defaultHudForOwner(status.owner)
        }
        return copy(
            owner = status.owner,
            hudText = nextHud,
            activePackage = status.activePackage,
            pendingUndo = status.pendingUndo,
        )
    }

    fun withError(message: String?): OverlayUiState {
        val clean = message?.trim()?.takeIf { it.isNotEmpty() }?.let(LoftLog::sanitize)
        return copy(errorMessage = clean)
    }

    companion object {
        const val MIN_SCALE = 0.75f
        const val MAX_SCALE = 1.60f
        const val DEFAULT_SCALE = 1.0f
        const val SCALE_STEP = 0.15f
        const val DEFAULT_X_PX = 24
        const val DEFAULT_Y_PX = 120
        const val DEFAULT_MARGIN_PX = 16
        const val VIEWPORT_HORIZONTAL_MARGIN_DP = 24f
        const val IDLE_PROMPT_TEXT = "Vraag Loft…"
        const val PRIVACY_PAUSED_STATUS_TEXT = "Gepauzeerd · Alles uit"
        const val ICON_LONG_PRESS_MS = 600L
        const val ICON_HOLD_TICK_MS = 100L

        fun iconMenuItems(privacyPaused: Boolean): List<LoftIconMenuItem> = if (privacyPaused) {
            listOf(
                LoftIconMenuItem(
                    action = LoftIconMenuAction.RESUME_LOFT,
                    title = "Hervat Loft",
                    subtitle = "Schakel sensoren weer in",
                ),
                LoftIconMenuItem(
                    action = LoftIconMenuAction.QUIT_LOFT,
                    title = "Sluit Loft",
                    subtitle = "Accessibility blijft aan",
                    destructive = true,
                ),
                LoftIconMenuItem(
                    action = LoftIconMenuAction.FULL_QUIT,
                    title = "Volledig afsluiten",
                    subtitle = "Schakelt Accessibility uit",
                    destructive = true,
                ),
            )
        } else {
            listOf(
                LoftIconMenuItem(
                    action = LoftIconMenuAction.PRIVACY_PAUSE,
                    title = "Privacy-pauze",
                    subtitle = "Alles uit",
                ),
                LoftIconMenuItem(
                    action = LoftIconMenuAction.QUIT_LOFT,
                    title = "Sluit Loft",
                    subtitle = "Accessibility blijft aan",
                    destructive = true,
                ),
                LoftIconMenuItem(
                    action = LoftIconMenuAction.FULL_QUIT,
                    title = "Volledig afsluiten",
                    subtitle = "Schakelt Accessibility uit",
                    destructive = true,
                ),
            )
        }

        fun clampScale(scale: Float): Float {
            if (scale.isNaN()) return DEFAULT_SCALE
            return scale.coerceIn(MIN_SCALE, MAX_SCALE)
        }

        fun clampPosition(
            xPx: Int,
            yPx: Int,
            screenWidthPx: Int,
            screenHeightPx: Int,
            barWidthPx: Int,
            barHeightPx: Int,
            marginPx: Int = DEFAULT_MARGIN_PX,
        ): OverlayPosition {
            val safeMargin = marginPx.coerceAtLeast(0)
            val safeBarWidth = barWidthPx.coerceAtLeast(0)
            val safeBarHeight = barHeightPx.coerceAtLeast(0)
            val maxX = (screenWidthPx - safeBarWidth - safeMargin).coerceAtLeast(safeMargin)
            val maxY = (screenHeightPx - safeBarHeight - safeMargin).coerceAtLeast(safeMargin)
            return OverlayPosition(
                xPx = xPx.coerceIn(safeMargin, maxX),
                yPx = yPx.coerceIn(safeMargin, maxY),
            )
        }

        fun computeBarLayoutMetrics(
            screenWidthPx: Int,
            density: Float,
            scale: Float,
        ): OverlayBarLayoutMetrics {
            val safeDensity = if (density.isNaN() || density < 0.75f) 1f else density
            val s = clampScale(scale)
            val horizontalMarginPx = (VIEWPORT_HORIZONTAL_MARGIN_DP * safeDensity).roundToInt()
            val safeScreenWidth = screenWidthPx.coerceAtLeast((240f * safeDensity).roundToInt())
            val maxWindowWidthPx = (safeScreenWidth - horizontalMarginPx)
                .coerceAtLeast((200f * safeDensity).roundToInt())

            val desiredWindowWidthPx = (368f * safeDensity * s.coerceAtMost(1.25f)).roundToInt()
            val windowWidthPx = desiredWindowWidthPx.coerceAtMost(maxWindowWidthPx)

            val hPadPx = (10f * safeDensity * s.coerceIn(0.85f, 1.20f)).roundToInt()
                .coerceAtLeast((6f * safeDensity).roundToInt())
            val vPadPx = (8f * safeDensity * s.coerceIn(0.85f, 1.20f)).roundToInt()
                .coerceAtLeast((6f * safeDensity).roundToInt())
            val gapPx = (6f * safeDensity * s.coerceIn(0.85f, 1.15f)).roundToInt()
                .coerceAtLeast((4f * safeDensity).roundToInt())

            val innerWidthPx = (windowWidthPx - 2 * hPadPx).coerceAtLeast((160f * safeDensity).roundToInt())
            val minStatusPx = (52f * safeDensity).roundToInt()
            val estOwnerPillPx = (66f * safeDensity * s.coerceAtMost(1.25f)).roundToInt()
            val gapsTotalPx = 5 * gapPx
            val availableForFixedPx = (innerWidthPx - minStatusPx - estOwnerPillPx - gapsTotalPx)
                .coerceAtLeast((112f * safeDensity).roundToInt())
            val maxButtonSlotPx = (availableForFixedPx / 4)
                .coerceAtLeast((28f * safeDensity).roundToInt())

            val minBadgePx = (26f * safeDensity).roundToInt()
            val maxBadgePx = min(maxButtonSlotPx, (44f * safeDensity).roundToInt()).coerceAtLeast(minBadgePx)
            val badgeSizePx = (32f * safeDensity * s).roundToInt().coerceIn(minBadgePx, maxBadgePx)

            val minIconBtnPx = (28f * safeDensity).roundToInt()
            val maxIconBtnPx = min(maxButtonSlotPx, (46f * safeDensity).roundToInt()).coerceAtLeast(minIconBtnPx)
            val iconButtonSizePx = (36f * safeDensity * s).roundToInt().coerceIn(minIconBtnPx, maxIconBtnPx)

            val iconGlyphSizePx = (iconButtonSizePx * 0.50f).roundToInt()
                .coerceAtLeast((14f * safeDensity).roundToInt())

            return OverlayBarLayoutMetrics(
                windowWidthPx = windowWidthPx,
                horizontalPaddingPx = hPadPx,
                verticalPaddingPx = vPadPx,
                itemGapPx = gapPx,
                badgeSizePx = badgeSizePx,
                iconButtonSizePx = iconButtonSizePx,
                iconGlyphSizePx = iconGlyphSizePx,
                ownerTextSp = (12.5f * s).coerceIn(11f, 15.5f),
                statusTextSp = (13f * s).coerceIn(11.5f, 17.5f),
                inputTextSp = (14f * s).coerceIn(12f, 19f),
                cornerRadiusPx = (18f * safeDensity * s.coerceIn(0.85f, 1.15f)),
            )
        }

        fun ownerBadgeSpec(owner: ControlOwner): OwnerBadgeSpec = when (owner) {
            ControlOwner.LOFT -> OwnerBadgeSpec(
                owner = owner,
                label = "Loft",
                isActive = true,
                accentRole = OwnerAccentRole.EMERALD,
            )
            ControlOwner.USER_PAUSED -> OwnerBadgeSpec(
                owner = owner,
                label = "Jij",
                isActive = false,
                accentRole = OwnerAccentRole.AMBER,
            )
            ControlOwner.IDLE -> OwnerBadgeSpec(
                owner = owner,
                label = "Klaar",
                isActive = false,
                accentRole = OwnerAccentRole.NEUTRAL,
            )
        }

        fun formatUndoPillLabel(
            undo: UndoAction,
            nowMs: Long = System.currentTimeMillis(),
        ): String {
            val remainingMs = (undo.expiresAtMs - nowMs).coerceAtLeast(0L)
            val sec = ((remainingMs + 999L) / 1_000L).coerceIn(1L, 99L)
            return "Ongedaan · ${sec}s"
        }

        private fun defaultHudForOwner(owner: ControlOwner): String = when (owner) {
            ControlOwner.LOFT -> "Loft actief"
            ControlOwner.USER_PAUSED, ControlOwner.IDLE -> IDLE_PROMPT_TEXT
        }

        private fun isIdleBoilerplateEvent(event: String): Boolean {
            val trimmed = event.trim()
            if (trimmed.isEmpty()) return true
            if (trimmed.startsWith("AccessibilityService", ignoreCase = true)) return true
            if (trimmed.startsWith("Gestopt", ignoreCase = true)) return true
            return trimmed.equals("Wachten op AccessibilityService", ignoreCase = true) ||
                trimmed.equals("Klaar", ignoreCase = true) ||
                trimmed.equals("Klaar voor opdracht", ignoreCase = true)
        }
    }
}

data class OverlayBarCallbacks(
    val onMicToggle: (Boolean) -> Unit = {},
    val onTextSubmit: (String) -> Unit = {},
    val onStopClick: () -> Unit = {},
    val onOpenLog: () -> Unit = {},
    val onUndoClick: () -> Unit = {},
    val onScaleChanged: (Float) -> Unit = {},
    val onOwnerBadgeClick: (ControlOwner) -> Unit = {},
    val onPrivacyPauseToggle: (Boolean) -> Unit = {},
    val onQuitLoft: () -> Unit = {},
    val onFullQuit: () -> Unit = {},
    val onErrorRetry: () -> Unit = {},
    val onErrorSkip: () -> Unit = {},
    val onHoldTickHaptic: () -> Unit = {},
    val onLongPressHaptic: () -> Unit = {},
)

/**
 * Persistence contract for floating bar position, scale, and visibility across Accessibility cycles.
 */
interface OverlayPlacementStore {
    var overlayX: Int?
    var overlayY: Int?
    var overlayScale: Float
    var overlayVisible: Boolean
    val appThemeId: String
        get() = LoftAppTheme.DEFAULT.id
    val privacyPaused: Boolean
        get() = false
}

class LoftPrefsPlacementStore(
    private val prefs: LoftPrefs,
) : OverlayPlacementStore {
    override var overlayX: Int?
        get() = prefs.overlayX
        set(value) {
            prefs.overlayX = value
        }

    override var overlayY: Int?
        get() = prefs.overlayY
        set(value) {
            prefs.overlayY = value
        }

    override var overlayScale: Float
        get() = prefs.overlayScale
        set(value) {
            prefs.overlayScale = value
        }

    override var overlayVisible: Boolean
        get() = prefs.overlayVisible
        set(value) {
            prefs.overlayVisible = value
        }

    override val appThemeId: String
        get() = prefs.appThemeId

    override val privacyPaused: Boolean
        get() = prefs.privacyPaused
}

/**
 * Icon-first native floating overlay bar attached via `TYPE_ACCESSIBILITY_OVERLAY` inside
 * `AccessibilityService` so no `SYSTEM_ALERT_WINDOW` permission is required.
 */
class OverlayBarController(
    private val callbacks: OverlayBarCallbacks = OverlayBarCallbacks(),
    private val placementStore: OverlayPlacementStore? = null,
) {
    constructor(
        callbacks: OverlayBarCallbacks = OverlayBarCallbacks(),
        prefs: LoftPrefs,
    ) : this(callbacks = callbacks, placementStore = LoftPrefsPlacementStore(prefs))

    private val _state = MutableStateFlow(restoreInitialState(placementStore))
    val state: StateFlow<OverlayUiState> = _state.asStateFlow()

    private var serviceRef: WeakReference<AccessibilityService>? = null
    private var windowManager: WindowManager? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var mainHandler: Handler? = null
    private var views: BarViews? = null
    private var submenuRoot: View? = null

    fun attach(service: AccessibilityService) {
        val current = serviceRef?.get()
        if (current === service && views != null) {
            renderIfAttached()
            return
        }
        if (views != null) {
            detach()
        }

        // Re-hydrate persisted placement, visibility, active subtheme, and privacy pause on attach.
        placementStore?.let { store ->
            _state.update { existing ->
                existing.copy(
                    scale = OverlayUiState.clampScale(store.overlayScale),
                    position = OverlayPosition(
                        xPx = store.overlayX ?: existing.position.xPx,
                        yPx = store.overlayY ?: existing.position.yPx,
                    ),
                    isVisible = store.overlayVisible,
                    privacyPaused = store.privacyPaused,
                    themeId = LoftAppTheme.fromId(store.appThemeId).id,
                )
            }
        }

        val handler = Handler(Looper.getMainLooper())
        mainHandler = handler
        serviceRef = WeakReference(service)

        runOnMainThread(handler) {
            val wm = service.getSystemService(WindowManager::class.java)
            if (wm == null) {
                LoftLog.warn("overlay", "WindowManager unavailable; cannot attach overlay bar")
                return@runOnMainThread
            }
            val currentState = _state.value
            val bounds = wm.currentWindowMetrics.bounds
            val metrics = OverlayUiState.computeBarLayoutMetrics(
                screenWidthPx = bounds.width(),
                density = service.resources.displayMetrics.density,
                scale = currentState.scale,
            )
            val initialPos = OverlayUiState.clampPosition(
                xPx = currentState.position.xPx,
                yPx = currentState.position.yPx,
                screenWidthPx = bounds.width(),
                screenHeightPx = bounds.height(),
                barWidthPx = metrics.windowWidthPx,
                barHeightPx = metrics.iconButtonSizePx + 2 * metrics.verticalPaddingPx,
                marginPx = dp(service, 12f),
            )
            val params = WindowManager.LayoutParams(
                metrics.windowWidthPx,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                windowFlags(currentState.textInputVisible, currentState.isVisible),
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = initialPos.xPx
                y = initialPos.yPx
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
            }

            val barViews = buildViews(service, wm, params)
            try {
                wm.addView(barViews.root, params)
                windowManager = wm
                layoutParams = params
                views = barViews
                _state.update { it.copy(isAttached = true, position = initialPos) }
                persistPlacement(initialPos, currentState.scale)
                applyStateToViews(service, barViews, _state.value)
                LoftLog.info(
                    "overlay",
                    "Floating overlay bar attached at (${initialPos.xPx},${initialPos.yPx}) scale=${currentState.scale}",
                )
            } catch (t: Throwable) {
                LoftLog.warn("overlay", "Failed to attach overlay bar: ${t.javaClass.simpleName}")
                clearViewReferences()
            }
        }
    }

    fun detach() {
        val handler = mainHandler
        if (handler == null) {
            clearViewReferences()
            _state.update { it.copy(isAttached = false) }
            return
        }

        runOnMainThread(handler) {
            handler.removeCallbacksAndMessages(null)
            dismissIconSubmenuImmediate()
            val wm = windowManager
            val root = views?.root
            if (wm != null && root != null) {
                try {
                    wm.removeViewImmediate(root)
                } catch (_: Throwable) {
                    try {
                        wm.removeView(root)
                    } catch (_: Throwable) {
                        // Window token may already be gone during service teardown.
                    }
                }
            }
            clearViewReferences()
            _state.update { it.copy(isAttached = false) }
            LoftLog.info("overlay", "Floating overlay bar detached")
        }
    }

    fun updateState(newState: OverlayUiState) {
        val sanitized = newState.copy(
            scale = OverlayUiState.clampScale(newState.scale),
            errorMessage = newState.errorMessage?.trim()?.takeIf { it.isNotEmpty() }?.let(LoftLog::sanitize),
            isAttached = _state.value.isAttached,
            themeId = LoftAppTheme.fromId(newState.themeId).id,
        )
        _state.value = sanitized
        renderIfAttached()
    }

    fun updateState(transform: (OverlayUiState) -> OverlayUiState) {
        _state.update { current ->
            val next = transform(current)
            next.copy(
                scale = OverlayUiState.clampScale(next.scale),
                errorMessage = next.errorMessage?.trim()?.takeIf { it.isNotEmpty() }?.let(LoftLog::sanitize),
                isAttached = current.isAttached,
                themeId = LoftAppTheme.fromId(next.themeId).id,
            )
        }
        renderIfAttached()
    }

    fun applyTheme(themeId: String) {
        val normalized = LoftAppTheme.fromId(themeId).id
        _state.update { it.copy(themeId = normalized) }
        renderIfAttached()
    }

    fun setPrivacyPaused(paused: Boolean) {
        dismissIconSubmenu()
        _state.update { current ->
            if (paused) {
                current.copy(
                    privacyPaused = true,
                    micActive = false,
                    wakewordListening = false,
                    textInputVisible = false,
                    hudText = OverlayUiState.PRIVACY_PAUSED_STATUS_TEXT,
                )
            } else {
                current.copy(
                    privacyPaused = false,
                    hudText = if (current.hudText == OverlayUiState.PRIVACY_PAUSED_STATUS_TEXT) {
                        OverlayUiState.IDLE_PROMPT_TEXT
                    } else {
                        current.hudText
                    },
                )
            }
        }
        renderIfAttached()
    }

    /**
     * Hides the bar while FocusMode covers the screen without touching the user's persisted
     * `overlayVisible` preference.
     */
    fun setFocusModeOverlaySuppressed(suppressed: Boolean) {
        if (suppressed) dismissIconSubmenu()
        _state.update { it.copy(focusSuppressed = suppressed) }
        renderIfAttached()
    }

    fun dismissIconSubmenu() {
        val handler = mainHandler ?: return
        runOnMainThread(handler) {
            dismissIconSubmenuImmediate()
        }
    }

    fun updateFromServiceStatus(status: ServiceStatus) {
        updateState { it.withServiceStatus(status) }
    }

    fun setScale(scale: Float) {
        val clamped = OverlayUiState.clampScale(scale)
        val changed = _state.value.scale != clamped
        updateState { it.copy(scale = clamped) }
        placementStore?.overlayScale = clamped
        if (changed) {
            callbacks.onScaleChanged(clamped)
        }
    }

    fun nudgeScale(delta: Float) {
        setScale(_state.value.scale + delta)
    }

    fun updatePosition(
        xPx: Int,
        yPx: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
        barWidthPx: Int = 0,
        barHeightPx: Int = 0,
        marginPx: Int = OverlayUiState.DEFAULT_MARGIN_PX,
    ): OverlayPosition {
        val clamped = OverlayUiState.clampPosition(
            xPx = xPx,
            yPx = yPx,
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx,
            barWidthPx = barWidthPx,
            barHeightPx = barHeightPx,
            marginPx = marginPx,
        )
        updateState { it.copy(position = clamped) }
        persistPlacement(clamped, _state.value.scale)
        return clamped
    }

    fun setWakewordListening(
        active: Boolean,
        phrase: String = _state.value.wakewordPhrase,
    ) {
        val cleanPhrase = phrase.trim().ifBlank { LoftPrefs.DEFAULT_WAKEWORD }
        updateState {
            it.copy(
                wakewordListening = active,
                wakewordPhrase = cleanPhrase,
            )
        }
    }

    fun showError(message: String?) {
        updateState { it.withError(message).copy(errorRecoverable = false) }
    }

    /** Inline error pill with `Opnieuw` / `Sla over` actions; keeps the Live session and context alive. */
    fun showRecoverableError(message: String?) {
        updateState { current ->
            val next = current.withError(message)
            next.copy(errorRecoverable = next.errorMessage != null)
        }
    }

    fun setVisible(visible: Boolean): Boolean {
        if (!visible) {
            dismissIconSubmenu()
        }
        updateState { current ->
            if (visible) {
                current.copy(isVisible = true)
            } else {
                current.copy(
                    isVisible = false,
                    textInputVisible = false,
                    hudExpanded = false,
                )
            }
        }
        placementStore?.overlayVisible = visible
        LoftLog.info("overlay", "Floating overlay bar ${if (visible) "shown" else "hidden"}")
        return visible
    }

    fun toggleVisibility(): Boolean = setVisible(!_state.value.isVisible)

    fun toggleTextInput(visible: Boolean? = null) {
        updateState { current ->
            val next = visible ?: !current.textInputVisible
            current.copy(
                textInputVisible = next,
                isVisible = if (next) true else current.isVisible,
            )
        }
    }

    fun toggleHud(expanded: Boolean? = null) {
        updateState { current ->
            current.copy(hudExpanded = expanded ?: !current.hudExpanded)
        }
    }

    private fun persistPlacement(position: OverlayPosition, scale: Float) {
        placementStore?.let { store ->
            store.overlayX = position.xPx
            store.overlayY = position.yPx
            store.overlayScale = OverlayUiState.clampScale(scale)
        }
    }

    private fun restoreInitialState(store: OverlayPlacementStore?): OverlayUiState {
        if (store == null) return OverlayUiState()
        val restoredScale = OverlayUiState.clampScale(store.overlayScale)
        val restoredPos = OverlayPosition(
            xPx = store.overlayX ?: OverlayUiState.DEFAULT_X_PX,
            yPx = store.overlayY ?: OverlayUiState.DEFAULT_Y_PX,
        )
        return OverlayUiState(
            scale = restoredScale,
            position = restoredPos,
            isVisible = store.overlayVisible,
            privacyPaused = store.privacyPaused,
            themeId = LoftAppTheme.fromId(store.appThemeId).id,
        )
    }

    private fun renderIfAttached() {
        val handler = mainHandler ?: return
        if (views == null) return
        runOnMainThread(handler) {
            val service = serviceRef?.get() ?: return@runOnMainThread
            val barViews = views ?: return@runOnMainThread
            applyStateToViews(service, barViews, _state.value)
        }
    }

    private fun clearViewReferences() {
        submenuRoot = null
        views = null
        layoutParams = null
        windowManager = null
        serviceRef = null
        mainHandler = null
    }

    private fun runOnMainThread(handler: Handler, block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            handler.post(block)
        }
    }

    private fun windowFlags(focusableForInput: Boolean, visible: Boolean = true): Int {
        if (!visible) {
            return WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
        return if (focusableForInput) {
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildViews(
        context: Context,
        wm: WindowManager,
        params: WindowManager.LayoutParams,
    ): BarViews {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            elevation = dp(context, 10f).toFloat()
        }

        // Row 1: Compact icon-first main bar
        val mainRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        val brandIcon = OverlayVectorIcon(IconKind.LOFT_MARK, LoftTokens.Text.toArgb())
        val brandBadge = ImageView(context).apply {
            setImageDrawable(brandIcon)
            scaleType = ImageView.ScaleType.FIT_XY
            contentDescription = "Loft-balk verslepen · 2s ingedrukt voor menu"
        }

        val ownerPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            contentDescription = "Controlestatus wisselen"
            setOnClickListener {
                callbacks.onOwnerBadgeClick(_state.value.owner)
            }
        }
        val ownerDot = View(context)
        val ownerLabel = TextView(context).apply {
            setTypeface(Typeface.DEFAULT_BOLD)
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        ownerPill.addView(ownerDot)
        ownerPill.addView(ownerLabel)

        val statusText = TextView(context).apply {
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(LoftTokens.Text2.toArgb())
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "Status · tik om te typen"
        }

        val hudIcon = OverlayVectorIcon(IconKind.PULSE, LoftTokens.Text.toArgb())
        val hudButton = ImageView(context).apply {
            setImageDrawable(hudIcon)
            scaleType = ImageView.ScaleType.FIT_XY
            isClickable = true
            isFocusable = true
            contentDescription = "Activiteit en opties tonen"
            setOnClickListener { toggleHud() }
        }

        val micIcon = OverlayVectorIcon(IconKind.MIC, LoftTokens.Text.toArgb())
        val micButton = ImageView(context).apply {
            setImageDrawable(micIcon)
            scaleType = ImageView.ScaleType.FIT_XY
            isClickable = true
            isFocusable = true
            contentDescription = "Microfoon aan of uit"
            setOnClickListener {
                if (_state.value.privacyPaused) {
                    showIconSubmenu(context)
                    return@setOnClickListener
                }
                val nextActive = !_state.value.micActive
                updateState { it.copy(micActive = nextActive) }
                callbacks.onMicToggle(nextActive)
            }
        }

        val stopIcon = OverlayVectorIcon(IconKind.STOP, LoftTokens.Stop.toArgb())
        val stopButton = ImageView(context).apply {
            setImageDrawable(stopIcon)
            scaleType = ImageView.ScaleType.FIT_XY
            isClickable = true
            isFocusable = true
            contentDescription = "Stop Loft"
            setOnClickListener {
                updateState {
                    it.copy(
                        owner = ControlOwner.IDLE,
                        micActive = false,
                        textInputVisible = false,
                        hudText = OverlayUiState.IDLE_PROMPT_TEXT,
                        errorMessage = null,
                    )
                }
                callbacks.onStopClick()
            }
        }

        mainRow.addView(brandBadge)
        mainRow.addView(ownerPill)
        mainRow.addView(statusText)
        mainRow.addView(hudButton)
        mainRow.addView(micButton)
        mainRow.addView(stopButton)

        // Row 2: Clean spacious text-input row with vector Send & Close icons
        val inputRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }

        val inputField = EditText(context).apply {
            hint = "Typ opdracht…"
            setHintTextColor(LoftTokens.Text3.toArgb())
            setTextColor(LoftTokens.Text.toArgb())
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEND
        }

        val submitInput = {
            val text = inputField.text?.toString()?.trim().orEmpty()
            if (text.isNotEmpty()) {
                inputField.setText("")
                updateState { it.copy(textInputVisible = false) }
                callbacks.onTextSubmit(text)
            }
        }

        inputField.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                submitInput()
                true
            } else {
                false
            }
        }

        val sendIcon = OverlayVectorIcon(IconKind.SEND, LoftTokens.OnLight.toArgb())
        val sendButton = ImageView(context).apply {
            setImageDrawable(sendIcon)
            scaleType = ImageView.ScaleType.FIT_XY
            isClickable = true
            isFocusable = true
            contentDescription = "Verstuur opdracht"
            setOnClickListener { submitInput() }
        }

        val closeInputIcon = OverlayVectorIcon(IconKind.CLOSE, LoftTokens.Text2.toArgb())
        val closeInputButton = ImageView(context).apply {
            setImageDrawable(closeInputIcon)
            scaleType = ImageView.ScaleType.FIT_XY
            isClickable = true
            isFocusable = true
            contentDescription = "Sluit tekstinvoer"
            setOnClickListener { toggleTextInput(false) }
        }

        inputRow.addView(inputField)
        inputRow.addView(sendButton)
        inputRow.addView(closeInputButton)

        // Expandable HUD strip: full status, active app, keyboard toggle, scale A-/A+, and Log
        val hudDrawer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        val hudDetailText = TextView(context).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(LoftTokens.Text2.toArgb())
        }

        val hudControlsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val keyboardIcon = OverlayVectorIcon(IconKind.KEYBOARD, LoftTokens.Text.toArgb())
        val keyboardToggleButton = ImageView(context).apply {
            setImageDrawable(keyboardIcon)
            scaleType = ImageView.ScaleType.FIT_XY
            isClickable = true
            isFocusable = true
            contentDescription = "Tekstinvoer openen of sluiten"
            setOnClickListener { toggleTextInput() }
        }

        val scaleDownButton = TextView(context).apply {
            text = "A−"
            gravity = Gravity.CENTER
            isSingleLine = true
            setTypeface(Typeface.DEFAULT_BOLD)
            isClickable = true
            isFocusable = true
            contentDescription = "Balk verkleinen"
            setOnClickListener { nudgeScale(-OverlayUiState.SCALE_STEP) }
        }

        val scaleValueLabel = TextView(context).apply {
            gravity = Gravity.CENTER
            isSingleLine = true
            setTextColor(LoftTokens.Text3.toArgb())
        }

        val scaleUpButton = TextView(context).apply {
            text = "A+"
            gravity = Gravity.CENTER
            isSingleLine = true
            setTypeface(Typeface.DEFAULT_BOLD)
            isClickable = true
            isFocusable = true
            contentDescription = "Balk vergroten"
            setOnClickListener { nudgeScale(OverlayUiState.SCALE_STEP) }
        }

        val hudSpacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }

        val hudLogButton = TextView(context).apply {
            text = "Log"
            gravity = Gravity.CENTER
            isSingleLine = true
            setTypeface(Typeface.DEFAULT_BOLD)
            isClickable = true
            isFocusable = true
            contentDescription = "Diagnostiek en logboek openen"
            setOnClickListener { callbacks.onOpenLog() }
        }

        hudControlsRow.addView(keyboardToggleButton)
        hudControlsRow.addView(scaleDownButton)
        hudControlsRow.addView(scaleValueLabel)
        hudControlsRow.addView(scaleUpButton)
        hudControlsRow.addView(hudSpacer)
        hudControlsRow.addView(hudLogButton)

        hudDrawer.addView(hudDetailText)
        hudDrawer.addView(hudControlsRow)

        // Inline error banner with Log & Close icon button
        val errorBanner = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }

        val errorLabel = TextView(context).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(LoftTokens.Text.toArgb())
        }

        val errorRetryButton = TextView(context).apply {
            text = "Opnieuw"
            gravity = Gravity.CENTER
            isSingleLine = true
            setTypeface(Typeface.DEFAULT_BOLD)
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            contentDescription = "Opdracht opnieuw proberen"
            setOnClickListener {
                showError(null)
                callbacks.onErrorRetry()
            }
        }

        val errorSkipButton = TextView(context).apply {
            text = "Sla over"
            gravity = Gravity.CENTER
            isSingleLine = true
            setTypeface(Typeface.DEFAULT_BOLD)
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            contentDescription = "Fout overslaan"
            setOnClickListener {
                showError(null)
                callbacks.onErrorSkip()
            }
        }

        val errorLogButton = TextView(context).apply {
            text = "Log"
            gravity = Gravity.CENTER
            isSingleLine = true
            setTypeface(Typeface.DEFAULT_BOLD)
            isClickable = true
            isFocusable = true
            contentDescription = "Logboek openen"
            setOnClickListener { callbacks.onOpenLog() }
        }

        val dismissErrorIcon = OverlayVectorIcon(IconKind.CLOSE, LoftTokens.Text2.toArgb())
        val dismissErrorButton = ImageView(context).apply {
            setImageDrawable(dismissErrorIcon)
            scaleType = ImageView.ScaleType.FIT_XY
            isClickable = true
            isFocusable = true
            contentDescription = "Sluit foutmelding"
            setOnClickListener { showError(null) }
        }

        errorBanner.addView(errorLabel)
        errorBanner.addView(errorRetryButton)
        errorBanner.addView(errorSkipButton)
        errorBanner.addView(errorLogButton)
        errorBanner.addView(dismissErrorButton)

        // S1 Optimistic Undo Pill banner ([Ongedaan · 4s])
        val undoBanner = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }

        val undoLabel = TextView(context).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(LoftTokens.Text.toArgb())
        }

        val undoActionButton = TextView(context).apply {
            text = "Ongedaan · 4s"
            gravity = Gravity.CENTER
            isSingleLine = true
            setTypeface(Typeface.DEFAULT_BOLD)
            isClickable = true
            isFocusable = true
            contentDescription = "Actie ongedaan maken"
            setOnClickListener {
                val executed = ServiceBridge.executeUndo()
                if (executed) {
                    updateState { it.copy(pendingUndo = null) }
                }
                callbacks.onUndoClick()
            }
        }

        val dismissUndoIcon = OverlayVectorIcon(IconKind.CLOSE, LoftTokens.Text2.toArgb())
        val dismissUndoButton = ImageView(context).apply {
            setImageDrawable(dismissUndoIcon)
            scaleType = ImageView.ScaleType.FIT_XY
            isClickable = true
            isFocusable = true
            contentDescription = "Sluit ongedaan-melding"
            setOnClickListener {
                ServiceBridge.clearUndo()
                updateState { it.copy(pendingUndo = null) }
            }
        }

        undoBanner.addView(undoLabel)
        undoBanner.addView(undoActionButton)
        undoBanner.addView(dismissUndoButton)

        root.addView(mainRow)
        root.addView(inputRow)
        root.addView(hudDrawer)
        root.addView(errorBanner)
        root.addView(undoBanner)

        // Drag on emblem or background; 2s long-press on L4 emblem opens Privacy/Quit submenu;
        // tap-or-drag on inline status text (tap opens typing, or submenu if privacy-paused).
        val dragWithMenu = createDragTouchListener(
            context = context,
            wm = wm,
            params = params,
            root = root,
            onTap = null,
            onLongPress = { showIconSubmenu(context) },
            holdIcon = brandIcon,
        )
        val dragOnly = createDragTouchListener(context, wm, params, root, onTap = null)
        val dragOrType = createDragTouchListener(
            context = context,
            wm = wm,
            params = params,
            root = root,
            onTap = {
                if (_state.value.privacyPaused) {
                    showIconSubmenu(context)
                } else {
                    toggleTextInput()
                }
            },
        )
        brandBadge.setOnTouchListener(dragWithMenu)
        statusText.setOnTouchListener(dragOrType)
        root.setOnTouchListener(dragOnly)

        return BarViews(
            root = root,
            mainRow = mainRow,
            brandBadge = brandBadge,
            brandIcon = brandIcon,
            ownerPill = ownerPill,
            ownerDot = ownerDot,
            ownerLabel = ownerLabel,
            statusText = statusText,
            hudButton = hudButton,
            hudIcon = hudIcon,
            micButton = micButton,
            micIcon = micIcon,
            stopButton = stopButton,
            stopIcon = stopIcon,
            inputRow = inputRow,
            inputField = inputField,
            sendButton = sendButton,
            sendIcon = sendIcon,
            closeInputButton = closeInputButton,
            closeInputIcon = closeInputIcon,
            hudDrawer = hudDrawer,
            hudDetailText = hudDetailText,
            hudControlsRow = hudControlsRow,
            keyboardToggleButton = keyboardToggleButton,
            keyboardIcon = keyboardIcon,
            scaleDownButton = scaleDownButton,
            scaleValueLabel = scaleValueLabel,
            scaleUpButton = scaleUpButton,
            hudLogButton = hudLogButton,
            errorBanner = errorBanner,
            errorLabel = errorLabel,
            errorLogButton = errorLogButton,
            errorRetryButton = errorRetryButton,
            errorSkipButton = errorSkipButton,
            dismissErrorButton = dismissErrorButton,
            dismissErrorIcon = dismissErrorIcon,
            undoBanner = undoBanner,
            undoLabel = undoLabel,
            undoActionButton = undoActionButton,
            dismissUndoButton = dismissUndoButton,
            dismissUndoIcon = dismissUndoIcon,
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createDragTouchListener(
        context: Context,
        wm: WindowManager,
        params: WindowManager.LayoutParams,
        root: View,
        onTap: (() -> Unit)?,
        onLongPress: (() -> Unit)? = null,
        longPressMs: Long = OverlayUiState.ICON_LONG_PRESS_MS,
        holdIcon: OverlayVectorIcon? = null,
    ): View.OnTouchListener {
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        var startX = 0
        var startY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var dragging = false
        var longPressFired = false
        var ringAnimator: ValueAnimator? = null
        val holdTickRunnable = Runnable {
            if (!dragging && onLongPress != null) {
                callbacks.onHoldTickHaptic()
            }
        }
        val longPressRunnable = Runnable {
            if (!dragging && onLongPress != null) {
                longPressFired = true
                callbacks.onLongPressHaptic()
                onLongPress.invoke()
            }
        }
        fun cancelHold() {
            root.removeCallbacks(longPressRunnable)
            root.removeCallbacks(holdTickRunnable)
            ringAnimator?.cancel()
            ringAnimator = null
            holdIcon?.holdProgress = 0f
        }
        fun startHold() {
            cancelHold()
            root.postDelayed(holdTickRunnable, OverlayUiState.ICON_HOLD_TICK_MS)
            root.postDelayed(longPressRunnable, longPressMs)
            if (holdIcon != null && ValueAnimator.areAnimatorsEnabled()) {
                ringAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = longPressMs
                    interpolator = LinearInterpolator()
                    addUpdateListener { holdIcon.holdProgress = it.animatedValue as Float }
                    start()
                }
            }
        }

        return View.OnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    dragging = false
                    longPressFired = false
                    if (onLongPress != null) {
                        startHold()
                    }
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (longPressFired) return@OnTouchListener true
                    val dx = (event.rawX - touchStartX).roundToInt()
                    val dy = (event.rawY - touchStartY).roundToInt()
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        cancelHold()
                    }
                    if (dragging) {
                        val bounds = wm.currentWindowMetrics.bounds
                        val effectiveWidth = root.width.takeIf { it > 0 } ?: params.width
                        val effectiveHeight = root.height.takeIf { it > 0 } ?: dp(context, 52f)
                        val clamped = OverlayUiState.clampPosition(
                            xPx = startX + dx,
                            yPx = startY + dy,
                            screenWidthPx = bounds.width(),
                            screenHeightPx = bounds.height(),
                            barWidthPx = effectiveWidth,
                            barHeightPx = effectiveHeight,
                            marginPx = dp(context, 12f),
                        )
                        params.x = clamped.xPx
                        params.y = clamped.yPx
                        try {
                            wm.updateViewLayout(root, params)
                        } catch (_: Throwable) {
                            // Ignore transient detach races.
                        }
                        _state.update { it.copy(position = clamped) }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    cancelHold()
                    val wasLongPress = longPressFired
                    val wasDragging = dragging
                    dragging = false
                    longPressFired = false
                    if (wasLongPress) {
                        true
                    } else if (wasDragging) {
                        persistPlacement(OverlayPosition(params.x, params.y), _state.value.scale)
                        true
                    } else if (onTap != null) {
                        onTap()
                        true
                    } else {
                        false
                    }
                }

                MotionEvent.ACTION_CANCEL -> {
                    cancelHold()
                    dragging = false
                    longPressFired = false
                    false
                }

                else -> false
            }
        }
    }

    private fun showIconSubmenu(context: Context) {
        val wm = windowManager ?: return
        val barParams = layoutParams ?: return
        val barRoot = views?.root ?: return
        dismissIconSubmenuImmediate()

        val currentState = _state.value
        val p = LoftPalettes.forId(currentState.themeId)
        val strokePx = dp(context, 1f)
        val bounds = wm.currentWindowMetrics.bounds
        val screenW = bounds.width()
        val screenH = bounds.height()
        val menuWidthPx = min(dp(context, 248f), (screenW - dp(context, 24f)).coerceAtLeast(dp(context, 180f)))
        val estMenuHeightPx = dp(context, 236f)
        val marginPx = dp(context, 12f)
        val barHeight = barRoot.height.takeIf { it > 0 } ?: dp(context, 56f)

        val preferredY = barParams.y + barHeight + dp(context, 8f)
        val clampedY = if (preferredY + estMenuHeightPx + marginPx <= screenH) {
            preferredY
        } else {
            (barParams.y - estMenuHeightPx - dp(context, 8f)).coerceAtLeast(marginPx)
        }
        val clampedX = barParams.x.coerceIn(
            marginPx,
            (screenW - menuWidthPx - marginPx).coerceAtLeast(marginPx),
        )

        val scrim = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            setBackgroundColor(0x33000000)
            setOnClickListener { dismissIconSubmenuImmediate() }
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            elevation = dp(context, 14f).toFloat()
            isClickable = true
            background = roundedRect(
                fillArgb = p.surfaceTop.toArgb(),
                strokeArgb = if (currentState.privacyPaused) p.warn.toArgb() else p.hairlineAccent.toArgb(),
                strokePx = strokePx,
                radiusPx = dp(context, 16f).toFloat(),
            )
            val pad = dp(context, 10f)
            setPadding(pad, dp(context, 10f), pad, dp(context, 10f))
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 6f), dp(context, 2f), dp(context, 6f), dp(context, 8f))
        }
        val headerTitle = TextView(context).apply {
            text = if (currentState.privacyPaused) "Loft · Gepauzeerd" else "Loft · Snelle opties"
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(if (currentState.privacyPaused) p.warn.toArgb() else p.text3.toArgb())
        }
        headerRow.addView(headerTitle)
        card.addView(headerRow)

        val items = OverlayUiState.iconMenuItems(currentState.privacyPaused)
        items.forEachIndexed { idx, item ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                isFocusable = true
                val accentBorder = when {
                    item.destructive -> p.stop.toArgb()
                    item.action == LoftIconMenuAction.RESUME_LOFT -> p.ok.toArgb()
                    else -> p.hairline.toArgb()
                }
                background = roundedRect(
                    fillArgb = if (item.destructive) p.stopSoft.toArgb() else p.fill.toArgb(),
                    strokeArgb = accentBorder,
                    strokePx = strokePx,
                    radiusPx = dp(context, 11f).toFloat(),
                )
                setPadding(dp(context, 12f), dp(context, 9f), dp(context, 12f), dp(context, 9f))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (idx > 0) topMargin = dp(context, 7f)
                }
                setOnClickListener {
                    dismissIconSubmenuImmediate()
                    when (item.action) {
                        LoftIconMenuAction.PRIVACY_PAUSE -> callbacks.onPrivacyPauseToggle(true)
                        LoftIconMenuAction.RESUME_LOFT -> callbacks.onPrivacyPauseToggle(false)
                        LoftIconMenuAction.QUIT_LOFT -> callbacks.onQuitLoft()
                        LoftIconMenuAction.FULL_QUIT -> callbacks.onFullQuit()
                    }
                }
            }

            val titleView = TextView(context).apply {
                text = item.title
                setTypeface(Typeface.DEFAULT_BOLD)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(
                    when {
                        item.destructive -> p.stop.toArgb()
                        item.action == LoftIconMenuAction.RESUME_LOFT -> p.ok.toArgb()
                        else -> p.text.toArgb()
                    },
                )
            }
            val subView = TextView(context).apply {
                text = item.subtitle
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(p.text2.toArgb())
                setPadding(0, dp(context, 2f), 0, 0)
            }
            row.addView(titleView)
            row.addView(subView)
            card.addView(row)
        }

        val cardParams = FrameLayout.LayoutParams(
            menuWidthPx,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = clampedX
            topMargin = clampedY
        }
        scrim.addView(card, cardParams)

        val overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        try {
            wm.addView(scrim, overlayParams)
            submenuRoot = scrim
            LoftLog.info("overlay", "Opened L4 long-press submenu (privacyPaused=${currentState.privacyPaused})")
        } catch (t: Throwable) {
            LoftLog.warn("overlay", "Failed to show L4 submenu: ${t.javaClass.simpleName}")
        }
    }

    private fun dismissIconSubmenuImmediate() {
        val existing = submenuRoot ?: return
        submenuRoot = null
        val wm = windowManager ?: return
        try {
            wm.removeViewImmediate(existing)
        } catch (_: Throwable) {
            try {
                wm.removeView(existing)
            } catch (_: Throwable) {
                // Ignore transient detach race.
            }
        }
    }

    private fun applyStateToViews(context: Context, v: BarViews, state: OverlayUiState) {
        val wm = windowManager
        val density = context.resources.displayMetrics.density
        val screenWidthPx = wm?.currentWindowMetrics?.bounds?.width()
            ?: context.resources.displayMetrics.widthPixels
        val screenHeightPx = wm?.currentWindowMetrics?.bounds?.height()
            ?: context.resources.displayMetrics.heightPixels

        val s = OverlayUiState.clampScale(state.scale)
        val m = OverlayUiState.computeBarLayoutMetrics(
            screenWidthPx = screenWidthPx,
            density = density,
            scale = s,
        )
        val gap = m.itemGapPx
        val strokePx = dp(context, 1f)
        val btnPad = ((m.iconButtonSizePx - m.iconGlyphSizePx) / 2).coerceAtLeast(dp(context, 4f))

        val p = LoftPalettes.forId(state.themeId)
        val activeUndo = state.pendingUndo
        val barShown = state.isBarShown
        val rootShouldBeVisible = barShown || (activeUndo != null && !state.focusSuppressed)
        val isSignalActive = !state.privacyPaused && (
            state.micActive ||
                state.owner == ControlOwner.LOFT ||
                activeUndo != null ||
                (state.owner == ControlOwner.IDLE && state.wakewordListening)
            )
        val rootStrokeColor = when {
            state.privacyPaused -> p.warn.toArgb()
            isSignalActive -> p.hairlineAccent.toArgb()
            else -> p.hairline.toArgb()
        }

        v.root.visibility = if (rootShouldBeVisible) View.VISIBLE else View.GONE
        v.mainRow.visibility = if (barShown) View.VISIBLE else View.GONE
        v.root.background = roundedRect(
            fillArgb = p.surfaceTop.toArgb(),
            strokeArgb = rootStrokeColor,
            strokePx = strokePx,
            radiusPx = m.cornerRadiusPx,
        )
        v.root.setPadding(m.horizontalPaddingPx, m.verticalPaddingPx, m.horizontalPaddingPx, m.verticalPaddingPx)

        // 1. Loft L4 Dot-Matrix L brand mark drag handle (+ 2s long-press menu)
        v.brandIcon.tintArgb = p.text.toArgb()
        v.brandIcon.accentArgb = if (state.privacyPaused) p.warn.toArgb() else p.signal.toArgb()
        v.brandIcon.muted = state.privacyPaused
        val badgePad = (m.badgeSizePx * 0.18f).roundToInt().coerceAtLeast(dp(context, 4f))
        v.brandBadge.layoutParams = LinearLayout.LayoutParams(m.badgeSizePx, m.badgeSizePx).apply {
            marginEnd = gap
        }
        v.brandBadge.background = roundedRect(
            fillArgb = if (state.privacyPaused) p.warnSoft.toArgb() else p.well.toArgb(),
            strokeArgb = if (state.privacyPaused) p.warn.toArgb() else p.hairline.toArgb(),
            strokePx = strokePx,
            radiusPx = (m.badgeSizePx * 0.28f),
        )
        v.brandBadge.setPadding(badgePad, badgePad, badgePad, badgePad)

        // 2. Concise single-line owner badge pill (Loft / Jij / Klaar)
        val badgeSpec = state.ownerBadge
        val idleWakewordActive = state.owner == ControlOwner.IDLE && state.wakewordListening && !state.micActive
        val dotColor = when {
            badgeSpec.accentRole == OwnerAccentRole.EMERALD -> p.ok.toArgb()
            badgeSpec.accentRole == OwnerAccentRole.AMBER -> p.warn.toArgb()
            idleWakewordActive -> p.signal.toArgb()
            else -> p.text3.toArgb()
        }
        val pillStroke = when {
            badgeSpec.accentRole == OwnerAccentRole.EMERALD -> p.signal.toArgb()
            badgeSpec.accentRole == OwnerAccentRole.AMBER -> p.warn.toArgb()
            idleWakewordActive -> p.accent.toArgb()
            else -> p.hairline.toArgb()
        }
        val dotSize = dp(context, (7f * s).coerceIn(6f, 9f))
        v.ownerDot.layoutParams = LinearLayout.LayoutParams(dotSize, dotSize).apply {
            marginEnd = dp(context, 5f)
        }
        v.ownerDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(dotColor)
        }
        v.ownerLabel.text = badgeSpec.label
        v.ownerLabel.setTextColor(p.text.toArgb())
        v.ownerLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, m.ownerTextSp)
        v.ownerPill.background = roundedRect(
            fillArgb = p.fill.toArgb(),
            strokeArgb = pillStroke,
            strokePx = strokePx,
            radiusPx = 999f,
        )
        v.ownerPill.setPadding(
            dp(context, (9f * s).coerceIn(7f, 11f)),
            dp(context, (5f * s).coerceIn(4f, 7f)),
            dp(context, (9f * s).coerceIn(7f, 11f)),
            dp(context, (5f * s).coerceIn(4f, 7f)),
        )
        v.ownerPill.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            marginEnd = gap
        }

        // 3. Flexible inline status text (takes all remaining width, no bulky outer pill)
        v.statusText.text = state.displayStatusText
        v.statusText.setTextColor(
            when {
                state.privacyPaused -> p.warn.toArgb()
                idleWakewordActive -> p.ice.toArgb()
                else -> p.text2.toArgb()
            },
        )
        v.statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, m.statusTextSp)
        v.statusText.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = gap
        }
        v.statusText.setPadding(dp(context, 2f), dp(context, 4f), dp(context, 2f), dp(context, 4f))

        // 4. Right icon buttons (fixed square pixel dimensions so they NEVER squish)
        val iconBtnRadius = m.iconButtonSizePx * 0.34f

        // 4a. HUD / activity pulse button
        v.hudIcon.tintArgb = if (state.hudExpanded) {
            p.onLight.toArgb()
        } else {
            p.text.toArgb()
        }
        v.hudButton.background = roundedRect(
            fillArgb = if (state.hudExpanded) p.ice.toArgb() else p.fill.toArgb(),
            strokeArgb = if (state.hudExpanded) p.ice.toArgb() else p.hairline.toArgb(),
            strokePx = strokePx,
            radiusPx = iconBtnRadius,
        )
        v.hudButton.setPadding(btnPad, btnPad, btnPad, btnPad)
        v.hudButton.layoutParams = LinearLayout.LayoutParams(m.iconButtonSizePx, m.iconButtonSizePx).apply {
            marginEnd = gap
        }

        // 4b. Mic toggle icon button (dimmed & blocked while privacyPaused)
        v.micButton.alpha = if (state.privacyPaused) 0.40f else 1.0f
        v.micIcon.tintArgb = when {
            state.privacyPaused -> p.text3.toArgb()
            state.micActive -> p.onLight.toArgb()
            else -> p.text.toArgb()
        }
        v.micButton.background = roundedRect(
            fillArgb = if (!state.privacyPaused && state.micActive) p.signal.toArgb() else p.fill.toArgb(),
            strokeArgb = if (!state.privacyPaused && state.micActive) p.ice.toArgb() else p.hairline.toArgb(),
            strokePx = strokePx,
            radiusPx = iconBtnRadius,
        )
        v.micButton.setPadding(btnPad, btnPad, btnPad, btnPad)
        v.micButton.layoutParams = LinearLayout.LayoutParams(m.iconButtonSizePx, m.iconButtonSizePx).apply {
            marginEnd = gap
        }

        // 4c. Unmistakable Stop icon button (high-contrast pill when active)
        val stopActive = state.isStopHighlighted
        v.stopIcon.tintArgb = if (stopActive) {
            p.onLight.toArgb()
        } else {
            p.stop.toArgb()
        }
        v.stopButton.background = roundedRect(
            fillArgb = if (stopActive) p.primary.toArgb() else p.fill.toArgb(),
            strokeArgb = if (stopActive) p.primary.toArgb() else p.hairline.toArgb(),
            strokePx = strokePx,
            radiusPx = 999f,
        )
        v.stopButton.setPadding(btnPad, btnPad, btnPad, btnPad)
        v.stopButton.layoutParams = LinearLayout.LayoutParams(m.iconButtonSizePx, m.iconButtonSizePx)

        // Row 2: Clean spacious input row (EditText + vector Send + Close)
        v.inputRow.visibility = if (state.textInputVisible) View.VISIBLE else View.GONE
        v.inputRow.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = gap
        }
        v.inputField.setTextColor(p.text.toArgb())
        v.inputField.setHintTextColor(p.text3.toArgb())
        v.inputField.setTextSize(TypedValue.COMPLEX_UNIT_SP, m.inputTextSp)
        v.inputField.background = roundedRect(
            fillArgb = p.well.toArgb(),
            strokeArgb = p.hairline.toArgb(),
            strokePx = strokePx,
            radiusPx = dp(context, 12f).toFloat(),
        )
        v.inputField.setPadding(
            dp(context, 12f),
            dp(context, (8f * s).coerceIn(7f, 11f)),
            dp(context, 12f),
            dp(context, (8f * s).coerceIn(7f, 11f)),
        )
        v.inputField.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = gap
        }

        v.sendIcon.tintArgb = p.onLight.toArgb()
        v.sendButton.background = roundedRect(
            fillArgb = p.primary.toArgb(),
            strokeArgb = p.primary.toArgb(),
            strokePx = strokePx,
            radiusPx = 999f,
        )
        v.sendButton.setPadding(btnPad, btnPad, btnPad, btnPad)
        v.sendButton.layoutParams = LinearLayout.LayoutParams(m.iconButtonSizePx, m.iconButtonSizePx).apply {
            marginEnd = gap
        }

        v.closeInputIcon.tintArgb = p.text2.toArgb()
        v.closeInputButton.background = roundedRect(
            fillArgb = p.fill.toArgb(),
            strokeArgb = p.hairline.toArgb(),
            strokePx = strokePx,
            radiusPx = iconBtnRadius,
        )
        v.closeInputButton.setPadding(btnPad, btnPad, btnPad, btnPad)
        v.closeInputButton.layoutParams = LinearLayout.LayoutParams(m.iconButtonSizePx, m.iconButtonSizePx)

        // Expandable HUD strip: full status, package, keyboard button, scale controls, and Log
        v.hudDrawer.visibility = if (state.hudExpanded) View.VISIBLE else View.GONE
        if (state.hudExpanded) {
            v.hudDrawer.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = gap
            }
            v.hudDrawer.background = roundedRect(
                fillArgb = p.well.toArgb(),
                strokeArgb = p.hairline.toArgb(),
                strokePx = strokePx,
                radiusPx = dp(context, 12f).toFloat(),
            )
            val drawerPad = dp(context, 10f)
            v.hudDrawer.setPadding(drawerPad, dp(context, 8f), drawerPad, dp(context, 8f))

            val pkgSuffix = state.activePackage.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
            val wakeSuffix = if (state.wakewordListening) {
                " · Wakeword \"${state.wakewordPhrase}\" aan"
            } else {
                ""
            }
            v.hudDetailText.text = "${state.displayStatusText}$pkgSuffix$wakeSuffix"
            v.hudDetailText.setTextColor(p.text2.toArgb())
            v.hudDetailText.setTextSize(TypedValue.COMPLEX_UNIT_SP, (12.5f * s).coerceIn(11.5f, 15.5f))
            v.hudDetailText.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(context, 8f)
            }

            val controlBtnSize = (m.iconButtonSizePx * 0.90f).roundToInt().coerceAtLeast(dp(context, 30f))
            val controlPad = ((controlBtnSize - m.iconGlyphSizePx) / 2).coerceAtLeast(dp(context, 4f))

            v.keyboardIcon.tintArgb = if (state.textInputVisible) {
                p.onLight.toArgb()
            } else {
                p.text.toArgb()
            }
            v.keyboardToggleButton.background = roundedRect(
                fillArgb = if (state.textInputVisible) p.primary.toArgb() else p.fill.toArgb(),
                strokeArgb = p.hairline.toArgb(),
                strokePx = strokePx,
                radiusPx = dp(context, 9f).toFloat(),
            )
            v.keyboardToggleButton.setPadding(controlPad, controlPad, controlPad, controlPad)
            v.keyboardToggleButton.layoutParams = LinearLayout.LayoutParams(controlBtnSize, controlBtnSize).apply {
                marginEnd = gap
            }

            listOf(v.scaleDownButton, v.scaleUpButton).forEach { btn ->
                btn.setTextColor(p.text.toArgb())
                btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, (13f * s).coerceIn(12f, 15.5f))
                btn.background = roundedRect(
                    fillArgb = p.fill.toArgb(),
                    strokeArgb = p.hairline.toArgb(),
                    strokePx = strokePx,
                    radiusPx = dp(context, 9f).toFloat(),
                )
                btn.setPadding(dp(context, 10f), 0, dp(context, 10f), 0)
            }
            v.scaleDownButton.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                controlBtnSize,
            ).apply {
                marginEnd = dp(context, 4f)
            }
            v.scaleValueLabel.text = "${(s * 100f).roundToInt()}%"
            v.scaleValueLabel.setTextColor(p.text3.toArgb())
            v.scaleValueLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, (12f * s).coerceIn(11f, 14.5f))
            v.scaleValueLabel.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = dp(context, 4f)
            }
            v.scaleUpButton.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                controlBtnSize,
            )

            v.hudLogButton.setTextColor(p.ice.toArgb())
            v.hudLogButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, (13f * s).coerceIn(12f, 15.5f))
            v.hudLogButton.background = roundedRect(
                fillArgb = p.fill.toArgb(),
                strokeArgb = p.hairline.toArgb(),
                strokePx = strokePx,
                radiusPx = dp(context, 9f).toFloat(),
            )
            v.hudLogButton.setPadding(dp(context, 10f), 0, dp(context, 10f), 0)
            v.hudLogButton.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                controlBtnSize,
            )
        }

        // Inline error banner
        val err = state.errorMessage
        v.errorBanner.visibility = if (err.isNullOrBlank()) View.GONE else View.VISIBLE
        if (!err.isNullOrBlank()) {
            v.errorBanner.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = gap
            }
            v.errorBanner.background = roundedRect(
                fillArgb = p.well.toArgb(),
                strokeArgb = p.stop.toArgb(),
                strokePx = strokePx,
                radiusPx = dp(context, 10f).toFloat(),
            )
            v.errorBanner.setPadding(dp(context, 10f), dp(context, 7f), dp(context, 8f), dp(context, 7f))

            v.errorLabel.text = err
            v.errorLabel.setTextColor(p.text.toArgb())
            v.errorLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, (12.5f * s).coerceIn(11.5f, 15.5f))
            v.errorLabel.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = gap
            }

            v.errorLogButton.setTextColor(p.ice.toArgb())
            v.errorLogButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, (12.5f * s).coerceIn(11.5f, 15f))
            v.errorLogButton.background = roundedRect(
                fillArgb = p.fill.toArgb(),
                strokeArgb = p.hairline.toArgb(),
                strokePx = strokePx,
                radiusPx = dp(context, 8f).toFloat(),
            )
            v.errorLogButton.setPadding(dp(context, 9f), dp(context, 5f), dp(context, 9f), dp(context, 5f))
            v.errorLogButton.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = dp(context, 4f)
            }

            // Recoverable errors swap `Log` for `Opnieuw` / `Sla over` to keep the pill compact.
            val recoverable = state.errorRecoverable
            v.errorRetryButton.visibility = if (recoverable) View.VISIBLE else View.GONE
            v.errorSkipButton.visibility = if (recoverable) View.VISIBLE else View.GONE
            v.errorLogButton.visibility = if (recoverable) View.GONE else View.VISIBLE
            listOf(v.errorRetryButton, v.errorSkipButton).forEachIndexed { idx, btn ->
                val primary = idx == 0
                btn.setTextColor(if (primary) p.onAccent.toArgb() else p.ice.toArgb())
                btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, (12f * s).coerceIn(11f, 14.5f))
                btn.background = roundedRect(
                    fillArgb = if (primary) p.signal.toArgb() else p.fill.toArgb(),
                    strokeArgb = if (primary) p.signal.toArgb() else p.hairline.toArgb(),
                    strokePx = strokePx,
                    radiusPx = 999f,
                )
                btn.setPadding(dp(context, 9f), dp(context, 5f), dp(context, 9f), dp(context, 5f))
                btn.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginEnd = dp(context, 4f)
                }
            }

            v.dismissErrorIcon.tintArgb = p.text2.toArgb()
            val closeSize = dp(context, 28f)
            val closePad = dp(context, 6f)
            v.dismissErrorButton.setPadding(closePad, closePad, closePad, closePad)
            v.dismissErrorButton.layoutParams = LinearLayout.LayoutParams(closeSize, closeSize)
        }

        // S1 Optimistic Undo Pill ([Ongedaan · 4s])
        v.undoBanner.visibility = if (activeUndo != null) View.VISIBLE else View.GONE
        if (activeUndo != null) {
            v.undoBanner.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = if (barShown) gap else 0
            }
            v.undoBanner.background = roundedRect(
                fillArgb = p.well.toArgb(),
                strokeArgb = p.hairlineAccent.toArgb(),
                strokePx = strokePx,
                radiusPx = dp(context, 12f).toFloat(),
            )
            v.undoBanner.setPadding(dp(context, 10f), dp(context, 7f), dp(context, 8f), dp(context, 7f))

            v.undoLabel.text = activeUndo.label
            v.undoLabel.setTextColor(p.text.toArgb())
            v.undoLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, (13f * s).coerceIn(12f, 15.5f))
            v.undoLabel.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = gap
            }

            v.undoActionButton.text = OverlayUiState.formatUndoPillLabel(activeUndo)
            v.undoActionButton.setTextColor(p.onLight.toArgb())
            v.undoActionButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, (12.5f * s).coerceIn(11.5f, 15f))
            v.undoActionButton.background = roundedRect(
                fillArgb = p.signal.toArgb(),
                strokeArgb = p.ice.toArgb(),
                strokePx = strokePx,
                radiusPx = 999f,
            )
            v.undoActionButton.setPadding(dp(context, 11f), dp(context, 5f), dp(context, 11f), dp(context, 5f))
            v.undoActionButton.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = dp(context, 4f)
            }

            v.dismissUndoIcon.tintArgb = p.text2.toArgb()
            val closeSize = dp(context, 28f)
            val closePad = dp(context, 6f)
            v.dismissUndoButton.setPadding(closePad, closePad, closePad, closePad)
            v.dismissUndoButton.layoutParams = LinearLayout.LayoutParams(closeSize, closeSize)
        }

        // Sync clamped window width, focusability flag, and coordinates with WindowManager
        val params = layoutParams
        if (wm != null && params != null) {
            val desiredFlags = windowFlags(state.textInputVisible && barShown, rootShouldBeVisible)
            val effectiveHeight = v.root.height.takeIf { it > 0 } ?: (m.iconButtonSizePx + 2 * m.verticalPaddingPx)
            val clamped = OverlayUiState.clampPosition(
                xPx = state.position.xPx,
                yPx = state.position.yPx,
                screenWidthPx = screenWidthPx,
                screenHeightPx = screenHeightPx,
                barWidthPx = m.windowWidthPx,
                barHeightPx = effectiveHeight,
                marginPx = dp(context, 12f),
            )
            if (params.width != m.windowWidthPx ||
                params.flags != desiredFlags ||
                params.x != clamped.xPx ||
                params.y != clamped.yPx
            ) {
                params.width = m.windowWidthPx
                params.flags = desiredFlags
                params.x = clamped.xPx
                params.y = clamped.yPx
                try {
                    wm.updateViewLayout(v.root, params)
                } catch (_: Throwable) {
                    // Ignore transient detach races.
                }
            }
            if (state.textInputVisible) {
                v.inputField.requestFocus()
            }
        }
    }

    private fun roundedRect(
        fillArgb: Int,
        strokeArgb: Int,
        strokePx: Int,
        radiusPx: Float,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillArgb)
        setStroke(strokePx, strokeArgb)
    }

    private fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)

    private enum class IconKind {
        LOFT_MARK,
        PULSE,
        MIC,
        STOP,
        SEND,
        KEYBOARD,
        CLOSE,
    }

    /**
     * Crisp anti-aliased vector icon rendered with Android `Canvas` and `Path`
     * so overlay buttons stay razor-sharp across densities and scales without emoji.
     */
    private class OverlayVectorIcon(
        private val kind: IconKind,
        initialTintArgb: Int,
        initialAccentArgb: Int = LoftTokens.SignalOrange.toArgb(),
    ) : Drawable() {
        var tintArgb: Int = initialTintArgb
            set(value) {
                if (field != value) {
                    field = value
                    invalidateSelf()
                }
            }

        var accentArgb: Int = initialAccentArgb
            set(value) {
                if (field != value) {
                    field = value
                    invalidateSelf()
                }
            }

        var muted: Boolean = false
            set(value) {
                if (field != value) {
                    field = value
                    invalidateSelf()
                }
            }

        /** 0f..1f progress of the 600ms L4 hold ring (only drawn for [IconKind.LOFT_MARK]). */
        var holdProgress: Float = 0f
            set(value) {
                val clamped = value.coerceIn(0f, 1f)
                if (field != clamped) {
                    field = clamped
                    invalidateSelf()
                }
            }

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val path = Path()
        private val rect = RectF()

        override fun draw(canvas: Canvas) {
            val b = bounds
            val size = min(b.width(), b.height()).toFloat()
            if (size <= 0f) return
            val ox = b.left + (b.width() - size) / 2f
            val oy = b.top + (b.height() - size) / 2f

            strokePaint.color = tintArgb
            fillPaint.color = tintArgb

            when (kind) {
                IconKind.LOFT_MARK -> {
                    // L4 5x5 Dot-Matrix L: col 0 + row 4 crisp ink, inactive dots subtle grid,
                    // signal dot at (row 1, col 3) in active theme accent with soft halo.
                    // When privacy-paused (`muted`), dots dim cleanly and a muted slash marks sensors off.
                    val margin = size * 0.14f
                    val step = (size - 2f * margin) / 4f
                    val dotRadius = (step * 0.36f).coerceAtLeast(1.1f)
                    val activeLArgb = if (muted) {
                        (tintArgb and 0x00FFFFFF) or (0x66 shl 24)
                    } else {
                        tintArgb
                    }
                    val inactiveArgb = if (muted) {
                        (tintArgb and 0x00FFFFFF) or (0x18 shl 24)
                    } else {
                        (tintArgb and 0x00FFFFFF) or (0x28 shl 24)
                    }
                    val glowAlpha = if (muted) 0x26 else 0x44
                    val glowArgb = (accentArgb and 0x00FFFFFF) or (glowAlpha shl 24)

                    for (r in 0..4) {
                        val cy = oy + margin + r * step
                        for (c in 0..4) {
                            val cx = ox + margin + c * step
                            when {
                                r == 1 && c == 3 -> {
                                    fillPaint.color = glowArgb
                                    canvas.drawCircle(cx, cy, dotRadius * 1.75f, fillPaint)
                                    fillPaint.color = accentArgb
                                    canvas.drawCircle(cx, cy, dotRadius * 1.06f, fillPaint)
                                }
                                c == 0 || r == 4 -> {
                                    fillPaint.color = activeLArgb
                                    canvas.drawCircle(cx, cy, dotRadius, fillPaint)
                                }
                                else -> {
                                    fillPaint.color = inactiveArgb
                                    canvas.drawCircle(cx, cy, dotRadius * 0.92f, fillPaint)
                                }
                            }
                        }
                    }
                    if (holdProgress > 0f) {
                        val ringStroke = (size * 0.06f).coerceAtLeast(1.5f)
                        strokePaint.color = accentArgb
                        strokePaint.strokeWidth = ringStroke
                        rect.set(
                            ox + ringStroke / 2f,
                            oy + ringStroke / 2f,
                            ox + size - ringStroke / 2f,
                            oy + size - ringStroke / 2f,
                        )
                        canvas.drawArc(rect, -90f, 360f * holdProgress, false, strokePaint)
                    }
                    if (muted) {
                        strokePaint.color = accentArgb
                        strokePaint.strokeWidth = (size * 0.10f).coerceAtLeast(1.8f)
                        canvas.drawLine(
                            ox + size * 0.14f,
                            oy + size * 0.86f,
                            ox + size * 0.86f,
                            oy + size * 0.14f,
                            strokePaint,
                        )
                    }
                }

                IconKind.PULSE -> {
                    strokePaint.strokeWidth = (size * 0.11f).coerceAtLeast(2f)
                    path.reset()
                    path.moveTo(ox + size * 0.10f, oy + size * 0.54f)
                    path.lineTo(ox + size * 0.28f, oy + size * 0.54f)
                    path.lineTo(ox + size * 0.40f, oy + size * 0.20f)
                    path.lineTo(ox + size * 0.56f, oy + size * 0.80f)
                    path.lineTo(ox + size * 0.68f, oy + size * 0.46f)
                    path.lineTo(ox + size * 0.90f, oy + size * 0.46f)
                    canvas.drawPath(path, strokePaint)
                }

                IconKind.MIC -> {
                    strokePaint.strokeWidth = (size * 0.10f).coerceAtLeast(2f)
                    // Capsule head
                    rect.set(
                        ox + size * 0.36f,
                        oy + size * 0.12f,
                        ox + size * 0.64f,
                        oy + size * 0.56f,
                    )
                    canvas.drawRoundRect(rect, size * 0.14f, size * 0.14f, fillPaint)
                    // Cradle arc
                    rect.set(
                        ox + size * 0.22f,
                        oy + size * 0.28f,
                        ox + size * 0.78f,
                        oy + size * 0.72f,
                    )
                    canvas.drawArc(rect, 0f, 180f, false, strokePaint)
                    // Stem & base
                    canvas.drawLine(
                        ox + size * 0.50f,
                        oy + size * 0.72f,
                        ox + size * 0.50f,
                        oy + size * 0.88f,
                        strokePaint,
                    )
                    canvas.drawLine(
                        ox + size * 0.34f,
                        oy + size * 0.88f,
                        ox + size * 0.66f,
                        oy + size * 0.88f,
                        strokePaint,
                    )
                }

                IconKind.STOP -> {
                    rect.set(
                        ox + size * 0.24f,
                        oy + size * 0.24f,
                        ox + size * 0.76f,
                        oy + size * 0.76f,
                    )
                    canvas.drawRoundRect(rect, size * 0.13f, size * 0.13f, fillPaint)
                }

                IconKind.SEND -> {
                    strokePaint.strokeWidth = (size * 0.13f).coerceAtLeast(2f)
                    canvas.drawLine(
                        ox + size * 0.50f,
                        oy + size * 0.80f,
                        ox + size * 0.50f,
                        oy + size * 0.22f,
                        strokePaint,
                    )
                    path.reset()
                    path.moveTo(ox + size * 0.24f, oy + size * 0.46f)
                    path.lineTo(ox + size * 0.50f, oy + size * 0.20f)
                    path.lineTo(ox + size * 0.76f, oy + size * 0.46f)
                    canvas.drawPath(path, strokePaint)
                }

                IconKind.KEYBOARD -> {
                    strokePaint.strokeWidth = (size * 0.095f).coerceAtLeast(2f)
                    rect.set(
                        ox + size * 0.10f,
                        oy + size * 0.24f,
                        ox + size * 0.90f,
                        oy + size * 0.76f,
                    )
                    canvas.drawRoundRect(rect, size * 0.12f, size * 0.12f, strokePaint)
                    val dotR = (size * 0.045f).coerceAtLeast(1.2f)
                    val topY = oy + size * 0.42f
                    canvas.drawCircle(ox + size * 0.28f, topY, dotR, fillPaint)
                    canvas.drawCircle(ox + size * 0.50f, topY, dotR, fillPaint)
                    canvas.drawCircle(ox + size * 0.72f, topY, dotR, fillPaint)
                    canvas.drawLine(
                        ox + size * 0.30f,
                        oy + size * 0.61f,
                        ox + size * 0.70f,
                        oy + size * 0.61f,
                        strokePaint,
                    )
                }

                IconKind.CLOSE -> {
                    strokePaint.strokeWidth = (size * 0.12f).coerceAtLeast(2f)
                    canvas.drawLine(
                        ox + size * 0.26f,
                        oy + size * 0.26f,
                        ox + size * 0.74f,
                        oy + size * 0.74f,
                        strokePaint,
                    )
                    canvas.drawLine(
                        ox + size * 0.74f,
                        oy + size * 0.26f,
                        ox + size * 0.26f,
                        oy + size * 0.74f,
                        strokePaint,
                    )
                }
            }
        }

        override fun setAlpha(alpha: Int) {
            strokePaint.alpha = alpha
            fillPaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            strokePaint.colorFilter = colorFilter
            fillPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private data class BarViews(
        val root: LinearLayout,
        val mainRow: LinearLayout,
        val brandBadge: ImageView,
        val brandIcon: OverlayVectorIcon,
        val ownerPill: LinearLayout,
        val ownerDot: View,
        val ownerLabel: TextView,
        val statusText: TextView,
        val hudButton: ImageView,
        val hudIcon: OverlayVectorIcon,
        val micButton: ImageView,
        val micIcon: OverlayVectorIcon,
        val stopButton: ImageView,
        val stopIcon: OverlayVectorIcon,
        val inputRow: LinearLayout,
        val inputField: EditText,
        val sendButton: ImageView,
        val sendIcon: OverlayVectorIcon,
        val closeInputButton: ImageView,
        val closeInputIcon: OverlayVectorIcon,
        val hudDrawer: LinearLayout,
        val hudDetailText: TextView,
        val hudControlsRow: LinearLayout,
        val keyboardToggleButton: ImageView,
        val keyboardIcon: OverlayVectorIcon,
        val scaleDownButton: TextView,
        val scaleValueLabel: TextView,
        val scaleUpButton: TextView,
        val hudLogButton: TextView,
        val errorBanner: LinearLayout,
        val errorLabel: TextView,
        val errorLogButton: TextView,
        val errorRetryButton: TextView,
        val errorSkipButton: TextView,
        val dismissErrorButton: ImageView,
        val dismissErrorIcon: OverlayVectorIcon,
        val undoBanner: LinearLayout,
        val undoLabel: TextView,
        val undoActionButton: TextView,
        val dismissUndoButton: ImageView,
        val dismissUndoIcon: OverlayVectorIcon,
    )
}
