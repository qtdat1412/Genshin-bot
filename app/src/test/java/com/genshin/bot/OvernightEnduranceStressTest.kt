package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OvernightEnduranceStressTest {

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
    fun eightHourChaosEndurance_bothTeamsWithLagRetriesPauseAndAccessibilityLoss() {
        val session = BotSessionController(maxLogLines = 3, maxDiagnosticLines = 50)
        val engine = ComboExecutionEngine(session)
        var now = 0L
        var totalPausedMs = 0L

        for (team in listOf(ResinTeam.MAVUIKA, ResinTeam.FLINS)) {
            session.autoStopConfig = AutoStopConfig(maxLoops = 0, maxMinutes = 240) // 4h per team = 8h total
            var token = engine.startCombo(team, now)
            val comboSize = ResinDomainConfig.getCombo(team).size
            var activeChar = 1
            var stepsProcessed = 0
            var stopped = false

            while (!stopped && stepsProcessed < 20_000) {
                when (val loopDec = engine.beginLoop(token, now, accessibilityAvailable = true)) {
                    is LoopStartDecision.AutoStopped -> {
                        stopped = true
                        break
                    }
                    is LoopStartDecision.Proceed -> {
                        var inLoop = true
                        while (inLoop) {
                            // Inject Accessibility disconnect mid-combo every 1200 steps
                            if (stepsProcessed > 0 && stepsProcessed % 1200 == 0) {
                                val paused = engine.nextAction(token, now, accessibilityAvailable = false)
                                assertEquals(StepDispatchDecision.PausedForAccessibility, paused)
                                now += 15_000L
                                totalPausedMs += 15_000L
                                assertEquals(
                                    ResumeDecision.BlockedNoAccessibility,
                                    engine.resume(now, accessibilityAvailable = false)
                                )
                                assertTrue(engine.onAccessibilityRestored())
                                val res = engine.resume(now, accessibilityAvailable = true) as ResumeDecision.Resumed
                                token = res.token
                                val resumeLoop = engine.beginLoop(token, now, accessibilityAvailable = true) as LoopStartDecision.Proceed
                                assertEquals(res.resumeStepIndex, resumeLoop.stepIndex)
                            }

                            val disp = engine.nextAction(token, now, accessibilityAvailable = true) as StepDispatchDecision.Execute
                            val stepIdx = disp.stepIndex

                            // Inject single CANCELLED gesture every 150 steps -> must retry exact same step without double-switching slot
                            if (stepsProcessed > 0 && stepsProcessed % 150 == 0) {
                                now += 60L
                                val retry = engine.onStepFinished(
                                    token,
                                    GestureOutcome.CANCELLED,
                                    75L,
                                    60L,
                                    disp.action.delayMs,
                                    now
                                ) as StepAdvanceDecision.WaitThenNextStep
                                assertTrue(retry.isRetry)
                                assertEquals(stepIdx, retry.nextStepIndex)
                                now += retry.delayMs
                            }

                            // Track party slot transition ONLY on completed step
                            if (disp.action.button in setOf(BotButton.SLOT_1, BotButton.SLOT_2, BotButton.SLOT_3)) {
                                activeChar = simulatePartySlotSwitch(activeChar, disp.action.button)
                            }

                            // Inject FPS lag spike every 90 steps
                            val actualGestureMs = if (stepsProcessed % 90 == 0) 525L else 75L
                            now += 1_500L
                            stepsProcessed++

                            when (val adv = engine.onStepFinished(
                                token = token,
                                outcome = GestureOutcome.COMPLETED,
                                expectedGestureMs = 75L,
                                actualElapsedMs = actualGestureMs,
                                baseDelayMs = disp.action.delayMs,
                                nowMs = now
                            )) {
                                is StepAdvanceDecision.AutoStopped -> {
                                    assertEquals("Must return to Slot #1 at end of combo ($team)", 1, activeChar)
                                    stopped = true
                                    inLoop = false
                                }
                                is StepAdvanceDecision.WaitThenNextLoop -> {
                                    assertEquals("Must return to Slot #1 at end of combo ($team)", 1, activeChar)
                                    now += adv.delayMs
                                    inLoop = false
                                }
                                is StepAdvanceDecision.WaitThenNextStep -> {
                                    // Inject user Pause/Resume mid-combo every 800 steps
                                    if (stepsProcessed % 800 == 0) {
                                        assertTrue(engine.pause(now))
                                        now += 10_000L
                                        totalPausedMs += 10_000L
                                        val res = engine.resume(now, accessibilityAvailable = true) as ResumeDecision.Resumed
                                        token = res.token
                                    }
                                }
                                else -> throw AssertionError("Unexpected advance decision: $adv")
                            }
                        }
                    }
                    else -> throw AssertionError("Unexpected loop decision: $loopDec")
                }
            }

            assertTrue("$team 4h session must reach auto-stop", stopped)
            assertEquals(BotRunState.IDLE, session.state)
            assertTrue("$team should record lag spikes", session.lagSpikeCount > 0)
            assertTrue("$team should record retries", session.retryCount > 0)
            assertTrue("$team should record accessibility losses", session.accessibilityLossCount > 0)
            assertEquals(50, session.diagnosticLogs().size)
            assertEquals(3, session.recentLogs().size)
            assertTrue("$team completed steps ($stepsProcessed) should cover many loops", stepsProcessed > comboSize * 200)
        }

        assertTrue("Paused time should be tracked", totalPausedMs > 0L)
    }

    @Test
    fun toggleDebouncer_blocksRapidSpamAndAllowsAfterInterval() {
        val debouncer = ToggleDebouncer(minIntervalMs = 250L)

        // First tap succeeds
        assertTrue(debouncer.tryAcquire(1_000L))
        // 20 rapid taps within 240ms must all be rejected
        for (offset in 10L..240L step 12L) {
            assertFalse("Tap at +${offset}ms should be debounced", debouncer.tryAcquire(1_000L + offset))
        }
        // Exactly at 250ms succeeds
        assertTrue(debouncer.tryAcquire(1_250L))
        assertFalse(debouncer.tryAcquire(1_400L))

        // Reset unlocks immediately
        debouncer.reset()
        assertTrue(debouncer.tryAcquire(1_405L))
    }

    @Test
    fun adaptiveUiTick_minimizesWakeupsWhenCollapsedOrPaused() {
        assertEquals(0L, OverlayRuntimePolicy.computeAdaptiveUiTickMs(expanded = true, BotRunState.IDLE, false))
        assertEquals(0L, OverlayRuntimePolicy.computeAdaptiveUiTickMs(expanded = false, BotRunState.IDLE, false))
        assertEquals(0L, OverlayRuntimePolicy.computeAdaptiveUiTickMs(expanded = false, BotRunState.PAUSED, false))
        assertEquals(
            OverlayRuntimePolicy.TICK_PANEL_EXPANDED_MS,
            OverlayRuntimePolicy.computeAdaptiveUiTickMs(expanded = true, BotRunState.PAUSED, false)
        )
        assertEquals(
            OverlayRuntimePolicy.TICK_PANEL_EXPANDED_MS,
            OverlayRuntimePolicy.computeAdaptiveUiTickMs(expanded = true, BotRunState.RUNNING, false)
        )
        assertEquals(
            OverlayRuntimePolicy.TICK_COLLAPSED_COOLDOWN_MS,
            OverlayRuntimePolicy.computeAdaptiveUiTickMs(expanded = false, BotRunState.RUNNING, hasVisibleCooldown = true)
        )
        assertEquals(
            OverlayRuntimePolicy.TICK_COLLAPSED_IDLE_LOOP_MS,
            OverlayRuntimePolicy.computeAdaptiveUiTickMs(expanded = false, BotRunState.RUNNING, hasVisibleCooldown = false)
        )
    }

    @Test
    fun safeInsetsClampingAndPanelSize_avoidNotchAndNavBarAcrossAllAspectRatios() {
        val notchInsets = OverlaySafeInsets(left = 110, top = 80, right = 48, bottom = 64)
        val screens = listOf(
            1920 to 1080, // 16:9
            2400 to 1080, // 20:9
            2520 to 1080, // 21:9
            1080 to 2400  // portrait 20:9
        )

        for ((w, h) in screens) {
            val bubbleSize = 168
            // Trying to drag bubble into top-left notch clamps to (110, 80)
            val (tlX, tlY) = OverlayRuntimePolicy.clampInSafeBounds(-200, -200, bubbleSize, bubbleSize, w, h, notchInsets)
            assertEquals(110, tlX)
            assertEquals(80, tlY)

            // Trying to drag bubble into bottom-right gesture edge clamps inside safe area
            val (brX, brY) = OverlayRuntimePolicy.clampInSafeBounds(9999, 9999, bubbleSize, bubbleSize, w, h, notchInsets)
            assertEquals(w - notchInsets.right - bubbleSize, brX)
            assertEquals(h - notchInsets.bottom - bubbleSize, brY)

            // Adaptive panel size never overflows screen even with bad density
            val (pw, ph) = OverlayRuntimePolicy.computePanelSize(w, h, density = 3.0f)
            assertTrue("Panel width $pw <= screen $w", pw <= w)
            assertTrue("Panel height $ph <= screen $h", ph <= h)
        }

        // Degenerate density falls back safely
        val (safeW, safeH) = OverlayRuntimePolicy.computePanelSize(720, 360, density = Float.NaN)
        assertTrue(safeW in 1..720)
        assertTrue(safeH in 1..360)
    }

    @Test
    fun lowPowerCaptureBuffer_staysUnderFourMegabytesForAllResolutions() {
        val resolutions = listOf(
            1920 to 1080,
            2400 to 1080,
            2520 to 1080,
            3200 to 1440,
            3840 to 1644
        )
        for ((w, h) in resolutions) {
            val (cw, ch) = ScreenCaptureService.computeCaptureDimensions(w, h)
            assertTrue("Long edge capped at 960, got ${cw}x${ch}", maxOf(cw, ch) <= 960)
            val twoBuffersBytes = cw.toLong() * ch.toLong() * 4L * 2L
            assertTrue("2 RGBA buffers (${twoBuffersBytes}B) must stay <= 4.5MB", twoBuffersBytes <= 4_500_000L)
        }
    }

    @Test
    fun woodcuttingConfigAndTapStep_validateEdgeValues() {
        // Negative/zero hitsPerTree clamps to 1
        val singleHit = WoodcuttingConfig(hitsPerTree = 0, useGadgetInstead = false).toSteps()
        assertEquals(1, singleHit.size)

        // Default 3-hit mode uses cycleCooldownMs on final hit
        val threeHits = WoodcuttingConfig(hitsPerTree = 3, hitDelayMs = 520L, cycleCooldownMs = 1800L).toSteps()
        assertEquals(3, threeHits.size)
        assertEquals(520L, threeHits[0].delayMs)
        assertEquals(520L, threeHits[1].delayMs)
        assertEquals(1800L, threeHits[2].delayMs)

        // Gadget mode produces 1 step
        val gadget = WoodcuttingConfig(useGadgetInstead = true).toSteps()
        assertEquals(1, gadget.size)

        // TapStep rejects invalid bounds
        var threw = false
        try {
            TapStep(xPct = 1.5f, yPct = 0.5f, delayMs = 100L)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("TapStep must reject xPct > 1f", threw)
    }
}
