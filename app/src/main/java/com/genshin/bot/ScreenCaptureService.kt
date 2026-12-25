package com.genshin.bot

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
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
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import android.view.WindowManager

class ScreenCaptureService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private val frameLock = Any()
    private var latestImage: Image? = null
    private var latestFrameAtMs = 0L
    @Volatile
    private var captureWidth = 0
    @Volatile
    private var captureHeight = 0
    @Volatile
    private var rawDisplayWidth = 0
    @Volatile
    private var rawDisplayHeight = 0

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY || mediaProjection == null) return
            val (w, h, dpi) = getCurrentDisplaySpec()
            if (w > 1 && h > 1 && (w != rawDisplayWidth || h != rawDisplayHeight)) {
                scheduleCaptureResize(w, h, dpi)
            }
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            shutdown()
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

        if (intent?.action == ACTION_START) {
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

            val notif = buildNotification()
            val foregroundOk = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIF_ID,
                        notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    )
                } else {
                    startForeground(NOTIF_ID, notif)
                }
                true
            }.getOrDefault(false)
            if (!foregroundOk) {
                stopSelf()
                return START_NOT_STICKY
            }

            releaseAll()

            val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            val projection = runCatching {
                mgr?.getMediaProjection(resultCode, resultData)
            }.getOrNull()
            if (projection == null) {
                shutdown()
                return START_NOT_STICKY
            }
            mediaProjection = projection

            val thread = HandlerThread("GenshinCaptureThread").apply { start() }
            captureThread = thread
            val handler = Handler(thread.looper)
            captureHandler = handler

            runCatching { projection.registerCallback(projectionCallback, mainHandler) }

            val (w, h, dpi) = getCurrentDisplaySpec()
            if (w > 1 && h > 1) {
                scheduleCaptureResize(w, h, dpi)
            }
        }

        return START_NOT_STICKY
    }

    fun shutdown() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { shutdown() }
            return
        }
        releaseAll()
        stopForegroundCompat()
        stopSelf()
    }

    private fun scheduleCaptureResize(rawW: Int, rawH: Int, dpi: Int) {
        val handler = captureHandler ?: return
        handler.post {
            createOrResizeCapture(rawW, rawH, dpi)
        }
    }

    private fun createOrResizeCapture(rawW: Int, rawH: Int, dpi: Int) {
        val projection = mediaProjection ?: return
        val handler = captureHandler ?: return
        if (rawW <= 1 || rawH <= 1) return

        val (targetW, targetH) = computeCaptureDimensions(rawW, rawH, MAX_CAPTURE_LONG_EDGE)
        if (targetW <= 1 || targetH <= 1) return

        val newReader = runCatching {
            ImageReader.newInstance(targetW, targetH, PixelFormat.RGBA_8888, MAX_READER_IMAGES)
        }.getOrNull() ?: return

        newReader.setOnImageAvailableListener({ reader ->
            val img = runCatching { reader.acquireLatestImage() }.getOrNull()
                ?: return@setOnImageAvailableListener
            synchronized(frameLock) {
                if (reader !== imageReader) {
                    runCatching { img.close() }
                    return@setOnImageAvailableListener
                }
                runCatching { latestImage?.close() }
                latestImage = img
                latestFrameAtMs = SystemClock.elapsedRealtime()
            }
        }, handler)

        val oldReader: ImageReader?
        synchronized(frameLock) {
            oldReader = imageReader
            runCatching { latestImage?.close() }
            latestImage = null
            latestFrameAtMs = 0L
            imageReader = newReader
            captureWidth = targetW
            captureHeight = targetH
            rawDisplayWidth = rawW
            rawDisplayHeight = rawH
        }

        val attachedOk = runCatching {
            val existing = virtualDisplay
            if (existing == null) {
                virtualDisplay = projection.createVirtualDisplay(
                    "GenshinColorCapture",
                    targetW,
                    targetH,
                    dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    newReader.surface,
                    null,
                    handler
                )
            } else {
                existing.resize(targetW, targetH, dpi)
                existing.surface = newReader.surface
            }
            true
        }.getOrDefault(false)

        if (!attachedOk) {
            synchronized(frameLock) {
                if (imageReader === newReader) {
                    runCatching { latestImage?.close() }
                    latestImage = null
                    latestFrameAtMs = 0L
                    imageReader = null
                    captureWidth = 0
                    captureHeight = 0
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

    fun inspectBurst(qBtnX: Float, qBtnY: Float): BurstCheckResult? {
        if (mediaProjection == null) return null
        val (w, h, dpi) = getCurrentDisplaySpec()
        if (w > 1 && h > 1 && (w != rawDisplayWidth || h != rawDisplayHeight)) {
            scheduleCaptureResize(w, h, dpi)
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
                    sampleRadiusPx = SAMPLE_RADIUS_PX
                )
            }.getOrNull()
        }
    }

    fun isBurstReady(qBtnX: Float, qBtnY: Float): Boolean {
        return inspectBurst(qBtnX, qBtnY)?.ready == true
    }

    @Suppress("DEPRECATION")
    private fun getCurrentDisplaySpec(): Triple<Int, Int, Int> {
        val dm = getSystemService(DISPLAY_SERVICE) as? DisplayManager
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val (rawW, rawH) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.maximumWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val metrics = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }
        val rot = display?.rotation ?: Surface.ROTATION_0
        val isLandscape = (rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270)
        val maxDim = maxOf(rawW, rawH)
        val minDim = minOf(rawW, rawH)
        val w = if (isLandscape) maxDim else minDim
        val h = if (isLandscape) minDim else maxDim
        val dpi = resources.displayMetrics.densityDpi
        return Triple(w, h, dpi)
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
        // Release VirtualDisplay BEFORE closing ImageReader to avoid abandoned BufferQueue native crashes.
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
        captureWidth = 0
        captureHeight = 0
        rawDisplayWidth = 0
        rawDisplayHeight = 0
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
        const val MAX_CAPTURE_LONG_EDGE = 960
        private const val MAX_READER_IMAGES = 2
        private const val SAMPLE_RADIUS_PX = 1
        private const val MAX_FRAME_AGE_MS = 30_000L

        @Volatile
        var instance: ScreenCaptureService? = null

        fun computeCaptureDimensions(
            rawWidth: Int,
            rawHeight: Int,
            maxLongEdge: Int = MAX_CAPTURE_LONG_EDGE
        ): Pair<Int, Int> {
            if (rawWidth <= 1 || rawHeight <= 1) return 0 to 0
            val cap = maxLongEdge.coerceAtLeast(64)
            val longEdge = maxOf(rawWidth, rawHeight)
            if (longEdge <= cap) {
                return evenAtLeast2(rawWidth) to evenAtLeast2(rawHeight)
            }
            val scale = cap.toFloat() / longEdge.toFloat()
            val w = evenAtLeast2((rawWidth * scale).toInt())
            val h = evenAtLeast2((rawHeight * scale).toInt())
            return w to h
        }

        private fun evenAtLeast2(v: Int): Int {
            val clamped = v.coerceAtLeast(2)
            return if (clamped % 2 == 0) clamped else clamped - 1
        }
    }
}
