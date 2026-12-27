package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComboInterruptionStressTest {

    private fun simulatePartySlotSwitch(currentActive: Int, slotButton: BotButton): Int {
        val offField = (1..4).filter { it != currentActive }
        return when (slotButton) {
            BotButton.SLOT_1 -> offField[0]
            BotButton.SLOT_2 -> offField[1]
            BotButton.SLOT_3 -> offField[2]
            else -> currentActive
        }
    }

    @Test
    fun mavuikaCombo_pauseAndResumeMidRotation_preservesStepAndSlotOrder() {
        val session = BotSessionController(maxLogLines = 3)
        val engine = ComboExecutionEngine(session)
        var now = 1_000L

        val token1 = engine.startCombo(ResinTeam.MAVUIKA, now)
        val totalSteps = ResinDomainConfig.getCombo(ResinTeam.MAVUIKA).size

        val loopStart = engine.beginLoop(token1, now, accessibilityAvailable = true)
        assertTrue(loopStart is LoopStartDecision.Proceed)
        assertEquals(1, (loopStart as LoopStartDecision.Proceed).loopNumber)
        assertFalse(loopStart.isResumingMidLoop)

        var activeChar = 1
        val visitedChars = mutableListOf(activeChar)
        val executedNames = mutableListOf<String>()

        // Run first 9 steps (up to Bennett Q), then pause mid-combo
        val pauseAtStep = 9
        for (i in 0 until pauseAtStep) {
            val disp = engine.nextAction(token1, now, accessibilityAvailable = true) as StepDispatchDecision.Execute
            assertEquals(i, disp.stepIndex)
            executedNames.add(disp.action.name)
            if (disp.action.button in setOf(BotButton.SLOT_1, BotButton.SLOT_2, BotButton.SLOT_3)) {
                activeChar = simulatePartySlotSwitch(activeChar, disp.action.button)
                visitedChars.add(activeChar)
            }
            now += 400L
            val adv = engine.onStepFinished(
                token = token1,
                outcome = GestureOutcome.COMPLETED,
                expectedGestureMs = 75L,
                actualElapsedMs = 80L,
                baseDelayMs = disp.action.delayMs,
                nowMs = now
            )
            assertTrue(adv is StepAdvanceDecision.WaitThenNextStep)
        }

        assertEquals(pauseAtStep, engine.currentStepIndex)
        assertTrue(engine.pause(now))
        assertEquals(BotRunState.PAUSED, session.state)

        // Any stale in-flight callback from token1 MUST be ignored
        val staleAdv = engine.onStepFinished(
            token = token1,
            outcome = GestureOutcome.COMPLETED,
            expectedGestureMs = 75L,
            actualElapsedMs = 80L,
            baseDelayMs = 300L,
            nowMs = now + 50L
        )
        assertEquals(StepAdvanceDecision.Ignored, staleAdv)
        assertEquals(pauseAtStep, engine.currentStepIndex)

        // Stay paused for 60 seconds -> elapsed active time must NOT include paused time
        val elapsedBeforePause = session.elapsedMs(now)
        now += 60_000L
        assertEquals(elapsedBeforePause, session.elapsedMs(now))

        // Resume -> must keep exact step index and NOT double-count loop #1
        val resumed = engine.resume(now, accessibilityAvailable = true) as ResumeDecision.Resumed
        assertNotEquals(token1, resumed.token)
        assertEquals(ResinTeam.MAVUIKA, resumed.team)
        assertEquals(pauseAtStep, resumed.resumeStepIndex)

        val resumeLoop = engine.beginLoop(resumed.token, now, accessibilityAvailable = true) as LoopStartDecision.Proceed
        assertTrue(resumeLoop.isResumingMidLoop)
        assertEquals(pauseAtStep, resumeLoop.stepIndex)
        assertEquals(1, resumeLoop.loopNumber)
        assertEquals(1, session.loopCount)

        // Complete the remaining steps of Mavuika combo
        var finishedLoop = false
        while (!finishedLoop) {
            val disp = engine.nextAction(resumed.token, now, accessibilityAvailable = true) as StepDispatchDecision.Execute
            executedNames.add(disp.action.name)
            if (disp.action.button in setOf(BotButton.SLOT_1, BotButton.SLOT_2, BotButton.SLOT_3)) {
                activeChar = simulatePartySlotSwitch(activeChar, disp.action.button)
                visitedChars.add(activeChar)
            }
            now += 500L
            when (engine.onStepFinished(resumed.token, GestureOutcome.COMPLETED, 75L, 80L, disp.action.delayMs, now)) {
                is StepAdvanceDecision.WaitThenNextLoop -> finishedLoop = true
                is StepAdvanceDecision.WaitThenNextStep -> Unit
                else -> throw AssertionError("Unexpected advance decision while finishing Mavuika combo")
            }
        }

        assertEquals(totalSteps, executedNames.size)
        assertEquals(ResinDomainConfig.getCombo(ResinTeam.MAVUIKA).map { it.name }, executedNames)
        // Exact party rotation preserved across Pause/Resume: #1 -> #2 -> #4 -> #3 -> #1
        assertEquals(listOf(1, 2, 4, 3, 1), visitedChars)
        assertEquals(0, engine.currentStepIndex)
    }

    @Test
    fun flinsCombo_multiplePauseResumeAndMidComboStop_resetsCleanly() {
        val session = BotSessionController(maxLogLines = 3)
        val engine = ComboExecutionEngine(session)
        var now = 5_000L

        val token1 = engine.startCombo(ResinTeam.FLINS, now)
        engine.beginLoop(token1, now, accessibilityAvailable = true)

        var activeChar = 1
        val visited = mutableListOf(activeChar)

        // Execute 5 steps (Sang Ineffa -> Ineffa E -> Ineffa Q -> Sang Aino -> Aino E)
        repeat(5) {
            val disp = engine.nextAction(token1, now, accessibilityAvailable = true) as StepDispatchDecision.Execute
            if (disp.action.button in setOf(BotButton.SLOT_1, BotButton.SLOT_2, BotButton.SLOT_3)) {
                activeChar = simulatePartySlotSwitch(activeChar, disp.action.button)
                visited.add(activeChar)
            }
            now += 350L
            engine.onStepFinished(token1, GestureOutcome.COMPLETED, 75L, 75L, disp.action.delayMs, now)
        }
        assertEquals(5, engine.currentStepIndex)

        // Pause #1 -> Resume #1
        assertTrue(engine.pause(now))
        now += 10_000L
        val token2 = (engine.resume(now, accessibilityAvailable = true) as ResumeDecision.Resumed).token
        val loop2 = engine.beginLoop(token2, now, accessibilityAvailable = true) as LoopStartDecision.Proceed
        assertTrue(loop2.isResumingMidLoop)
        assertEquals(5, loop2.stepIndex)

        // Execute 8 more steps (through Aino Q, Sucrose E, Về Flins, Flins E1/E2/Q1, Flins đánh 1)
        repeat(8) {
            val disp = engine.nextAction(token2, now, accessibilityAvailable = true) as StepDispatchDecision.Execute
            if (disp.action.button in setOf(BotButton.SLOT_1, BotButton.SLOT_2, BotButton.SLOT_3)) {
                activeChar = simulatePartySlotSwitch(activeChar, disp.action.button)
                visited.add(activeChar)
            }
            now += 350L
            engine.onStepFinished(token2, GestureOutcome.COMPLETED, 75L, 75L, disp.action.delayMs, now)
        }
        assertEquals(13, engine.currentStepIndex)
        assertEquals(listOf(1, 2, 4, 3, 1), visited)

        // Pause #2 -> then STOP while paused
        assertTrue(engine.pause(now))
        assertFalse(engine.pause(now + 100L)) // already paused
        engine.stop(now + 200L, "Dừng khẩn cấp (Vol-)")

        assertEquals(BotRunState.IDLE, session.state)
        assertEquals(0, engine.currentStepIndex)
        assertNull(engine.activeTeam)
        assertEquals(ResumeDecision.NotPaused, engine.resume(now + 300L, accessibilityAvailable = true))
        assertEquals(StepDispatchDecision.Ignored, engine.nextAction(token2, now + 300L, accessibilityAvailable = true))

        // Fresh start begins cleanly from step 0 (Sang Ineffa)
        val token3 = engine.startCombo(ResinTeam.FLINS, now + 1_000L)
        val freshLoop = engine.beginLoop(token3, now + 1_000L, accessibilityAvailable = true) as LoopStartDecision.Proceed
        assertFalse(freshLoop.isResumingMidLoop)
        assertEquals(0, freshLoop.stepIndex)
        val firstAction = engine.nextAction(token3, now + 1_000L, accessibilityAvailable = true) as StepDispatchDecision.Execute
        assertEquals("Sang Ineffa", firstAction.action.name)
    }

    @Test
    fun accessibilityRevokedMidCombo_autoPausesPreservesStepAndRecoversCleanly() {
        val session = BotSessionController(maxLogLines = 3)
        val engine = ComboExecutionEngine(session)
        var now = 0L

        val token1 = engine.startCombo(ResinTeam.MAVUIKA, now)
        engine.beginLoop(token1, now, accessibilityAvailable = true)

        // Execute 4 steps
        repeat(4) {
            val disp = engine.nextAction(token1, now, accessibilityAvailable = true) as StepDispatchDecision.Execute
            now += 300L
            engine.onStepFinished(token1, GestureOutcome.COMPLETED, 75L, 80L, disp.action.delayMs, now)
        }
        assertEquals(4, engine.currentStepIndex)

        // Accessibility dies right before step 4 (Xilonen N2)
        val lostDecision = engine.nextAction(token1, now, accessibilityAvailable = false)
        assertEquals(StepDispatchDecision.PausedForAccessibility, lostDecision)
        assertEquals(BotRunState.PAUSED, session.state)
        assertTrue(engine.pausedByAccessibilityLoss)
        assertEquals(4, engine.currentStepIndex)
        assertTrue(session.recentLogs().last().contains("Mất Trợ năng"))

        // Cannot resume while Accessibility is still off
        assertEquals(ResumeDecision.BlockedNoAccessibility, engine.resume(now + 5_000L, accessibilityAvailable = false))
        assertEquals(BotRunState.PAUSED, session.state)

        // Accessibility reconnects -> logs clear prompt, waits for user to resume
        assertTrue(engine.onAccessibilityRestored())
        assertTrue(session.recentLogs().last().contains("Tiếp tục"))

        // User taps Resume -> continues from step 4 (Xilonen N2)
        val resumed = engine.resume(now + 8_000L, accessibilityAvailable = true) as ResumeDecision.Resumed
        assertFalse(engine.pausedByAccessibilityLoss)
        assertEquals(4, resumed.resumeStepIndex)
        val nextStep = engine.nextAction(resumed.token, now + 8_000L, accessibilityAvailable = true) as StepDispatchDecision.Execute
        assertEquals("Xilonen N2", nextStep.action.name)
    }

    @Test
    fun frameDropAndGestureFailureGuard_compensatesLagRetriesOnceAndAutoPausesOnRepeatedErrors() {
        val session = BotSessionController(maxLogLines = 3)
        val engine = ComboExecutionEngine(session)
        var now = 0L
        val token = engine.startCombo(ResinTeam.FLINS, now)
        engine.beginLoop(token, now, accessibilityAvailable = true)

        // Step 0: Severe FPS drop -> expected 75ms tap took 675ms (drift = 600ms) -> extra +300ms settle
        val step0 = engine.nextAction(token, now, accessibilityAvailable = true) as StepDispatchDecision.Execute
        now += 675L
        val lagAdv = engine.onStepFinished(
            token = token,
            outcome = GestureOutcome.COMPLETED,
            expectedGestureMs = 75L,
            actualElapsedMs = 675L,
            baseDelayMs = step0.action.delayMs,
            nowMs = now
        ) as StepAdvanceDecision.WaitThenNextStep
        assertFalse(lagAdv.isRetry)
        assertEquals(1, lagAdv.nextStepIndex)
        assertEquals(step0.action.delayMs + 300L, lagAdv.delayMs)
        assertTrue(session.recentLogs().last().contains("Lag +600ms"))

        // Step 1: Single cancelled gesture -> retries exact same step index (1)
        val retryAdv = engine.onStepFinished(
            token = token,
            outcome = GestureOutcome.CANCELLED,
            expectedGestureMs = 75L,
            actualElapsedMs = 40L,
            baseDelayMs = 600L,
            nowMs = now + 100L
        ) as StepAdvanceDecision.WaitThenNextStep
        assertTrue(retryAdv.isRetry)
        assertEquals(1, retryAdv.nextStepIndex)
        assertEquals(FrameDropGuard.DEFAULT_RETRY_BACKOFF_MS, retryAdv.delayMs)

        // Retry succeeds -> failure counter resets to 0 and advances to step 2
        val recoverAdv = engine.onStepFinished(
            token = token,
            outcome = GestureOutcome.COMPLETED,
            expectedGestureMs = 75L,
            actualElapsedMs = 80L,
            baseDelayMs = 600L,
            nowMs = now + 400L
        ) as StepAdvanceDecision.WaitThenNextStep
        assertFalse(recoverAdv.isRetry)
        assertEquals(2, recoverAdv.nextStepIndex)
        assertEquals(0, engine.frameDropGuard.consecutiveFailures)

        // 4 consecutive failures (CANCELLED / TIMED_OUT / DISPATCH_FAILED) -> auto-pause cleanly
        engine.onStepFinished(token, GestureOutcome.TIMED_OUT, 75L, 2600L, 400L, now + 3_000L)
        engine.onStepFinished(token, GestureOutcome.DISPATCH_FAILED, 75L, 5L, 400L, now + 3_300L)
        engine.onStepFinished(token, GestureOutcome.CANCELLED, 75L, 50L, 400L, now + 3_600L)
        val autoPaused = engine.onStepFinished(token, GestureOutcome.TIMED_OUT, 75L, 2600L, 400L, now + 6_200L)
        assertTrue(autoPaused is StepAdvanceDecision.AutoPaused)
        assertEquals(BotRunState.PAUSED, session.state)
        assertTrue(session.recentLogs().last().contains("Lỗi cảm ứng liên tiếp"))
    }

    @Test
    fun overnightEightHourSimulation_keepsBoundedLogsAndExactAutoStopTiming() {
        val session = BotSessionController(maxLogLines = 3)
        session.autoStopConfig = AutoStopConfig(maxLoops = 0, maxMinutes = 480) // 8 hours
        val engine = ComboExecutionEngine(session)

        var now = 10_000L
        val token = engine.startCombo(ResinTeam.MAVUIKA, now)
        val comboSize = ResinDomainConfig.getCombo(ResinTeam.MAVUIKA).size

        var loopsCompleted = 0
        var stoppedReason: String? = null

        // Simulate 28.8s per loop (~1,000 loops = 8 hours)
        val stepDurationMs = 28_800L / comboSize
        while (stoppedReason == null && loopsCompleted < 1_500) {
            when (val loopDec = engine.beginLoop(token, now, accessibilityAvailable = true)) {
                is LoopStartDecision.AutoStopped -> {
                    stoppedReason = loopDec.reason
                    break
                }
                is LoopStartDecision.Proceed -> {
                    var inLoop = true
                    while (inLoop) {
                        val disp = engine.nextAction(token, now, accessibilityAvailable = true) as StepDispatchDecision.Execute
                        session.appendLog(disp.action.name)
                        now += stepDurationMs
                        when (val adv = engine.onStepFinished(token, GestureOutcome.COMPLETED, 75L, 80L, disp.action.delayMs, now)) {
                            is StepAdvanceDecision.AutoStopped -> {
                                stoppedReason = adv.reason
                                inLoop = false
                            }
                            is StepAdvanceDecision.WaitThenNextLoop -> {
                                loopsCompleted++
                                now += adv.delayMs
                                inLoop = false
                            }
                            is StepAdvanceDecision.WaitThenNextStep -> Unit
                            else -> throw AssertionError("Unexpected state during 8h endurance simulation: $adv")
                        }
                    }
                }
                else -> throw AssertionError("Unexpected loop decision: $loopDec")
            }
        }

        assertTrue("Auto-stop must fire at 8 hours (480 minutes)", stoppedReason?.contains("480") == true)
        assertEquals(BotRunState.IDLE, session.state)
        assertTrue("Should complete ~950-1050 loops over 8h, got $loopsCompleted", loopsCompleted in 900..1100)
        assertEquals("Mini-log must never exceed 3 lines", 3, session.recentLogs().size)
        assertEquals("08:00:00", BotSessionController.formatDuration(480L * 60_000L))
    }
}
