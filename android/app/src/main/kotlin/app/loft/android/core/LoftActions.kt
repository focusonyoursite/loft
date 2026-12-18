package app.loft.android.core

enum class GlobalNavAction {
    BACK,
    HOME,
    RECENTS,
    NOTIFICATIONS,
}

enum class ActionRisk {
    SAFE,
    SENSITIVE,
    DESTRUCTIVE,
}

sealed interface LoftStep {
    data class Tap(val x: Int, val y: Int) : LoftStep
    data class DoubleTap(val x: Int, val y: Int) : LoftStep
    data class LongPress(val x: Int, val y: Int) : LoftStep
    data class Swipe(
        val x1: Int,
        val y1: Int,
        val x2: Int,
        val y2: Int,
        val durationMs: Long = 300L,
    ) : LoftStep

    data class TypeText(val text: String) : LoftStep
    data class ClickNode(val nodeId: String, val label: String) : LoftStep
    data class GlobalNav(val action: GlobalNavAction) : LoftStep
    data class OpenApp(val query: String) : LoftStep
    data class Wait(val durationMs: Long) : LoftStep
}
