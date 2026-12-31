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

    /** Cờ báo hoàn thành trận do Mắt 2D `DOMAIN_COMPLETE` (2 khung liên tiếp >= 0.80f) bật lên. */
    val combatCompleteDetected: Boolean
        get() = domainCleared

    @Volatile
    var lastClearedBannerText: String? = null
        private set

    @Volatile
    var lastSwitchAtMs: Long = 0L
        private set

    fun resetDomainCleared() {
        domainCleared = false
        lastClearedBannerText = null
    }

    fun resetSwapClock() {
        lastSwitchAtMs = 0L
    }

    fun recordSwitchDispatched(nowMs: Long) {
        lastSwitchAtMs = nowMs
    }

    fun computeRequiredPreSwitchWaitMs(nowMs: Long): Long =
        MobilePartySlotMapper.computeRemainingSwapCooldownMs(lastSwitchAtMs, nowMs)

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
        resetSwapClock()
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
    fun minSafeStepDelayMs(stepIndex: Int = currentStepIndex, switchDelayOffsetMs: Long = 0L): Long {
        val step = steps.getOrNull(stepIndex) ?: return FrameDropGuard.MIN_STEP_DELAY_MS
        val nextStep = steps.getOrNull(stepIndex + 1)
        val nextIsSwitch = nextStep?.let { MobilePartySlotMapper.isSwitchButton(it.button) } == true
        val nextIsBurst = nextStep?.let {
            it.button == BotButton.BURST_Q || it.type == ResinActionType.CHECK_BURST_Q
        } == true
        return when {
            MobilePartySlotMapper.isSwitchButton(step.button) ->
                MobilePartySlotMapper.computeEffectiveSwapSettleMs(step.delayMs, switchDelayOffsetMs)
            step.button == BotButton.BURST_Q || step.type == ResinActionType.CHECK_BURST_Q ->
                maxOf(ResinDomainConfig.minBurstLockMs(step, nextIsSwitch), step.delayMs)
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
     * Đã xóa hoàn toàn logic Soi Q theo màu pixel: luôn bấm thẳng Q theo đúng chuỗi combo đã định,
     * tuyệt đối không gọi `MediaProjection` soi năng lượng trong trận.
     */
    fun evaluateBurstStep(
        step: ResinAction,
        @Suppress("UNUSED_PARAMETER") bypassBurstColorCheck: Boolean = true,
        @Suppress("UNUSED_PARAMETER") inspectBurstReady: (slot: Int) -> Boolean? = { true },
        @Suppress("UNUSED_PARAMETER") detailReason: String? = null
    ): BurstCheckDecision {
        val burstWait = maxOf(step.delayMs, step.burstWaitMs).coerceAtLeast(200L)
        return BurstCheckDecision.FireBurst(burstWait)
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
            val chain = summarizeActionTokens(upcomingActions)
            return MobilePartySlotMapper.formatDetailedSwitchLog(
                fromSlot = fromSlot,
                toSlot = toSlot,
                uiButton = uiButton,
                actorName = charName,
                upcomingTokens = chain
            )
        }
    }
}

/** Giao diện trừu tượng hóa Mắt lai (ONNX 3D Cổ Thụ + Template ZNCC 2D + OCR tại bảng Cổ Thụ) cho Android & JUnit. */
interface VisionPerceptionGateway {
    fun isMediaProjectionReady(): Boolean
    fun screenWidthPx(): Int
    suspend fun scanTopBanner(): List<VisionTextBox> = emptyList()
    suspend fun scanLeftObjective(): List<VisionTextBox> = emptyList()
    suspend fun scanInteract(): List<VisionTextBox> = emptyList()
    suspend fun scanResinPopup(): VisionRoiScanResult? = null
    suspend fun scanAlertPopup(): List<VisionTextBox> = scanResinPopup()?.boxes.orEmpty()
    suspend fun scanRetry(): List<VisionTextBox> = emptyList()
    suspend fun detectMinimapHeadingOffsetDeg(): Float? = null
    suspend fun detectAncientTree(): BgiTreeBox? = null
    fun hasTemplate(slot: VisionTemplateSlot): Boolean = false
    suspend fun matchTemplate(slot: VisionTemplateSlot): TemplateMatchResult? = null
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
 * Điều phối viên Full Auto bằng "Mắt Lai" (ONNX 3D Cổ Thụ + Template Matching ZNCC 2D + OCR an toàn tại Cổ Thụ):
 * 1) Mở chìa kiểu BetterGI: đi thẳng từng nhịp ngắn + soi mẫu `INTERACT_KEY` mỗi 150ms (>= 0.78f là thả tay bấm đúng tâm nút);
 *    chưa học mẫu thì fallback về tọa độ `INTERACT` thường (KHÔNG xoay Minimap).
 * 2) Cách ly tuyệt đối Mắt khỏi Tay lúc đánh: TẮT hoàn toàn ML Kit OCR và `BgiTreeOnnxDetector`.
 *    Chỉ soi nền duy nhất mẫu `DOMAIN_COMPLETE` mỗi 900ms; khớp 2 khung liên tiếp (>= 0.80f) mới bật `combatCompleteDetected`
 *    để kết thúc sạch bước kỹ năng hiện tại rồi mới thoát combat.
 * 3) Tìm Cổ Thụ bằng `BgiTreeOnnxDetector` (thay thế hoàn toàn Minimap HSV): chưa thấy cây thì xoay camera đều để quét;
 *    thấy cây (>= 0.45f) thì căn tâm về `|offsetX| <= 0.14f` rồi chạy thẳng tới khi khớp nút Cổ Thụ.
 * 4) An toàn Nguyên Thạch tại Cổ Thụ: ML Kit OCR CHỈ chạy khi đứng yên trước bảng Cổ Thụ để chặn cứng `nguyen thach`/`primogem`.
 */
class VisionDomainCoordinator(
    private val comboEngine: ComboExecutionEngine,
    private val vision: VisionPerceptionGateway,
    private val actions: VisionActionGateway,
    private val pollIntervalMs: Long = KEY_TEMPLATE_POLL_MS,
    private val watcherDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val watchdog: DomainWatchdog = DomainWatchdog(),
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val combatPollIntervalMs: Long = COMBAT_TEMPLATE_POLL_MS
) {
    private data class PromptHit(
        val label: String,
        val tapPointPct: Pair<Float, Float>? = null
    )

    /**
     * Trước khi mở ván mới (sau khi bấm Tiếp Tục Khiêu Chiến và hết màn hình loading),
     * chủ động bấm đổi về lại Slot mục tiêu (mặc định Slot 1) nếu `activeSlot != targetSlot`
     * và chờ ổn định để mọi ván bắt đầu đồng bộ 100%.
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
                actions.onLog("Quyền quay màn hình bị thu hồi — Mắt Tắt, dừng an toàn")
                return VisionSessionReport(VisionStopOutcome.STOPPED_NO_MEDIA_PROJECTION, completedRuns)
            }
            comboEngine.resetDomainCleared()
            actions.onRunStarted(runNumber)
            prepareNextRunActiveSlot(startSlot)

            // 1) Mở chìa kiểu BetterGI: đi thẳng từng nhịp ngắn + soi INTERACT_KEY mỗi 150ms (KHÔNG xoay Minimap)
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
                var keyHit = walkShortStepsUntilKeyPrompt(walkMaxMs)
                if (keyHit == null && watchdog.checkCurrentPhase(nowMsProvider()) is WatchdogDecision.AttemptRecovery) {
                    actions.onLog("Watchdog: chưa thấy chìa — nhích nhẹ tới trước 1 nhịp")
                    keyHit = walkShortStepsUntilKeyPrompt(WATCHDOG_RESCUE_WALK_MS)
                }
                val keyPoint = keyHit?.tapPointPct
                if (keyHit != null && keyPoint != null) {
                    actions.onLog("Thấy chìa (${keyHit.label}) — bấm đúng tâm nút")
                    actions.tapPercent(keyPoint.first, keyPoint.second)
                } else {
                    actions.onLog(
                        if (keyHit != null) "Thấy chìa (${keyHit.label}) — bấm T.Tác mở ải"
                        else "Chưa học/chưa khớp mẫu chìa — fallback bấm T.Tác"
                    )
                    actions.tapButton(BotButton.INTERACT)
                }
                delayFn(KEY_POST_INTERACT_WAIT_MS)
            }

            // 2) Cách ly tuyệt đối Mắt khỏi Tay lúc đánh: TẮT OCR & ONNX, chỉ soi mẫu DOMAIN_COMPLETE mỗi 900ms
            watchdog.beginPhase(DomainWatchdogPhase.COMBAT, nowMsProvider())
            val combatResult = runCombatWithParallelWatcherDetailed(plan, cfg, nowMsProvider)
            if (combatResult.abortOutcome != null) {
                return VisionSessionReport(combatResult.abortOutcome, completedRuns, combatResult.detailText)
            }
            val clearedText = combatResult.clearedText
            if (!vision.isMediaProjectionReady()) {
                actions.onLog("Quyền quay màn hình bị thu hồi giữa trận — Mắt Tắt, dừng an toàn")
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

            // 3) Tìm Cổ Thụ 3D bằng BgiTreeOnnxDetector (thay thế hoàn toàn Minimap HSV)
            watchdog.beginPhase(DomainWatchdogPhase.ALIGN_AND_WALK_TO_TREE, nowMsProvider())
            delayFn(PRE_TREE_SEARCH_WAIT_MS)
            var treeHit = locateAndWalkToAncientTree()
            if (treeHit == null) {
                when (val rescue = watchdog.requestRecoveryOrStop(
                    DomainWatchdogPhase.ALIGN_AND_WALK_TO_TREE,
                    nowMsProvider(),
                    "không thấy Cổ Thụ"
                )) {
                    is WatchdogDecision.AttemptRecovery -> {
                        actions.onLog(rescue.reason)
                        treeHit = locateAndWalkToAncientTree(maxSearchSteps = WATCHDOG_RESCUE_TREE_STEPS)
                    }
                    is WatchdogDecision.StopStuck -> {
                        actions.onLog(rescue.reason)
                        return VisionSessionReport(VisionStopOutcome.STOPPED_WATCHDOG_STUCK, completedRuns, rescue.phase.label)
                    }
                    WatchdogDecision.Continue -> Unit
                }
            }
            if (treeHit == null) {
                val stuck = watchdog.requestRecoveryOrStop(
                    DomainWatchdogPhase.ALIGN_AND_WALK_TO_TREE,
                    nowMsProvider(),
                    "không thấy Cổ Thụ sau cứu hộ"
                )
                actions.onLog(
                    if (stuck is WatchdogDecision.StopStuck) stuck.reason
                    else "Không thấy Cổ Thụ bằng ONNX — dừng an toàn"
                )
                return VisionSessionReport(VisionStopOutcome.STOPPED_TREE_NOT_FOUND, completedRuns, clearedText)
            }
            actions.onLog("Mở Cổ Thụ (${treeHit.label})")
            val treeTap = treeHit.tapPointPct
            if (treeTap != null) {
                actions.tapPercent(treeTap.first, treeTap.second)
            } else {
                actions.tapButton(BotButton.INTERACT)
            }

            // 4) Đứng yên trước bảng Cổ Thụ -> CHỈ chạy ML Kit OCR ở đây để chặn cứng Nguyên Thạch / Primogem
            watchdog.beginPhase(DomainWatchdogPhase.WAIT_TREE_POPUP, nowMsProvider())
            delayFn(POPUP_OPEN_WAIT_MS)
            if (cfg.claimMode == DomainClaimMode.MANUAL) {
                actions.onLog("Đã mở bảng Cổ Thụ (Thủ công) — dừng chờ người chơi")
                return VisionSessionReport(VisionStopOutcome.STOPPED_AT_TREE_MANUAL, completedRuns, treeHit.label)
            }
            var popupScan = withContext(watcherDispatcher) { vision.scanResinPopup() }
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
            val selection = selectSafeResinTargetAtTree(finalPopupScan, cfg, cascadeActive)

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

            // Kiểm tra hộp thoại Xác nhận phụ hoặc cảnh báo Túi đầy sau khi bấm Dùng nhựa (chặn cứng Nguyên Thạch)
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
            var retryHit = waitForContinueButton(RETRY_SCAN_TIMEOUT_MS)
            if (retryHit == null) {
                val rescue = watchdog.requestRecoveryOrStop(
                    DomainWatchdogPhase.WAIT_NEXT_RUN_LOADING,
                    nowMsProvider(),
                    "chưa thấy nút Tiếp tục"
                )
                if (rescue is WatchdogDecision.AttemptRecovery) {
                    actions.onLog(rescue.reason)
                    retryHit = waitForContinueButton(WATCHDOG_RESCUE_RETRY_WAIT_MS)
                }
            }
            if (retryHit == null) {
                actions.onLog("Watchdog: kẹt ở pha '${DomainWatchdogPhase.WAIT_NEXT_RUN_LOADING.label}' (không thấy nút Tiếp tục) — dừng an toàn")
                return VisionSessionReport(VisionStopOutcome.STOPPED_RETRY_NOT_FOUND, completedRuns)
            }
            actions.onLog("Đánh tiếp lượt #${completedRuns + 1} (${retryHit.label})")
            val retryPt = retryHit.tapPointPct
            if (retryPt != null) {
                actions.tapPercent(retryPt.first, retryPt.second)
            } else {
                actions.tapExtraButton(DomainExtraButton.CONTINUE_CHALLENGE)
            }
            delayFn(RESPAWN_RELOAD_WAIT_MS)
            prepareNextRunActiveSlot(startSlot)
        }

        return VisionSessionReport(VisionStopOutcome.COMPLETED_MAX_RUNS, completedRuns)
    }

    /**
     * Chọn nút xả nhựa an toàn tại Cổ Thụ:
     * - Bắt buộc kiểm tra OCR bảng Cổ Thụ để chặn cứng mọi dòng chứa `nguyen thach` / `primogem`.
     * - Nếu đã học mẫu 2D `RESIN_TARGET` và khớp `>= 0.78f` tại hàng KHÔNG chứa Nguyên Thạch -> bấm đúng tâm mẫu.
     * - Ngược lại dùng `VisionTextMatcher.selectSafeResinCascadeUsePoint(...)`.
     */
    private suspend fun selectSafeResinTargetAtTree(
        popupScan: VisionRoiScanResult?,
        cfg: DomainFarmConfig,
        cascadeActive: Boolean
    ): ResinRowSelection? {
        if (vision.hasTemplate(VisionTemplateSlot.RESIN_TARGET)) {
            val tplHit = withContext(watcherDispatcher) { vision.matchTemplate(VisionTemplateSlot.RESIN_TARGET) }
            if (tplHit != null && tplHit.matched) {
                val primogemNearTemplate = popupScan != null && isPrimogemNearY(popupScan, tplHit.centerYPct)
                if (!primogemNearTemplate) {
                    return ResinRowSelection(
                        xPct = tplHit.centerXPct,
                        yPct = tplHit.centerYPct,
                        matchedLabel = "Template ${tplHit.formatDebugLabel()}",
                        usedMode = cfg.claimMode
                    )
                } else {
                    actions.onLog("Chặn cứng Nguyên Thạch gần mẫu RESIN_TARGET — chuyển sang lọc OCR an toàn")
                }
            }
        }
        return if (popupScan != null) {
            VisionTextMatcher.selectSafeResinCascadeUsePoint(
                primaryMode = cfg.claimMode,
                cascadeEnabled = cascadeActive,
                cascadePreset = cfg.resinCascadePreset,
                boxes = popupScan.boxes,
                roiWidthPx = popupScan.bitmapWidth,
                roiHeightPx = popupScan.bitmapHeight,
                popupRoi = popupScan.roi
            )
        } else {
            null
        }
    }

    private fun isPrimogemNearY(scan: VisionRoiScanResult, targetYPct: Float): Boolean {
        val roi = scan.roi.clamped()
        val roiH = (roi.bottomPct - roi.topPct).coerceAtLeast(0.01f)
        return scan.boxes.any { box ->
            if (!VisionTextMatcher.isBlockedPrimogem(box.text)) return@any false
            val boxCenterYPct = roi.topPct + (box.centerY.toFloat() / scan.bitmapHeight.coerceAtLeast(1)) * roiH
            kotlin.math.abs(boxCenterYPct - targetYPct) <= 0.12f
        }
    }

    private data class CombatWatcherOutcome(
        val clearedText: String? = null,
        val abortOutcome: VisionStopOutcome? = null,
        val detailText: String? = null
    )

    /**
     * Cách ly tuyệt đối Mắt khỏi Tay lúc đánh:
     * - KHÔNG gọi ML Kit OCR, KHÔNG gọi `BgiTreeOnnxDetector`.
     * - Chỉ chạy nền soi duy nhất 1 mẫu `DOMAIN_COMPLETE` mỗi 900ms (`combatPollIntervalMs`).
     * - Khớp 2 khung hình liên tiếp (`>= 0.80f`) -> bật `combatCompleteDetected = true` để kết thúc sạch bước
     *   kỹ năng hiện tại (KHÔNG hủy đòn đang giữ hay cắt giữa chuỗi nguyên tử).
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
        val abortOutcomeRef = AtomicReference<VisionStopOutcome?>(null)
        val abortDetailRef = AtomicReference<String?>(null)

        val comboJob: Job = launch {
            var rotations = 0
            var lastSwitchClockMs = 0L

            suspend fun dispatchGuardedSwitch(
                toSlot: Int,
                baseSettleMs: Long,
                actorName: String,
                upcomingTokens: String,
                fallbackLabel: String
            ): Boolean {
                val fromSlot = comboEngine.activeSlot
                val mappedBtn = MobilePartySlotMapper.slotButtonFor(fromSlot, toSlot) ?: return false
                // Đảm bảo khoảng cách giữa 2 lần đổi nhân vật đạt chuẩn Mobile swap cooldown >= 1000ms.
                val cdWait = MobilePartySlotMapper.computeRemainingSwapCooldownMs(lastSwitchClockMs, nowMsProvider())
                if (cdWait > 0L) {
                    delayFn(cdWait)
                }
                if (!isActive || abortOutcomeRef.get() != null) return false
                val logLine = if (upcomingTokens.isNotBlank() || actorName.isNotBlank()) {
                    MobilePartySlotMapper.formatDetailedSwitchLog(
                        fromSlot = fromSlot,
                        toSlot = toSlot,
                        uiButton = mappedBtn,
                        actorName = actorName.ifBlank { fallbackLabel },
                        upcomingTokens = upcomingTokens
                    )
                } else {
                    val uiTag = MobilePartySlotMapper.uiLabel(mappedBtn) ?: mappedBtn.shortLabel
                    val reserveNum = MobilePartySlotMapper.reserveSlotNumber(mappedBtn)
                    "[Slot $fromSlot -> $toSlot | Dự bị #$reserveNum ($uiTag)] $fallbackLabel"
                }
                actions.onLog(logLine)
                withContext(NonCancellable) {
                    actions.tapButton(mappedBtn)
                    comboEngine.syncActiveSlotAfterSwitch(mappedBtn)
                    lastSwitchClockMs = nowMsProvider()
                    comboEngine.recordSwitchDispatched(lastSwitchClockMs)
                }
                val settleMs = MobilePartySlotMapper.computeEffectiveSwapSettleMs(baseSettleMs, cfg.switchDelayOffsetMs)
                delayFn(settleMs)
                return true
            }

            while (isActive && !comboEngine.combatCompleteDetected && abortOutcomeRef.get() == null && rotations < MAX_VISION_COMBAT_ROTATIONS) {
                if (comboEngine.activeSlot != startSlot) {
                    dispatchGuardedSwitch(
                        toSlot = startSlot,
                        baseSettleMs = MobilePartySlotMapper.DEFAULT_SWAP_SETTLE_MS,
                        actorName = "",
                        upcomingTokens = "",
                        fallbackLabel = "Đồng bộ đầu vòng"
                    )
                    if (!isActive || comboEngine.combatCompleteDetected || abortOutcomeRef.get() != null) break
                }
                comboEngine.session.recordLoop()
                var activeAtomicGroup: String? = null
                for (stepIdx in lockedSteps.indices) {
                    val raw = lockedSteps[stepIdx]
                    val stayingInAtomicGroup = activeAtomicGroup != null && raw.atomicGroupId == activeAtomicGroup
                    if (!isActive || abortOutcomeRef.get() != null) break
                    // Chỉ ngắt ở ranh giới an toàn sau khi hoàn tất trọn vẹn nhóm nguyên tử (VD cụm Aino E->Q / chuỗi Flins).
                    if (comboEngine.combatCompleteDetected && !stayingInAtomicGroup) break
                    activeAtomicGroup = raw.atomicGroupId

                    if (MobilePartySlotMapper.isSwitchButton(raw.button) && raw.slot in 1..4) {
                        val upcoming = ArrayList<ResinAction>(8)
                        var lookIdx = stepIdx + 1
                        while (lookIdx < lockedSteps.size && !MobilePartySlotMapper.isSwitchButton(lockedSteps[lookIdx].button)) {
                            upcoming += lockedSteps[lookIdx]
                            lookIdx++
                        }
                        val chain = ComboExecutionEngine.summarizeActionTokens(upcoming)
                        dispatchGuardedSwitch(
                            toSlot = raw.slot,
                            baseSettleMs = raw.delayMs,
                            actorName = raw.actorName,
                            upcomingTokens = chain,
                            fallbackLabel = raw.name
                        )
                        continue
                    }

                    val actionToRun = if (raw.slot == comboEngine.activeSlot) {
                        raw
                    } else {
                        raw.copy(slot = comboEngine.activeSlot)
                    }
                    // Thực thi trọn vẹn bước kỹ năng hiện tại; không ngắt giữa đòn đang giữ khi cờ vừa bật.
                    executeSingleComboAction(actionToRun) {
                        isActive && abortOutcomeRef.get() == null
                    }
                }
                rotations++
                if (isActive && !comboEngine.combatCompleteDetected && abortOutcomeRef.get() == null) {
                    delayFn(ResinDomainConfig.LOOP_COOLDOWN_MS)
                }
            }
        }

        val watcherJob: Job = launch(watcherDispatcher) {
            val debouncer = DomainClearDebouncer(DomainClearDebouncer.DEFAULT_REQUIRED_FRAMES)
            while (isActive && comboJob.isActive && !comboEngine.combatCompleteDetected) {
                if (!vision.isMediaProjectionReady()) {
                    actions.onLog("Quyền quay màn hình bị thu hồi giữa trận — Mắt Tắt, dừng an toàn")
                    abortOutcomeRef.set(VisionStopOutcome.STOPPED_NO_MEDIA_PROJECTION)
                    break
                }
                if (watchdog.currentPhase == DomainWatchdogPhase.COMBAT &&
                    watchdog.elapsedInCurrentPhase(nowMsProvider()) >= watchdog.timeoutFor(DomainWatchdogPhase.COMBAT)
                ) {
                    watchdog.requestRecoveryOrStop(DomainWatchdogPhase.COMBAT, nowMsProvider(), "quá ngưỡng combat")
                    abortOutcomeRef.set(VisionStopOutcome.STOPPED_WATCHDOG_STUCK)
                    abortDetailRef.set(DomainWatchdogPhase.COMBAT.label)
                    break
                }

                // TẮT hoàn toàn OCR & ONNX trong lúc đánh — chỉ soi duy nhất 1 mẫu 2D `DOMAIN_COMPLETE`.
                val tplHit = vision.matchTemplate(VisionTemplateSlot.DOMAIN_COMPLETE)
                val hitLabel = if (tplHit != null && tplHit.matched &&
                    tplHit.score >= VisionTemplateSlot.DOMAIN_COMPLETE.defaultThreshold
                ) {
                    tplHit.formatDebugLabel()
                } else {
                    null
                }
                val confirmed = debouncer.onMatchedText(hitLabel)
                if (confirmed != null) {
                    comboEngine.markDomainCleared(confirmed)
                    actions.onVisionComboInterrupted()
                    actions.onLog(
                        "Hết trận (combatCompleteDetected=true \"$confirmed\" 2/2 frame, giữ Slot ${comboEngine.activeSlot}) — kết thúc sạch bước hiện tại"
                    )
                    break
                }
                delayFn(combatPollIntervalMs)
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

    /** Tạm dừng mọi thao tác chạm khi thấy thông báo mất kết nối / tái kết nối tại bảng Cổ Thụ, chờ tối đa 25s. */
    private suspend fun waitForNetworkRecovery(
        initialMatch: String,
        nowMsProvider: () -> Long
    ): Boolean {
        actions.onLog("Mất kết nối (\"$initialMatch\") — tạm dừng chạm chờ mạng ổn định (tối đa ${RECONNECT_MAX_WAIT_MS / 1000}s)")
        val startMs = nowMsProvider()
        while (coroutineContext.isActive) {
            delayFn(pollIntervalMs)
            val popup = withContext(watcherDispatcher) { vision.scanAlertPopup() }
            val stillReconnecting = VisionTextMatcher.matchesReconnecting(popup) != null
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
            ResinActionType.CHECK_BURST_Q,
            ResinActionType.TAP -> {
                // Luôn bấm thẳng Q/E/NA theo đúng chuỗi combo đã định, tuyệt đối không gọi Soi Q.
                actions.tapButton(step.button)
                val waitMs = if (step.button == BotButton.BURST_Q) {
                    maxOf(step.delayMs, step.burstWaitMs).coerceAtLeast(200L)
                } else {
                    step.delayMs.coerceAtLeast(80L)
                }
                if (shouldContinue()) delayFn(waitMs)
            }
        }
    }

    /**
     * Mở chìa kiểu BetterGI: đi thẳng từng nhịp ngắn + soi mẫu `INTERACT_KEY` mỗi 150ms.
     * Khớp >= 0.78f là thả joystick ngay và trả về tọa độ đúng tâm nút; chưa học mẫu thì fallback về kiểm tra thường.
     */
    private suspend fun walkShortStepsUntilKeyPrompt(maxWalkMs: Long): PromptHit? {
        detectKeyPrompt()?.let { return it }
        var remainingMs = maxWalkMs
        while (coroutineContext.isActive && remainingMs > 0L) {
            val stepBudget = remainingMs.coerceAtMost(KEY_SHORT_WALK_PULSE_MS)
            val hit = walkPulseUntilPrompt(stepBudget) { detectKeyPrompt() }
            if (hit != null) return hit
            remainingMs -= stepBudget
            if (remainingMs > 0L) delayFn(KEY_STEP_PAUSE_MS)
        }
        return detectKeyPrompt()
    }

    private suspend fun detectKeyPrompt(): PromptHit? {
        if (vision.hasTemplate(VisionTemplateSlot.INTERACT_KEY)) {
            val hit = withContext(watcherDispatcher) { vision.matchTemplate(VisionTemplateSlot.INTERACT_KEY) }
            if (hit != null && hit.matched && hit.score >= VisionTemplateSlot.INTERACT_KEY.defaultThreshold) {
                return PromptHit(hit.formatDebugLabel(), hit.centerXPct to hit.centerYPct)
            }
            return null
        }
        val boxes = withContext(watcherDispatcher) { vision.scanInteract() }
        val text = VisionTextMatcher.matchesInteractKey(boxes) ?: return null
        return PromptHit(text, null)
    }

    private suspend fun detectTreeInteractPrompt(): PromptHit? {
        if (vision.hasTemplate(VisionTemplateSlot.ANCIENT_TREE)) {
            val hit = withContext(watcherDispatcher) { vision.matchTemplate(VisionTemplateSlot.ANCIENT_TREE) }
            if (hit != null && hit.matched && hit.score >= VisionTemplateSlot.ANCIENT_TREE.defaultThreshold) {
                return PromptHit(hit.formatDebugLabel(), hit.centerXPct to hit.centerYPct)
            }
            return null
        }
        val boxes = withContext(watcherDispatcher) { vision.scanInteract() }
        val text = VisionTextMatcher.matchesInteractTree(boxes) ?: return null
        return PromptHit(text, null)
    }

    /**
     * Tìm và tiếp cận Cổ Thụ bằng `BgiTreeOnnxDetector` (thay thế hoàn toàn Minimap HSV):
     * - Chưa thấy Cổ Thụ (`score < 0.45f`): vuốt xoay camera ngang theo nhịp đều để quét quanh sân.
     * - Thấy Cổ Thụ (`score >= 0.45f`): chỉnh nhẹ đưa tâm cây vào giữa (`|offsetX| <= 0.14f`)
     *   rồi chạy thẳng tới khi khớp nút tương tác Cổ Thụ.
     */
    private suspend fun locateAndWalkToAncientTree(
        maxSearchSteps: Int = MAX_TREE_ONNX_STEPS
    ): PromptHit? {
        val screenW = vision.screenWidthPx()
        var alignAttempts = 0
        for (step in 1..maxSearchSteps) {
            if (!coroutineContext.isActive) return null
            detectTreeInteractPrompt()?.let { return it }

            val tree = withContext(watcherDispatcher) { vision.detectAncientTree() }
            if (tree == null || tree.score < BgiTreeOnnxDetector.DEFAULT_CONF_THRESHOLD) {
                val sweepPx = BgiTreeOnnxDetector.computeSearchSweepPx(screenW)
                if (sweepPx != 0) {
                    actions.onLog("ONNX quét tìm Cổ Thụ #$step (xoay ${sweepPx}px)")
                    actions.swipeCameraHorizontalPx(sweepPx)
                    delayFn(CAMERA_SETTLE_MS)
                }
                continue
            }

            if (!BgiTreeOnnxDetector.isTreeCentered(tree.offsetX) && alignAttempts < MAX_TREE_ALIGN_ADJUSTS) {
                alignAttempts++
                val swipePx = BgiTreeOnnxDetector.computeAlignSwipePx(tree.offsetX, screenW)
                if (swipePx != 0) {
                    actions.onLog(
                        "Thấy Cổ Thụ (${"%.2f".format(tree.score)}, dx ${"%+.2f".format(tree.offsetX)}) -> căn tâm ${swipePx}px"
                    )
                    actions.swipeCameraHorizontalPx(swipePx)
                    delayFn(CAMERA_SETTLE_MS)
                    continue
                }
            }

            actions.onLog(
                "Cổ Thụ chính tâm (${"%.2f".format(tree.score)}, dx ${"%+.2f".format(tree.offsetX)}) -> chạy thẳng"
            )
            alignAttempts = 0
            val hit = walkPulseUntilPrompt(TREE_APPROACH_PULSE_MS) { detectTreeInteractPrompt() }
            if (hit != null) return hit
        }
        return detectTreeInteractPrompt()
    }

    private suspend fun walkPulseUntilPrompt(
        maxWalkMs: Long,
        detector: suspend () -> PromptHit?
    ): PromptHit? = coroutineScope {
        detector()?.let { return@coroutineScope it }
        val stopWalking = AtomicBoolean(false)
        var detected: PromptHit? = null

        val walkJob = launch {
            actions.pushJoystickUntil(maxWalkMs) {
                isActive && !stopWalking.get()
            }
        }

        var elapsedMs = 0L
        while (isActive && walkJob.isActive && !stopWalking.get()) {
            delayFn(pollIntervalMs)
            elapsedMs += pollIntervalMs
            val hit = detector()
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

    private suspend fun waitForContinueButton(timeoutMs: Long): PromptHit? {
        var waited = 0L
        val useTpl = vision.hasTemplate(VisionTemplateSlot.CONTINUE_BUTTON)
        while (coroutineContext.isActive && waited <= timeoutMs) {
            if (useTpl) {
                val hit = withContext(watcherDispatcher) { vision.matchTemplate(VisionTemplateSlot.CONTINUE_BUTTON) }
                if (hit != null && hit.matched && hit.score >= VisionTemplateSlot.CONTINUE_BUTTON.defaultThreshold) {
                    return PromptHit(hit.formatDebugLabel(), hit.centerXPct to hit.centerYPct)
                }
            } else {
                val hit = withContext(watcherDispatcher) {
                    VisionTextMatcher.matchesRetryContinue(vision.scanRetry())
                }
                if (hit != null) return PromptHit(hit, null)
            }
            delayFn(pollIntervalMs)
            waited += pollIntervalMs
        }
        return null
    }

    companion object {
        const val KEY_TEMPLATE_POLL_MS = 150L
        const val POLL_INTERVAL_MS = KEY_TEMPLATE_POLL_MS
        const val COMBAT_TEMPLATE_POLL_MS = 900L
        const val KEY_SHORT_WALK_PULSE_MS = 650L
        const val KEY_STEP_PAUSE_MS = 90L
        const val PRE_RUN_SLOT_RESET_WAIT_MS = 450L
        const val KEY_FIRST_WALK_TIMEOUT_MS = 5_200L
        const val KEY_SHORT_RETRY_WALK_TIMEOUT_MS = 2_600L
        const val KEY_POST_INTERACT_WAIT_MS = 700L
        const val PRE_TREE_SEARCH_WAIT_MS = 400L
        const val MAX_TREE_ONNX_STEPS = 14
        const val WATCHDOG_RESCUE_TREE_STEPS = 6
        const val MAX_TREE_ALIGN_ADJUSTS = 4
        const val CAMERA_SETTLE_MS = 200L
        const val TREE_APPROACH_PULSE_MS = 1_600L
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
