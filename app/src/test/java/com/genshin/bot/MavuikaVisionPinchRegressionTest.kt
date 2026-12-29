package com.genshin.bot

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

class MavuikaVisionPinchRegressionTest {

    @Test
    fun mavuikaMeltCombo_matchesKqmOrder_noHoldBelow1500ms_andTotalCycleAtLeast18000ms() {
        val steps = DomainMacroSteps.buildMavuikaMeltCombo()
        assertEquals(steps, ResinDomainConfig.getCombo(ResinTeam.MAVUIKA))
        val actorPhases = mutableListOf<String>()
        for (s in steps) {
            if (MobilePartySlotMapper.isSwitchButton(s.button)) continue
            val token = "${s.actorName}:${s.shortToken}"
            if (actorPhases.lastOrNull() != token) actorPhases += token
        }
        // Đúng thứ tự chuẩn KQM Mobile: Mavuika E -> Xilonen E+2NA -> Bennett E+Q -> Citlali E+Q -> Mavuika Q+CA
        assertEquals(
            listOf(
                "Mavuika:E",
                "Xilonen:E", "Xilonen:NA",
                "Bennett:E", "Bennett:Q",
                "Citlali:E", "Citlali:Q",
                "Mavuika:Q", "Mavuika:CA"
            ),
            actorPhases
        )
        assertEquals(2, steps.count { it.actorName == "Xilonen" && it.button == BotButton.ATTACK })
        assertEquals(0, steps.count { it.actorName == "Citlali" && it.button == BotButton.ATTACK })

        // Không có bất kỳ HOLD_ATTACK nào bị băm dưới 1500ms ở mọi cấu hình spinHoldMs & micro-stroke
        for (spinConfigMs in listOf(800L, 1600L, 2600L, 3200L, 5200L, 5600L, 9000L)) {
            val combo = ResinDomainConfig.getCombo(ResinTeam.MAVUIKA, mavuikaSpinHoldMs = spinConfigMs)
            val holds = combo.filter { it.type == ResinActionType.HOLD && it.button == BotButton.ATTACK }
            assertTrue(holds.isNotEmpty())
            for (h in holds) {
                assertTrue("HOLD_ATTACK không được < 1500ms (thực tế=${h.holdMs})", h.holdMs >= 1500L)
                val strokes = BotAccessibilityService.buildHoldMicroShiftStrokes(1900f, 820f, h.holdMs)
                assertTrue(strokes.all { it.durationMs >= 1500L })
            }
        }

        val totalCycleMs = steps.sumOf { it.delayMs + it.holdMs }
        assertTrue("Tổng thời lượng 1 vòng phải >= 18000ms (thực tế=$totalCycleMs)", totalCycleMs >= 18_000L)
    }

    @Test
    fun visionTextMatcher_rejectsInBattleKhieuChienTexts_andRequiresTwoConsecutiveConfirmations() {
        val falsePositives = listOf(
            "Muc tieu khieu chien",
            "Mục tiêu khiêu chiến: Đánh bại 0/6 kẻ địch",
            "Thoi gian khieu chien 04:32",
            "Thời gian khiêu chiến còn lại: 272 giây",
            "Khiêu chiến bắt đầu",
            "Khiêu chiến thất bại"
        )
        val debouncer = DomainClearDebouncer(requiredConsecutiveFrames = 2)

        for (fp in falsePositives) {
            assertNull("TOP_BANNER cấm bắt nhầm: $fp", VisionTextMatcher.matchTopBannerClear(fp))
            assertNull("LEFT_OBJECTIVE cấm bắt nhầm: $fp", VisionTextMatcher.matchLeftObjectiveClear(fp))
            assertNull(
                VisionTextMatcher.findDomainClearedText(
                    topBannerBoxes = listOf(VisionTextBox(fp, 50, 20, 450, 70)),
                    leftObjectiveBoxes = listOf(VisionTextBox(fp, 10, 80, 260, 120))
                )
            )
            assertNull(debouncer.onMatchedText(VisionTextMatcher.matchTopBannerClear(fp)))
        }

        // 1 khung hình đọc nhầm thoáng qua rồi mất -> KHÔNG được kích hoạt domainCleared
        assertNull(
            "Khung hình #1 chưa đủ xác nhận",
            debouncer.onFrame(listOf(VisionTextBox("Hoan thanh khieu chien", 100, 40, 600, 90)), emptyList())
        )
        assertEquals(1, debouncer.consecutiveHits)
        assertNull(
            "Khung hình kế tiếp là chữ giữa trận -> reset bộ đếm về 0",
            debouncer.onFrame(listOf(VisionTextBox("Thoi gian khieu chien 04:32", 100, 40, 600, 90)), emptyList())
        )
        assertEquals(0, debouncer.consecutiveHits)

        // 2 khung hình liên tiếp khớp cụm đầy đủ -> kích hoạt chuẩn xác
        assertNull(debouncer.onFrame(listOf(VisionTextBox("Hoan thanh khieu chien", 100, 40, 600, 90)), emptyList()))
        assertEquals(
            "Hoan thanh khieu chien",
            debouncer.onFrame(listOf(VisionTextBox("Hoan thanh khieu chien", 100, 40, 600, 90)), emptyList())
        )

        debouncer.reset()
        assertNull(debouncer.onFrame(listOf(VisionTextBox("Khiêu chiến thành công", 100, 40, 600, 90)), emptyList()))
        assertEquals(
            "Khiêu chiến thành công",
            debouncer.onFrame(listOf(VisionTextBox("Khiêu chiến thành công", 100, 40, 600, 90)), emptyList())
        )

        // Chốt phụ LEFT_OBJECTIVE cũng chỉ khớp 4 cụm rõ ràng sau khi hết quái và cần 2 lần xác nhận liên tiếp
        for (leftPhrase in listOf("Nhận Báu Vật", "Cổ Thụ Hóa Thạch", "Tự động rời khỏi", "Đóng sau 10s")) {
            debouncer.reset()
            assertNull(debouncer.onFrame(emptyList(), listOf(VisionTextBox(leftPhrase, 15, 95, 240, 130))))
            assertEquals(
                leftPhrase,
                debouncer.onFrame(emptyList(), listOf(VisionTextBox(leftPhrase, 15, 95, 240, 130)))
            )
        }
    }

    @Test
    fun activeSlotSync_cancelledAtSlot3Bennett_keepsSlot3AndSwitchesUi1BackToSlot1Mavuika() = runBlocking {
        val session = BotSessionController()
        val engine = ComboExecutionEngine(session)
        val plan = ResinDomainConfig.presetPlan(ResinTeam.MAVUIKA)
        engine.startPlan(plan, nowMs = 0L, presetTeam = ResinTeam.MAVUIKA)
        assertEquals(1, engine.activeSlot)

        val reachedBennettSlot3 = AtomicBoolean(false)
        val bennettOnFieldSignal = CompletableDeferred<Unit>()
        val tappedButtons = Collections.synchronizedList(mutableListOf<BotButton>())
        val logs = Collections.synchronizedList(mutableListOf<String>())

        val fakeVision = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady(): Boolean = true
            override fun screenWidthPx(): Int = 2400
            override suspend fun scanTopBanner(): List<VisionTextBox> {
                // Trước khi sang Bennett: trên màn luôn có "Thời gian khiêu chiến 04:32" (cấm báo nhầm).
                // Ngay khi Bennett (Slot 3) đứng sân: trả về "Hoàn thành khiêu chiến" liên tiếp.
                return if (!reachedBennettSlot3.get()) {
                    listOf(VisionTextBox("Thời gian khiêu chiến 04:32", 160, 40, 620, 85))
                } else {
                    listOf(VisionTextBox("Hoàn thành khiêu chiến", 160, 40, 620, 95))
                }
            }
            override suspend fun scanLeftObjective(): List<VisionTextBox> =
                listOf(VisionTextBox("Mục tiêu khiêu chiến", 12, 90, 220, 125))
            override suspend fun scanInteract(): List<VisionTextBox> = emptyList()
            override suspend fun scanResinPopup(): VisionRoiScanResult? = null
            override suspend fun scanRetry(): List<VisionTextBox> = emptyList()
            override suspend fun detectMinimapHeadingOffsetDeg(): Float = 0f
        }

        val fakeActions = object : VisionActionGateway {
            override fun isAccessibilityReady(): Boolean = true
            override suspend fun collapseOverlayIfExpanded(): Boolean = false
            override suspend fun tapPercent(xPct: Float, yPct: Float) = Unit
            override suspend fun tapButton(button: BotButton) {
                tappedButtons += button
                // Chuỗi đổi người từ Slot 1: SLOT_1 (1->2 Xilonen), rồi SLOT_2 (2->3 Bennett)
                if (button == BotButton.SLOT_2) {
                    reachedBennettSlot3.set(true)
                    bennettOnFieldSignal.complete(Unit)
                }
            }
            override suspend fun tapExtraButton(button: DomainExtraButton) = Unit
            override suspend fun tapDash() = Unit
            override suspend fun holdButton(b: BotButton, h: Long, c: Long, s: () -> Boolean) {
                delay(h)
            }
            override suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean) = Unit
            override suspend fun swipeCameraHorizontalPx(swipePx: Int) = Unit
            override fun inspectBurstReady(slot: Int): Boolean = true
            override fun onLog(message: String) {
                logs += message
            }
            override fun onRunClaimed(completedRuns: Int) = Unit
        }

        val coordinator = VisionDomainCoordinator(engine, fakeVision, fakeActions, pollIntervalMs = 15L)
        val fastTestPlan = plan.copy(
            steps = plan.steps.map { step ->
                when {
                    step.actorName == "Bennett" -> step.copy(delayMs = 1200L, burstWaitMs = 1200L)
                    MobilePartySlotMapper.isSwitchButton(step.button) -> step.copy(delayMs = 15L)
                    else -> step.copy(delayMs = 15L, burstWaitMs = 15L)
                }
            }
        )

        val cleared = coordinator.runCombatWithParallelWatcher(fastTestPlan, DomainFarmConfig.DEFAULT)
        bennettOnFieldSignal.await()

        assertEquals("Hoàn thành khiêu chiến", cleared)
        assertTrue(engine.domainCleared)
        assertEquals("Khi bị ngắt lúc Bennett đứng sân, activeSlot phải giữ đúng 3 (không reset mù về 1)", 3, engine.activeSlot)
        assertTrue(logs.any { it.contains("[Slot 1 -> 2, tap UI_1]") })
        assertTrue(logs.any { it.contains("[Slot 2 -> 3, tap UI_2]") })
        assertTrue(logs.any { it.contains("domainCleared") })

        // Bước chuẩn bị mở ván mới: từ Slot 3 (Bennett) về Slot 1 (Mavuika) phải bấm UI_1 (BotButton.SLOT_1)
        tappedButtons.clear()
        val resetUiBtn = coordinator.prepareNextRunActiveSlot(targetSlot = 1)
        assertEquals(BotButton.SLOT_1, resetUiBtn)
        assertEquals(listOf(BotButton.SLOT_1), tappedButtons.toList())
        assertEquals("Sau bước chuẩn bị ván mới, activeSlot phải về đúng 1 (Mavuika)", 1, engine.activeSlot)
        assertTrue(logs.any { it.contains("[Slot 3 -> 1, tap UI_1]") })
    }

    @Test
    fun flinsCombo_ainoAndSucroseExitDelays_andSoiQRunsStrictlyAfterSkillEAnimationExit() = runBlocking {
        // 1. Preset Flins: Aino E -> Q >= 750ms (780ms, Q lock 950ms); Sucrose E -> Q >= 550ms (550ms, Q lock 950ms)
        val flinsSteps = DomainMacroSteps.buildFlinsCombo()
        assertEquals(flinsSteps, ResinDomainConfig.getCombo(ResinTeam.FLINS))

        val ainoEIndex = flinsSteps.indexOfFirst { it.name == "Aino E" }
        val ainoQIndex = flinsSteps.indexOfFirst { it.name == "Aino Q" }
        val sucroseEIndex = flinsSteps.indexOfFirst { it.name == "Sucrose E" }
        val sucroseQIndex = flinsSteps.indexOfFirst { it.name == "Sucrose Q" }

        assertEquals(ainoEIndex + 1, ainoQIndex)
        assertEquals(sucroseEIndex + 1, sucroseQIndex)
        assertTrue("Aino E -> Q phải >= 750ms", flinsSteps[ainoEIndex].delayMs >= 750L)
        assertEquals(780L, flinsSteps[ainoEIndex].delayMs)
        assertEquals(950L, flinsSteps[ainoQIndex].burstWaitMs)
        assertTrue("Sucrose E -> Q phải >= 550ms", flinsSteps[sucroseEIndex].delayMs >= 550L)
        assertEquals(550L, flinsSteps[sucroseEIndex].delayMs)
        assertEquals(950L, flinsSteps[sucroseQIndex].burstWaitMs)

        // ComboExecutionEngine.minSafeStepDelayMs khóa cứng delay E -> Q chống jitter âm cắt ngắn
        val checkEngine = ComboExecutionEngine(BotSessionController())
        checkEngine.startCombo(ResinTeam.FLINS, nowMs = 0L)
        assertTrue(checkEngine.minSafeStepDelayMs(ainoEIndex) >= 780L)
        assertTrue(checkEngine.minSafeStepDelayMs(sucroseEIndex) >= 550L)

        // 2. Xác minh thứ tự Soi Q: chỉ lấy mẫu màu nút Q SAU KHI đã chờ xong hoàn toàn delay thoát hoạt ảnh của E,
        // và khi Soi Q bỏ qua (ready = false ở Slot 4 Aino) thì ghi rõ "[Soi Q] Bỏ qua Q ở Slot 4" vào Mini-log.
        val engine = ComboExecutionEngine(BotSessionController())
        val testAinoDelayMs = 120L
        val testSucroseDelayMs = 90L
        val plan = ResinPlan(
            key = "flins_soiq_order",
            displayName = "Flins Soi Q",
            startActiveSlot = 1,
            steps = listOf(
                ResinAction("Sang Aino", BotButton.SLOT_3, 80L, slot = 4, actorName = "Aino"),
                ResinAction("Aino E", BotButton.SKILL_E, testAinoDelayMs, slot = 4, actorName = "Aino", shortToken = "E"),
                ResinAction(
                    name = "Aino Q",
                    button = BotButton.BURST_Q,
                    delayMs = 200L,
                    type = ResinActionType.CHECK_BURST_Q,
                    burstWaitMs = 200L,
                    fallbackButton = BotButton.ATTACK,
                    fallbackWaitMs = 120L,
                    slot = 4,
                    actorName = "Aino",
                    shortToken = "Q",
                    isFourStarBurst = true
                ),
                ResinAction("Sang Sucrose", BotButton.SLOT_3, 80L, slot = 3, actorName = "Sucrose"),
                ResinAction("Sucrose E", BotButton.SKILL_E, testSucroseDelayMs, slot = 3, actorName = "Sucrose", shortToken = "E"),
                ResinAction(
                    name = "Sucrose Q",
                    button = BotButton.BURST_Q,
                    delayMs = 200L,
                    type = ResinActionType.CHECK_BURST_Q,
                    burstWaitMs = 200L,
                    fallbackButton = BotButton.ATTACK,
                    fallbackWaitMs = 120L,
                    slot = 3,
                    actorName = "Sucrose",
                    shortToken = "Q",
                    isFourStarBurst = true
                )
            )
        )
        engine.startPlan(plan, nowMs = 0L, presetTeam = ResinTeam.FLINS)

        val events = Collections.synchronizedList(mutableListOf<String>())
        val logs = Collections.synchronizedList(mutableListOf<String>())
        var ainoETapDoneAtNs = 0L
        var ainoInspectAtNs = 0L
        var sucroseETapDoneAtNs = 0L
        var sucroseInspectAtNs = 0L
        val finishedSucroseQ = AtomicBoolean(false)

        val fakeVision = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady(): Boolean = true
            override fun screenWidthPx(): Int = 2400
            override suspend fun scanTopBanner(): List<VisionTextBox> =
                if (finishedSucroseQ.get()) listOf(VisionTextBox("Hoan thanh khieu chien", 100, 30, 500, 80)) else emptyList()
            override suspend fun scanLeftObjective(): List<VisionTextBox> = emptyList()
            override suspend fun scanInteract(): List<VisionTextBox> = emptyList()
            override suspend fun scanResinPopup(): VisionRoiScanResult? = null
            override suspend fun scanRetry(): List<VisionTextBox> = emptyList()
            override suspend fun detectMinimapHeadingOffsetDeg(): Float = 0f
        }

        val fakeActions = object : VisionActionGateway {
            override fun isAccessibilityReady(): Boolean = true
            override suspend fun collapseOverlayIfExpanded(): Boolean = false
            override suspend fun tapPercent(xPct: Float, yPct: Float) = Unit
            override suspend fun tapButton(button: BotButton) {
                val curSlot = engine.activeSlot
                events += "tap:$curSlot:${button.name}"
                if (button == BotButton.SKILL_E && curSlot == 4) {
                    ainoETapDoneAtNs = System.nanoTime()
                } else if (button == BotButton.SKILL_E && curSlot == 3) {
                    sucroseETapDoneAtNs = System.nanoTime()
                } else if (button == BotButton.BURST_Q && curSlot == 3) {
                    finishedSucroseQ.set(true)
                }
            }
            override suspend fun tapExtraButton(button: DomainExtraButton) = Unit
            override suspend fun tapDash() = Unit
            override suspend fun holdButton(b: BotButton, h: Long, c: Long, s: () -> Boolean) = Unit
            override suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean) = Unit
            override suspend fun swipeCameraHorizontalPx(swipePx: Int) = Unit
            override fun inspectBurstReady(slot: Int): Boolean {
                events += "inspect:$slot"
                if (slot == 4) {
                    ainoInspectAtNs = System.nanoTime()
                    return false // Giả lập Aino chưa đủ Nộ -> Soi Q bỏ qua Q
                }
                if (slot == 3) {
                    sucroseInspectAtNs = System.nanoTime()
                    return true // Sucrose đủ Nộ -> bấm Q
                }
                return true
            }
            override fun onLog(message: String) {
                logs += message
            }
            override fun onRunClaimed(completedRuns: Int) = Unit
        }

        val cfg = DomainFarmConfig.DEFAULT.copy(bypassBurstColorCheck = false)
        val coordinator = VisionDomainCoordinator(engine, fakeVision, fakeActions, pollIntervalMs = 15L)
        coordinator.runCombatWithParallelWatcher(plan, cfg)

        val ainoWaitBeforeSoiQMs = (ainoInspectAtNs - ainoETapDoneAtNs) / 1_000_000L
        val sucroseWaitBeforeSoiQMs = (sucroseInspectAtNs - sucroseETapDoneAtNs) / 1_000_000L
        assertTrue(
            "Soi Q của Aino phải chạy SAU KHI chờ đủ delay thoát hoạt ảnh E (${ainoWaitBeforeSoiQMs}ms < ${testAinoDelayMs}ms)",
            ainoWaitBeforeSoiQMs >= testAinoDelayMs - 15L
        )
        assertTrue(
            "Soi Q của Sucrose phải chạy SAU KHI chờ đủ delay thoát hoạt ảnh E (${sucroseWaitBeforeSoiQMs}ms < ${testSucroseDelayMs}ms)",
            sucroseWaitBeforeSoiQMs >= testSucroseDelayMs - 15L
        )

        // Thứ tự sự kiện: tap E -> chờ xong delay -> inspect Q -> Aino bị skip sang ATTACK, Sucrose đủ Nộ bấm BURST_Q
        val ainoTapIdx = events.indexOf("tap:4:SKILL_E")
        val ainoInspectIdx = events.indexOf("inspect:4")
        val ainoFallbackIdx = events.indexOf("tap:4:ATTACK")
        assertTrue(ainoTapIdx in 0 until ainoInspectIdx && ainoInspectIdx < ainoFallbackIdx)
        assertFalse("Aino bị Soi Q bỏ qua không được bấm BURST_Q", events.contains("tap:4:BURST_Q"))
        assertTrue("Sucrose đủ Nộ phải bấm BURST_Q sau inspect", events.indexOf("inspect:3") < events.indexOf("tap:3:BURST_Q"))
        assertTrue(
            "Mini-log phải ghi rõ '[Soi Q] Bỏ qua Q ở Slot 4': logs=$logs",
            logs.any { it.contains("[Soi Q] Bỏ qua Q ở Slot 4") }
        )
    }

    @Test
    fun pinchZoomTwoLayerMath_055To130_and2dFreeDragClampingInLandscape() {
        // 1. Toán học thu phóng 2 ngón hypot(dx, dy) trong dải [0.55f..1.30f]
        val startSpan = OverlayRuntimePolicy.computePinchDistance(200f, 200f, 500f, 600f) // hypot(300, 400) = 500px
        assertEquals(500f, startSpan, 0.001f)

        assertEquals(0.55f, OverlayRuntimePolicy.computePinchScale(1.0f, startSpan, 150f), 0.0001f)
        assertEquals(0.80f, OverlayRuntimePolicy.computePinchScale(1.0f, startSpan, 400f), 0.0001f)
        assertEquals(1.20f, OverlayRuntimePolicy.computePinchScale(1.0f, startSpan, 600f), 0.0001f)
        assertEquals(1.30f, OverlayRuntimePolicy.computePinchScale(1.0f, startSpan, 950f), 0.0001f)

        // 2. Kiến trúc 2 lớp trên màn hình ngang 2400x1080 (density = 3f): outer = base * scale, inner * scale == outer
        val screenW = 2400
        val screenH = 1080
        for (scale in listOf(0.55f, 0.85f, 1.00f, 1.15f, 1.30f)) {
            val spec = OverlayRuntimePolicy.computeTwoLayerPanelLayout(screenW, screenH, 3f, scale)
            assertEquals(scale, spec.scale, 0.0001f)
            assertTrue(spec.outerWidthPx in 1..screenW)
            assertTrue(spec.outerHeightPx in 1..screenH)
            assertEquals(spec.outerWidthPx, (spec.innerWidthPx * spec.scale).roundToInt())
            assertTrue(kotlin.math.abs(spec.outerHeightPx - (spec.innerHeightPx * spec.scale).roundToInt()) <= 2)
        }

        // 3. Kẹp tọa độ kéo thả 2D tự do (x in 0..maxX, y in 0..maxY) chạm đủ 4 góc trên màn hình ngang
        val minSpec = OverlayRuntimePolicy.computeTwoLayerPanelLayout(screenW, screenH, 3f, 0.55f)
        val maxX = screenW - minSpec.outerWidthPx
        val maxY = screenH - minSpec.outerHeightPx
        assertTrue(maxX > 0 && maxY > 0)

        assertEquals(0 to 0, OverlayRuntimePolicy.clampFreeDragPosition(-400, -300, minSpec.outerWidthPx, minSpec.outerHeightPx, screenW, screenH))
        assertEquals(maxX to 0, OverlayRuntimePolicy.clampFreeDragPosition(9000, -200, minSpec.outerWidthPx, minSpec.outerHeightPx, screenW, screenH))
        assertEquals(0 to maxY, OverlayRuntimePolicy.clampFreeDragPosition(-200, 9000, minSpec.outerWidthPx, minSpec.outerHeightPx, screenW, screenH))
        assertEquals(maxX to maxY, OverlayRuntimePolicy.clampFreeDragPosition(9000, 9000, minSpec.outerWidthPx, minSpec.outerHeightPx, screenW, screenH))
        assertEquals(640 to 280, OverlayRuntimePolicy.clampFreeDragPosition(640, 280, minSpec.outerWidthPx, minSpec.outerHeightPx, screenW, screenH))
    }
}
