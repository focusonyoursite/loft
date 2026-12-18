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
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.loft.android.R
import app.loft.android.ui.theme.LocalLoftPalette
import app.loft.android.ui.theme.LoftTokens
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay

private data class FocusPalette(
    val baseTop: Color,
    val baseBottom: Color,
    val primary: Color,
    val secondary: Color,
    val deepAura: Color,
    val activeWord: Color,
    val ledOff: Color,
)

private fun paletteFor(theme: FocusBackdropTheme): FocusPalette = when (theme) {
    FocusBackdropTheme.BRAUN_ORANGE -> FocusPalette(
        baseTop = Color(0xFF131110),
        baseBottom = Color(0xFF0C0B0A),
        primary = Color(0xFFFF5A1F),
        secondary = Color(0xFFFF9B6B),
        deepAura = Color(0xFF7C2D12),
        activeWord = Color(0xFFFF7A45),
        ledOff = Color(0xFF24211F),
    )
    FocusBackdropTheme.EMERALD_GLASS -> FocusPalette(
        baseTop = Color(0xFF070B0D),
        baseBottom = Color(0xFF06080A),
        primary = Color(0xFF10B981),
        secondary = Color(0xFF5EEAD4),
        deepAura = Color(0xFF064E3B),
        activeWord = Color(0xFF34D399),
        ledOff = Color(0xFF16201D),
    )
    FocusBackdropTheme.AURORA -> FocusPalette(
        baseTop = Color(0xFF070912),
        baseBottom = Color(0xFF05070D),
        primary = Color(0xFF22D3EE),
        secondary = Color(0xFF818CF8),
        deepAura = Color(0xFF10B981),
        activeWord = Color(0xFF5EEAD4),
        ledOff = Color(0xFF161A28),
    )
    FocusBackdropTheme.MIDNIGHT -> FocusPalette(
        baseTop = Color(0xFF060911),
        baseBottom = Color(0xFF04060B),
        primary = Color(0xFF38BDF8),
        secondary = Color(0xFF93C5FD),
        deepAura = Color(0xFF1E3A8A),
        activeWord = Color(0xFF7DD3FC),
        ledOff = Color(0xFF151C2A),
    )
    FocusBackdropTheme.AMBER_PULSE -> FocusPalette(
        baseTop = Color(0xFF0D0906),
        baseBottom = Color(0xFF070504),
        primary = Color(0xFFF59E0B),
        secondary = Color(0xFFFDBA74),
        deepAura = Color(0xFF78350F),
        activeWord = Color(0xFFFBBF24),
        ledOff = Color(0xFF231B13),
    )
}

/**
 * Full-screen Braun / Industrial Orange Loft FocusMode featuring:
 * - V5 Dot-Matrix LED Grid (default) + V6 Kinetic Halo Screen Edge + 4 additional 60fps Canvas visualizers
 * - UX4 Ambient Edge Aura around screen perimeter during active speech/listening
 * - TX4 Subtitles + Intent Chips (default) + Woord / Ticker / Cinema editorial text styles
 * - S3 Scoped Context Chip + S4 clickable "Waarom dit?" Trace Dot (ⓘ)
 * - Portrait & UX5 Landscape Split-Stage Desk layouts + unclipped Stijl customization drawer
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
    var traceVisible by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }

    // Smooth spring-damped audio energy for crisp 60fps reaction
    val ambientBaseline = when (state.speaker) {
        FocusSpeaker.LOFT -> 0.30f
        FocusSpeaker.USER, FocusSpeaker.LISTENING -> 0.18f
        FocusSpeaker.THINKING -> 0.24f
        FocusSpeaker.IDLE -> 0.10f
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

    // Auto-fade chrome gently after 3.5s of stillness while style drawer & trace popover are closed
    LaunchedEffect(chromeVisible, styleDrawerOpen, traceVisible, interactionTick) {
        if (chromeVisible && !styleDrawerOpen && !traceVisible) {
            delay(3_500L)
            chromeVisible = false
        }
    }

    val chromeAlpha by animateFloatAsState(
        targetValue = if (chromeVisible || styleDrawerOpen) 1f else 0f,
        animationSpec = tween(durationMillis = 400, easing = FastOutSlowInEasing),
        label = "focus_chrome_alpha",
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                when {
                    styleDrawerOpen -> styleDrawerOpen = false
                    traceVisible -> traceVisible = false
                    else -> chromeVisible = !chromeVisible
                }
                interactionTick++
            },
    ) {
        // 1. Matte obsidian + blurred drifting atmospheric backdrop
        FocusAtmosphericBackdrop(
            palette = palette,
            energy = smoothEnergy,
            modifier = Modifier.fillMaxSize(),
        )

        // 2. UX4 Ambient Edge Aura (dramatic in V6 KINETIC_HALO, subtle ambient pulse when active on all modes)
        val edgeHaloProminent = state.visualizer == FocusVisualizerMode.KINETIC_HALO
        val edgeHaloActive = edgeHaloProminent || state.speaker != FocusSpeaker.IDLE
        FocusAmbientEdgeAura(
            palette = palette,
            energy = smoothEnergy,
            prominent = edgeHaloProminent,
            active = edgeHaloActive,
            modifier = Modifier.fillMaxSize(),
        )

        // 3. Main stage (Portrait vertical vs UX5 Landscape 2-zone Split-Stage Desk)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = if (isLandscape) 26.dp else 20.dp, vertical = 14.dp),
        ) {
            if (isLandscape) {
                LandscapeSplitDeskStage(
                    state = state,
                    palette = palette,
                    energy = smoothEnergy,
                    chromeAlpha = chromeAlpha,
                    traceVisible = traceVisible,
                    onToggleTrace = {
                        traceVisible = !traceVisible
                        chromeVisible = true
                        interactionTick++
                    },
                    onOpenStyle = {
                        styleDrawerOpen = !styleDrawerOpen
                        traceVisible = false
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
                    traceVisible = traceVisible,
                    onToggleTrace = {
                        traceVisible = !traceVisible
                        chromeVisible = true
                        interactionTick++
                    },
                    onOpenStyle = {
                        styleDrawerOpen = !styleDrawerOpen
                        traceVisible = false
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

            // 4. Inline opaque `Stijl` drawer (zero transcript ghosting, 5 themes + 6 visualizers + 4 text styles)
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
    traceVisible: Boolean,
    onToggleTrace: () -> Unit,
    onOpenStyle: () -> Unit,
    onStopClick: () -> Unit,
    onClose: () -> Unit,
) {
    val textStageAlpha by animateFloatAsState(
        targetValue = if (styleDrawerOpen) 0f else 1f,
        animationSpec = tween(durationMillis = 180),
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
            traceVisible = traceVisible,
            onToggleTrace = onToggleTrace,
        )

        if (traceVisible) {
            FocusTracePopover(
                state = state,
                palette = palette,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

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
                    .fillMaxHeight(0.86f),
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
private fun LandscapeSplitDeskStage(
    state: FocusModeUiState,
    palette: FocusPalette,
    energy: Float,
    chromeAlpha: Float,
    traceVisible: Boolean,
    onToggleTrace: () -> Unit,
    onOpenStyle: () -> Unit,
    onStopClick: () -> Unit,
    onClose: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        // Left 40% zone: Braun instrument header + V5/V6 Visualizer + compact bottom controls
        Column(
            modifier = Modifier
                .weight(0.42f)
                .fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            FocusTopHeader(
                state = state,
                palette = palette,
                alpha = maxOf(chromeAlpha, 0.72f),
                traceVisible = traceVisible,
                onToggleTrace = onToggleTrace,
            )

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

        // UX5 Safety Orange anodized hairline divider
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight(0.76f)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.Transparent,
                            palette.primary.copy(alpha = 0.45f),
                            Color.Transparent,
                        ),
                    ),
                ),
        )

        // Right 58% zone: Editorial Subtitles + Intent Chips + optional Trace popover
        Column(
            modifier = Modifier
                .weight(0.58f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.Start,
        ) {
            if (traceVisible) {
                FocusTracePopover(
                    state = state,
                    palette = palette,
                    modifier = Modifier.padding(bottom = 14.dp),
                )
            }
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
    traceVisible: Boolean,
    onToggleTrace: () -> Unit,
) {
    val scopeText = state.scopeBadge.ifBlank { "Lokaal" }
    val hasTrace = state.traceLabel.isNotBlank() || state.modelName.isNotBlank()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(maxOf(alpha, 0.36f)),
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
        // S3 Scoped Context Chip
        LoftStatusPill(
            label = scopeText,
            dotColor = if (scopeText.contains("Lokaal", ignoreCase = true)) LoftTokens.Ok else palette.secondary,
            borderColor = LoftTokens.Hairline,
            fillColor = LoftTokens.Fill,
        )
        Spacer(Modifier.weight(1f))
        // S4 "Waarom dit?" Trace Dot (ⓘ)
        Surface(
            onClick = onToggleTrace,
            shape = CircleShape,
            color = if (traceVisible) palette.primary.copy(alpha = 0.22f) else LoftTokens.Fill,
            border = BorderStroke(
                1.dp,
                if (traceVisible || hasTrace) palette.primary.copy(alpha = 0.50f) else LoftTokens.Hairline,
            ),
            modifier = Modifier.size(30.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = "i",
                    color = if (traceVisible) palette.secondary else LoftTokens.Text2,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun FocusTracePopover(
    state: FocusModeUiState,
    palette: FocusPalette,
    modifier: Modifier = Modifier,
) {
    val traceSummary = state.traceLabel.ifBlank {
        if (state.modelName.isNotBlank()) "${state.modelName} · gereed" else "tier0/1 · lokaal gereed"
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = LoftTokens.CardElevated,
        border = BorderStroke(1.dp, palette.primary.copy(alpha = 0.40f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "WAAROM DIT?",
                style = MaterialTheme.typography.labelSmall,
                color = palette.secondary,
            )
            Text(
                text = traceSummary,
                color = LoftTokens.Text,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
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
        color = LoftTokens.SurfaceTop.copy(alpha = 0.88f),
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
            animation = tween(durationMillis = 12_000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "drift_a",
    )
    val driftB by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 16_000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "drift_b",
    )

    Box(
        modifier = modifier.background(
            Brush.verticalGradient(listOf(palette.baseTop, palette.baseBottom)),
        ),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .blur(58.dp),
        ) {
            val w = size.width
            val h = size.height
            val baseRadius = min(w, h) * (0.44f + energy * 0.14f)

            val centerA = Offset(
                x = w * (0.26f + 0.34f * driftA),
                y = h * (0.24f + 0.14f * driftB),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        palette.primary.copy(alpha = 0.24f + energy * 0.18f),
                        palette.deepAura.copy(alpha = 0.12f),
                        Color.Transparent,
                    ),
                    center = centerA,
                    radius = baseRadius,
                ),
                radius = baseRadius,
                center = centerA,
            )

            val centerB = Offset(
                x = w * (0.76f - 0.32f * driftB),
                y = h * (0.74f - 0.20f * driftA),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        palette.secondary.copy(alpha = 0.14f + energy * 0.12f),
                        palette.deepAura.copy(alpha = 0.08f),
                        Color.Transparent,
                    ),
                    center = centerB,
                    radius = baseRadius * 0.9f,
                ),
                radius = baseRadius * 0.9f,
                center = centerB,
            )
        }

        // Crisp matte vignette preserving Braun contrast
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color(0x550C0B0A),
                        0.48f to Color(0x1E0C0B0A),
                        1f to Color(0x88090807),
                    ),
                ),
        )
    }
}

/**
 * UX4 Ambient Edge Aura + V6 Kinetic Halo Screen Edge around the rounded display perimeter.
 */
@Composable
private fun FocusAmbientEdgeAura(
    palette: FocusPalette,
    energy: Float,
    prominent: Boolean,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val auraAlpha by animateFloatAsState(
        targetValue = when {
            prominent -> 0.55f + energy * 0.42f
            active -> 0.22f + energy * 0.24f
            else -> 0.08f
        },
        animationSpec = tween(durationMillis = 360),
        label = "edge_aura_alpha",
    )

    val transition = rememberInfiniteTransition(label = "edge_aura_breathe")
    val pulse by transition.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2_400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "edge_pulse",
    )

    Canvas(modifier = modifier) {
        val corner = 34.dp.toPx()
        val outerWidth = (if (prominent) 14f else 6f).dp.toPx() * pulse
        val midWidth = (if (prominent) 6f else 2.5f).dp.toPx() * pulse
        val hairlineWidth = (if (prominent) 2f else 1f).dp.toPx()

        drawRoundRect(
            brush = Brush.sweepGradient(
                colors = listOf(
                    palette.primary.copy(alpha = auraAlpha * 0.40f),
                    palette.secondary.copy(alpha = auraAlpha * 0.52f),
                    palette.primary.copy(alpha = auraAlpha * 0.40f),
                    palette.deepAura.copy(alpha = auraAlpha * 0.30f),
                    palette.primary.copy(alpha = auraAlpha * 0.40f),
                ),
            ),
            topLeft = Offset(outerWidth / 2f, outerWidth / 2f),
            size = Size(size.width - outerWidth, size.height - outerWidth),
            cornerRadius = CornerRadius(corner, corner),
            style = Stroke(width = outerWidth),
        )

        drawRoundRect(
            color = palette.primary.copy(alpha = auraAlpha * 0.55f),
            topLeft = Offset(midWidth / 2f, midWidth / 2f),
            size = Size(size.width - midWidth, size.height - midWidth),
            cornerRadius = CornerRadius(corner, corner),
            style = Stroke(width = midWidth),
        )

        drawRoundRect(
            color = palette.secondary.copy(alpha = auraAlpha * 0.72f),
            topLeft = Offset(hairlineWidth, hairlineWidth),
            size = Size(size.width - hairlineWidth * 2f, size.height - hairlineWidth * 2f),
            cornerRadius = CornerRadius(corner, corner),
            style = Stroke(width = hairlineWidth),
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
                durationMillis = if (speaker == FocusSpeaker.THINKING) 2_100 else 3_400,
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
            // V5: Braun / Teenage Engineering 15x9 Dot-Matrix LED Grid
            FocusVisualizerMode.DOT_MATRIX -> {
                val cols = 15
                val rows = 9
                val centerRow = rows / 2
                val centerCol = cols / 2

                val gridW = min(size.width * 0.88f, size.height * 1.55f)
                val gridH = gridW * (rows.toFloat() / cols.toFloat())
                val cellW = gridW / cols
                val cellH = gridH / rows
                val dotSize = min(cellW, cellH) * 0.64f
                val dotRadius = dotSize * 0.28f
                val originX = cx - gridW / 2f + (cellW - dotSize) / 2f
                val originY = cy - gridH / 2f + (cellH - dotSize) / 2f

                for (c in 0 until cols) {
                    val colNorm = abs(c - centerCol).toFloat() / centerCol.toFloat()
                    val colEnvelope = (1f - colNorm * colNorm * 0.72f).coerceIn(0.22f, 1f)
                    val wave1 = 0.5f + 0.5f * sin(phase * 1.7f + c * 0.52f)
                    val wave2 = 0.5f + 0.5f * cos(phase * 2.3f - c * 0.84f)
                    val colEnergy = colEnvelope * (0.20f + 0.80f * energy * (0.62f * wave1 + 0.38f * wave2))
                    val litHalfSpan = (colEnergy * (centerRow + 0.6f)).roundToInt().coerceIn(0, centerRow)

                    for (r in 0 until rows) {
                        val rowDist = abs(r - centerRow)
                        val left = originX + c * cellW
                        val top = originY + r * cellH
                        val isLit = rowDist <= litHalfSpan

                        if (!isLit) {
                            drawRoundRect(
                                color = palette.ledOff,
                                topLeft = Offset(left, top),
                                size = Size(dotSize, dotSize),
                                cornerRadius = CornerRadius(dotRadius, dotRadius),
                            )
                        } else {
                            val peakRatio = if (litHalfSpan == 0) 0f else rowDist.toFloat() / litHalfSpan.toFloat()
                            val ledColor = when {
                                rowDist == litHalfSpan && litHalfSpan >= 3 -> LoftTokens.Text
                                peakRatio > 0.65f -> palette.secondary
                                rowDist == 0 -> palette.primary
                                else -> palette.primary.copy(alpha = 0.90f)
                            }
                            // Subtle LED glow halo
                            drawCircle(
                                color = palette.primary.copy(alpha = 0.16f + energy * 0.14f),
                                radius = dotSize * 0.95f,
                                center = Offset(left + dotSize / 2f, top + dotSize / 2f),
                            )
                            drawRoundRect(
                                color = ledColor,
                                topLeft = Offset(left, top),
                                size = Size(dotSize, dotSize),
                                cornerRadius = CornerRadius(dotRadius, dotRadius),
                            )
                        }
                    }
                }
            }

            // V6: Kinetic Halo Instrument Reticle (paired with full-screen Kinetic Halo Edge Aura)
            FocusVisualizerMode.KINETIC_HALO -> {
                val outerR = minDim * (0.36f + energy * 0.08f)
                val innerR = minDim * (0.14f + energy * 0.06f)

                // Precision Braun radial dial ticks (24 ticks around perimeter)
                val tickCount = 24
                for (i in 0 until tickCount) {
                    val angle = (i.toFloat() / tickCount) * 2f * PI.toFloat() + phase * 0.18f
                    val isCardinal = i % 6 == 0
                    val tickLen = if (isCardinal) 12.dp.toPx() else 6.dp.toPx()
                    val rStart = outerR - tickLen
                    val rEnd = outerR
                    val tickAlpha = if (isCardinal) 0.85f else (0.28f + energy * 0.40f)
                    drawLine(
                        color = if (isCardinal) palette.secondary.copy(alpha = tickAlpha) else palette.primary.copy(alpha = tickAlpha),
                        start = Offset(cx + rStart * cos(angle), cy + rStart * sin(angle)),
                        end = Offset(cx + rEnd * cos(angle), cy + rEnd * sin(angle)),
                        strokeWidth = (if (isCardinal) 2.5f else 1.5f).dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }

                // Concentric breathing halo ring
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            palette.primary.copy(alpha = 0.30f + energy * 0.28f),
                            palette.deepAura.copy(alpha = 0.10f),
                            Color.Transparent,
                        ),
                        center = Offset(cx, cy),
                        radius = outerR,
                    ),
                    radius = outerR,
                    center = Offset(cx, cy),
                )
                drawCircle(
                    color = palette.primary.copy(alpha = 0.65f + energy * 0.30f),
                    radius = innerR * 1.45f,
                    center = Offset(cx, cy),
                    style = Stroke(width = 2.dp.toPx()),
                )
                drawCircle(
                    color = palette.primary,
                    radius = innerR * 0.55f,
                    center = Offset(cx, cy),
                )
                drawCircle(
                    color = LoftTokens.Text,
                    radius = innerR * 0.22f,
                    center = Offset(cx, cy),
                )
            }

            FocusVisualizerMode.GLOW_ORB -> {
                val outerR = minDim * (0.38f + energy * 0.14f)
                val coreR = minDim * (0.19f + energy * 0.09f)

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

                drawCircle(
                    color = palette.secondary.copy(alpha = 0.16f + energy * 0.32f),
                    radius = outerR * (0.76f + 0.12f * sin(phase)),
                    center = Offset(cx, cy),
                    style = Stroke(width = 2.dp.toPx()),
                )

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
                            LoftTokens.Text.copy(alpha = 0.92f),
                            palette.secondary.copy(alpha = 0.88f),
                            palette.primary.copy(alpha = 0.82f),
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
                    val normDist = abs(i - half).toFloat() / half.toFloat()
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

                val coreR = minR * (0.86f + energy * 0.30f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            LoftTokens.Text.copy(alpha = 0.92f),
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
                        val taper = 0.5f * (1f - cos(2f * PI.toFloat() * t))
                        val y = cy + sin(t * freq * 2f * PI.toFloat() + phase + phaseShift) *
                            maxAmp * ampScale * taper
                        if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                    }
                    return p
                }

                drawPath(
                    path = buildWave(freq = 1.6f, phaseShift = 1.8f, ampScale = 0.72f),
                    color = palette.deepAura.copy(alpha = 0.55f),
                    style = Stroke(width = 10.dp.toPx(), cap = StrokeCap.Round),
                )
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
                drawPath(
                    path = buildWave(freq = 2.8f, phaseShift = -0.6f, ampScale = 0.58f),
                    color = LoftTokens.Text.copy(alpha = 0.70f + energy * 0.26f),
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

    val fontSize = if (isLandscape) 38.sp else 30.sp
    val lineHeight = if (isLandscape) 46.sp else 38.sp
    val textAlign = if (isLandscape) TextAlign.Start else TextAlign.Center

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isLandscape) Alignment.Start else Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (state.userSubtitle.isNotBlank()) {
            Text(
                text = state.userSubtitle,
                color = LoftTokens.Text3,
                fontSize = if (isLandscape) 15.sp else 14.sp,
                fontFamily = FontFamily.Monospace,
                textAlign = textAlign,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        when (state.textStyle) {
            // TX4: Subtitles + Industrial Monospace Intent Chips (DEFAULT!)
            FocusTextStyle.SUBTITLES_CHIPS -> {
                val displayChips = remember(state.intentChips, state.speaker, state.modelName) {
                    when {
                        state.intentChips.isNotEmpty() -> state.intentChips
                        state.speaker == FocusSpeaker.IDLE -> listOf("SPRAAK", "HANDS-FREE", "BRAUN LED")
                        state.modelName.isNotBlank() -> listOf(state.speaker.label.uppercase(), state.modelName)
                        else -> listOf(state.speaker.label.uppercase())
                    }
                }

                AnimatedContent(
                    targetState = state.liveText,
                    transitionSpec = {
                        (fadeIn(tween(260)) + slideInVertically(tween(260)) { it / 8 })
                            .togetherWith(fadeOut(tween(180)) + slideOutVertically(tween(180)) { -it / 8 })
                    },
                    label = "focus_subtitles_text",
                ) { text ->
                    Text(
                        text = text,
                        color = LoftTokens.Text,
                        fontSize = fontSize,
                        lineHeight = lineHeight,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.6).sp,
                        textAlign = textAlign,
                        maxLines = if (isLandscape) 4 else 5,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // Highlighted industrial monospace intent chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = if (isLandscape) {
                        Arrangement.spacedBy(8.dp, Alignment.Start)
                    } else {
                        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                    },
                ) {
                    displayChips.forEachIndexed { idx, chip ->
                        val primaryChip = idx == 0
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (primaryChip) palette.primary.copy(alpha = 0.18f) else LoftTokens.Card,
                            border = BorderStroke(
                                1.dp,
                                if (primaryChip) palette.primary.copy(alpha = 0.65f) else LoftTokens.Hairline,
                            ),
                        ) {
                            Text(
                                text = chip.uppercase(),
                                color = if (primaryChip) palette.secondary else LoftTokens.Text2,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.5.sp,
                                letterSpacing = 0.9.sp,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }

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
                        fontSize = if (isLandscape) 42.sp else 32.sp,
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
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .width(34.dp)
                            .height(64.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(palette.baseBottom.copy(alpha = 0.94f), Color.Transparent),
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
                                    listOf(Color.Transparent, palette.baseBottom.copy(alpha = 0.94f)),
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
                            fontSize = if (isLandscape) 42.sp else 34.sp,
                            lineHeight = if (isLandscape) 52.sp else 42.sp,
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
    val appPalette = LocalLoftPalette.current
    val drawerSurface = if (appPalette.theme.isLight) Color(0xFF1A1817) else appPalette.cardElevated
    val drawerWell = if (appPalette.theme.isLight) Color(0xFF121110) else appPalette.well
    val drawerInk = Color(0xFFF4F1EC)
    val drawerInkMuted = Color(0xFFB8B1A6)
    val drawerHairline = Color(0x22F4F1EC)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 520.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { /* absorb clicks inside drawer */ },
        shape = RoundedCornerShape(22.dp),
        color = drawerSurface,
        border = BorderStroke(1.dp, palette.primary.copy(alpha = 0.45f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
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
                        color = drawerInkMuted,
                    )
                    Text(
                        text = "Live aanpassen",
                        style = MaterialTheme.typography.titleMedium,
                        color = drawerInk,
                    )
                }
                TextButton(onClick = onDismiss) {
                    Text("Gereed", color = palette.secondary, fontWeight = FontWeight.SemiBold)
                }
            }

            HorizontalDivider(color = drawerHairline)

            // 5 Themes in 2 clean unclipped rows (3 + 2)
            StyleGroupLabel("ACHTERGROND (5)")
            StyleChoiceGrid(
                rows = listOf(
                    listOf(
                        FocusBackdropTheme.BRAUN_ORANGE to "Braun",
                        FocusBackdropTheme.EMERALD_GLASS to "Emerald",
                        FocusBackdropTheme.AURORA to "Aurora",
                    ),
                    listOf(
                        FocusBackdropTheme.MIDNIGHT to "Midnight",
                        FocusBackdropTheme.AMBER_PULSE to "Amber",
                    ),
                ),
                selected = state.theme,
                accentColor = palette.primary,
                cellBg = drawerWell,
                cellInk = drawerInk,
                cellInkMuted = drawerInkMuted,
                cellHairline = drawerHairline,
                onSelect = { onUpdateStyle(it, state.visualizer, state.textStyle, state.idleSec) },
            )

            // 6 Visualizers in 2 clean unclipped rows (3 + 3)
            StyleGroupLabel("EFFECT (6)")
            StyleChoiceGrid(
                rows = listOf(
                    listOf(
                        FocusVisualizerMode.DOT_MATRIX to "LED Grid",
                        FocusVisualizerMode.KINETIC_HALO to "Randgloed",
                        FocusVisualizerMode.GLOW_ORB to "Gloed",
                    ),
                    listOf(
                        FocusVisualizerMode.EQUALIZER to "Bars",
                        FocusVisualizerMode.RIPPLE_RING to "Ring",
                        FocusVisualizerMode.HORIZON to "Golf",
                    ),
                ),
                selected = state.visualizer,
                accentColor = palette.primary,
                cellBg = drawerWell,
                cellInk = drawerInk,
                cellInkMuted = drawerInkMuted,
                cellHairline = drawerHairline,
                onSelect = { onUpdateStyle(state.theme, it, state.textStyle, state.idleSec) },
            )

            // 4 Text styles in 2 clean unclipped rows (2 + 2)
            StyleGroupLabel("TEKST (4)")
            StyleChoiceGrid(
                rows = listOf(
                    listOf(
                        FocusTextStyle.SUBTITLES_CHIPS to "Ondertitel",
                        FocusTextStyle.KARAOKE to "Woord",
                    ),
                    listOf(
                        FocusTextStyle.TICKER to "Ticker",
                        FocusTextStyle.CINEMA to "Cinema",
                    ),
                ),
                selected = state.textStyle,
                accentColor = palette.primary,
                cellBg = drawerWell,
                cellInk = drawerInk,
                cellInkMuted = drawerInkMuted,
                cellHairline = drawerHairline,
                onSelect = { onUpdateStyle(state.theme, state.visualizer, it, state.idleSec) },
            )

            StyleGroupLabel("AUTO-FOCUS NA INACTIVITEIT")
            StyleChoiceGrid(
                rows = listOf(
                    FocusModeUiState.ALLOWED_IDLE_SECONDS.map { sec ->
                        sec to FocusModeBridge.formatIdleSecLabel(sec)
                    },
                ),
                selected = state.idleSec,
                accentColor = palette.primary,
                cellBg = drawerWell,
                cellInk = drawerInk,
                cellInkMuted = drawerInkMuted,
                cellHairline = drawerHairline,
                onSelect = { onUpdateStyle(state.theme, state.visualizer, state.textStyle, it) },
            )
        }
    }
}

@Composable
private fun <T> StyleChoiceGrid(
    rows: List<List<Pair<T, String>>>,
    selected: T,
    accentColor: Color,
    cellBg: Color,
    cellInk: Color,
    cellInkMuted: Color,
    cellHairline: Color,
    onSelect: (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        rows.forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rowItems.forEach { (value, label) ->
                    val isSelected = value == selected
                    Surface(
                        onClick = { onSelect(value) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSelected) accentColor.copy(alpha = 0.24f) else cellBg,
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) accentColor else cellHairline,
                        ),
                        modifier = Modifier.weight(1f),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 9.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isSelected) cellInk else cellInkMuted,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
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
