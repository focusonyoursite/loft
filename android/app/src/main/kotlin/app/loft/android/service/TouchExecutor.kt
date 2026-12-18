package app.loft.android.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import app.loft.android.core.GlobalNavAction
import app.loft.android.core.LoftLog
import app.loft.android.core.LoftStep
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

sealed interface StepExecutionResult {
    data object Executed : StepExecutionResult
    data class Failed(val reason: String) : StepExecutionResult
}

/**
 * Executes single validated steps via Android Accessibility APIs without automatic retries.
 */
object TouchExecutor {
    fun toScreenPixels(norm: Int, screenSizePx: Int): Float {
        if (screenSizePx <= 1) return 0f
        val clamped = norm.coerceIn(0, 1000)
        return ((clamped / 1000f) * (screenSizePx - 1)).coerceIn(0f, (screenSizePx - 1).toFloat())
    }

    suspend fun executeStep(
        service: AccessibilityService,
        step: LoftStep,
        screenWidthPx: Int,
        screenHeightPx: Int,
    ): StepExecutionResult {
        return when (step) {
            is LoftStep.Tap -> {
                val x = toScreenPixels(step.x, screenWidthPx)
                val y = toScreenPixels(step.y, screenHeightPx)
                dispatchTap(service, x, y, durationMs = 60L)
            }

            is LoftStep.DoubleTap -> {
                val x = toScreenPixels(step.x, screenWidthPx)
                val y = toScreenPixels(step.y, screenHeightPx)
                val first = dispatchTap(service, x, y, durationMs = 50L)
                if (first is StepExecutionResult.Failed) return first
                delay(70L)
                dispatchTap(service, x, y, durationMs = 50L)
            }

            is LoftStep.LongPress -> {
                val x = toScreenPixels(step.x, screenWidthPx)
                val y = toScreenPixels(step.y, screenHeightPx)
                dispatchTap(service, x, y, durationMs = 600L)
            }

            is LoftStep.Swipe -> {
                val x1 = toScreenPixels(step.x1, screenWidthPx)
                val y1 = toScreenPixels(step.y1, screenHeightPx)
                val x2 = toScreenPixels(step.x2, screenWidthPx)
                val y2 = toScreenPixels(step.y2, screenHeightPx)
                dispatchSwipe(service, x1, y1, x2, y2, step.durationMs)
            }

            is LoftStep.ClickNode -> clickAccessibilityNode(service, step)
            is LoftStep.TypeText -> typeIntoFocusedNode(service, step.text)
            is LoftStep.GlobalNav -> performGlobalNavigation(service, step.action)
            is LoftStep.OpenApp -> launchInstalledApp(service, step.query)
            is LoftStep.Wait -> {
                delay(step.durationMs)
                StepExecutionResult.Executed
            }
        }
    }

    private suspend fun dispatchTap(
        service: AccessibilityService,
        x: Float,
        y: Float,
        durationMs: Long,
    ): StepExecutionResult {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(service, gesture, "tap($x,$y)")
    }

    private suspend fun dispatchSwipe(
        service: AccessibilityService,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long,
    ): StepExecutionResult {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(service, gesture, "swipe($x1,$y1->$x2,$y2)")
    }

    private suspend fun dispatchGesture(
        service: AccessibilityService,
        gesture: GestureDescription,
        description: String,
    ): StepExecutionResult = suspendCancellableCoroutine { cont ->
        val scheduled = service.dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    LoftLog.debug("gesture", "Completed $description")
                    if (cont.isActive) cont.resume(StepExecutionResult.Executed)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    LoftLog.warn("gesture", "Cancelled $description")
                    if (cont.isActive) cont.resume(StepExecutionResult.Failed("Gesture cancelled: $description"))
                }
            },
            null,
        )
        if (!scheduled && cont.isActive) {
            cont.resume(StepExecutionResult.Failed("System refused gesture dispatch: $description"))
        }
    }

    private fun clickAccessibilityNode(
        service: AccessibilityService,
        step: LoftStep.ClickNode,
    ): StepExecutionResult {
        val root = service.rootInActiveWindow
            ?: return StepExecutionResult.Failed("No active window root available.")
        val matches = ArrayList<AccessibilityNodeInfo>()
        collectMatches(root, step, matches)
        if (matches.isEmpty()) {
            return StepExecutionResult.Failed("Control not found: ${step.label.ifBlank { step.nodeId }}")
        }
        if (matches.size > 1 && step.nodeId.isBlank()) {
            return StepExecutionResult.Failed("Ambiguous control (${matches.size} matches): ${step.label}")
        }
        val target = findClickableSelfOrParent(matches[0])
            ?: return StepExecutionResult.Failed("Control is not clickable.")
        val ok = target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        return if (ok) {
            StepExecutionResult.Executed
        } else {
            StepExecutionResult.Failed("ACTION_CLICK failed on target node.")
        }
    }

    private fun typeIntoFocusedNode(
        service: AccessibilityService,
        text: String,
    ): StepExecutionResult {
        val root = service.rootInActiveWindow
            ?: return StepExecutionResult.Failed("No active window root available.")
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findFirstEditable(root)
            ?: return StepExecutionResult.Failed("No focused or editable input field found.")
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        return if (ok) {
            StepExecutionResult.Executed
        } else {
            StepExecutionResult.Failed("ACTION_SET_TEXT refused by target field.")
        }
    }

    private fun performGlobalNavigation(
        service: AccessibilityService,
        action: GlobalNavAction,
    ): StepExecutionResult {
        val code = when (action) {
            GlobalNavAction.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
            GlobalNavAction.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
            GlobalNavAction.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS
            GlobalNavAction.NOTIFICATIONS -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
        }
        val ok = service.performGlobalAction(code)
        return if (ok) {
            StepExecutionResult.Executed
        } else {
            StepExecutionResult.Failed("Global action ${action.name} failed.")
        }
    }

    private fun launchInstalledApp(
        service: AccessibilityService,
        query: String,
    ): StepExecutionResult {
        val pm = service.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val candidates = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        val needle = query.trim()
        val match = candidates.firstOrNull { info ->
            val label = info.loadLabel(pm).toString()
            val pkg = info.activityInfo.packageName
            label.equals(needle, ignoreCase = true) ||
                label.contains(needle, ignoreCase = true) ||
                pkg.equals(needle, ignoreCase = true)
        } ?: return StepExecutionResult.Failed("App not found: $query")

        val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return StepExecutionResult.Failed("App has no launchable activity: ${match.activityInfo.packageName}")

        service.startActivity(launch)
        return StepExecutionResult.Executed
    }

    private fun collectMatches(
        node: AccessibilityNodeInfo,
        step: LoftStep.ClickNode,
        out: MutableList<AccessibilityNodeInfo>,
    ) {
        val viewId = node.viewIdResourceName.orEmpty()
        val text = node.text?.toString().orEmpty().trim()
        val desc = node.contentDescription?.toString().orEmpty().trim()
        val idHit = step.nodeId.isNotBlank() && viewId == step.nodeId
        val labelHit = step.label.isNotBlank() &&
            (text.equals(step.label.trim(), ignoreCase = true) ||
                desc.equals(step.label.trim(), ignoreCase = true))
        if (idHit || labelHit) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectMatches(child, step, out)
        }
    }

    private fun findClickableSelfOrParent(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 5) {
            if (current.isClickable) return current
            current = current.parent
            depth++
        }
        return if (node.isClickable) node else null
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = findFirstEditable(child)
            if (match != null) return match
        }
        return null
    }
}
