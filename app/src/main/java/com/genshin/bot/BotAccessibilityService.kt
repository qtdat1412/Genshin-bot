package com.genshin.bot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.KeyEvent
import android.view.Surface
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

class BotAccessibilityService : AccessibilityService() {

    private val watchdogHandler = Handler(Looper.getMainLooper())
    private val keyStopHandler = HardwareKeyStopHandler()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        keyStopHandler.reset()
        onServiceReconnected?.invoke()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            if (!pkg.isNullOrBlank()) {
                onForegroundPackageChanged?.invoke(pkg)
            }
        }
    }

    override fun onInterrupt() {
        onServiceDisconnected?.invoke()
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return super.onKeyEvent(event)
        val isActive = isBotActiveProvider?.invoke() ?: false
        val isRunning = isBotRunningProvider?.invoke() ?: isActive
        when (val result = keyStopHandler.onKeyEvent(
            keyCode = event.keyCode,
            action = event.action,
            config = emergencyKeyConfig,
            isBotActive = isActive,
            isBotRunning = isRunning
        )) {
            is HardwareKeyResult.PassThrough -> return super.onKeyEvent(event)
            is HardwareKeyResult.ConsumeOnly -> return true
            is HardwareKeyResult.TriggerEmergency -> {
                val handled = onEmergencyAction?.invoke(result.action)
                    ?: onEmergencyStop?.invoke()
                    ?: false
                return if (handled) true else super.onKeyEvent(event)
            }
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        watchdogHandler.removeCallbacksAndMessages(null)
        keyStopHandler.reset()
        if (instance === this) instance = null
        onServiceDisconnected?.invoke()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        watchdogHandler.removeCallbacksAndMessages(null)
        keyStopHandler.reset()
        if (instance === this) instance = null
        onServiceDisconnected?.invoke()
        super.onDestroy()
    }

    fun tapPercent(
        xPct: Float,
        yPct: Float,
        jitterPx: Int = 10,
        onDone: ((GestureOutcome, Long) -> Unit)? = null
    ) {
        val (width, height) = getRealScreenSize()
        val cfg = humanizedInputConfig
        val (x, y) = HumanizedInputEngine.computeTapPoint(
            xPct = xPct,
            yPct = yPct,
            screenWidth = width,
            screenHeight = height,
            config = cfg,
            maxAllowedRadiusPx = jitterPx
        )

        val path = Path().apply { moveTo(x, y) }
        val durationMs = if (cfg.enabled) Random.nextLong(55L, 90L) else 65L
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        dispatchSafe(gesture, durationMs, onDone)
    }

    fun holdPercent(
        xPct: Float,
        yPct: Float,
        holdMs: Long = 800L,
        jitterPx: Int = 8,
        onDone: ((GestureOutcome, Long) -> Unit)? = null
    ) {
        val (width, height) = getRealScreenSize()
        val cfg = humanizedInputConfig
        val (x, y) = HumanizedInputEngine.computeTapPoint(
            xPct = xPct,
            yPct = yPct,
            screenWidth = width,
            screenHeight = height,
            config = cfg,
            maxAllowedRadiusPx = jitterPx
        )

        val path = Path().apply { moveTo(x, y) }
        val actualDuration = HumanizedInputEngine.jitterDurationMs(
            baseMs = holdMs,
            minMs = 100L,
            maxMs = MAX_STROKE_MS,
            config = cfg
        )
        val stroke = GestureDescription.StrokeDescription(path, 0L, actualDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        dispatchSafe(gesture, actualDuration, onDone)
    }

    fun swipePercent(
        startXPct: Float,
        startYPct: Float,
        endXPct: Float,
        endYPct: Float,
        durationMs: Long = 260L,
        jitterPx: Int = 8,
        onDone: ((GestureOutcome, Long) -> Unit)? = null
    ) {
        val (width, height) = getRealScreenSize()
        val cfg = humanizedInputConfig.copy(
            maxOffsetPx = minOf(humanizedInputConfig.maxOffsetPx, jitterPx.coerceAtLeast(0))
        )
        val points = HumanizedInputEngine.buildJoystickPathPoints(
            startXPct = startXPct,
            startYPct = startYPct,
            endXPct = endXPct,
            endYPct = endYPct,
            screenWidth = width,
            screenHeight = height,
            config = cfg
        )
        val path = buildPathFromPoints(points)
        val actualDuration = HumanizedInputEngine.jitterDurationMs(
            baseMs = durationMs,
            minMs = 50L,
            maxMs = MAX_STROKE_MS,
            config = cfg
        )
        val stroke = GestureDescription.StrokeDescription(path, 0L, actualDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        dispatchSafe(gesture, actualDuration, onDone)
    }

    fun dragAndHoldPercent(
        startXPct: Float,
        startYPct: Float,
        endXPct: Float,
        endYPct: Float,
        holdMs: Long,
        dragMs: Long = 160L,
        jitterPx: Int = 6,
        shouldContinue: () -> Boolean = { true },
        onDone: ((GestureOutcome, Long) -> Unit)? = null
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            swipePercent(startXPct, startYPct, endXPct, endYPct, dragMs + holdMs, jitterPx, onDone)
            return
        }
        val (width, height) = getRealScreenSize()
        val cfg = humanizedInputConfig
        val points = HumanizedInputEngine.buildJoystickPathPoints(
            startXPct = startXPct,
            startYPct = startYPct,
            endXPct = endXPct,
            endYPct = endYPct,
            screenWidth = width,
            screenHeight = height,
            config = if (jitterPx <= 0 && !cfg.enabled) cfg.copy(enabled = false) else cfg
        )
        val endPoint = points.last()
        val endX = endPoint.first
        val endY = endPoint.second

        val safeDragMs = HumanizedInputEngine.jitterDurationMs(
            baseMs = dragMs,
            minMs = 60L,
            maxMs = MAX_STROKE_MS,
            config = cfg
        )
        val safeHoldMs = HumanizedInputEngine.jitterDurationMs(
            baseMs = holdMs,
            minMs = 100L,
            maxMs = MAX_STROKE_MS,
            config = cfg
        )
        val dragPath = buildPathFromPoints(points)
        val firstStroke = GestureDescription.StrokeDescription(
            dragPath,
            0L,
            safeDragMs,
            true
        )
        val firstGesture = GestureDescription.Builder().addStroke(firstStroke).build()

        val startElapsedMs = SystemClock.elapsedRealtime()
        val firstDone = AtomicBoolean(false)
        val firstTimeout = Runnable {
            if (firstDone.compareAndSet(false, true)) {
                val elapsed = (SystemClock.elapsedRealtime() - startElapsedMs).coerceAtLeast(0L)
                onDone?.invoke(GestureOutcome.TIMED_OUT, elapsed)
            }
        }
        watchdogHandler.postDelayed(firstTimeout, safeDragMs + GESTURE_WATCHDOG_MARGIN_MS)

        val dispatched = runCatching {
            dispatchGesture(
                firstGesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (!firstDone.compareAndSet(false, true)) return
                        watchdogHandler.removeCallbacks(firstTimeout)
                        val holdPath = Path().apply {
                            moveTo(endX, endY)
                            lineTo(endX, (endY - 1f).coerceAtLeast(1f))
                        }
                        // Luôn gửi stroke nhả (20ms nếu đã dừng) để cần đi không bị dính kẹt.
                        val actualHold = if (shouldContinue()) safeHoldMs else 20L
                        val holdStroke = firstStroke.continueStroke(holdPath, 0L, actualHold, false)
                        val holdGesture = GestureDescription.Builder().addStroke(holdStroke).build()
                        dispatchReleaseWithRetry(holdGesture, actualHold, retriesLeft = 1) { outcome ->
                            val totalElapsed = (SystemClock.elapsedRealtime() - startElapsedMs).coerceAtLeast(0L)
                            onDone?.invoke(outcome, totalElapsed)
                        }
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (!firstDone.compareAndSet(false, true)) return
                        watchdogHandler.removeCallbacks(firstTimeout)
                        val elapsed = (SystemClock.elapsedRealtime() - startElapsedMs).coerceAtLeast(0L)
                        onDone?.invoke(GestureOutcome.CANCELLED, elapsed)
                    }
                },
                null
            )
        }.getOrDefault(false)

        if (!dispatched && firstDone.compareAndSet(false, true)) {
            watchdogHandler.removeCallbacks(firstTimeout)
            val elapsed = (SystemClock.elapsedRealtime() - startElapsedMs).coerceAtLeast(0L)
            onDone?.invoke(GestureOutcome.DISPATCH_FAILED, elapsed)
        }
    }

    private fun buildPathFromPoints(points: List<Pair<Float, Float>>): Path {
        val path = Path()
        if (points.isEmpty()) return path
        path.moveTo(points[0].first, points[0].second)
        for (i in 1 until points.size) {
            path.lineTo(points[i].first, points[i].second)
        }
        return path
    }

    private fun dispatchReleaseWithRetry(
        gesture: GestureDescription,
        expectedDurationMs: Long,
        retriesLeft: Int,
        onFinished: (GestureOutcome) -> Unit
    ) {
        dispatchSafe(gesture, expectedDurationMs) { outcome, _ ->
            if (outcome == GestureOutcome.DISPATCH_FAILED && retriesLeft > 0) {
                watchdogHandler.postDelayed({
                    dispatchReleaseWithRetry(gesture, expectedDurationMs, retriesLeft - 1, onFinished)
                }, RELEASE_RETRY_DELAY_MS)
            } else {
                onFinished(outcome)
            }
        }
    }

    private fun dispatchSafe(
        gesture: GestureDescription,
        expectedDurationMs: Long,
        onDone: ((GestureOutcome, Long) -> Unit)?
    ) {
        val startElapsedMs = SystemClock.elapsedRealtime()
        val finished = AtomicBoolean(false)
        val timeoutMs = (expectedDurationMs.coerceAtLeast(50L) + GESTURE_WATCHDOG_MARGIN_MS)
            .coerceAtLeast(GESTURE_WATCHDOG_MARGIN_MS)

        val timeoutRunnable = Runnable {
            if (finished.compareAndSet(false, true)) {
                val elapsed = (SystemClock.elapsedRealtime() - startElapsedMs).coerceAtLeast(0L)
                onDone?.invoke(GestureOutcome.TIMED_OUT, elapsed)
            }
        }
        watchdogHandler.postDelayed(timeoutRunnable, timeoutMs)

        val dispatched = runCatching {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (!finished.compareAndSet(false, true)) return
                        watchdogHandler.removeCallbacks(timeoutRunnable)
                        val elapsed = (SystemClock.elapsedRealtime() - startElapsedMs).coerceAtLeast(0L)
                        onDone?.invoke(GestureOutcome.COMPLETED, elapsed)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (!finished.compareAndSet(false, true)) return
                        watchdogHandler.removeCallbacks(timeoutRunnable)
                        val elapsed = (SystemClock.elapsedRealtime() - startElapsedMs).coerceAtLeast(0L)
                        onDone?.invoke(GestureOutcome.CANCELLED, elapsed)
                    }
                },
                null
            )
        }.getOrDefault(false)

        if (!dispatched && finished.compareAndSet(false, true)) {
            watchdogHandler.removeCallbacks(timeoutRunnable)
            val elapsed = (SystemClock.elapsedRealtime() - startElapsedMs).coerceAtLeast(0L)
            onDone?.invoke(GestureOutcome.DISPATCH_FAILED, elapsed)
        }
    }

    @Suppress("DEPRECATION")
    private fun getRealScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val (rawW, rawH) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val metrics = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }

        val dm = getSystemService(DisplayManager::class.java)
        val rot = dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        val isLandscape = (rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270)
        val maxDim = maxOf(rawW, rawH)
        val minDim = minOf(rawW, rawH)
        return if (isLandscape) (maxDim to minDim) else (minDim to maxDim)
    }

    companion object {
        private const val GESTURE_WATCHDOG_MARGIN_MS = 2_500L
        private const val RELEASE_RETRY_DELAY_MS = 90L
        private const val MAX_STROKE_MS = 60_000L

        @Volatile
        var instance: BotAccessibilityService? = null

        @Volatile
        var humanizedInputConfig: HumanizedInputConfig = HumanizedInputConfig.DEFAULT

        @Volatile
        var emergencyKeyConfig: EmergencyKeyConfig = EmergencyKeyConfig.DEFAULT

        @Volatile
        var isBotActiveProvider: (() -> Boolean)? = null

        @Volatile
        var isBotRunningProvider: (() -> Boolean)? = null

        @Volatile
        var onEmergencyStop: (() -> Boolean)? = null

        @Volatile
        var onEmergencyAction: ((EmergencyKeyAction) -> Boolean)? = null

        @Volatile
        var onServiceDisconnected: (() -> Unit)? = null

        @Volatile
        var onServiceReconnected: (() -> Unit)? = null

        @Volatile
        var onForegroundPackageChanged: ((String) -> Unit)? = null
    }
}
