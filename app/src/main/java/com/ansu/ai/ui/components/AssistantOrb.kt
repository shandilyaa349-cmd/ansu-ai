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
import androidx.compose.ui.graphics.Path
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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Expressive 60fps Jetpack Compose Canvas AI companion character orb.
 * Features blinking glowing eyes, rotating plasma halo, orbiting neural dots,
 * audio-reactive equalizer bars, and distinct personality for every [AssistantState].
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
        targetValue = if (pressed) 0.90f else 1f,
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
            animation = tween(durationMillis = 7000, easing = LinearEasing),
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
            animation = tween(durationMillis = 850, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbWavePhase"
    )
    val blinkCycle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbBlinkCycle"
    )
    val glance by transition.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbGlance"
    )

    val blinkFactor = when {
        blinkCycle > 0.94f -> 0.14f
        blinkCycle > 0.90f -> 0.14f + (0.94f - blinkCycle) / 0.04f * 0.86f
        blinkCycle > 0.86f -> 1f - (blinkCycle - 0.86f) / 0.04f * 0.86f
        else -> 1f
    }

    val primaryColor = when (state) {
        AssistantState.IDLE -> AnsuColors.ElectricCyan
        AssistantState.LISTENING -> AnsuColors.ElectricCyan
        AssistantState.THINKING -> AnsuColors.NeuralViolet
        AssistantState.ACTING -> Color(0xFF38BDF8)
        AssistantState.SPEAKING -> AnsuColors.SignalMint
        AssistantState.PAUSED -> Color(0xFF64748B)
        AssistantState.AWAITING_APPROVAL -> AnsuColors.SignalAmber
        AssistantState.SUCCESS -> AnsuColors.SignalMint
        AssistantState.ERROR -> AnsuColors.SignalRose
    }

    val secondaryColor = when (state) {
        AssistantState.IDLE -> AnsuColors.NeuralViolet
        AssistantState.LISTENING -> AnsuColors.SignalMint
        AssistantState.THINKING -> AnsuColors.ElectricCyan
        AssistantState.ACTING -> AnsuColors.NeuralViolet
        AssistantState.SPEAKING -> AnsuColors.ElectricCyan
        AssistantState.PAUSED -> Color(0xFF67E8F9)
        AssistantState.AWAITING_APPROVAL -> Color(0xFFFBBF24)
        AssistantState.SUCCESS -> AnsuColors.ElectricCyan
        AssistantState.ERROR -> Color(0xFFF97316)
    }

    val description = when (state) {
        AssistantState.IDLE -> "Assistant character idle. Tap to talk."
        AssistantState.LISTENING -> "Assistant listening. Tap to stop."
        AssistantState.THINKING -> "Assistant thinking. Tap to interrupt."
        AssistantState.ACTING -> "Assistant acting on device. Tap to interrupt."
        AssistantState.SPEAKING -> "Assistant speaking. Tap to interrupt."
        AssistantState.PAUSED -> "Assistant paused. Tap to resume or talk."
        AssistantState.AWAITING_APPROVAL -> "Approval required for next action."
        AssistantState.SUCCESS -> "Task completed successfully."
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
            val minDim = this.size.minDimension
            val bobOffset = if (state == AssistantState.PAUSED) 0f else (breathe - 0.5f) * minDim * 0.03f
            val center = Offset(this.size.width / 2f, this.size.height / 2f + bobOffset)
            val baseRadius = minDim * 0.305f
            val levelBoost = if (state == AssistantState.LISTENING || state == AssistantState.SPEAKING) {
                smoothLevel * minDim * 0.055f
            } else {
                0f
            }
            val coreRadius = baseRadius + levelBoost + breathe * minDim * 0.015f

            // Ambient radial halo
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        primaryColor.copy(alpha = (if (state == AssistantState.PAUSED) 0.18f else 0.34f) + breathe * 0.12f + smoothLevel * 0.2f),
                        secondaryColor.copy(alpha = 0.12f),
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
            val outerArcRadius = minDim * 0.405f
            val arcStroke = (minDim * 0.024f).coerceAtLeast(2f)
            val arcTopLeft = Offset(center.x - outerArcRadius, center.y - outerArcRadius)
            val arcSize = Size(outerArcRadius * 2f, outerArcRadius * 2f)

            val arcSpeed = when (state) {
                AssistantState.THINKING, AssistantState.ACTING -> spinFast
                AssistantState.PAUSED -> 20f
                else -> spinSlow * 0.7f
            }
            rotate(degrees = arcSpeed, pivot = center) {
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            Color.Transparent,
                            primaryColor.copy(alpha = if (state == AssistantState.PAUSED) 0.45f else 0.9f),
                            secondaryColor.copy(alpha = if (state == AssistantState.PAUSED) 0.35f else 0.85f),
                            Color.Transparent
                        ),
                        center = center
                    ),
                    startAngle = 0f,
                    sweepAngle = if (state == AssistantState.PAUSED) 140f else 210f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = arcStroke, cap = StrokeCap.Round)
                )
            }

            // Audio-reactive side equalizer bars for LISTENING / SPEAKING
            if (state == AssistantState.LISTENING || state == AssistantState.SPEAKING) {
                val barW = (minDim * 0.024f).coerceAtLeast(2.2f)
                for (side in listOf(-1f, 1f)) {
                    for (i in 0 until 2) {
                        val wave = (sin(wavePhase + i * 1.4f + side) + 1f) * 0.5f
                        val h = minDim * (0.06f + (0.08f + smoothLevel * 0.14f) * wave * (1f - i * 0.2f))
                        val x = center.x + side * (coreRadius + minDim * (0.065f + i * 0.038f)) - barW / 2f
                        drawRoundRect(
                            color = if (i == 0) primaryColor else secondaryColor.copy(alpha = 0.85f),
                            topLeft = Offset(x, center.y - h / 2f),
                            size = Size(barW, h),
                            cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                        )
                    }
                }
            }

            // Orbiting neural dots during THINKING / ACTING
            if (state == AssistantState.THINKING || state == AssistantState.ACTING) {
                val orbitR = minDim * 0.405f
                for (i in 0 until 3) {
                    val angleRad = Math.toRadians((spinFast + i * 120f).toDouble())
                    drawCircle(
                        color = if (i == 0) primaryColor else secondaryColor,
                        radius = (minDim * 0.028f).coerceAtLeast(2.5f),
                        center = Offset(
                            center.x + (cos(angleRad) * orbitR).toFloat(),
                            center.y + (sin(angleRad) * orbitR).toFloat()
                        )
                    )
                }
            }

            // Obsidian holographic pod body
            val bodySize = Size(coreRadius * 2.08f, coreRadius * 1.88f)
            val bodyTopLeft = Offset(center.x - bodySize.width / 2f, center.y - bodySize.height / 2f)
            val bodyCorner = CornerRadius(bodySize.height * 0.48f, bodySize.height * 0.48f)
            drawRoundRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF1D283E),
                        AnsuColors.ObsidianBg,
                        Color(0xFF04060A)
                    ),
                    center = Offset(center.x - coreRadius * 0.28f, center.y - coreRadius * 0.35f),
                    radius = coreRadius * 1.55f
                ),
                topLeft = bodyTopLeft,
                size = bodySize,
                cornerRadius = bodyCorner
            )
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(
                        primaryColor.copy(alpha = 0.92f),
                        secondaryColor.copy(alpha = 0.55f),
                        primaryColor.copy(alpha = 0.25f)
                    ),
                    start = bodyTopLeft,
                    end = Offset(bodyTopLeft.x + bodySize.width, bodyTopLeft.y + bodySize.height)
                ),
                topLeft = bodyTopLeft,
                size = bodySize,
                cornerRadius = bodyCorner,
                style = Stroke(width = (minDim * 0.017f).coerceAtLeast(1.6f))
            )

            // Face visor glass plate
            val visorW = bodySize.width * 0.78f
            val visorH = bodySize.height * 0.62f
            val visorTL = Offset(center.x - visorW / 2f, center.y - visorH / 2f + bodySize.height * 0.03f)
            drawRoundRect(
                color = Color(0xFF070C15),
                topLeft = visorTL,
                size = Size(visorW, visorH),
                cornerRadius = CornerRadius(visorH * 0.45f, visorH * 0.45f)
            )

            // Expressive animated eyes & mouth/glyph
            val eyeSpacing = visorW * 0.24f
            val eyeY = center.y - visorH * 0.04f
            val eyeColor = if (state == AssistantState.PAUSED) Color(0xFF67E8F9) else primaryColor
            val gazeX = if (state == AssistantState.THINKING) glance * visorW * 0.08f else 0f

            when (state) {
                AssistantState.SPEAKING -> {
                    // Smiling arc eyes + voice-reactive mouth bar
                    val eyeR = visorW * 0.11f
                    for (side in listOf(-1f, 1f)) {
                        val ex = center.x + side * eyeSpacing
                        drawArc(
                            color = eyeColor,
                            startAngle = 200f,
                            sweepAngle = 140f,
                            useCenter = false,
                            topLeft = Offset(ex - eyeR, eyeY - eyeR * 0.45f),
                            size = Size(eyeR * 2f, eyeR * 1.45f),
                            style = Stroke(width = (minDim * 0.026f).coerceAtLeast(2.2f), cap = StrokeCap.Round)
                        )
                    }
                    val mouthW = visorW * (0.28f + smoothLevel * 0.18f)
                    val mouthH = (visorH * (0.09f + smoothLevel * 0.22f)).coerceAtLeast(3f)
                    drawRoundRect(
                        brush = Brush.horizontalGradient(listOf(primaryColor, secondaryColor)),
                        topLeft = Offset(center.x - mouthW / 2f, center.y + visorH * 0.19f - mouthH / 2f),
                        size = Size(mouthW, mouthH),
                        cornerRadius = CornerRadius(mouthH / 2f, mouthH / 2f)
                    )
                }

                AssistantState.PAUSED -> {
                    // Half-closed calm resting eyes + subtle pause bars
                    val eyeW = visorW * 0.17f
                    val strokeW = (minDim * 0.024f).coerceAtLeast(2f)
                    for (side in listOf(-1f, 1f)) {
                        val ex = center.x + side * eyeSpacing
                        drawLine(
                            color = eyeColor.copy(alpha = 0.8f),
                            start = Offset(ex - eyeW / 2f, eyeY),
                            end = Offset(ex + eyeW / 2f, eyeY),
                            strokeWidth = strokeW,
                            cap = StrokeCap.Round
                        )
                    }
                    val barW = (minDim * 0.022f).coerceAtLeast(2f)
                    val barH = visorH * 0.22f
                    val gap = barW * 1.3f
                    drawRoundRect(
                        color = eyeColor.copy(alpha = 0.85f),
                        topLeft = Offset(center.x - gap / 2f - barW, center.y + visorH * 0.12f),
                        size = Size(barW, barH),
                        cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                    )
                    drawRoundRect(
                        color = eyeColor.copy(alpha = 0.85f),
                        topLeft = Offset(center.x + gap / 2f, center.y + visorH * 0.12f),
                        size = Size(barW, barH),
                        cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                    )
                }

                AssistantState.ERROR -> {
                    // Expressive X eyes
                    val s = visorW * 0.085f
                    val strokeW = (minDim * 0.024f).coerceAtLeast(2.1f)
                    for (side in listOf(-1f, 1f)) {
                        val ex = center.x + side * eyeSpacing
                        drawLine(
                            color = AnsuColors.SignalRose,
                            start = Offset(ex - s, eyeY - s),
                            end = Offset(ex + s, eyeY + s),
                            strokeWidth = strokeW,
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = AnsuColors.SignalRose,
                            start = Offset(ex + s, eyeY - s),
                            end = Offset(ex - s, eyeY + s),
                            strokeWidth = strokeW,
                            cap = StrokeCap.Round
                        )
                    }
                }

                AssistantState.ACTING -> {
                    // Determined focused angled eyes + action dot
                    val eyeW = visorW * 0.18f
                    val eyeH = visorH * 0.26f * blinkFactor.coerceAtLeast(0.5f)
                    for (side in listOf(-1f, 1f)) {
                        val ex = center.x + side * eyeSpacing
                        val slant = side * eyeH * 0.28f
                        val path = Path().apply {
                            moveTo(ex - eyeW / 2f, eyeY - eyeH / 2f - slant * 0.5f)
                            lineTo(ex + eyeW / 2f, eyeY - eyeH / 2f + slant * 0.5f)
                            lineTo(ex + eyeW / 2f, eyeY + eyeH / 2f)
                            lineTo(ex - eyeW / 2f, eyeY + eyeH / 2f)
                            close()
                        }
                        drawPath(path = path, color = eyeColor)
                    }
                    drawCircle(
                        color = secondaryColor,
                        radius = (minDim * 0.026f).coerceAtLeast(2f),
                        center = Offset(center.x, center.y + visorH * 0.22f)
                    )
                }

                else -> {
                    // IDLE, LISTENING, THINKING, AWAITING_APPROVAL: glowing pill eyes with blink & glance
                    val focusBoost = if (state == AssistantState.LISTENING) 1.16f else 1f
                    val eyeW = visorW * 0.155f * focusBoost
                    val eyeH = visorH * (if (state == AssistantState.LISTENING) 0.42f else 0.34f) * blinkFactor
                    for (side in listOf(-1f, 1f)) {
                        val ex = center.x + side * eyeSpacing + gazeX
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(Color.White.copy(alpha = 0.92f), eyeColor)
                            ),
                            topLeft = Offset(ex - eyeW / 2f, eyeY - eyeH / 2f),
                            size = Size(eyeW, eyeH.coerceAtLeast(2.5f)),
                            cornerRadius = CornerRadius(eyeW / 2f, eyeW / 2f)
                        )
                    }
                    if (state == AssistantState.AWAITING_APPROVAL) {
                        drawCircle(
                            color = AnsuColors.SignalAmber,
                            radius = (minDim * 0.028f).coerceAtLeast(2.2f),
                            center = Offset(center.x, center.y + visorH * 0.22f)
                        )
                    } else if (state == AssistantState.IDLE) {
                        // Subtle friendly smile arc
                        drawArc(
                            color = eyeColor.copy(alpha = 0.55f),
                            startAngle = 20f,
                            sweepAngle = 140f,
                            useCenter = false,
                            topLeft = Offset(center.x - visorW * 0.10f, center.y + visorH * 0.09f),
                            size = Size(visorW * 0.20f, visorH * 0.16f),
                            style = Stroke(width = (minDim * 0.015f).coerceAtLeast(1.5f), cap = StrokeCap.Round)
                        )
                    }
                }
            }

            // Tiny corner sparkles for IDLE / SPEAKING / LISTENING
            if (state == AssistantState.IDLE || state == AssistantState.LISTENING || state == AssistantState.SPEAKING) {
                val sparkAlpha = 0.35f + 0.5f * abs(sin(wavePhase * 0.7f))
                drawCircle(
                    color = primaryColor.copy(alpha = sparkAlpha),
                    radius = (minDim * 0.018f).coerceAtLeast(1.5f),
                    center = Offset(center.x - coreRadius * 0.95f, center.y - coreRadius * 0.72f)
                )
                drawCircle(
                    color = secondaryColor.copy(alpha = sparkAlpha * 0.85f),
                    radius = (minDim * 0.014f).coerceAtLeast(1.2f),
                    center = Offset(center.x + coreRadius * 1.0f, center.y - coreRadius * 0.58f)
                )
            }
        }
    }
}
