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
 * Custom animated Canvas orb representing Ansu AI's live assistant state.
 * Renders an obsidian core, glowing rotating cyan/violet arcs, and audio-reactive pulse bars.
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

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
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
    private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val arcRect = RectF()
    private val sparkPath = Path()
    private var cachedCoreRadius: Float = -1f

    private val frameTick = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow || windowVisibility != VISIBLE) {
                animRunning = false
                return
            }
            val now = SystemClock.uptimeMillis()
            val dtSec = if (lastFrameMs == 0L) 0.016f else ((now - lastFrameMs).coerceIn(1L, 64L) / 1000f)
            lastFrameMs = now

            val speed = when {
                isPausedState -> 0.35f
                currentState == AssistantState.THINKING -> 3.6f
                currentState == AssistantState.ACTING -> 2.8f
                currentState == AssistantState.LISTENING -> 1.8f
                currentState == AssistantState.SPEAKING -> 1.6f
                currentState == AssistantState.AWAITING_APPROVAL -> 2.2f
                currentState == AssistantState.ERROR -> 1.2f
                else -> 0.85f
            }
            phaseRad = (phaseRad + dtSec * speed) % (200f * PI.toFloat())

            val lerp = if (targetLevel > smoothedLevel) 0.38f else 0.16f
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
        val cx = width / 2f
        val cy = height / 2f
        val maxR = min(cx, cy)
        if (maxR <= 2f) return

        val primaryColor = palettePrimary()
        val secondaryColor = paletteSecondary()
        val dimFactor = if (isPausedState) 0.45f else 1f
        val pulseAmp = when (currentState) {
            AssistantState.LISTENING, AssistantState.SPEAKING -> smoothedLevel
            AssistantState.AWAITING_APPROVAL -> 0.45f + 0.35f * abs(sin(phaseRad * 1.4f))
            AssistantState.ERROR -> 0.25f + 0.2f * abs(sin(phaseRad * 2f))
            else -> 0.12f + 0.08f * sin(phaseRad * 1.2f)
        }

        val coreR = maxR * 0.60f

        // 1. Soft outer glowing halo
        val haloR = maxR * (0.86f + 0.14f * pulseAmp)
        haloPaint.shader = RadialGradient(
            cx,
            cy,
            haloR.coerceAtLeast(1f),
            intArrayOf(
                withAlpha(primaryColor, (105 * dimFactor).toInt()),
                withAlpha(secondaryColor, (48 * dimFactor).toInt()),
                Color.TRANSPARENT
            ),
            floatArrayOf(0.45f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, haloR, haloPaint)

        // 2. Obsidian orb body
        if (cachedCoreRadius != coreR) {
            cachedCoreRadius = coreR
            corePaint.shader = RadialGradient(
                cx - coreR * 0.28f,
                cy - coreR * 0.32f,
                coreR * 1.4f,
                intArrayOf(
                    Color.rgb(30, 41, 68),
                    Color.rgb(15, 23, 42),
                    Color.rgb(7, 11, 20)
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy, coreR, corePaint)

        // 3. Subtle static inner rim
        rimPaint.color = withAlpha(Color.WHITE, (42 * dimFactor).toInt())
        rimPaint.strokeWidth = 1.2f * dp
        canvas.drawCircle(cx, cy, coreR - 0.6f * dp, rimPaint)

        // 4. Rotating dual glowing orbital arcs
        val outerArcR = maxR * (0.72f + 0.07f * pulseAmp)
        arcRect.set(cx - outerArcR, cy - outerArcR, cx + outerArcR, cy + outerArcR)
        val deg1 = Math.toDegrees(phaseRad.toDouble()).toFloat()
        val sweep1 = when (currentState) {
            AssistantState.THINKING -> 115f
            AssistantState.ACTING -> 150f
            AssistantState.AWAITING_APPROVAL -> 360f
            else -> 125f
        }
        arcPaint.strokeWidth = 2.6f * dp
        arcPaint.color = withAlpha(primaryColor, (230 * dimFactor).toInt())
        canvas.drawArc(arcRect, deg1, sweep1, false, arcPaint)

        val innerArcR = maxR * 0.65f
        arcRect.set(cx - innerArcR, cy - innerArcR, cx + innerArcR, cy + innerArcR)
        arcPaint.strokeWidth = 2.0f * dp
        arcPaint.color = withAlpha(secondaryColor, (190 * dimFactor).toInt())
        canvas.drawArc(arcRect, -deg1 * 1.35f + 90f, 100f, false, arcPaint)

        // 5. Orbiting node dot for active states
        if (!isPausedState && (currentState == AssistantState.THINKING || currentState == AssistantState.ACTING)) {
            val dotAngle = phaseRad * 1.6f
            val dotX = cx + outerArcR * cos(dotAngle)
            val dotY = cy + outerArcR * sin(dotAngle)
            sparkPaint.color = Color.WHITE
            canvas.drawCircle(dotX, dotY, 2.8f * dp, sparkPaint)
        }

        // 6. Center glyph or audio-reactive equalizer pulse bars
        when {
            currentState == AssistantState.LISTENING || currentState == AssistantState.SPEAKING -> {
                drawPulseBars(canvas, cx, cy, coreR, primaryColor, secondaryColor, dimFactor)
            }
            currentState == AssistantState.AWAITING_APPROVAL -> {
                drawAlertGlyph(canvas, cx, cy, coreR, primaryColor)
            }
            currentState == AssistantState.ERROR -> {
                drawErrorGlyph(canvas, cx, cy, coreR, primaryColor)
            }
            else -> {
                drawCenterSpark(canvas, cx, cy, coreR, primaryColor, dimFactor)
            }
        }
    }

    private fun drawPulseBars(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        coreR: Float,
        primary: Int,
        secondary: Int,
        dimFactor: Float
    ) {
        val barCount = 5
        val spacing = coreR * 0.24f
        val baseHalfH = coreR * 0.14f
        val maxHalfH = coreR * 0.56f
        val level = smoothedLevel.coerceIn(0.08f, 1f)

        barPaint.strokeWidth = 2.9f * dp
        for (i in 0 until barCount) {
            val offset = i - (barCount - 1) / 2f
            val x = cx + offset * spacing
            val centerWeight = 1f - abs(offset) * 0.24f
            val wave = 0.55f + 0.45f * abs(sin(phaseRad * 3.1f + i * 0.9f))
            val halfH = baseHalfH + (maxHalfH - baseHalfH) * level * centerWeight * wave
            barPaint.color = withAlpha(
                if (i % 2 == 0) primary else secondary,
                (240 * dimFactor).toInt()
            )
            canvas.drawLine(x, cy - halfH, x, cy + halfH, barPaint)
        }
    }

    private fun drawCenterSpark(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        coreR: Float,
        primary: Int,
        dimFactor: Float
    ) {
        val scale = 0.9f + 0.12f * sin(phaseRad * 1.5f)
        val arm = coreR * 0.44f * scale
        val waist = arm * 0.28f

        sparkPath.reset()
        sparkPath.moveTo(cx, cy - arm)
        sparkPath.lineTo(cx + waist, cy - waist)
        sparkPath.lineTo(cx + arm, cy)
        sparkPath.lineTo(cx + waist, cy + waist)
        sparkPath.lineTo(cx, cy + arm)
        sparkPath.lineTo(cx - waist, cy + waist)
        sparkPath.lineTo(cx - arm, cy)
        sparkPath.lineTo(cx - waist, cy - waist)
        sparkPath.close()

        sparkPaint.color = withAlpha(Color.WHITE, (235 * dimFactor).toInt())
        canvas.drawPath(sparkPath, sparkPaint)

        sparkPaint.color = withAlpha(primary, (170 * dimFactor).toInt())
        canvas.drawCircle(cx, cy, coreR * 0.12f, sparkPaint)
    }

    private fun drawAlertGlyph(canvas: Canvas, cx: Float, cy: Float, coreR: Float, color: Int) {
        barPaint.strokeWidth = 3.2f * dp
        barPaint.color = color
        canvas.drawLine(cx, cy - coreR * 0.36f, cx, cy + coreR * 0.08f, barPaint)
        sparkPaint.color = color
        canvas.drawCircle(cx, cy + coreR * 0.28f, 2.4f * dp, sparkPaint)
    }

    private fun drawErrorGlyph(canvas: Canvas, cx: Float, cy: Float, coreR: Float, color: Int) {
        val d = coreR * 0.26f
        barPaint.strokeWidth = 3f * dp
        barPaint.color = color
        canvas.drawLine(cx - d, cy - d, cx + d, cy + d, barPaint)
        canvas.drawLine(cx + d, cy - d, cx - d, cy + d, barPaint)
    }

    private fun palettePrimary(): Int = when (currentState) {
        AssistantState.IDLE -> Color.parseColor("#22D3EE")
        AssistantState.LISTENING -> Color.parseColor("#06B6D4")
        AssistantState.THINKING -> Color.parseColor("#8B5CF6")
        AssistantState.SPEAKING -> Color.parseColor("#10B981")
        AssistantState.ACTING -> Color.parseColor("#38BDF8")
        AssistantState.AWAITING_APPROVAL -> Color.parseColor("#F59E0B")
        AssistantState.ERROR -> Color.parseColor("#F43F5E")
    }

    private fun paletteSecondary(): Int = when (currentState) {
        AssistantState.IDLE -> Color.parseColor("#8B5CF6")
        AssistantState.LISTENING -> Color.parseColor("#38BDF8")
        AssistantState.THINKING -> Color.parseColor("#22D3EE")
        AssistantState.SPEAKING -> Color.parseColor("#22D3EE")
        AssistantState.ACTING -> Color.parseColor("#8B5CF6")
        AssistantState.AWAITING_APPROVAL -> Color.parseColor("#FBBF24")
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
}
