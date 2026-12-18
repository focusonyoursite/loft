package app.loft.android.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key

private fun buildColorScheme(palette: LoftPalette): ColorScheme = if (palette.theme.isLight) {
    lightColorScheme(
        primary = palette.primary,
        onPrimary = palette.onLight,
        primaryContainer = palette.accent,
        onPrimaryContainer = palette.onAccent,
        secondary = palette.signal,
        onSecondary = palette.onAccent,
        secondaryContainer = palette.signalSoft,
        onSecondaryContainer = palette.text,
        tertiary = palette.ice,
        onTertiary = palette.onAccent,
        background = palette.canvas,
        onBackground = palette.text,
        surface = palette.card,
        onSurface = palette.text,
        surfaceVariant = palette.well,
        onSurfaceVariant = palette.text2,
        outline = palette.hairline,
        outlineVariant = palette.hairline,
        error = palette.stop,
        onError = palette.onAccent,
    )
} else {
    darkColorScheme(
        primary = palette.primary,
        onPrimary = palette.onLight,
        primaryContainer = palette.accent,
        onPrimaryContainer = palette.onAccent,
        secondary = palette.signal,
        onSecondary = palette.onLight,
        secondaryContainer = palette.indigo,
        onSecondaryContainer = palette.onAccent,
        tertiary = palette.ice,
        onTertiary = palette.onLight,
        background = palette.canvas,
        onBackground = palette.text,
        surface = palette.card,
        onSurface = palette.text,
        surfaceVariant = palette.cardElevated,
        onSurfaceVariant = palette.text2,
        outline = palette.hairline,
        outlineVariant = palette.hairline,
        error = palette.stop,
        onError = palette.onLight,
    )
}

@Composable
fun LoftTheme(
    appTheme: LoftAppTheme = LoftAppTheme.DEFAULT,
    content: @Composable () -> Unit,
) {
    val palette = LoftPalettes.forTheme(appTheme)
    LoftTokens.applyPalette(palette)
    val colorScheme = buildColorScheme(palette)

    CompositionLocalProvider(LocalLoftPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
        ) {
            key(appTheme.id) {
                content()
            }
        }
    }
}
