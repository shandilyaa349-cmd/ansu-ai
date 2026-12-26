package com.ansu.ai.overlay

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ansu.ai.R
import com.ansu.ai.core.model.ApprovalRequest
import com.ansu.ai.core.model.AssistantState
import com.ansu.ai.core.model.OverlayAnnotation
import com.ansu.ai.core.model.OverlayController
import com.ansu.ai.core.model.RiskLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Foreground overlay service hosting Ansu AI's draggable floating orb, live subtitle pill,
 * expandable command bar, approval card, and Skydive-style on-screen annotation canvas.
 */
class FloatingAssistantService : Service(), OverlayController {

    inner class LocalBinder : Binder() {
        val service: FloatingAssistantService get() = this@FloatingAssistantService
        val controller: OverlayController get() = this@FloatingAssistantService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var windowManager: WindowManager
    private lateinit var annotationManager: AnnotationOverlayManager
    private var notificationManager: NotificationManager? = null

    private var orbView: FloatingOrbView? = null
    private var orbParams: WindowManager.LayoutParams? = null
    private var orbSnapAnimator: ValueAnimator? = null

    private var subtitleView: TextView? = null
    private var subtitleParams: WindowManager.LayoutParams? = null

    private var commandBarView: View? = null
    private var commandBarParams: WindowManager.LayoutParams? = null
    private var commandInput: EditText? = null
    private var commandPauseBtn: TextView? = null

    private var approvalCardView: View? = null
    private var approvalCardParams: WindowManager.LayoutParams? = null

    private var miniHandleView: View? = null
    private var miniHandleParams: WindowManager.LayoutParams? = null

    private var isPaused: Boolean = false
    private var isMinimized: Boolean = false
    private var orbOnRightEdge: Boolean = true
    private var lastOrbY: Int = -1
    private var isOrbAttached: Boolean = false
    private var isMiniHandleAttached: Boolean = false
    private var isSubtitleAttached: Boolean = false
    private var isCommandBarAttached: Boolean = false
    private var isApprovalAttached: Boolean = false
    private var currentRenderedApprovalId: String? = null

    private val dp: Float by lazy { resources.displayMetrics.density }

    // --- OverlayController implementation ---

    override val isOverlayRunning: StateFlow<Boolean>
        get() = OverlayBridge.isOverlayVisible

    override val annotations: StateFlow<List<OverlayAnnotation>>
        get() = OverlayBridge.activeAnnotations

    override val assistantState: StateFlow<AssistantState>
        get() = OverlayBridge.assistantState

    override fun startOverlay(): Boolean = start(applicationContext)

    override fun stopOverlay() {
        stop(applicationContext)
    }

    override fun updateState(state: AssistantState, caption: String?) {
        OverlayBridge.updateState(state, caption)
    }

    override fun showAnnotations(annotations: List<OverlayAnnotation>) {
        annotationManager.showAnnotations(annotations)
    }

    override fun clearAnnotations() {
        annotationManager.clearAnnotations()
    }

    override fun showApprovalCard(
        request: ApprovalRequest,
        onDecision: (approved: Boolean) -> Unit
    ) {
        OverlayBridge.showApproval(request, onDecision)
    }

    override fun hideApprovalCard() {
        OverlayBridge.hideApproval()
    }

    override fun setMinimized(minimized: Boolean) {
        OverlayBridge.setMinimized(minimized)
    }

    // --- Service lifecycle ---

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        annotationManager = AnnotationOverlayManager(this)

        createNotificationChannel()
        registerAnnotationSink()
        observeBridgeFlows()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                OverlayBridge.emitStopRequested()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                isPaused = !isPaused
                OverlayBridge.setPaused(isPaused)
                orbView?.setPaused(isPaused)
                if (isPaused) {
                    annotationManager.clearAnnotations()
                    hideSubtitleView()
                    hideCommandBar()
                }
                startForegroundSafe(buildNotification())
                return START_STICKY
            }
        }

        if (!canDrawOverlays(this)) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundSafe(buildNotification())
        attachOrbIfNeeded()
        OverlayBridge.setOverlayVisible(true)

        // Flush any annotations that were queued before the service finished starting.
        val queued = OverlayBridge.activeAnnotations.value
        if (queued.isNotEmpty()) {
            annotationManager.showAnnotations(queued)
        }

        // Reflect current state immediately.
        orbView?.setAssistantState(OverlayBridge.assistantState.value)
        updateSubtitleView(OverlayBridge.subtitle.value)
        OverlayBridge.pendingApproval.value?.let { showApprovalOverlay(it) }

        return START_STICKY
    }

    override fun onDestroy() {
        OverlayBridge.setOverlayVisible(false)
        OverlayBridge.annotationSink = null
        serviceScope.cancel()
        orbSnapAnimator?.cancel()
        orbSnapAnimator = null
        removeAllOverlayViews()
        annotationManager.release()
        super.onDestroy()
    }

    private fun registerAnnotationSink() {
        OverlayBridge.annotationSink = object : OverlayBridge.AnnotationSink {
            override fun showAnnotation(annotation: OverlayAnnotation) {
                if (!isPaused) annotationManager.showAnnotation(annotation)
            }

            override fun showAnnotations(annotations: List<OverlayAnnotation>) {
                if (!isPaused) annotationManager.showAnnotations(annotations)
            }

            override fun clearAnnotations() {
                annotationManager.clearAnnotations()
            }
        }
    }

    private fun observeBridgeFlows() {
        serviceScope.launch {
            OverlayBridge.assistantState.collect { state ->
                orbView?.setAssistantState(state)
                if (!isMinimized) {
                    updateSubtitleView(OverlayBridge.subtitle.value)
                }
                if (isOrbAttached || isMiniHandleAttached) {
                    notificationManager?.notify(NOTIFICATION_ID, buildNotification())
                }
            }
        }
        serviceScope.launch {
            OverlayBridge.isMinimized.collect { minimized ->
                applyMinimizedState(minimized)
            }
        }
        serviceScope.launch {
            OverlayBridge.isPaused.collect { paused ->
                if (isPaused != paused) {
                    isPaused = paused
                    orbView?.setPaused(paused)
                    commandPauseBtn?.text = if (paused) "Resume" else "Pause"
                    if (paused) {
                        annotationManager.clearAnnotations()
                    }
                    if (!isMinimized) {
                        updateSubtitleView(OverlayBridge.subtitle.value)
                    }
                    if (isOrbAttached || isMiniHandleAttached) {
                        notificationManager?.notify(NOTIFICATION_ID, buildNotification())
                    }
                }
            }
        }
        serviceScope.launch {
            OverlayBridge.voiceLevel.collect { level ->
                orbView?.setVoiceLevel(level)
            }
        }
        serviceScope.launch {
            OverlayBridge.subtitle.collect { text ->
                updateSubtitleView(text)
            }
        }
        serviceScope.launch {
            OverlayBridge.pendingApproval.collect { request ->
                if (request == null) {
                    hideApprovalOverlay()
                } else {
                    showApprovalOverlay(request)
                }
            }
        }
        serviceScope.launch {
            OverlayBridge.annotationTextColor.collect { color ->
                annotationManager.updateStyle(textColorHex = color)
            }
        }
        serviceScope.launch {
            OverlayBridge.annotationBgColor.collect { color ->
                annotationManager.updateStyle(bgColorHex = color)
            }
        }
        serviceScope.launch {
            OverlayBridge.annotationAccentColor.collect { color ->
                annotationManager.updateStyle(accentColorHex = color)
            }
        }
    }

    // --- Foreground Notification ---

    private fun createNotificationChannel() {
        val manager = notificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_overlay),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_overlay_desc)
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        }
        val openPending = openIntent?.let {
            PendingIntent.getActivity(
                this,
                100,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val pauseIntent = Intent(this, FloatingAssistantService::class.java).apply {
            action = ACTION_TOGGLE_PAUSE
        }
        val pausePending = PendingIntent.getService(
            this,
            101,
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, FloatingAssistantService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            102,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stateLabel = when {
            isPaused || OverlayBridge.assistantState.value == AssistantState.PAUSED -> "Paused — tap Resume"
            else -> when (OverlayBridge.assistantState.value) {
                AssistantState.IDLE -> "Ready — tap companion to speak"
                AssistantState.LISTENING -> "Listening…"
                AssistantState.THINKING -> "Thinking…"
                AssistantState.SPEAKING -> "Speaking…"
                AssistantState.ACTING -> "Running action…"
                AssistantState.PAUSED -> "Paused — tap Resume"
                AssistantState.AWAITING_APPROVAL -> "Approval needed"
                AssistantState.SUCCESS -> "Done"
                AssistantState.ERROR -> "Needs attention"
            }
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(OverlayBridge.subtitle.value?.takeIf { it.isNotBlank() } ?: stateLabel)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .apply { if (openPending != null) setContentIntent(openPending) }
            .addAction(0, if (isPaused) "Resume" else "Pause", pausePending)
            .addAction(0, "Stop", stopPending)
            .build()
    }

    private fun startForegroundSafe(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            val hasMic = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            val requestedTypes = if (hasMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }

            try {
                startForeground(NOTIFICATION_ID, notification, requestedTypes)
            } catch (_: SecurityException) {
                // Fall back to specialUse alone if microphone FGS is denied from background.
                runCatching {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                }
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        runCatching {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }

    // --- Draggable Floating Orb ---

    @SuppressLint("ClickableViewAccessibility")
    private fun attachOrbIfNeeded() {
        if (isOrbAttached && orbView != null) return
        if (!canDrawOverlays(this)) return

        val orbSizePx = (ORB_SIZE_DP * dp).toInt()
        val (screenW, screenH) = screenBounds()
        val marginPx = (EDGE_MARGIN_DP * dp).toInt()

        val view = FloatingOrbView(this).apply {
            setAssistantState(OverlayBridge.assistantState.value)
            setVoiceLevel(OverlayBridge.voiceLevel.value)
            setPaused(isPaused)
            contentDescription = "Ansu AI Floating Assistant"
        }

        val params = WindowManager.LayoutParams(
            orbSizePx,
            orbSizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (orbOnRightEdge) {
                (screenW - orbSizePx - marginPx).coerceAtLeast(0)
            } else {
                marginPx
            }
            val minY = (TOP_SAFE_DP * dp).toInt()
            val maxY = (screenH - orbSizePx - BOTTOM_SAFE_DP * dp).toInt().coerceAtLeast(minY)
            y = (if (lastOrbY >= 0) lastOrbY else (screenH * 0.38f).toInt()).coerceIn(minY, maxY)
            lastOrbY = y
        }

        val gestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (isPaused) {
                        isPaused = false
                        OverlayBridge.setPaused(false)
                        view.setPaused(false)
                        notificationManager?.notify(NOTIFICATION_ID, buildNotification())
                    }
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    OverlayBridge.emitOrbTap()
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    // Double-tap minimizes companion into edge handle (Stop button stops explicitly).
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    setMinimized(true)
                    return true
                }

                override fun onLongPress(e: MotionEvent) {
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    toggleCommandBar()
                }
            }
        )

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        val dragThresholdPx = (10f * dp)

        view.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    orbSnapAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > dragThresholdPx || abs(dy) > dragThresholdPx)) {
                        dragging = true
                    }
                    if (dragging) {
                        val (curW, curH) = screenBounds()
                        val minY = (TOP_SAFE_DP * dp).toInt()
                        val maxY = (curH - orbSizePx - BOTTOM_SAFE_DP * dp).toInt().coerceAtLeast(minY)
                        params.x = (startX + dx.toInt()).coerceIn(0, (curW - orbSizePx).coerceAtLeast(0))
                        params.y = (startY + dy.toInt()).coerceIn(minY, maxY)
                        lastOrbY = params.y
                        orbOnRightEdge = (params.x + orbSizePx / 2) >= curW / 2
                        safeUpdateView(view, params)
                        repositionSubtitleNextToOrb()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        snapOrbToNearestEdge(view, params)
                        dragging = false
                    }
                    true
                }
                else -> false
            }
        }

        runCatching {
            windowManager.addView(view, params)
            orbView = view
            orbParams = params
            isOrbAttached = true
        }
    }

    private fun snapOrbToNearestEdge(view: View, params: WindowManager.LayoutParams) {
        val (screenW, _) = screenBounds()
        val marginPx = (EDGE_MARGIN_DP * dp).toInt()
        val orbSize = params.width
        val centerX = params.x + orbSize / 2
        orbOnRightEdge = centerX >= screenW / 2
        lastOrbY = params.y
        val targetX = if (orbOnRightEdge) {
            (screenW - orbSize - marginPx).coerceAtLeast(0)
        } else {
            marginPx
        }

        orbSnapAnimator?.cancel()
        orbSnapAnimator = ValueAnimator.ofInt(params.x, targetX).apply {
            duration = 220L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                params.x = anim.animatedValue as Int
                safeUpdateView(view, params)
                repositionSubtitleNextToOrb()
            }
            start()
        }
    }

    // --- Minimize Edge-Docked Mini Handle ---

    private fun applyMinimizedState(minimized: Boolean) {
        if (isMinimized == minimized && (minimized == isMiniHandleAttached || !minimized == isOrbAttached)) {
            return
        }
        isMinimized = minimized
        if (!OverlayBridge.isOverlayVisible.value && !isOrbAttached && !isMiniHandleAttached) {
            return
        }
        if (minimized) {
            hideSubtitleView()
            hideCommandBar()
            detachOrbOnly()
            attachMiniHandleIfNeeded()
        } else {
            detachMiniHandle()
            attachOrbIfNeeded()
            updateSubtitleView(OverlayBridge.subtitle.value)
        }
    }

    private fun detachOrbOnly() {
        orbSnapAnimator?.cancel()
        orbSnapAnimator = null
        val view = orbView ?: return
        if (isOrbAttached) {
            runCatching { windowManager.removeView(view) }
            isOrbAttached = false
        }
        orbView = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachMiniHandleIfNeeded() {
        if (isMiniHandleAttached && miniHandleView != null) return
        if (!canDrawOverlays(this)) return

        val handleW = (16f * dp).toInt()
        val handleH = (60f * dp).toInt()
        val (screenW, screenH) = screenBounds()

        val handle = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            contentDescription = "Expand Ansu AI"
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                val r = 10f * dp
                cornerRadii = if (orbOnRightEdge) {
                    floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
                } else {
                    floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
                }
                setColor(Color.argb(220, 14, 22, 42))
                setStroke((1.2f * dp).toInt(), Color.argb(185, 0, 229, 255))
            }
            elevation = 8f * dp
            val bar = View(this@FloatingAssistantService).apply {
                layoutParams = LinearLayout.LayoutParams((3f * dp).toInt(), (28f * dp).toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 2f * dp
                    setColor(Color.parseColor("#22D3EE"))
                }
            }
            addView(bar)
        }

        val minY = (TOP_SAFE_DP * dp).toInt()
        val maxY = (screenH - handleH - BOTTOM_SAFE_DP * dp).toInt().coerceAtLeast(minY)
        val initialY = (if (lastOrbY >= 0) lastOrbY else (screenH * 0.38f).toInt()).coerceIn(minY, maxY)

        val params = WindowManager.LayoutParams(
            handleW,
            handleH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (orbOnRightEdge) (screenW - handleW).coerceAtLeast(0) else 0
            y = initialY
        }

        var downY = 0f
        var startY = 0
        var dragged = false
        val threshold = 8f * dp
        handle.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.rawY
                    startY = params.y
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = event.rawY - downY
                    if (!dragged && abs(dy) > threshold) dragged = true
                    if (dragged) {
                        val (_, curH) = screenBounds()
                        val hi = (curH - handleH - BOTTOM_SAFE_DP * dp).toInt().coerceAtLeast(minY)
                        params.y = (startY + dy.toInt()).coerceIn(minY, hi)
                        lastOrbY = params.y
                        safeUpdateView(v, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) {
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        setMinimized(false)
                    }
                    true
                }
                else -> false
            }
        }

        runCatching {
            windowManager.addView(handle, params)
            miniHandleView = handle
            miniHandleParams = params
            isMiniHandleAttached = true
        }
    }

    private fun detachMiniHandle() {
        val view = miniHandleView ?: return
        if (isMiniHandleAttached) {
            runCatching { windowManager.removeView(view) }
            isMiniHandleAttached = false
        }
        miniHandleView = null
        miniHandleParams = null
    }

    // --- Subtitle / Live Action Indicator Pill ---

    private fun defaultStateIndicator(state: AssistantState): String = when {
        isPaused || state == AssistantState.PAUSED -> "Paused"
        state == AssistantState.LISTENING -> "Listening…"
        state == AssistantState.THINKING -> "Thinking…"
        state == AssistantState.SPEAKING -> "Speaking…"
        state == AssistantState.ACTING -> "Acting…"
        state == AssistantState.AWAITING_APPROVAL -> "Approval needed"
        state == AssistantState.SUCCESS -> "Done"
        state == AssistantState.ERROR -> "Needs attention"
        else -> ""
    }

    private fun updateSubtitleView(text: String?) {
        if (isMinimized || !isOrbAttached) {
            hideSubtitleView()
            return
        }
        val state = OverlayBridge.assistantState.value
        val clean = text?.trim().orEmpty().ifEmpty { defaultStateIndicator(state) }
        if (clean.isEmpty()) {
            hideSubtitleView()
            return
        }

        val tv = subtitleView ?: TextView(this).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(Color.parseColor("#F1F5F9"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            val padH = (12 * dp).toInt()
            val padV = (7 * dp).toInt()
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 16 * dp
                setColor(Color.argb(230, 12, 18, 34))
                setStroke((1.1f * dp).toInt(), Color.argb(120, 34, 211, 238))
            }
            elevation = 8f * dp
            maxWidth = (220 * dp).toInt()
            setOnClickListener { hideSubtitleView() }
        }.also { subtitleView = it }

        tv.text = clean

        if (!isSubtitleAttached) {
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }
            subtitleParams = params
            positionSubtitleParams(tv, params)
            runCatching {
                windowManager.addView(tv, params)
                isSubtitleAttached = true
            }
        } else {
            repositionSubtitleNextToOrb()
        }
    }

    private fun repositionSubtitleNextToOrb() {
        val tv = subtitleView ?: return
        val params = subtitleParams ?: return
        if (!isSubtitleAttached) return
        positionSubtitleParams(tv, params)
        safeUpdateView(tv, params)
    }

    private fun positionSubtitleParams(tv: View, params: WindowManager.LayoutParams) {
        val op = orbParams ?: return
        val (screenW, screenH) = screenBounds()
        val gap = (8 * dp).toInt()
        val margin = (EDGE_MARGIN_DP * dp).toInt()

        tv.measure(
            View.MeasureSpec.makeMeasureSpec((220 * dp).toInt(), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec((80 * dp).toInt(), View.MeasureSpec.AT_MOST)
        )
        val pillW = tv.measuredWidth.coerceAtLeast((80 * dp).toInt())
        val pillH = tv.measuredHeight.coerceAtLeast((32 * dp).toInt())
        val orbOnRight = (op.x + op.width / 2) >= screenW / 2

        params.x = if (orbOnRight) {
            (op.x - pillW - gap).coerceAtLeast(margin)
        } else {
            (op.x + op.width + gap).coerceAtMost((screenW - pillW - margin).coerceAtLeast(margin))
        }
        val centeredY = op.y + (op.height - pillH) / 2
        val minY = (TOP_SAFE_DP * dp).toInt()
        val maxY = (screenH - pillH - BOTTOM_SAFE_DP * dp).toInt().coerceAtLeast(minY)
        params.y = centeredY.coerceIn(minY, maxY)
    }

    private fun hideSubtitleView() {
        val tv = subtitleView ?: return
        if (!isSubtitleAttached) return
        runCatching { windowManager.removeView(tv) }
        isSubtitleAttached = false
    }

    // --- Floating Command Bar ---

    private fun toggleCommandBar() {
        if (isCommandBarAttached) {
            hideCommandBar()
        } else {
            showCommandBar()
        }
    }

    private fun showCommandBar() {
        if (isCommandBarAttached || !canDrawOverlays(this)) return

        val card = buildCommandBarView()
        val (screenW, _) = screenBounds()
        val barWidth = (screenW - (24 * dp).toInt()).coerceAtMost((380 * dp).toInt())

        val params = WindowManager.LayoutParams(
            barWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (76 * dp).toInt()
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        }

        runCatching {
            windowManager.addView(card, params)
            commandBarView = card
            commandBarParams = params
            isCommandBarAttached = true
            commandInput?.requestFocus()
            commandInput?.post {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(commandInput, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun buildCommandBarView(): View {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (12 * dp).toInt()
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 20 * dp
                setColor(Color.argb(242, 11, 17, 32))
                setStroke((1.2f * dp).toInt(), Color.argb(145, 34, 211, 238))
            }
            elevation = 14f * dp
        }

        // Row 1: Text input + Send button
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val input = EditText(this).apply {
            hint = "Ask Ansu to do anything…"
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            maxLines = 2
            val pH = (12 * dp).toInt()
            val pV = (8 * dp).toInt()
            setPadding(pH, pV, pH, pV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12 * dp
                setColor(Color.argb(220, 22, 32, 54))
                setStroke((1f * dp).toInt(), Color.argb(90, 148, 163, 184))
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (8 * dp).toInt()
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submitCommandText()
                    true
                } else {
                    false
                }
            }
        }
        commandInput = input

        val sendBtn = makeChipButton(
            label = "➤",
            bgColor = Color.parseColor("#00E5FF"),
            textColor = Color.parseColor("#04141A")
        ) {
            submitCommandText()
        }.apply {
            contentDescription = "Execute instruction"
            textSize = 15f
        }

        inputRow.addView(input)
        inputRow.addView(sendBtn)
        container.addView(inputRow)

        // Row 2: Quick controls
        val actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (10 * dp).toInt()
            }
        }

        val micBtn = makeChipButton("Mic", Color.argb(200, 30, 41, 59), Color.parseColor("#22D3EE")) {
            hideCommandBar()
            OverlayBridge.emitOrbTap()
        }
        val pauseBtn = makeChipButton(
            label = if (isPaused) "Resume" else "Pause",
            bgColor = Color.argb(200, 30, 41, 59),
            textColor = Color.parseColor("#FBBF24")
        ) {
            val nextPaused = !isPaused
            isPaused = nextPaused
            OverlayBridge.setPaused(nextPaused)
            orbView?.setPaused(nextPaused)
            commandPauseBtn?.text = if (nextPaused) "Resume" else "Pause"
            if (nextPaused) annotationManager.clearAnnotations()
            notificationManager?.notify(NOTIFICATION_ID, buildNotification())
        }.also { commandPauseBtn = it }
        val takeOverBtn = makeChipButton("Take Over", Color.argb(210, 120, 53, 15), Color.parseColor("#FDE68A")) {
            hideCommandBar()
            OverlayBridge.emitTakeOver()
            OverlayBridge.showOverlayMessage("Manual control active")
            notificationManager?.notify(NOTIFICATION_ID, buildNotification())
        }
        val minBtn = makeChipButton("Min", Color.argb(200, 30, 41, 59), Color.parseColor("#67E8F9")) {
            hideCommandBar()
            setMinimized(true)
        }
        val clearBtn = makeChipButton("Clear", Color.argb(200, 30, 41, 59), Color.parseColor("#CBD5E1")) {
            annotationManager.clearAnnotations()
        }
        val appBtn = makeChipButton("App", Color.argb(200, 30, 41, 59), Color.parseColor("#A78BFA")) {
            hideCommandBar()
            openHostApp()
        }
        val stopBtn = makeChipButton("Stop", Color.argb(200, 76, 29, 44), Color.parseColor("#FDA4AF")) {
            OverlayBridge.emitStopRequested()
            hideCommandBar()
            stopForegroundCompat()
            stopSelf()
        }
        val closeBtn = makeChipButton("×", Color.argb(200, 30, 41, 59), Color.parseColor("#94A3B8")) {
            hideCommandBar()
        }

        // Row 2: primary controls; Row 3: secondary controls so buttons never clip on narrow screens
        listOf(micBtn, pauseBtn, takeOverBtn, minBtn).forEachIndexed { idx, btn ->
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                if (idx > 0) marginStart = (6 * dp).toInt()
            }
            actionsRow.addView(btn, lp)
        }

        val secondaryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * dp).toInt()
            }
        }
        listOf(clearBtn, appBtn, stopBtn, closeBtn).forEachIndexed { idx, btn ->
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                if (idx > 0) marginStart = (6 * dp).toInt()
            }
            secondaryRow.addView(btn, lp)
        }

        container.addView(actionsRow)
        container.addView(secondaryRow)
        return container
    }

    private fun submitCommandText() {
        val text = commandInput?.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        commandInput?.setText("")
        OverlayBridge.emitTextSubmit(text)
        hideCommandBar()
    }

    private fun hideCommandBar() {
        val view = commandBarView ?: return
        if (isCommandBarAttached) {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(view.windowToken, 0)
            runCatching { windowManager.removeView(view) }
            isCommandBarAttached = false
        }
        commandBarView = null
        commandInput = null
        commandPauseBtn = null
    }

    // --- Floating Approval Overlay Card ---

    private fun showApprovalOverlay(request: ApprovalRequest) {
        if (!canDrawOverlays(this)) return
        if (isApprovalAttached && currentRenderedApprovalId == request.callId) return
        hideApprovalOverlay()

        val accent = when (request.riskLevel) {
            RiskLevel.LOW -> Color.parseColor("#22D3EE")
            RiskLevel.MEDIUM -> Color.parseColor("#F59E0B")
            RiskLevel.HIGH, RiskLevel.BLOCKED -> Color.parseColor("#F43F5E")
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * dp).toInt()
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 20 * dp
                setColor(Color.argb(246, 11, 17, 32))
                setStroke((1.5f * dp).toInt(), accent)
            }
            elevation = 16f * dp
        }

        val badge = TextView(this).apply {
            text = "${request.riskLevel.name} RISK • ${request.toolName}"
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            letterSpacing = 0.06f
        }

        val title = TextView(this).apply {
            text = request.title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (6 * dp).toInt() }
        }

        val explanation = TextView(this).apply {
            text = request.explanation
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (4 * dp).toInt() }
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (14 * dp).toInt() }
        }

        val denyBtn = makeChipButton(
            label = "Deny",
            bgColor = Color.argb(220, 30, 41, 59),
            textColor = Color.parseColor("#E2E8F0")
        ) {
            OverlayBridge.emitApprovalDecision(request.callId, false)
            hideApprovalOverlay()
        }

        val approveBg = if (request.riskLevel == RiskLevel.BLOCKED) {
            Color.parseColor("#475569")
        } else {
            Color.parseColor("#10B981")
        }
        val approveBtn = makeChipButton(
            label = if (request.riskLevel == RiskLevel.BLOCKED) "Blocked" else "Approve",
            bgColor = approveBg,
            textColor = Color.WHITE
        ) {
            if (request.riskLevel != RiskLevel.BLOCKED) {
                OverlayBridge.emitApprovalDecision(request.callId, true)
                hideApprovalOverlay()
            }
        }.apply {
            isEnabled = request.riskLevel != RiskLevel.BLOCKED
        }

        btnRow.addView(denyBtn)
        btnRow.addView(
            approveBtn,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (10 * dp).toInt() }
        )

        card.addView(badge)
        card.addView(title)
        card.addView(explanation)
        if (request.packageName.isNotBlank()) {
            val pkg = TextView(this).apply {
                text = "App: ${request.packageName}"
                setTextColor(Color.parseColor("#64748B"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * dp).toInt() }
            }
            card.addView(pkg)
        }
        card.addView(btnRow)

        val (screenW, _) = screenBounds()
        val cardWidth = (screenW - (28 * dp).toInt()).coerceAtMost((380 * dp).toInt())
        val params = WindowManager.LayoutParams(
            cardWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (56 * dp).toInt()
        }

        runCatching {
            windowManager.addView(card, params)
            approvalCardView = card
            approvalCardParams = params
            currentRenderedApprovalId = request.callId
            isApprovalAttached = true
        }
    }

    private fun hideApprovalOverlay() {
        val view = approvalCardView ?: return
        if (isApprovalAttached) {
            runCatching { windowManager.removeView(view) }
            isApprovalAttached = false
        }
        approvalCardView = null
        currentRenderedApprovalId = null
    }

    private fun makeChipButton(
        label: String,
        bgColor: Int,
        textColor: Int,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            gravity = Gravity.CENTER
            val pH = (10 * dp).toInt()
            val pV = (8 * dp).toInt()
            setPadding(pH, pV, pH, pV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12 * dp
                setColor(bgColor)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun openHostApp() {
        OverlayBridge.requestOpenApp()
        val intent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        }
        if (intent != null) {
            runCatching { startActivity(intent) }
        }
    }

    private fun removeAllOverlayViews() {
        hideCommandBar()
        hideApprovalOverlay()
        hideSubtitleView()
        detachMiniHandle()
        detachOrbOnly()
    }

    private fun safeUpdateView(view: View, params: WindowManager.LayoutParams) {
        if (!view.isAttachedToWindow) return
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun screenBounds(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val dm = resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    companion object {
        const val CHANNEL_ID = "ansu_assistant_channel"
        const val NOTIFICATION_ID = 4101

        const val ACTION_START = "com.ansu.ai.overlay.ACTION_START"
        const val ACTION_STOP = "com.ansu.ai.overlay.ACTION_STOP"
        const val ACTION_TOGGLE_PAUSE = "com.ansu.ai.overlay.ACTION_TOGGLE_PAUSE"

        private const val ORB_SIZE_DP = 70f
        private const val EDGE_MARGIN_DP = 10f
        private const val TOP_SAFE_DP = 44f
        private const val BOTTOM_SAFE_DP = 56f

        fun canDrawOverlays(context: Context): Boolean {
            return runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        }

        /**
         * Starts the floating overlay foreground service when overlay permission is granted.
         * Returns `true` if the start request succeeded, `false` otherwise.
         */
        fun start(context: Context): Boolean {
            if (!canDrawOverlays(context)) return false
            val intent = Intent(context, FloatingAssistantService::class.java).apply {
                action = ACTION_START
            }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.getOrDefault(false)
        }

        /**
         * Stops the floating overlay service and removes all overlay windows.
         */
        fun stop(context: Context) {
            val intent = Intent(context, FloatingAssistantService::class.java)
            runCatching { context.stopService(intent) }
        }
    }
}
