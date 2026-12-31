package com.genshin.bot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.os.Handler
import androidx.annotation.RequiresApi
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

/**
 * Hàng đợi tuần tự hóa mọi cử chỉ `dispatchGesture` (bao gồm chuỗi `continueStroke`),
 * chống Android/HyperOS hủy ngang cử chỉ trước khi phát 2 lệnh chồng lên nhau.
 */
class GestureDispatchQueue {
    private val lock = Any()
    private var busy = false
    private val pending = ArrayDeque<(() -> Unit) -> Unit>()

    fun isBusy(): Boolean = synchronized(lock) { busy }
    fun pendingCount(): Int = synchronized(lock) { pending.size }

    fun enqueue(task: (onSlotReleased: () -> Unit) -> Unit) {
        var shouldRunNow = false
        synchronized(lock) {
            if (!busy) {
                busy = true
                shouldRunNow = true
            } else {
                pending.addLast(task)
            }
        }
        if (shouldRunNow) {
            runTask(task)
        }
    }

    private fun runTask(task: (onSlotReleased: () -> Unit) -> Unit) {
        val released = AtomicBoolean(false)
        val release: () -> Unit = {
            if (released.compareAndSet(false, true)) {
                val next = synchronized(lock) {
                    if (pending.isEmpty()) {
                        busy = false
                        null
                    } else {
                        pending.removeFirst()
                    }
                }
                if (next != null) {
                    runTask(next)
                }
            }
        }
        try {
            task(release)
        } catch (_: Throwable) {
            release()
        }
    }

    fun clearAll() {
        synchronized(lock) {
            pending.clear()
            busy = false
        }
    }
}

class BotAccessibilityService : AccessibilityService() {

    private val watchdogHandler = Handler(Looper.getMainLooper())
    private val keyStopHandler = HardwareKeyStopHandler()
    private val gestureQueue = GestureDispatchQueue()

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
        gestureQueue.clearAll()
        keyStopHandler.reset()
        if (instance === this) instance = null
        onServiceDisconnected?.invoke()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        watchdogHandler.removeCallbacksAndMessages(null)
        gestureQueue.clearAll()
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
        val durationMs = if (cfg.enabled) {
            Random.nextLong(
                MobilePartySlotMapper.HYPEROS_TAP_MIN_MS,
                MobilePartySlotMapper.HYPEROS_TAP_MAX_MS + 1L
            )
        } else {
            MobilePartySlotMapper.HYPEROS_TAP_DEFAULT_MS
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        dispatchSafe(gesture, durationMs, onDone)
    }

    fun holdPercent(
        xPct: Float,
        yPct: Float,
        holdMs: Long = 800L,
        jitterPx: Int = 8,
        exactDuration: Boolean = false,
        chunkMs: Long = HOLD_CHUNK_MS,
        shouldContinue: () -> Boolean = { true },
        onDone: ((GestureOutcome, Long) -> Unit)? = null
    ) {
        val (width, height) = ScreenMetrics.realSize(this)
        val cfg = if (jitterPx <= 0) HumanizedInputConfig(enabled = false) else humanizedInputConfig
        val (x, y) = HumanizedInputEngine.computeTapPoint(
            xPct = xPct,
            yPct = yPct,
            screenWidth = width,
            screenHeight = height,
            config = cfg,
            maxAllowedRadiusPx = jitterPx
        )
        val actualDuration = if (exactDuration) {
            holdMs.coerceIn(100L, MAX_STROKE_MS)
        } else {
            HumanizedInputEngine.jitterDurationMs(
                baseMs = holdMs,
                minMs = 100L,
                maxMs = MAX_STROKE_MS,
                config = cfg
            )
        }
        val safeChunkMs = chunkMs.coerceAtLeast(MIN_HOLD_CHUNK_MS)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && actualDuration > safeChunkMs) {
            gestureQueue.enqueue { releaseSlot ->
                val startElapsedMs = SystemClock.elapsedRealtime()
                val finish = guardedOutcome(actualDuration + GESTURE_WATCHDOG_MARGIN_MS, startElapsedMs) { outcome, elapsed ->
                    releaseSlot()
                    onDone?.invoke(outcome, elapsed)
                }
                dispatchChunkedHold(x, y, actualDuration, safeChunkMs, shouldContinue, finish)
            }
            return
        }

        // Luôn kèm vi dịch chuyển 1.5px để tránh Path độ dài 0 bị Android cắt ngang
        val altY = computeMicroShiftY(y)
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x, altY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, actualDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        dispatchSafe(gesture, actualDuration, onDone)
    }

    /** Giữ lì tâm nút Đánh (HOLD_ATTACK) bằng 1 nét liền mạch (tối thiểu >= 1500ms/đoạn), cấm băm 400ms gây rớt cảm ứng HyperOS. */
    fun holdAttackPercent(
        xPct: Float,
        yPct: Float,
        holdMs: Long,
        chunkMs: Long = HOLD_ATTACK_CHUNK_MS,
        shouldContinue: () -> Boolean = { true },
        onDone: ((GestureOutcome, Long) -> Unit)? = null
    ) {
        holdPercent(
            xPct = xPct,
            yPct = yPct,
            holdMs = holdMs,
            jitterPx = 0,
            exactDuration = true,
            chunkMs = chunkMs.coerceAtLeast(MIN_HOLD_ATTACK_STROKE_MS),
            shouldContinue = shouldContinue,
            onDone = onDone
        )
    }

    /** Vuốt ngang thuần trên nửa phải màn hình (không nhiễu cong) để xoay camera về hướng Bắc. */
    fun swipeCameraHorizontalPx(
        swipePx: Int,
        durationMs: Long = 210L,
        onDone: ((GestureOutcome, Long) -> Unit)? = null
    ) {
        val (width, height) = ScreenMetrics.realSize(this)
        val safeW = width.coerceAtLeast(320).toFloat()
        val safeH = height.coerceAtLeast(320).toFloat()
        val startX = (safeW * MinimapHeadingDetector.CAMERA_SWIPE_START_X_PCT).coerceIn(safeW * 0.45f, safeW * 0.90f)
        val y = (safeH * MinimapHeadingDetector.CAMERA_SWIPE_Y_PCT).coerceIn(16f, safeH - 16f)
        val endX = (startX + swipePx.toFloat()).coerceIn(safeW * 0.40f, safeW * 0.95f)
        if (kotlin.math.abs(endX - startX) < 4f) {
            onDone?.invoke(GestureOutcome.COMPLETED, 0L)
            return
        }
        val path = Path().apply {
            moveTo(startX, y)
            lineTo(endX, y)
        }
        val safeDur = durationMs.coerceIn(90L, 600L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, safeDur)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchSafe(gesture, safeDur, onDone)
    }

    /**
     * Đẩy Joystick thẳng lên nhưng chia Pha 2 thành từng đoạn [chunkMs] (mặc định 250ms) qua `continueStroke`
     * để khi Đôi mắt phát hiện `INTERACT` ("Bắt đầu" / "Cổ Thụ") thì nhả ngón tay ra ngay lập tức.
     */
    fun pushJoystickUntilStopPercent(
        centerXPct: Float,
        centerYPct: Float,
        apexYPct: Float,
        maxHoldMs: Long,
        chunkMs: Long = VISION_WALK_CHUNK_MS,
        shouldContinue: () -> Boolean,
        onDone: ((GestureOutcome, Long) -> Unit)? = null
    ): JoystickPushPlan {
        val (width, height) = ScreenMetrics.realSize(this)
        val plan = JoystickGesturePlanner.buildPushPlan(
            centerXPct = centerXPct,
            centerYPct = centerYPct,
            apexYPct = apexYPct,
            screenWidth = width,
            screenHeight = height,
            holdDurationMs = maxHoldMs,
            swipeDurationMs = JoystickGesturePlanner.DEFAULT_SWIPE_MS
        )
        val strokes = buildVerticalJoystickStrokes(plan)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return pushJoystickForwardPercent(
                centerXPct = centerXPct,
                centerYPct = centerYPct,
                apexYPct = apexYPct,
                holdMs = maxHoldMs,
                shouldContinue = shouldContinue,
                onDone = onDone
            )
        }
        val safeChunk = chunkMs.coerceAtLeast(MIN_HOLD_CHUNK_MS)
        dispatchChunkedJoystick(plan, strokes, safeChunk, shouldContinue, onDone)
        return plan
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun dispatchChunkedJoystick(
        plan: JoystickPushPlan,
        strokes: JoystickVerticalStrokes,
        safeChunk: Long,
        shouldContinue: () -> Boolean,
        onDone: ((GestureOutcome, Long) -> Unit)?
    ) {
        val swipePath = Path().apply {
            moveTo(strokes.phase1StartX, strokes.phase1StartY)
            lineTo(strokes.phase1EndX, strokes.phase1EndY)
        }
        val stroke1 = GestureDescription.StrokeDescription(swipePath, 0L, plan.swipeDurationMs, true)
        val phase1Gesture = GestureDescription.Builder().addStroke(stroke1).build()
        gestureQueue.enqueue { releaseSlot ->
            val startElapsedMs = SystemClock.elapsedRealtime()
            val finish = guardedOutcome(
                plan.swipeDurationMs + plan.totalHoldDurationMs + GESTURE_WATCHDOG_MARGIN_MS,
                startElapsedMs
            ) { outcome, elapsed ->
                releaseSlot()
                onDone?.invoke(outcome, elapsed)
            }
            val dispatched = runCatching {
                dispatchGesture(
                    phase1Gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            continueHoldChunks(
                                prevStroke = stroke1,
                                x = strokes.phase2StartX,
                                baseY = strokes.phase2StartY,
                                atAltY = false,
                                remainingMs = plan.totalHoldDurationMs,
                                chunkMs = safeChunk,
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
     * Đẩy Joystick tiến thẳng chuẩn 2 pha `continueStroke` cho Android API 26+:
     * - Pha 1: `StrokeDescription(swipePath, 0L, 120L, true)` vuốt nhanh 120ms từ đúng Tâm Joystick (x, y) lên (x, y - radius).
     * - Pha 2: Ngay trong `onCompleted` của Pha 1, gọi `stroke1.continueStroke(holdPath, 0L, holdDurationMs, false)`
     *   giữ nguyên ngón tay tại đỉnh (vi chuyển động 1px) trong suốt [holdMs].
     * TẮT hoàn toàn HumanizedInput cho cả 2 pha để tránh lỗi chia tốc độ PathMeasure và lệch hướng.
     */
    fun pushJoystickForwardPercent(
        centerXPct: Float,
        centerYPct: Float,
        apexYPct: Float,
        holdMs: Long,
        swipeMs: Long = JoystickGesturePlanner.DEFAULT_SWIPE_MS,
        shouldContinue: () -> Boolean = { true },
        onPlanReady: ((JoystickPushPlan) -> Unit)? = null,
        onDone: ((GestureOutcome, Long) -> Unit)? = null
    ): JoystickPushPlan {
        val (width, height) = ScreenMetrics.realSize(this)
        val plan = JoystickGesturePlanner.buildPushPlan(
            centerXPct = centerXPct,
            centerYPct = centerYPct,
            apexYPct = apexYPct,
            screenWidth = width,
            screenHeight = height,
            holdDurationMs = holdMs,
            swipeDurationMs = swipeMs
        )
        onPlanReady?.invoke(plan)

        val strokes = buildVerticalJoystickStrokes(plan)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            // shortcut: API 24-25 lacks continueStroke, falls back to single straight swipe.
            val fallbackPath = Path().apply {
                moveTo(strokes.phase1StartX, strokes.phase1StartY)
                lineTo(strokes.phase1EndX, strokes.phase1EndY)
            }
            val totalMs = (plan.swipeDurationMs + plan.totalHoldDurationMs).coerceIn(100L, MAX_STROKE_MS)
            val stroke = GestureDescription.StrokeDescription(fallbackPath, 0L, totalMs)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchSafe(gesture, totalMs, onDone)
            return plan
        }

        dispatchTwoPhaseJoystick(plan, strokes, shouldContinue, onDone)
        return plan
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun dispatchTwoPhaseJoystick(
        plan: JoystickPushPlan,
        strokes: JoystickVerticalStrokes,
        shouldContinue: () -> Boolean,
        onDone: ((GestureOutcome, Long) -> Unit)?
    ) {
        val swipePath = Path().apply {
            moveTo(strokes.phase1StartX, strokes.phase1StartY)
            lineTo(strokes.phase1EndX, strokes.phase1EndY)
        }
        val stroke1 = GestureDescription.StrokeDescription(
            swipePath,
            0L,
            plan.swipeDurationMs,
            plan.phase1WillContinue
        )
        val phase1Gesture = GestureDescription.Builder().addStroke(stroke1).build()
        gestureQueue.enqueue { releaseSlot ->
            val startElapsedMs = SystemClock.elapsedRealtime()
            val finish = guardedOutcome(
                plan.swipeDurationMs + plan.totalHoldDurationMs + GESTURE_WATCHDOG_MARGIN_MS,
                startElapsedMs
            ) { outcome, elapsed ->
                releaseSlot()
                onDone?.invoke(outcome, elapsed)
            }

            val dispatched = runCatching {
                dispatchGesture(
                    phase1Gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            val holdPath = Path().apply {
                                moveTo(strokes.phase2StartX, strokes.phase2StartY)
                                lineTo(strokes.phase2EndX, strokes.phase2EndY)
                            }
                            val keepHolding = shouldContinue()
                            val phase2Duration = if (keepHolding) plan.totalHoldDurationMs else 20L
                            val stroke2 = stroke1.continueStroke(
                                holdPath,
                                0L,
                                phase2Duration,
                                plan.phase2WillContinue
                            )
                            val phase2Gesture = GestureDescription.Builder().addStroke(stroke2).build()
                            val okPhase2 = runCatching {
                                dispatchGesture(
                                    phase2Gesture,
                                    object : GestureResultCallback() {
                                        override fun onCompleted(gd: GestureDescription?) {
                                            finish(if (keepHolding) GestureOutcome.COMPLETED else GestureOutcome.CANCELLED)
                                        }

                                        override fun onCancelled(gd: GestureDescription?) {
                                            finish(GestureOutcome.CANCELLED)
                                        }
                                    },
                                    null
                                )
                            }.getOrDefault(false)

                            if (!okPhase2) {
                                dispatchReleaseWithRetry(phase2Gesture, phase2Duration, retriesLeft = 1) { outcome ->
                                    finish(outcome)
                                }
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
    }

    /** Hàm chạy thẳng tới chìa dùng chung cho cả nút "Bắt đầu" và "Test chạy tới chìa" (Joystick 2 pha khóa trục X). */
    fun runToKey(
        centerXPct: Float,
        centerYPct: Float,
        apexYPct: Float,
        durationMs: Long,
        shouldContinue: () -> Boolean = { true },
        onPlanReady: ((JoystickPushPlan) -> Unit)? = null,
        onDone: ((GestureOutcome, Long) -> Unit)? = null
    ): JoystickPushPlan = pushJoystickForwardPercent(
        centerXPct = centerXPct,
        centerYPct = centerYPct,
        apexYPct = apexYPct,
        holdMs = durationMs,
        swipeMs = JoystickGesturePlanner.DEFAULT_SWIPE_MS,
        shouldContinue = shouldContinue,
        onPlanReady = onPlanReady,
        onDone = onDone
    )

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

    @RequiresApi(Build.VERSION_CODES.O)
    private fun dispatchChunkedHold(
        x: Float,
        y: Float,
        totalMs: Long,
        chunkMs: Long,
        shouldContinue: () -> Boolean,
        finish: (GestureOutcome) -> Unit
    ) {
        val firstMs = minOf(totalMs, chunkMs)
        val remaining = (totalMs - firstMs).coerceAtLeast(0L)
        val willContinue = remaining > 0L && shouldContinue()
        val altY = computeMicroShiftY(y)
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

    @RequiresApi(Build.VERSION_CODES.O)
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
        val altY = computeMicroShiftY(baseY)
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
        // Đã nằm trong slot đang giữ của gestureQueue (nhả ngón tay của chuỗi continueStroke) -> phát trực tiếp.
        dispatchRawDirect(gesture, expectedDurationMs) { outcome, _ ->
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
        gestureQueue.enqueue { releaseSlot ->
            dispatchRawDirect(gesture, expectedDurationMs) { outcome, elapsed ->
                releaseSlot()
                onDone?.invoke(outcome, elapsed)
            }
        }
    }

    private fun dispatchRawDirect(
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

    data class JoystickVerticalStrokes(
        val phase1StartX: Float,
        val phase1StartY: Float,
        val phase1EndX: Float,
        val phase1EndY: Float,
        val phase2StartX: Float,
        val phase2StartY: Float,
        val phase2EndX: Float,
        val phase2EndY: Float
    )

    data class HoldMicroStroke(
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val durationMs: Long,
        val willContinue: Boolean
    )

    companion object {
        private const val GESTURE_WATCHDOG_MARGIN_MS = 2_500L
        private const val RELEASE_RETRY_DELAY_MS = 90L
        private const val MAX_STROKE_MS = 60_000L
        private const val MIN_HOLD_CHUNK_MS = 180L
        const val MIN_HOLD_ATTACK_STROKE_MS = 1_500L
        const val HOLD_ATTACK_CHUNK_MS = 9_000L
        const val VISION_WALK_CHUNK_MS = 250L
        const val HOLD_CHUNK_MS = 1_600L
        const val HOLD_MICRO_SHIFT_PX = 1.5f

        fun computeMicroShiftY(baseY: Float): Float =
            if (baseY >= 2.5f) baseY - HOLD_MICRO_SHIFT_PX else baseY + HOLD_MICRO_SHIFT_PX

        /** Sinh nét giữ nút Đánh liền mạch với vi dịch chuyển 1.5px; nếu vượt chunkMs thì chia đều để không có đoạn dư < 1500ms. */
        fun buildHoldMicroShiftStrokes(
            centerX: Float,
            centerY: Float,
            totalHoldMs: Long,
            chunkMs: Long = HOLD_ATTACK_CHUNK_MS
        ): List<HoldMicroStroke> {
            val safeTotal = totalHoldMs.coerceIn(100L, MAX_STROKE_MS)
            val safeChunk = chunkMs.coerceAtLeast(MIN_HOLD_ATTACK_STROKE_MS)
            val segmentCount = ((safeTotal + safeChunk - 1L) / safeChunk).toInt().coerceAtLeast(1)
            val baseSegmentMs = safeTotal / segmentCount
            val remainderMs = safeTotal % segmentCount
            val altY = computeMicroShiftY(centerY)
            val out = ArrayList<HoldMicroStroke>(segmentCount)
            var atAlt = false
            for (i in 0 until segmentCount) {
                val stepMs = baseSegmentMs + if (i < remainderMs) 1L else 0L
                val fromY = if (atAlt) altY else centerY
                val toY = if (atAlt) centerY else altY
                out += HoldMicroStroke(
                    startX = centerX,
                    startY = fromY,
                    endX = centerX,
                    endY = toY,
                    durationMs = stepMs,
                    willContinue = i < segmentCount - 1
                )
                atAlt = !atAlt
            }
            return out
        }

        /** Khóa cứng trục X tuyệt đối (x_end == x_start == centerX) cho cả 2 pha continueStroke của Joystick. */
        fun buildVerticalJoystickStrokes(plan: JoystickPushPlan): JoystickVerticalStrokes {
            val fixedX = plan.centerX
            return JoystickVerticalStrokes(
                phase1StartX = fixedX,
                phase1StartY = plan.centerY,
                phase1EndX = fixedX,
                phase1EndY = plan.apexY,
                phase2StartX = fixedX,
                phase2StartY = plan.apexY,
                phase2EndX = fixedX,
                phase2EndY = plan.altApexY
            )
        }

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
