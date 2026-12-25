package com.genshin.bot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.KeyEvent
import android.view.Surface
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import kotlin.random.Random

class BotAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event?.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (onEmergencyStop?.invoke() == true) {
                return true
            }
        }
        return super.onKeyEvent(event)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun tapPercent(
        xPct: Float,
        yPct: Float,
        jitterPx: Int = 10,
        onDone: (() -> Unit)? = null
    ) {
        val (width, height) = getRealScreenSize()
        val dx = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val dy = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0

        val x = (width * xPct.coerceIn(0f, 1f) + dx).coerceIn(1f, (width - 2).coerceAtLeast(1).toFloat())
        val y = (height * yPct.coerceIn(0f, 1f) + dy).coerceIn(1f, (height - 2).coerceAtLeast(1).toFloat())

        val path = Path().apply { moveTo(x, y) }
        val durationMs = Random.nextLong(55L, 90L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        dispatchSafe(gesture, onDone)
    }

    fun holdPercent(
        xPct: Float,
        yPct: Float,
        holdMs: Long = 800L,
        jitterPx: Int = 8,
        onDone: (() -> Unit)? = null
    ) {
        val (width, height) = getRealScreenSize()
        val dx = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val dy = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0

        val x = (width * xPct.coerceIn(0f, 1f) + dx).coerceIn(1f, (width - 2).coerceAtLeast(1).toFloat())
        val y = (height * yPct.coerceIn(0f, 1f) + dy).coerceIn(1f, (height - 2).coerceAtLeast(1).toFloat())

        val path = Path().apply { moveTo(x, y) }
        val actualDuration = (holdMs + Random.nextLong(-20L, 25L)).coerceAtLeast(100L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, actualDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        dispatchSafe(gesture, onDone)
    }

    fun swipePercent(
        startXPct: Float,
        startYPct: Float,
        endXPct: Float,
        endYPct: Float,
        durationMs: Long = 260L,
        jitterPx: Int = 8,
        onDone: (() -> Unit)? = null
    ) {
        val (width, height) = getRealScreenSize()
        val maxX = (width - 2).coerceAtLeast(1).toFloat()
        val maxY = (height - 2).coerceAtLeast(1).toFloat()
        val j = { if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0 }

        val startX = (width * startXPct.coerceIn(0f, 1f) + j()).coerceIn(1f, maxX)
        val startY = (height * startYPct.coerceIn(0f, 1f) + j()).coerceIn(1f, maxY)
        val endX = (width * endXPct.coerceIn(0f, 1f) + j()).coerceIn(1f, maxX)
        val endY = (height * endYPct.coerceIn(0f, 1f) + j()).coerceIn(1f, maxY)

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val actualDuration = (durationMs + Random.nextLong(-25L, 35L)).coerceAtLeast(50L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, actualDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        dispatchSafe(gesture, onDone)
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
        onDone: (() -> Unit)? = null
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            swipePercent(startXPct, startYPct, endXPct, endYPct, dragMs + holdMs, jitterPx, onDone)
            return
        }
        val (width, height) = getRealScreenSize()
        val maxX = (width - 2).coerceAtLeast(1).toFloat()
        val maxY = (height - 2).coerceAtLeast(1).toFloat()
        val j = { if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0 }

        val startX = (width * startXPct.coerceIn(0f, 1f) + j()).coerceIn(1f, maxX)
        val startY = (height * startYPct.coerceIn(0f, 1f) + j()).coerceIn(1f, maxY)
        val endX = (width * endXPct.coerceIn(0f, 1f) + j()).coerceIn(1f, maxX)
        val endY = (height * endYPct.coerceIn(0f, 1f) + j()).coerceIn(1f, maxY)

        val dragPath = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val firstStroke = GestureDescription.StrokeDescription(
            dragPath,
            0L,
            dragMs.coerceAtLeast(60L),
            true
        )
        val firstGesture = GestureDescription.Builder().addStroke(firstStroke).build()

        val dispatched = dispatchGesture(
            firstGesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    val holdPath = Path().apply {
                        moveTo(endX, endY)
                        lineTo(endX, (endY - 1f).coerceAtLeast(1f))
                    }
                    val actualHold = if (shouldContinue()) holdMs.coerceAtLeast(100L) else 20L
                    val holdStroke = firstStroke.continueStroke(holdPath, 0L, actualHold, false)
                    val holdGesture = GestureDescription.Builder().addStroke(holdStroke).build()
                    dispatchSafe(holdGesture, onDone)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onDone?.invoke()
                }
            },
            null
        )
        if (!dispatched) {
            onDone?.invoke()
        }
    }

    private fun dispatchSafe(gesture: GestureDescription, onDone: (() -> Unit)?) {
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onDone?.invoke()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onDone?.invoke()
                }
            },
            null
        )
        if (!dispatched) {
            onDone?.invoke()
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
        @Volatile
        var instance: BotAccessibilityService? = null

        @Volatile
        var onEmergencyStop: (() -> Boolean)? = null
    }
}