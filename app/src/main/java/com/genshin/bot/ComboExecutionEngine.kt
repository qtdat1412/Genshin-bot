package com.genshin.bot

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
