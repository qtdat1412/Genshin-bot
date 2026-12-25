package com.genshin.bot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

class BotAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var volDownConsumed = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        volDownConsumed = false
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null || event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.onKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            // Giữ phím: nuốt luôn các lần lặp để không bật thanh âm lượng sau khi đã dừng.
            if (volDownConsumed) return true
            if (onEmergencyStop?.invoke() == true) {
                volDownConsumed = true
                return true
            }
        } else if (event.action == KeyEvent.ACTION_UP && volDownConsumed) {
            volDownConsumed = false
            return true
        }
        return super.onKeyEvent(event)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        mainHandler.removeCallbacksAndMessages(null)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    fun tapPercent(
        xPct: Float,
        yPct: Float,
        jitterPx: Int = 10,
        shouldContinue: () -> Boolean = { true },
        onDone: (() -> Unit)? = null
    ) {
        val (width, height) = ScreenMetrics.realSize(this)
        val dx = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val dy = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0

        val x = (width * safePct(xPct) + dx).coerceIn(1f, maxCoord(width))
        val y = (height * safePct(yPct) + dy).coerceIn(1f, maxCoord(height))

        val path = Path().apply { moveTo(x, y) }
        val durationMs = Random.nextLong(55L, 90L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        dispatchGuarded(gesture, durationMs, shouldContinue, onDone)
    }

    fun holdPercent(
        xPct: Float,
        yPct: Float,
        holdMs: Long = 800L,
        jitterPx: Int = 8,
        shouldContinue: () -> Boolean = { true },
        onDone: (() -> Unit)? = null
    ) {
        val (width, height) = ScreenMetrics.realSize(this)
        val dx = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val dy = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0

        val x = (width * safePct(xPct) + dx).coerceIn(1f, maxCoord(width))
        val y = (height * safePct(yPct) + dy).coerceIn(1f, maxCoord(height))

        val path = Path().apply { moveTo(x, y) }
        val actualDuration = (holdMs + Random.nextLong(-20L, 25L)).coerceIn(100L, MAX_STROKE_MS)
        val stroke = GestureDescription.StrokeDescription(path, 0L, actualDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        dispatchGuarded(gesture, actualDuration, shouldContinue, onDone)
    }

    fun swipePercent(
        startXPct: Float,
        startYPct: Float,
        endXPct: Float,
        endYPct: Float,
        durationMs: Long = 260L,
        jitterPx: Int = 8,
        shouldContinue: () -> Boolean = { true },
        onDone: (() -> Unit)? = null
    ) {
        val (width, height) = ScreenMetrics.realSize(this)
        val maxX = maxCoord(width)
        val maxY = maxCoord(height)
        val j = { if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0 }

        val startX = (width * safePct(startXPct) + j()).coerceIn(1f, maxX)
        val startY = (height * safePct(startYPct) + j()).coerceIn(1f, maxY)
        val endX = (width * safePct(endXPct) + j()).coerceIn(1f, maxX)
        val endY = (height * safePct(endYPct) + j()).coerceIn(1f, maxY)

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val actualDuration = (durationMs + Random.nextLong(-25L, 35L)).coerceIn(50L, MAX_STROKE_MS)
        val stroke = GestureDescription.StrokeDescription(path, 0L, actualDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        dispatchGuarded(gesture, actualDuration, shouldContinue, onDone)
    }

    /**
     * Kéo rồi giữ (joystick). onDone luôn được gọi đúng một lần, kể cả khi gesture bị hệ thống huỷ,
     * dispatch thất bại hoặc service bị ngắt giữa chừng (watchdog).
     */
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
            swipePercent(startXPct, startYPct, endXPct, endYPct, dragMs + holdMs, jitterPx, shouldContinue, onDone)
            return
        }
        val (width, height) = ScreenMetrics.realSize(this)
        val maxX = maxCoord(width)
        val maxY = maxCoord(height)
        val j = { if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0 }

        val startX = (width * safePct(startXPct) + j()).coerceIn(1f, maxX)
        val startY = (height * safePct(startYPct) + j()).coerceIn(1f, maxY)
        val endX = (width * safePct(endXPct) + j()).coerceIn(1f, maxX)
        val endY = (height * safePct(endYPct) + j()).coerceIn(1f, maxY)

        val dragDuration = dragMs.coerceIn(60L, MAX_STROKE_MS)
        val holdDuration = holdMs.coerceIn(100L, MAX_STROKE_MS)

        val dragPath = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val firstStroke = GestureDescription.StrokeDescription(dragPath, 0L, dragDuration, true)
        val firstGesture = GestureDescription.Builder().addStroke(firstStroke).build()

        val finish = guarded(dragDuration + holdDuration + 2 * RETRY_DELAY_MS, onDone)

        val dispatched = runCatching {
            dispatchGesture(
                firstGesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        val holdPath = Path().apply {
                            moveTo(endX, endY)
                            lineTo(endX, (endY - 1f).coerceAtLeast(1f))
                        }
                        // Dù đã bấm Dừng vẫn phải nhả tay (stroke ngắn) để joystick không bị kẹt.
                        val actualHold = if (shouldContinue()) holdDuration else 20L
                        val holdStroke = firstStroke.continueStroke(holdPath, 0L, actualHold, false)
                        val holdGesture = GestureDescription.Builder().addStroke(holdStroke).build()
                        dispatchRelease(holdGesture, 1, finish)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        // Hệ thống đã tự nhả tay; kết thúc để macro không treo.
                        finish()
                    }
                },
                null
            )
        }.getOrDefault(false)
        if (!dispatched) finish()
    }

    /** Gửi nốt đoạn nhả của gesture kéo-giữ; chỉ thử lại khi dispatch thất bại (không phải khi bị huỷ). */
    private fun dispatchRelease(gesture: GestureDescription, retriesLeft: Int, finish: () -> Unit) {
        val ok = runCatching {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) = finish()
                    override fun onCancelled(gestureDescription: GestureDescription?) = finish()
                },
                null
            )
        }.getOrDefault(false)
        if (!ok) {
            if (retriesLeft > 0) {
                mainHandler.postDelayed({ dispatchRelease(gesture, retriesLeft - 1, finish) }, RETRY_DELAY_MS)
            } else {
                finish()
            }
        }
    }

    /**
     * Gửi gesture đơn. Nếu bị huỷ/ dispatch lỗi thì thử lại tối đa [MAX_RETRIES] lần (khi macro còn
     * chạy) rồi mới báo xong, để một nhịp bấm bị mất không làm lệch cả combo.
     */
    private fun dispatchGuarded(
        gesture: GestureDescription,
        durationMs: Long,
        shouldContinue: () -> Boolean,
        onDone: (() -> Unit)?
    ) {
        val finish = guarded((durationMs + RETRY_DELAY_MS) * (MAX_RETRIES + 1), onDone)
        dispatchWithRetry(gesture, MAX_RETRIES, shouldContinue, finish)
    }

    private fun dispatchWithRetry(
        gesture: GestureDescription,
        retriesLeft: Int,
        shouldContinue: () -> Boolean,
        finish: () -> Unit
    ) {
        val retryOrFinish: () -> Unit = {
            if (retriesLeft > 0 && shouldContinue()) {
                mainHandler.postDelayed({
                    if (shouldContinue()) {
                        dispatchWithRetry(gesture, retriesLeft - 1, shouldContinue, finish)
                    } else {
                        finish()
                    }
                }, RETRY_DELAY_MS)
            } else {
                finish()
            }
        }
        val dispatched = runCatching {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) = finish()
                    override fun onCancelled(gestureDescription: GestureDescription?) = retryOrFinish()
                },
                null
            )
        }.getOrDefault(false)
        if (!dispatched) retryOrFinish()
    }

    /** Bọc onDone: chỉ chạy đúng 1 lần và có watchdog phòng trường hợp hệ thống không gọi callback. */
    private fun guarded(expectedMs: Long, onDone: (() -> Unit)?): () -> Unit {
        val fired = AtomicBoolean(false)
        val holder = arrayOfNulls<Runnable>(1)
        val finish: () -> Unit = {
            if (fired.compareAndSet(false, true)) {
                holder[0]?.let { mainHandler.removeCallbacks(it) }
                onDone?.invoke()
            }
        }
        val watchdog = Runnable { finish() }
        holder[0] = watchdog
        mainHandler.postDelayed(watchdog, expectedMs + WATCHDOG_SLACK_MS)
        return finish
    }

    private fun safePct(v: Float): Float = if (v.isNaN()) 0.5f else v.coerceIn(0f, 1f)

    private fun maxCoord(size: Int): Float = (size - 2).coerceAtLeast(1).toFloat()

    companion object {
        private const val MAX_RETRIES = 1
        private const val RETRY_DELAY_MS = 90L
        private const val WATCHDOG_SLACK_MS = 2500L
        private const val MAX_STROKE_MS = 60_000L

        @Volatile
        var instance: BotAccessibilityService? = null

        @Volatile
        var onEmergencyStop: (() -> Boolean)? = null
    }
}
