package com.ansu.ai.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.ansu.ai.core.model.AnnotationKind
import com.ansu.ai.core.model.OverlayAnnotation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Draws non-interactive animated annotations (circles, rectangles, arrows, labels, tap ripples)
 * directly over other apps using [WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY].
 * Silently no-ops when overlay permission is not granted.
 */
class AnnotationOverlayManager(private val context: Context) {

    private val appContext: Context = context.applicationContext
    private val windowManager: WindowManager =
        appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _activeAnnotations = MutableStateFlow<List<OverlayAnnotation>>(emptyList())
    val activeAnnotations: StateFlow<List<OverlayAnnotation>> = _activeAnnotations.asStateFlow()

    private val entries = LinkedHashMap<String, ActiveEntry>()
    private var canvasView: AnnotationCanvasView? = null
    private var isAttached: Boolean = false

    private data class ActiveEntry(
        val annotation: OverlayAnnotation,
        val createdAtMs: Long,
        val expireAtMs: Long,
        val colorInt: Int
    )

    private val pruneRunnable = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            val iterator = entries.entries.iterator()
            var removed = false
            while (iterator.hasNext()) {
                val entry = iterator.next().value
                if (now >= entry.expireAtMs) {
                    iterator.remove()
                    removed = true
                }
            }
            if (removed) {
                publishActiveList()
            }
            if (entries.isEmpty()) {
                detachOverlay()
            } else {
                canvasView?.invalidate()
                scheduleNextPrune()
            }
        }
    }

    fun showAnnotation(annotation: OverlayAnnotation) {
        showAnnotations(listOf(annotation))
    }

    fun showAnnotations(annotations: List<OverlayAnnotation>) {
        if (annotations.isEmpty()) return
        mainHandler.post {
            if (!canDraw()) return@post
            val now = SystemClock.elapsedRealtime()
            for (item in annotations) {
                val duration = item.durationMs.coerceIn(300L, 30_000L)
                entries[item.id] = ActiveEntry(
                    annotation = item,
                    createdAtMs = now,
                    expireAtMs = now + duration,
                    colorInt = parseSafeColor(item.colorHex)
                )
            }
            publishActiveList()
            ensureAttached()
            canvasView?.restartAnimation()
            scheduleNextPrune()
        }
    }

    fun clearAnnotations() {
        mainHandler.post {
            mainHandler.removeCallbacks(pruneRunnable)
            entries.clear()
            publishActiveList()
            detachOverlay()
        }
    }

    fun release() {
        clearAnnotations()
    }

    private fun canDraw(): Boolean =
        runCatching { Settings.canDrawOverlays(appContext) }.getOrDefault(false)

    private fun publishActiveList() {
        val snapshot = entries.values.map { it.annotation }
        _activeAnnotations.value = snapshot
        OverlayBridge.setActiveAnnotations(snapshot)
    }

    private fun scheduleNextPrune() {
        mainHandler.removeCallbacks(pruneRunnable)
        val earliestExpiry = entries.values.minOfOrNull { it.expireAtMs } ?: return
        val delay = (earliestExpiry - SystemClock.elapsedRealtime()).coerceAtLeast(16L)
        mainHandler.postDelayed(pruneRunnable, delay)
    }

    private fun ensureAttached() {
        if (isAttached && canvasView != null) return
        if (!canDraw()) return

        val view = canvasView ?: AnnotationCanvasView(appContext).also { canvasView = it }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        runCatching {
            windowManager.addView(view, params)
            isAttached = true
        }.onFailure {
            isAttached = false
        }
    }

    private fun detachOverlay() {
        val view = canvasView ?: return
        if (!isAttached) return
        runCatching { windowManager.removeView(view) }
        isAttached = false
    }

    private fun parseSafeColor(hex: String): Int {
        return runCatching { Color.parseColor(hex) }.getOrDefault(DEFAULT_ACCENT)
    }

    private inner class AnnotationCanvasView(context: Context) : View(context) {

        private val dp: Float = context.resources.displayMetrics.density
        private val sp: Float = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            1f,
            context.resources.displayMetrics
        )

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 13f * sp
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }

        private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(228, 15, 23, 42)
            style = Paint.Style.FILL
        }

        private val tempRect = RectF()
        private val arrowPath = Path()
        private var animScheduled = false

        fun restartAnimation() {
            if (!animScheduled) {
                animScheduled = true
                postOnAnimation(frameTick)
            }
            invalidate()
        }

        private val frameTick = object : Runnable {
            override fun run() {
                if (entries.isEmpty() || !isAttachedToWindow) {
                    animScheduled = false
                    return
                }
                invalidate()
                postOnAnimation(this)
            }
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            animScheduled = false
            removeCallbacks(frameTick)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (entries.isEmpty()) return

            val now = SystemClock.elapsedRealtime()
            for (entry in entries.values) {
                val totalMs = max(300L, entry.expireAtMs - entry.createdAtMs).toFloat()
                val elapsedMs = (now - entry.createdAtMs).coerceAtLeast(0L).toFloat()
                val remainingMs = (entry.expireAtMs - now).coerceAtLeast(0L).toFloat()

                val enterProgress = (elapsedMs / 240f).coerceIn(0f, 1f)
                val easedEnter = 1f - (1f - enterProgress) * (1f - enterProgress)
                val exitFade = (remainingMs / 340f).coerceIn(0f, 1f)
                val alpha = (min(enterProgress, exitFade) * 255f).toInt().coerceIn(0, 255)
                if (alpha <= 1) continue

                val item = entry.annotation
                when (item.kind) {
                    AnnotationKind.CIRCLE -> drawCircleAnnotation(canvas, item, entry.colorInt, easedEnter, elapsedMs, alpha)
                    AnnotationKind.RECT -> drawRectAnnotation(canvas, item, entry.colorInt, easedEnter, alpha)
                    AnnotationKind.ARROW -> drawArrowAnnotation(canvas, item, entry.colorInt, easedEnter, alpha)
                    AnnotationKind.LABEL -> drawLabelPill(canvas, item.label, item.x, item.y, entry.colorInt, alpha)
                    AnnotationKind.RIPPLE -> drawRippleAnnotation(canvas, item, entry.colorInt, elapsedMs / totalMs, alpha)
                }
            }
        }

        private fun drawCircleAnnotation(
            canvas: Canvas,
            item: OverlayAnnotation,
            color: Int,
            enter: Float,
            elapsedMs: Float,
            alpha: Int
        ) {
            val baseRadius = when {
                item.width > 0f && item.height > 0f -> max(item.width, item.height) / 2f
                item.width > 0f -> item.width / 2f
                else -> 40f * dp
            }
            val breathe = 1f + 0.04f * sin(elapsedMs / 210f)
            val radius = baseRadius * (0.72f + 0.28f * enter) * breathe

            glowPaint.color = withAlpha(color, (alpha * 0.28f).toInt())
            glowPaint.strokeWidth = 10f * dp
            canvas.drawCircle(item.x, item.y, radius, glowPaint)

            fillPaint.color = withAlpha(color, (alpha * 0.12f).toInt())
            canvas.drawCircle(item.x, item.y, radius, fillPaint)

            strokePaint.color = withAlpha(color, alpha)
            strokePaint.strokeWidth = 3f * dp
            canvas.drawCircle(item.x, item.y, radius, strokePaint)

            if (item.label.isNotBlank()) {
                val labelY = if (item.y - radius - 26f * dp > 48f * dp) {
                    item.y - radius - 14f * dp
                } else {
                    item.y + radius + 24f * dp
                }
                drawLabelPill(canvas, item.label, item.x, labelY, color, alpha)
            }
        }

        private fun drawRectAnnotation(
            canvas: Canvas,
            item: OverlayAnnotation,
            color: Int,
            enter: Float,
            alpha: Int
        ) {
            val w = if (item.width > 0f) item.width else 140f * dp
            val h = if (item.height > 0f) item.height else 64f * dp
            val cx = item.x + w / 2f
            val cy = item.y + h / 2f
            val scale = 0.88f + 0.12f * enter
            val halfW = (w * scale) / 2f
            val halfH = (h * scale) / 2f
            tempRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)

            val corner = 12f * dp
            fillPaint.color = withAlpha(color, (alpha * 0.12f).toInt())
            canvas.drawRoundRect(tempRect, corner, corner, fillPaint)

            glowPaint.color = withAlpha(color, (alpha * 0.3f).toInt())
            glowPaint.strokeWidth = 8f * dp
            canvas.drawRoundRect(tempRect, corner, corner, glowPaint)

            strokePaint.color = withAlpha(color, alpha)
            strokePaint.strokeWidth = 2.6f * dp
            canvas.drawRoundRect(tempRect, corner, corner, strokePaint)

            // Crisp corner accent brackets for a clean HUD highlight.
            val bracket = min(16f * dp, min(halfW, halfH) * 0.55f)
            strokePaint.strokeWidth = 4f * dp
            strokePaint.color = withAlpha(Color.WHITE, (alpha * 0.9f).toInt())
            // Top-left
            canvas.drawLine(tempRect.left, tempRect.top + bracket, tempRect.left, tempRect.top, strokePaint)
            canvas.drawLine(tempRect.left, tempRect.top, tempRect.left + bracket, tempRect.top, strokePaint)
            // Top-right
            canvas.drawLine(tempRect.right - bracket, tempRect.top, tempRect.right, tempRect.top, strokePaint)
            canvas.drawLine(tempRect.right, tempRect.top, tempRect.right, tempRect.top + bracket, strokePaint)
            // Bottom-left
            canvas.drawLine(tempRect.left, tempRect.bottom - bracket, tempRect.left, tempRect.bottom, strokePaint)
            canvas.drawLine(tempRect.left, tempRect.bottom, tempRect.left + bracket, tempRect.bottom, strokePaint)
            // Bottom-right
            canvas.drawLine(tempRect.right - bracket, tempRect.bottom, tempRect.right, tempRect.bottom, strokePaint)
            canvas.drawLine(tempRect.right, tempRect.bottom - bracket, tempRect.right, tempRect.bottom, strokePaint)

            if (item.label.isNotBlank()) {
                val labelY = if (tempRect.top > 56f * dp) tempRect.top - 14f * dp else tempRect.bottom + 24f * dp
                drawLabelPill(canvas, item.label, cx, labelY, color, alpha)
            }
        }

        private fun drawArrowAnnotation(
            canvas: Canvas,
            item: OverlayAnnotation,
            color: Int,
            enter: Float,
            alpha: Int
        ) {
            val startX = item.x
            val startY = item.y
            val targetX = if (item.x2 != 0f || item.y2 != 0f) item.x2 else item.x + 80f * dp
            val targetY = if (item.x2 != 0f || item.y2 != 0f) item.y2 else item.y + 80f * dp

            val curX = startX + (targetX - startX) * enter
            val curY = startY + (targetY - startY) * enter

            glowPaint.color = withAlpha(color, (alpha * 0.34f).toInt())
            glowPaint.strokeWidth = 9f * dp
            canvas.drawLine(startX, startY, curX, curY, glowPaint)

            strokePaint.color = withAlpha(color, alpha)
            strokePaint.strokeWidth = 3.2f * dp
            canvas.drawLine(startX, startY, curX, curY, strokePaint)

            // Arrowhead at animated tip.
            val dx = targetX - startX
            val dy = targetY - startY
            if (dx * dx + dy * dy > 16f) {
                val angle = atan2(dy.toDouble(), dx.toDouble())
                val headLen = 15f * dp
                val wingAngle = Math.toRadians(28.0)

                val lx = (curX - headLen * cos(angle - wingAngle)).toFloat()
                val ly = (curY - headLen * sin(angle - wingAngle)).toFloat()
                val rx = (curX - headLen * cos(angle + wingAngle)).toFloat()
                val ry = (curY - headLen * sin(angle + wingAngle)).toFloat()

                arrowPath.reset()
                arrowPath.moveTo(curX, curY)
                arrowPath.lineTo(lx, ly)
                arrowPath.lineTo(rx, ry)
                arrowPath.close()

                fillPaint.color = withAlpha(color, alpha)
                canvas.drawPath(arrowPath, fillPaint)
            }

            // Origin dot.
            fillPaint.color = withAlpha(Color.WHITE, alpha)
            canvas.drawCircle(startX, startY, 4.5f * dp, fillPaint)

            if (item.label.isNotBlank()) {
                drawLabelPill(canvas, item.label, startX, startY - 18f * dp, color, alpha)
            }
        }

        private fun drawRippleAnnotation(
            canvas: Canvas,
            item: OverlayAnnotation,
            color: Int,
            progress: Float,
            alpha: Int
        ) {
            val clamped = progress.coerceIn(0f, 1f)
            val maxRadius = if (item.width > 0f) item.width else 56f * dp

            // Outer expanding ring.
            val r1 = maxRadius * (0.25f + 0.95f * clamped)
            val a1 = ((1f - clamped) * alpha).toInt().coerceIn(0, 255)
            strokePaint.color = withAlpha(color, a1)
            strokePaint.strokeWidth = (3.5f * (1f - clamped * 0.5f)) * dp
            canvas.drawCircle(item.x, item.y, r1, strokePaint)

            // Secondary trailing ring.
            val p2 = ((clamped - 0.18f) / 0.82f).coerceIn(0f, 1f)
            if (p2 > 0f) {
                val r2 = maxRadius * (0.2f + 0.72f * p2)
                val a2 = ((1f - p2) * alpha * 0.75f).toInt().coerceIn(0, 255)
                strokePaint.color = withAlpha(Color.WHITE, a2)
                strokePaint.strokeWidth = 2f * dp
                canvas.drawCircle(item.x, item.y, r2, strokePaint)
            }

            // Brief center tap dot.
            val dotAlpha = ((1f - clamped).coerceAtLeast(0f) * alpha).toInt()
            fillPaint.color = withAlpha(color, (dotAlpha * 0.65f).toInt())
            canvas.drawCircle(item.x, item.y, 10f * dp * (1f - clamped * 0.4f), fillPaint)

            if (item.label.isNotBlank()) {
                drawLabelPill(canvas, item.label, item.x, item.y - maxRadius * 0.7f - 18f * dp, color, alpha)
            }
        }

        private fun drawLabelPill(
            canvas: Canvas,
            text: String,
            anchorX: Float,
            anchorY: Float,
            accentColor: Int,
            alpha: Int
        ) {
            if (text.isBlank()) return
            val padH = 12f * dp
            val padV = 7f * dp
            val textWidth = labelTextPaint.measureText(text)
            val fm = labelTextPaint.fontMetrics
            val textHeight = fm.descent - fm.ascent

            val pillW = textWidth + padH * 2f
            val pillH = textHeight + padV * 2f
            val margin = 10f * dp

            val left = (anchorX - pillW / 2f).coerceIn(margin, max(margin, width - pillW - margin))
            val top = (anchorY - pillH / 2f).coerceIn(margin, max(margin, height - pillH - margin))
            tempRect.set(left, top, left + pillW, top + pillH)

            pillBgPaint.color = Color.argb((alpha * 0.9f).toInt(), 10, 15, 28)
            canvas.drawRoundRect(tempRect, pillH / 2f, pillH / 2f, pillBgPaint)

            strokePaint.color = withAlpha(accentColor, (alpha * 0.85f).toInt())
            strokePaint.strokeWidth = 1.5f * dp
            canvas.drawRoundRect(tempRect, pillH / 2f, pillH / 2f, strokePaint)

            labelTextPaint.color = withAlpha(Color.WHITE, alpha)
            val baseline = top + padV - fm.ascent
            canvas.drawText(text, left + padH, baseline, labelTextPaint)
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

    companion object {
        private val DEFAULT_ACCENT: Int = Color.parseColor("#22D3EE")
    }
}
