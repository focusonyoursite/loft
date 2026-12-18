package app.loft.android.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Architectural Graphite & Signal Emerald design tokens mirrored from `design/tokens.json`
 * and extended with a full mobile dark-surface ladder.
 */
object LoftTokens {
    // Ink ladder
    val Text = Color(0xFFF5F6F8)
    val Text2 = Color(0xE6B5BCC7)
    val Text3 = Color(0xD98B95A6)
    val OnLight = Color(0xFF0E1116)

    // Surface ladder (deepest canvas -> terminal -> well -> card -> elevated card)
    val Canvas = Color(0xFF0D0F12)
    val Terminal = Color(0xFF0A0C0F)
    val SurfaceTop = Color(0xF5181B20)
    val SurfaceBottom = Color(0xFA101216)
    val SurfaceSolid = Color(0xFF16191E)
    val Card = Color(0xFF15181D)
    val CardElevated = Color(0xFF1B1F26)
    val Well = Color(0xCC0C0E12)

    // Hairlines & interactive fills
    val Line = Color(0x1CFFFFFF)
    val Hairline = Color(0x1CFFFFFF)
    val HairlineAccent = Color(0x5C10B981)
    val Fill = Color(0x14FFFFFF)
    val FillHover = Color(0x24FFFFFF)

    // Brand & Signal Emerald accents
    val Primary = Color(0xFFF5F6F8)
    val Accent = Color(0xFF0B7552)
    val SignalEmerald = Color(0xFF10B981)
    val EmeraldSoft = Color(0x2210B981)
    val Ice = Color(0xFF5EEAD4)
    val Indigo = Color(0xFF065F46)

    // Semantic telemetry states
    val Ok = Color(0xFF34D399)
    val Warn = Color(0xFFF5B942)
    val WarnSoft = Color(0x22F5B942)
    val Stop = Color(0xFFFF837C)
    val StopSoft = Color(0x22FF837C)
    val Trace = Color(0xFFB3B9D6)
}
