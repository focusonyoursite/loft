package app.loft.android.service

import kotlin.math.roundToInt

data class NormalizedBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

data class RawUiNode(
    val id: String,
    val packageName: String,
    val className: String,
    val text: String,
    val contentDescription: String,
    val viewId: String,
    val leftPx: Int,
    val topPx: Int,
    val rightPx: Int,
    val bottomPx: Int,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val isPassword: Boolean = false,
    val isSensitive: Boolean = false,
    val visibleToUser: Boolean = true,
)

data class UiNode(
    val id: String,
    val packageName: String,
    val className: String,
    val text: String,
    val contentDescription: String,
    val viewId: String,
    val bounds: NormalizedBounds,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
)

data class UiSnapshot(
    val packageName: String,
    val isSecure: Boolean,
    val nodes: List<UiNode>,
    val capturedAtMs: Long,
)

/**
 * Pure JVM filter & coordinate normalizer for AccessibilityNodeInfo snapshots.
 */
object UiTreeFilter {
    const val MAX_NODES = 250
    const val SELF_PACKAGE = "app.loft.android"

    fun filterAndNormalize(
        rawNodes: List<RawUiNode>,
        screenWidthPx: Int,
        screenHeightPx: Int,
        isSecureWindow: Boolean = false,
    ): List<UiNode> {
        if (isSecureWindow || screenWidthPx <= 0 || screenHeightPx <= 0) {
            return emptyList()
        }

        val result = ArrayList<UiNode>(minOf(rawNodes.size, MAX_NODES))
        for (raw in rawNodes) {
            if (result.size >= MAX_NODES) break
            if (!raw.visibleToUser) continue
            if (raw.packageName == SELF_PACKAGE) continue
            if (raw.isPassword || raw.isSensitive) continue
            if (raw.rightPx <= raw.leftPx || raw.bottomPx <= raw.topPx) continue

            val cleanText = raw.text.trim()
            val cleanDesc = raw.contentDescription.trim()
            val meaningful = raw.clickable || raw.editable || raw.scrollable ||
                cleanText.isNotEmpty() || cleanDesc.isNotEmpty()
            if (!meaningful) continue

            val bounds = NormalizedBounds(
                left = normalizeCoord(raw.leftPx, screenWidthPx),
                top = normalizeCoord(raw.topPx, screenHeightPx),
                right = normalizeCoord(raw.rightPx, screenWidthPx),
                bottom = normalizeCoord(raw.bottomPx, screenHeightPx),
            )
            result.add(
                UiNode(
                    id = raw.id,
                    packageName = raw.packageName,
                    className = raw.className,
                    text = cleanText,
                    contentDescription = cleanDesc,
                    viewId = raw.viewId,
                    bounds = bounds,
                    clickable = raw.clickable,
                    editable = raw.editable,
                    scrollable = raw.scrollable,
                ),
            )
        }
        return result
    }

    /**
     * Returns a match ONLY when a single unambiguous node matches the query.
     * Multiple matches return null so Loft never clicks the wrong control blindly.
     */
    fun findUniqueMatch(nodes: List<UiNode>, query: String): UiNode? {
        val needle = query.trim()
        if (needle.isEmpty()) return null
        val exact = nodes.filter { node ->
            node.text.equals(needle, ignoreCase = true) ||
                node.contentDescription.equals(needle, ignoreCase = true)
        }
        if (exact.size == 1) return exact[0]
        if (exact.size > 1) return null

        val partial = nodes.filter { node ->
            (node.clickable || node.editable) &&
                (node.text.contains(needle, ignoreCase = true) ||
                    node.contentDescription.contains(needle, ignoreCase = true))
        }
        return if (partial.size == 1) partial[0] else null
    }

    fun normalizeCoord(px: Int, totalPx: Int): Int {
        if (totalPx <= 0) return 0
        return ((px.toFloat() / totalPx.toFloat()) * 1000f).roundToInt().coerceIn(0, 1000)
    }
}
