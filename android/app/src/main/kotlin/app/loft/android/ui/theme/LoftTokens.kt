package app.loft.android.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Live-switchable design tokens synced with the active `LoftAppTheme` (`A1`–`A6`).
 *
 * Defaults to A2 Braun / Industrial Orange (`LoftPalettes.A2Braun`) and updates atomically
 * when `LoftTheme(appTheme)` applies a new palette, ensuring every Compose screen and native
 * Android View re-skins cleanly (including A6 Nordic Polar Daylight Light Mode).
 */
object LoftTokens {
    @Volatile
    private var active: LoftPalette = LoftPalettes.A2Braun

    fun currentPalette(): LoftPalette = active

    fun applyPalette(palette: LoftPalette) {
        active = palette
    }

    fun applyTheme(theme: LoftAppTheme) {
        active = LoftPalettes.forTheme(theme)
    }

    val IsLight: Boolean get() = active.theme.isLight

    // Ink ladder
    val Text: Color get() = active.text
    val Text2: Color get() = active.text2
    val Text3: Color get() = active.text3
    val OnLight: Color get() = active.onLight
    val OnAccent: Color get() = active.onAccent

    // Surface ladder
    val Canvas: Color get() = active.canvas
    val Terminal: Color get() = active.terminal
    val SurfaceTop: Color get() = active.surfaceTop
    val SurfaceBottom: Color get() = active.surfaceBottom
    val SurfaceSolid: Color get() = active.surfaceSolid
    val Card: Color get() = active.card
    val CardElevated: Color get() = active.cardElevated
    val Well: Color get() = active.well

    // Hairlines & fills
    val Line: Color get() = active.hairline
    val Hairline: Color get() = active.hairline
    val HairlineAccent: Color get() = active.hairlineAccent
    val Fill: Color get() = active.fill
    val FillHover: Color get() = active.fillHover

    // Primary brand signal
    val Primary: Color get() = active.primary
    val Accent: Color get() = active.accent
    val SignalOrange: Color get() = active.signal
    val SignalEmerald: Color get() = active.signal
    val OrangeSoft: Color get() = active.signalSoft
    val EmeraldSoft: Color get() = active.signalSoft
    val Ice: Color get() = active.ice
    val Indigo: Color get() = active.indigo

    // Semantic telemetry states
    val Ok: Color get() = active.ok
    val OkSoft: Color get() = active.okSoft
    val OkHairline: Color get() = active.okHairline
    val Warn: Color get() = active.warn
    val WarnSoft: Color get() = active.warnSoft
    val Stop: Color get() = active.stop
    val StopSoft: Color get() = active.stopSoft
    val Trace: Color get() = active.trace
}
