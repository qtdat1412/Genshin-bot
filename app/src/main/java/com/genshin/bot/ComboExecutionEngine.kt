package com.genshin.bot

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

enum class GestureOutcome {
    COMPLETED,
    CANCELLED,
    DISPATCH_FAILED,
    TIMED_OUT;

    fun toCallbackLogLabel(): String = when (this) {
        COMPLETED -> "onCompleted"
        CANCELLED -> "onCancelled"
        DISPATCH_FAILED -> "onCancelled(dispatch_failed)"
        TIMED_OUT -> "onCancelled(timeout)"
    }
}

data class StepTimingResult(
    val retrySameStep: Boolean,
    val nextDelayMs: Long,
    val pauseDueToFailures: Boolean,
    val lagDriftMs: Long,
    val logMessage: String?
)

class FrameDropGuard(
    private val lagSpikeThresholdMs: Long = DEFAULT_LAG_SPIKE_THRESHOLD_MS,
    private val maxExtraSettleMs: Long = DEFAULT_MAX_EXTRA_SETTLE_MS,
    private val retryBackoffMs: Long = DEFAULT_RETRY_BACKOFF_MS,
    private val maxStepRetries: Int = DEFAULT_MAX_STEP_RETRIES,
    private val maxConsecutiveFailures: Int = DEFAULT_MAX_CONSECUTIVE_FAILURES
) {
    var consecutiveFailures: Int = 0
        private set

    var currentStepRetries: Int = 0
        private set

    fun onGestureResult(
        stepName: String,
        outcome: GestureOutcome,
        expectedGestureMs: Long,
        actualElapsedMs: Long,
        baseDelayMs: Long
    ): StepTimingResult {
        val safeBaseDelay = baseDelayMs.coerceAtLeast(MIN_STEP_DELAY_MS)
        if (outcome == GestureOutcome.COMPLETED) {
            consecutiveFailures = 0
            currentStepRetries = 0
            val safeExpected = expectedGestureMs.coerceAtLeast(0L)
            val safeActual = actualElapsedMs.coerceAtLeast(0L)
            val driftMs = (safeActual - safeExpected).coerceAtLeast(0L)
            return if (driftMs >= lagSpikeThresholdMs) {
                val extraSettle = (driftMs / 2L).coerceIn(MIN_EXTRA_SETTLE_MS, maxExtraSettleMs)
                StepTimingResult(
                    retrySameStep = false,
                    nextDelayMs = safeBaseDelay + extraSettle,
                    pauseDueToFailures = false,
                    lagDriftMs = driftMs,
                    logMessage = "Lag +${driftMs}ms — giãn nhịp +${extraSettle}ms"
                )
            } else {
                StepTimingResult(
                    retrySameStep = false,
                    nextDelayMs = safeBaseDelay,
                    pauseDueToFailures = false,
                    lagDriftMs = 0L,
                    logMessage = null
                )
            }
        }

        consecutiveFailures++
        if (consecutiveFailures >= maxConsecutiveFailures) {
            return StepTimingResult(
                retrySameStep = false,
                nextDelayMs = 0L,
                pauseDueToFailures = true,
                lagDriftMs = 0L,
                logMessage = "Lỗi cảm ứng liên tiếp ($consecutiveFailures) — tự tạm dừng"
            )
        }

        if (currentStepRetries < maxStepRetries) {
            currentStepRetries++
            return StepTimingResult(
                retrySameStep = true,
                nextDelayMs = retryBackoffMs,
                pauseDueToFailures = false,
                lagDriftMs = 0L,
                logMessage = "Thử lại $stepName (${outcome.name})"
            )
        }

        currentStepRetries = 0
        return StepTimingResult(
            retrySameStep = false,
            nextDelayMs = safeBaseDelay + FAILED_STEP_EXTRA_WAIT_MS,
            pauseDueToFailures = false,
            lagDriftMs = 0L,
            logMessage = "Bỏ qua $stepName (${outcome.name})"
        )
    }

    fun reset() {
        consecutiveFailures = 0
        currentStepRetries = 0
    }

    companion object {
        const val MIN_STEP_DELAY_MS = 80L
        const val MIN_EXTRA_SETTLE_MS = 120L
        const val DEFAULT_LAG_SPIKE_THRESHOLD_MS = 250L
        const val DEFAULT_MAX_EXTRA_SETTLE_MS = 800L
        const val DEFAULT_RETRY_BACKOFF_MS = 220L
        const val FAILED_STEP_EXTRA_WAIT_MS = 150L
        const val DEFAULT_MAX_STEP_RETRIES = 1
        const val DEFAULT_MAX_CONSECUTIVE_FAILURES = 4
    }
}

sealed class LoopStartDecision {
    data object Ignored : LoopStartDecision()
    data class AutoStopped(val reason: String) : LoopStartDecision()
    data object PausedForAccessibility : LoopStartDecision()
    data class Proceed(val stepIndex: Int, val loopNumber: Int, val isResumingMidLoop: Boolean) : LoopStartDecision()
}

sealed class StepDispatchDecision {
    data object Ignored : StepDispatchDecision()
    data object PausedForAccessibility : StepDispatchDecision()
    data object LoopCompleted : StepDispatchDecision()
    data class Execute(val action: ResinAction, val stepIndex: Int, val totalSteps: Int) : StepDispatchDecision()
}

sealed class StepAdvanceDecision {
    data object Ignored : StepAdvanceDecision()
    data class AutoPaused(val reason: String) : StepAdvanceDecision()
    data class AutoStopped(val reason: String) : StepAdvanceDecision()
    data class WaitThenNextStep(val delayMs: Long, val nextStepIndex: Int, val isRetry: Boolean) : StepAdvanceDecision()
    data class WaitThenNextLoop(val delayMs: Long) : StepAdvanceDecision()
}

sealed class ResumeDecision {
    data object NotPaused : ResumeDecision()
    data object BlockedNoAccessibility : ResumeDecision()
    data object NoActiveTeam : ResumeDecision()
    data class Resumed(val token: Int, val team: ResinTeam, val resumeStepIndex: Int) : ResumeDecision()
    data class ResumedPlan(val token: Int, val plan: ResinPlan, val resumeStepIndex: Int) : ResumeDecision()
}

sealed class BurstCheckDecision {
    data class FireBurst(val waitMs: Long) : BurstCheckDecision()
    data class SkipToFallback(
        val fallbackButton: BotButton,
        val waitMs: Long,
        val skipLog: String
    ) : BurstCheckDecision()
}

class ComboExecutionEngine(
    val session: BotSessionController,
    val frameDropGuard: FrameDropGuard = FrameDropGuard()
) {
    var activeTeam: ResinTeam? = null
        private set

    var activePlan: ResinPlan? = null
        private set

    var steps: List<ResinAction> = emptyList()
        private set

    var currentStepIndex: Int = 0
        private set

    var activeSlot: Int = 1
        private set

    var runToken: Int = 0
        private set

    var pausedByAccessibilityLoss: Boolean = false
        private set

    @Volatile
    var domainCleared: Boolean = false
        private set

    @Volatile
    var lastClearedBannerText: String? = null
        private set

    fun resetDomainCleared() {
        domainCleared = false
        lastClearedBannerText = null
    }

    fun markDomainCleared(detectedText: String) {
        lastClearedBannerText = detectedText
        domainCleared = true
    }

    /** Cập nhật ngay `activeSlot` thực tế sau khi thao tác bấm nút đổi nhân vật UI_1..3 hoàn tất. */
    fun syncActiveSlotAfterSwitch(uiButton: BotButton): Int {
        if (MobilePartySlotMapper.isSwitchButton(uiButton)) {
            activeSlot = MobilePartySlotMapper.nextActiveSlot(activeSlot, uiButton)
        }
        return activeSlot
    }

    fun startCombo(team: ResinTeam, nowMs: Long): Int {
        return startPlan(ResinDomainConfig.presetPlan(team), nowMs, presetTeam = team)
    }

    fun startPlan(plan: ResinPlan, nowMs: Long, presetTeam: ResinTeam? = null): Int {
        val safeStartSlot = plan.startActiveSlot.coerceIn(1, 4)
        val lockedSteps = ResinDomainConfig.enforceAnimationLocks(
            ResinDomainConfig.withSlots(plan.steps, startActive = safeStartSlot)
        )
        activeTeam = presetTeam
        activePlan = plan.copy(steps = lockedSteps, startActiveSlot = safeStartSlot)
        steps = lockedSteps
        currentStepIndex = 0
        activeSlot = safeStartSlot
        pausedByAccessibilityLoss = false
        resetDomainCleared()
        frameDropGuard.reset()
        runToken++
        session.start(nowMs, "Bí cảnh (${plan.displayName})")
        return runToken
    }

    fun beginLoop(token: Int, nowMs: Long, accessibilityAvailable: Boolean): LoopStartDecision {
        if (token != runToken || !session.isRunning || activePlan == null || steps.isEmpty()) {
            return LoopStartDecision.Ignored
        }
        val stopReason = session.checkAutoStop(nowMs)
        if (stopReason != null) {
            stop(nowMs, stopReason)
            return LoopStartDecision.AutoStopped(stopReason)
        }
        if (!accessibilityAvailable) {
            onAccessibilityLost(nowMs)
            return LoopStartDecision.PausedForAccessibility
        }
        val resumingMidLoop = currentStepIndex > 0 && currentStepIndex < steps.size
        val loopNumber = if (resumingMidLoop) {
            session.loopCount.coerceAtLeast(1)
        } else {
            currentStepIndex = 0
            session.recordLoop()
        }
        return LoopStartDecision.Proceed(
            stepIndex = currentStepIndex,
            loopNumber = loopNumber,
            isResumingMidLoop = resumingMidLoop
        )
    }

    fun nextAction(token: Int, nowMs: Long, accessibilityAvailable: Boolean): StepDispatchDecision {
        if (token != runToken || !session.isRunning || activePlan == null) {
            return StepDispatchDecision.Ignored
        }
        if (!accessibilityAvailable) {
            onAccessibilityLost(nowMs)
            return StepDispatchDecision.PausedForAccessibility
        }
        while (currentStepIndex < steps.size) {
            val raw = steps[currentStepIndex]
            if (MobilePartySlotMapper.isSwitchButton(raw.button) && raw.slot in 1..4) {
                val mappedBtn = MobilePartySlotMapper.slotButtonFor(activeSlot, raw.slot)
                if (mappedBtn == null) {
                    // targetSlot == activeSlot -> bỏ qua thao tác đổi trùng nhân vật đang đứng sân
                    currentStepIndex++
                    continue
                }
                val resolved = if (mappedBtn == raw.button) raw else raw.copy(button = mappedBtn)
                return StepDispatchDecision.Execute(
                    action = resolved,
                    stepIndex = currentStepIndex,
                    totalSteps = steps.size
                )
            }
            val synced = if (raw.slot == activeSlot) raw else raw.copy(slot = activeSlot)
            return StepDispatchDecision.Execute(
                action = synced,
                stepIndex = currentStepIndex,
                totalSteps = steps.size
            )
        }
        return StepDispatchDecision.LoopCompleted
    }

    /** Tính ngưỡng delay tối thiểu an toàn cho bước hiện tại để Humanized jitter không cắt phạm animation lock. */
    fun minSafeStepDelayMs(stepIndex: Int = currentStepIndex): Long {
        val step = steps.getOrNull(stepIndex) ?: return FrameDropGuard.MIN_STEP_DELAY_MS
        val nextStep = steps.getOrNull(stepIndex + 1)
        val nextIsSwitch = nextStep?.let { MobilePartySlotMapper.isSwitchButton(it.button) } == true
        val nextIsBurst = nextStep?.let {
            it.button == BotButton.BURST_Q || it.type == ResinActionType.CHECK_BURST_Q
        } == true
        return when {
            MobilePartySlotMapper.isSwitchButton(step.button) ->
                step.delayMs.coerceAtLeast(ResinDomainConfig.MIN_POST_SWITCH_DELAY_MS)
            step.button == BotButton.BURST_Q || step.type == ResinActionType.CHECK_BURST_Q ->
                maxOf(ResinDomainConfig.minBurstLockMs(step, nextIsSwitch), step.burstWaitMs)
            step.button == BotButton.SKILL_E && nextIsBurst ->
                step.delayMs.coerceAtLeast(FrameDropGuard.MIN_STEP_DELAY_MS)
            else -> FrameDropGuard.MIN_STEP_DELAY_MS
        }
    }

    /**
     * Định dạng dòng mini-log rõ ràng cho bước đang thực thi:
     * - Bước đổi nhân vật: `[Slot 1->4 | UI_3] Aino: E -> E -> Q`
     * - Bước kỹ năng đứng sân: `[Slot 4] Aino Q (theo nhịp 2100ms)`
     */
    fun formatStepExecutionLog(
        stepIndex: Int,
        action: ResinAction,
        suffix: String? = null
    ): String {
        if (MobilePartySlotMapper.isSwitchButton(action.button)) {
            val fromSlot = activeSlot
            val toSlot = if (action.slot in 1..4) {
                action.slot
            } else {
                MobilePartySlotMapper.nextActiveSlot(fromSlot, action.button)
            }
            val upcoming = ArrayList<ResinAction>(16)
            var idx = stepIndex + 1
            while (idx < steps.size && !MobilePartySlotMapper.isSwitchButton(steps[idx].button)) {
                upcoming += steps[idx]
                idx++
            }
            val charName = action.actorName.ifBlank {
                action.name.removePrefix("Sang ").removePrefix("Về ").trim()
            }
            return formatSwitchLogLine(fromSlot, toSlot, action.button, charName, upcoming)
        }
        val slotNum = if (action.slot in 1..4) action.slot else activeSlot
        val tail = if (suffix.isNullOrBlank()) "" else " $suffix"
        return "[Slot $slotNum] ${action.name}$tail"
    }

    fun formatBurstSkipLog(slot: Int, stepName: String = "", detail: String? = null): String {
        val safeSlot = (if (slot in 1..4) slot else activeSlot).coerceIn(1, 4)
        val namePart = if (stepName.isBlank()) "" else " ($stepName)"
        val detailPart = if (detail.isNullOrBlank()) "" else " — $detail"
        return "[Soi Q] Bỏ qua Q ở Slot $safeSlot$namePart$detailPart"
    }

    /**
     * Đánh giá `Soi Q` tại đúng thời điểm bước [step] thực thi (chỉ gọi SAU KHI đã chờ xong toàn bộ delay thoát hoạt ảnh
     * của bước `E` liền trước). Nếu `Soi Q` quyết định bỏ qua (`ready == false`), trả về log `[Soi Q] Bỏ qua Q ở Slot X`.
     */
    fun evaluateBurstStep(
        step: ResinAction,
        bypassBurstColorCheck: Boolean,
        inspectBurstReady: (slot: Int) -> Boolean?,
        detailReason: String? = null
    ): BurstCheckDecision {
        val slotNum = (if (step.slot in 1..4) step.slot else activeSlot).coerceIn(1, 4)
        val burstWait = step.burstWaitMs.coerceAtLeast(200L)
        if (bypassBurstColorCheck) {
            return BurstCheckDecision.FireBurst(burstWait)
        }
        val ready = inspectBurstReady(slotNum)
        return if (ready == null || ready) {
            BurstCheckDecision.FireBurst(burstWait)
        } else {
            BurstCheckDecision.SkipToFallback(
                fallbackButton = step.fallbackButton,
                waitMs = step.fallbackWaitMs.coerceAtLeast(120L),
                skipLog = formatBurstSkipLog(slotNum, step.name, detailReason)
            )
        }
    }

    fun onStepFinished(
        token: Int,
        outcome: GestureOutcome,
        expectedGestureMs: Long,
        actualElapsedMs: Long,
        baseDelayMs: Long,
        nowMs: Long,
        loopCooldownMs: Long = ResinDomainConfig.LOOP_COOLDOWN_MS
    ): StepAdvanceDecision {
        if (token != runToken || !session.isRunning || activePlan == null) {
            return StepAdvanceDecision.Ignored
        }
        val stepName = steps.getOrNull(currentStepIndex)?.name ?: "Bước ${currentStepIndex + 1}"
        val lockedBaseDelay = baseDelayMs.coerceAtLeast(minSafeStepDelayMs(currentStepIndex))
        val timing = frameDropGuard.onGestureResult(
            stepName = stepName,
            outcome = outcome,
            expectedGestureMs = expectedGestureMs,
            actualElapsedMs = actualElapsedMs,
            baseDelayMs = lockedBaseDelay
        )
        val elapsed = session.elapsedMs(nowMs)
        if (timing.lagDriftMs > 0L) {
            session.recordLagSpike()
        }
        if (timing.retrySameStep) {
            session.recordRetry()
        }
        if (timing.pauseDueToFailures) {
            runToken++
            session.pause(nowMs)
            val reason = timing.logMessage ?: "Tự tạm dừng do lỗi cảm ứng"
            session.appendLog(reason, elapsedOverrideMs = elapsed)
            return StepAdvanceDecision.AutoPaused(reason)
        }

        if (timing.logMessage != null) {
            session.appendLog(timing.logMessage, elapsedOverrideMs = elapsed)
        }

        if (timing.retrySameStep) {
            return StepAdvanceDecision.WaitThenNextStep(
                delayMs = timing.nextDelayMs,
                nextStepIndex = currentStepIndex,
                isRetry = true
            )
        }

        if (outcome == GestureOutcome.COMPLETED) {
            val finishedStep = steps.getOrNull(currentStepIndex)
            if (finishedStep != null && MobilePartySlotMapper.isSwitchButton(finishedStep.button)) {
                val appliedBtn = if (finishedStep.slot in 1..4) {
                    MobilePartySlotMapper.slotButtonFor(activeSlot, finishedStep.slot)
                } else {
                    finishedStep.button
                }
                if (appliedBtn != null) {
                    activeSlot = MobilePartySlotMapper.nextActiveSlot(activeSlot, appliedBtn)
                }
            }
        }

        currentStepIndex++
        if (currentStepIndex >= steps.size) {
            currentStepIndex = 0
            val afterStop = session.checkAutoStop(nowMs)
            if (afterStop != null) {
                stop(nowMs, afterStop)
                return StepAdvanceDecision.AutoStopped(afterStop)
            }
            return StepAdvanceDecision.WaitThenNextLoop(loopCooldownMs.coerceAtLeast(150L))
        }

        return StepAdvanceDecision.WaitThenNextStep(
            delayMs = timing.nextDelayMs,
            nextStepIndex = currentStepIndex,
            isRetry = false
        )
    }

    fun pause(nowMs: Long): Boolean {
        if (!session.pause(nowMs)) return false
        runToken++
        return true
    }

    fun resume(nowMs: Long, accessibilityAvailable: Boolean): ResumeDecision {
        if (!session.isPaused) return ResumeDecision.NotPaused
        if (!accessibilityAvailable) {
            session.appendLog("Chưa bật Trợ năng để tiếp tục")
            return ResumeDecision.BlockedNoAccessibility
        }
        val plan = activePlan ?: return ResumeDecision.NoActiveTeam
        if (!session.resume(nowMs)) return ResumeDecision.NotPaused
        pausedByAccessibilityLoss = false
        frameDropGuard.reset()
        runToken++
        val team = activeTeam
        return if (team != null) {
            ResumeDecision.Resumed(
                token = runToken,
                team = team,
                resumeStepIndex = currentStepIndex
            )
        } else {
            ResumeDecision.ResumedPlan(
                token = runToken,
                plan = plan,
                resumeStepIndex = currentStepIndex
            )
        }
    }

    fun stop(nowMs: Long, reason: String? = null) {
        runToken++
        activeTeam = null
        activePlan = null
        steps = emptyList()
        currentStepIndex = 0
        activeSlot = 1
        pausedByAccessibilityLoss = false
        resetDomainCleared()
        frameDropGuard.reset()
        session.stop(nowMs, reason)
    }

    fun onAccessibilityLost(nowMs: Long): Boolean {
        if (!session.isRunning) return false
        runToken++
        pausedByAccessibilityLoss = true
        session.recordAccessibilityLoss()
        session.pause(nowMs)
        val total = steps.size.coerceAtLeast(1)
        val humanStep = (currentStepIndex + 1).coerceIn(1, total)
        session.appendLog("Mất Trợ năng — tạm dừng ($humanStep/$total)", elapsedOverrideMs = session.elapsedMs(nowMs))
        return true
    }

    fun onAccessibilityRestored(): Boolean {
        if (!session.isPaused || !pausedByAccessibilityLoss) return false
        session.appendLog("Trợ năng đã bật lại — bấm Tiếp tục")
        return true
    }

    companion object {
        private fun inferShortToken(step: ResinAction): String {
            if (step.shortToken.isNotBlank()) return step.shortToken
            return when {
                step.type == ResinActionType.WAIT -> "Wait"
                step.type == ResinActionType.DASH -> "Dash"
                step.type == ResinActionType.HOLD && step.button == BotButton.ATTACK -> "CA"
                step.type == ResinActionType.HOLD && step.button == BotButton.SKILL_E -> "HoldE"
                step.button == BotButton.SKILL_E -> "E"
                step.button == BotButton.BURST_Q && step.isQuickBurst -> "Mini-Q"
                step.button == BotButton.BURST_Q -> "Q"
                step.button == BotButton.ATTACK -> "NA"
                else -> step.button.shortLabel
            }
        }

        fun summarizeActionTokens(actions: List<ResinAction>): String {
            if (actions.isEmpty()) return ""
            val rawTokens = actions.map { inferShortToken(it) }
            val grouped = ArrayList<String>(rawTokens.size)
            var i = 0
            while (i < rawTokens.size) {
                val tok = rawTokens[i]
                if (tok == "NA") {
                    var count = 1
                    while (i + count < rawTokens.size && rawTokens[i + count] == "NA") count++
                    grouped += if (count == 1) "NA" else "${count}NA"
                    i += count
                } else {
                    grouped += tok
                    i++
                }
            }
            return grouped.joinToString(" -> ")
        }

        fun formatSwitchLogLine(
            fromSlot: Int,
            toSlot: Int,
            uiButton: BotButton,
            charName: String,
            upcomingActions: List<ResinAction>
        ): String {
            val uiTag = MobilePartySlotMapper.uiLabel(uiButton) ?: uiButton.shortLabel
            val chain = summarizeActionTokens(upcomingActions)
            return if (chain.isEmpty()) {
                "[Slot $fromSlot->$toSlot | $uiTag] $charName"
            } else {
                "[Slot $fromSlot->$toSlot | $uiTag] $charName: $chain"
            }
        }
    }
}

/** Giao diện trừu tượng hóa OCR + Minimap và cử chỉ để luồng Full Auto chạy thật trên Android & kiểm thử JUnit thuần. */
interface VisionPerceptionGateway {
    fun isMediaProjectionReady(): Boolean
    fun screenWidthPx(): Int
    suspend fun scanTopBanner(): List<VisionTextBox>
    suspend fun scanLeftObjective(): List<VisionTextBox>
    suspend fun scanInteract(): List<VisionTextBox>
    suspend fun scanResinPopup(): VisionRoiScanResult?
    suspend fun scanAlertPopup(): List<VisionTextBox> = scanResinPopup()?.boxes.orEmpty()
    suspend fun scanRetry(): List<VisionTextBox>
    suspend fun detectMinimapHeadingOffsetDeg(): Float?
}

interface VisionActionGateway {
    fun isAccessibilityReady(): Boolean
    suspend fun collapseOverlayIfExpanded(): Boolean
    suspend fun tapPercent(xPct: Float, yPct: Float)
    suspend fun tapButton(button: BotButton)
    suspend fun tapExtraButton(button: DomainExtraButton)
    suspend fun tapDash()
    /** Giữ nút (với ATTACK giữ liền mạch >= 1500ms/đoạn để không rớt cảm ứng trên HyperOS). */
    suspend fun holdButton(button: BotButton, holdMs: Long, chunkMs: Long, shouldContinue: () -> Boolean)
    /** Đẩy Joystick thẳng lên cho tới khi [shouldContinue] trả false hoặc hết [maxHoldMs]. */
    suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean)
    suspend fun swipeCameraHorizontalPx(swipePx: Int)
    fun inspectBurstReady(slot: Int): Boolean?
    fun onLog(message: String)
    fun onRunStarted(runNumber: Int) = Unit
    fun onRunClaimed(completedRuns: Int)
    fun onRunClaimed(completedRuns: Int, actualClaimMode: DomainClaimMode) = onRunClaimed(completedRuns)
    fun onVisionComboInterrupted() = Unit
    fun consumeDeferredThermalStopReason(): String? = null
}

enum class VisionStopOutcome {
    COMPLETED_MAX_RUNS,
    STOPPED_AT_TREE_MANUAL,
    STOPPED_RESIN_EXHAUSTED,
    STOPPED_INVENTORY_FULL,
    STOPPED_CHALLENGE_FAILED,
    STOPPED_NETWORK_DISCONNECTED,
    STOPPED_THERMAL_BATTERY_GUARD,
    STOPPED_NO_MEDIA_PROJECTION,
    STOPPED_NO_ACCESSIBILITY,
    STOPPED_TREE_NOT_FOUND,
    STOPPED_RETRY_NOT_FOUND,
    STOPPED_COMBAT_TIMEOUT,
    STOPPED_WATCHDOG_STUCK,
    STOPPED_SESSION_LIMIT,
    CANCELLED
}

data class VisionSessionReport(
    val outcome: VisionStopOutcome,
    val completedRuns: Int,
    val lastDetectedText: String? = null
)

/**
 * Điều phối viên Full Auto bằng "Đôi Mắt" (ML Kit OCR + HSV Minimap):
 * 1) Mở ải (tắt Địa Mạch -> chạy thẳng & quét INTERACT mỗi 250ms -> thấy "bat dau"/"khoi dong" thả tay bấm T.Tác -> chờ 700ms).
 * 2) Đánh combo song song `VisionWatcher` độc lập trên `Dispatchers.Default` quét `TOP_BANNER` + `LEFT_OBJECTIVE`
 *    (xác nhận 2 khung hình liên tiếp cách nhau 250-300ms); thấy hoàn thành -> đặt `domainCleared = true`, ghi Mini-log
 *    và gọi `comboJob.cancel()` ngay lập tức mà vẫn giữ nguyên `activeSlot` thực tế.
 * 3) Chờ 400ms -> xoay hướng Bắc tối đa 4 lần về ±12° -> chạy thẳng & quét INTERACT mỗi 250ms (timeout 4800ms) mở Cổ Thụ.
 * 4) Chờ 700ms -> quét `RESIN_POPUP` xả đúng loại nhựa (chặn cứng Nguyên Thạch, hỗ trợ nút Xác nhận phụ) -> chờ 2200ms ->
 *    quét `RETRY` tối đa 6000ms bấm Tiếp tục -> chờ 5500ms hồi sinh -> lặp quãng chạy ngắn tới `maxVisionRuns`.
 */
class VisionDomainCoordinator(
    private val comboEngine: ComboExecutionEngine,
    private val vision: VisionPerceptionGateway,
    private val actions: VisionActionGateway,
    private val pollIntervalMs: Long = POLL_INTERVAL_MS,
    private val watcherDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val watchdog: DomainWatchdog = DomainWatchdog(),
    private val delayFn: suspend (Long) -> Unit = { delay(it) }
) {
    /**
     * Trước khi mở ván mới (sau khi bấm Tiếp Tục Khiêu Chiến và hết màn hình loading),
     * chủ động bấm đổi về lại Slot mục tiêu (mặc định Slot 1: Mavuika/Flins) nếu `activeSlot != targetSlot`
     * và chờ 450ms để mọi ván bắt đầu đồng bộ 100%.
     */
    suspend fun prepareNextRunActiveSlot(targetSlot: Int = 1): BotButton? {
        val desiredSlot = targetSlot.coerceIn(1, 4)
        val currentSlot = comboEngine.activeSlot.coerceIn(1, 4)
        if (currentSlot == desiredSlot) return null
        val uiBtn = MobilePartySlotMapper.slotButtonFor(currentSlot, desiredSlot) ?: return null
        val uiTag = MobilePartySlotMapper.uiLabel(uiBtn) ?: uiBtn.shortLabel
        actions.onLog("[Slot $currentSlot -> $desiredSlot, tap $uiTag] Đồng bộ về Slot $desiredSlot mở ván mới")
        actions.tapButton(uiBtn)
        comboEngine.syncActiveSlotAfterSwitch(uiBtn)
        delayFn(PRE_RUN_SLOT_RESET_WAIT_MS)
        return uiBtn
    }

    suspend fun runFullAuto(
        plan: ResinPlan,
        config: DomainFarmConfig,
        nowMsProvider: () -> Long = { System.currentTimeMillis() }
    ): VisionSessionReport {
        val cfg = config.sanitized()
        if (!vision.isMediaProjectionReady()) {
            actions.onLog("Cảnh báo: Chưa cấp quyền MediaProjection (Đôi mắt) — dừng an toàn")
            return VisionSessionReport(VisionStopOutcome.STOPPED_NO_MEDIA_PROJECTION, 0)
        }
        if (!actions.isAccessibilityReady()) {
            actions.onLog("Cảnh báo: Chưa bật Trợ năng — dừng an toàn")
            return VisionSessionReport(VisionStopOutcome.STOPPED_NO_ACCESSIBILITY, 0)
        }

        if (actions.collapseOverlayIfExpanded()) {
            delayFn(ResinDomainConfig.PANEL_COLLAPSE_SETTLE_MS)
        }

        val targetRuns = cfg.maxVisionRuns.coerceIn(DomainFarmConfig.MIN_VISION_RUNS, DomainFarmConfig.MAX_VISION_RUNS)
        val startSlot = plan.startActiveSlot.coerceIn(1, 4)
        var completedRuns = 0
        watchdog.reset()

        for (runNumber in 1..targetRuns) {
            if (!coroutineContext.isActive) {
                return VisionSessionReport(VisionStopOutcome.CANCELLED, completedRuns)
            }
            if (!vision.isMediaProjectionReady()) {
                actions.onLog("Quyền quay màn hình bị thu hồi — Soi Q Tắt / Mắt Tắt, dừng an toàn")
                return VisionSessionReport(VisionStopOutcome.STOPPED_NO_MEDIA_PROJECTION, completedRuns)
            }
            comboEngine.resetDomainCleared()
            actions.onRunStarted(runNumber)
            prepareNextRunActiveSlot(startSlot)

            // 1) Mở ải
            if (!cfg.comboOnlyInPlace) {
                watchdog.beginPhase(DomainWatchdogPhase.WALK_TO_KEY, nowMsProvider())
                if (runNumber == 1 && cfg.autoDismissLeyLineDisorder) {
                    val taps = DomainMacroSteps.buildLeyLineDismissSteps()
                    taps.forEachIndexed { idx, tap ->
                        actions.onLog("Tắt Địa Mạch #${idx + 1}")
                        actions.tapPercent(tap.xPct, tap.yPct)
                        delayFn(tap.delayMs)
                    }
                }
                val walkMaxMs = if (runNumber == 1 && cfg.runFromGateOnStart) {
                    KEY_FIRST_WALK_TIMEOUT_MS
                } else {
                    KEY_SHORT_RETRY_WALK_TIMEOUT_MS
                }
                var keyMatched = walkForwardUntilInteract(
                    maxWalkMs = walkMaxMs,
                    matcher = { boxes -> VisionTextMatcher.matchesInteractKey(boxes) }
                )
                if (keyMatched == null && watchdog.checkCurrentPhase(nowMsProvider()) is WatchdogDecision.AttemptRecovery) {
                    actions.onLog("Watchdog: chưa thấy chìa — nhích nhẹ tới trước 1 nhịp")
                    keyMatched = walkForwardUntilInteract(
                        maxWalkMs = WATCHDOG_RESCUE_WALK_MS,
                        matcher = { boxes -> VisionTextMatcher.matchesInteractKey(boxes) }
                    )
                }
                if (keyMatched != null) {
                    actions.onLog("Thấy chìa \"$keyMatched\" — mở ải")
                } else {
                    actions.onLog("Tới vị trí chìa — bấm T.Tác mở ải")
                }
                actions.tapButton(BotButton.INTERACT)
                delayFn(KEY_POST_INTERACT_WAIT_MS)
            }

            // 2) Đánh combo song song VisionWatcher tự ngắt tức thì (2x debounce trên Dispatchers.Default)
            watchdog.beginPhase(DomainWatchdogPhase.COMBAT, nowMsProvider())
            val combatResult = runCombatWithParallelWatcherDetailed(plan, cfg, nowMsProvider)
            if (combatResult.abortOutcome != null) {
                return VisionSessionReport(combatResult.abortOutcome, completedRuns, combatResult.detailText)
            }
            val clearedText = combatResult.clearedText
            if (!vision.isMediaProjectionReady()) {
                actions.onLog("Quyền quay màn hình bị thu hồi giữa trận — Soi Q Tắt / Mắt Tắt, dừng an toàn")
                return VisionSessionReport(VisionStopOutcome.STOPPED_NO_MEDIA_PROJECTION, completedRuns)
            }
            if (clearedText == null) {
                val decision = watchdog.checkCurrentPhase(nowMsProvider())
                if (decision is WatchdogDecision.StopStuck) {
                    actions.onLog(decision.reason)
                    return VisionSessionReport(VisionStopOutcome.STOPPED_WATCHDOG_STUCK, completedRuns, decision.phase.label)
                }
                actions.onLog("Quá thời gian đánh bí cảnh — dừng an toàn")
                return VisionSessionReport(VisionStopOutcome.STOPPED_COMBAT_TIMEOUT, completedRuns)
            }

            // 3) Xoay hướng Bắc & chạy về Cổ Thụ (kèm cứu hộ nhẹ tối đa 1 lần nếu kẹt)
            watchdog.beginPhase(DomainWatchdogPhase.ALIGN_AND_WALK_TO_TREE, nowMsProvider())
            delayFn(PRE_COMPASS_WAIT_MS)
            alignCameraToNorth()

            var treeMatched = walkForwardUntilInteract(
                maxWalkMs = TREE_WALK_TIMEOUT_MS,
                matcher = { boxes -> VisionTextMatcher.matchesInteractTree(boxes) }
            )
            if (treeMatched == null) {
                when (val rescue = watchdog.requestRecoveryOrStop(
                    DomainWatchdogPhase.ALIGN_AND_WALK_TO_TREE,
                    nowMsProvider(),
                    "không thấy Cổ Thụ"
                )) {
                    is WatchdogDecision.AttemptRecovery -> {
                        actions.onLog(rescue.reason)
                        alignCameraToNorth()
                        treeMatched = walkForwardUntilInteract(
                            maxWalkMs = WATCHDOG_RESCUE_WALK_MS,
                            matcher = { boxes -> VisionTextMatcher.matchesInteractTree(boxes) }
                        )
                    }
                    is WatchdogDecision.StopStuck -> {
                        actions.onLog(rescue.reason)
                        return VisionSessionReport(VisionStopOutcome.STOPPED_WATCHDOG_STUCK, completedRuns, rescue.phase.label)
                    }
                    WatchdogDecision.Continue -> Unit
                }
            }
            if (treeMatched == null) {
                val stuck = watchdog.requestRecoveryOrStop(
                    DomainWatchdogPhase.ALIGN_AND_WALK_TO_TREE,
                    nowMsProvider(),
                    "không thấy Cổ Thụ sau cứu hộ"
                )
                actions.onLog(
                    if (stuck is WatchdogDecision.StopStuck) stuck.reason
                    else "Không thấy Cổ Thụ sau ${TREE_WALK_TIMEOUT_MS}ms — dừng an toàn"
                )
                return VisionSessionReport(VisionStopOutcome.STOPPED_TREE_NOT_FOUND, completedRuns, clearedText)
            }
            actions.onLog("Mở Cổ Thụ (\"$treeMatched\")")
            actions.tapButton(BotButton.INTERACT)

            // 4) Xả đúng loại nhựa & đánh tiếp
            watchdog.beginPhase(DomainWatchdogPhase.WAIT_TREE_POPUP, nowMsProvider())
            delayFn(POPUP_OPEN_WAIT_MS)
            var popupScan = withContext(watcherDispatcher) { vision.scanResinPopup() }
            if (cfg.claimMode == DomainClaimMode.MANUAL) {
                actions.onLog("Đã mở bảng Cổ Thụ (Thủ công) — dừng chờ người chơi")
                return VisionSessionReport(VisionStopOutcome.STOPPED_AT_TREE_MANUAL, completedRuns, treeMatched)
            }
            if (popupScan == null || popupScan.boxes.isEmpty()) {
                val rescue = watchdog.requestRecoveryOrStop(
                    DomainWatchdogPhase.WAIT_TREE_POPUP,
                    nowMsProvider(),
                    "chưa hiện bảng Cổ Thụ"
                )
                if (rescue is WatchdogDecision.AttemptRecovery) {
                    actions.onLog(rescue.reason)
                    actions.tapButton(BotButton.INTERACT)
                    delayFn(POPUP_OPEN_WAIT_MS)
                    popupScan = withContext(watcherDispatcher) { vision.scanResinPopup() }
                }
            }

            popupScan?.let { scan ->
                VisionTextMatcher.matchesReconnecting(scan.boxes)?.let { hit ->
                    if (!waitForNetworkRecovery(hit, nowMsProvider)) {
                        return VisionSessionReport(VisionStopOutcome.STOPPED_NETWORK_DISCONNECTED, completedRuns, hit)
                    }
                    popupScan = withContext(watcherDispatcher) { vision.scanResinPopup() }
                }
            }
            val finalPopupScan = popupScan
            if (finalPopupScan != null) {
                VisionTextMatcher.matchesInventoryFull(finalPopupScan.boxes)?.let { hit ->
                    actions.onLog("Túi Thánh Di Vật đầy - dừng an toàn")
                    return VisionSessionReport(VisionStopOutcome.STOPPED_INVENTORY_FULL, completedRuns, hit)
                }
            }

            val cascadeActive = cfg.visionModeEnabled && cfg.autoResinCascadeEnabled && cfg.claimMode != DomainClaimMode.MANUAL
            val selection = if (finalPopupScan != null) {
                VisionTextMatcher.selectSafeResinCascadeUsePoint(
                    primaryMode = cfg.claimMode,
                    cascadeEnabled = cascadeActive,
                    cascadePreset = cfg.resinCascadePreset,
                    boxes = finalPopupScan.boxes,
                    roiWidthPx = finalPopupScan.bitmapWidth,
                    roiHeightPx = finalPopupScan.bitmapHeight,
                    popupRoi = finalPopupScan.roi
                )
            } else null

            if (selection == null) {
                val exhaustedMsg = if (cascadeActive) {
                    "Đã hết ${cfg.claimMode.label} và chuỗi tự chuyển (${cfg.resinCascadePreset.label}) — dừng an toàn"
                } else {
                    "Đã hết ${cfg.claimMode.label} — dừng an toàn"
                }
                actions.onLog(exhaustedMsg)
                return VisionSessionReport(VisionStopOutcome.STOPPED_RESIN_EXHAUSTED, completedRuns)
            }

            val actualClaimMode = selection.usedMode.takeIf { it != DomainClaimMode.MANUAL } ?: cfg.claimMode
            if (selection.cascadedFrom != null && actualClaimMode != selection.cascadedFrom) {
                actions.onLog(
                    "Hết ${selection.cascadedFrom.shortLabel} -> Tự chuyển xả ${actualClaimMode.shortLabel} (${selection.matchedLabel})"
                )
            } else {
                actions.onLog("Xả ${actualClaimMode.shortLabel} (${selection.matchedLabel})")
            }
            actions.tapPercent(selection.xPct, selection.yPct)

            // Xử lý hộp thoại Xác nhận phụ hoặc cảnh báo Túi đầy sau khi bấm Dùng nhựa
            delayFn(CONFIRM_CHECK_DELAY_MS)
            val confirmScan = withContext(watcherDispatcher) { vision.scanResinPopup() }
            if (confirmScan != null) {
                VisionTextMatcher.matchesInventoryFull(confirmScan.boxes)?.let { hit ->
                    actions.onLog("Túi Thánh Di Vật đầy - dừng an toàn")
                    return VisionSessionReport(VisionStopOutcome.STOPPED_INVENTORY_FULL, completedRuns, hit)
                }
                val confirmPt = VisionTextMatcher.findSafeConfirmPoint(
                    boxes = confirmScan.boxes,
                    roiWidthPx = confirmScan.bitmapWidth,
                    roiHeightPx = confirmScan.bitmapHeight,
                    popupRoi = confirmScan.roi
                )
                if (confirmPt != null) {
                    actions.onLog("Xác nhận dùng ${actualClaimMode.shortLabel}")
                    actions.tapPercent(confirmPt.first, confirmPt.second)
                }
            }

            completedRuns++
            actions.onRunClaimed(completedRuns, actualClaimMode)

            delayFn(POST_CLAIM_REWARD_WAIT_MS)

            // Kiểm tra bảo vệ nhiệt độ & pin hoãn dừng (đánh nốt + xả nhựa xong ván này mới dừng)
            val deferredThermalStop = actions.consumeDeferredThermalStopReason()
            if (deferredThermalStop != null) {
                actions.onLog(deferredThermalStop)
                return VisionSessionReport(
                    VisionStopOutcome.STOPPED_THERMAL_BATTERY_GUARD,
                    completedRuns,
                    deferredThermalStop
                )
            }

            val autoStopReason = comboEngine.session.checkAutoStop(nowMsProvider())
            if (autoStopReason != null) {
                actions.onLog(autoStopReason)
                return VisionSessionReport(VisionStopOutcome.STOPPED_SESSION_LIMIT, completedRuns, selection.matchedLabel)
            }
            if (completedRuns >= targetRuns) {
                actions.onLog("Hoàn thành $completedRuns/$targetRuns lượt Full Auto")
                return VisionSessionReport(VisionStopOutcome.COMPLETED_MAX_RUNS, completedRuns, selection.matchedLabel)
            }

            watchdog.beginPhase(DomainWatchdogPhase.WAIT_NEXT_RUN_LOADING, nowMsProvider())
            var retryText = waitForRetryButton(RETRY_SCAN_TIMEOUT_MS)
            if (retryText == null) {
                val rescue = watchdog.requestRecoveryOrStop(
                    DomainWatchdogPhase.WAIT_NEXT_RUN_LOADING,
                    nowMsProvider(),
                    "chưa thấy nút Tiếp tục"
                )
                if (rescue is WatchdogDecision.AttemptRecovery) {
                    actions.onLog(rescue.reason)
                    retryText = waitForRetryButton(WATCHDOG_RESCUE_RETRY_WAIT_MS)
                }
            }
            if (retryText == null) {
                actions.onLog("Watchdog: kẹt ở pha '${DomainWatchdogPhase.WAIT_NEXT_RUN_LOADING.label}' (không thấy nút Tiếp tục) — dừng an toàn")
                return VisionSessionReport(VisionStopOutcome.STOPPED_RETRY_NOT_FOUND, completedRuns)
            }
            actions.onLog("Đánh tiếp lượt #${completedRuns + 1} (\"$retryText\")")
            actions.tapExtraButton(DomainExtraButton.CONTINUE_CHALLENGE)
            delayFn(RESPAWN_RELOAD_WAIT_MS)
            prepareNextRunActiveSlot(startSlot)
        }

        return VisionSessionReport(VisionStopOutcome.COMPLETED_MAX_RUNS, completedRuns)
    }

    private data class CombatWatcherOutcome(
        val clearedText: String? = null,
        val abortOutcome: VisionStopOutcome? = null,
        val detailText: String? = null
    )

    /**
     * Chạy song song `VisionWatcher` trên `Dispatchers.Default` (xác nhận 2 khung hình liên tiếp 250-300ms) và `comboJob`.
     * Luôn giữ đúng `comboEngine.activeSlot` thực tế khi bị ngắt giữa chừng (không tự reset mù về Slot 1).
     */
    suspend fun runCombatWithParallelWatcher(
        plan: ResinPlan,
        cfg: DomainFarmConfig,
        nowMsProvider: () -> Long = { System.currentTimeMillis() }
    ): String? = runCombatWithParallelWatcherDetailed(plan, cfg, nowMsProvider).clearedText

    private suspend fun runCombatWithParallelWatcherDetailed(
        plan: ResinPlan,
        cfg: DomainFarmConfig,
        nowMsProvider: () -> Long = { System.currentTimeMillis() }
    ): CombatWatcherOutcome = coroutineScope {
        comboEngine.resetDomainCleared()
        val startSlot = plan.startActiveSlot.coerceIn(1, 4)
        val lockedSteps = ResinDomainConfig.enforceAnimationLocks(
            ResinDomainConfig.withSlots(plan.steps, startActive = startSlot)
        )
        val networkPaused = AtomicBoolean(false)
        val abortOutcomeRef = AtomicReference<VisionStopOutcome?>(null)
        val abortDetailRef = AtomicReference<String?>(null)

        val comboJob: Job = launch {
            var rotations = 0
            while (isActive && !comboEngine.domainCleared && abortOutcomeRef.get() == null && rotations < MAX_VISION_COMBAT_ROTATIONS) {
                while (isActive && networkPaused.get() && abortOutcomeRef.get() == null) {
                    delayFn(pollIntervalMs)
                }
                if (!isActive || comboEngine.domainCleared || abortOutcomeRef.get() != null) break
                if (comboEngine.activeSlot != startSlot) {
                    val syncBtn = MobilePartySlotMapper.slotButtonFor(comboEngine.activeSlot, startSlot)
                    if (syncBtn != null) {
                        val fromSlot = comboEngine.activeSlot
                        val uiTag = MobilePartySlotMapper.uiLabel(syncBtn) ?: syncBtn.shortLabel
                        actions.onLog("[Slot $fromSlot -> $startSlot, tap $uiTag] Đồng bộ đầu vòng")
                        withContext(NonCancellable) {
                            actions.tapButton(syncBtn)
                            comboEngine.syncActiveSlotAfterSwitch(syncBtn)
                        }
                        if (!isActive || comboEngine.domainCleared || abortOutcomeRef.get() != null) break
                        delayFn(ResinDomainConfig.MAVUIKA_SWITCH_DELAY_MS)
                    }
                }
                comboEngine.session.recordLoop()
                for (raw in lockedSteps) {
                    while (isActive && networkPaused.get() && abortOutcomeRef.get() == null) {
                        delayFn(pollIntervalMs)
                    }
                    if (!isActive || comboEngine.domainCleared || abortOutcomeRef.get() != null) break
                    if (MobilePartySlotMapper.isSwitchButton(raw.button) && raw.slot in 1..4) {
                        val fromSlot = comboEngine.activeSlot
                        val toSlot = raw.slot
                        val mappedBtn = MobilePartySlotMapper.slotButtonFor(fromSlot, toSlot) ?: continue
                        val uiTag = MobilePartySlotMapper.uiLabel(mappedBtn) ?: mappedBtn.shortLabel
                        actions.onLog("[Slot $fromSlot -> $toSlot, tap $uiTag] ${raw.name}")
                        withContext(NonCancellable) {
                            actions.tapButton(mappedBtn)
                            comboEngine.syncActiveSlotAfterSwitch(mappedBtn)
                        }
                        if (!isActive || comboEngine.domainCleared || abortOutcomeRef.get() != null) break
                        delayFn(raw.delayMs.coerceAtLeast(80L))
                        continue
                    }

                    val actionToRun = if (raw.slot == comboEngine.activeSlot) {
                        raw
                    } else {
                        raw.copy(slot = comboEngine.activeSlot)
                    }
                    executeSingleComboAction(actionToRun, cfg) {
                        isActive && !comboEngine.domainCleared && !networkPaused.get() && abortOutcomeRef.get() == null
                    }
                    if (!isActive || comboEngine.domainCleared || abortOutcomeRef.get() != null) break
                }
                rotations++
                if (isActive && !comboEngine.domainCleared && abortOutcomeRef.get() == null) {
                    delayFn(ResinDomainConfig.LOOP_COOLDOWN_MS)
                }
            }
        }

        val watcherJob: Job = launch(watcherDispatcher) {
            val debouncer = DomainClearDebouncer(DomainClearDebouncer.DEFAULT_REQUIRED_FRAMES)
            var pollCount = 0
            while (isActive && comboJob.isActive && !comboEngine.domainCleared) {
                if (!vision.isMediaProjectionReady()) {
                    comboJob.cancel()
                    break
                }
                if (watchdog.currentPhase == DomainWatchdogPhase.COMBAT &&
                    watchdog.elapsedInCurrentPhase(nowMsProvider()) >= watchdog.timeoutFor(DomainWatchdogPhase.COMBAT)
                ) {
                    watchdog.requestRecoveryOrStop(DomainWatchdogPhase.COMBAT, nowMsProvider(), "quá ngưỡng combat")
                    comboJob.cancel()
                    break
                }
                val topBoxes = vision.scanTopBanner()

                // Quét ngoại lệ AFK: thất bại / mất kết nối / túi đầy
                val topAlert = VisionTextMatcher.detectAlert(topBoxes, checkInventoryFull = false)
                val popupAlert = if (topAlert == null && pollCount % 2 == 0) {
                    VisionTextMatcher.detectAlert(vision.scanAlertPopup(), checkInventoryFull = true)
                } else null
                pollCount++

                val alert = topAlert ?: popupAlert
                if (alert != null) {
                    when (alert.type) {
                        VisionAlertType.CHALLENGE_FAILED -> {
                            abortOutcomeRef.set(VisionStopOutcome.STOPPED_CHALLENGE_FAILED)
                            abortDetailRef.set(alert.matchedText)
                            actions.onLog("Khiêu chiến thất bại / tử trận (\"${alert.matchedText}\") — hủy combo, dừng an toàn")
                            comboJob.cancel()
                            break
                        }
                        VisionAlertType.INVENTORY_FULL -> {
                            abortOutcomeRef.set(VisionStopOutcome.STOPPED_INVENTORY_FULL)
                            abortDetailRef.set(alert.matchedText)
                            actions.onLog("Túi Thánh Di Vật đầy - dừng an toàn")
                            comboJob.cancel()
                            break
                        }
                        VisionAlertType.RECONNECTING -> {
                            networkPaused.set(true)
                            val recovered = waitForNetworkRecovery(alert.matchedText, nowMsProvider)
                            networkPaused.set(false)
                            if (!recovered) {
                                abortOutcomeRef.set(VisionStopOutcome.STOPPED_NETWORK_DISCONNECTED)
                                abortDetailRef.set(alert.matchedText)
                                comboJob.cancel()
                                break
                            }
                            debouncer.reset()
                            continue
                        }
                    }
                }

                val topHit = VisionTextMatcher.findDomainClearedText(topBoxes, emptyList())
                val leftHit = if (topHit == null) {
                    VisionTextMatcher.findDomainClearedText(emptyList(), vision.scanLeftObjective())
                } else null
                val rawMatched = topHit ?: leftHit
                val confirmed = debouncer.onMatchedText(rawMatched)
                if (confirmed != null) {
                    val sourceLabel = if (topHit != null) "TOP_BANNER" else "LEFT_OBJECTIVE"
                    comboEngine.markDomainCleared(confirmed)
                    actions.onVisionComboInterrupted()
                    actions.onLog(
                        "Hết trận (domainCleared=\"$confirmed\" từ $sourceLabel 2/2 frame, giữ Slot ${comboEngine.activeSlot}) — ngắt combo"
                    )
                    comboJob.cancel()
                    break
                }
                delayFn(pollIntervalMs)
            }
        }

        try {
            comboJob.join()
        } catch (_: CancellationException) {
            if (!isActive) throw CancellationException()
        } finally {
            watcherJob.cancel()
        }
        val finalAbort = abortOutcomeRef.get()
        CombatWatcherOutcome(
            clearedText = if (finalAbort == null) comboEngine.lastClearedBannerText else null,
            abortOutcome = finalAbort,
            detailText = abortDetailRef.get()
        )
    }

    /** Tạm dừng mọi thao tác chạm khi thấy thông báo mất kết nối / tái kết nối, chờ tối đa 25s. */
    private suspend fun waitForNetworkRecovery(
        initialMatch: String,
        nowMsProvider: () -> Long
    ): Boolean {
        actions.onLog("Mất kết nối (\"$initialMatch\") — tạm dừng chạm chờ mạng ổn định (tối đa ${RECONNECT_MAX_WAIT_MS / 1000}s)")
        val startMs = nowMsProvider()
        while (coroutineContext.isActive) {
            delayFn(pollIntervalMs)
            val popup = withContext(watcherDispatcher) { vision.scanAlertPopup() }
            val top = withContext(watcherDispatcher) { vision.scanTopBanner() }
            val stillReconnecting = VisionTextMatcher.matchesReconnecting(popup) != null ||
                VisionTextMatcher.matchesReconnecting(top) != null
            if (!stillReconnecting) {
                actions.onLog("Mạng đã ổn định — tiếp tục chạy")
                return true
            }
            if ((nowMsProvider() - startMs) >= RECONNECT_MAX_WAIT_MS) {
                actions.onLog("Mất kết nối quá ${RECONNECT_MAX_WAIT_MS / 1000}s — dừng an toàn")
                return false
            }
        }
        return false
    }

    private suspend fun executeSingleComboAction(
        step: ResinAction,
        cfg: DomainFarmConfig,
        shouldContinue: () -> Boolean
    ) {
        if (!shouldContinue()) return
        when (step.type) {
            ResinActionType.WAIT -> {
                delayFn(step.delayMs.coerceAtLeast(50L))
            }
            ResinActionType.DASH -> {
                actions.tapDash()
                if (shouldContinue()) delayFn(step.delayMs.coerceAtLeast(80L))
            }
            ResinActionType.HOLD -> {
                val holdMs = step.holdMs.coerceAtLeast(200L)
                val chunkMs = if (step.button == BotButton.ATTACK) {
                    BotAccessibilityService.HOLD_ATTACK_CHUNK_MS
                } else {
                    BotAccessibilityService.HOLD_CHUNK_MS
                }
                actions.holdButton(step.button, holdMs, chunkMs, shouldContinue)
                if (shouldContinue()) delayFn(step.delayMs.coerceAtLeast(80L))
            }
            ResinActionType.CHECK_BURST_Q -> {
                when (val decision = comboEngine.evaluateBurstStep(
                    step = step,
                    bypassBurstColorCheck = cfg.bypassBurstColorCheck,
                    inspectBurstReady = actions::inspectBurstReady
                )) {
                    is BurstCheckDecision.FireBurst -> {
                        actions.tapButton(step.button)
                        if (shouldContinue()) delayFn(decision.waitMs)
                    }
                    is BurstCheckDecision.SkipToFallback -> {
                        actions.onLog(decision.skipLog)
                        actions.tapButton(decision.fallbackButton)
                        if (shouldContinue()) delayFn(decision.waitMs)
                    }
                }
            }
            ResinActionType.TAP -> {
                actions.tapButton(step.button)
                if (shouldContinue()) delayFn(step.delayMs.coerceAtLeast(80L))
            }
        }
    }

    private suspend fun alignCameraToNorth() {
        for (attempt in 1..MAX_NORTH_ALIGN_ATTEMPTS) {
            if (!coroutineContext.isActive) return
            val offsetDeg = withContext(watcherDispatcher) { vision.detectMinimapHeadingOffsetDeg() } ?: return
            if (MinimapHeadingDetector.isAlignedNorth(offsetDeg)) {
                actions.onLog("Camera hướng Bắc (${"%.1f".format(offsetDeg)}°)")
                return
            }
            val swipePx = MinimapHeadingDetector.computeCameraSwipePx(offsetDeg, vision.screenWidthPx())
            if (swipePx == 0) return
            actions.onLog("Chỉnh hướng Bắc #$attempt (${"%.1f".format(offsetDeg)}° -> ${swipePx}px)")
            actions.swipeCameraHorizontalPx(swipePx)
            delayFn(CAMERA_SETTLE_MS)
        }
    }

    private suspend fun walkForwardUntilInteract(
        maxWalkMs: Long,
        matcher: (List<VisionTextBox>) -> String?
    ): String? = coroutineScope {
        val initialBoxes = withContext(watcherDispatcher) { vision.scanInteract() }
        matcher(initialBoxes)?.let { return@coroutineScope it }

        val stopWalking = AtomicBoolean(false)
        var detected: String? = null

        val walkJob = launch {
            actions.pushJoystickUntil(maxWalkMs) {
                isActive && !stopWalking.get()
            }
        }

        var elapsedMs = 0L
        while (isActive && walkJob.isActive && !stopWalking.get()) {
            delayFn(pollIntervalMs)
            elapsedMs += pollIntervalMs
            val hit = withContext(watcherDispatcher) { matcher(vision.scanInteract()) }
            if (hit != null) {
                detected = hit
                stopWalking.set(true)
                break
            }
            if (elapsedMs >= maxWalkMs) {
                stopWalking.set(true)
                break
            }
        }
        walkJob.join()
        detected
    }

    private suspend fun waitForRetryButton(timeoutMs: Long): String? {
        var waited = 0L
        while (coroutineContext.isActive && waited <= timeoutMs) {
            val hit = withContext(watcherDispatcher) {
                VisionTextMatcher.matchesRetryContinue(vision.scanRetry())
            }
            if (hit != null) return hit
            delayFn(pollIntervalMs)
            waited += pollIntervalMs
        }
        return null
    }

    companion object {
        const val POLL_INTERVAL_MS = 260L
        const val PRE_RUN_SLOT_RESET_WAIT_MS = 450L
        const val KEY_FIRST_WALK_TIMEOUT_MS = 5_200L
        const val KEY_SHORT_RETRY_WALK_TIMEOUT_MS = 2_600L
        const val KEY_POST_INTERACT_WAIT_MS = 700L
        const val PRE_COMPASS_WAIT_MS = 400L
        const val MAX_NORTH_ALIGN_ATTEMPTS = 4
        const val CAMERA_SETTLE_MS = 180L
        const val TREE_WALK_TIMEOUT_MS = 4_800L
        const val POPUP_OPEN_WAIT_MS = 700L
        const val CONFIRM_CHECK_DELAY_MS = 550L
        const val POST_CLAIM_REWARD_WAIT_MS = 2_200L
        const val RETRY_SCAN_TIMEOUT_MS = 6_000L
        const val RESPAWN_RELOAD_WAIT_MS = 5_500L
        const val WATCHDOG_RESCUE_WALK_MS = 1_400L
        const val WATCHDOG_RESCUE_RETRY_WAIT_MS = 2_500L
        const val RECONNECT_MAX_WAIT_MS = 25_000L
        const val MAX_VISION_COMBAT_ROTATIONS = 12
    }
}
