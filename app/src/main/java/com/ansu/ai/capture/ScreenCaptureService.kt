package com.ansu.ai.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.Base64
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.ansu.ai.core.model.ScreenCaptureProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/**
 * In-memory holder exposing continuous MediaProjection screen frames without touching disk.
 */
object ScreenCaptureHolder : ScreenCaptureProvider {

    private val _isCapturing = MutableStateFlow(false)
    override val isCapturing: StateFlow<Boolean> = _isCapturing.asStateFlow()

    private val _latestFrameBase64 = MutableStateFlow<String?>(null)
    override val latestFrameBase64: StateFlow<String?> = _latestFrameBase64.asStateFlow()

    private val _lastFrameTimestampMs = MutableStateFlow(0L)
    override val lastFrameTimestampMs: StateFlow<Long> = _lastFrameTimestampMs.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    @Volatile
    var intervalMs: Long = ScreenCaptureService.DEFAULT_INTERVAL_MS
        private set

    @Volatile
    var highDetail: Boolean = false
        private set

    @Volatile
    private var serviceInstance: ScreenCaptureService? = null

    fun updateInterval(ms: Long) {
        intervalMs = ms.coerceIn(ScreenCaptureService.MIN_INTERVAL_MS, ScreenCaptureService.MAX_INTERVAL_MS)
    }

    fun setHighDetail(enabled: Boolean) {
        highDetail = enabled
    }

    internal fun touchFrameTimestamp(timestampMs: Long) {
        _lastFrameTimestampMs.value = timestampMs
    }

    internal fun attach(service: ScreenCaptureService) {
        serviceInstance = service
        _lastError.value = null
    }

    internal fun detach(service: ScreenCaptureService) {
        if (serviceInstance === service) {
            serviceInstance = null
            _isCapturing.value = false
            _latestFrameBase64.value = null
            _lastFrameTimestampMs.value = 0L
        }
    }

    internal fun setCapturing(capturing: Boolean) {
        _isCapturing.value = capturing
        if (!capturing) {
            _latestFrameBase64.value = null
            _lastFrameTimestampMs.value = 0L
        }
    }

    internal fun publishFrame(base64Jpeg: String, timestampMs: Long) {
        _latestFrameBase64.value = base64Jpeg
        _lastFrameTimestampMs.value = timestampMs
        _lastError.value = null
    }

    internal fun setError(message: String?) {
        _lastError.value = message
    }

    override fun stopCapture() {
        val svc = serviceInstance
        if (svc != null) {
            svc.requestStop()
        } else {
            _isCapturing.value = false
            _latestFrameBase64.value = null
            _lastFrameTimestampMs.value = 0L
        }
    }
}

/**
 * Foreground service running Android MediaProjection continuous capture into an in-memory
 * throttled JPEG frame buffer (max 720px wide, quality 60, Base64 NO_WRAP).
 */
class ScreenCaptureService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    @Volatile
    private var lastCaptureAttemptMs: Long = 0L

    @Volatile
    private var isTearingDown: Boolean = false

    private var reusablePaddedBitmap: Bitmap? = null
    private val reusableJpegStream = ByteArrayOutputStream(32 * 1024)
    private var lastFrameFingerprint: Long = 0L

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection stopped by user or system")
            mainHandler.post {
                stopAndRelease(stopService = true)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        ScreenCaptureHolder.attach(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopAndRelease(stopService = true)
            return START_NOT_STICKY
        }

        if (intent != null && intent.hasExtra(EXTRA_INTERVAL_MS)) {
            ScreenCaptureHolder.updateInterval(
                intent.getLongExtra(EXTRA_INTERVAL_MS, DEFAULT_INTERVAL_MS)
            )
        }

        // Android 14+ requires startForeground(mediaProjection) BEFORE calling getMediaProjection().
        val fgStarted = startForegroundSafe()
        if (!fgStarted) {
            ScreenCaptureHolder.setError("Could not start screen-capture foreground service.")
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val resultData = intent?.extractResultData()

        if (resultCode == Int.MIN_VALUE || resultData == null) {
            ScreenCaptureHolder.setError("Missing MediaProjection permission result data.")
            stopAndRelease(stopService = true)
            return START_NOT_STICKY
        }

        startProjectionCapture(resultCode, resultData)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopAndRelease(stopService = false)
        ScreenCaptureHolder.detach(this)
        super.onDestroy()
    }

    internal fun requestStop() {
        mainHandler.post {
            stopAndRelease(stopService = true)
        }
    }

    private fun startForegroundSafe(): Boolean {
        val notification = buildNotification()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to enter mediaProjection foreground state: ${t.message}")
            ScreenCaptureHolder.setError("Foreground start failed: ${t.message ?: t.javaClass.simpleName}")
            false
        }
    }

    private fun startProjectionCapture(resultCode: Int, data: Intent) {
        tearDownProjectionResources()
        isTearingDown = false

        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (projectionManager == null) {
            ScreenCaptureHolder.setError("MediaProjectionManager is unavailable on this device.")
            stopAndRelease(stopService = true)
            return
        }

        val projection = try {
            projectionManager.getMediaProjection(resultCode, data)
        } catch (t: Throwable) {
            Log.e(TAG, "getMediaProjection failed: ${t.message}")
            ScreenCaptureHolder.setError("Could not obtain screen capture projection: ${t.message}")
            null
        }

        if (projection == null) {
            stopAndRelease(stopService = true)
            return
        }

        mediaProjection = projection
        projection.registerCallback(projectionCallback, mainHandler)

        val (rawWidth, rawHeight, densityDpi) = getDisplayMetricsInfo()
        val (captureWidth, captureHeight) = computeScaledDimensions(rawWidth, rawHeight)

        val thread = HandlerThread("AnsuScreenCapture").apply { start() }
        val handler = Handler(thread.looper)
        captureThread = thread
        captureHandler = handler

        val reader = ImageReader.newInstance(
            captureWidth,
            captureHeight,
            PixelFormat.RGBA_8888,
            2
        )
        imageReader = reader
        lastCaptureAttemptMs = 0L

        reader.setOnImageAvailableListener({ ir ->
            processAvailableImage(ir)
        }, handler)

        val display = try {
            projection.createVirtualDisplay(
                VIRTUAL_DISPLAY_NAME,
                captureWidth,
                captureHeight,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler
            )
        } catch (t: Throwable) {
            Log.e(TAG, "createVirtualDisplay failed: ${t.message}")
            ScreenCaptureHolder.setError("Could not create virtual display: ${t.message}")
            null
        }

        if (display == null) {
            stopAndRelease(stopService = true)
            return
        }

        virtualDisplay = display
        ScreenCaptureHolder.setCapturing(true)
        Log.i(TAG, "ScreenCaptureService streaming at ${captureWidth}x$captureHeight (interval=${ScreenCaptureHolder.intervalMs}ms)")
    }

    private fun processAvailableImage(reader: ImageReader) {
        if (isTearingDown) return

        val image = try {
            reader.acquireLatestImage()
        } catch (_: Throwable) {
            null
        } ?: return

        var croppedBitmap: Bitmap? = null
        var scaledBitmap: Bitmap? = null

        try {
            val now = System.currentTimeMillis()
            val minInterval = ScreenCaptureHolder.intervalMs
            if (lastCaptureAttemptMs > 0L && (now - lastCaptureAttemptMs) < minInterval) {
                return
            }
            lastCaptureAttemptMs = now

            val planes = image.planes
            if (planes.isEmpty()) return
            val plane = planes[0]
            val buffer = plane.buffer ?: return
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            if (pixelStride <= 0 || rowStride <= 0) return

            val width = image.width
            val height = image.height
            if (width <= 0 || height <= 0) return

            // Skip bitmap allocation and JPEG encoding when the raw frame fingerprint is unchanged.
            buffer.rewind()
            val fingerprint = computeBufferFingerprint(buffer)
            if (fingerprint != 0L && fingerprint == lastFrameFingerprint && !ScreenCaptureHolder.latestFrameBase64.value.isNullOrBlank()) {
                ScreenCaptureHolder.touchFrameTimestamp(now)
                com.ansu.ai.core.metrics.RuntimeMetrics.recordFrameSkippedStatic()
                return
            }

            val encodeStartMs = System.currentTimeMillis()
            val rowPadding = (rowStride - pixelStride * width).coerceAtLeast(0)
            val paddedWidth = width + (rowPadding / pixelStride)

            val reusable = reusablePaddedBitmap
            val paddedBitmap = if (reusable != null && !reusable.isRecycled && reusable.width == paddedWidth && reusable.height == height) {
                reusable
            } else {
                reusable?.takeIf { !it.isRecycled }?.recycle()
                Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888).also {
                    reusablePaddedBitmap = it
                }
            }
            buffer.rewind()
            paddedBitmap.copyPixelsFromBuffer(buffer)

            val unpaddedBitmap = if (paddedWidth != width) {
                croppedBitmap = Bitmap.createBitmap(paddedBitmap, 0, 0, width, height)
                croppedBitmap
            } else {
                paddedBitmap
            }

            val targetMaxWidth = if (ScreenCaptureHolder.highDetail) HIGH_DETAIL_WIDTH_PX else FAST_CAPTURE_WIDTH_PX
            val jpegQuality = if (ScreenCaptureHolder.highDetail) HIGH_DETAIL_JPEG_QUALITY else FAST_JPEG_QUALITY

            val finalBitmap = if (unpaddedBitmap.width > targetMaxWidth) {
                val ratio = targetMaxWidth.toFloat() / unpaddedBitmap.width.toFloat()
                val targetHeight = (unpaddedBitmap.height * ratio).roundToInt().coerceAtLeast(1)
                scaledBitmap = Bitmap.createScaledBitmap(
                    unpaddedBitmap,
                    targetMaxWidth,
                    targetHeight,
                    true
                )
                scaledBitmap
            } else {
                unpaddedBitmap
            }

            reusableJpegStream.reset()
            finalBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, reusableJpegStream)
            val encoded = Base64.encodeToString(reusableJpegStream.toByteArray(), Base64.NO_WRAP)

            // Keep frame strictly in RAM — never persisted to disk.
            if (!isTearingDown) {
                lastFrameFingerprint = fingerprint
                ScreenCaptureHolder.publishFrame(encoded, now)
                com.ansu.ai.core.metrics.RuntimeMetrics.recordCapture(
                    (System.currentTimeMillis() - encodeStartMs).coerceAtLeast(0L)
                )
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Frame encoding failed: ${t.message}")
        } finally {
            try {
                image.close()
            } catch (_: Throwable) {
            }
            try {
                scaledBitmap?.takeIf { it !== reusablePaddedBitmap && !it.isRecycled }?.recycle()
                croppedBitmap?.takeIf { it !== reusablePaddedBitmap && !it.isRecycled }?.recycle()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Fast 64-sample FNV-1a hash over the raw RGBA ByteBuffer to detect unchanged frames
     * before allocating any Bitmaps or running JPEG compression.
     */
    private fun computeBufferFingerprint(buffer: java.nio.ByteBuffer): Long {
        val limit = buffer.limit()
        if (limit <= 0) return 0L
        var hash = -0x340d631b7bdddcdbL // FNV offset basis
        val step = (limit / 64).coerceAtLeast(1)
        var pos = 0
        while (pos < limit) {
            hash = hash xor (buffer.get(pos).toLong() and 0xFFL)
            hash *= 0x100000001b3L // FNV prime
            pos += step
        }
        return hash
    }

    private fun stopAndRelease(stopService: Boolean) {
        if (isTearingDown && !stopService) return
        isTearingDown = true

        tearDownProjectionResources()
        ScreenCaptureHolder.setCapturing(false)

        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }

        if (stopService) {
            stopSelf()
        }
    }

    private fun tearDownProjectionResources() {
        try {
            imageReader?.setOnImageAvailableListener(null, null)
        } catch (_: Throwable) {
        }
        try {
            virtualDisplay?.release()
        } catch (_: Throwable) {
        }
        virtualDisplay = null

        try {
            imageReader?.close()
        } catch (_: Throwable) {
        }
        imageReader = null

        try {
            reusablePaddedBitmap?.takeIf { !it.isRecycled }?.recycle()
        } catch (_: Throwable) {
        }
        reusablePaddedBitmap = null
        lastFrameFingerprint = 0L

        val proj = mediaProjection
        mediaProjection = null
        if (proj != null) {
            try {
                proj.unregisterCallback(projectionCallback)
            } catch (_: Throwable) {
            }
            try {
                proj.stop()
            } catch (_: Throwable) {
            }
        }

        val thread = captureThread
        captureThread = null
        captureHandler = null
        if (thread != null) {
            try {
                thread.quitSafely()
            } catch (_: Throwable) {
            }
        }
    }

    private fun getDisplayMetricsInfo(): Triple<Int, Int, Int> {
        val densityDpi = resources.displayMetrics.densityDpi.coerceAtLeast(DisplayMetrics.DENSITY_DEFAULT)
        return try {
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = wm.currentWindowMetrics.bounds
                Triple(bounds.width().coerceAtLeast(1), bounds.height().coerceAtLeast(1), densityDpi)
            } else {
                val dm = resources.displayMetrics
                Triple(dm.widthPixels.coerceAtLeast(1), dm.heightPixels.coerceAtLeast(1), densityDpi)
            }
        } catch (_: Throwable) {
            val dm = resources.displayMetrics
            Triple(dm.widthPixels.coerceAtLeast(1), dm.heightPixels.coerceAtLeast(1), densityDpi)
        }
    }

    private fun computeScaledDimensions(rawWidth: Int, rawHeight: Int): Pair<Int, Int> {
        val maxWidth = if (ScreenCaptureHolder.highDetail) HIGH_DETAIL_WIDTH_PX else FAST_CAPTURE_WIDTH_PX
        if (rawWidth <= maxWidth) {
            return makeEven(rawWidth) to makeEven(rawHeight)
        }
        val ratio = maxWidth.toFloat() / rawWidth.toFloat()
        val targetHeight = (rawHeight * ratio).roundToInt().coerceAtLeast(2)
        return makeEven(maxWidth) to makeEven(targetHeight)
    }

    private fun makeEven(value: Int): Int {
        val safe = value.coerceAtLeast(2)
        return if (safe % 2 == 0) safe else safe - 1
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val existing = nm.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Live Screen Watch",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "In-memory screen watching for Ansu AI (never saved to disk)."
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Ansu AI is watching screen")
            .setContentText("Frames stay in memory only. Tap Stop to end.")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSilent(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPendingIntent)
            .build()
    }

    private fun Intent.extractResultData(): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(EXTRA_RESULT_DATA)
        }
    }

    companion object {
        private const val TAG = "ScreenCaptureService"
        private const val CHANNEL_ID = "ansu_capture_channel"
        private const val NOTIFICATION_ID = 4202
        private const val VIRTUAL_DISPLAY_NAME = "AnsuLiveScreen"

        const val ACTION_START = "com.ansu.ai.capture.ACTION_START"
        const val ACTION_STOP = "com.ansu.ai.capture.ACTION_STOP"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_INTERVAL_MS = "extra_interval_ms"

        const val DEFAULT_INTERVAL_MS = 1200L
        const val MIN_INTERVAL_MS = 500L
        const val MAX_INTERVAL_MS = 5000L
        private const val FAST_CAPTURE_WIDTH_PX = 540
        private const val FAST_JPEG_QUALITY = 55
        private const val HIGH_DETAIL_WIDTH_PX = 720
        private const val HIGH_DETAIL_JPEG_QUALITY = 65

        val holder: ScreenCaptureProvider = ScreenCaptureHolder

        fun start(
            context: Context,
            resultCode: Int,
            data: Intent,
            intervalMs: Long = DEFAULT_INTERVAL_MS
        ): Boolean {
            ScreenCaptureHolder.updateInterval(intervalMs)
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
                putExtra(EXTRA_INTERVAL_MS, intervalMs)
            }
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (t: Throwable) {
                Log.e(TAG, "Unable to start ScreenCaptureService: ${t.message}")
                ScreenCaptureHolder.setError("Could not start screen capture: ${t.message}")
                false
            }
        }

        fun stop(context: Context) {
            ScreenCaptureHolder.stopCapture()
            try {
                context.stopService(Intent(context, ScreenCaptureService::class.java))
            } catch (_: Throwable) {
            }
        }

        fun updateInterval(intervalMs: Long) {
            ScreenCaptureHolder.updateInterval(intervalMs)
        }
    }
}
