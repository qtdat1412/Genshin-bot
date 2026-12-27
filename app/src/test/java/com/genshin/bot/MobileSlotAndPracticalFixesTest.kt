package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MobileSlotAndPracticalFixesTest {

    @Test
    fun mobilePartySlotMapper_full4x4Matrix_matchesExactGenshinMobileShiftRule() {
        // Ma trận 4x4 đầy đủ cho (activeSlot, targetSlot) trên Genshin Impact Mobile:
        // - target == active -> null
        // - target < active  -> UI số target
        // - target > active  -> UI số (target - 1)
        val expectedUiMatrix = mapOf(
            (1 to 1) to null, (1 to 2) to 1, (1 to 3) to 2, (1 to 4) to 3,
            (2 to 1) to 1, (2 to 2) to null, (2 to 3) to 2, (2 to 4) to 3,
            (3 to 1) to 1, (3 to 2) to 2, (3 to 3) to null, (3 to 4) to 3,
            (4 to 1) to 1, (4 to 2) to 2, (4 to 3) to 3, (4 to 4) to null
        )

        for (active in 1..4) {
            for (target in 1..4) {
                val expectedUi = expectedUiMatrix[active to target]
                val actualUi = MobilePartySlotMapper.uiSlotIndex(active, target)
                assertEquals("active=$active -> target=$target sai chỉ số UI", expectedUi, actualUi)

                val btn = MobilePartySlotMapper.slotButtonFor(active, target)
                if (expectedUi == null) {
                    assertNull(btn)
                } else {
                    assertNotNull(btn)
                    val landedSlot = MobilePartySlotMapper.nextActiveSlot(active, btn!!)
                    assertEquals("Bấm $btn từ ô $active phải ra đúng ô $target", target, landedSlot)
                }
            }
        }

        // Ngoài biên 1..4 phải trả về null an toàn
        assertNull(MobilePartySlotMapper.uiSlotIndex(0, 2))
        assertNull(MobilePartySlotMapper.uiSlotIndex(2, 5))
        assertNull(MobilePartySlotMapper.slotButtonFor(-1, 3))
    }

    @Test
    fun bothPresets_multiLoopWithDefaultAndPermutedSlotMappings_pressExactUiButtons() {
        val defaultUiSequence = listOf(
            BotButton.SLOT_1, // 1 -> 2 (UI_1)
            BotButton.SLOT_2, // 2 -> 3 (UI_2)
            BotButton.SLOT_3, // 3 -> 4 (UI_3)
            BotButton.SLOT_1  // 4 -> 1 (UI_1)
        )

        // 1. Thứ tự mặc định [1, 2, 3, 4]: cả Mavuika lẫn Flins đều bấm đúng UI_1 -> UI_2 -> UI_3 -> UI_1 qua 5 vòng liên tiếp
        for (team in ResinTeam.entries) {
            val plan = ResinDomainConfig.presetPlan(team, TeamSlotMapping.DEFAULT)
            var active = plan.startActiveSlot
            assertEquals(1, active)
            repeat(5) { loop ->
                val switches = mutableListOf<BotButton>()
                for (step in plan.steps) {
                    if (MobilePartySlotMapper.isSwitchButton(step.button)) {
                        switches.add(step.button)
                        active = MobilePartySlotMapper.nextActiveSlot(active, step.button)
                    }
                    assertEquals("${team.name} loop $loop step ${step.name} sai slot", active, step.slot)
                }
                assertEquals("${team.name} loop $loop sai chuỗi UI_1->UI_2->UI_3->UI_1", defaultUiSequence, switches)
                assertEquals("Cuối mỗi vòng phải quay về ô 1", 1, active)
            }
        }

        // 2. Khi người dùng đảo vị trí đội hình trong game (kể cả khi main DPS không nằm ở ô 1)
        val permutedMappings = listOf(
            TeamSlotMapping(listOf(1, 4, 2, 3)),
            TeamSlotMapping(listOf(1, 3, 4, 2)),
            TeamSlotMapping(listOf(2, 4, 1, 3)),
            TeamSlotMapping(listOf(4, 3, 2, 1))
        )
        for (mapping in permutedMappings) {
            for (team in ResinTeam.entries) {
                val session = BotSessionController()
                val engine = ComboExecutionEngine(session)
                val plan = ResinDomainConfig.presetPlan(team, mapping, mavuikaSpinHoldMs = 3200L)
                val token = engine.startPlan(plan, nowMs = 0L, presetTeam = team)

                var active = plan.startActiveSlot
                assertEquals(mapping.slotForRole(0), active)
                var now = 0L

                repeat(3) {
                    val dec = engine.beginLoop(token, now, accessibilityAvailable = true)
                    assertTrue(dec is LoopStartDecision.Proceed)
                    var inLoop = true
                    while (inLoop) {
                        val disp = engine.nextAction(token, now, accessibilityAvailable = true) as StepDispatchDecision.Execute
                        val action = disp.action
                        if (MobilePartySlotMapper.isSwitchButton(action.button)) {
                            active = MobilePartySlotMapper.nextActiveSlot(active, action.button)
                        }
                        assertEquals("${team.name} mapping=${mapping.slots} step=${action.name}", active, action.slot)
                        now += action.delayMs + action.holdMs
                        when (engine.onStepFinished(token, GestureOutcome.COMPLETED, 75L, 75L, action.delayMs, now)) {
                            is StepAdvanceDecision.WaitThenNextLoop -> inLoop = false
                            is StepAdvanceDecision.WaitThenNextStep -> Unit
                            else -> throw AssertionError("Unexpected step advance")
                        }
                    }
                    // Kết thúc mỗi vòng bắt buộc quay lại đúng ô của nhân vật chủ lực (role 0)
                    assertEquals(mapping.slotForRole(0), active)
                }

                // Kiểm tra từng nhân vật đứng đúng ô đã ánh xạ khi tung kỹ năng đặc trưng
                if (team == ResinTeam.MAVUIKA) {
                    assertEquals(mapping.slotForRole(0), engine.steps.first { it.name == "Mavuika E" }.slot)
                    assertEquals(mapping.slotForRole(1), engine.steps.first { it.name == "Xilonen E" }.slot)
                    assertEquals(mapping.slotForRole(2), engine.steps.first { it.name == "Citlali Q" }.slot)
                    assertEquals(mapping.slotForRole(3), engine.steps.first { it.name == "Bennett Q" }.slot)
                    val spin = engine.steps.last()
                    assertEquals(mapping.slotForRole(0), spin.slot)
                    assertEquals(3200L, spin.holdMs)
                } else {
                    assertEquals(mapping.slotForRole(1), engine.steps.first { it.name == "Aino Q" }.slot)
                    assertEquals(mapping.slotForRole(2), engine.steps.first { it.name == "Ineffa E" }.slot)
                    assertEquals(mapping.slotForRole(3), engine.steps.first { it.name == "Sucrose Q" }.slot)
                    assertEquals(mapping.slotForRole(0), engine.steps.first { it.name == "Flins Q1" }.slot)
                }
            }
        }

        // cycleRoleSlot luôn bảo toàn hoán vị 1..4 không bao giờ trùng ô
        var m = TeamSlotMapping.DEFAULT
        repeat(16) { idx ->
            m = m.cycleRoleSlot(idx % 4)
            assertEquals(setOf(1, 2, 3, 4), m.slots.toSet())
        }
    }

    @Test
    fun animationLockGuard_enforcesSwitch420ms_FullBurst2000ms_QuickBurst1000ms_andHoldAttack() {
        val rawUnsafe = listOf(
            ResinAction("Đổi quá nhanh", BotButton.SLOT_1, delayMs = 120L),
            ResinAction("Q ngắn trước khi đổi người", BotButton.BURST_Q, delayMs = 800L, burstWaitMs = 800L, isQuickBurst = true),
            ResinAction("Đổi người ngay sau Q", BotButton.SLOT_2, delayMs = 200L),
            ResinAction("Q nhanh đứng sân", BotButton.BURST_Q, delayMs = 600L, burstWaitMs = 600L, isQuickBurst = true),
            ResinAction("Đánh thường tiếp", BotButton.ATTACK, delayMs = 300L)
        )
        val locked = ResinDomainConfig.enforceAnimationLocks(rawUnsafe)

        assertEquals(420L, locked[0].delayMs)
        // Dù đánh dấu quick burst nhưng bước kế là đổi nhân vật -> vẫn phải khóa đủ 2000ms tránh nuốt nút đổi
        assertEquals(2000L, locked[1].delayMs)
        assertEquals(2000L, locked[1].burstWaitMs)
        assertEquals(420L, locked[2].delayMs)
        // Q nhanh khi đứng sân đánh tiếp -> giữ nhịp 1000ms
        assertEquals(1000L, locked[3].delayMs)
        assertEquals(1000L, locked[3].burstWaitMs)

        // CustomRotation hỗ trợ cả QUICK_BURST_Q và HOLD_ATTACK
        val custom = CustomRotation(
            id = "c5",
            name = "Spin & QuickQ",
            steps = listOf(
                RotationStep(1, RotationActionKind.QUICK_BURST_Q, 1000),
                RotationStep(1, RotationActionKind.HOLD_ATTACK, 2800)
            )
        )
        val encoded = CustomRotationStore.encode(listOf(custom))
        val decoded = CustomRotationStore.decode(encoded).single()
        assertEquals(RotationActionKind.QUICK_BURST_Q, decoded.steps[0].kind)
        assertEquals(RotationActionKind.HOLD_ATTACK, decoded.steps[1].kind)
        assertEquals(2800, decoded.steps[1].param)
        val compiled = RotationCompiler.compile(decoded)
        assertTrue(compiled[0].isQuickBurst)
        assertEquals(ResinActionType.HOLD, compiled[1].type)
        assertEquals(BotButton.ATTACK, compiled[1].button)
        assertEquals(2800L, compiled[1].holdMs)
    }

    @Test
    fun joystickTwoPhasePushPlan_hasZeroHumanizedJitter_120msSwipe_andMicroMovementHold() {
        // Bật HumanizedInput ở mức cực đại để chứng minh Joystick hoàn toàn miễn nhiễm nhiễu
        BotAccessibilityService.humanizedInputConfig = HumanizedInputConfig(
            enabled = true,
            minOffsetPx = 20,
            maxOffsetPx = 24,
            minTimingJitterPct = 0.25f,
            maxTimingJitterPct = 0.25f
        )

        val jx = BotButton.JOYSTICK.defaultX
        val jy = BotButton.JOYSTICK.defaultY
        val (_, apexYPct) = ResinDomainConfig.computeJoystickDragTarget(jx, jy)

        val doorPlan1 = JoystickGesturePlanner.buildPushPlan(
            centerXPct = jx,
            centerYPct = jy,
            apexYPct = apexYPct,
            screenWidth = 2400,
            screenHeight = 1080,
            holdDurationMs = ResinDomainConfig.DOOR_TO_KEY_MS
        )
        val doorPlan2 = JoystickGesturePlanner.buildPushPlan(
            centerXPct = jx,
            centerYPct = jy,
            apexYPct = apexYPct,
            screenWidth = 2400,
            screenHeight = 1080,
            holdDurationMs = ResinDomainConfig.DOOR_TO_KEY_MS
        )

        // Tuyệt đối tất định (0px jitter), kéo thẳng đứng 120ms, thời lượng giữ đúng 4200ms
        assertEquals(120L, doorPlan1.swipeDurationMs)
        assertEquals(4200L, doorPlan1.totalHoldDurationMs)
        assertEquals(doorPlan1.centerX, doorPlan2.centerX, 0f)
        assertEquals(doorPlan1.centerY, doorPlan2.centerY, 0f)
        assertEquals(doorPlan1.centerX, doorPlan1.apexX, 0f)
        assertTrue("Đỉnh Joystick phải nằm cao hơn tâm", doorPlan1.apexY < doorPlan1.centerY - 150f)

        // Mọi chunk giữ đều dao động vi chuyển động 1..2px quanh đỉnh và nối tiếp liên mạch (willContinue = true trừ nhịp cuối)
        assertEquals(4200L, doorPlan1.holdChunks.sumOf { it.durationMs })
        doorPlan1.holdChunks.forEachIndexed { idx, chunk ->
            assertEquals(doorPlan1.apexX, chunk.fromX, 0f)
            assertEquals(doorPlan1.apexX, chunk.toX, 0f)
            val dy = abs(chunk.toY - chunk.fromY)
            assertTrue("Vi chuyển động phải trong khoảng 1..2px, thực tế=$dy", dy in 1.0f..2.0f)
            if (idx < doorPlan1.holdChunks.lastIndex) {
                assertTrue(chunk.willContinue)
                assertEquals(chunk.toY, doorPlan1.holdChunks[idx + 1].fromY, 0.001f)
            } else {
                assertFalse(chunk.willContinue)
            }
        }

        // Kiểm tra lượt Khiêu chiến lại (mặc định 1800ms)
        val retryPlan = JoystickGesturePlanner.buildPushPlan(
            centerXPct = jx,
            centerYPct = jy,
            apexYPct = apexYPct,
            screenWidth = 2400,
            screenHeight = 1080,
            holdDurationMs = ResinDomainConfig.RETRY_TO_KEY_MS
        )
        assertEquals(1800L, retryPlan.holdChunks.sumOf { it.durationMs })

        BotAccessibilityService.humanizedInputConfig = HumanizedInputConfig.DEFAULT
    }

    @Test
    fun condensedResinAutoClaimFlow_andBackwardCompatibleJsonBackup_workEndToEnd() {
        val cfg = DomainFarmConfig(
            doorWalkToKeyMs = 4400L,
            retryWalkToKeyMs = 1900L,
            walkToTreeMs = 3400L,
            claimMode = DomainClaimMode.CONDENSED_40,
            combatRotationsPerRun = 2,
            bypassBurstColorCheck = true,
            mavuikaSpinHoldMs = 3000L,
            mavuikaSlotMapping = TeamSlotMapping(listOf(1, 3, 2, 4)),
            flinsSlotMapping = TeamSlotMapping(listOf(1, 2, 4, 3))
        )

        // Chu trình nhận thưởng Nhựa Cô Đặc chuẩn 4 bước
        val claimSteps = DomainClaimPlanner.buildSteps(cfg, continueNextRun = true)
        assertEquals(4, claimSteps.size)
        assertEquals(3400L, (claimSteps[0] as DomainClaimStep.WalkToTree).holdMs)
        assertEquals(1200L, (claimSteps[1] as DomainClaimStep.TapInteractTree).waitPopupMs)
        assertEquals(DomainExtraButton.CONDENSED_RESIN, (claimSteps[2] as DomainClaimStep.TapResinChoice).extraButton)
        assertTrue(claimSteps[3] is DomainClaimStep.TapContinueChallenge)

        // Chế độ Thủ công không tự sinh bước nhận thưởng
        assertTrue(DomainClaimPlanner.buildSteps(cfg.copy(claimMode = DomainClaimMode.MANUAL), true).isEmpty())

        // Mô phỏng 3 trận xả 120 Nhựa bằng Nhựa Cô Đặc (40/trận), mỗi trận đánh 2 vòng combo:
        // Không được dừng nhầm ở vòng combo thứ 3, chỉ dừng đúng sau lần mở Cây Cổ Thụ thứ 3!
        val session = BotSessionController()
        session.resinBudgetConfig = ResinBudgetConfig(
            enabled = true,
            costMode = ResinCostMode.CONDENSED_40,
            availableResin = 120 // 3 lượt Cô Đặc
        )
        session.start(0L, "Bí cảnh (Mavuika)")
        session.domainClaimCountOverride = 0

        for (clear in 1..3) {
            repeat(cfg.combatRotationsPerRun) {
                session.recordLoop()
                // Giữa trận chưa mở Cây -> chưa trừ lượt Nhựa
                assertNull("Clear $clear đang đánh không được tự dừng sớm", session.checkAutoStop(clear * 30_000L))
            }
            // Sau khi bấm nút Nhựa Cô Đặc tại Cây Cổ Thụ
            session.domainClaimCountOverride = clear
            if (clear < 3) {
                assertNull(session.checkAutoStop(clear * 40_000L))
            } else {
                val stopMsg = session.checkAutoStop(clear * 40_000L)
                assertNotNull("Đủ 3 lần nhận Nhựa Cô Đặc (6 vòng combo) phải tự dừng", stopMsg)
                assertTrue(stopMsg!!.contains("3/3"))
            }
        }
        assertEquals(6, session.loopCount)

        // Kiểm tra Export/Import JSON lưu đủ 3 nút Nhựa/Đánh lại + DomainFarmConfig + tương thích ngược JSON cũ có btn_slot_4
        val customExtras = mapOf(
            DomainExtraButton.CONDENSED_RESIN to (0.391f to 0.715f),
            DomainExtraButton.ORIGINAL_RESIN to (0.612f to 0.718f),
            DomainExtraButton.CONTINUE_CHALLENGE to (0.655f to 0.885f)
        )
        val snap = BotConfigSnapshot(
            selectedTeam = ResinTeam.MAVUIKA,
            extraButtons = customExtras,
            domainFarm = cfg
        )
        val exported = BotConfigBackup.exportJson(snap)
        val imported = BotConfigBackup.importJson(exported) as ConfigImportResult.Success
        assertTrue("Round-trip không được có cảnh báo: ${imported.warnings}", imported.warnings.isEmpty())
        assertEquals(0.391f, imported.snapshot.extraButtons.getValue(DomainExtraButton.CONDENSED_RESIN).first, 0.0005f)
        assertEquals(0.655f, imported.snapshot.extraButtons.getValue(DomainExtraButton.CONTINUE_CHALLENGE).first, 0.0005f)
        assertEquals(DomainClaimMode.CONDENSED_40, imported.snapshot.domainFarm.claimMode)
        assertEquals(4400L, imported.snapshot.domainFarm.doorWalkToKeyMs)
        assertEquals(1900L, imported.snapshot.domainFarm.retryWalkToKeyMs)
        assertEquals(3400L, imported.snapshot.domainFarm.walkToTreeMs)
        assertEquals(listOf(1, 3, 2, 4), imported.snapshot.domainFarm.mavuikaSlotMapping.slots)
        assertEquals(listOf(1, 2, 4, 3), imported.snapshot.domainFarm.flinsSlotMapping.slots)

        // Tương thích ngược JSON cũ có thêm btn_slot_4 và thiếu extraButtons / domainFarm
        val legacyWithSlot4 = """
            {
              "schemaVersion": 1,
              "selectedTeam": "FLINS",
              "buttons": {
                "btn_joystick": { "x": 0.165, "y": 0.755 },
                "btn_attack": { "x": 0.800, "y": 0.770 },
                "btn_skill_e": { "x": 0.725, "y": 0.855 },
                "btn_burst_q": { "x": 0.650, "y": 0.855 },
                "btn_interact": { "x": 0.730, "y": 0.520 },
                "btn_gadget": { "x": 0.330, "y": 0.890 },
                "btn_slot_1": { "x": 0.890, "y": 0.250 },
                "btn_slot_2": { "x": 0.890, "y": 0.350 },
                "btn_slot_3": { "x": 0.890, "y": 0.450 },
                "btn_slot_4": { "x": 0.890, "y": 0.550 }
              }
            }
        """.trimIndent()
        val compat = BotConfigBackup.importJson(legacyWithSlot4) as ConfigImportResult.Success
        assertTrue(compat.warnings.isEmpty())
        assertEquals(9, compat.snapshot.buttons.size)
        assertEquals(DomainClaimMode.MANUAL, compat.snapshot.domainFarm.claimMode)
        assertEquals(
            DomainExtraButton.CONDENSED_RESIN.defaultX,
            compat.snapshot.extraButtons.getValue(DomainExtraButton.CONDENSED_RESIN).first,
            0.0001f
        )
    }
}
