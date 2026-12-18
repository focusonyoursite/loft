package app.loft.android.ui

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import app.loft.android.core.ActionGuard
import app.loft.android.core.ActionRisk
import app.loft.android.core.GlobalNavAction
import app.loft.android.core.LoftLog
import app.loft.android.core.LoftStep
import app.loft.android.ui.theme.LoftTokens
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

enum class ApprovalResolutionSource {
    USER_CLICK_ALLOW,
    USER_CLICK_DENY,
    TIMEOUT_DENY,
    CANCELLED_DENY,
    SYNTHETIC_REJECTED,
}

data class ApprovalRequest(
    val id: String = UUID.randomUUID().toString(),
    val risk: ActionRisk,
    val steps: List<LoftStep>,
    val targetLabels: List<String> = emptyList(),
    val activePackage: String = "",
    val summary: String = ApprovalFormatter.summarizeBatch(steps, targetLabels),
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    companion object {
        const val DEFAULT_TIMEOUT_MS = 30_000L

        fun requiresApproval(risk: ActionRisk): Boolean =
            risk == ActionRisk.SENSITIVE || risk == ActionRisk.DESTRUCTIVE
    }
}

/**
 * Pure-Kotlin formatter producing readable Dutch action summaries with automatic secret redaction.
 */
object ApprovalFormatter {
    private const val MAX_PREVIEW_CHARS = 60

    fun titleForRisk(risk: ActionRisk): String = when (risk) {
        ActionRisk.DESTRUCTIVE -> "Onomkeerbare actie bevestigen"
        ActionRisk.SENSITIVE -> "Gevoelige actie bevestigen"
        ActionRisk.SAFE -> "Actie controleren"
    }

    fun riskBadgeLabel(risk: ActionRisk): String = when (risk) {
        ActionRisk.DESTRUCTIVE -> "Hoog risico"
        ActionRisk.SENSITIVE -> "Gevoelig"
        ActionRisk.SAFE -> "Veilig"
    }

    fun summarizeStep(step: LoftStep): String = when (step) {
        is LoftStep.Tap -> "Tik op scherm (${step.x}, ${step.y})"
        is LoftStep.DoubleTap -> "Dubbeltik (${step.x}, ${step.y})"
        is LoftStep.LongPress -> "Lang indrukken (${step.x}, ${step.y})"
        is LoftStep.Swipe -> "Veeg van (${step.x1}, ${step.y1}) naar (${step.x2}, ${step.y2})"
        is LoftStep.TypeText -> {
            val clean = LoftLog.sanitize(step.text.trim())
            val preview = if (clean.length > MAX_PREVIEW_CHARS) {
                clean.take(MAX_PREVIEW_CHARS) + "…"
            } else {
                clean
            }
            "Typ tekst: \"$preview\""
        }
        is LoftStep.ClickNode -> {
            val cleanLabel = LoftLog.sanitize(step.label.ifBlank { step.nodeId }.ifBlank { "element" })
            "Tik op \"$cleanLabel\""
        }
        is LoftStep.GlobalNav -> "Navigatie: ${navLabel(step.action)}"
        is LoftStep.OpenApp -> "Open app: ${LoftLog.sanitize(step.query)}"
        is LoftStep.Wait -> "Wacht ${step.durationMs} ms"
    }

    fun summarizeBatch(
        steps: List<LoftStep>,
        targetLabels: List<String> = emptyList(),
    ): String {
        val lines = steps.mapIndexed { idx, step -> "${idx + 1}. ${summarizeStep(step)}" }.toMutableList()
        val cleanTargets = targetLabels
            .map { LoftLog.sanitize(it.trim()) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (cleanTargets.isNotEmpty()) {
            lines.add("Doelen: ${cleanTargets.joinToString(", ")}")
        }
        return lines.joinToString("\n")
    }

    private fun navLabel(action: GlobalNavAction): String = when (action) {
        GlobalNavAction.BACK -> "Terug"
        GlobalNavAction.HOME -> "Startscherm"
        GlobalNavAction.RECENTS -> "Recente apps"
        GlobalNavAction.NOTIFICATIONS -> "Meldingen"
    }
}

/**
 * Single-use consent gate backed by `CompletableDeferred<Boolean>`.
 *
 * Security invariants:
 * - Never auto-approves on timeout (silence always resolves to `false`).
 * - Never approves on synthetic/non-user-initiated events.
 * - Cancellation or overlay dismissal always resolves to `false`.
 */
class ApprovalDecisionGate(
    val request: ApprovalRequest,
) {
    private val lock = Any()
    private val decision = CompletableDeferred<Boolean>()
    private val resolutionSource = AtomicReference<ApprovalResolutionSource?>(null)

    val isResolved: Boolean
        get() = decision.isCompleted

    val lastResolution: ApprovalResolutionSource?
        get() = resolutionSource.get()

    /**
     * Resolves the gate as approved ONLY when triggered by a genuine user click.
     * Any synthetic call (`isUserInitiated == false`) is rejected and never approves.
     */
    fun approveByUserClick(isUserInitiated: Boolean = true): Boolean {
        if (!isUserInitiated) {
            synchronized(lock) {
                if (!decision.isCompleted) {
                    resolutionSource.set(ApprovalResolutionSource.SYNTHETIC_REJECTED)
                }
            }
            LoftLog.warn("approval", "Blocked synthetic approval attempt for request=${request.id}")
            return false
        }
        val completed = synchronized(lock) {
            if (decision.isCompleted) {
                false
            } else {
                resolutionSource.set(ApprovalResolutionSource.USER_CLICK_ALLOW)
                decision.complete(true)
            }
        }
        if (completed) {
            LoftLog.info("approval", "User approved request=${request.id} (risk=${request.risk.name})")
        }
        return completed
    }

    /**
     * Resolves the gate as denied by explicit user action.
     */
    fun denyByUserClick(): Boolean {
        val completed = synchronized(lock) {
            if (decision.isCompleted) {
                false
            } else {
                resolutionSource.set(ApprovalResolutionSource.USER_CLICK_DENY)
                decision.complete(false)
            }
        }
        if (completed) {
            LoftLog.info("approval", "User denied request=${request.id} (risk=${request.risk.name})")
        }
        return completed
    }

    /**
     * Cancels a pending approval request, always resolving to `false` (deny).
     */
    fun cancel(reason: String = "Geannuleerd"): Boolean {
        val completed = synchronized(lock) {
            if (decision.isCompleted) {
                false
            } else {
                resolutionSource.set(ApprovalResolutionSource.CANCELLED_DENY)
                decision.complete(false)
            }
        }
        if (completed) {
            LoftLog.info("approval", "Cancelled request=${request.id}: ${LoftLog.sanitize(reason)}")
        }
        return completed
    }

    /**
     * Waits up to `timeoutMs` for a user click. Timeout always defaults to `false` (deny).
     */
    suspend fun awaitDecision(timeoutMs: Long = request.timeoutMs): Boolean {
        val boundedTimeout = timeoutMs.coerceAtLeast(1L)
        val result = withTimeoutOrNull(boundedTimeout) {
            decision.await()
        }
        if (result == null) {
            synchronized(lock) {
                if (!decision.isCompleted) {
                    resolutionSource.set(ApprovalResolutionSource.TIMEOUT_DENY)
                    decision.complete(false)
                }
            }
            LoftLog.warn("approval", "Approval timed out after ${boundedTimeout}ms; defaulted to deny")
            return false
        }
        val source = resolutionSource.get()
        return result && source == ApprovalResolutionSource.USER_CLICK_ALLOW
    }
}

/**
 * Displays a dedicated `TYPE_ACCESSIBILITY_OVERLAY` approval card separate from the floating bar.
 * Always cleans up its WindowManager view on decision, timeout, cancellation, or `dismiss()`.
 */
class ApprovalOverlayController {
    private var windowManager: WindowManager? = null
    private var rootView: View? = null
    private var activeGate: ApprovalDecisionGate? = null
    private var mainHandler: Handler? = null

    /**
     * Evaluates batch risk via `ActionGuard.classifyRisk`. Returns `true` immediately for `SAFE`
     * batches, and prompts the user via the approval overlay for `SENSITIVE` or `DESTRUCTIVE`.
     */
    suspend fun requireApprovalIfNeeded(
        service: AccessibilityService,
        steps: List<LoftStep>,
        targetLabels: List<String> = emptyList(),
        activePackage: String = "",
        timeoutMs: Long = ApprovalRequest.DEFAULT_TIMEOUT_MS,
    ): Boolean {
        val risk = ActionGuard.classifyRisk(steps, targetLabels)
        if (!ApprovalRequest.requiresApproval(risk)) {
            return true
        }
        val request = ApprovalRequest(
            risk = risk,
            steps = steps,
            targetLabels = targetLabels,
            activePackage = activePackage,
            timeoutMs = timeoutMs,
        )
        return requestApproval(service, request)
    }

    /**
     * Always presents the approval card and awaits an explicit user tap on `Weigeren` or `Toestaan`.
     * Silence, timeout, dismissal, or error always returns `false`.
     */
    suspend fun requestApproval(
        service: AccessibilityService,
        request: ApprovalRequest,
    ): Boolean {
        dismiss("Vervangen door nieuwe aanvraag")

        val gate = ApprovalDecisionGate(request)
        activeGate = gate
        val handler = Handler(Looper.getMainLooper())
        mainHandler = handler

        val attached = CompletableDeferred<Boolean>()
        runOnMainThread(handler) {
            val wm = service.getSystemService(WindowManager::class.java)
            if (wm == null) {
                LoftLog.warn("approval", "WindowManager unavailable; denying approval safely")
                attached.complete(false)
                return@runOnMainThread
            }

            val overlayView = buildApprovalView(service, request, gate)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_DIM_BEHIND,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.CENTER
                dimAmount = 0.55f
            }

            try {
                wm.addView(overlayView, params)
                windowManager = wm
                rootView = overlayView
                attached.complete(true)
            } catch (t: Throwable) {
                LoftLog.warn("approval", "Failed to show approval overlay: ${t.javaClass.simpleName}")
                attached.complete(false)
            }
        }

        if (!attached.await()) {
            gate.cancel("Overlay kon niet worden getoond")
            dismiss("Overlay-fout")
            return false
        }

        return try {
            gate.awaitDecision(request.timeoutMs)
        } finally {
            removeOverlayView()
            if (activeGate === gate) {
                activeGate = null
            }
        }
    }

    fun dismiss(reason: String = "Overlay gesloten") {
        activeGate?.cancel(reason)
        activeGate = null
        removeOverlayView()
    }

    private fun removeOverlayView() {
        val handler = mainHandler ?: return
        runOnMainThread(handler) {
            handler.removeCallbacksAndMessages(null)
            val wm = windowManager
            val view = rootView
            if (wm != null && view != null) {
                try {
                    wm.removeViewImmediate(view)
                } catch (_: Throwable) {
                    try {
                        wm.removeView(view)
                    } catch (_: Throwable) {
                        // Window token may already be gone.
                    }
                }
            }
            rootView = null
            windowManager = null
            mainHandler = null
        }
    }

    private fun runOnMainThread(handler: Handler, block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            handler.post(block)
        }
    }

    private fun buildApprovalView(
        context: Context,
        request: ApprovalRequest,
        gate: ApprovalDecisionGate,
    ): View {
        val backdrop = FrameLayout(context).apply {
            setBackgroundColor(LoftTokens.Well.toArgb())
            setPadding(dp(context, 20f), dp(context, 24f), dp(context, 20f), dp(context, 24f))
        }

        val accentColor = when (request.risk) {
            ActionRisk.DESTRUCTIVE -> LoftTokens.Stop.toArgb()
            ActionRisk.SENSITIVE -> LoftTokens.Warn.toArgb()
            ActionRisk.SAFE -> LoftTokens.SignalEmerald.toArgb()
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedRect(
                fillArgb = LoftTokens.SurfaceSolid.toArgb(),
                strokeArgb = accentColor,
                strokePx = dp(context, 1.5f),
                radiusPx = dp(context, 18f).toFloat(),
            )
            setPadding(dp(context, 18f), dp(context, 18f), dp(context, 18f), dp(context, 18f))
            elevation = dp(context, 12f).toFloat()
        }

        // Top badge + title
        val badge = TextView(context).apply {
            text = ApprovalFormatter.riskBadgeLabel(request.risk)
            setTextColor(LoftTokens.OnLight.toArgb())
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = roundedRect(
                fillArgb = accentColor,
                strokeArgb = accentColor,
                strokePx = 0,
                radiusPx = dp(context, 99f).toFloat(),
            )
            setPadding(dp(context, 10f), dp(context, 4f), dp(context, 10f), dp(context, 4f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(context, 10f)
            }
        }

        val title = TextView(context).apply {
            text = ApprovalFormatter.titleForRisk(request.risk)
            setTextColor(LoftTokens.Text.toArgb())
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(context, 6f)
            }
        }

        card.addView(badge)
        card.addView(title)

        if (request.activePackage.isNotBlank()) {
            val appLine = TextView(context).apply {
                text = "App: ${LoftLog.sanitize(request.activePackage)}"
                setTextColor(LoftTokens.Text3.toArgb())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = dp(context, 10f)
                }
            }
            card.addView(appLine)
        }

        // Action summary container
        val summaryBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedRect(
                fillArgb = LoftTokens.Well.toArgb(),
                strokeArgb = LoftTokens.Line.toArgb(),
                strokePx = dp(context, 1f),
                radiusPx = dp(context, 12f).toFloat(),
            )
            setPadding(dp(context, 12f), dp(context, 12f), dp(context, 12f), dp(context, 12f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(context, 10f)
            }
        }

        val summaryText = TextView(context).apply {
            text = request.summary.ifBlank {
                ApprovalFormatter.summarizeBatch(request.steps, request.targetLabels)
            }
            setTextColor(LoftTokens.Text.toArgb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setLineSpacing(dp(context, 3f).toFloat(), 1.0f)
        }
        summaryBox.addView(summaryText)
        card.addView(summaryBox)

        val silenceNote = TextView(context).apply {
            text = "Stilte of time-out weigert automatisch."
            setTextColor(LoftTokens.Text2.toArgb())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(context, 14f)
            }
        }
        card.addView(silenceNote)

        // Action buttons row
        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        val denyButton = TextView(context).apply {
            text = "Weigeren"
            gravity = Gravity.CENTER
            setTextColor(LoftTokens.Text.toArgb())
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            isClickable = true
            isFocusable = true
            background = roundedRect(
                fillArgb = LoftTokens.Fill.toArgb(),
                strokeArgb = LoftTokens.Line.toArgb(),
                strokePx = dp(context, 1f),
                radiusPx = dp(context, 12f).toFloat(),
            )
            setPadding(dp(context, 16f), dp(context, 11f), dp(context, 16f), dp(context, 11f))
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply {
                marginEnd = dp(context, 10f)
            }
            setOnClickListener {
                gate.denyByUserClick()
            }
        }

        val allowButton = TextView(context).apply {
            text = "Toestaan"
            gravity = Gravity.CENTER
            setTextColor(LoftTokens.OnLight.toArgb())
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            isClickable = true
            isFocusable = true
            // Block obscured tapjacking overlays from triggering approval.
            filterTouchesWhenObscured = true
            background = roundedRect(
                fillArgb = LoftTokens.Primary.toArgb(),
                strokeArgb = LoftTokens.Primary.toArgb(),
                strokePx = dp(context, 1f),
                radiusPx = dp(context, 12f).toFloat(),
            )
            setPadding(dp(context, 16f), dp(context, 11f), dp(context, 16f), dp(context, 11f))
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            )
            setOnClickListener { view ->
                val genuineWindowClick = view.isAttachedToWindow && view.hasWindowFocus()
                gate.approveByUserClick(isUserInitiated = genuineWindowClick)
            }
        }

        buttonRow.addView(denyButton)
        buttonRow.addView(allowButton)
        card.addView(buttonRow)

        backdrop.addView(
            card,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )
        return backdrop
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
        if (strokePx > 0) {
            setStroke(strokePx, strokeArgb)
        }
    }

    private fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
}
