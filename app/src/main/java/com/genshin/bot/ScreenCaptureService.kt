package com.genshin.bot

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Display

/**
 * Soi màu nút Q bằng MediaProjection.
 *
 * Quy ước luồng: mọi thay đổi vòng đời (tạo/hủy projection, virtual display, reader) chỉ chạy trên
 * main thread. Thread "GenshinCaptureThread" chỉ nhận frame và đổi [latestImage] dưới [frameLock].
 * Khung chụp được thu gọn (tối đa [MAX_CAPTURE_LONG_EDGE], số chẵn, maxImages=2) để tiết kiệm RAM
 * và tránh tích lũy buffer khi treo 6-8 tiếng.
 */
class ScreenCaptureService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var mediaProjection: MediaProjection? = null
    @Volatile
    private var stoppingIntentionally = false
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private val frameLock = Any()
    private var latestImage: Image? = null
    private var latestFrameAtMs = 0L

    // Kích thước màn hình (không phải kích thước khung chụp) tại thời điểm tạo reader gần nhất.
    @Volatile
    private var screenWidth = 0

    @Volatile
    private var screenHeight = 0

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY || mediaProjection == null) return
            val (w, h) = ScreenMetrics.realSize(this@ScreenCaptureService)
            if (w > 1 && h > 1 && (w != screenWidth || h != screenHeight)) {
                resizeCaptureSafely(w, h)
            }
        }
    }

    // Đăng ký trên main handler để onStop không đua với onStartCommand/onDestroy.
    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            val revokedBySystem = !stoppingIntentionally && mediaProjection != null
            shutdown()
            onProjectionStopped?.invoke(revokedBySystem)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        (getSystemService(DISPLAY_SERVICE) as? DisplayManager)
            ?.registerDisplayListener(displayListener, mainHandler)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }

        if (intent?.action != ACTION_START) {
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultData == null || resultCode != Activity.RESULT_OK) {
            shutdown()
            return START_NOT_STICKY
        }

        val started = runCatching {
            val notif = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        }.isSuccess
        if (!started) {
            shutdown()
            return START_NOT_STICKY
        }

        releaseAll()
        stoppingIntentionally = false

        // Android 14: token chỉ dùng được 1 lần, có thể ném SecurityException.
        val projection = runCatching {
            val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            mgr?.getMediaProjection(resultCode, resultData)
        }.getOrNull()
        if (projection == null) {
            shutdown()
            return START_NOT_STICKY
        }
        mediaProjection = projection

        val thread = HandlerThread("GenshinCaptureThread").apply { start() }
        captureThread = thread
        captureHandler = Handler(thread.looper)

        // Bắt buộc đăng ký callback trước khi createVirtualDisplay (Android 14+).
        runCatching { projection.registerCallback(projectionCallback, mainHandler) }

        val (w, h) = ScreenMetrics.realSize(this)
        if (!resizeCaptureSafely(w, h)) {
            shutdown()
        }
        return START_NOT_STICKY
    }

    /** Trả về false nếu không dựng được khung chụp; tài nguyên dở dang đã được dọn. */
    private fun resizeCaptureSafely(width: Int, height: Int): Boolean {
        if (width <= 1 || height <= 1) return false
        return try {
            createOrResizeCapture(width, height)
            true
        } catch (_: Exception) {
            releaseAll()
            false
        }
    }

    private fun createOrResizeCapture(width: Int, height: Int) {
        val projection = mediaProjection ?: return
        val handler = captureHandler ?: return
        val (capW, capH) = computeCaptureDimensions(width, height)
        if (capW <= 1 || capH <= 1) return
        val dpi = resources.displayMetrics.densityDpi

        val newReader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, MAX_READER_IMAGES)
        newReader.setOnImageAvailableListener({ reader ->
            val img = runCatching { reader.acquireLatestImage() }.getOrNull()
                ?: return@setOnImageAvailableListener
            var handedOff = false
            try {
                synchronized(frameLock) {
                    if (reader !== imageReader) {
                        return@setOnImageAvailableListener
                    }
                    runCatching { latestImage?.close() }
                    latestImage = img
                    latestFrameAtMs = SystemClock.elapsedRealtime()
                    handedOff = true
                }
            } finally {
                if (!handedOff) {
                    runCatching { img.close() }
                }
            }
        }, handler)

        val oldReader: ImageReader?
        synchronized(frameLock) {
            oldReader = imageReader
            runCatching { latestImage?.close() }
            latestImage = null
            latestFrameAtMs = 0L
            imageReader = newReader
            screenWidth = width
            screenHeight = height
        }

        var attached = false
        try {
            val vd = virtualDisplay
            if (vd == null) {
                virtualDisplay = projection.createVirtualDisplay(
                    "GenshinColorCapture",
                    capW,
                    capH,
                    dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    newReader.surface,
                    null,
                    handler
                )
            } else {
                vd.resize(capW, capH, dpi)
                vd.surface = newReader.surface
            }
            attached = true
        } finally {
            if (!attached) {
                synchronized(frameLock) {
                    if (imageReader === newReader) {
                        runCatching { latestImage?.close() }
                        latestImage = null
                        latestFrameAtMs = 0L
                        imageReader = null
                        screenWidth = 0
                        screenHeight = 0
                    }
                }
                runCatching { newReader.setOnImageAvailableListener(null, null) }
                runCatching { newReader.close() }
            }
            if (oldReader != null && oldReader !== newReader) {
                runCatching { oldReader.setOnImageAvailableListener(null, null) }
                runCatching { oldReader.close() }
            }
        }
    }

    fun inspectBurst(
        qBtnX: Float,
        qBtnY: Float,
        learned: LearnedBurstSample? = null
    ): BurstCheckResult? {
        if (mediaProjection == null) return null
        val (w, h) = ScreenMetrics.realSize(this)
        if (w > 1 && h > 1 && (w != screenWidth || h != screenHeight)) {
            mainHandler.post {
                if (mediaProjection != null && (w != screenWidth || h != screenHeight)) {
                    resizeCaptureSafely(w, h)
                }
            }
            return null
        }
        return synchronized(frameLock) {
            val img = latestImage ?: return@synchronized null
            if (latestFrameAtMs > 0L && (SystemClock.elapsedRealtime() - latestFrameAtMs) > MAX_FRAME_AGE_MS) {
                return@synchronized null
            }
            runCatching {
                val thresholds = BurstThresholdsStore.get(this)
                PixelColorSampler.checkBurstReady(
                    img,
                    qBtnX,
                    qBtnY,
                    thresholds = thresholds,
                    sampleRadiusPx = SAMPLE_RADIUS_PX,
                    learned = learned
                )
            }.getOrNull()
        }
    }

    /** Chụp mẫu thô (HSV tâm + 8 điểm vòng viền + RGB) tại nút Q để học màu 1 chạm. */
    fun captureBurstSample(qBtnX: Float, qBtnY: Float): BurstMeasurement? {
        if (mediaProjection == null) return null
        val (w, h) = ScreenMetrics.realSize(this)
        if (w > 1 && h > 1 && (w != screenWidth || h != screenHeight)) {
            mainHandler.post {
                if (mediaProjection != null && (w != screenWidth || h != screenHeight)) {
                    resizeCaptureSafely(w, h)
                }
            }
            return null
        }
        return synchronized(frameLock) {
            val img = latestImage ?: return@synchronized null
            if (latestFrameAtMs > 0L && (SystemClock.elapsedRealtime() - latestFrameAtMs) > MAX_FRAME_AGE_MS) {
                return@synchronized null
            }
            runCatching {
                PixelColorSampler.measureBurst(img, qBtnX, qBtnY, sampleRadiusPx = SAMPLE_RADIUS_PX)
            }.getOrNull()
        }
    }

    fun hasActiveProjection(): Boolean = mediaProjection != null

    /**
     * Cắt trực tiếp vùng ROI nhỏ từ [latestImage] dưới [frameLock] (không cấp phát Bitmap toàn màn hình).
     * Người gọi bắt buộc gọi `bitmap.recycle()` sau khi xử lý xong.
     */
    fun cropRoiBitmap(
        leftPct: Float,
        topPct: Float,
        rightPct: Float,
        bottomPct: Float
    ): Bitmap? {
        if (mediaProjection == null) return null
        val (w, h) = ScreenMetrics.realSize(this)
        if (w > 1 && h > 1 && (w != screenWidth || h != screenHeight)) {
            mainHandler.post {
                if (mediaProjection != null && (w != screenWidth || h != screenHeight)) {
                    resizeCaptureSafely(w, h)
                }
            }
            return null
        }
        return synchronized(frameLock) {
            val img = latestImage ?: return@synchronized null
            if (latestFrameAtMs > 0L && (SystemClock.elapsedRealtime() - latestFrameAtMs) > MAX_FRAME_AGE_MS) {
                return@synchronized null
            }
            runCatching {
                val plane = img.planes.firstOrNull() ?: return@runCatching null
                val buffer = plane.buffer ?: return@runCatching null
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val imgW = img.width
                val imgH = img.height
                if (imgW <= 2 || imgH <= 2 || pixelStride < 4 || rowStride < imgW * pixelStride) {
                    return@runCatching null
                }
                val l = (imgW * leftPct.coerceIn(0f, 1f)).toInt().coerceIn(0, imgW - 2)
                val t = (imgH * topPct.coerceIn(0f, 1f)).toInt().coerceIn(0, imgH - 2)
                val r = (imgW * rightPct.coerceIn(0f, 1f)).toInt().coerceIn(l + 1, imgW)
                val b = (imgH * bottomPct.coerceIn(0f, 1f)).toInt().coerceIn(t + 1, imgH)
                val cropW = (r - l).coerceAtLeast(1)
                val cropH = (b - t).coerceAtLeast(1)
                val limit = buffer.limit()
                val pixels = IntArray(cropW * cropH)
                var dstIdx = 0
                for (y in t until b) {
                    var offset = y * rowStride + l * pixelStride
                    for (x in 0 until cropW) {
                        if (offset >= 0 && offset + 3 < limit) {
                            val red = buffer.get(offset).toInt() and 0xFF
                            val green = buffer.get(offset + 1).toInt() and 0xFF
                            val blue = buffer.get(offset + 2).toInt() and 0xFF
                            val alpha = buffer.get(offset + 3).toInt() and 0xFF
                            pixels[dstIdx] = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
                        }
                        dstIdx++
                        offset += pixelStride
                    }
                }
                Bitmap.createBitmap(pixels, cropW, cropH, Bitmap.Config.ARGB_8888)
            }.getOrNull()
        }
    }

    fun isBurstReady(qBtnX: Float, qBtnY: Float, learned: LearnedBurstSample? = null): Boolean {
        return inspectBurst(qBtnX, qBtnY, learned)?.ready == true
    }

    /** Dừng soi màu, nhả MediaProjection và tắt thông báo. An toàn khi gọi nhiều lần từ bất kỳ thread nào. */
    fun shutdown() {
        stoppingIntentionally = true
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { shutdown() }
            return
        }
        releaseAll()
        stopForegroundCompat()
        stopSelf()
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, ScreenCaptureService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, applicationInfo.icon),
            "Tắt soi Q",
            stopPending
        ).build()

        val mgr = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "GenshinBot Soi Màu",
                NotificationManager.IMPORTANCE_LOW
            )
            mgr.createNotificationChannel(channel)
            return Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("GenshinBot đang soi trạng thái nút Q")
                .setSmallIcon(applicationInfo.icon)
                .addAction(stopAction)
                .setOngoing(true)
                .build()
        }
        @Suppress("DEPRECATION")
        return Notification.Builder(this)
            .setContentTitle("GenshinBot đang soi trạng thái nút Q")
            .setSmallIcon(applicationInfo.icon)
            .addAction(stopAction)
            .build()
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
    }

    private fun releaseAll() {
        // Nhả VirtualDisplay TRƯỚC khi đóng ImageReader để tránh lỗi BufferQueue trên máy OEM.
        runCatching { virtualDisplay?.surface = null }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null

        synchronized(frameLock) {
            runCatching { latestImage?.close() }
            latestImage = null
            latestFrameAtMs = 0L
            runCatching { imageReader?.setOnImageAvailableListener(null, null) }
            runCatching { imageReader?.close() }
            imageReader = null
        }

        runCatching { mediaProjection?.unregisterCallback(projectionCallback) }
        runCatching { mediaProjection?.stop() }
        mediaProjection = null

        captureHandler?.removeCallbacksAndMessages(null)
        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
        screenWidth = 0
        screenHeight = 0
    }

    override fun onDestroy() {
        (getSystemService(DISPLAY_SERVICE) as? DisplayManager)?.unregisterDisplayListener(displayListener)
        releaseAll()
        stopForegroundCompat()
        mainHandler.removeCallbacksAndMessages(null)
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.genshin.bot.CAPTURE_START"
        const val ACTION_STOP = "com.genshin.bot.CAPTURE_STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "genshin_bot_capture"
        private const val NOTIF_ID = 7201

        private const val CAPTURE_SCALE = 0.5f
        const val MAX_CAPTURE_LONG_EDGE = 960
        private const val MAX_READER_IMAGES = 2
        private const val SAMPLE_RADIUS_PX = 1
        private const val MAX_FRAME_AGE_MS = 30_000L

        @Volatile
        var instance: ScreenCaptureService? = null

        @Volatile
        var onProjectionStopped: ((revokedBySystem: Boolean) -> Unit)? = null

        fun computeCaptureDimensions(
            rawWidth: Int,
            rawHeight: Int,
            maxLongEdge: Int = MAX_CAPTURE_LONG_EDGE,
            scale: Float = CAPTURE_SCALE
        ): Pair<Int, Int> {
            if (rawWidth <= 1 || rawHeight <= 1) return 0 to 0
            val safeScale = scale.coerceIn(0.1f, 1.0f)
            var w = (rawWidth * safeScale).toInt()
            var h = (rawHeight * safeScale).toInt()
            val cap = maxLongEdge.coerceAtLeast(64)
            val longest = maxOf(w, h)
            if (longest > cap) {
                val ratio = cap.toFloat() / longest.toFloat()
                w = (w * ratio).toInt()
                h = (h * ratio).toInt()
            }
            return evenAtLeast2(w) to evenAtLeast2(h)
        }

        private fun evenAtLeast2(v: Int): Int {
            val clamped = v.coerceAtLeast(2)
            return if (clamped % 2 == 0) clamped else clamped - 1
        }
    }
}
