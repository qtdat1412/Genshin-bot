package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class UnifiedFeaturesIntegrationTest {

    @Test
    fun customRotation_liveQ_humanizedInput_watchdog_andResinBudget_workTogetherSeamlessly() {
        val session = BotSessionController(maxLogLines = 3, maxDiagnosticLines = 50)
        session.resinBudgetConfig = ResinBudgetConfig(
            enabled = true,
            costMode = ResinCostMode.CONDENSED_40,
            availableResin = 80 // 2 runs x 40 resin
        )
        val engine = ComboExecutionEngine(session)
        val watchdog = ThermalBatteryWatchdog(
            ThermalBatteryConfig(enabled = true, maxTempCelsius = 42.0f, minBatteryPercent = 15)
        )
        val keyHandler = HardwareKeyStopHandler()
        val gameGuard = ForegroundGameGuard()
        val humanCfg = HumanizedInputConfig(
            enabled = true,
            minOffsetPx = 4,
            maxOffsetPx = 8,
            minTimingJitterPct = 0.05f,
            maxTimingJitterPct = 0.10f
        )
        val rng = Random(20261227L)

        // NV2 learns Electro Q sample; NV4 stays unlearned (falls back to 7-element detector)
        val electroCenter = PixelColorSampler.rgbToHsv(178, 95, 242)
        val electroRing = List(8) { PixelColorSampler.rgbToHsv(186, 112, 246) }
        val learnedSlot2 = PixelColorSampler.learnBurstSample(electroCenter, electroRing, 178, 95, 242)
        val learnedSlots = arrayOf<LearnedBurstSample?>(null, learnedSlot2, null, null)

        // Custom Rotation covering all 6 action types across slots 1..4
        val customRot = CustomRotation(
            id = "c1",
            name = "Aggravate Tùy Biến",
            steps = listOf(
                RotationStep(1, RotationActionKind.TAP_E, 500),
                RotationStep(2, RotationActionKind.HOLD_E, 900),
                RotationStep(2, RotationActionKind.BURST_Q, 1600),
                RotationStep(4, RotationActionKind.BURST_Q, 1500),
                RotationStep(3, RotationActionKind.DASH, 320),
                RotationStep(3, RotationActionKind.WAIT, 250),
                RotationStep(1, RotationActionKind.ATTACK_N, 2)
            )
        )
        val plan = RotationCompiler.plan(customRot)

        var now = 1_000L
        gameGuard.onForegroundPackageChanged("com.miHoYo.GenshinImpact", isBotRunning = false)
        var token = engine.startPlan(plan, now)
        gameGuard.onSessionStarted()
        assertNull(engine.activeTeam)
        assertEquals(plan.key, engine.activePlan?.key)

        var activeSlot = 1
        var thermalPauseInjected = false
        var stoppedReason: String? = null

        while (stoppedReason == null) {
            when (val loopDec = engine.beginLoop(token, now, accessibilityAvailable = true)) {
                is LoopStartDecision.AutoStopped -> {
                    stoppedReason = loopDec.reason
                    break
                }
                is LoopStartDecision.Proceed -> {
                    // Humanized Bézier joystick drag before loop 1
                    val joyPath = HumanizedInputEngine.buildJoystickPathPoints(
                        BotButton.JOYSTICK.defaultX,
                        BotButton.JOYSTICK.defaultY,
                        BotButton.JOYSTICK.defaultX,
                        0.535f,
                        2400,
                        1080,
                        humanCfg,
                        rng
                    )
                    assertTrue(joyPath.size >= 6)

                    var inLoop = true
                    while (inLoop) {
                        // Mid-run overheat at step 3 of loop 1 -> auto-pause & resume via ResumedPlan
                        if (!thermalPauseInjected && engine.currentStepIndex == 3) {
                            thermalPauseInjected = true
                            val hotAction = watchdog.evaluate(BatteryReading(43.2f, 70), session.isRunning)
                            assertTrue(hotAction is ThermalGuardAction.AutoPause)
                            assertTrue(engine.pause(now))
                            assertEquals(BotRunState.PAUSED, session.state)

                            // Device cools down -> resume custom plan at exact step 3
                            now += 30_000L
                            assertEquals(ThermalGuardAction.Ok, watchdog.evaluate(BatteryReading(38.0f, 69), false))
                            val resumed = engine.resume(now, accessibilityAvailable = true)
                            assertTrue("Custom rotation must return ResumedPlan", resumed is ResumeDecision.ResumedPlan)
                            val rp = resumed as ResumeDecision.ResumedPlan
                            assertEquals(3, rp.resumeStepIndex)
                            assertEquals(plan.displayName, rp.plan.displayName)
                            token = rp.token
                        }

                        val disp = engine.nextAction(token, now, accessibilityAvailable = true) as StepDispatchDecision.Execute
                        val step = disp.action
                        activeSlot = ResinDomainConfig.nextActiveSlot(activeSlot, step.button)
                        assertEquals(activeSlot, step.slot)

                        // Verify humanized tap coordinate stays strictly in 2400x1080 screen bounds
                        val (tx, ty) = if (step.type == ResinActionType.DASH) {
                            HumanizedInputEngine.computeTapPoint(
                                ButtonCoordsStore.DASH_DEFAULT_X,
                                ButtonCoordsStore.DASH_DEFAULT_Y,
                                2400,
                                1080,
                                humanCfg,
                                10,
                                rng
                            )
                        } else {
                            HumanizedInputEngine.computeTapPoint(
                                step.button.defaultX,
                                step.button.defaultY,
                                2400,
                                1080,
                                humanCfg,
                                10,
                                rng
                            )
                        }
                        assertTrue(tx in 1f..2398f && ty in 1f..1078f)

                        if (step.type == ResinActionType.CHECK_BURST_Q) {
                            val learned = learnedSlots[step.slot - 1]
                            val frameHsv = if (step.slot == 2) {
                                // Slot 2 matches learned Electro Q
                                PixelColorSampler.rgbToHsv(174, 92, 238)
                            } else {
                                // Slot 4 has no learned sample -> Dendro ready via 7-element fallback
                                PixelColorSampler.rgbToHsv(135, 215, 65)
                            }
                            val res = PixelColorSampler.evaluateBurst(frameHsv, List(8) { frameHsv }, learned)
                            session.recordBurstCheck(res)
                            assertTrue(res.ready)
                            assertEquals(step.slot == 2, res.usedLearnedSample)
                        }

                        val waitMs = if (step.type == ResinActionType.WAIT) {
                            step.delayMs
                        } else {
                            HumanizedInputEngine.jitterDurationMs(step.delayMs, minMs = 80L, config = humanCfg, random = rng)
                        }
                        now += waitMs + step.holdMs

                        when (val adv = engine.onStepFinished(
                            token = token,
                            outcome = GestureOutcome.COMPLETED,
                            expectedGestureMs = if (step.type == ResinActionType.HOLD) step.holdMs else 75L,
                            actualElapsedMs = if (step.type == ResinActionType.HOLD) step.holdMs else 78L,
                            baseDelayMs = waitMs,
                            nowMs = now
                        )) {
                            is StepAdvanceDecision.AutoStopped -> {
                                assertEquals("Combo must end back on NV1", 1, activeSlot)
                                stoppedReason = adv.reason
                                inLoop = false
                            }
                            is StepAdvanceDecision.WaitThenNextLoop -> {
                                assertEquals("Combo must end back on NV1", 1, activeSlot)
                                now += adv.delayMs
                                inLoop = false
                            }
                            is StepAdvanceDecision.WaitThenNextStep -> Unit
                            else -> throw AssertionError("Unexpected decision: $adv")
                        }
                    }
                }
                else -> throw AssertionError("Unexpected loop start: $loopDec")
            }
        }

        assertTrue(thermalPauseInjected)
        assertEquals(2, session.loopCount)
        assertTrue(stoppedReason!!.contains("hết Nhựa"))
        assertEquals(4, session.burstCheckTotal) // 2 Q checks per loop x 2 loops
        assertEquals(100, session.burstRecognitionRatePercent())

        // Volume Down when IDLE passes through safely without swallowing system volume
        val passRes = keyHandler.onKeyEvent(
            HardwareKeyStopHandler.KEYCODE_VOLUME_DOWN,
            HardwareKeyStopHandler.ACTION_DOWN,
            EmergencyKeyConfig(enabled = true, action = EmergencyKeyAction.PAUSE),
            isBotActive = session.isActive,
            isBotRunning = session.isRunning
        )
        assertEquals(HardwareKeyResult.PassThrough, passRes)

        val report = session.formatDiagnosticReport(now, "Bí cảnh (${plan.displayName})")
        assertTrue(report.contains("Soi Q: 100% (4/4)"))
    }

    @Test
    fun unifiedJsonBackup_roundTripsAllMergedFeaturesAndPreservesLegacyV1Compatibility() {
        val pyroCenter = PixelColorSampler.rgbToHsv(240, 96, 40)
        val hydroCenter = PixelColorSampler.rgbToHsv(50, 165, 245)
        val sampleSlot1 = PixelColorSampler.learnBurstSample(pyroCenter, List(8) { pyroCenter }, 240, 96, 40)
        val sampleSlot3 = PixelColorSampler.learnBurstSample(hydroCenter, List(8) { hydroCenter }, 50, 165, 245)

        val rot1 = CustomRotation(
            id = "c1",
            name = "Mavuika \"Vape\" #1",
            steps = listOf(
                RotationStep(1, RotationActionKind.TAP_E, 500),
                RotationStep(3, RotationActionKind.BURST_Q, 1600),
                RotationStep(2, RotationActionKind.HOLD_E, 1100),
                RotationStep(4, RotationActionKind.DASH, 350),
                RotationStep(1, RotationActionKind.WAIT, 300),
                RotationStep(1, RotationActionKind.ATTACK_N, 5)
            )
        )
        val rot2 = CustomRotationStore.fromPreset(listOf(rot1), ResinTeam.FLINS)

        val fullSnapshot = BotConfigSnapshot(
            selectedTeam = null,
            selectedCustomRotationId = "c1",
            panelAlpha = 84,
            autoStop = AutoStopConfig(maxLoops = 20, maxMinutes = 90),
            buttons = ButtonCoordsStore.presetCoords(ScreenAspectPreset.RATIO_19_5_9),
            dashCoord = 0.905f to 0.852f,
            burstThresholds = BurstThresholds(minColoredSat = 0.31f, minColoredVal = 0.47f),
            humanizedInputEnabled = true,
            thermalBattery = ThermalBatteryConfig(enabled = true, maxTempCelsius = 43.0f, minBatteryPercent = 18),
            resinBudget = ResinBudgetConfig(enabled = true, costMode = ResinCostMode.ORIGINAL_20, availableResin = 180),
            emergencyKey = EmergencyKeyConfig(enabled = true, action = EmergencyKeyAction.PAUSE),
            customRotations = listOf(rot1, rot2),
            learnedQSamples = listOf(sampleSlot1, null, sampleSlot3, null),
            smartSkipLoot = SmartSkipLootConfig(speed = TapSpeed.FAST, maxLoops = 60),
            multiTap = MultiTapConfig(
                pointCount = 3,
                points = listOf(0.81f to 0.89f, 0.52f to 0.71f, 0.49f to 0.85f),
                intervalMs = 250L,
                repeatCount = 50
            )
        )

        val json = BotConfigBackup.exportJson(fullSnapshot)
        val imported = BotConfigBackup.importJson(json)
        assertTrue("Unified JSON must import cleanly: $imported", imported is ConfigImportResult.Success)
        val ok = (imported as ConfigImportResult.Success)
        assertTrue("Clean unified round-trip must have zero warnings: ${ok.warnings}", ok.warnings.isEmpty())

        val snap = ok.snapshot
        assertNull(snap.selectedTeam)
        assertEquals("c1", snap.selectedCustomRotationId)
        assertEquals(0.905f, snap.dashCoord.first, 0.0005f)
        assertEquals(0.852f, snap.dashCoord.second, 0.0005f)
        assertEquals(2, snap.customRotations.size)
        assertEquals(rot1.normalized().name, snap.customRotations[0].name)
        assertEquals(rot1.normalized().steps, snap.customRotations[0].steps)
        assertEquals(rot2.normalized().steps, snap.customRotations[1].steps)

        assertNotNull(snap.learnedQSamples[0])
        assertNull(snap.learnedQSamples[1])
        assertNotNull(snap.learnedQSamples[2])
        assertNull(snap.learnedQSamples[3])
        assertEquals(sampleSlot1.centerHue, snap.learnedQSamples[0]!!.centerHue, 0.001f)
        assertEquals(240, snap.learnedQSamples[0]!!.red)
        assertEquals(sampleSlot3.centerHue, snap.learnedQSamples[2]!!.centerHue, 0.001f)

        assertEquals(TapSpeed.FAST, snap.smartSkipLoot.speed)
        assertEquals(60, snap.smartSkipLoot.safeMaxLoops)
        assertEquals(3, snap.multiTap.safePointCount)
        assertEquals(250L, snap.multiTap.safeIntervalMs)
        assertEquals(50, snap.multiTap.safeRepeatCount)
        assertEquals(0.81f, snap.multiTap.normalizedPoints()[0].first, 0.0005f)
        assertEquals(0.85f, snap.multiTap.normalizedPoints()[2].second, 0.0005f)

        // Also verify array-of-objects step format in customRotations imports cleanly
        val objectStepsJson = """
            {
              "schemaVersion": 1,
              "selectedCustomRotationId": "c9",
              "customRotations": [
                {
                  "id": "c9",
                  "name": "Quick Swap",
                  "steps": [
                    { "slot": 1, "kind": "E", "param": 500 },
                    { "slot": 2, "kind": "BURST_Q", "param": 1700 }
                  ]
                }
              ]
            }
        """.trimIndent()
        val objRes = BotConfigBackup.importJson(objectStepsJson) as ConfigImportResult.Success
        assertEquals("c9", objRes.snapshot.selectedCustomRotationId)
        assertEquals(2, objRes.snapshot.customRotations.single().steps.size)
        assertEquals(RotationActionKind.BURST_Q, objRes.snapshot.customRotations.single().steps[1].kind)
    }

    @Test
    fun portraitAndLandscapeOverlayLayout_andUtilityMacros_neverOverflowOrLoseBounds() {
        val screens = listOf(
            1080 to 2400, // Portrait 20:9
            2400 to 1080, // Landscape 20:9
            1280 to 720,  // Compact Landscape 16:9 HD
            720 to 1280   // Compact Portrait 16:9 HD
        )
        val insets = OverlaySafeInsets(left = 88, top = 64, right = 44, bottom = 48)

        for ((w, h) in screens) {
            val density = if (minOf(w, h) <= 720) 2.0f else 2.75f
            val (pw, ph) = OverlayRuntimePolicy.computePanelSize(w, h, density)
            val sbW = OverlayGeometry.sidebarWidth(pw, density)
            val rightColW = pw - sbW
            assertTrue("Panel ${pw}x${ph} must fit inside ${w}x${h}", pw <= w && ph <= h)
            assertTrue("Right column width ($rightColW) must have comfortable room for controls", rightColW >= (180 * density).toInt())
            assertTrue(OverlayGeometry.miniLogMaxLines(ph, density) in 2..3)
            assertTrue(OverlayGeometry.markerBarWidth(w, density) in 1..w)

            val (cx, cy) = OverlayRuntimePolicy.clampInSafeBounds(w, h, pw, ph, w, h, insets)
            assertTrue(cx >= insets.left)
            assertTrue(cy >= insets.top)
        }
    }
}
