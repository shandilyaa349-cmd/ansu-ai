package com.ansu.ai.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ansu.ai.core.model.AssistantState
import com.ansu.ai.ui.theme.AnsuColors
import kotlin.math.cos
import kotlin.math.sin

/**
 * Interactive 60fps Jetpack Compose Canvas AI Assistant Orb.
 * Reacts smoothly to [AssistantState] and live audio [voiceLevel] (`0f..1f`).
 */
@Composable
fun AssistantOrb(
    state: AssistantState,
    voiceLevel: Float,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 128.dp
) {
    var pressed by remember { mutableStateOf(false) }
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.91f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 500f),
        label = "orbPressScale"
    )
    val smoothLevel by animateFloatAsState(
        targetValue = voiceLevel.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 80),
        label = "orbVoiceLevel"
    )

    val transition = rememberInfiniteTransition(label = "orbTransition")
    val spinFast by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbSpinFast"
    )
    val spinSlow by transition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 6800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbSpinSlow"
    )
    val breathe by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbBreathe"
    )
    val wavePhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 2.0).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbWavePhase"
    )

    val primaryColor = when (state) {
        AssistantState.IDLE -> AnsuColors.ElectricCyan
        AssistantState.LISTENING -> AnsuColors.ElectricCyan
        AssistantState.THINKING -> AnsuColors.NeuralViolet
        AssistantState.ACTING -> Color(0xFF38BDF8)
        AssistantState.SPEAKING -> AnsuColors.SignalMint
        AssistantState.AWAITING_APPROVAL -> AnsuColors.SignalAmber
        AssistantState.ERROR -> AnsuColors.SignalRose
    }

    val secondaryColor = when (state) {
        AssistantState.IDLE -> AnsuColors.NeuralViolet
        AssistantState.LISTENING -> AnsuColors.SignalMint
        AssistantState.THINKING -> AnsuColors.ElectricCyan
        AssistantState.ACTING -> AnsuColors.NeuralViolet
        AssistantState.SPEAKING -> AnsuColors.ElectricCyan
        AssistantState.AWAITING_APPROVAL -> Color(0xFFFBBF24)
        AssistantState.ERROR -> Color(0xFFF97316)
    }

    val description = when (state) {
        AssistantState.IDLE -> "Assistant orb idle. Tap to talk."
        AssistantState.LISTENING -> "Assistant listening. Tap to stop."
        AssistantState.THINKING -> "Assistant thinking. Tap to interrupt."
        AssistantState.ACTING -> "Assistant acting on device. Tap to interrupt."
        AssistantState.SPEAKING -> "Assistant speaking. Tap to interrupt."
        AssistantState.AWAITING_APPROVAL -> "Approval required for next action."
        AssistantState.ERROR -> "Assistant error. Tap to retry with voice."
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .semantics {
                contentDescription = description
                role = Role.Button
            }
            .pointerInput(onTap) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = { onTap() }
                )
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val minDim = this.size.minDimension
            val baseRadius = minDim * 0.30f
            val levelBoost = if (state == AssistantState.LISTENING || state == AssistantState.SPEAKING) {
                smoothLevel * minDim * 0.08f
            } else {
                0f
            }
            val breatheBoost = breathe * minDim * 0.025f
            val coreRadius = baseRadius + levelBoost + breatheBoost

            // Outer ambient halo glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        primaryColor.copy(alpha = 0.34f + breathe * 0.14f + smoothLevel * 0.2f),
                        secondaryColor.copy(alpha = 0.14f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = minDim * 0.50f
                ),
                radius = minDim * 0.50f,
                center = center
            )

            // Pulsing warning ring when awaiting approval
            if (state == AssistantState.AWAITING_APPROVAL) {
                val ringRadius = minDim * (0.37f + breathe * 0.09f)
                drawCircle(
                    color = AnsuColors.SignalAmber.copy(alpha = 0.65f - breathe * 0.4f),
                    radius = ringRadius,
                    center = center,
                    style = Stroke(width = minDim * 0.022f)
                )
            }

            // Rotating plasma gradient arcs
            val outerArcRadius = minDim * 0.40f
            val arcStroke = (minDim * 0.026f).coerceAtLeast(2.2f)
            val arcTopLeft = Offset(center.x - outerArcRadius, center.y - outerArcRadius)
            val arcSize = Size(outerArcRadius * 2f, outerArcRadius * 2f)

            rotate(degrees = if (state == AssistantState.THINKING || state == AssistantState.ACTING) spinFast else spinSlow * 0.7f, pivot = center) {
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            Color.Transparent,
                            primaryColor.copy(alpha = 0.92f),
                            secondaryColor.copy(alpha = 0.85f),
                            Color.Transparent
                        ),
                        center = center
                    ),
                    startAngle = 0f,
                    sweepAngle = 210f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = arcStroke, cap = StrokeCap.Round)
                )
            }

            val innerArcRadius = minDim * 0.355f
            val innerTopLeft = Offset(center.x - innerArcRadius, center.y - innerArcRadius)
            val innerSize = Size(innerArcRadius * 2f, innerArcRadius * 2f)
            rotate(degrees = -spinFast * if (state == AssistantState.THINKING || state == AssistantState.ACTING) 1.35f else 0.45f, pivot = center) {
                drawArc(
                    color = secondaryColor.copy(alpha = 0.7f),
                    startAngle = 20f,
                    sweepAngle = 115f,
                    useCenter = false,
                    topLeft = innerTopLeft,
                    size = innerSize,
                    style = Stroke(width = arcStroke * 0.7f, cap = StrokeCap.Round)
                )
                drawArc(
                    color = primaryColor.copy(alpha = 0.5f),
                    startAngle = 210f,
                    sweepAngle = 80f,
                    useCenter = false,
                    topLeft = innerTopLeft,
                    size = innerSize,
                    style = Stroke(width = arcStroke * 0.55f, cap = StrokeCap.Round)
                )
            }

            // Obsidian deep core sphere
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        AnsuColors.ObsidianElevated,
                        AnsuColors.ObsidianBg,
                        Color(0xFF04060A)
                    ),
                    center = Offset(center.x - coreRadius * 0.25f, center.y - coreRadius * 0.25f),
                    radius = coreRadius * 1.35f
                ),
                radius = coreRadius,
                center = center
            )

            // Subtle glass rim stroke around core
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(
                        primaryColor.copy(alpha = 0.9f),
                        secondaryColor.copy(alpha = 0.45f),
                        primaryColor.copy(alpha = 0.2f)
                    ),
                    start = Offset(center.x - coreRadius, center.y - coreRadius),
                    end = Offset(center.x + coreRadius, center.y + coreRadius)
                ),
                radius = coreRadius,
                center = center,
                style = Stroke(width = (minDim * 0.015f).coerceAtLeast(1.5f))
            )

            // Inner glowing energy nucleus / state glyph
            when (state) {
                AssistantState.LISTENING, AssistantState.SPEAKING -> {
                    val barCount = 5
                    val barWidth = (coreRadius * 0.14f).coerceAtLeast(3f)
                    val gap = barWidth * 0.9f
                    val totalWidth = barCount * barWidth + (barCount - 1) * gap
                    val startX = center.x - totalWidth / 2f
                    val maxBarHeight = coreRadius * 1.05f
                    for (i in 0 until barCount) {
                        val wave = (sin(wavePhase + i * 0.85f) + 1f) * 0.5f
                        val energy = (0.35f + smoothLevel * 0.65f)
                        val centerWeight = 1f - kotlin.math.abs(i - 2) * 0.2f
                        val h = (coreRadius * 0.22f + maxBarHeight * wave * energy * centerWeight)
                            .coerceIn(coreRadius * 0.18f, maxBarHeight)
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(primaryColor, secondaryColor),
                                startY = center.y - h / 2f,
                                endY = center.y + h / 2f
                            ),
                            topLeft = Offset(startX + i * (barWidth + gap), center.y - h / 2f),
                            size = Size(barWidth, h),
                            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                        )
                    }
                }
                AssistantState.THINKING, AssistantState.ACTING -> {
                    // Orbiting neural dots
                    val orbitR = coreRadius * 0.52f
                    for (i in 0 until 3) {
                        val angleRad = Math.toRadians((spinFast + i * 120f).toDouble())
                        val dotX = center.x + (cos(angleRad) * orbitR).toFloat()
                        val dotY = center.y + (sin(angleRad) * orbitR).toFloat()
                        drawCircle(
                            color = if (i == 0) primaryColor else secondaryColor.copy(alpha = 0.85f),
                            radius = coreRadius * (0.14f - i * 0.015f),
                            center = Offset(dotX, dotY)
                        )
                    }
                }
                AssistantState.AWAITING_APPROVAL -> {
                    // Exclamation glyph in amber
                    val barW = coreRadius * 0.16f
                    drawRoundRect(
                        color = AnsuColors.SignalAmber,
                        topLeft = Offset(center.x - barW / 2f, center.y - coreRadius * 0.46f),
                        size = Size(barW, coreRadius * 0.58f),
                        cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                    )
                    drawCircle(
                        color = AnsuColors.SignalAmber,
                        radius = barW * 0.55f,
                        center = Offset(center.x, center.y + coreRadius * 0.34f)
                    )
                }
                AssistantState.ERROR -> {
                    // Minimal cross glyph
                    val s = coreRadius * 0.30f
                    val strokeW = (coreRadius * 0.13f).coerceAtLeast(3f)
                    drawLine(
                        color = AnsuColors.SignalRose,
                        start = Offset(center.x - s, center.y - s),
                        end = Offset(center.x + s, center.y + s),
                        strokeWidth = strokeW,
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = AnsuColors.SignalRose,
                        start = Offset(center.x + s, center.y - s),
                        end = Offset(center.x - s, center.y + s),
                        strokeWidth = strokeW,
                        cap = StrokeCap.Round
                    )
                }
                AssistantState.IDLE -> {
                    // Breathing neural diamond nucleus
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.9f),
                                primaryColor.copy(alpha = 0.82f),
                                secondaryColor.copy(alpha = 0.25f),
                                Color.Transparent
                            ),
                            center = center,
                            radius = coreRadius * (0.62f + breathe * 0.10f)
                        ),
                        radius = coreRadius * (0.62f + breathe * 0.10f),
                        center = center
                    )
                }
            }
        }
    }
}
