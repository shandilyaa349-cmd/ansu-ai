package com.ansu.ai.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import com.ansu.ai.core.model.AssistantState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Animated AI companion character rendered as an obsidian holographic pod with
 * rotating plasma halo, subtle floating sparkles, audio-reactive equalizer bars,
 * and expressive blinking eyes that reflect every [AssistantState].
 */
class FloatingOrbView(context: Context) : View(context) {

    private val dp: Float = context.resources.displayMetrics.density

    private var currentState: AssistantState = AssistantState.IDLE
    private var targetLevel: Float = 0f
    private var smoothedLevel: Float = 0f
    private var isPausedState: Boolean = false
    private var animRunning: Boolean = false
    private var lastFrameMs: Long = 0L
    private var phaseRad: Float = 0f
    private var blinkTimerSec: Float = 0f
    private var nextBlinkIntervalSec: Float = 3.2f

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val visorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val eyeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val arcRect = RectF()
    private val podRect = RectF()
    private val visorRect = RectF()
    private val eyeRect = RectF()
    private val sparkPath = Path()

    private var cachedHaloShader: RadialGradient? = null
    private var cachedHaloBucket: Int = -1
    private var cachedHaloCx: Float = Float.NaN
    private var cachedHaloCy: Float = Float.NaN
    private var cachedHaloPrimary: Int = 0
    private var cachedHaloSecondary: Int = 0
    private var cachedHaloAlpha1: Int = -1
    private val haloColors = IntArray(3)

    private var cachedBodyShader: RadialGradient? = null
    private var cachedBodyCx: Float = Float.NaN
    private var cachedBodyCy: Float = Float.NaN
    private var cachedBodyR: Float = Float.NaN

    private val frameTick = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow || windowVisibility != VISIBLE) {
                animRunning = false
                return
            }
            val now = SystemClock.uptimeMillis()
            val dtSec = if (lastFrameMs == 0L) 0.016f else ((now - lastFrameMs).coerceIn(1L, 64L) / 1000f)
            lastFrameMs = now

            val effective = effectiveState()
            val speed = when (effective) {
                AssistantState.PAUSED -> 0.45f
                AssistantState.THINKING -> 3.4f
                AssistantState.ACTING -> 2.7f
                AssistantState.LISTENING -> 2.0f
                AssistantState.SPEAKING -> 1.9f
                AssistantState.AWAITING_APPROVAL -> 2.4f
                AssistantState.SUCCESS -> 1.15f
                AssistantState.ERROR -> 1.3f
                AssistantState.IDLE -> 0.95f
            }
            phaseRad = (phaseRad + dtSec * speed) % (200f * PI.toFloat())

            // Natural blinking timer
            blinkTimerSec += dtSec
            if (blinkTimerSec > nextBlinkIntervalSec + BLINK_DURATION_SEC) {
                blinkTimerSec = 0f
                nextBlinkIntervalSec = 2.6f + (abs(sin(phaseRad * 1.7f)) * 2.2f)
            }

            val lerp = if (targetLevel > smoothedLevel) 0.42f else 0.16f
            smoothedLevel += (targetLevel - smoothedLevel) * lerp

            invalidate()
            postOnAnimation(this)
        }
    }

    fun setAssistantState(state: AssistantState) {
        if (currentState != state) {
            currentState = state
            invalidate()
        }
    }

    fun setVoiceLevel(level: Float) {
        targetLevel = level.coerceIn(0f, 1f)
    }

    fun setPaused(paused: Boolean) {
        if (isPausedState != paused) {
            isPausedState = paused
            invalidate()
        }
    }

    private fun effectiveState(): AssistantState =
        if (isPausedState) AssistantState.PAUSED else currentState

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startLoop()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopLoop()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && isAttachedToWindow) {
            startLoop()
        } else {
            stopLoop()
        }
    }

    private fun startLoop() {
        if (animRunning) return
        animRunning = true
        lastFrameMs = 0L
        postOnAnimation(frameTick)
    }

    private fun stopLoop() {
        animRunning = false
        removeCallbacks(frameTick)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val effective = effectiveState()
        val maxR = min(width, height) / 2f
        if (maxR <= 2f) return

        val cx = width / 2f
        // Gentle breathing vertical bob when alive
        val bobAmp = when (effective) {
            AssistantState.IDLE -> 1.8f * dp
            AssistantState.LISTENING, AssistantState.SPEAKING -> 1.2f * dp
            AssistantState.PAUSED -> 0.5f * dp
            else -> 1.4f * dp
        }
        val cy = height / 2f + sin(phaseRad * 1.45f) * bobAmp

        val primaryColor = palettePrimary(effective)
        val secondaryColor = paletteSecondary(effective)
        val dimFactor = if (effective == AssistantState.PAUSED) 0.62f else 1f
        val pulseAmp = when (effective) {
            AssistantState.LISTENING, AssistantState.SPEAKING -> smoothedLevel
            AssistantState.AWAITING_APPROVAL -> 0.45f + 0.35f * abs(sin(phaseRad * 1.5f))
            AssistantState.ERROR -> 0.28f + 0.2f * abs(sin(phaseRad * 2.2f))
            AssistantState.ACTING -> 0.32f + 0.18f * abs(sin(phaseRad * 1.9f))
            else -> 0.14f + 0.08f * sin(phaseRad * 1.2f)
        }

        val podR = maxR * 0.59f

        // 1. Soft radial plasma halo behind the companion pod (cached shader — zero per-frame allocation)
        val haloR = maxR * (0.87f + 0.12f * pulseAmp)
        val haloAlpha1 = (112 * dimFactor).toInt()
        val haloAlpha2 = (52 * dimFactor).toInt()
        val haloBucket = (haloR / 2f).toInt()
        if (cachedHaloShader == null ||
            cachedHaloBucket != haloBucket ||
            cachedHaloCx != cx ||
            cachedHaloCy != cy ||
            cachedHaloPrimary != primaryColor ||
            cachedHaloSecondary != secondaryColor ||
            cachedHaloAlpha1 != haloAlpha1
        ) {
            cachedHaloBucket = haloBucket
            cachedHaloCx = cx
            cachedHaloCy = cy
            cachedHaloPrimary = primaryColor
            cachedHaloSecondary = secondaryColor
            cachedHaloAlpha1 = haloAlpha1
            haloColors[0] = withAlpha(primaryColor, haloAlpha1)
            haloColors[1] = withAlpha(secondaryColor, haloAlpha2)
            haloColors[2] = Color.TRANSPARENT
            cachedHaloShader = RadialGradient(
                cx,
                cy,
                haloR.coerceAtLeast(1f),
                haloColors,
                HALO_STOPS,
                Shader.TileMode.CLAMP
            )
        }
        haloPaint.shader = cachedHaloShader
        canvas.drawCircle(cx, cy, haloR, haloPaint)

        // 2. Rotating dual orbital halo rings
        val outerArcR = maxR * (0.74f + 0.06f * pulseAmp)
        arcRect.set(cx - outerArcR, cy - outerArcR, cx + outerArcR, cy + outerArcR)
        val deg = Math.toDegrees(phaseRad.toDouble()).toFloat()
        val sweep1 = when (effective) {
            AssistantState.THINKING -> 105f
            AssistantState.ACTING -> 185f
            AssistantState.AWAITING_APPROVAL -> 360f
            AssistantState.PAUSED -> 70f
            else -> 130f
        }
        arcPaint.strokeWidth = 2.4f * dp
        arcPaint.color = withAlpha(primaryColor, (220 * dimFactor).toInt())
        canvas.drawArc(arcRect, deg, sweep1, false, arcPaint)

        val innerArcR = maxR * 0.67f
        arcRect.set(cx - innerArcR, cy - innerArcR, cx + innerArcR, cy + innerArcR)
        arcPaint.strokeWidth = 1.7f * dp
        arcPaint.color = withAlpha(secondaryColor, (175 * dimFactor).toInt())
        canvas.drawArc(arcRect, -deg * 1.3f + 85f, 95f, false, arcPaint)

        // 3. Subtle floating sparkles & orbiting neural dots
        drawFloatingSparkles(canvas, cx, cy, maxR, effective, primaryColor, secondaryColor)

        // 4. Audio-reactive equalizer "ears" flanking the pod while listening/speaking
        if (effective == AssistantState.LISTENING || effective == AssistantState.SPEAKING) {
            drawSideEqualizerEars(canvas, cx, cy, podR, primaryColor, secondaryColor)
        }

        // 5. Sleek obsidian holographic rounded pod body (cached shader)
        val podHalfW = podR * 1.04f
        val podHalfH = podR * 0.96f
        val podCorner = podR * 0.72f
        podRect.set(cx - podHalfW, cy - podHalfH, cx + podHalfW, cy + podHalfH)

        if (cachedBodyShader == null || cachedBodyCx != cx || cachedBodyCy != cy || cachedBodyR != podR) {
            cachedBodyCx = cx
            cachedBodyCy = cy
            cachedBodyR = podR
            cachedBodyShader = RadialGradient(
                cx - podR * 0.30f,
                cy - podR * 0.36f,
                (podR * 1.55f).coerceAtLeast(1f),
                BODY_COLORS,
                BODY_STOPS,
                Shader.TileMode.CLAMP
            )
        }
        bodyPaint.shader = cachedBodyShader
        canvas.drawRoundRect(podRect, podCorner, podCorner, bodyPaint)

        // Glowing rim border
        rimPaint.color = withAlpha(primaryColor, (175 * dimFactor).toInt())
        rimPaint.strokeWidth = 1.5f * dp
        canvas.drawRoundRect(podRect, podCorner, podCorner, rimPaint)

        // Inner dark glass visor face
        val visorW = podHalfW * 0.78f
        val visorH = podHalfH * 0.54f
        val visorCy = cy + podHalfH * 0.02f
        visorRect.set(cx - visorW, visorCy - visorH, cx + visorW, visorCy + visorH)
        visorPaint.color = Color.argb(235, 5, 9, 18)
        canvas.drawRoundRect(visorRect, visorH * 0.72f, visorH * 0.72f, visorPaint)

        // Subtle visor top specular sheen
        rimPaint.color = withAlpha(Color.WHITE, (46 * dimFactor).toInt())
        rimPaint.strokeWidth = 1.0f * dp
        canvas.drawRoundRect(visorRect, visorH * 0.72f, visorH * 0.72f, rimPaint)

        // 6. Expressive eyes & mouth/glyph inside visor
        val eyeOffsetX = visorW * 0.42f
        val eyeCenterY = visorCy - visorH * 0.06f
        val eyeR = visorH * 0.30f
        val blinkOpen = computeBlinkOpenness()

        when (effective) {
            AssistantState.IDLE -> {
                drawRoundedEyes(canvas, cx, eyeCenterY, eyeOffsetX, eyeR, eyeR * blinkOpen, primaryColor, 0f)
                drawSubtleSmile(canvas, cx, visorCy + visorH * 0.44f, visorW * 0.24f, withAlpha(primaryColor, 145))
            }
            AssistantState.LISTENING -> {
                val wideScale = 1.16f + smoothedLevel * 0.22f
                drawRoundedEyes(
                    canvas,
                    cx,
                    eyeCenterY,
                    eyeOffsetX,
                    eyeR * 1.08f,
                    eyeR * wideScale * blinkOpen.coerceAtLeast(0.7f),
                    primaryColor,
                    0f
                )
                drawAudioMouthBar(canvas, cx, visorCy + visorH * 0.46f, visorW * 0.48f, primaryColor, secondaryColor)
            }
            AssistantState.THINKING -> {
                val scanX = sin(phaseRad * 1.35f) * visorW * 0.16f
                drawRoundedEyes(
                    canvas,
                    cx + scanX,
                    eyeCenterY - visorH * 0.06f,
                    eyeOffsetX * 0.96f,
                    eyeR * 0.98f,
                    eyeR * 0.88f,
                    primaryColor,
                    0f
                )
                drawThinkingDots(canvas, cx, visorCy + visorH * 0.46f, visorW * 0.36f, primaryColor, secondaryColor)
            }
            AssistantState.SPEAKING -> {
                drawSmilingEyeArcs(canvas, cx, eyeCenterY + eyeR * 0.2f, eyeOffsetX, eyeR * 1.05f, primaryColor)
                drawAudioMouthBar(canvas, cx, visorCy + visorH * 0.44f, visorW * 0.52f, primaryColor, secondaryColor)
            }
            AssistantState.ACTING -> {
                drawDeterminedEyes(canvas, cx, eyeCenterY, eyeOffsetX, eyeR, primaryColor)
                drawPulseDot(canvas, cx, visorCy + visorH * 0.46f, primaryColor)
            }
            AssistantState.PAUSED -> {
                drawRestingEyes(canvas, cx, eyeCenterY, eyeOffsetX, eyeR * 0.95f, primaryColor)
                drawPauseGlyph(canvas, cx, visorCy + visorH * 0.40f, visorH * 0.30f, Color.parseColor("#94A3B8"))
            }
            AssistantState.AWAITING_APPROVAL -> {
                drawRoundedEyes(canvas, cx, eyeCenterY - eyeR * 0.1f, eyeOffsetX, eyeR * 1.06f, eyeR * 1.12f, primaryColor, 0f)
                drawBadgeExclamation(canvas, cx + podHalfW * 0.68f, cy - podHalfH * 0.68f, 7.2f * dp, primaryColor)
            }
            AssistantState.SUCCESS -> {
                drawSmilingEyeArcs(canvas, cx, eyeCenterY + eyeR * 0.16f, eyeOffsetX, eyeR * 1.04f, primaryColor)
                drawSubtleSmile(canvas, cx, visorCy + visorH * 0.45f, visorW * 0.30f, primaryColor)
            }
            AssistantState.ERROR -> {
                drawErrorEyes(canvas, cx, eyeCenterY, eyeOffsetX, eyeR * 0.92f, primaryColor)
                drawSubtleFrown(canvas, cx, visorCy + visorH * 0.48f, visorW * 0.22f, primaryColor)
            }
        }
    }

    private fun computeBlinkOpenness(): Float {
        if (blinkTimerSec < nextBlinkIntervalSec) return 1f
        val progress = ((blinkTimerSec - nextBlinkIntervalSec) / BLINK_DURATION_SEC).coerceIn(0f, 1f)
        // Smooth close then reopen
        val closed = sin(progress * PI.toFloat())
        return (1f - closed * 0.92f).coerceIn(0.08f, 1f)
    }

    private fun drawRoundedEyes(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        offsetX: Float,
        rx: Float,
        ry: Float,
        color: Int,
        tiltDeg: Float
    ) {
        val safeRy = ry.coerceAtLeast(1.2f * dp)
        eyePaint.color = withAlpha(color, 250)
        for (side in intArrayOf(-1, 1)) {
            val ex = cx + side * offsetX
            canvas.save()
            if (tiltDeg != 0f) canvas.rotate(tiltDeg * side, ex, cy)
            eyeRect.set(ex - rx, cy - safeRy, ex + rx, cy + safeRy)
            canvas.drawRoundRect(eyeRect, rx, rx, eyePaint)
            // Tiny catchlight sparkle when eye is open
            if (safeRy > rx * 0.55f) {
                sparkPaint.color = withAlpha(Color.WHITE, 215)
                canvas.drawCircle(ex - rx * 0.26f, cy - safeRy * 0.28f, (rx * 0.24f).coerceAtLeast(0.8f), sparkPaint)
            }
            canvas.restore()
        }
    }

    private fun drawSmilingEyeArcs(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        offsetX: Float,
        r: Float,
        color: Int
    ) {
        eyeStrokePaint.color = withAlpha(color, 250)
        eyeStrokePaint.strokeWidth = 2.4f * dp
        for (side in intArrayOf(-1, 1)) {
            val ex = cx + side * offsetX
            eyeRect.set(ex - r, cy - r, ex + r, cy + r)
            canvas.drawArc(eyeRect, 200f, 140f, false, eyeStrokePaint)
        }
    }

    private fun drawDeterminedEyes(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        offsetX: Float,
        r: Float,
        color: Int
    ) {
        drawRoundedEyes(canvas, cx, cy, offsetX, r * 1.05f, r * 0.72f, color, 16f)
    }

    private fun drawRestingEyes(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        offsetX: Float,
        r: Float,
        color: Int
    ) {
        eyeStrokePaint.color = withAlpha(color, 185)
        eyeStrokePaint.strokeWidth = 2.1f * dp
        for (side in intArrayOf(-1, 1)) {
            val ex = cx + side * offsetX
            eyeRect.set(ex - r, cy - r * 0.65f, ex + r, cy + r * 0.55f)
            canvas.drawArc(eyeRect, 20f, 140f, false, eyeStrokePaint)
        }
    }

    private fun drawErrorEyes(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        offsetX: Float,
        r: Float,
        color: Int
    ) {
        eyeStrokePaint.color = withAlpha(color, 245)
        eyeStrokePaint.strokeWidth = 2.2f * dp
        val d = r * 0.78f
        for (side in intArrayOf(-1, 1)) {
            val ex = cx + side * offsetX
            canvas.drawLine(ex - d, cy - d, ex + d, cy + d, eyeStrokePaint)
            canvas.drawLine(ex + d, cy - d, ex - d, cy + d, eyeStrokePaint)
        }
    }

    private fun drawSubtleSmile(canvas: Canvas, cx: Float, cy: Float, halfW: Float, color: Int) {
        eyeStrokePaint.color = color
        eyeStrokePaint.strokeWidth = 1.6f * dp
        eyeRect.set(cx - halfW, cy - halfW * 0.9f, cx + halfW, cy + halfW * 0.45f)
        canvas.drawArc(eyeRect, 25f, 130f, false, eyeStrokePaint)
    }

    private fun drawSubtleFrown(canvas: Canvas, cx: Float, cy: Float, halfW: Float, color: Int) {
        eyeStrokePaint.color = withAlpha(color, 195)
        eyeStrokePaint.strokeWidth = 1.6f * dp
        eyeRect.set(cx - halfW, cy - halfW * 0.1f, cx + halfW, cy + halfW * 1.1f)
        canvas.drawArc(eyeRect, 205f, 130f, false, eyeStrokePaint)
    }

    private fun drawAudioMouthBar(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        widthPx: Float,
        primary: Int,
        secondary: Int
    ) {
        val barCount = 5
        val spacing = widthPx / (barCount - 1)
        val startX = cx - widthPx / 2f
        val level = smoothedLevel.coerceIn(0.14f, 1f)
        barPaint.strokeWidth = 2.0f * dp
        for (i in 0 until barCount) {
            val x = startX + i * spacing
            val centerWeight = 1f - abs(i - 2) * 0.22f
            val wave = 0.5f + 0.5f * abs(sin(phaseRad * 3.5f + i * 0.95f))
            val halfH = (1.2f * dp) + (4.2f * dp) * level * centerWeight * wave
            barPaint.color = if (i % 2 == 0) primary else secondary
            canvas.drawLine(x, cy - halfH, x, cy + halfH, barPaint)
        }
    }

    private fun drawSideEqualizerEars(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        podR: Float,
        primary: Int,
        secondary: Int
    ) {
        val level = smoothedLevel.coerceIn(0.15f, 1f)
        barPaint.strokeWidth = 2.4f * dp
        for (side in intArrayOf(-1, 1)) {
            val innerX = cx + side * (podR * 1.16f)
            val outerX = cx + side * (podR * 1.30f)
            val h1 = podR * (0.20f + 0.34f * level * (0.6f + 0.4f * abs(sin(phaseRad * 3.2f))))
            val h2 = podR * (0.14f + 0.24f * level * (0.6f + 0.4f * abs(sin(phaseRad * 3.8f + 1.1f))))
            barPaint.color = withAlpha(primary, 235)
            canvas.drawLine(innerX, cy - h1, innerX, cy + h1, barPaint)
            barPaint.color = withAlpha(secondary, 195)
            canvas.drawLine(outerX, cy - h2, outerX, cy + h2, barPaint)
        }
    }

    private fun drawThinkingDots(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        span: Float,
        primary: Int,
        secondary: Int
    ) {
        for (i in 0 until 3) {
            val dx = (i - 1) * (span / 2f)
            val pulse = 0.55f + 0.45f * abs(sin(phaseRad * 2.1f - i * 0.85f))
            sparkPaint.color = withAlpha(if (i == 1) secondary else primary, (160 + 95 * pulse).toInt())
            canvas.drawCircle(cx + dx, cy, (1.4f + 1.1f * pulse) * dp, sparkPaint)
        }
    }

    private fun drawPulseDot(canvas: Canvas, cx: Float, cy: Float, color: Int) {
        val pulse = 0.6f + 0.4f * abs(sin(phaseRad * 2.6f))
        sparkPaint.color = withAlpha(color, (170 + 85 * pulse).toInt())
        canvas.drawCircle(cx, cy, (1.8f + 1.2f * pulse) * dp, sparkPaint)
    }

    private fun drawPauseGlyph(canvas: Canvas, cx: Float, cy: Float, halfH: Float, color: Int) {
        barPaint.color = withAlpha(color, 235)
        barPaint.strokeWidth = 2.2f * dp
        val gap = 2.5f * dp
        canvas.drawLine(cx - gap, cy - halfH * 0.65f, cx - gap, cy + halfH * 0.65f, barPaint)
        canvas.drawLine(cx + gap, cy - halfH * 0.65f, cx + gap, cy + halfH * 0.65f, barPaint)
    }

    private fun drawBadgeExclamation(canvas: Canvas, bx: Float, by: Float, r: Float, accent: Int) {
        sparkPaint.color = accent
        canvas.drawCircle(bx, by, r, sparkPaint)
        rimPaint.color = Color.WHITE
        rimPaint.strokeWidth = 1.2f * dp
        canvas.drawCircle(bx, by, r, rimPaint)
        barPaint.color = Color.rgb(15, 23, 42)
        barPaint.strokeWidth = 2.0f * dp
        canvas.drawLine(bx, by - r * 0.45f, bx, by + r * 0.1f, barPaint)
        sparkPaint.color = Color.rgb(15, 23, 42)
        canvas.drawCircle(bx, by + r * 0.42f, 1.1f * dp, sparkPaint)
    }

    private fun drawFloatingSparkles(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        maxR: Float,
        effective: AssistantState,
        primary: Int,
        secondary: Int
    ) {
        val orbitR = maxR * 0.80f
        if (effective == AssistantState.THINKING || effective == AssistantState.ACTING) {
            for (i in 0 until 3) {
                val angle = phaseRad * 1.3f + i * (2f * PI.toFloat() / 3f)
                val sx = cx + orbitR * cos(angle)
                val sy = cy + orbitR * sin(angle)
                sparkPaint.color = if (i == 0) Color.WHITE else withAlpha(if (i == 1) primary else secondary, 225)
                canvas.drawCircle(sx, sy, (2.1f - i * 0.35f) * dp, sparkPaint)
            }
        } else if (effective != AssistantState.PAUSED) {
            // One gentle drifting 4-point star sparkle near top-right halo
            val angle = -0.8f + sin(phaseRad * 0.8f) * 0.25f
            val sx = cx + orbitR * cos(angle)
            val sy = cy + orbitR * sin(angle)
            val starR = (2.6f + 0.9f * abs(sin(phaseRad * 1.4f))) * dp
            val waist = starR * 0.32f
            sparkPath.reset()
            sparkPath.moveTo(sx, sy - starR)
            sparkPath.lineTo(sx + waist, sy - waist)
            sparkPath.lineTo(sx + starR, sy)
            sparkPath.lineTo(sx + waist, sy + waist)
            sparkPath.lineTo(sx, sy + starR)
            sparkPath.lineTo(sx - waist, sy + waist)
            sparkPath.lineTo(sx - starR, sy)
            sparkPath.lineTo(sx - waist, sy - waist)
            sparkPath.close()
            sparkPaint.color = withAlpha(Color.WHITE, 210)
            canvas.drawPath(sparkPath, sparkPaint)
        }
    }

    private fun palettePrimary(state: AssistantState): Int = when (state) {
        AssistantState.IDLE -> Color.parseColor("#22D3EE")
        AssistantState.LISTENING -> Color.parseColor("#00E5FF")
        AssistantState.THINKING -> Color.parseColor("#A78BFA")
        AssistantState.SPEAKING -> Color.parseColor("#10B981")
        AssistantState.ACTING -> Color.parseColor("#38BDF8")
        AssistantState.PAUSED -> Color.parseColor("#64748B")
        AssistantState.AWAITING_APPROVAL -> Color.parseColor("#F59E0B")
        AssistantState.SUCCESS -> Color.parseColor("#10B981")
        AssistantState.ERROR -> Color.parseColor("#F43F5E")
    }

    private fun paletteSecondary(state: AssistantState): Int = when (state) {
        AssistantState.IDLE -> Color.parseColor("#8B5CF6")
        AssistantState.LISTENING -> Color.parseColor("#38BDF8")
        AssistantState.THINKING -> Color.parseColor("#22D3EE")
        AssistantState.SPEAKING -> Color.parseColor("#22D3EE")
        AssistantState.ACTING -> Color.parseColor("#8B5CF6")
        AssistantState.PAUSED -> Color.parseColor("#22D3EE")
        AssistantState.AWAITING_APPROVAL -> Color.parseColor("#FBBF24")
        AssistantState.SUCCESS -> Color.parseColor("#34D399")
        AssistantState.ERROR -> Color.parseColor("#FB7185")
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(
            alpha.coerceIn(0, 255),
            Color.red(color),
            Color.green(color),
            Color.blue(color)
        )
    }

    companion object {
        private const val BLINK_DURATION_SEC = 0.16f
        private val HALO_STOPS = floatArrayOf(0.42f, 0.78f, 1f)
        private val BODY_COLORS = intArrayOf(
            Color.rgb(32, 46, 78),
            Color.rgb(15, 23, 42),
            Color.rgb(6, 10, 20)
        )
        private val BODY_STOPS = floatArrayOf(0f, 0.56f, 1f)
    }
}
