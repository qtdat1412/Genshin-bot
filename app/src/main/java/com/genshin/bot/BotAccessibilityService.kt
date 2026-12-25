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

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        onServiceReconnected?.invoke()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        onServiceDisconnected?.invoke()
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event?.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (onEmergencyStop?.invoke() == true) {
                return true
            }
        }
        return super.onKeyEvent(event)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        watchdogHandler.removeCallbacksAndMessages(null)
        if (instance === this) instance = null
        onServiceDisconnected?.invoke()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        watchdogHandler.removeCallbacksAndMessages(null)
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
        val dx = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val dy = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val (x, y) = ButtonCoordsStore.toScreenPixel(xPct, yPct, width, height, dx, dy)

        val path = Path().apply { moveTo(x, y) }
        val durationMs = Random.nextLong(55L, 90L)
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
        val dx = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val dy = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val (x, y) = ButtonCoordsStore.toScreenPixel(xPct, yPct, width, height, dx, dy)

        val path = Path().apply { moveTo(x, y) }
        val actualDuration = (holdMs + Random.nextLong(-20L, 25L)).coerceAtLeast(100L)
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
        val j = { if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0 }

        val (startX, startY) = ButtonCoordsStore.toScreenPixel(startXPct, startYPct, width, height, j(), j())
        val (endX, endY) = ButtonCoordsStore.toScreenPixel(endXPct, endYPct, width, height, j(), j())

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val actualDuration = (durationMs + Random.nextLong(-25L, 35L)).coerceAtLeast(50L)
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
        val j = { if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0 }

        val (startX, startY) = ButtonCoordsStore.toScreenPixel(startXPct, startYPct, width, height, j(), j())
        val (endX, endY) = ButtonCoordsStore.toScreenPixel(endXPct, endYPct, width, height, j(), j())

        val safeDragMs = dragMs.coerceAtLeast(60L)
        val dragPath = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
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
                        val actualHold = if (shouldContinue()) holdMs.coerceAtLeast(100L) else 20L
                        val holdStroke = firstStroke.continueStroke(holdPath, 0L, actualHold, false)
                        val holdGesture = GestureDescription.Builder().addStroke(holdStroke).build()
                        dispatchSafe(holdGesture, actualHold) { outcome, _ ->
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

        @Volatile
        var instance: BotAccessibilityService? = null

        @Volatile
        var onEmergencyStop: (() -> Boolean)? = null

        @Volatile
        var onServiceDisconnected: (() -> Unit)? = null

        @Volatile
        var onServiceReconnected: (() -> Unit)? = null
    }
}
