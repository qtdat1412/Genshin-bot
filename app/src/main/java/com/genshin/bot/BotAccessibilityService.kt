package com.genshin.bot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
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
        return when (val result = keyStopHandler.onKeyEvent(
            keyCode = event.keyCode,
            action = event.action,
            config = emergencyKeyConfig,
            isBotActive = isActive,
            isBotRunning = isRunning
        )) {
            is HardwareKeyResult.PassThrough -> super.onKeyEvent(event)
            is HardwareKeyResult.ConsumeOnly -> true
            is HardwareKeyResult.TriggerEmergency -> {
                val handled = onEmergencyAction?.invoke(result.action)
                    ?: onEmergencyStop?.invoke()
                    ?: false
                if (handled) true else super.onKeyEvent(event)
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
        val (width, height) = ScreenMetrics.realSize(this)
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
        shouldContinue: () -> Boolean = { true },
        onDone: ((GestureOutcome, Long) -> Unit)? = null
    ) {
        val (width, height) = ScreenMetrics.realSize(this)
        val cfg = humanizedInputConfig
        val (x, y) = HumanizedInputEngine.computeTapPoint(
            xPct = xPct,
            yPct = yPct,
            screenWidth = width,
            screenHeight = height,
            config = cfg,
            maxAllowedRadiusPx = jitterPx
        )
        val actualDuration = HumanizedInputEngine.jitterDurationMs(
            baseMs = holdMs,
            minMs = 100L,
            maxMs = MAX_STROKE_MS,
            config = cfg
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && actualDuration > HOLD_CHUNK_MS + 250L) {
            val startElapsedMs = SystemClock.elapsedRealtime()
            val finish = guardedOutcome(actualDuration + GESTURE_WATCHDOG_MARGIN_MS, startElapsedMs, onDone)
            dispatchChunkedHold(x, y, actualDuration, HOLD_CHUNK_MS, shouldContinue, finish)
            return
        }

        val path = Path().apply { moveTo(x, y) }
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
        val (width, height) = ScreenMetrics.realSize(this)
        val cfg = if (jitterPx <= 0) {
            HumanizedInputConfig(enabled = false)
        } else {
            humanizedInputConfig.copy(
                maxOffsetPx = minOf(humanizedInputConfig.maxOffsetPx, jitterPx)
            )
        }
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

    /**
     * Đẩy Joystick tiến thẳng chuẩn 2 pha cho Android / HyperOS:
     * 1) Vuốt thẳng đứng 120ms từ đúng tọa độ tâm Joystick lên đỉnh (x, apexY).
     * 2) Giữ liên tục tại đỉnh với vi chuyển động 1.5px trong suốt [holdMs].
     * TẮT hoàn toàn HumanizedInput để game không nuốt cử chỉ hoặc chạy chệch hướng.
     */
    fun pushJoystickForwardPercent(
        centerXPct: Float,
        centerYPct: Float,
        apexYPct: Float,
        holdMs: Long,
        swipeMs: Long = JoystickGesturePlanner.DEFAULT_SWIPE_MS,
        shouldContinue: () -> Boolean = { true },
        onDone: ((GestureOutcome, Long) -> Unit)? = null
    ) {
        val (width, height) = ScreenMetrics.realSize(this)
        val plan = JoystickGesturePlanner.buildPushPlan(
            centerXPct = centerXPct,
            centerYPct = centerYPct,
            apexYPct = apexYPct,
            screenWidth = width,
            screenHeight = height,
            holdDurationMs = holdMs,
            swipeDurationMs = swipeMs,
            chunkMs = JoystickGesturePlanner.DEFAULT_HOLD_CHUNK_MS
        )

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            // shortcut: API 24-25 lacks continueStroke, falls back to single straight swipe.
            val fallbackPath = Path().apply {
                moveTo(plan.centerX, plan.centerY)
                lineTo(plan.apexX, plan.apexY)
            }
            val totalMs = (plan.swipeDurationMs + plan.totalHoldDurationMs).coerceIn(100L, MAX_STROKE_MS)
            val stroke = GestureDescription.StrokeDescription(fallbackPath, 0L, totalMs)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchSafe(gesture, totalMs, onDone)
            return
        }

        val swipePath = Path().apply {
            moveTo(plan.centerX, plan.centerY)
            lineTo(plan.apexX, plan.apexY)
        }
        val firstStroke = GestureDescription.StrokeDescription(
            swipePath,
            0L,
            plan.swipeDurationMs,
            true
        )
        val firstGesture = GestureDescription.Builder().addStroke(firstStroke).build()
        val startElapsedMs = SystemClock.elapsedRealtime()
        val finish = guardedOutcome(
            plan.swipeDurationMs + plan.totalHoldDurationMs + GESTURE_WATCHDOG_MARGIN_MS,
            startElapsedMs,
            onDone
        )

        val dispatched = runCatching {
            dispatchGesture(
                firstGesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        dispatchPlannedJoystickChunks(
                            prevStroke = firstStroke,
                            chunks = plan.holdChunks,
                            index = 0,
                            shouldContinue = shouldContinue,
                            finish = finish
                        )
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        finish(GestureOutcome.CANCELLED)
                    }
                },
                null
            )
        }.getOrDefault(false)

        if (!dispatched) {
            finish(GestureOutcome.DISPATCH_FAILED)
        }
    }

    /** Giữ tương thích với mọi lời gọi cũ: uỷ quyền trực tiếp sang [pushJoystickForwardPercent] (tắt HumanizedInput). */
    fun dragAndHoldPercent(
        startXPct: Float,
        startYPct: Float,
        @Suppress("UNUSED_PARAMETER") endXPct: Float,
        endYPct: Float,
        holdMs: Long,
        dragMs: Long = JoystickGesturePlanner.DEFAULT_SWIPE_MS,
        @Suppress("UNUSED_PARAMETER") jitterPx: Int = 0,
        shouldContinue: () -> Boolean = { true },
        onDone: ((GestureOutcome, Long) -> Unit)? = null
    ) {
        pushJoystickForwardPercent(
            centerXPct = startXPct,
            centerYPct = startYPct,
            apexYPct = endYPct,
            holdMs = holdMs,
            swipeMs = dragMs,
            shouldContinue = shouldContinue,
            onDone = onDone
        )
    }

    private fun dispatchPlannedJoystickChunks(
        prevStroke: GestureDescription.StrokeDescription,
        chunks: List<JoystickHoldChunk>,
        index: Int,
        shouldContinue: () -> Boolean,
        finish: (GestureOutcome) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || index >= chunks.size) {
            finish(GestureOutcome.COMPLETED)
            return
        }
        val chunk = chunks[index]
        val keepGoing = shouldContinue()
        val path = Path().apply {
            moveTo(chunk.fromX, chunk.fromY)
            lineTo(chunk.toX, chunk.toY)
        }
        val duration = if (keepGoing) chunk.durationMs else 20L
        val willContinue = keepGoing && chunk.willContinue
        val nextStroke = prevStroke.continueStroke(path, 0L, duration, willContinue)
        val nextGesture = GestureDescription.Builder().addStroke(nextStroke).build()

        val ok = runCatching {
            dispatchGesture(
                nextGesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (willContinue) {
                            dispatchPlannedJoystickChunks(
                                prevStroke = nextStroke,
                                chunks = chunks,
                                index = index + 1,
                                shouldContinue = shouldContinue,
                                finish = finish
                            )
                        } else {
                            finish(GestureOutcome.COMPLETED)
                        }
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        finish(GestureOutcome.CANCELLED)
                    }
                },
                null
            )
        }.getOrDefault(false)

        if (!ok) {
            if (!willContinue) {
                dispatchReleaseWithRetry(nextGesture, duration, retriesLeft = 1) { outcome ->
                    finish(outcome)
                }
            } else {
                finish(GestureOutcome.DISPATCH_FAILED)
            }
        }
    }

    private fun dispatchChunkedHold(
        x: Float,
        y: Float,
        totalMs: Long,
        chunkMs: Long,
        shouldContinue: () -> Boolean,
        finish: (GestureOutcome) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            finish(GestureOutcome.COMPLETED)
            return
        }
        val firstMs = minOf(totalMs, chunkMs)
        val remaining = (totalMs - firstMs).coerceAtLeast(0L)
        val willContinue = remaining > 0L && shouldContinue()
        val altY = (y - 1.5f).coerceAtLeast(1f)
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
                                finish = finish
                            )
                        } else {
                            finish(GestureOutcome.COMPLETED)
                        }
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        finish(GestureOutcome.CANCELLED)
                    }
                },
                null
            )
        }.getOrDefault(false)
        if (!dispatched) {
            finish(GestureOutcome.DISPATCH_FAILED)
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
        finish: (GestureOutcome) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            finish(GestureOutcome.COMPLETED)
            return
        }
        val altY = (baseY - 1.5f).coerceAtLeast(1f)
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
                                finish = finish
                            )
                        } else {
                            finish(GestureOutcome.COMPLETED)
                        }
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        finish(GestureOutcome.CANCELLED)
                    }
                },
                null
            )
        }.getOrDefault(false)

        if (!ok) {
            if (!willContinue) {
                dispatchReleaseWithRetry(nextGesture, stepMs, retriesLeft = 1) { outcome ->
                    finish(outcome)
                }
            } else {
                finish(GestureOutcome.DISPATCH_FAILED)
            }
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

    private fun guardedOutcome(
        timeoutMs: Long,
        startElapsedMs: Long,
        onDone: ((GestureOutcome, Long) -> Unit)?
    ): (GestureOutcome) -> Unit {
        val finished = AtomicBoolean(false)
        val holder = arrayOfNulls<Runnable>(1)
        val finish: (GestureOutcome) -> Unit = { outcome ->
            if (finished.compareAndSet(false, true)) {
                holder[0]?.let { watchdogHandler.removeCallbacks(it) }
                val elapsed = (SystemClock.elapsedRealtime() - startElapsedMs).coerceAtLeast(0L)
                onDone?.invoke(outcome, elapsed)
            }
        }
        val watchdog = Runnable { finish(GestureOutcome.TIMED_OUT) }
        holder[0] = watchdog
        watchdogHandler.postDelayed(watchdog, timeoutMs.coerceAtLeast(GESTURE_WATCHDOG_MARGIN_MS))
        return finish
    }

    private fun dispatchSafe(
        gesture: GestureDescription,
        expectedDurationMs: Long,
        onDone: ((GestureOutcome, Long) -> Unit)?
    ) {
        val startElapsedMs = SystemClock.elapsedRealtime()
        val finish = guardedOutcome(
            expectedDurationMs.coerceAtLeast(50L) + GESTURE_WATCHDOG_MARGIN_MS,
            startElapsedMs,
            onDone
        )

        val dispatched = runCatching {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        finish(GestureOutcome.COMPLETED)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        finish(GestureOutcome.CANCELLED)
                    }
                },
                null
            )
        }.getOrDefault(false)

        if (!dispatched) {
            finish(GestureOutcome.DISPATCH_FAILED)
        }
    }

    companion object {
        private const val GESTURE_WATCHDOG_MARGIN_MS = 2_500L
        private const val RELEASE_RETRY_DELAY_MS = 90L
        private const val MAX_STROKE_MS = 60_000L
        private const val HOLD_CHUNK_MS = 650L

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
