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
        onCancelled: (() -> Unit)? = null,
        onDone: (() -> Unit)? = null
    ) {
        val (width, height) = ScreenMetrics.realSize(this)
        val dx = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val dy = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val (x, y) = ButtonCoordsStore.toScreenPixel(xPct, yPct, width, height, dx, dy)

        val path = Path().apply { moveTo(x, y) }
        val durationMs = Random.nextLong(55L, 90L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        dispatchGuarded(gesture, durationMs, shouldContinue, onCancelled, onDone)
    }

    fun holdPercent(
        xPct: Float,
        yPct: Float,
        holdMs: Long = 800L,
        jitterPx: Int = 8,
        shouldContinue: () -> Boolean = { true },
        onCancelled: (() -> Unit)? = null,
        onDone: (() -> Unit)? = null
    ) {
        val (width, height) = ScreenMetrics.realSize(this)
        val dx = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val dy = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val (x, y) = ButtonCoordsStore.toScreenPixel(xPct, yPct, width, height, dx, dy)
        val actualDuration = (holdMs + Random.nextLong(-20L, 25L)).coerceIn(100L, MAX_STROKE_MS)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && actualDuration > HOLD_CHUNK_MS + 250L) {
            // Chia nhỏ nhịp giữ dài (VD Trọng kích Mavuika 2.6s) bằng continueStroke để bấm Dừng/Vol- nhả tay trong ~0.65s.
            val finish = guarded(actualDuration + 3 * RETRY_DELAY_MS, onDone)
            dispatchChunkedHold(x, y, actualDuration, HOLD_CHUNK_MS, shouldContinue, onCancelled, finish)
            return
        }

        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, actualDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGuarded(gesture, actualDuration, shouldContinue, onCancelled, onDone)
    }

    fun swipePercent(
        startXPct: Float,
        startYPct: Float,
        endXPct: Float,
        endYPct: Float,
        durationMs: Long = 260L,
        jitterPx: Int = 8,
        shouldContinue: () -> Boolean = { true },
        onCancelled: (() -> Unit)? = null,
        onDone: (() -> Unit)? = null
    ) {
        val (width, height) = ScreenMetrics.realSize(this)
        val j = { if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0 }
        val (startX, startY) = ButtonCoordsStore.toScreenPixel(startXPct, startYPct, width, height, j(), j())
        val (endX, endY) = ButtonCoordsStore.toScreenPixel(endXPct, endYPct, width, height, j(), j())

        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val actualDuration = (durationMs + Random.nextLong(-25L, 35L)).coerceIn(50L, MAX_STROKE_MS)
        val stroke = GestureDescription.StrokeDescription(path, 0L, actualDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        dispatchGuarded(gesture, actualDuration, shouldContinue, onCancelled, onDone)
    }

    /**
     * Kéo rồi giữ (joystick). Chia giữ thành các đoạn continueStroke ~600ms để dừng khẩn cấp
     * nhả joystick nhanh, và tự thử lại 1 lần nếu nhịp kéo đầu bị hệ thống huỷ đột ngột.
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
        onCancelled: (() -> Unit)? = null,
        onDone: (() -> Unit)? = null
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            swipePercent(startXPct, startYPct, endXPct, endYPct, dragMs + holdMs, jitterPx, shouldContinue, onCancelled, onDone)
            return
        }
        val (width, height) = ScreenMetrics.realSize(this)
        val j = { if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0 }
        val (startX, startY) = ButtonCoordsStore.toScreenPixel(startXPct, startYPct, width, height, j(), j())
        val (endX, endY) = ButtonCoordsStore.toScreenPixel(endXPct, endYPct, width, height, j(), j())

        val dragDuration = dragMs.coerceIn(60L, MAX_STROKE_MS)
        val holdDuration = holdMs.coerceIn(100L, MAX_STROKE_MS)
        val finish = guarded(dragDuration + holdDuration + 4 * RETRY_DELAY_MS, onDone)

        dispatchDragThenChunks(
            startX, startY, endX, endY,
            dragDuration, holdDuration,
            retriesLeft = MAX_RETRIES,
            shouldContinue = shouldContinue,
            onCancelled = onCancelled,
            finish = finish
        )
    }

    private fun dispatchDragThenChunks(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        dragDuration: Long,
        holdDuration: Long,
        retriesLeft: Int,
        shouldContinue: () -> Boolean,
        onCancelled: (() -> Unit)?,
        finish: () -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            finish()
            return
        }
        val dragPath = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val firstStroke = GestureDescription.StrokeDescription(dragPath, 0L, dragDuration, true)
        val firstGesture = GestureDescription.Builder().addStroke(firstStroke).build()

        val retryOrCancel: () -> Unit = {
            if (retriesLeft > 0 && shouldContinue()) {
                mainHandler.postDelayed({
                    if (shouldContinue()) {
                        dispatchDragThenChunks(
                            startX, startY, endX, endY,
                            dragDuration, holdDuration,
                            retriesLeft - 1, shouldContinue, onCancelled, finish
                        )
                    } else {
                        finish()
                    }
                }, RETRY_DELAY_MS)
            } else {
                onCancelled?.invoke()
                finish()
            }
        }

        val dispatched = runCatching {
            dispatchGesture(
                firstGesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        continueHoldChunks(
                            prevStroke = firstStroke,
                            x = endX,
                            baseY = endY,
                            atAltY = false,
                            remainingMs = holdDuration,
                            chunkMs = DRAG_HOLD_CHUNK_MS,
                            shouldContinue = shouldContinue,
                            onCancelled = onCancelled,
                            finish = finish
                        )
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) = retryOrCancel()
                },
                null
            )
        }.getOrDefault(false)
        if (!dispatched) retryOrCancel()
    }

    private fun dispatchChunkedHold(
        x: Float,
        y: Float,
        totalMs: Long,
        chunkMs: Long,
        shouldContinue: () -> Boolean,
        onCancelled: (() -> Unit)?,
        finish: () -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            finish()
            return
        }
        val firstMs = minOf(totalMs, chunkMs)
        val remaining = (totalMs - firstMs).coerceAtLeast(0L)
        val willContinue = remaining > 0L && shouldContinue()
        val altY = (y - 1f).coerceAtLeast(1f)
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x, altY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, firstMs, willContinue)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = runCatching {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (willContinue) {
                            continueHoldChunks(
                                prevStroke = stroke,
                                x = x,
                                baseY = y,
                                atAltY = true,
                                remainingMs = remaining,
                                chunkMs = chunkMs,
                                shouldContinue = shouldContinue,
                                onCancelled = onCancelled,
                                finish = finish
                            )
                        } else {
                            finish()
                        }
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        onCancelled?.invoke()
                        finish()
                    }
                },
                null
            )
        }.getOrDefault(false)
        if (!dispatched) {
            onCancelled?.invoke()
            finish()
        }
    }

    private fun continueHoldChunks(
        prevStroke: GestureDescription.StrokeDescription,
        x: Float,
        baseY: Float,
        atAltY: Boolean,
        remainingMs: Long,
        chunkMs: Long,
        shouldContinue: () -> Boolean,
        onCancelled: (() -> Unit)?,
        finish: () -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            finish()
            return
        }
        val altY = (baseY - 1f).coerceAtLeast(1f)
        val fromY = if (atAltY) altY else baseY
        val toY = if (atAltY) baseY else altY
        val path = Path().apply {
            moveTo(x, fromY)
            lineTo(x, toY)
        }

        val keepGoing = shouldContinue()
        val stepMs: Long
        val nextRemaining: Long
        val willContinue: Boolean
        if (!keepGoing) {
            // Đã bấm Dừng/Tạm dừng: gửi đoạn ngắn 20ms với willContinue=false để nhả ngón tay sạch.
            stepMs = 20L
            nextRemaining = 0L
            willContinue = false
        } else {
            stepMs = minOf(remainingMs, chunkMs).coerceAtLeast(20L)
            nextRemaining = (remainingMs - stepMs).coerceAtLeast(0L)
            willContinue = nextRemaining > 0L
        }

        val nextStroke = prevStroke.continueStroke(path, 0L, stepMs, willContinue)
        val nextGesture = GestureDescription.Builder().addStroke(nextStroke).build()

        val ok = runCatching {
            dispatchGesture(
                nextGesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (willContinue) {
                            continueHoldChunks(
                                prevStroke = nextStroke,
                                x = x,
                                baseY = baseY,
                                atAltY = !atAltY,
                                remainingMs = nextRemaining,
                                chunkMs = chunkMs,
                                shouldContinue = shouldContinue,
                                onCancelled = onCancelled,
                                finish = finish
                            )
                        } else {
                            finish()
                        }
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        onCancelled?.invoke()
                        finish()
                    }
                },
                null
            )
        }.getOrDefault(false)

        if (!ok) {
            if (!willContinue) {
                // Đoạn nhả cuối: thử lại 1 lần ngắn để hạn chế kẹt ngón tay.
                dispatchRelease(nextGesture, 1, finish)
            } else {
                onCancelled?.invoke()
                finish()
            }
        }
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
     * Gửi gesture đơn. Nếu bị huỷ/dispatch lỗi thì thử lại tối đa [MAX_RETRIES] lần (khi macro còn
     * chạy) rồi mới báo xong, để một nhịp bấm bị mất không làm lệch cả combo.
     */
    private fun dispatchGuarded(
        gesture: GestureDescription,
        durationMs: Long,
        shouldContinue: () -> Boolean,
        onCancelled: (() -> Unit)?,
        onDone: (() -> Unit)?
    ) {
        val finish = guarded((durationMs + RETRY_DELAY_MS) * (MAX_RETRIES + 1), onDone)
        dispatchWithRetry(gesture, MAX_RETRIES, shouldContinue, onCancelled, finish)
    }

    private fun dispatchWithRetry(
        gesture: GestureDescription,
        retriesLeft: Int,
        shouldContinue: () -> Boolean,
        onCancelled: (() -> Unit)?,
        finish: () -> Unit
    ) {
        val retryOrFinish: () -> Unit = {
            if (retriesLeft > 0 && shouldContinue()) {
                mainHandler.postDelayed({
                    if (shouldContinue()) {
                        dispatchWithRetry(gesture, retriesLeft - 1, shouldContinue, onCancelled, finish)
                    } else {
                        finish()
                    }
                }, RETRY_DELAY_MS)
            } else {
                if (shouldContinue()) onCancelled?.invoke()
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

    companion object {
        private const val MAX_RETRIES = 1
        private const val RETRY_DELAY_MS = 90L
        private const val WATCHDOG_SLACK_MS = 2500L
        private const val MAX_STROKE_MS = 60_000L
        private const val DRAG_HOLD_CHUNK_MS = 600L
        private const val HOLD_CHUNK_MS = 650L

        @Volatile
        var instance: BotAccessibilityService? = null

        @Volatile
        var onEmergencyStop: (() -> Boolean)? = null
    }
}
