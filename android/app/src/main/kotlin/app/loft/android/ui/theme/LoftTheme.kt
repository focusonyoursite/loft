package app.loft.android.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val LoftDarkColorScheme = darkColorScheme(
    primary = LoftTokens.Primary,
    onPrimary = LoftTokens.OnLight,
    primaryContainer = LoftTokens.Accent,
    onPrimaryContainer = LoftTokens.Text,
    secondary = LoftTokens.SignalEmerald,
    onSecondary = LoftTokens.OnLight,
    secondaryContainer = LoftTokens.Indigo,
    onSecondaryContainer = LoftTokens.Text,
    tertiary = LoftTokens.Ice,
    onTertiary = LoftTokens.OnLight,
    background = LoftTokens.Canvas,
    onBackground = LoftTokens.Text,
    surface = LoftTokens.Card,
    onSurface = LoftTokens.Text,
    surfaceVariant = LoftTokens.CardElevated,
    onSurfaceVariant = LoftTokens.Text2,
    outline = LoftTokens.Hairline,
    outlineVariant = LoftTokens.Line,
    error = LoftTokens.Stop,
    onError = LoftTokens.OnLight,
)

@Composable
fun LoftTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = LoftDarkColorScheme,
        typography = Typography,
        content = content,
    )
}
