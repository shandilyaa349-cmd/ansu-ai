package com.ansu.ai.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import com.ansu.ai.capture.ScreenCaptureService
import com.ansu.ai.core.model.ScreenController
import com.ansu.ai.core.model.ScreenSnapshot
import com.ansu.ai.core.model.UiNodeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.ArrayDeque
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Process-wide holder exposing [ScreenController] backed by the active [AnsuAccessibilityService].
 * Safely returns descriptive failures / false / null when the service is disconnected.
 */
object ScreenControllerHolder : ScreenController {

    private val _isConnected = MutableStateFlow(false)
    override val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _currentSnapshot = MutableStateFlow<ScreenSnapshot?>(null)
    override val currentSnapshot: StateFlow<ScreenSnapshot?> = _currentSnapshot.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _foregroundPackage = MutableStateFlow("")
    val foregroundPackage: StateFlow<String> = _foregroundPackage.asStateFlow()

    private val _lastEventTimestampMs = MutableStateFlow(0L)
    val lastEventTimestampMs: StateFlow<Long> = _lastEventTimestampMs.asStateFlow()

    private val _lastScreenshotError = MutableStateFlow<String?>(null)
    val lastScreenshotError: StateFlow<String?> = _lastScreenshotError.asStateFlow()

    @Volatile
    var actionSpeed: Float = 1.0f
        private set

    fun setActionSpeed(speed: Float) {
        actionSpeed = speed.coerceIn(0.5f, 2.0f)
    }

    /** Returns true when no snapshot exists, it exceeds [maxAgeMs], or a newer UI event arrived after it. */
    fun isSnapshotStale(maxAgeMs: Long = 4000L, nowMs: Long = System.currentTimeMillis()): Boolean {
        val snap = _currentSnapshot.value ?: return true
        if ((nowMs - snap.timestampMs) > maxAgeMs) return true
        val lastEvt = _lastEventTimestampMs.value
        return lastEvt > snap.timestampMs
    }

    internal fun onWindowEvent(eventPackage: String, eventType: Int, nowMs: Long = System.currentTimeMillis()) {
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (eventPackage.isNotBlank()) {
                _foregroundPackage.value = eventPackage
            }
            _lastEventTimestampMs.value = nowMs
        } else if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            _lastEventTimestampMs.value = nowMs
        }
    }

    internal fun setScreenshotError(message: String?) {
        _lastScreenshotError.value = message
    }

    internal fun emitCursorFeedback(x: Float, y: Float, label: String = "") {
        if (!com.ansu.ai.overlay.OverlayBridge.isOverlayVisible.value) return
        val now = System.currentTimeMillis()
        com.ansu.ai.overlay.OverlayBridge.showAnnotations(
            listOf(
                com.ansu.ai.core.model.OverlayAnnotation(
                    id = "cur_$now",
                    kind = com.ansu.ai.core.model.AnnotationKind.CURSOR,
                    x = x,
                    y = y,
                    label = label.take(24),
                    durationMs = 900L
                ),
                com.ansu.ai.core.model.OverlayAnnotation(
                    id = "rip_$now",
                    kind = com.ansu.ai.core.model.AnnotationKind.RIPPLE,
                    x = x,
                    y = y,
                    durationMs = 700L
                )
            )
        )
    }

    @Volatile
    var onManualTakeoverDetected: (() -> Unit)? = null

    @Volatile
    var isAgentActingProvider: (() -> Boolean)? = null

    @Volatile
    var manualTakeoverEnabled: Boolean = true

    @Volatile
    private var lastSelfActionTimestampMs: Long = 0L

    @Volatile
    private var lastTakeoverEmitMs: Long = 0L

    private const val MANUAL_TAKEOVER_SELF_ACTION_GRACE_MS = 1100L
    private const val MANUAL_TAKEOVER_COOLDOWN_MS = 2500L

    /** Records that Ansu AI is executing a screen action so resulting events don't trigger manual takeover. */
    fun markSelfAction() {
        lastSelfActionTimestampMs = System.currentTimeMillis()
    }

    internal fun maybeEmitManualTakeover(eventPackage: String, selfPackage: String, eventType: Int) {
        if (!manualTakeoverEnabled) return
        if (isAgentActingProvider?.invoke() != true) return
        if (eventType != AccessibilityEvent.TYPE_VIEW_CLICKED &&
            eventType != AccessibilityEvent.TYPE_VIEW_SCROLLED
        ) {
            return
        }
        if (eventPackage == selfPackage) return
        val now = System.currentTimeMillis()
        if ((now - lastSelfActionTimestampMs) > MANUAL_TAKEOVER_SELF_ACTION_GRACE_MS &&
            (now - lastTakeoverEmitMs) > MANUAL_TAKEOVER_COOLDOWN_MS
        ) {
            lastTakeoverEmitMs = now
            onManualTakeoverDetected?.invoke()
        }
    }

    @Volatile
    private var serviceInstance: AnsuAccessibilityService? = null

    internal fun attach(service: AnsuAccessibilityService) {
        serviceInstance = service
        _isConnected.value = true
        _lastError.value = null
    }

    internal fun detach(service: AnsuAccessibilityService) {
        if (serviceInstance === service) {
            serviceInstance = null
            _isConnected.value = false
            _foregroundPackage.value = ""
        }
    }

    private fun requireService(): AnsuAccessibilityService? {
        val svc = serviceInstance
        if (svc == null) {
            _lastError.value = "Accessibility service is not connected. Enable Ansu AI in Accessibility Settings."
        }
        return svc
    }

    override suspend fun captureSnapshot(includeScreenshot: Boolean): ScreenSnapshot? {
        val svc = requireService() ?: return null
        return try {
            val snapshot = svc.captureSnapshotInternal(includeScreenshot)
            if (snapshot != null) {
                _currentSnapshot.value = snapshot
                _lastError.value = null
            } else {
                _lastError.value = "No active window content available to capture."
            }
            snapshot
        } catch (t: Throwable) {
            _lastError.value = "Failed to capture screen snapshot: ${t.message ?: t.javaClass.simpleName}"
            null
        }
    }

    override suspend fun tapNode(index: Int): Boolean {
        val svc = requireService() ?: return false
        val target = _currentSnapshot.value?.nodes?.firstOrNull { it.index == index }
            ?: run {
                _lastError.value = "Node index $index not found in the latest screen snapshot."
                return false
            }
        markSelfAction()
        return svc.clickNodeInternal(target).also { ok ->
            markSelfAction()
            _lastError.value = if (ok) null else "Could not click node [$index] (${target.text.ifBlank { target.contentDescription.ifBlank { target.className } }})."
        }
    }

    /** Convenience alias for [tapNode]. */
    suspend fun clickNodeIndex(index: Int): Boolean = tapNode(index)

    /** Finds a node matching [text] (exact or contains on text/contentDescription) and clicks it. */
    suspend fun clickText(text: String): Boolean {
        val svc = requireService() ?: return false
        markSelfAction()
        return svc.clickTextInternal(text).also { ok ->
            markSelfAction()
            _lastError.value = if (ok) null else "Could not find or click text '$text' on screen."
        }
    }

    override suspend fun tapAt(x: Float, y: Float): Boolean {
        val svc = requireService() ?: return false
        markSelfAction()
        return svc.tapInternal(x, y).also { ok ->
            markSelfAction()
            _lastError.value = if (ok) null else "Tap gesture at ($x, $y) failed or was cancelled."
        }
    }

    /** Convenience alias for [tapAt]. */
    suspend fun tap(x: Float, y: Float): Boolean = tapAt(x, y)

    override suspend fun longPressAt(x: Float, y: Float, durationMs: Long): Boolean {
        val svc = requireService() ?: return false
        markSelfAction()
        return svc.longPressInternal(x, y, durationMs).also { ok ->
            markSelfAction()
            _lastError.value = if (ok) null else "Long-press gesture at ($x, $y) failed or was cancelled."
        }
    }

    /** Convenience alias for [longPressAt]. */
    suspend fun longPress(x: Float, y: Float, durationMs: Long = 600L): Boolean =
        longPressAt(x, y, durationMs)

    override suspend fun swipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long
    ): Boolean {
        val svc = requireService() ?: return false
        markSelfAction()
        return svc.swipeInternal(x1, y1, x2, y2, durationMs).also { ok ->
            markSelfAction()
            _lastError.value = if (ok) null else "Swipe gesture failed or was cancelled."
        }
    }

    override suspend fun scroll(direction: String): Boolean {
        val svc = requireService() ?: return false
        markSelfAction()
        return svc.scrollInternal(direction).also { ok ->
            markSelfAction()
            _lastError.value = if (ok) null else "Scroll '$direction' failed or direction is unsupported."
        }
    }

    override suspend fun typeText(text: String, nodeIndex: Int?, submit: Boolean): Boolean {
        val svc = requireService() ?: return false
        val targetInfo = nodeIndex?.let { idx ->
            _currentSnapshot.value?.nodes?.firstOrNull { it.index == idx }
        }
        markSelfAction()
        return svc.typeTextInternal(text, targetInfo, submit).also { ok ->
            markSelfAction()
            _lastError.value = if (ok) null else "Could not find an editable field or enter text."
        }
    }

    override suspend fun performGlobalAction(action: String): Boolean {
        val svc = requireService() ?: return false
        markSelfAction()
        return svc.performGlobalActionInternal(action).also { ok ->
            markSelfAction()
            _lastError.value = if (ok) null else "Global action '$action' failed or is unavailable on this Android version."
        }
    }

    override suspend fun findNodes(query: String): List<UiNodeInfo> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()

        val snapshot = _currentSnapshot.value ?: captureSnapshot(includeScreenshot = false) ?: return emptyList()
        val lower = trimmed.lowercase()

        return snapshot.nodes.filter { node ->
            node.text.contains(lower, ignoreCase = true) ||
                node.contentDescription.contains(lower, ignoreCase = true) ||
                node.resourceId.contains(lower, ignoreCase = true) ||
                node.className.contains(lower, ignoreCase = true)
        }.sortedByDescending { node ->
            when {
                node.text.equals(trimmed, ignoreCase = true) -> 4
                node.contentDescription.equals(trimmed, ignoreCase = true) -> 3
                node.text.startsWith(lower, ignoreCase = true) -> 2
                node.contentDescription.startsWith(lower, ignoreCase = true) -> 1
                else -> 0
            }
        }
    }
}

/**
 * AccessibilityService providing UI tree snapshots, API 30+ compressed screenshots,
 * gesture dispatching, node actions, text entry, and global navigation actions for Ansu AI.
 */
class AnsuAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val screenshotExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var lastPackageName: String = ""

    @Volatile
    private var lastActivityName: String = ""

    override fun onServiceConnected() {
        super.onServiceConnected()
        ScreenControllerHolder.attach(this)
        Log.i(TAG, "AnsuAccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val cls = event.className?.toString().orEmpty()
            if (pkg.isNotBlank()) lastPackageName = pkg
            if (cls.isNotBlank()) lastActivityName = cls
        }
        ScreenControllerHolder.onWindowEvent(pkg, event.eventType)
        ScreenControllerHolder.maybeEmitManualTakeover(
            eventPackage = pkg,
            selfPackage = packageName,
            eventType = event.eventType
        )
    }

    override fun onInterrupt() {
        Log.w(TAG, "AnsuAccessibilityService interrupted")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        ScreenControllerHolder.detach(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        ScreenControllerHolder.detach(this)
        screenshotExecutor.shutdownNow()
        super.onDestroy()
    }

    internal suspend fun captureSnapshotInternal(includeScreenshot: Boolean): ScreenSnapshot? {
        val (screenWidth, screenHeight) = getScreenDimensions()
        val root = obtainActiveRoot() ?: return null

        val extractedNodes = mutableListOf<UiNodeInfo>()
        var rootPackage = lastPackageName

        try {
            val pkg = root.packageName?.toString().orEmpty()
            if (pkg.isNotBlank()) rootPackage = pkg

            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)

            val boundsRect = Rect()
            var index = 0

            while (queue.isNotEmpty() && extractedNodes.size < MAX_NODES) {
                val current = queue.removeFirst()
                val shouldRecycleCurrent = current !== root
                try {
                    val childCount = current.childCount
                    for (i in 0 until childCount) {
                        val child = current.getChild(i) ?: continue
                        queue.addLast(child)
                    }

                    if (!current.isVisibleToUser) continue
                    current.getBoundsInScreen(boundsRect)
                    if (boundsRect.width() < MIN_NODE_SIZE_PX || boundsRect.height() < MIN_NODE_SIZE_PX) continue
                    if (screenWidth > 0 && screenHeight > 0) {
                        if (boundsRect.right <= 0 || boundsRect.bottom <= 0 ||
                            boundsRect.left >= screenWidth || boundsRect.top >= screenHeight
                        ) {
                            continue
                        }
                    }

                    val text = current.text?.toString()?.trim().orEmpty()
                    val contentDesc = current.contentDescription?.toString()?.trim().orEmpty()
                    val isClickable = current.isClickable
                    val isScrollable = current.isScrollable
                    val isEditable = current.isEditable
                    val isCheckable = current.isCheckable
                    val isPassword = current.isPassword

                    val isMeaningful = text.isNotEmpty() ||
                        contentDesc.isNotEmpty() ||
                        isClickable ||
                        isScrollable ||
                        isEditable ||
                        isCheckable ||
                        isPassword

                    if (!isMeaningful) continue

                    val nearbyContext = extractNearbyContext(current)
                    val rawNode = UiNodeInfo(
                        index = index,
                        text = text,
                        contentDescription = contentDesc,
                        resourceId = current.viewIdResourceName.orEmpty(),
                        className = current.className?.toString().orEmpty(),
                        packageName = current.packageName?.toString().orEmpty(),
                        left = boundsRect.left,
                        top = boundsRect.top,
                        right = boundsRect.right,
                        bottom = boundsRect.bottom,
                        isClickable = isClickable,
                        isScrollable = isScrollable,
                        isEditable = isEditable,
                        isChecked = current.isChecked,
                        isPassword = isPassword,
                        isSensitive = false
                    )
                    extractedNodes.add(SensitiveDataRedactor.redactNode(rawNode, nearbyContext))
                    index++
                } finally {
                    if (shouldRecycleCurrent) recycleQuietly(current)
                }
            }

            while (queue.isNotEmpty()) {
                val remaining = queue.removeFirst()
                if (remaining !== root) recycleQuietly(remaining)
            }
        } finally {
            recycleQuietly(root)
        }

        val screenshotBase64 = if (includeScreenshot) {
            val captureHolder = ScreenCaptureService.holder
            val liveFrame = captureHolder.latestFrameBase64.value
            val frameAgeMs = System.currentTimeMillis() - captureHolder.lastFrameTimestampMs.value
            if (captureHolder.isCapturing.value && !liveFrame.isNullOrEmpty() && frameAgeMs in 0L until LIVE_FRAME_MAX_AGE_MS) {
                liveFrame
            } else {
                captureScreenshotBase64()
            }
        } else {
            null
        }
        val summary = buildSummary(rootPackage, lastActivityName, extractedNodes)

        return ScreenSnapshot(
            packageName = rootPackage,
            activityName = lastActivityName,
            width = screenWidth,
            height = screenHeight,
            timestampMs = System.currentTimeMillis(),
            nodes = extractedNodes,
            screenshotBase64 = screenshotBase64,
            summary = summary
        )
    }

    private suspend fun captureScreenshotBase64(): String? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            captureScreenshotApi30()
        } else {
            null
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun captureScreenshotApi30(): String? {
        return withTimeoutOrNull(SCREENSHOT_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                try {
                    takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        screenshotExecutor,
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshot: ScreenshotResult) {
                                var encoded: String? = null
                                val hardwareBuffer = screenshot.hardwareBuffer
                                var hardwareBitmap: Bitmap? = null
                                var softwareBitmap: Bitmap? = null
                                var scaledBitmap: Bitmap? = null
                                try {
                                    hardwareBitmap = Bitmap.wrapHardwareBuffer(
                                        hardwareBuffer,
                                        screenshot.colorSpace
                                    )
                                    if (hardwareBitmap != null) {
                                        softwareBitmap = hardwareBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                    }
                                    if (softwareBitmap != null) {
                                        val targetBitmap = if (softwareBitmap.width > MAX_SCREENSHOT_WIDTH_PX) {
                                            val ratio = MAX_SCREENSHOT_WIDTH_PX.toFloat() / softwareBitmap.width.toFloat()
                                            val targetHeight = (softwareBitmap.height * ratio).roundToInt().coerceAtLeast(1)
                                            scaledBitmap = Bitmap.createScaledBitmap(
                                                softwareBitmap,
                                                MAX_SCREENSHOT_WIDTH_PX,
                                                targetHeight,
                                                true
                                            )
                                            scaledBitmap
                                        } else {
                                            softwareBitmap
                                        }
                                        val output = ByteArrayOutputStream()
                                        targetBitmap.compress(Bitmap.CompressFormat.JPEG, SCREENSHOT_JPEG_QUALITY, output)
                                        encoded = Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
                                    }
                                } catch (t: Throwable) {
                                    Log.w(TAG, "Screenshot encoding failed: ${t.message}")
                                } finally {
                                    try {
                                        hardwareBuffer.close()
                                    } catch (_: Throwable) {
                                    }
                                    if (scaledBitmap != null && scaledBitmap !== softwareBitmap) {
                                        scaledBitmap.recycle()
                                    }
                                    softwareBitmap?.recycle()
                                    hardwareBitmap?.recycle()
                                }
                                if (encoded != null) {
                                    ScreenControllerHolder.setScreenshotError(null)
                                }
                                if (cont.isActive) cont.resume(encoded)
                            }

                            override fun onFailure(errorCode: Int) {
                                val reason = when (errorCode) {
                                    AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "No accessibility access for screenshot."
                                    AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "Screenshot throttled by Android (too frequent)."
                                    AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "Invalid display for screenshot."
                                    AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> "Android screenshot service error."
                                    else -> "Screenshot blocked or unavailable (code=$errorCode; protected FLAG_SECURE windows cannot be captured)."
                                }
                                ScreenControllerHolder.setScreenshotError(reason)
                                Log.w(TAG, "takeScreenshot failed with errorCode=$errorCode: $reason")
                                if (cont.isActive) cont.resume(null)
                            }
                        }
                    )
                } catch (t: Throwable) {
                    Log.w(TAG, "takeScreenshot threw: ${t.message}")
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private fun scaleDuration(baseMs: Long): Long {
        val speed = ScreenControllerHolder.actionSpeed.coerceIn(0.5f, 2.0f)
        return (baseMs / speed).toLong().coerceIn(80L, 1800L)
    }

    internal suspend fun tapInternal(x: Float, y: Float, label: String = ""): Boolean {
        val (cx, cy) = clampToScreen(x, y)
        ScreenControllerHolder.emitCursorFeedback(cx, cy, label)
        val path = Path().apply { moveTo(cx, cy) }
        return dispatchPathGesture(path, durationMs = scaleDuration(100L))
    }

    internal suspend fun longPressInternal(x: Float, y: Float, durationMs: Long): Boolean {
        val (cx, cy) = clampToScreen(x, y)
        ScreenControllerHolder.emitCursorFeedback(cx, cy, "Hold")
        val clampedDuration = scaleDuration(durationMs.coerceIn(300L, 1800L))
        val path = Path().apply { moveTo(cx, cy) }
        return dispatchPathGesture(path, durationMs = clampedDuration)
    }

    internal suspend fun swipeInternal(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long
    ): Boolean {
        val (sx, sy) = clampToScreen(x1, y1)
        val (ex, ey) = clampToScreen(x2, y2)
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        return dispatchPathGesture(path, durationMs = scaleDuration(durationMs.coerceIn(100L, 1800L)))
    }

    internal suspend fun scrollInternal(direction: String): Boolean {
        val (width, height) = getScreenDimensions()
        val w = if (width > 0) width.toFloat() else 1080f
        val h = if (height > 0) height.toFloat() else 2400f
        val midX = w * 0.5f
        val midY = h * 0.5f

        return when (direction.trim().lowercase()) {
            "down" -> swipeInternal(midX, h * 0.78f, midX, h * 0.25f, 380L)
            "up" -> swipeInternal(midX, h * 0.25f, midX, h * 0.78f, 380L)
            "right" -> swipeInternal(w * 0.80f, midY, w * 0.20f, midY, 350L)
            "left" -> swipeInternal(w * 0.20f, midY, w * 0.80f, midY, 350L)
            else -> false
        }
    }

    internal suspend fun clickNodeInternal(target: UiNodeInfo): Boolean {
        val root = obtainActiveRoot()
        var currentPkg = ""
        if (root != null) {
            try {
                currentPkg = root.packageName?.toString().orEmpty()
                val matched = findMatchingLiveNode(root, target)
                if (matched != null) {
                    val clicked = performClickUpTree(matched, root)
                    if (matched !== root) recycleQuietly(matched)
                    if (clicked) {
                        ScreenControllerHolder.emitCursorFeedback(target.centerX, target.centerY, target.text.ifBlank { target.contentDescription })
                        return true
                    }
                }
            } finally {
                recycleQuietly(root)
            }
        }
        // Refuse blind coordinate fallback if the foreground app changed or snapshot is stale.
        val pkgMismatch = target.packageName.isNotBlank() &&
            currentPkg.isNotBlank() &&
            currentPkg != target.packageName
        if (pkgMismatch || ScreenControllerHolder.isSnapshotStale(maxAgeMs = 8000L)) {
            Log.w(TAG, "Refusing stale fallback tap: targetPkg=${target.packageName}, currentPkg=$currentPkg")
            return false
        }
        return if (target.width > 0 && target.height > 0) {
            tapInternal(target.centerX, target.centerY, target.text.ifBlank { target.contentDescription })
        } else {
            false
        }
    }

    internal suspend fun clickTextInternal(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false

        val root = obtainActiveRoot() ?: return false
        var bestNode: AccessibilityNodeInfo? = null
        var bestScore = 0
        val bestBounds = Rect()

        try {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            val rect = Rect()

            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                var keepCurrent = false
                try {
                    for (i in 0 until current.childCount) {
                        current.getChild(i)?.let { queue.addLast(it) }
                    }
                    if (!current.isVisibleToUser) continue
                    val nodeText = current.text?.toString()?.trim().orEmpty()
                    val nodeDesc = current.contentDescription?.toString()?.trim().orEmpty()

                    val score = when {
                        nodeText.equals(trimmed, ignoreCase = true) -> 4
                        nodeDesc.equals(trimmed, ignoreCase = true) -> 3
                        nodeText.contains(trimmed, ignoreCase = true) -> 2
                        nodeDesc.contains(trimmed, ignoreCase = true) -> 1
                        else -> 0
                    }
                    if (score > bestScore) {
                        current.getBoundsInScreen(rect)
                        if (rect.width() > 0 && rect.height() > 0) {
                            if (bestNode != null && bestNode !== root) recycleQuietly(bestNode)
                            bestNode = current
                            bestScore = score
                            bestBounds.set(rect)
                            keepCurrent = true
                            if (score == 4) break
                        }
                    }
                } finally {
                    if (!keepCurrent && current !== root) recycleQuietly(current)
                }
            }

            while (queue.isNotEmpty()) {
                val remaining = queue.removeFirst()
                if (remaining !== root && remaining !== bestNode) recycleQuietly(remaining)
            }

            val found = bestNode ?: return false
            val clicked = performClickUpTree(found, root)
            if (found !== root) recycleQuietly(found)
            if (clicked) return true
        } finally {
            recycleQuietly(root)
        }

        return if (bestBounds.width() > 0 && bestBounds.height() > 0) {
            tapInternal(bestBounds.exactCenterX(), bestBounds.exactCenterY())
        } else {
            false
        }
    }

    internal suspend fun typeTextInternal(
        text: String,
        targetInfo: UiNodeInfo?,
        submit: Boolean
    ): Boolean {
        val root = obtainActiveRoot() ?: return false
        var targetNode: AccessibilityNodeInfo? = null
        var shouldRecycleTarget = false

        try {
            if (targetInfo != null) {
                targetNode = findMatchingLiveNode(root, targetInfo)
                shouldRecycleTarget = targetNode != null && targetNode !== root
                if (targetNode != null && !targetNode.isEditable) {
                    performClickUpTree(targetNode, root)
                    val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    if (focused != null) {
                        if (shouldRecycleTarget) recycleQuietly(targetNode)
                        targetNode = focused
                        shouldRecycleTarget = focused !== root
                    }
                }
            }

            if (targetNode == null) {
                targetNode = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                shouldRecycleTarget = targetNode != null && targetNode !== root
            }

            if (targetNode == null) {
                targetNode = findFirstEditableNode(root)
                shouldRecycleTarget = targetNode != null && targetNode !== root
            }

            val node = targetNode ?: return false

            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)

            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            var entered = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

            if (!entered) {
                entered = pasteViaClipboard(node, text)
            }

            if (entered && submit && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }

            return entered
        } finally {
            if (shouldRecycleTarget) recycleQuietly(targetNode)
            recycleQuietly(root)
        }
    }

    private suspend fun pasteViaClipboard(node: AccessibilityNodeInfo, text: String): Boolean {
        return withContext(Dispatchers.Main.immediate) {
            try {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    ?: return@withContext false
                val previousClip = runCatching { clipboard.primaryClip }.getOrNull()
                clipboard.setPrimaryClip(ClipData.newPlainText("ansu_input", text))
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val pasted = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                if (previousClip != null) {
                    delay(120L)
                    runCatching { clipboard.setPrimaryClip(previousClip) }
                }
                pasted
            } catch (t: Throwable) {
                Log.w(TAG, "Clipboard paste fallback failed: ${t.message}")
                false
            }
        }
    }

    internal fun performGlobalActionInternal(action: String): Boolean {
        val actionId = when (action.trim().lowercase().replace("-", "_").replace(" ", "_")) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents", "overview", "recent_apps" -> GLOBAL_ACTION_RECENTS
            "notifications", "notification_shade" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings", "quicksettings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "power", "power_dialog" -> GLOBAL_ACTION_POWER_DIALOG
            "lock_screen", "lockscreen", "lock" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN else return false
            }
            "screenshot", "take_screenshot" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_TAKE_SCREENSHOT else return false
            }
            "dismiss_notification_shade" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE else return false
            }
            else -> return false
        }
        return performGlobalAction(actionId)
    }

    private suspend fun dispatchPathGesture(path: Path, durationMs: Long): Boolean {
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(1L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        return withTimeoutOrNull(durationMs + GESTURE_TIMEOUT_BUFFER_MS) {
            suspendCancellableCoroutine { cont ->
                val dispatched = dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                    mainHandler
                )
                if (!dispatched && cont.isActive) {
                    cont.resume(false)
                }
            }
        } ?: false
    }

    private fun performClickUpTree(startNode: AccessibilityNodeInfo, root: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = startNode
        var depth = 0
        while (current != null && depth < MAX_PARENT_WALK) {
            val shouldRecycle = current !== startNode && current !== root
            try {
                if (current.isClickable && current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
                val parent = current.parent
                if (shouldRecycle) recycleQuietly(current)
                current = parent
                depth++
            } catch (_: Throwable) {
                if (shouldRecycle) recycleQuietly(current)
                return false
            }
        }
        if (current != null && current !== startNode && current !== root) {
            recycleQuietly(current)
        }
        return false
    }

    private fun findMatchingLiveNode(
        root: AccessibilityNodeInfo,
        target: UiNodeInfo
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        val rect = Rect()
        var bestMatch: AccessibilityNodeInfo? = null
        var bestScore = 0

        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            var keep = false
            try {
                for (i in 0 until current.childCount) {
                    current.getChild(i)?.let { queue.addLast(it) }
                }
                if (!current.isVisibleToUser) continue
                current.getBoundsInScreen(rect)

                val boundsDiff = abs(rect.left - target.left) +
                    abs(rect.top - target.top) +
                    abs(rect.right - target.right) +
                    abs(rect.bottom - target.bottom)

                if (boundsDiff > 24) continue

                var score = (24 - boundsDiff) + 1
                if (target.resourceId.isNotBlank() &&
                    current.viewIdResourceName == target.resourceId
                ) {
                    score += 30
                }
                if (target.className.isNotBlank() &&
                    current.className?.toString() == target.className
                ) {
                    score += 10
                }
                if (!target.isSensitive && target.text.isNotBlank() &&
                    current.text?.toString()?.trim() == target.text
                ) {
                    score += 20
                }
                if (target.isEditable && current.isEditable) {
                    score += 8
                }
                if (target.isClickable && current.isClickable) {
                    score += 5
                }

                if (score > bestScore) {
                    if (bestMatch != null && bestMatch !== root) recycleQuietly(bestMatch)
                    bestMatch = current
                    bestScore = score
                    keep = true
                }
            } finally {
                if (!keep && current !== root) recycleQuietly(current)
            }
        }

        while (queue.isNotEmpty()) {
            val rem = queue.removeFirst()
            if (rem !== root && rem !== bestMatch) recycleQuietly(rem)
        }
        return bestMatch
    }

    private fun findFirstEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            val shouldRecycle = current !== root
            if (current.isVisibleToUser && current.isEditable) {
                while (queue.isNotEmpty()) {
                    val rem = queue.removeFirst()
                    if (rem !== root) recycleQuietly(rem)
                }
                return current
            }
            for (i in 0 until current.childCount) {
                current.getChild(i)?.let { queue.addLast(it) }
            }
            if (shouldRecycle) recycleQuietly(current)
        }
        return null
    }

    private fun extractNearbyContext(node: AccessibilityNodeInfo): String {
        val parts = mutableListOf<String>()
        val labeledBy = try {
            node.labeledBy
        } catch (_: Throwable) {
            null
        }
        if (labeledBy != null) {
            try {
                labeledBy.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(parts::add)
                labeledBy.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(parts::add)
            } finally {
                recycleQuietly(labeledBy)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(parts::add)
        }
        return parts.joinToString(" ")
    }

    private fun obtainActiveRoot(): AccessibilityNodeInfo? {
        rootInActiveWindow?.let { return it }
        val winList = try {
            windows
        } catch (_: Throwable) {
            return null
        } ?: return null

        val activeWindow = winList.firstOrNull { it.isActive && it.isFocused }
            ?: winList.firstOrNull { it.isActive }
            ?: winList.firstOrNull()
        return activeWindow?.root
    }

    private fun getScreenDimensions(): Pair<Int, Int> {
        return try {
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = wm.currentWindowMetrics.bounds
                bounds.width() to bounds.height()
            } else {
                val dm = resources.displayMetrics
                dm.widthPixels to dm.heightPixels
            }
        } catch (_: Throwable) {
            val dm = resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun clampToScreen(x: Float, y: Float): Pair<Float, Float> {
        val (w, h) = getScreenDimensions()
        val cx = if (w > 0) x.coerceIn(0f, (w - 1).toFloat()) else x.coerceAtLeast(0f)
        val cy = if (h > 0) y.coerceIn(0f, (h - 1).toFloat()) else y.coerceAtLeast(0f)
        return cx to cy
    }

    private fun buildSummary(
        packageName: String,
        activityName: String,
        nodes: List<UiNodeInfo>
    ): String {
        val sb = StringBuilder()
        sb.append("App: ").append(packageName.ifBlank { "unknown" })
        if (activityName.isNotBlank()) {
            sb.append(" (").append(activityName.substringAfterLast('.')).append(')')
        }
        sb.append(" | Nodes: ").append(nodes.size).append('\n')

        val maxLines = minOf(nodes.size, MAX_SUMMARY_LINES)
        for (i in 0 until maxLines) {
            val n = nodes[i]
            val label = when {
                n.text.isNotBlank() -> n.text
                n.contentDescription.isNotBlank() -> n.contentDescription
                n.resourceId.isNotBlank() -> n.resourceId.substringAfterLast('/')
                else -> n.className.substringAfterLast('.')
            }.replace('\n', ' ').take(80)

            val flags = buildList {
                if (n.isClickable) add("click")
                if (n.isEditable) add("edit")
                if (n.isScrollable) add("scroll")
                if (n.isChecked) add("checked")
                if (n.isPassword) add("pwd")
                if (n.isSensitive) add("sensitive")
            }

            sb.append('[').append(n.index).append("] ")
            sb.append(n.className.substringAfterLast('.').ifBlank { "View" })
            if (label.isNotBlank()) sb.append(" \"").append(label).append('"')
            if (flags.isNotEmpty()) sb.append(" (").append(flags.joinToString(",")).append(')')
            sb.append('\n')
        }
        if (nodes.size > MAX_SUMMARY_LINES) {
            sb.append("... (+").append(nodes.size - MAX_SUMMARY_LINES).append(" more nodes)")
        }
        return sb.toString().trim()
    }

    private fun recycleQuietly(node: AccessibilityNodeInfo?) {
        if (node != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            try {
                @Suppress("DEPRECATION")
                node.recycle()
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        private const val TAG = "AnsuA11yService"
        private const val MAX_NODES = 150
        private const val MAX_SUMMARY_LINES = 80
        private const val MIN_NODE_SIZE_PX = 4
        private const val MAX_PARENT_WALK = 6
        private const val MAX_SCREENSHOT_WIDTH_PX = 720
        private const val SCREENSHOT_JPEG_QUALITY = 65
        private const val SCREENSHOT_TIMEOUT_MS = 5000L
        private const val LIVE_FRAME_MAX_AGE_MS = 5000L
        private const val GESTURE_TIMEOUT_BUFFER_MS = 2500L

        val controller: ScreenController
            get() = ScreenControllerHolder
    }
}
