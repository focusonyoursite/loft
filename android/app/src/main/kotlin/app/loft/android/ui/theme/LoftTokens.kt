package app.loft.android.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Braun / Industrial Orange (A2) design tokens mirrored from `design/tokens.json`.
 *
 * Note: `SignalEmerald` is retained as a compatibility alias pointing to Braun Safety Orange
 * (`#FF5A1F`) so existing references stay compile-safe, while `Ok` (`#34D399`) remains
 * semantic green strictly for safe/connected/completed states.
 */
object LoftTokens {
    // Warm ivory & anodized aluminum ink ladder
    val Text = Color(0xFFF4F1EC)
    val Text2 = Color(0xE6B8B1A6)
    val Text3 = Color(0xD9A59D92)
    val OnLight = Color(0xFF11100F)

    // Matte obsidian & anodized charcoal surface ladder
    val Canvas = Color(0xFF100F0E)
    val Terminal = Color(0xFF0B0A09)
    val SurfaceTop = Color(0xF71C1A19)
    val SurfaceBottom = Color(0xFA121110)
    val SurfaceSolid = Color(0xFF181615)
    val Card = Color(0xFF1A1817)
    val CardElevated = Color(0xFF23201E)
    val Well = Color(0xCC100F0E)

    // Hairlines & tactile fills
    val Line = Color(0x1CF4F1EC)
    val Hairline = Color(0x1CF4F1EC)
    val HairlineAccent = Color(0x66FF5A1F)
    val Fill = Color(0x14F4F1EC)
    val FillHover = Color(0x24F4F1EC)

    // Braun Safety Orange primary brand signal
    val Primary = Color(0xFFF4F1EC)
    val Accent = Color(0xFFC2410C)
    val SignalOrange = Color(0xFFFF5A1F)
    val SignalEmerald = SignalOrange
    val OrangeSoft = Color(0x24FF5A1F)
    val EmeraldSoft = OrangeSoft
    val Ice = Color(0xFFFF9B6B)
    val Indigo = Color(0xFF7C2D12)

    // Semantic telemetry states (green reserved strictly for genuine OK/connected states)
    val Ok = Color(0xFF34D399)
    val OkSoft = Color(0x2234D399)
    val OkHairline = Color(0x5C34D399)
    val Warn = Color(0xFFF5B942)
    val WarnSoft = Color(0x22F5B942)
    val Stop = Color(0xFFFF6B6B)
    val StopSoft = Color(0x22FF6B6B)
    val Trace = Color(0xFFB3ABA0)
}
