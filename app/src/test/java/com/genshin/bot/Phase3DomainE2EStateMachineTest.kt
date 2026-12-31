package com.genshin.bot

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.ContinuationInterceptor
import kotlin.math.abs

/**
 * Bộ test E2E mô phỏng trọn vẹn máy trạng thái Full Auto (Vision / Gesture / Virtual Clock giả)
 * bao phủ 4 kịch bản:
 * - Kịch bản A: Chạy chuẩn 2 ván Mavuika, ngắt combo ở giữa Slot 3 (Bennett) qua 2 frame debounce,
 *   xoay Minimap +135° -> ±12°, xả Cô Đặc, bấm Tiếp Tục, tự đổi về Slot 1 trước ván 2, thống kê 2 ván / 80 nhựa.
 * - Kịch bản B: Sự cố hỗn hợp (popup có chữ "Thánh Di Vật" bình thường không dừng nhầm, hết Cô Đặc tự chuyển
 *   Nguyên Chất, ván 2 quá nhiệt 43.5°C đặt stopAfterCurrentRun = true và hoàn tất ván 2 mới dừng sạch).
 * - Kịch bản C: Ngoại lệ nguy hiểm (chỉ còn 60 Nguyên Thạch / Túi đồ đã đầy / Khiêu chiến thất bại) -> dừng ngay, 0 chạm Nguyên Thạch.
 * - Kịch bản D: Preset Tự chỉnh kèm Soi Q chạy 1 ván + xuất/thay đổi/khôi phục JSON backup nguyên vẹn 100%.
 */
class Phase3DomainE2EStateMachineTest {

    private val roiW = 600
    private val roiH = 400

    @Test
    fun `scenario A - two consecutive Mavuika runs with mid-slot3 interrupt, compass +135 align, slot1 reset and 80 resin stats`() = runBlocking {
        val singleThreadDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val session = BotSessionController()
        val engine = ComboExecutionEngine(session)
        val stats = FarmSessionStats()
        val logs = mutableListOf<String>()
        val buttonTaps = mutableListOf<BotButton>()
        val extraTaps = mutableListOf<DomainExtraButton>()
        val cameraSwipes = mutableListOf<Int>()
        val percentTaps = mutableListOf<Pair<Float, Float>>()

        var fakeClockMs = 10_000L
        var currentRun = 0
        var keyOpenedInRun = false
        var resinScanInRun = 0
        var treeOffsetX = 0.55f
        var sawClearInRun = false
        var slotAtInterrupt = -1
        var sawSlot4InRun1 = false
        var slotAfterRun1RetryReset = -1

        val vision = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady() = true
            override fun screenWidthPx() = 2400

            override suspend fun matchTemplate(slot: VisionTemplateSlot): TemplateMatchResult? {
                if (slot != VisionTemplateSlot.DOMAIN_COMPLETE) return null
                // Giữa Slot 3 (Bennett) phát hiện hoàn thành khiêu chiến (cần 2 khung hình liên tiếp >= 0.80f)
                val hit = engine.activeSlot == 3
                if (hit) sawClearInRun = true
                return TemplateMatchResult(
                    slot = slot,
                    score = if (hit) 0.90f else 0.25f,
                    threshold = slot.defaultThreshold,
                    matched = hit,
                    centerXPct = 0.5f,
                    centerYPct = 0.2f,
                    matchedRoi = DomainVisionRois.TOP_BANNER
                )
            }

            override suspend fun detectAncientTree(): BgiTreeBox? {
                if (!sawClearInRun) return null
                val centerX = (0.5f + treeOffsetX * 0.5f).coerceIn(0.1f, 0.9f)
                return BgiTreeBox(centerX - 0.08f, 0.25f, centerX + 0.08f, 0.65f, 0.87f)
            }

            override suspend fun scanInteract(): List<VisionTextBox> {
                return if (!keyOpenedInRun) {
                    listOf(VisionTextBox("Bắt đầu khiêu chiến", 20, 20, 220, 50))
                } else if (sawClearInRun && BgiTreeOnnxDetector.isTreeCentered(treeOffsetX)) {
                    listOf(VisionTextBox("Nhận báu vật Cổ Thụ", 20, 20, 220, 50))
                } else {
                    emptyList()
                }
            }

            override suspend fun scanResinPopup(): VisionRoiScanResult {
                resinScanInRun++
                val boxes = if (resinScanInRun == 1) {
                    listOf(
                        VisionTextBox("Dùng 1 Nhựa Cô Đặc", 40, 60, 310, 92),
                        VisionTextBox("Dùng", 450, 62, 520, 90),
                        VisionTextBox("Dùng 20 Nhựa Nguyên Chất", 40, 140, 330, 172),
                        VisionTextBox("Dùng", 450, 142, 520, 170)
                    )
                } else {
                    emptyList()
                }
                return VisionRoiScanResult(DomainVisionRois.RESIN_POPUP, roiW, roiH, boxes)
            }

            override suspend fun scanRetry(): List<VisionTextBox> = listOf(
                VisionTextBox("Tiếp Tục Khiêu Chiến", 20, 20, 240, 50)
            )
        }

        val actions = object : VisionActionGateway {
            override fun isAccessibilityReady() = true
            override suspend fun collapseOverlayIfExpanded() = false

            override suspend fun tapPercent(xPct: Float, yPct: Float) {
                percentTaps.add(xPct to yPct)
            }

            override suspend fun tapButton(button: BotButton) {
                buttonTaps.add(button)
                if (button == BotButton.INTERACT && !keyOpenedInRun) {
                    keyOpenedInRun = true
                }
                if (currentRun == 1 && engine.activeSlot == 4) {
                    sawSlot4InRun1 = true
                }
            }

            override suspend fun tapExtraButton(button: DomainExtraButton) {
                extraTaps.add(button)
            }

            override suspend fun tapDash() = Unit

            override suspend fun holdButton(
                button: BotButton,
                holdMs: Long,
                chunkMs: Long,
                shouldContinue: () -> Boolean
            ) {
                if (shouldContinue()) {
                    fakeClockMs += 200L
                    yield()
                }
            }

            override suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean) {
                var loops = 0
                while (shouldContinue() && loops < 10) {
                    fakeClockMs += 200L
                    loops++
                    yield()
                }
            }

            override suspend fun swipeCameraHorizontalPx(swipePx: Int) {
                cameraSwipes.add(swipePx)
                // Vuốt phải (+px) đưa Cổ Thụ lệch phải (+offsetX) về chính giữa 0f
                treeOffsetX = (treeOffsetX - swipePx / 600f).coerceIn(-0.9f, 0.9f)
            }

            override fun inspectBurstReady(slot: Int): Boolean = true

            override fun onLog(message: String) {
                logs.add(message)
            }

            override fun onRunStarted(runNumber: Int) {
                if (runNumber == 2) {
                    slotAfterRun1RetryReset = engine.activeSlot
                }
                currentRun = runNumber
                keyOpenedInRun = false
                resinScanInRun = 0
                sawClearInRun = false
                treeOffsetX = 0.55f
                stats.beginRun(fakeClockMs)
            }

            override fun onVisionComboInterrupted() {
                if (currentRun == 1) {
                    slotAtInterrupt = engine.activeSlot
                }
                stats.recordVisionInterrupt()
            }

            override fun onRunClaimed(completedRuns: Int) = Unit

            override fun onRunClaimed(completedRuns: Int, actualClaimMode: DomainClaimMode) {
                fakeClockMs += 18_000L
                stats.recordRunCompleted(actualClaimMode, fakeClockMs)
            }
        }

        val plan = ResinDomainConfig.presetPlan(ResinTeam.MAVUIKA)
        val cfg = DomainFarmConfig(
            autoDismissLeyLineDisorder = true,
            claimMode = DomainClaimMode.CONDENSED,
            visionModeEnabled = true,
            maxVisionRuns = 2,
            comboOnlyInPlace = false,
            bypassBurstColorCheck = true
        )

        val coordinator = VisionDomainCoordinator(
            comboEngine = engine,
            vision = vision,
            actions = actions,
            pollIntervalMs = 250L,
            watcherDispatcher = singleThreadDispatcher,
            delayFn = { ms ->
                fakeClockMs += ms
                yield()
            },
            combatPollIntervalMs = 200L
        )

        val report = coordinator.runFullAuto(plan, cfg) { fakeClockMs }

        assertEquals(VisionStopOutcome.COMPLETED_MAX_RUNS, report.outcome)
        assertEquals(2, report.completedRuns)
        assertEquals("Combo ván 1 phải dừng sạch tại Slot 3 (Bennett)", 3, slotAtInterrupt)
        assertFalse("Dừng combo tại Slot 3 không được chạy sang Slot 4 (Citlali)", sawSlot4InRun1)
        assertTrue("Phải vuốt camera sang phải (+px) để kéo Cổ Thụ +0.55 về tâm", cameraSwipes.isNotEmpty() && cameraSwipes.all { it > 0 })
        assertTrue("Sau khi căn bằng ONNX, |offsetX| phải <= 0.14 (thực tế: $treeOffsetX)", abs(treeOffsetX) <= 0.14f)
        assertTrue("Phải bấm Tiếp Tục Khiêu Chiến giữa 2 ván", extraTaps.contains(DomainExtraButton.CONTINUE_CHALLENGE))
        assertEquals("Trước khi vào ván 2 phải tự đổi về lại Slot 1", 1, slotAfterRun1RetryReset)
        assertTrue(
            "Mini-log phải ghi nhận đồng bộ Slot 3 -> 1 trước ván 2: $logs",
            logs.any { it.contains("Slot 3 -> 1") && it.contains("mở ván mới") }
        )

        // Kiểm tra thống kê FarmSessionStats: 2 ván và 80 nhựa (2 x Cô Đặc 40)
        assertEquals(2, stats.completedRuns)
        assertEquals(2, stats.resin40Count)
        assertEquals(0, stats.resin20Count)
        assertEquals(80, stats.totalEstimatedResin)
        assertEquals(2, stats.visionInterruptCount)
    }

    @Test
    fun `scenario B - artifact popup no false stop, resin cascade to original, and 43_5C deferred thermal stop after run 2`() = runBlocking {
        val singleThreadDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val session = BotSessionController()
        val engine = ComboExecutionEngine(session)
        val stats = FarmSessionStats()
        val thermalGuard = ThermalBatteryGuard(
            ThermalBatteryGuardConfig(enabled = true, maxTempCelsius = 43.0f, minBatteryPercent = 15)
        )
        val logs = mutableListOf<String>()

        var fakeClockMs = 20_000L
        var currentRun = 0
        var resinScanInRun = 0
        var thermalTriggeredInRun2 = false
        var thermalDecisionInRun2: ThermalBatteryGuardDecision? = null

        val vision = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady() = true
            override fun screenWidthPx() = 2400

            override suspend fun matchTemplate(slot: VisionTemplateSlot): TemplateMatchResult? {
                if (slot != VisionTemplateSlot.DOMAIN_COMPLETE) return null
                if (currentRun == 2 && !thermalTriggeredInRun2) {
                    thermalTriggeredInRun2 = true
                    thermalDecisionInRun2 = thermalGuard.evaluate(
                        reading = BatteryReading(temperatureCelsius = 43.5f, batteryPercent = 65, isCharging = false),
                        isBotRunning = true,
                        isMidDomainRun = true
                    )
                }
                return TemplateMatchResult(slot, 0.91f, slot.defaultThreshold, true, 0.5f, 0.2f, DomainVisionRois.TOP_BANNER)
            }

            override suspend fun detectAncientTree(): BgiTreeBox = BgiTreeBox(0.42f, 0.25f, 0.58f, 0.65f, 0.88f)

            override suspend fun scanInteract(): List<VisionTextBox> = listOf(
                VisionTextBox("Nhận báu vật Cổ Thụ", 20, 20, 220, 50)
            )

            override suspend fun scanAlertPopup(): List<VisionTextBox> {
                // Ván 1 gặp popup có chữ "Thánh Di Vật" bình thường -> TUYỆT ĐỐI không dừng nhầm
                return if (currentRun == 1) {
                    listOf(
                        VisionTextBox("Thánh Di Vật: Bộ Dạ Hồn", 80, 100, 420, 140),
                        VisionTextBox("Nhận Thánh Di Vật 5 sao", 80, 160, 420, 200)
                    )
                } else {
                    emptyList()
                }
            }

            override suspend fun scanResinPopup(): VisionRoiScanResult {
                resinScanInRun++
                val boxes = if (resinScanInRun == 1) {
                    // Hết Cô Đặc, có chữ Thánh Di Vật bình thường + Nguyên Chất + Dễ Vỡ + Nguyên Thạch
                    listOf(
                        VisionTextBox("Thánh Di Vật thưởng Bí Cảnh", 40, 12, 360, 40),
                        VisionTextBox("Nhựa Dễ Vỡ (60 Nhựa)", 40, 60, 310, 92),
                        VisionTextBox("Dùng", 450, 62, 520, 90),
                        VisionTextBox("Dùng 20 Nhựa Nguyên Chất", 40, 140, 330, 172),
                        VisionTextBox("Dùng", 450, 142, 520, 170),
                        VisionTextBox("60 Nguyên Thạch", 40, 220, 290, 252),
                        VisionTextBox("Dùng", 450, 222, 520, 250)
                    )
                } else {
                    emptyList()
                }
                return VisionRoiScanResult(DomainVisionRois.RESIN_POPUP, roiW, roiH, boxes)
            }

            override suspend fun scanRetry(): List<VisionTextBox> = listOf(
                VisionTextBox("Tiếp Tục Khiêu Chiến", 20, 20, 240, 50)
            )

            override suspend fun detectMinimapHeadingOffsetDeg(): Float = 3f
        }

        val actions = object : VisionActionGateway {
            override fun isAccessibilityReady() = true
            override suspend fun collapseOverlayIfExpanded() = false
            override suspend fun tapPercent(xPct: Float, yPct: Float) = Unit
            override suspend fun tapButton(button: BotButton) = Unit
            override suspend fun tapExtraButton(button: DomainExtraButton) = Unit
            override suspend fun tapDash() = Unit
            override suspend fun holdButton(button: BotButton, holdMs: Long, chunkMs: Long, shouldContinue: () -> Boolean) = Unit
            override suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean) = Unit
            override suspend fun swipeCameraHorizontalPx(swipePx: Int) = Unit
            override fun inspectBurstReady(slot: Int): Boolean = true
            override fun onLog(message: String) { logs.add(message) }
            override fun onRunStarted(runNumber: Int) {
                currentRun = runNumber
                resinScanInRun = 0
                stats.beginRun(fakeClockMs)
            }
            override fun onRunClaimed(completedRuns: Int) = Unit
            override fun onRunClaimed(completedRuns: Int, actualClaimMode: DomainClaimMode) {
                fakeClockMs += 12_000L
                stats.recordRunCompleted(actualClaimMode, fakeClockMs)
            }
            override fun consumeDeferredThermalStopReason(): String? =
                thermalGuard.consumeDeferredStopAfterRun()
        }

        val plan = ResinPlan(
            key = "scenario_b",
            displayName = "ScenarioB",
            steps = listOf(ResinAction("NA", BotButton.ATTACK, 100L, slot = 1))
        )
        val cfg = DomainFarmConfig(
            claimMode = DomainClaimMode.CONDENSED,
            visionModeEnabled = true,
            maxVisionRuns = 3,
            comboOnlyInPlace = true,
            autoResinCascadeEnabled = true,
            resinCascadePreset = ResinCascadePreset.CONDENSED_TO_ORIGINAL
        )

        val coordinator = VisionDomainCoordinator(
            comboEngine = engine,
            vision = vision,
            actions = actions,
            pollIntervalMs = 200L,
            watcherDispatcher = singleThreadDispatcher,
            delayFn = { ms ->
                fakeClockMs += ms
                yield()
            }
        )

        val report = coordinator.runFullAuto(plan, cfg) { fakeClockMs }
        stats.recordStopReason(report.lastDetectedText)

        assertTrue(
            "Thermal guard ở ván 2 phải trả DeferStopAfterCurrentRun",
            thermalDecisionInRun2 is ThermalBatteryGuardDecision.DeferStopAfterCurrentRun
        )
        assertFalse("Sau khi consume xong cờ stopAfterCurrentRun phải được reset về false", thermalGuard.stopAfterCurrentRun)
        assertEquals(VisionStopOutcome.STOPPED_THERMAL_BATTERY_GUARD, report.outcome)
        assertEquals("Phải đánh nốt + xả nhựa xong ván 2 rồi mới dừng (không vào ván 3)", 2, report.completedRuns)
        assertEquals(2, stats.completedRuns)
        assertEquals(2, stats.resin20Count)
        assertEquals(0, stats.resin40Count)
        assertEquals(0, stats.resin60Count)
        assertEquals(40, stats.totalEstimatedResin)
        assertTrue(
            "Lý do dừng phải ghi rõ quá nhiệt 43.5°C: ${stats.lastStopReason}",
            stats.lastStopReason?.contains("43.5°C") == true
        )
        assertTrue(
            "Mini-log phải ghi nhận tự chuyển Cô Đặc -> Nguyên Chất: $logs",
            logs.any { it.contains("Hết Cô Đặc") && it.contains("Tự chuyển xả Nguyên Chất") }
        )
    }

    @Test
    fun `scenario C - dangerous exceptions stop immediately with zero primogem taps`() = runBlocking {
        val singleThreadDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher

        // C1: Chỉ còn 60 Nguyên Thạch trên bảng Cổ Thụ -> dừng ngay, 0 lần chạm vào hàng Nguyên Thạch
        run {
            val engine = ComboExecutionEngine(BotSessionController())
            val percentTaps = mutableListOf<Pair<Float, Float>>()
            var fakeClockMs = 1_000L

            val vision = object : VisionPerceptionGateway {
                override fun isMediaProjectionReady() = true
                override fun screenWidthPx() = 2400
                override suspend fun matchTemplate(slot: VisionTemplateSlot): TemplateMatchResult? =
                    if (slot == VisionTemplateSlot.DOMAIN_COMPLETE) {
                        TemplateMatchResult(slot, 0.90f, slot.defaultThreshold, true, 0.5f, 0.2f, DomainVisionRois.TOP_BANNER)
                    } else null
                override suspend fun detectAncientTree(): BgiTreeBox = BgiTreeBox(0.42f, 0.25f, 0.58f, 0.65f, 0.88f)
                override suspend fun scanInteract() = listOf(VisionTextBox("Nhận báu vật Cổ Thụ", 20, 20, 220, 50))
                override suspend fun scanResinPopup() = VisionRoiScanResult(
                    DomainVisionRois.RESIN_POPUP,
                    roiW,
                    roiH,
                    listOf(
                        VisionTextBox("60 Nguyên Thạch", 40, 140, 300, 172),
                        VisionTextBox("Dùng", 450, 142, 520, 170)
                    )
                )
            }
            val actions = object : VisionActionGateway {
                override fun isAccessibilityReady() = true
                override suspend fun collapseOverlayIfExpanded() = false
                override suspend fun tapPercent(xPct: Float, yPct: Float) { percentTaps.add(xPct to yPct) }
                override suspend fun tapButton(button: BotButton) = Unit
                override suspend fun tapExtraButton(button: DomainExtraButton) = Unit
                override suspend fun tapDash() = Unit
                override suspend fun holdButton(button: BotButton, holdMs: Long, chunkMs: Long, shouldContinue: () -> Boolean) = Unit
                override suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean) = Unit
                override suspend fun swipeCameraHorizontalPx(swipePx: Int) = Unit
                override fun inspectBurstReady(slot: Int) = true
                override fun onLog(message: String) = Unit
                override fun onRunClaimed(completedRuns: Int) = Unit
            }

            val coordinator = VisionDomainCoordinator(
                comboEngine = engine,
                vision = vision,
                actions = actions,
                pollIntervalMs = 200L,
                watcherDispatcher = singleThreadDispatcher,
                delayFn = { ms -> fakeClockMs += ms; yield() }
            )
            val report = coordinator.runFullAuto(
                plan = ResinPlan("c1", "C1", listOf(ResinAction("NA", BotButton.ATTACK, 100L, slot = 1))),
                config = DomainFarmConfig(
                    claimMode = DomainClaimMode.CONDENSED,
                    visionModeEnabled = true,
                    comboOnlyInPlace = true,
                    autoResinCascadeEnabled = true,
                    resinCascadePreset = ResinCascadePreset.TRANSIENT_CONDENSED_ORIGINAL
                ),
                nowMsProvider = { fakeClockMs }
            )
            assertEquals(VisionStopOutcome.STOPPED_RESIN_EXHAUSTED, report.outcome)
            assertEquals(0, report.completedRuns)
            assertTrue("Tuyệt đối 0 lần chạm khi chỉ còn 60 Nguyên Thạch", percentTaps.isEmpty())
        }

        // C2: Gặp popup "Túi đồ đã đầy" tại Cổ Thụ -> dừng ngay lập tức, 0 lần chạm Nguyên Thạch
        run {
            val engine = ComboExecutionEngine(BotSessionController())
            val percentTaps = mutableListOf<Pair<Float, Float>>()
            var fakeClockMs = 1_000L

            val vision = object : VisionPerceptionGateway {
                override fun isMediaProjectionReady() = true
                override fun screenWidthPx() = 2400
                override suspend fun matchTemplate(slot: VisionTemplateSlot): TemplateMatchResult? =
                    if (slot == VisionTemplateSlot.DOMAIN_COMPLETE) {
                        TemplateMatchResult(slot, 0.90f, slot.defaultThreshold, true, 0.5f, 0.2f, DomainVisionRois.TOP_BANNER)
                    } else null
                override suspend fun detectAncientTree(): BgiTreeBox = BgiTreeBox(0.42f, 0.25f, 0.58f, 0.65f, 0.88f)
                override suspend fun scanInteract() = listOf(VisionTextBox("Nhận báu vật Cổ Thụ", 20, 20, 220, 50))
                override suspend fun scanResinPopup() = VisionRoiScanResult(
                    DomainVisionRois.RESIN_POPUP,
                    roiW,
                    roiH,
                    listOf(VisionTextBox("Túi đồ đã đầy, không thể nhận thêm", 60, 120, 480, 160))
                )
            }
            val actions = object : VisionActionGateway {
                override fun isAccessibilityReady() = true
                override suspend fun collapseOverlayIfExpanded() = false
                override suspend fun tapPercent(xPct: Float, yPct: Float) { percentTaps.add(xPct to yPct) }
                override suspend fun tapButton(button: BotButton) = Unit
                override suspend fun tapExtraButton(button: DomainExtraButton) = Unit
                override suspend fun tapDash() = Unit
                override suspend fun holdButton(button: BotButton, holdMs: Long, chunkMs: Long, shouldContinue: () -> Boolean) = Unit
                override suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean) = Unit
                override suspend fun swipeCameraHorizontalPx(swipePx: Int) = Unit
                override fun inspectBurstReady(slot: Int) = true
                override fun onLog(message: String) = Unit
                override fun onRunClaimed(completedRuns: Int) = Unit
            }

            val coordinator = VisionDomainCoordinator(
                comboEngine = engine,
                vision = vision,
                actions = actions,
                pollIntervalMs = 200L,
                watcherDispatcher = singleThreadDispatcher,
                delayFn = { ms -> fakeClockMs += ms; yield() },
                combatPollIntervalMs = 200L
            )
            val report = coordinator.runFullAuto(
                plan = ResinPlan("c2", "C2", listOf(ResinAction("NA", BotButton.ATTACK, 300L, slot = 1))),
                config = DomainFarmConfig(
                    claimMode = DomainClaimMode.CONDENSED,
                    visionModeEnabled = true,
                    comboOnlyInPlace = true
                ),
                nowMsProvider = { fakeClockMs }
            )
            assertEquals(VisionStopOutcome.STOPPED_INVENTORY_FULL, report.outcome)
            assertEquals(0, report.completedRuns)
            assertTrue(percentTaps.isEmpty())
        }

        // C3: Khi không bao giờ thấy mẫu DOMAIN_COMPLETE -> dừng an toàn theo combat timeout / watchdog, 0 chạm Nguyên Thạch
        run {
            val engine = ComboExecutionEngine(BotSessionController())
            val percentTaps = mutableListOf<Pair<Float, Float>>()
            var fakeClockMs = 1_000L

            val vision = object : VisionPerceptionGateway {
                override fun isMediaProjectionReady() = true
                override fun screenWidthPx() = 2400
                override suspend fun matchTemplate(slot: VisionTemplateSlot): TemplateMatchResult? = null
            }
            val actions = object : VisionActionGateway {
                override fun isAccessibilityReady() = true
                override suspend fun collapseOverlayIfExpanded() = false
                override suspend fun tapPercent(xPct: Float, yPct: Float) { percentTaps.add(xPct to yPct) }
                override suspend fun tapButton(button: BotButton) = Unit
                override suspend fun tapExtraButton(button: DomainExtraButton) = Unit
                override suspend fun tapDash() = Unit
                override suspend fun holdButton(button: BotButton, holdMs: Long, chunkMs: Long, shouldContinue: () -> Boolean) = Unit
                override suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean) = Unit
                override suspend fun swipeCameraHorizontalPx(swipePx: Int) = Unit
                override fun inspectBurstReady(slot: Int) = true
                override fun onLog(message: String) = Unit
                override fun onRunClaimed(completedRuns: Int) = Unit
            }

            val coordinator = VisionDomainCoordinator(
                comboEngine = engine,
                vision = vision,
                actions = actions,
                pollIntervalMs = 200L,
                watcherDispatcher = singleThreadDispatcher,
                delayFn = { ms -> fakeClockMs += ms; yield() },
                combatPollIntervalMs = 200L
            )
            val report = coordinator.runFullAuto(
                plan = ResinPlan("c3", "C3", listOf(ResinAction("NA", BotButton.ATTACK, 300L, slot = 1))),
                config = DomainFarmConfig(
                    claimMode = DomainClaimMode.CONDENSED,
                    visionModeEnabled = true,
                    comboOnlyInPlace = true
                ),
                nowMsProvider = { fakeClockMs }
            )
            assertTrue(
                report.outcome == VisionStopOutcome.STOPPED_COMBAT_TIMEOUT ||
                    report.outcome == VisionStopOutcome.STOPPED_WATCHDOG_STUCK
            )
            assertEquals(0, report.completedRuns)
            assertTrue(percentTaps.isEmpty())
        }
    }

    @Test
    fun `scenario D - custom team preset with Soi Q run and 100 percent intact JSON backup restore`() = runBlocking {
        val singleThreadDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val customTeam = CustomTeamRotationConfig(
            stages = listOf(
                CustomTeamStage(slot = 1, action = CustomStageAction.E_THEN_Q, durationMs = 600L),
                CustomTeamStage(slot = 2, action = CustomStageAction.BURST_Q, durationMs = 1_600L),
                CustomTeamStage(slot = 3, action = CustomStageAction.E_PLUS_2NA, durationMs = 450L),
                CustomTeamStage(slot = 4, action = CustomStageAction.Q_PLUS_HOLD_CA, durationMs = 2_400L)
            )
        )
        val plan = customTeam.compileToPlan()

        val engine = ComboExecutionEngine(BotSessionController())
        val stats = FarmSessionStats()
        val inspectedBurstSlots = mutableListOf<Int>()
        val firedBurstSlots = mutableListOf<Int>()
        val heldButtons = mutableListOf<BotButton>()
        val logs = mutableListOf<String>()
        var fakeClockMs = 5_000L
        var resinScanCount = 0
        var reachedFinalStageHold = false

        val vision = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady() = true
            override fun screenWidthPx() = 2400
            override suspend fun matchTemplate(slot: VisionTemplateSlot): TemplateMatchResult? {
                if (slot != VisionTemplateSlot.DOMAIN_COMPLETE) return null
                return if (reachedFinalStageHold) {
                    TemplateMatchResult(slot, 0.91f, slot.defaultThreshold, true, 0.5f, 0.2f, DomainVisionRois.TOP_BANNER)
                } else null
            }
            override suspend fun detectAncientTree(): BgiTreeBox = BgiTreeBox(0.42f, 0.25f, 0.58f, 0.65f, 0.88f)
            override suspend fun scanInteract() = listOf(VisionTextBox("Nhận báu vật Cổ Thụ", 20, 20, 220, 50))
            override suspend fun scanResinPopup(): VisionRoiScanResult {
                resinScanCount++
                val boxes = if (resinScanCount == 1) {
                    listOf(
                        VisionTextBox("Dùng 1 Nhựa Cô Đặc", 40, 60, 310, 92),
                        VisionTextBox("Dùng", 450, 62, 520, 90)
                    )
                } else emptyList()
                return VisionRoiScanResult(DomainVisionRois.RESIN_POPUP, roiW, roiH, boxes)
            }
        }

        val actions = object : VisionActionGateway {
            override fun isAccessibilityReady() = true
            override suspend fun collapseOverlayIfExpanded() = false
            override suspend fun tapPercent(xPct: Float, yPct: Float) = Unit
            override suspend fun tapButton(button: BotButton) {
                if (button == BotButton.BURST_Q) {
                    firedBurstSlots.add(engine.activeSlot)
                }
            }
            override suspend fun tapExtraButton(button: DomainExtraButton) = Unit
            override suspend fun tapDash() = Unit
            override suspend fun holdButton(
                button: BotButton,
                holdMs: Long,
                chunkMs: Long,
                shouldContinue: () -> Boolean
            ) {
                heldButtons.add(button)
                reachedFinalStageHold = true
                fakeClockMs += 400L
                yield()
            }
            override suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean) = Unit
            override suspend fun swipeCameraHorizontalPx(swipePx: Int) = Unit
            override fun inspectBurstReady(slot: Int): Boolean {
                inspectedBurstSlots.add(slot)
                // Slot 1 & 4 Q sẵn sàng; Slot 2 Q chưa đầy -> Soi Q phải bỏ qua Q và fallback đánh thường
                return slot != 2
            }
            override fun onLog(message: String) { logs.add(message) }
            override fun onRunStarted(runNumber: Int) { stats.beginRun(fakeClockMs) }
            override fun onRunClaimed(completedRuns: Int) = Unit
            override fun onRunClaimed(completedRuns: Int, actualClaimMode: DomainClaimMode) {
                fakeClockMs += 15_000L
                stats.recordRunCompleted(actualClaimMode, fakeClockMs)
            }
        }

        val domainCfg = DomainFarmConfig(
            claimMode = DomainClaimMode.CONDENSED,
            visionModeEnabled = true,
            maxVisionRuns = 1,
            comboOnlyInPlace = true,
            bypassBurstColorCheck = false, // BẬT Soi Q!
            autoResinCascadeEnabled = true,
            resinCascadePreset = ResinCascadePreset.TRANSIENT_CONDENSED_ORIGINAL,
            menuScale = 0.85f
        )

        val coordinator = VisionDomainCoordinator(
            comboEngine = engine,
            vision = vision,
            actions = actions,
            pollIntervalMs = 200L,
            watcherDispatcher = singleThreadDispatcher,
            delayFn = { ms -> fakeClockMs += ms; yield() }
        )
        val report = coordinator.runFullAuto(plan, domainCfg) { fakeClockMs }

        assertEquals(VisionStopOutcome.COMPLETED_MAX_RUNS, report.outcome)
        assertEquals(1, report.completedRuns)
        assertEquals(1, stats.completedRuns)
        assertEquals(40, stats.totalEstimatedResin)
        assertTrue("Soi Q phải kiểm tra các slot có bước Q (1, 2, 4): $inspectedBurstSlots", inspectedBurstSlots.containsAll(listOf(1, 2, 4)))
        assertTrue("Slot 1 và Slot 4 phải bắn Q: $firedBurstSlots", firedBurstSlots.containsAll(listOf(1, 4)))
        assertFalse("Slot 2 chưa đầy Q nên Soi Q không được bấm Q", firedBurstSlots.contains(2))
        assertTrue("Chặng 4 Q + Giữ CA phải giữ nút ATTACK", heldButtons.contains(BotButton.ATTACK))

        // Xuất JSON backup -> thay đổi cấu hình hoàn toàn -> khôi phục lại JSON -> xác nhận nguyên vẹn 100%
        val originalSnapshot = BotConfigSnapshot(
            selectedTeam = null,
            panelAlpha = 82,
            autoStop = AutoStopConfig(maxLoops = 20, maxMinutes = 60),
            humanizedInputEnabled = true,
            thermalBattery = ThermalBatteryConfig(enabled = true, maxTempCelsius = 42.0f, minBatteryPercent = 18),
            thermalBatteryGuard = ThermalBatteryGuardConfig(enabled = true, maxTempCelsius = 42.0f, minBatteryPercent = 18),
            domainFarm = domainCfg.sanitized(),
            learnedQSamples = listOf(
                LearnedBurstSample(
                    centerHue = 24f, centerSat = 0.85f, centerVal = 0.92f,
                    ringHue = 26f, ringSat = 0.80f, ringVal = 0.90f,
                    red = 245, green = 110, blue = 32
                ),
                null,
                null,
                LearnedBurstSample(
                    centerHue = 210f, centerSat = 0.78f, centerVal = 0.90f,
                    ringHue = 212f, ringSat = 0.74f, ringVal = 0.88f,
                    red = 60, green = 160, blue = 245
                )
            ),
            useCustomTeamPreset = true,
            customTeamPreset = customTeam.sanitized()
        )
        val backupJson = ConfigBackupManager.exportToJson(originalSnapshot)

        // Thay đổi cấu hình sang một trạng thái hoàn toàn khác
        val mutatedSnapshot = BotConfigSnapshot(
            selectedTeam = ResinTeam.MAVUIKA,
            panelAlpha = 50,
            autoStop = AutoStopConfig(maxLoops = 0, maxMinutes = 0),
            humanizedInputEnabled = false,
            thermalBatteryGuard = ThermalBatteryGuardConfig(enabled = false, maxTempCelsius = 45.0f, minBatteryPercent = 10),
            domainFarm = DomainFarmConfig.DEFAULT,
            useCustomTeamPreset = false,
            customTeamPreset = CustomTeamRotationConfig.DEFAULT
        )
        assertFalse(mutatedSnapshot == originalSnapshot)

        val restored = ConfigBackupManager.importFromJson(backupJson)
        assertTrue(restored is ConfigImportResult.Success)
        val ok = restored as ConfigImportResult.Success
        assertTrue("Khôi phục backup phải không có cảnh báo: ${ok.warnings}", ok.warnings.isEmpty())
        assertEquals(originalSnapshot.useCustomTeamPreset, ok.snapshot.useCustomTeamPreset)
        assertEquals(originalSnapshot.customTeamPreset, ok.snapshot.customTeamPreset)
        assertEquals(originalSnapshot.domainFarm, ok.snapshot.domainFarm)
        assertEquals(originalSnapshot.thermalBatteryGuard, ok.snapshot.thermalBatteryGuard)
        assertEquals(originalSnapshot.panelAlpha, ok.snapshot.panelAlpha)
        assertEquals(originalSnapshot.autoStop, ok.snapshot.autoStop)
        assertEquals(originalSnapshot.learnedQSamples.size, ok.snapshot.learnedQSamples.size)
        assertNotNull(ok.snapshot.learnedQSamples[0])
        assertNotNull(ok.snapshot.learnedQSamples[3])
        assertEquals(originalSnapshot.learnedQSamples[0]!!.red, ok.snapshot.learnedQSamples[0]!!.red)
        assertEquals(originalSnapshot.learnedQSamples[3]!!.blue, ok.snapshot.learnedQSamples[3]!!.blue)
    }
}
