package app.loft.android.ui

import android.content.res.Configuration
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.loft.android.R
import app.loft.android.ui.theme.LoftTokens
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.delay

private data class FocusPalette(
    val baseTop: Color,
    val baseBottom: Color,
    val primary: Color,
    val secondary: Color,
    val deepAura: Color,
    val activeWord: Color,
)

private fun paletteFor(theme: FocusBackdropTheme): FocusPalette = when (theme) {
    FocusBackdropTheme.EMERALD_GLASS -> FocusPalette(
        baseTop = Color(0xFF070B0D),
        baseBottom = Color(0xFF06080A),
        primary = Color(0xFF10B981),
        secondary = Color(0xFF5EEAD4),
        deepAura = Color(0xFF064E3B),
        activeWord = Color(0xFF34D399),
    )
    FocusBackdropTheme.AURORA -> FocusPalette(
        baseTop = Color(0xFF070912),
        baseBottom = Color(0xFF05070D),
        primary = Color(0xFF22D3EE),
        secondary = Color(0xFF818CF8),
        deepAura = Color(0xFF10B981),
        activeWord = Color(0xFF5EEAD4),
    )
    FocusBackdropTheme.MIDNIGHT -> FocusPalette(
        baseTop = Color(0xFF060911),
        baseBottom = Color(0xFF04060B),
        primary = Color(0xFF38BDF8),
        secondary = Color(0xFF93C5FD),
        deepAura = Color(0xFF1E3A8A),
        activeWord = Color(0xFF7DD3FC),
    )
    FocusBackdropTheme.AMBER_PULSE -> FocusPalette(
        baseTop = Color(0xFF0D0906),
        baseBottom = Color(0xFF070504),
        primary = Color(0xFFF59E0B),
        secondary = Color(0xFFFDBA74),
        deepAura = Color(0xFF78350F),
        activeWord = Color(0xFFFBBF24),
    )
}

/**
 * Full-screen hypnotic audio-reactive Loft FocusMode supporting Portrait and 2-zone Landscape
 * desk-stand split, 4 atmospheric themes, 4 60fps Canvas visualizers, 3 editorial text styles,
 * and an inline live-preview `Stijl` glass customization drawer.
 */
@Composable
fun FocusModeScreen(
    state: FocusModeUiState,
    onUpdateStyle: (
        theme: FocusBackdropTheme,
        visualizer: FocusVisualizerMode,
        textStyle: FocusTextStyle,
        idleSec: Int,
    ) -> Unit,
    onStopClick: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = remember(state.theme) { paletteFor(state.theme) }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    var chromeVisible by remember { mutableStateOf(true) }
    var styleDrawerOpen by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }

    // Smooth spring-damped audio energy for organic 60fps motion
    val ambientBaseline = when (state.speaker) {
        FocusSpeaker.LOFT -> 0.26f
        FocusSpeaker.USER, FocusSpeaker.LISTENING -> 0.16f
        FocusSpeaker.THINKING -> 0.22f
        FocusSpeaker.IDLE -> 0.08f
    }
    val targetEnergy = maxOf(state.audioLevel, ambientBaseline).coerceIn(0f, 1f)
    val smoothEnergy by animateFloatAsState(
        targetValue = targetEnergy,
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "focus_audio_energy",
    )

    // Auto-fade chrome gently after 3.5s of stillness while style drawer is closed
    LaunchedEffect(chromeVisible, styleDrawerOpen, interactionTick) {
        if (chromeVisible && !styleDrawerOpen) {
            delay(3_500L)
            chromeVisible = false
        }
    }

    val chromeAlpha by animateFloatAsState(
        targetValue = if (chromeVisible || styleDrawerOpen) 1f else 0f,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "focus_chrome_alpha",
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                if (styleDrawerOpen) {
                    styleDrawerOpen = false
                } else {
                    chromeVisible = !chromeVisible
                }
                interactionTick++
            },
    ) {
        // 1. Frosted / blurred drifting atmospheric backdrop
        FocusAtmosphericBackdrop(
            palette = palette,
            energy = smoothEnergy,
            modifier = Modifier.fillMaxSize(),
        )

        // 2. Main stage (Portrait vertical vs Landscape 2-zone desk-stand split)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = if (isLandscape) 24.dp else 20.dp, vertical = 14.dp),
        ) {
            if (isLandscape) {
                LandscapeStage(
                    state = state,
                    palette = palette,
                    energy = smoothEnergy,
                    chromeAlpha = chromeAlpha,
                    onOpenStyle = {
                        styleDrawerOpen = !styleDrawerOpen
                        chromeVisible = true
                        interactionTick++
                    },
                    onStopClick = {
                        interactionTick++
                        onStopClick()
                    },
                    onClose = onClose,
                )
            } else {
                PortraitStage(
                    state = state,
                    palette = palette,
                    energy = smoothEnergy,
                    chromeAlpha = chromeAlpha,
                    styleDrawerOpen = styleDrawerOpen,
                    onOpenStyle = {
                        styleDrawerOpen = !styleDrawerOpen
                        chromeVisible = true
                        interactionTick++
                    },
                    onStopClick = {
                        interactionTick++
                        onStopClick()
                    },
                    onClose = onClose,
                )
            }

            // 3. Inline glass `Stijl` customization drawer with live instant preview
            AnimatedVisibility(
                visible = styleDrawerOpen,
                enter = fadeIn(tween(220)) + slideInVertically(tween(260)) { it / 4 },
                exit = fadeOut(tween(180)) + slideOutVertically(tween(200)) { it / 4 },
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                FocusStyleGlassDrawer(
                    state = state,
                    palette = palette,
                    onUpdateStyle = { theme, vis, txt, idle ->
                        interactionTick++
                        onUpdateStyle(theme, vis, txt, idle)
                    },
                    onDismiss = {
                        styleDrawerOpen = false
                        interactionTick++
                    },
                )
            }
        }
    }
}

@Composable
private fun PortraitStage(
    state: FocusModeUiState,
    palette: FocusPalette,
    energy: Float,
    chromeAlpha: Float,
    styleDrawerOpen: Boolean,
    onOpenStyle: () -> Unit,
    onStopClick: () -> Unit,
    onClose: () -> Unit,
) {
    val textStageAlpha by animateFloatAsState(
        targetValue = if (styleDrawerOpen) 0f else 1f,
        animationSpec = tween(durationMillis = 200),
        label = "focus_text_stage_alpha",
    )

    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        FocusTopHeader(
            state = state,
            palette = palette,
            alpha = chromeAlpha,
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.42f),
            contentAlignment = Alignment.Center,
        ) {
            FocusAudioVisualizer(
                mode = state.visualizer,
                palette = palette,
                energy = energy,
                speaker = state.speaker,
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.88f),
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.48f)
                .alpha(textStageAlpha),
            contentAlignment = Alignment.Center,
        ) {
            FocusLiveTextStage(
                state = state,
                palette = palette,
                energy = energy,
                isLandscape = false,
            )
        }

        FocusBottomControls(
            palette = palette,
            alpha = chromeAlpha,
            isActiveSession = state.speaker != FocusSpeaker.IDLE,
            onOpenStyle = onOpenStyle,
            onStopClick = onStopClick,
            onClose = onClose,
        )
    }
}

@Composable
private fun LandscapeStage(
    state: FocusModeUiState,
    palette: FocusPalette,
    energy: Float,
    chromeAlpha: Float,
    onOpenStyle: () -> Unit,
    onStopClick: () -> Unit,
    onClose: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // Left 40% zone: Visualizer + live speaker pill + compact bottom controls
        Column(
            modifier = Modifier
                .weight(0.40f)
                .fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(maxOf(chromeAlpha, 0.72f)),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_loft_mark),
                    contentDescription = "Loft",
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp)),
                )
                LoftStatusPill(
                    label = state.speaker.label,
                    dotColor = palette.primary,
                    pulsing = state.speaker != FocusSpeaker.IDLE,
                    borderColor = palette.primary.copy(alpha = 0.45f),
                    fillColor = palette.primary.copy(alpha = 0.14f),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                FocusAudioVisualizer(
                    mode = state.visualizer,
                    palette = palette,
                    energy = energy,
                    speaker = state.speaker,
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(0.86f),
                )
            }

            FocusBottomControls(
                palette = palette,
                alpha = chromeAlpha,
                isActiveSession = state.speaker != FocusSpeaker.IDLE,
                onOpenStyle = onOpenStyle,
                onStopClick = onStopClick,
                onClose = onClose,
            )
        }

        // Subtle vertical architectural divider
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight(0.76f)
                .background(LoftTokens.Hairline),
        )

        // Right 60% zone: Giant editorial live transcript
        Box(
            modifier = Modifier
                .weight(0.60f)
                .fillMaxHeight(),
            contentAlignment = Alignment.Center,
        ) {
            FocusLiveTextStage(
                state = state,
                palette = palette,
                energy = energy,
                isLandscape = true,
            )
        }
    }
}

@Composable
private fun FocusTopHeader(
    state: FocusModeUiState,
    palette: FocusPalette,
    alpha: Float,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(maxOf(alpha, 0.34f)),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_loft_mark),
            contentDescription = "Loft",
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(8.dp)),
        )
        LoftStatusPill(
            label = state.speaker.label,
            dotColor = palette.primary,
            pulsing = state.speaker != FocusSpeaker.IDLE,
            borderColor = palette.primary.copy(alpha = 0.45f),
            fillColor = palette.primary.copy(alpha = 0.14f),
        )
        Spacer(Modifier.weight(1f))
        if (state.modelName.isNotBlank()) {
            Text(
                text = state.modelName,
                color = LoftTokens.Text3,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FocusBottomControls(
    palette: FocusPalette,
    alpha: Float,
    isActiveSession: Boolean,
    onOpenStyle: () -> Unit,
    onStopClick: () -> Unit,
    onClose: () -> Unit,
) {
    Surface(
        modifier = Modifier.alpha(alpha),
        shape = RoundedCornerShape(999.dp),
        color = LoftTokens.SurfaceTop.copy(alpha = 0.78f),
        border = BorderStroke(1.dp, LoftTokens.Hairline),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onOpenStyle) {
                Text("Stijl", color = palette.secondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            if (isActiveSession) {
                Surface(
                    onClick = onStopClick,
                    shape = RoundedCornerShape(999.dp),
                    color = LoftTokens.Primary,
                ) {
                    Text(
                        text = "Stop",
                        color = LoftTokens.OnLight,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
                    )
                }
            }
            TextButton(onClick = onClose) {
                Text("Sluit", color = LoftTokens.Text2, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun FocusAtmosphericBackdrop(
    palette: FocusPalette,
    energy: Float,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "focus_backdrop")
    val driftA by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 11_000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "drift_a",
    )
    val driftB by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 15_000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "drift_b",
    )

    Box(
        modifier = modifier.background(
            Brush.verticalGradient(listOf(palette.baseTop, palette.baseBottom)),
        ),
    ) {
        // Blurred drifting luminous aura layer (API 31+ RenderEffect blur)
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .blur(56.dp),
        ) {
            val w = size.width
            val h = size.height
            val baseRadius = min(w, h) * (0.48f + energy * 0.16f)

            val centerA = Offset(
                x = w * (0.28f + 0.34f * driftA),
                y = h * (0.24f + 0.16f * driftB),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        palette.primary.copy(alpha = 0.32f + energy * 0.22f),
                        palette.deepAura.copy(alpha = 0.14f),
                        Color.Transparent,
                    ),
                    center = centerA,
                    radius = baseRadius,
                ),
                radius = baseRadius,
                center = centerA,
            )

            val centerB = Offset(
                x = w * (0.74f - 0.30f * driftB),
                y = h * (0.72f - 0.22f * driftA),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        palette.secondary.copy(alpha = 0.20f + energy * 0.16f),
                        palette.deepAura.copy(alpha = 0.10f),
                        Color.Transparent,
                    ),
                    center = centerB,
                    radius = baseRadius * 0.92f,
                ),
                radius = baseRadius * 0.92f,
                center = centerB,
            )
        }

        // Subtle dark editorial vignette for razor-sharp typography contrast
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color(0x6606080B),
                        0.45f to Color(0x2406080B),
                        1f to Color(0x8805070A),
                    ),
                ),
        )
    }
}

@Composable
private fun FocusAudioVisualizer(
    mode: FocusVisualizerMode,
    palette: FocusPalette,
    energy: Float,
    speaker: FocusSpeaker,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "focus_visualizer_phase")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (speaker == FocusSpeaker.THINKING) 2_200 else 3_600,
                easing = LinearEasing,
            ),
            repeatMode = RepeatMode.Restart,
        ),
        label = "visualizer_phase",
    )
    val rippleProgress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2_800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "ripple_progress",
    )

    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val minDim = min(size.width, size.height)

        when (mode) {
            FocusVisualizerMode.GLOW_ORB -> {
                val outerR = minDim * (0.38f + energy * 0.14f)
                val coreR = minDim * (0.19f + energy * 0.09f)

                // Soft outer atmospheric bloom
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            palette.primary.copy(alpha = 0.34f + energy * 0.28f),
                            palette.secondary.copy(alpha = 0.12f),
                            Color.Transparent,
                        ),
                        center = Offset(cx, cy),
                        radius = outerR * 1.25f,
                    ),
                    radius = outerR * 1.25f,
                    center = Offset(cx, cy),
                )

                // Soft shockwave ring
                drawCircle(
                    color = palette.secondary.copy(alpha = 0.16f + energy * 0.32f),
                    radius = outerR * (0.76f + 0.12f * sin(phase)),
                    center = Offset(cx, cy),
                    style = Stroke(width = 2.dp.toPx()),
                )

                // Morphing organic energy orb
                val orbPath = Path()
                val steps = 72
                val wobbleAmp = coreR * (0.045f + energy * 0.11f)
                for (i in 0..steps) {
                    val theta = (i.toFloat() / steps) * (2f * PI.toFloat())
                    val harmonic =
                        sin(theta * 3f + phase) * 0.55f +
                            cos(theta * 5f - phase * 1.4f) * 0.30f +
                            sin(theta * 2f + phase * 0.7f) * 0.15f
                    val r = coreR + wobbleAmp * harmonic
                    val px = cx + r * cos(theta)
                    val py = cy + r * sin(theta)
                    if (i == 0) orbPath.moveTo(px, py) else orbPath.lineTo(px, py)
                }
                orbPath.close()

                drawPath(
                    path = orbPath,
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.90f),
                            palette.secondary.copy(alpha = 0.88f),
                            palette.primary.copy(alpha = 0.80f),
                            palette.deepAura.copy(alpha = 0.65f),
                        ),
                        center = Offset(cx - coreR * 0.18f, cy - coreR * 0.18f),
                        radius = coreR * 1.35f,
                    ),
                )
            }

            FocusVisualizerMode.EQUALIZER -> {
                val barCount = 19
                val half = barCount / 2
                val totalWidth = size.width * 0.84f
                val step = totalWidth / barCount
                val barWidth = (step * 0.54f).coerceAtLeast(4.dp.toPx())
                val maxBarH = size.height * 0.74f
                val startX = cx - totalWidth / 2f + (step - barWidth) / 2f

                for (i in 0 until barCount) {
                    val normDist = kotlin.math.abs(i - half).toFloat() / half.toFloat()
                    val bellEnvelope = (1f - normDist * normDist).coerceAtLeast(0.18f)
                    val wave = 0.5f + 0.5f * sin(phase * 1.5f + i * 0.58f)
                    val wave2 = 0.5f + 0.5f * cos(phase * 2.1f - i * 0.92f)
                    val cadence = 0.35f + 0.65f * (wave * 0.65f + wave2 * 0.35f)
                    val barHeight = (maxBarH * bellEnvelope * (0.14f + 0.86f * energy * cadence))
                        .coerceAtLeast(10.dp.toPx())
                    val left = startX + i * step
                    val top = cy - barHeight / 2f

                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                palette.secondary.copy(alpha = 0.95f),
                                palette.primary.copy(alpha = 0.88f),
                                palette.deepAura.copy(alpha = 0.55f),
                            ),
                            startY = top,
                            endY = top + barHeight,
                        ),
                        topLeft = Offset(left, top),
                        size = Size(barWidth, barHeight),
                        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                    )
                }
            }

            FocusVisualizerMode.RIPPLE_RING -> {
                val ringCount = 5
                val maxR = minDim * 0.44f
                val minR = minDim * 0.11f

                for (i in 0 until ringCount) {
                    val p = (rippleProgress + i.toFloat() / ringCount) % 1f
                    val radius = minR + (maxR - minR) * p * (0.82f + energy * 0.28f)
                    val fade = (1f - p).pow(1.4f)
                    drawCircle(
                        color = palette.primary.copy(alpha = fade * (0.28f + energy * 0.55f)),
                        radius = radius,
                        center = Offset(cx, cy),
                        style = Stroke(width = (1.5f + energy * 3.5f * fade).dp.toPx()),
                    )
                }

                // Crisp central architectural core
                val coreR = minR * (0.86f + energy * 0.30f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.92f),
                            palette.secondary,
                            palette.primary,
                        ),
                        center = Offset(cx, cy),
                        radius = coreR,
                    ),
                    radius = coreR,
                    center = Offset(cx, cy),
                )
            }

            FocusVisualizerMode.HORIZON -> {
                val points = 80
                val left = size.width * 0.04f
                val width = size.width * 0.92f
                val maxAmp = size.height * (0.14f + energy * 0.24f)

                fun buildWave(freq: Float, phaseShift: Float, ampScale: Float): Path {
                    val p = Path()
                    for (i in 0..points) {
                        val t = i.toFloat() / points
                        val x = left + t * width
                        // Hanning taper so edges melt smoothly to zero
                        val taper = 0.5f * (1f - cos(2f * PI.toFloat() * t))
                        val y = cy + sin(t * freq * 2f * PI.toFloat() + phase + phaseShift) *
                            maxAmp * ampScale * taper
                        if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                    }
                    return p
                }

                // Background secondary ribbon
                drawPath(
                    path = buildWave(freq = 1.6f, phaseShift = 1.8f, ampScale = 0.72f),
                    color = palette.deepAura.copy(alpha = 0.55f),
                    style = Stroke(width = 10.dp.toPx(), cap = StrokeCap.Round),
                )
                // Mid glowing ribbon
                drawPath(
                    path = buildWave(freq = 2.2f, phaseShift = 0.7f, ampScale = 0.92f),
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            palette.primary.copy(alpha = 0.85f),
                            palette.secondary.copy(alpha = 0.92f),
                            palette.primary.copy(alpha = 0.85f),
                            Color.Transparent,
                        ),
                    ),
                    style = Stroke(width = 4.5.dp.toPx(), cap = StrokeCap.Round),
                )
                // Crisp luminous foreground wave
                drawPath(
                    path = buildWave(freq = 2.8f, phaseShift = -0.6f, ampScale = 0.58f),
                    color = Color.White.copy(alpha = 0.68f + energy * 0.28f),
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
    }
}

@Composable
private fun FocusLiveTextStage(
    state: FocusModeUiState,
    palette: FocusPalette,
    energy: Float,
    isLandscape: Boolean,
) {
    val words = remember(state.liveText) { FocusModeBridge.splitWords(state.liveText) }
    var autoWordCursor by remember(state.liveText) { mutableIntStateOf(if (words.size <= 1) 0 else -1) }

    // Organic word-by-word reveal when liveText updates without explicit TTS word index
    LaunchedEffect(state.liveText, state.activeWordIndex, state.textStyle) {
        if (state.textStyle == FocusTextStyle.KARAOKE && state.activeWordIndex < 0 && words.isNotEmpty()) {
            for (i in words.indices) {
                autoWordCursor = i
                delay(72L)
            }
        }
    }

    val effectiveWordIndex = when {
        state.activeWordIndex >= 0 -> state.activeWordIndex
        state.speaker == FocusSpeaker.IDLE -> words.lastIndex
        else -> autoWordCursor
    }

    val fontSize = if (isLandscape) 40.sp else 32.sp
    val lineHeight = if (isLandscape) 49.sp else 40.sp
    val textAlign = if (isLandscape) TextAlign.Start else TextAlign.Center

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isLandscape) Alignment.Start else Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.userSubtitle.isNotBlank()) {
            Text(
                text = state.userSubtitle,
                color = LoftTokens.Text3,
                fontSize = if (isLandscape) 16.sp else 14.sp,
                textAlign = textAlign,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        when (state.textStyle) {
            FocusTextStyle.KARAOKE -> {
                val annotated = remember(words, effectiveWordIndex, palette.activeWord, state.speaker) {
                    buildAnnotatedString {
                        words.forEachIndexed { idx, word ->
                            if (idx > 0) append(' ')
                            val style = when {
                                state.speaker == FocusSpeaker.IDLE -> SpanStyle(
                                    color = LoftTokens.Text,
                                    fontWeight = FontWeight.Medium,
                                )
                                idx == effectiveWordIndex -> SpanStyle(
                                    color = palette.activeWord,
                                    fontWeight = FontWeight.Bold,
                                    shadow = Shadow(
                                        color = palette.primary.copy(alpha = 0.55f),
                                        blurRadius = 18f,
                                    ),
                                )
                                idx < effectiveWordIndex -> SpanStyle(
                                    color = LoftTokens.Text,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                else -> SpanStyle(
                                    color = LoftTokens.Text.copy(alpha = 0.34f),
                                    fontWeight = FontWeight.Normal,
                                )
                            }
                            withStyle(style) {
                                append(word)
                            }
                        }
                    }
                }

                Text(
                    text = annotated,
                    fontSize = fontSize,
                    lineHeight = lineHeight,
                    letterSpacing = (-0.6).sp,
                    textAlign = textAlign,
                    maxLines = if (isLandscape) 5 else 6,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            FocusTextStyle.TICKER -> {
                val velocityDp = (58 + (energy * 42f).toInt()).dp
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = state.liveText,
                        color = LoftTokens.Text,
                        fontSize = if (isLandscape) 44.sp else 34.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.7).sp,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .basicMarquee(
                                iterations = Int.MAX_VALUE,
                                velocity = velocityDp,
                            ),
                    )
                    // Left & right alpha fade masks
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .width(34.dp)
                            .height(64.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(palette.baseBottom.copy(alpha = 0.92f), Color.Transparent),
                                ),
                            ),
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(34.dp)
                            .height(64.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(Color.Transparent, palette.baseBottom.copy(alpha = 0.92f)),
                                ),
                            ),
                    )
                }
            }

            FocusTextStyle.CINEMA -> {
                AnimatedContent(
                    targetState = state.liveText,
                    transitionSpec = {
                        (fadeIn(tween(340)) + slideInVertically(tween(340)) { it / 6 })
                            .togetherWith(fadeOut(tween(240)) + slideOutVertically(tween(240)) { -it / 6 })
                    },
                    label = "focus_cinema_text",
                ) { text ->
                    Text(
                        text = text,
                        style = TextStyle(
                            color = LoftTokens.Text,
                            fontSize = if (isLandscape) 44.sp else 34.sp,
                            lineHeight = if (isLandscape) 54.sp else 42.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.8).sp,
                            textAlign = textAlign,
                            shadow = Shadow(
                                color = palette.primary.copy(alpha = 0.25f),
                                blurRadius = 20f,
                            ),
                        ),
                        maxLines = if (isLandscape) 4 else 5,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun FocusStyleGlassDrawer(
    state: FocusModeUiState,
    palette: FocusPalette,
    onUpdateStyle: (
        theme: FocusBackdropTheme,
        visualizer: FocusVisualizerMode,
        textStyle: FocusTextStyle,
        idleSec: Int,
    ) -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { /* absorb clicks inside drawer */ },
        shape = RoundedCornerShape(22.dp),
        color = LoftTokens.CardElevated,
        border = BorderStroke(1.dp, palette.primary.copy(alpha = 0.42f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "FOCUSMODE STIJL",
                        style = MaterialTheme.typography.labelSmall,
                        color = LoftTokens.Text3,
                    )
                    Text(
                        text = "Live aanpassen",
                        style = MaterialTheme.typography.titleMedium,
                        color = LoftTokens.Text,
                    )
                }
                TextButton(onClick = onDismiss) {
                    Text("Gereed", color = palette.secondary, fontWeight = FontWeight.SemiBold)
                }
            }

            HorizontalDivider(color = LoftTokens.Hairline)

            StyleGroupLabel("ACHTERGROND")
            LoftSegmentedControl(
                options = FocusBackdropTheme.entries.map { theme ->
                    val short = when (theme) {
                        FocusBackdropTheme.EMERALD_GLASS -> "Emerald"
                        FocusBackdropTheme.AURORA -> "Aurora"
                        FocusBackdropTheme.MIDNIGHT -> "Midnight"
                        FocusBackdropTheme.AMBER_PULSE -> "Amber"
                    }
                    theme to short
                },
                selected = state.theme,
                onSelect = { onUpdateStyle(it, state.visualizer, state.textStyle, state.idleSec) },
            )

            StyleGroupLabel("EFFECT")
            LoftSegmentedControl(
                options = FocusVisualizerMode.entries.map { it to it.label },
                selected = state.visualizer,
                onSelect = { onUpdateStyle(state.theme, it, state.textStyle, state.idleSec) },
            )

            StyleGroupLabel("TEKST")
            LoftSegmentedControl(
                options = FocusTextStyle.entries.map { it to it.label },
                selected = state.textStyle,
                onSelect = { onUpdateStyle(state.theme, state.visualizer, it, state.idleSec) },
            )

            StyleGroupLabel("AUTO-FOCUS NA INACTIVITEIT")
            LoftSegmentedControl(
                options = FocusModeUiState.ALLOWED_IDLE_SECONDS.map { sec ->
                    sec to FocusModeBridge.formatIdleSecLabel(sec)
                },
                selected = state.idleSec,
                onSelect = { onUpdateStyle(state.theme, state.visualizer, state.textStyle, it) },
            )
        }
    }
}

@Composable
private fun StyleGroupLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = LoftTokens.Text3,
    )
}
