package com.genshin.bot

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2AfkShieldTest {

    @Test
    fun visionTextMatcher_detectsInventoryFullVariants() {
        val samples = listOf(
            "Túi đồ đã đầy",
            "Thánh Di Vật đã đầy",
            "Đã đạt giới hạn Thánh Di Vật",
            "Không thể nhận thêm vật phẩm",
            "Inventory full - clear space",
            "Artifact inventory is full"
        )
        for (sample in samples) {
            val hit = VisionTextMatcher.matchesInventoryFull(listOf(VisionTextBox(sample, 10, 10, 200, 40)))
            assertNotNull("Expected inventory full match for: $sample", hit)
        }
        val safePopupTexts = listOf(
            "Nhựa Cô Đặc Dùng",
            "Thánh Di Vật",
            "Nhận Thánh Di Vật 5 sao",
            "Bí cảnh Thánh Di Vật"
        )
        for (safeText in safePopupTexts) {
            assertNull(
                "Must NOT false-positive on normal text: $safeText",
                VisionTextMatcher.matchesInventoryFull(listOf(VisionTextBox(safeText, 10, 10, 200, 40)))
            )
        }
    }

    @Test
    fun visionTextMatcher_detectsChallengeFailedAndReconnectingVariants() {
        val failedSamples = listOf("Khiêu chiến thất bại", "Thất bại", "Challenge Failed", "Hồi sinh tại Thất Thiên Thần Tượng")
        for (sample in failedSamples) {
            assertNotNull("Expected failed match for: $sample", VisionTextMatcher.matchesChallengeFailed(listOf(VisionTextBox(sample, 0, 0, 100, 30))))
        }

        val netSamples = listOf("Đang tái kết nối máy chủ...", "Mất kết nối mạng", "Reconnecting to server")
        for (sample in netSamples) {
            assertNotNull("Expected reconnecting match for: $sample", VisionTextMatcher.matchesReconnecting(listOf(VisionTextBox(sample, 0, 0, 100, 30))))
        }
    }

    @Test
    fun thermalBatteryGuard_chargingVsUnpluggedAndDeferredStopAfterRun() {
        val guard = ThermalBatteryGuard() // default: enabled=true, 43C, 15%
        assertEquals(43.0f, guard.config.maxTempCelsius, 0.01f)
        assertEquals(15, guard.config.minBatteryPercent)

        // 1. Low battery (14%) while CHARGING -> MUST NOT trigger
        val chargingLowBat = BatteryReading(temperatureCelsius = 38.0f, batteryPercent = 14, isCharging = true)
        assertEquals(ThermalBatteryGuardDecision.Ok, guard.evaluate(chargingLowBat, isBotRunning = true, isMidDomainRun = true))
        assertFalse(guard.stopAfterCurrentRun)

        // 2. Low battery (14%) while UNPLUGGED mid-run -> defers stop until current run finishes!
        val unpluggedLowBat = BatteryReading(temperatureCelsius = 38.0f, batteryPercent = 14, isCharging = false)
        val dec1 = guard.evaluate(unpluggedLowBat, isBotRunning = true, isMidDomainRun = true)
        assertTrue(dec1 is ThermalBatteryGuardDecision.DeferStopAfterCurrentRun)
        assertTrue(guard.stopAfterCurrentRun)

        // Subsequent reading while already deferred does not spam alerts
        assertEquals(ThermalBatteryGuardDecision.Ok, guard.evaluate(unpluggedLowBat, isBotRunning = true, isMidDomainRun = true))

        // Consuming deferred stop after claiming resin returns exact reason and clears flag
        val stopReason = guard.consumeDeferredStopAfterRun()
        assertNotNull(stopReason)
        assertTrue(stopReason!!.contains("Pin yếu"))
        assertFalse(guard.stopAfterCurrentRun)
        assertNull(guard.consumeDeferredStopAfterRun())

        // 3. Overheat (43.5C) triggers EVEN WHEN CHARGING
        val chargingHot = BatteryReading(temperatureCelsius = 43.5f, batteryPercent = 85, isCharging = true)
        val decHot = guard.evaluate(chargingHot, isBotRunning = true, isMidDomainRun = false)
        assertTrue(decHot is ThermalBatteryGuardDecision.StopNow)
        assertTrue((decHot as ThermalBatteryGuardDecision.StopNow).reason.contains("43.5"))
    }

    @Test
    fun visionCoordinator_stopsImmediatelyOnInventoryFullPopup() = runBlocking {
        val logs = mutableListOf<String>()
        val engine = ComboExecutionEngine(BotSessionController())
        val vision = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady(): Boolean = true
            override fun screenWidthPx(): Int = 2400
            override suspend fun scanTopBanner(): List<VisionTextBox> = listOf(VisionTextBox("Hoàn thành khiêu chiến", 0, 0, 120, 30))
            override suspend fun scanLeftObjective(): List<VisionTextBox> = emptyList()
            override suspend fun scanInteract(): List<VisionTextBox> = listOf(VisionTextBox("Nhận báu vật Cổ Thụ", 0, 0, 120, 30))
            override suspend fun scanResinPopup(): VisionRoiScanResult = VisionRoiScanResult(
                roi = DomainVisionRois.RESIN_POPUP,
                bitmapWidth = 600,
                bitmapHeight = 400,
                boxes = listOf(VisionTextBox("Túi đồ đã đầy Thánh Di Vật", 40, 40, 400, 90))
            )
            override suspend fun scanAlertPopup(): List<VisionTextBox> = emptyList()
            override suspend fun scanRetry(): List<VisionTextBox> = emptyList()
            override suspend fun detectMinimapHeadingOffsetDeg(): Float? = 0f
        }
        val actions = noopActions(logs)
        val coordinator = VisionDomainCoordinator(engine, vision, actions, pollIntervalMs = 5L)
        val plan = ResinDomainConfig.presetPlan(ResinTeam.MAVUIKA)
        val cfg = DomainFarmConfig(comboOnlyInPlace = true, claimMode = DomainClaimMode.CONDENSED, maxVisionRuns = 5)

        val report = coordinator.runFullAuto(plan, cfg)
        assertEquals(VisionStopOutcome.STOPPED_INVENTORY_FULL, report.outcome)
        assertEquals(0, report.completedRuns)
        assertTrue(logs.any { it == "Túi Thánh Di Vật đầy - dừng an toàn" })
    }

    @Test
    fun visionCoordinator_stopsImmediatelyOnChallengeFailedWithoutTappingRevive() = runBlocking {
        val logs = mutableListOf<String>()
        val taps = mutableListOf<String>()
        val engine = ComboExecutionEngine(BotSessionController())
        val vision = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady(): Boolean = true
            override fun screenWidthPx(): Int = 2400
            override suspend fun scanTopBanner(): List<VisionTextBox> = listOf(VisionTextBox("Khiêu chiến thất bại", 0, 0, 120, 30))
            override suspend fun scanLeftObjective(): List<VisionTextBox> = emptyList()
            override suspend fun scanInteract(): List<VisionTextBox> = emptyList()
            override suspend fun scanResinPopup(): VisionRoiScanResult? = null
            override suspend fun scanAlertPopup(): List<VisionTextBox> = listOf(VisionTextBox("Hồi sinh", 0, 0, 80, 30))
            override suspend fun scanRetry(): List<VisionTextBox> = emptyList()
            override suspend fun detectMinimapHeadingOffsetDeg(): Float? = 0f
        }
        val actions = noopActions(logs, taps)
        val coordinator = VisionDomainCoordinator(engine, vision, actions, pollIntervalMs = 5L)
        val plan = ResinDomainConfig.presetPlan(ResinTeam.MAVUIKA)
        val cfg = DomainFarmConfig(comboOnlyInPlace = true, maxVisionRuns = 3)

        val report = coordinator.runFullAuto(plan, cfg)
        assertEquals(VisionStopOutcome.STOPPED_CHALLENGE_FAILED, report.outcome)
        assertEquals(0, report.completedRuns)
        assertTrue(logs.any { it.contains("Khiêu chiến thất bại") })
    }

    @Test
    fun visionCoordinator_waitsForNetworkRecoveryAndStopsAfter25sTimeout() = runBlocking {
        val logs = mutableListOf<String>()
        var fakeNowMs = 1_000L
        val engine = ComboExecutionEngine(BotSessionController())
        val vision = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady(): Boolean = true
            override fun screenWidthPx(): Int = 2400
            override suspend fun scanTopBanner(): List<VisionTextBox> = listOf(VisionTextBox("Đang tái kết nối", 0, 0, 120, 30))
            override suspend fun scanLeftObjective(): List<VisionTextBox> = emptyList()
            override suspend fun scanInteract(): List<VisionTextBox> = emptyList()
            override suspend fun scanResinPopup(): VisionRoiScanResult? = null
            override suspend fun scanAlertPopup(): List<VisionTextBox> {
                fakeNowMs += 10_000L
                return listOf(VisionTextBox("Reconnecting", 0, 0, 120, 30))
            }
            override suspend fun scanRetry(): List<VisionTextBox> = emptyList()
            override suspend fun detectMinimapHeadingOffsetDeg(): Float? = 0f
        }
        val actions = noopActions(logs)
        val coordinator = VisionDomainCoordinator(engine, vision, actions, pollIntervalMs = 5L)
        val plan = ResinDomainConfig.presetPlan(ResinTeam.MAVUIKA)
        val cfg = DomainFarmConfig(comboOnlyInPlace = true, maxVisionRuns = 2)

        val report = coordinator.runFullAuto(plan, cfg) { fakeNowMs }
        assertEquals(VisionStopOutcome.STOPPED_NETWORK_DISCONNECTED, report.outcome)
        assertTrue(logs.any { it.contains("25s") })
    }

    @Test
    fun visionCoordinator_finishesCurrentRunThenStopsOnDeferredThermalGuard() = runBlocking {
        val logs = mutableListOf<String>()
        val guard = ThermalBatteryGuard()
        // Trigger thermal mid-run BEFORE tree claim finishes
        guard.evaluate(BatteryReading(44.0f, 50, isCharging = false), isBotRunning = true, isMidDomainRun = true)
        assertTrue(guard.stopAfterCurrentRun)

        val engine = ComboExecutionEngine(BotSessionController())
        val vision = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady(): Boolean = true
            override fun screenWidthPx(): Int = 2400
            override suspend fun scanTopBanner(): List<VisionTextBox> = listOf(VisionTextBox("Hoàn thành khiêu chiến", 0, 0, 120, 30))
            override suspend fun scanLeftObjective(): List<VisionTextBox> = emptyList()
            override suspend fun scanInteract(): List<VisionTextBox> = listOf(VisionTextBox("Nhận báu vật", 0, 0, 120, 30))
            override suspend fun scanResinPopup(): VisionRoiScanResult = VisionRoiScanResult(
                roi = DomainVisionRois.RESIN_POPUP,
                bitmapWidth = 600,
                bitmapHeight = 400,
                boxes = listOf(
                    VisionTextBox("Nhựa Cô Đặc", 40, 100, 260, 140),
                    VisionTextBox("Dùng", 420, 100, 520, 140)
                )
            )
            override suspend fun scanAlertPopup(): List<VisionTextBox> = emptyList()
            override suspend fun scanRetry(): List<VisionTextBox> = listOf(VisionTextBox("Tiếp tục", 0, 0, 80, 30))
            override suspend fun detectMinimapHeadingOffsetDeg(): Float? = 0f
        }
        var claimedRuns = 0
        val actions = object : VisionActionGateway {
            override fun isAccessibilityReady(): Boolean = true
            override suspend fun collapseOverlayIfExpanded(): Boolean = false
            override suspend fun tapPercent(xPct: Float, yPct: Float) = Unit
            override suspend fun tapButton(button: BotButton) = Unit
            override suspend fun tapExtraButton(button: DomainExtraButton) = Unit
            override suspend fun tapDash() = Unit
            override suspend fun holdButton(button: BotButton, holdMs: Long, chunkMs: Long, shouldContinue: () -> Boolean) = Unit
            override suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean) = Unit
            override suspend fun swipeCameraHorizontalPx(swipePx: Int) = Unit
            override fun inspectBurstReady(slot: Int): Boolean? = true
            override fun onLog(message: String) { logs += message }
            override fun onRunClaimed(completedRuns: Int) { claimedRuns = completedRuns }
            override fun consumeDeferredThermalStopReason(): String? = guard.consumeDeferredStopAfterRun()
        }
        val coordinator = VisionDomainCoordinator(engine, vision, actions, pollIntervalMs = 5L)
        val plan = ResinDomainConfig.presetPlan(ResinTeam.MAVUIKA)
        val cfg = DomainFarmConfig(comboOnlyInPlace = true, claimMode = DomainClaimMode.CONDENSED, maxVisionRuns = 5)

        val report = coordinator.runFullAuto(plan, cfg)
        assertEquals(VisionStopOutcome.STOPPED_THERMAL_BATTERY_GUARD, report.outcome)
        assertEquals("Must finish and claim current run before stopping", 1, report.completedRuns)
        assertEquals(1, claimedRuns)
        assertFalse(guard.stopAfterCurrentRun)
    }

    private fun noopActions(
        logs: MutableList<String>,
        taps: MutableList<String> = mutableListOf()
    ): VisionActionGateway = object : VisionActionGateway {
        override fun isAccessibilityReady(): Boolean = true
        override suspend fun collapseOverlayIfExpanded(): Boolean = false
        override suspend fun tapPercent(xPct: Float, yPct: Float) { taps += "pct($xPct,$yPct)" }
        override suspend fun tapButton(button: BotButton) { taps += button.name }
        override suspend fun tapExtraButton(button: DomainExtraButton) { taps += button.name }
        override suspend fun tapDash() { taps += "DASH" }
        override suspend fun holdButton(button: BotButton, holdMs: Long, chunkMs: Long, shouldContinue: () -> Boolean) = Unit
        override suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean) = Unit
        override suspend fun swipeCameraHorizontalPx(swipePx: Int) = Unit
        override fun inspectBurstReady(slot: Int): Boolean? = true
        override fun onLog(message: String) { logs += message }
        override fun onRunClaimed(completedRuns: Int) = Unit
    }
}
