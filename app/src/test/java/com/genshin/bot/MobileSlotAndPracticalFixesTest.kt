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
    fun leyLineDisorderAutoDismiss_collapsesOverlayWaits300msDoubleTapsAt50x20AndRunsToKey() {
        val defaultCfg = DomainFarmConfig.DEFAULT
        assertTrue("Mặc định phải bật tự đóng bảng Địa Mạch Bất Thường", defaultCfg.autoDismissLeyLineDisorder)
        assertTrue("Mặc định phải bật Chạy từ cửa tới chìa", defaultCfg.runFromGateOnStart)
        assertFalse("Mặc định tắt Chỉ đánh combo tại chỗ", defaultCfg.comboOnlyInPlace)
        assertEquals(1950L, defaultCfg.gateRunDurationMs)
        assertEquals(1500L, defaultCfg.retryRunDurationMs)
        assertEquals(0.50f, ResinDomainConfig.DISMISS_POPUP_X, 0.0001f)
        assertEquals(0.20f, ResinDomainConfig.DISMISS_POPUP_Y, 0.0001f)

        // 1. Khi bấm "Bắt đầu" từ cửa bí cảnh (menu nổi đang mở):
        // Thu gọn menu (300ms) -> chạm 2 lần (50%, 20%) -> chạy thẳng tới chìa 1950ms -> bấm T.Tác & chờ 700ms quái ra
        val firstEntrySteps = DomainEntryPlanner.buildSteps(
            config = defaultCfg,
            isFirstEntryFromDoor = true,
            panelExpanded = true
        )
        assertEquals(5, firstEntrySteps.size)
        val collapse = firstEntrySteps[0] as DomainEntryStep.CollapseOverlay
        assertEquals(300L, collapse.settleAfterMs)

        val tap1 = firstEntrySteps[1] as DomainEntryStep.TapDismissLeyLine
        assertEquals(0.50f, tap1.xPct, 0.0001f)
        assertEquals(0.20f, tap1.yPct, 0.0001f)
        assertEquals(350L, tap1.waitAfterMs)

        val tap2 = firstEntrySteps[2] as DomainEntryStep.TapDismissLeyLine
        assertEquals(0.50f, tap2.xPct, 0.0001f)
        assertEquals(0.20f, tap2.yPct, 0.0001f)
        assertEquals(450L, tap2.waitAfterMs)

        val walkDoor = firstEntrySteps[3] as DomainEntryStep.PushJoystickToKey
        assertEquals(1950L, walkDoor.holdMs)

        val interactKey = firstEntrySteps[4] as DomainEntryStep.TapInteractKey
        assertEquals(700L, interactKey.waitMonstersSpawnMs)

        // 2. Bấm "Bắt đầu" khi tắt "Chạy từ cửa tới chìa" (đứng sẵn điểm hồi sinh):
        // Vẫn chạm 2 lần tắt bảng Địa Mạch -> chạy tới chìa 1500ms -> bấm T.Tác chờ 700ms
        val respawnStartSteps = DomainEntryPlanner.buildSteps(
            config = defaultCfg.copy(runFromGateOnStart = false),
            isFirstEntryFromDoor = false,
            panelExpanded = true,
            isRetryAfterClaim = false
        )
        assertEquals(5, respawnStartSteps.size)
        assertTrue(respawnStartSteps[1] is DomainEntryStep.TapDismissLeyLine)
        assertTrue(respawnStartSteps[2] is DomainEntryStep.TapDismissLeyLine)
        assertEquals(1500L, (respawnStartSteps[3] as DomainEntryStep.PushJoystickToKey).holdMs)
        assertEquals(700L, (respawnStartSteps[4] as DomainEntryStep.TapInteractKey).waitMonstersSpawnMs)

        // 3. Khi người dùng tắt công tắc "Tự đóng bảng Địa Mạch Bất Thường": vẫn luôn chạy tới chìa + bấm T.Tác
        val disabledDismissSteps = DomainEntryPlanner.buildSteps(
            config = defaultCfg.copy(autoDismissLeyLineDisorder = false),
            isFirstEntryFromDoor = true,
            panelExpanded = true
        )
        assertEquals(3, disabledDismissSteps.size)
        assertTrue(disabledDismissSteps[0] is DomainEntryStep.CollapseOverlay)
        assertEquals(1950L, (disabledDismissSteps[1] as DomainEntryStep.PushJoystickToKey).holdMs)
        assertEquals(700L, (disabledDismissSteps[2] as DomainEntryStep.TapInteractKey).waitMonstersSpawnMs)

        // 4. Lượt tự động Khiêu chiến lại sau khi nhận thưởng tại Cây (panel đã thu gọn): chạy thẳng 1500ms + bấm T.Tác 700ms
        val retrySteps = DomainEntryPlanner.buildSteps(
            config = defaultCfg,
            isFirstEntryFromDoor = false,
            panelExpanded = false,
            isRetryAfterClaim = true
        )
        assertEquals(2, retrySteps.size)
        assertEquals(1500L, (retrySteps[0] as DomainEntryStep.PushJoystickToKey).holdMs)
        assertEquals(700L, (retrySteps[1] as DomainEntryStep.TapInteractKey).waitMonstersSpawnMs)

        // 5. Khi bật tùy chọn "Chỉ đánh combo tại chỗ": bỏ qua chạy chìa & T.Tác, chỉ thu gọn panel rồi đánh luôn
        val comboOnlySteps = DomainEntryPlanner.buildSteps(
            config = defaultCfg.copy(comboOnlyInPlace = true),
            panelExpanded = true
        )
        assertEquals(1, comboOnlySteps.size)
        assertTrue(comboOnlySteps[0] is DomainEntryStep.CollapseOverlay)

        // 6. Kiểm tra macro bước chạm tắt bảng Địa Mạch & mở chìa trong GenshinMacros.kt
        val macroTaps = DomainMacroSteps.buildLeyLineDismissSteps()
        assertEquals(2, macroTaps.size)
        assertEquals(0.50f, macroTaps[0].xPct, 0.0001f)
        assertEquals(0.20f, macroTaps[0].yPct, 0.0001f)
        assertEquals(350L, macroTaps[0].delayMs)
        assertEquals(450L, macroTaps[1].delayMs)
        assertEquals(700L, DomainMacroSteps.buildKeyInteractStep().delayMs)
    }

    @Test
    fun joystickTwoPhaseContinueStrokePlan_hasZeroHumanizedJitter_120msSwipe_min20PctRadius_and1pxHold() {
        // Bật HumanizedInput ở mức cực đại để chứng minh cả 2 pha Joystick hoàn toàn miễn nhiễm nhiễu
        BotAccessibilityService.humanizedInputConfig = HumanizedInputConfig(
            enabled = true,
            minOffsetPx = 20,
            maxOffsetPx = 24,
            minTimingJitterPct = 0.25f,
            maxTimingJitterPct = 0.25f
        )

        val jx = BotButton.JOYSTICK.defaultX
        val jy = BotButton.JOYSTICK.defaultY
        assertEquals(0.190f, jx, 0.0001f)
        assertEquals(0.750f, jy, 0.0001f)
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

        // Pha 1 & Pha 2 continueStroke giữ nguyên tuyệt đối trục X (x_start == x_end), chỉ kéo thẳng đứng lên trên
        val strokes = BotAccessibilityService.buildVerticalJoystickStrokes(doorPlan1)
        assertEquals(strokes.phase1StartX, strokes.phase1EndX, 0f)
        assertEquals(strokes.phase1StartX, strokes.phase2StartX, 0f)
        assertEquals(strokes.phase2StartX, strokes.phase2EndX, 0f)
        assertTrue(strokes.phase1EndY < strokes.phase1StartY)

        // Pha 1: StrokeDescription(swipePath, 0, 120L, true), 0px jitter, radius >= 20% chiều cao màn ngang (~200-240px)
        assertEquals(120L, doorPlan1.swipeDurationMs)
        assertTrue(doorPlan1.phase1WillContinue)
        assertEquals(doorPlan1.centerX, doorPlan2.centerX, 0f)
        assertEquals(doorPlan1.centerY, doorPlan2.centerY, 0f)
        assertEquals(doorPlan1.centerX, doorPlan1.apexX, 0f)
        assertTrue(
            "Radius trên màn 2400x1080 phải >= 20% chiều cao (216px) và nằm trong vùng ~200-245px: ${doorPlan1.radiusPx}",
            doorPlan1.radiusPx in 216f..245f
        )
        assertEquals(doorPlan1.centerY - doorPlan1.radiusPx, doorPlan1.apexY, 0.001f)

        // Kể cả khi apexYPct bị truyền quá sát tâm, planner vẫn tự ép radius tối thiểu >= 20% chiều cao màn ngang
        val shortApexPlan = JoystickGesturePlanner.buildPushPlan(
            centerXPct = jx,
            centerYPct = jy,
            apexYPct = jy - 0.05f,
            screenWidth = 2400,
            screenHeight = 1080,
            holdDurationMs = 1600L
        )
        assertTrue(shortApexPlan.radiusPx >= 1080f * 0.20f - 0.01f)

        // Pha 2: continueStroke(holdPath, 0, holdDurationMs, false), giữ tại đỉnh với vi chuyển động đúng 1px
        assertEquals(1950L, doorPlan1.totalHoldDurationMs)
        assertFalse(doorPlan1.phase2WillContinue)
        assertEquals(1.0f, abs(doorPlan1.altApexY - doorPlan1.apexY), 0.001f)

        // Kiểm tra lượt Khiêu chiến lại (mặc định 1500ms) và định dạng tọa độ + kết quả callback mini-log
        val retryPlan = JoystickGesturePlanner.buildPushPlan(
            centerXPct = jx,
            centerYPct = jy,
            apexYPct = apexYPct,
            screenWidth = 2400,
            screenHeight = 1080,
            holdDurationMs = ResinDomainConfig.RETRY_TO_KEY_MS
        )
        assertEquals(1500L, retryPlan.totalHoldDurationMs)
        val coordSummary = retryPlan.formatCoordSummary()
        assertTrue(coordSummary.contains("->"))
        assertEquals("onCompleted", GestureOutcome.COMPLETED.toCallbackLogLabel())
        assertEquals("onCancelled", GestureOutcome.CANCELLED.toCallbackLogLabel())
        assertTrue(GestureOutcome.DISPATCH_FAILED.toCallbackLogLabel().startsWith("onCancelled"))

        // Kiểm tra HOLD_ATTACK 5600ms giữ liền mạch 1 nét với vi dịch chuyển 1.5px (cấm băm < 1500ms gây rớt cảm ứng HyperOS)
        val attackX = BotButton.ATTACK.defaultX * 2400f
        val attackY = BotButton.ATTACK.defaultY * 1080f
        val holdStrokes = BotAccessibilityService.buildHoldMicroShiftStrokes(
            centerX = attackX,
            centerY = attackY,
            totalHoldMs = ResinDomainConfig.DEFAULT_MAVUIKA_SPIN_HOLD_MS
        )
        assertEquals(5600L, holdStrokes.sumOf { it.durationMs })
        assertEquals(1, holdStrokes.size)
        holdStrokes.forEachIndexed { i, s ->
            assertEquals(attackX, s.startX, 0f)
            assertEquals(attackX, s.endX, 0f)
            assertEquals(1.5f, abs(s.endY - s.startY), 0.001f)
            assertTrue("Không được băm nét giữ dưới 1500ms", s.durationMs >= 1500L)
            assertEquals(i < holdStrokes.lastIndex, s.willContinue)
        }

        BotAccessibilityService.humanizedInputConfig = HumanizedInputConfig.DEFAULT
    }

    @Test
    fun mobilePartySlotMapper_full4x4Matrix_andEngineActiveSlotTracking() {
        // Ma trận 4x4 đầy đủ cho (activeSlot, targetSlot) trên Genshin Impact Mobile:
        // - target == active -> null (bỏ qua)
        // - target < active  -> UI[targetSlot]
        // - target > active  -> UI[targetSlot - 1]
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

        // ComboExecutionEngine theo dõi activeSlot (mặc định 1):
        // Nếu 1 bước đổi người bị trượt hết retry (activeSlot chưa đổi), bước đổi tiếp theo tự tính lại nút UI
        // và nếu targetSlot == activeSlot thì tự bỏ qua không bấm nhầm!
        val session = BotSessionController()
        val guard = FrameDropGuard(maxStepRetries = 0, maxConsecutiveFailures = 5)
        val engine = ComboExecutionEngine(session, guard)
        assertEquals(1, engine.activeSlot)

        val recoveryPlan = ResinPlan(
            key = "test:recovery",
            displayName = "Slot Recovery",
            steps = listOf(
                ResinAction("Sang NV2", BotButton.SLOT_1, 420L, slot = 2),
                ResinAction("Sang NV4", BotButton.SLOT_3, 420L, slot = 4),
                ResinAction("Về NV1", BotButton.SLOT_1, 420L, slot = 1)
            ),
            startActiveSlot = 1
        )
        val token = engine.startPlan(recoveryPlan, nowMs = 0L)
        assertEquals(1, engine.activeSlot)
        engine.beginLoop(token, 0L, accessibilityAvailable = true)

        // Bước 0 (1 -> 2) bị CANCELLED và maxStepRetries=0 nên bị bỏ qua -> activeSlot vẫn là 1!
        val d0 = engine.nextAction(token, 0L, accessibilityAvailable = true) as StepDispatchDecision.Execute
        assertEquals(BotButton.SLOT_1, d0.action.button)
        engine.onStepFinished(token, GestureOutcome.CANCELLED, 75L, 40L, 420L, 100L)
        assertEquals("Đổi người thất bại thì activeSlot phải giữ nguyên 1", 1, engine.activeSlot)

        // Bước 1 muốn sang NV4 từ activeSlot=1 -> bấm UI[4-1] = SLOT_3 -> thành công cập nhật activeSlot=4
        val d1 = engine.nextAction(token, 500L, accessibilityAvailable = true) as StepDispatchDecision.Execute
        assertEquals(BotButton.SLOT_3, d1.action.button)
        engine.onStepFinished(token, GestureOutcome.COMPLETED, 75L, 75L, 420L, 920L)
        assertEquals(4, engine.activeSlot)

        // Bước 2 về NV1 từ activeSlot=4 -> bấm UI[1] = SLOT_1 -> cập nhật activeSlot=1
        val d2 = engine.nextAction(token, 1400L, accessibilityAvailable = true) as StepDispatchDecision.Execute
        assertEquals(BotButton.SLOT_1, d2.action.button)
        engine.onStepFinished(token, GestureOutcome.COMPLETED, 75L, 75L, 420L, 1820L)
        assertEquals(1, engine.activeSlot)
    }

    @Test
    fun bothPresets_multiLoopWithDefaultAndPermutedSlotMappings_matchExactSpecs() {
        assertEquals(listOf("Mavuika", "Xilonen", "Bennett", "Citlali"), ResinTeam.MAVUIKA.roleNames)
        assertEquals(listOf("Flins", "Ineffa", "Sucrose", "Aino"), ResinTeam.FLINS.roleNames)

        val mavuikaUiSequence = listOf(
            BotButton.SLOT_1, // 1 -> 2 (UI_1: Xilonen)
            BotButton.SLOT_2, // 2 -> 3 (UI_2: Bennett)
            BotButton.SLOT_3, // 3 -> 4 (UI_3: Citlali)
            BotButton.SLOT_1  // 4 -> 1 (UI_1: Mavuika)
        )
        val flinsUiSequence = listOf(
            BotButton.SLOT_1, // 1 -> 2 (UI_1: Ineffa)
            BotButton.SLOT_3, // 2 -> 4 (UI_3: Aino)
            BotButton.SLOT_3, // 4 -> 3 (UI_3: Sucrose)
            BotButton.SLOT_1  // 3 -> 1 (UI_1: Flins)
        )

        // Kiểm tra cấu trúc chi tiết Preset Mavuika Melt & Preset Flins Lunar-Charged
        val mavSteps = ResinDomainConfig.getCombo(ResinTeam.MAVUIKA)
        assertEquals(
            listOf(
                "Mavuika E",
                "Sang Xilonen", "Xilonen E", "Xilonen N1", "Xilonen N2",
                "Sang Bennett", "Bennett E", "Bennett Q",
                "Sang Citlali", "Citlali E", "Citlali Q",
                "Về Mavuika", "Mavuika Q", "Mavuika Trọng kích 1", "Mavuika Trọng kích 2"
            ),
            mavSteps.map { it.name }
        )
        val mavHolds = mavSteps.filter { it.type == ResinActionType.HOLD }
        assertEquals(5600L, mavHolds.sumOf { it.holdMs })
        assertTrue(mavHolds.all { it.holdMs >= 1500L })
        val mavCycleBaseMs = mavSteps.sumOf { it.delayMs + it.holdMs }
        assertTrue("Tổng chu kỳ Mavuika phải >= 18000ms khớp hồi Nộ 18s: base=$mavCycleBaseMs", mavCycleBaseMs in 18_000L..19_500L)

        val flinsSteps = ResinDomainConfig.getCombo(ResinTeam.FLINS)
        assertEquals(
            listOf(
                "Sang Ineffa", "Ineffa E",
                "Sang Aino", "Aino E", "Aino Q",
                "Sang Sucrose", "Sucrose E", "Sucrose Q",
                "Về Flins", "Flins E1", "Flins N1", "Flins N2", "Flins N3",
                "Flins Q1", "Flins E2", "Flins N4", "Flins N5", "Flins Q2", "Flins N6", "Flins N7"
            ),
            flinsSteps.map { it.name }
        )
        assertEquals(780L, flinsSteps.first { it.name == "Aino E" }.delayMs)
        assertEquals(950L, flinsSteps.first { it.name == "Aino Q" }.burstWaitMs)
        assertEquals(550L, flinsSteps.first { it.name == "Sucrose E" }.delayMs)
        assertEquals(950L, flinsSteps.first { it.name == "Sucrose Q" }.burstWaitMs)
        assertTrue(flinsSteps.first { it.name == "Flins Q1" }.isQuickBurst)
        assertTrue(flinsSteps.first { it.name == "Flins Q2" }.isQuickBurst)
        assertEquals(850L, flinsSteps.first { it.name == "Flins Q1" }.burstWaitMs)
        assertEquals(850L, flinsSteps.first { it.name == "Flins Q2" }.burstWaitMs)

        // 1. Thứ tự mặc định [1, 2, 3, 4] qua 5 vòng liên tiếp không bao giờ bấm nhầm ô 3 nút Mobile
        for (team in ResinTeam.entries) {
            val expectedUiSeq = if (team == ResinTeam.MAVUIKA) mavuikaUiSequence else flinsUiSequence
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
                assertEquals("${team.name} loop $loop sai chuỗi UI 3 ô", expectedUiSeq, switches)
                assertEquals("Cuối mỗi vòng phải quay về ô 1", 1, active)
            }
        }

        // 2. Kiểm tra định dạng mini-log chuẩn `[Slot X->Y | UI_Z] Name: ...`
        val flinsEngine = ComboExecutionEngine(BotSessionController())
        val flinsToken = flinsEngine.startCombo(ResinTeam.FLINS, 0L)
        flinsEngine.beginLoop(flinsToken, 0L, accessibilityAvailable = true)
        val switchLogs = mutableListOf<String>()
        while (true) {
            val dec = flinsEngine.nextAction(flinsToken, 0L, accessibilityAvailable = true)
            if (dec !is StepDispatchDecision.Execute) break
            if (MobilePartySlotMapper.isSwitchButton(dec.action.button)) {
                switchLogs += flinsEngine.formatStepExecutionLog(dec.stepIndex, dec.action)
            }
            val adv = flinsEngine.onStepFinished(flinsToken, GestureOutcome.COMPLETED, 75L, 75L, dec.action.delayMs, 100L)
            if (adv is StepAdvanceDecision.WaitThenNextLoop) break
        }
        assertEquals(
            listOf(
                "[Slot 1->2 | UI_1] Ineffa: E",
                "[Slot 2->4 | UI_3] Aino: E -> Q",
                "[Slot 4->3 | UI_3] Sucrose: E -> Q",
                "[Slot 3->1 | UI_1] Flins: E -> 3NA -> Mini-Q -> E -> 2NA -> Mini-Q -> 2NA"
            ),
            switchLogs
        )
        assertEquals(
            "[Slot 1->4 | UI_3] Aino: E -> Q",
            ComboExecutionEngine.formatSwitchLogLine(
                fromSlot = 1,
                toSlot = 4,
                uiButton = MobilePartySlotMapper.slotButtonFor(1, 4)!!,
                charName = "Aino",
                upcomingActions = flinsSteps.filter { it.actorName == "Aino" && !MobilePartySlotMapper.isSwitchButton(it.button) }
            )
        )

        // 3. Khi người dùng đảo vị trí đội hình trong game (kể cả khi main DPS không nằm ở ô 1)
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

                assertEquals(mapping.slotForRole(0), engine.activeSlot)
                var now = 0L

                repeat(3) {
                    val dec = engine.beginLoop(token, now, accessibilityAvailable = true)
                    assertTrue(dec is LoopStartDecision.Proceed)
                    var inLoop = true
                    while (inLoop) {
                        val disp = engine.nextAction(token, now, accessibilityAvailable = true) as StepDispatchDecision.Execute
                        val action = disp.action
                        now += action.delayMs + action.holdMs
                        when (engine.onStepFinished(token, GestureOutcome.COMPLETED, 75L, 75L, action.delayMs, now)) {
                            is StepAdvanceDecision.WaitThenNextLoop -> inLoop = false
                            is StepAdvanceDecision.WaitThenNextStep -> Unit
                            else -> throw AssertionError("Unexpected step advance")
                        }
                        assertEquals("${team.name} mapping=${mapping.slots} step=${action.name}", engine.activeSlot, action.slot)
                    }
                    // Kết thúc mỗi vòng bắt buộc quay lại đúng ô của nhân vật chủ lực (role 0)
                    assertEquals(mapping.slotForRole(0), engine.activeSlot)
                }

                if (team == ResinTeam.MAVUIKA) {
                    assertEquals(mapping.slotForRole(0), engine.steps.first { it.name == "Mavuika E" }.slot)
                    assertEquals(mapping.slotForRole(1), engine.steps.first { it.name == "Xilonen E" }.slot)
                    assertEquals(mapping.slotForRole(2), engine.steps.first { it.name == "Bennett Q" }.slot)
                    assertEquals(mapping.slotForRole(3), engine.steps.first { it.name == "Citlali Q" }.slot)
                    val spins = engine.steps.filter { it.type == ResinActionType.HOLD }
                    assertTrue(spins.isNotEmpty() && spins.all { it.slot == mapping.slotForRole(0) && it.holdMs >= 1500L })
                    assertEquals(3200L, spins.sumOf { it.holdMs })
                } else {
                    assertEquals(mapping.slotForRole(1), engine.steps.first { it.name == "Ineffa E" }.slot)
                    assertEquals(mapping.slotForRole(2), engine.steps.first { it.name == "Sucrose Q" }.slot)
                    assertEquals(mapping.slotForRole(3), engine.steps.first { it.name == "Aino Q" }.slot)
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
    fun animationLockGuard_enforcesSwitch450ms_FullBurst2100ms_QuickBurst950ms_andHoldAttack() {
        val rawUnsafe = listOf(
            ResinAction("Đổi quá nhanh", BotButton.SLOT_1, delayMs = 120L),
            ResinAction("Q 5 sao trước khi đổi người", BotButton.BURST_Q, delayMs = 800L, burstWaitMs = 800L, isQuickBurst = true),
            ResinAction("Đổi người ngay sau Q", BotButton.SLOT_2, delayMs = 200L),
            ResinAction("Q 4 sao trước khi đổi người", BotButton.BURST_Q, delayMs = 600L, burstWaitMs = 600L, isFourStarBurst = true),
            ResinAction("Đổi người sau Q 4 sao", BotButton.SLOT_3, delayMs = 200L),
            ResinAction("Mini-Q nhanh đứng sân", BotButton.BURST_Q, delayMs = 600L, burstWaitMs = 600L, isQuickBurst = true),
            ResinAction("Đánh thường tiếp", BotButton.ATTACK, delayMs = 300L)
        )
        val locked = ResinDomainConfig.enforceAnimationLocks(rawUnsafe)

        assertEquals(360L, locked[0].delayMs)
        assertEquals(2100L, locked[1].delayMs)
        assertEquals(2100L, locked[1].burstWaitMs)
        assertEquals(360L, locked[2].delayMs)
        assertEquals(900L, locked[3].delayMs)
        assertEquals(900L, locked[3].burstWaitMs)
        assertEquals(360L, locked[4].delayMs)
        assertEquals(850L, locked[5].delayMs)
        assertEquals(850L, locked[5].burstWaitMs)

        // Mặc định bật Bỏ qua soi màu Q khi chưa học mẫu màu Q nào
        assertTrue(DomainFarmConfig.DEFAULT.bypassBurstColorCheck)
        val savedOffCfg = DomainFarmConfig(bypassBurstColorCheck = false)
        assertTrue(savedOffCfg.withDefaultBypassWhenUnlearned(hasAnyLearnedQSample = false).bypassBurstColorCheck)
        assertFalse(savedOffCfg.withDefaultBypassWhenUnlearned(hasAnyLearnedQSample = true).bypassBurstColorCheck)

        val custom = CustomRotation(
            id = "c5",
            name = "Spin & QuickQ",
            steps = listOf(
                RotationStep(1, RotationActionKind.QUICK_BURST_Q, 950),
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
    fun newThreeRowResinCoords_neverTouchRow3Primogems_andReset20x9OverwritesSharedPreferences() {
        // Giao diện nhận thưởng 3 hàng mới:
        // Hàng 1 Nhựa Nguyên Chất (20) = (0.660, 0.450)
        // Hàng 2 Nhựa Cô Đặc (40) = (0.660, 0.585)
        // Hàng 3 60 Nguyên Thạch nằm ở y >= 0.68 -> tuyệt đối không được chạm!
        assertEquals(0.660f, DomainExtraButton.ORIGINAL_RESIN.defaultX, 0.0001f)
        assertEquals(0.450f, DomainExtraButton.ORIGINAL_RESIN.defaultY, 0.0001f)
        assertEquals(0.660f, DomainExtraButton.CONDENSED_RESIN.defaultX, 0.0001f)
        assertEquals(0.585f, DomainExtraButton.CONDENSED_RESIN.defaultY, 0.0001f)
        assertTrue("Nhựa Nguyên Chất phải nằm trên vùng hàng 3 (y < 0.68)", DomainExtraButton.ORIGINAL_RESIN.defaultY < 0.68f)
        assertTrue("Nhựa Cô Đặc phải nằm trên vùng hàng 3 (y < 0.68)", DomainExtraButton.CONDENSED_RESIN.defaultY < 0.68f)
        assertTrue(DomainExtraButton.ORIGINAL_RESIN.defaultY < DomainExtraButton.CONDENSED_RESIN.defaultY)

        // Tiếp Tục Khiêu Chiến (0.595, 0.885) & Nút Q (0.655, 0.865) tách biệt rõ ràng không đè nhau
        assertEquals(0.595f, DomainExtraButton.CONTINUE_CHALLENGE.defaultX, 0.0001f)
        assertEquals(0.885f, DomainExtraButton.CONTINUE_CHALLENGE.defaultY, 0.0001f)
        assertEquals(0.655f, BotButton.BURST_Q.defaultX, 0.0001f)
        assertEquals(0.865f, BotButton.BURST_Q.defaultY, 0.0001f)
        val dxPx = (BotButton.BURST_Q.defaultX - DomainExtraButton.CONTINUE_CHALLENGE.defaultX) * 2400f
        assertTrue("Chấm Q và ĐánhLại phải cách nhau rõ trên màn 2400x1080: dx=$dxPx", dxPx >= 120f)

        // Thời gian chờ nhận thưởng rút gọn mặc định 2200ms và chỉnh được
        assertEquals(2200L, ResinDomainConfig.REWARD_ANIM_WAIT_MS)
        val defaultClaim = DomainClaimPlanner.buildSteps(
            DomainFarmConfig.DEFAULT.copy(claimMode = DomainClaimMode.CONDENSED_40),
            continueNextRun = true
        )
        assertEquals(2200L, (defaultClaim[2] as DomainClaimStep.TapResinChoice).waitRewardAnimMs)
        val customClaim = DomainClaimPlanner.buildSteps(
            DomainFarmConfig.DEFAULT.copy(claimMode = DomainClaimMode.CONDENSED_40, rewardAnimWaitMs = 1800L),
            continueNextRun = true
        )
        assertEquals(1800L, (customClaim[2] as DomainClaimStep.TapResinChoice).waitRewardAnimMs)

        // Nút "Reset tọa độ chuẩn 20:9 mới" ghi đè sạch tọa độ cũ đang lưu trong SharedPreferences
        val backingMap = mutableMapOf<String, Any?>(
            "btn_joystick_x" to 0.165f,
            "btn_joystick_y" to 0.755f,
            "btn_condensed_resin_x" to 0.380f,
            "btn_condensed_resin_y" to 0.720f,
            "btn_original_resin_x" to 0.620f,
            "btn_original_resin_y" to 0.720f,
            "btn_continue_challenge_x" to 0.640f,
            "btn_continue_challenge_y" to 0.880f,
            "btn_burst_q_x" to 0.650f,
            "btn_burst_q_y" to 0.855f
        )
        val fakePrefs = object : android.content.SharedPreferences {
            override fun getAll(): MutableMap<String, *> = backingMap
            override fun getString(k: String?, d: String?): String? = (backingMap[k] as? String) ?: d
            override fun getStringSet(k: String?, d: MutableSet<String>?): MutableSet<String>? = d
            override fun getInt(k: String?, d: Int): Int = (backingMap[k] as? Int) ?: d
            override fun getLong(k: String?, d: Long): Long = (backingMap[k] as? Long) ?: d
            override fun getFloat(k: String?, d: Float): Float = (backingMap[k] as? Float) ?: d
            override fun getBoolean(k: String?, d: Boolean): Boolean = (backingMap[k] as? Boolean) ?: d
            override fun contains(k: String?): Boolean = backingMap.containsKey(k)
            override fun edit(): android.content.SharedPreferences.Editor = object : android.content.SharedPreferences.Editor {
                private var cleared = false
                private val pending = mutableMapOf<String, Any?>()
                override fun putString(k: String?, v: String?) = apply { if (k != null) pending[k] = v }
                override fun putStringSet(k: String?, v: MutableSet<String>?) = apply { if (k != null) pending[k] = v }
                override fun putInt(k: String?, v: Int) = apply { if (k != null) pending[k] = v }
                override fun putLong(k: String?, v: Long) = apply { if (k != null) pending[k] = v }
                override fun putFloat(k: String?, v: Float) = apply { if (k != null) pending[k] = v }
                override fun putBoolean(k: String?, v: Boolean) = apply { if (k != null) pending[k] = v }
                override fun remove(k: String?) = apply { if (k != null) pending.remove(k) }
                override fun clear() = apply { cleared = true; pending.clear() }
                override fun commit(): Boolean { apply(); return true }
                override fun apply() {
                    if (cleared) backingMap.clear()
                    backingMap.putAll(pending)
                }
            }
            override fun registerOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
            override fun unregisterOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        }

        ButtonCoordsStore.writeStandard20x9To(fakePrefs.edit())
        val afterButtons = ButtonCoordsStore.readAllFrom(fakePrefs)
        val afterExtras = ButtonCoordsStore.readAllExtrasFrom(fakePrefs)
        assertEquals(0.190f to 0.750f, afterButtons.getValue(BotButton.JOYSTICK))
        assertEquals(0.655f to 0.865f, afterButtons.getValue(BotButton.BURST_Q))
        assertEquals(0.660f to 0.450f, afterExtras.getValue(DomainExtraButton.ORIGINAL_RESIN))
        assertEquals(0.660f to 0.585f, afterExtras.getValue(DomainExtraButton.CONDENSED_RESIN))
        assertEquals(0.595f to 0.885f, afterExtras.getValue(DomainExtraButton.CONTINUE_CHALLENGE))
        assertTrue(afterExtras.getValue(DomainExtraButton.CONDENSED_RESIN).second < 0.68f)
        assertTrue(afterExtras.getValue(DomainExtraButton.ORIGINAL_RESIN).second < 0.68f)
    }

    @Test
    fun condensedAndOriginalResinAutoClaimFlow_andBackwardCompatibleJsonBackup_workEndToEnd() {
        val cfg = DomainFarmConfig(
            autoDismissLeyLineDisorder = false,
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

        // Chu trình nhận thưởng Nhựa Cô Đặc (40) chuẩn 4 bước
        val claimSteps = DomainClaimPlanner.buildSteps(cfg, continueNextRun = true)
        assertEquals(4, claimSteps.size)
        assertEquals(3400L, (claimSteps[0] as DomainClaimStep.WalkToTree).holdMs)
        assertEquals(1200L, (claimSteps[1] as DomainClaimStep.TapInteractTree).waitPopupMs)
        assertEquals(DomainExtraButton.CONDENSED_RESIN, (claimSteps[2] as DomainClaimStep.TapResinChoice).extraButton)
        assertTrue(claimSteps[3] is DomainClaimStep.TapContinueChallenge)

        // Chu trình nhận thưởng Nhựa Nguyên Chất (20)
        val origSteps = DomainClaimPlanner.buildSteps(cfg.copy(claimMode = DomainClaimMode.ORIGINAL_20), continueNextRun = true)
        assertEquals(DomainExtraButton.ORIGINAL_RESIN, (origSteps[2] as DomainClaimStep.TapResinChoice).extraButton)

        // Chế độ Thủ công không tự sinh bước nhận thưởng
        assertTrue(DomainClaimPlanner.buildSteps(cfg.copy(claimMode = DomainClaimMode.MANUAL), true).isEmpty())

        // Mô phỏng 3 trận xả 120 Nhựa bằng Nhựa Cô Đặc (40/trận), mỗi trận đánh 2 vòng combo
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
                assertNull("Clear $clear đang đánh không được tự dừng sớm", session.checkAutoStop(clear * 30_000L))
            }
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

        // Kiểm tra Export/Import JSON lưu đủ autoDismissLeyLineDisorder + 3 nút Nhựa/Đánh lại + DomainFarmConfig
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
        assertFalse(imported.snapshot.domainFarm.autoDismissLeyLineDisorder)
        assertEquals(0.391f, imported.snapshot.extraButtons.getValue(DomainExtraButton.CONDENSED_RESIN).first, 0.0005f)
        assertEquals(0.612f, imported.snapshot.extraButtons.getValue(DomainExtraButton.ORIGINAL_RESIN).first, 0.0005f)
        assertEquals(0.655f, imported.snapshot.extraButtons.getValue(DomainExtraButton.CONTINUE_CHALLENGE).first, 0.0005f)
        assertEquals(DomainClaimMode.CONDENSED_40, imported.snapshot.domainFarm.claimMode)
        assertEquals(4400L, imported.snapshot.domainFarm.doorWalkToKeyMs)
        assertEquals(1900L, imported.snapshot.domainFarm.retryWalkToKeyMs)
        assertEquals(3400L, imported.snapshot.domainFarm.walkToTreeMs)
        assertEquals(listOf(1, 3, 2, 4), imported.snapshot.domainFarm.mavuikaSlotMapping.slots)
        assertEquals(listOf(1, 2, 4, 3), imported.snapshot.domainFarm.flinsSlotMapping.slots)

        // Tương thích ngược JSON cũ có btn_slot_4 và thiếu autoDismissLeyLineDisorder / extraButtons / domainFarm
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
        assertTrue(compat.snapshot.domainFarm.autoDismissLeyLineDisorder)
        assertEquals(DomainClaimMode.MANUAL, compat.snapshot.domainFarm.claimMode)
        assertEquals(
            DomainExtraButton.CONDENSED_RESIN.defaultX,
            compat.snapshot.extraButtons.getValue(DomainExtraButton.CONDENSED_RESIN).first,
            0.0001f
        )
    }
}
