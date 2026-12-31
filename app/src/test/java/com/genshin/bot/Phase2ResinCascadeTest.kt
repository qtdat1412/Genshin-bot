package com.genshin.bot

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2ResinCascadeTest {

    private val roiW = 600
    private val roiH = 400

    @Test
    fun `cascade disabled by default and inactive when vision off or manual`() {
        val def = DomainFarmConfig.DEFAULT
        assertFalse(def.autoResinCascadeEnabled)
        assertEquals(ResinCascadePreset.CONDENSED_TO_ORIGINAL, def.resinCascadePreset)

        val offCfg = DomainFarmConfig(
            claimMode = DomainClaimMode.CONDENSED,
            visionModeEnabled = true,
            autoResinCascadeEnabled = false
        )
        assertEquals(listOf(DomainClaimMode.CONDENSED), offCfg.resolveClaimCandidates())

        val visionOffCfg = DomainFarmConfig(
            claimMode = DomainClaimMode.CONDENSED,
            visionModeEnabled = false,
            autoResinCascadeEnabled = true,
            resinCascadePreset = ResinCascadePreset.TRANSIENT_CONDENSED_ORIGINAL
        )
        assertEquals(listOf(DomainClaimMode.CONDENSED), visionOffCfg.resolveClaimCandidates())

        val manualCfg = DomainFarmConfig(
            claimMode = DomainClaimMode.MANUAL,
            visionModeEnabled = true,
            autoResinCascadeEnabled = true
        )
        assertTrue(manualCfg.resolveClaimCandidates().isEmpty())
    }

    @Test
    fun `cascade presets follow safe chain and never touch fragile resin unless chosen as primary`() {
        val onlyFragileAndPrimo = listOf(
            VisionTextBox("Nhựa Dễ Vỡ (Hồi 60 Nhựa)", 40, 80, 340, 112),
            VisionTextBox("Dùng", 450, 82, 520, 110),
            VisionTextBox("Dùng 60 Nguyên Thạch đổi 60 Nhựa Nguyên Chất", 40, 160, 410, 192),
            VisionTextBox("Dùng", 450, 162, 520, 190)
        )

        // Chọn Cô Đặc + bật tự chuyển cả 2 mẫu: KHÔNG BAO GIỜ chạm Dễ Vỡ hay Nguyên Thạch
        for (preset in ResinCascadePreset.entries) {
            val hit = VisionTextMatcher.selectSafeResinCascadeUsePoint(
                primaryMode = DomainClaimMode.CONDENSED,
                cascadeEnabled = true,
                cascadePreset = preset,
                boxes = onlyFragileAndPrimo,
                roiWidthPx = roiW,
                roiHeightPx = roiH
            )
            assertNull("Preset ${preset.code} tuyệt đối không được chạm Dễ Vỡ / Nguyên Thạch", hit)
        }

        // Chỉ khi chính người dùng chọn Dễ Vỡ làm loại chính thì mới được dùng hàng Dễ Vỡ
        val explicitFragile = VisionTextMatcher.selectSafeResinCascadeUsePoint(
            primaryMode = DomainClaimMode.FRAGILE,
            cascadeEnabled = true,
            cascadePreset = ResinCascadePreset.CONDENSED_TO_ORIGINAL,
            boxes = onlyFragileAndPrimo,
            roiWidthPx = roiW,
            roiHeightPx = roiH
        )
        assertNotNull(explicitFragile)
        assertEquals(DomainClaimMode.FRAGILE, explicitFragile!!.usedMode)
        assertNull(explicitFragile.cascadedFrom)
    }

    @Test
    fun `cascade switches transient to condensed to original in priority order`() {
        val condensedAndOriginal = listOf(
            VisionTextBox("Nhựa Dễ Vỡ (60 Nhựa)", 40, 40, 300, 72),
            VisionTextBox("Dùng", 450, 42, 520, 70),
            VisionTextBox("Dùng 1 Nhựa Cô Đặc", 40, 110, 300, 142),
            VisionTextBox("Dùng", 450, 112, 520, 140),
            VisionTextBox("Dùng 20 Nhựa Nguyên Chất", 40, 180, 300, 212),
            VisionTextBox("Dùng", 450, 182, 520, 210)
        )

        val step1 = VisionTextMatcher.selectSafeResinCascadeUsePoint(
            primaryMode = DomainClaimMode.TRANSIENT,
            cascadeEnabled = true,
            cascadePreset = ResinCascadePreset.TRANSIENT_CONDENSED_ORIGINAL,
            boxes = condensedAndOriginal,
            roiWidthPx = roiW,
            roiHeightPx = roiH
        )
        assertNotNull(step1)
        assertEquals(DomainClaimMode.CONDENSED, step1!!.usedMode)
        assertEquals(DomainClaimMode.TRANSIENT, step1.cascadedFrom)

        val onlyOriginalAndPrimo = listOf(
            VisionTextBox("Nhựa Dễ Vỡ (60 Nhựa)", 40, 40, 300, 72),
            VisionTextBox("Dùng", 450, 42, 520, 70),
            VisionTextBox("Dùng 20 Nhựa Nguyên Chất", 40, 110, 300, 142),
            VisionTextBox("Dùng", 450, 112, 520, 140),
            VisionTextBox("Use 60 Primogems for Original Resin", 40, 180, 400, 212),
            VisionTextBox("Use", 450, 182, 520, 210)
        )
        val step2 = VisionTextMatcher.selectSafeResinCascadeUsePoint(
            primaryMode = DomainClaimMode.TRANSIENT,
            cascadeEnabled = true,
            cascadePreset = ResinCascadePreset.TRANSIENT_CONDENSED_ORIGINAL,
            boxes = onlyOriginalAndPrimo,
            roiWidthPx = roiW,
            roiHeightPx = roiH
        )
        assertNotNull(step2)
        assertEquals(DomainClaimMode.ORIGINAL, step2!!.usedMode)
        assertEquals(DomainClaimMode.TRANSIENT, step2.cascadedFrom)
    }

    @Test
    fun `primogem only popup is strictly blocked for all modes and cascade presets`() {
        val primoOnly = listOf(
            VisionTextBox("60 Nguyên Thạch", 40, 100, 300, 132),
            VisionTextBox("Dùng", 450, 102, 520, 130),
            VisionTextBox("60 Primogems", 40, 180, 300, 212),
            VisionTextBox("Use", 450, 182, 520, 210)
        )
        for (mode in DomainClaimMode.entries) {
            for (preset in ResinCascadePreset.entries) {
                assertNull(
                    VisionTextMatcher.selectSafeResinCascadeUsePoint(
                        primaryMode = mode,
                        cascadeEnabled = true,
                        cascadePreset = preset,
                        boxes = primoOnly,
                        roiWidthPx = roiW,
                        roiHeightPx = roiH
                    )
                )
            }
        }
    }

    @Test
    fun `coordinator logs cascade switch and records exact resin into FarmSessionStats`() = runBlocking {
        val session = BotSessionController()
        val engine = ComboExecutionEngine(session)
        val stats = FarmSessionStats()
        val logs = mutableListOf<String>()
        var currentRun = 0
        var resinScanInRun = 0
        var fakeClockMs = 1_000L

        val vision = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady() = true
            override fun screenWidthPx() = 2400
            override suspend fun matchTemplate(slot: VisionTemplateSlot): TemplateMatchResult? =
                if (slot == VisionTemplateSlot.DOMAIN_COMPLETE) {
                    TemplateMatchResult(slot, 0.90f, slot.defaultThreshold, true, 0.5f, 0.2f, DomainVisionRois.TOP_BANNER)
                } else null
            override suspend fun detectAncientTree(): BgiTreeBox = BgiTreeBox(0.42f, 0.25f, 0.58f, 0.65f, 0.85f)
            override suspend fun scanInteract(): List<VisionTextBox> = listOf(
                VisionTextBox("Nhận báu vật Cổ Thụ", 20, 20, 220, 50)
            )
            override suspend fun scanAlertPopup(): List<VisionTextBox> = emptyList()
            override suspend fun scanResinPopup(): VisionRoiScanResult {
                resinScanInRun++
                // Lượt 1 lần quét 1: còn Cô Đặc; lần quét 2: không có popup xác nhận phụ
                // Lượt 2 lần quét 1: hết Cô Đặc, chỉ còn Nguyên Chất + Dễ Vỡ + Nguyên Thạch; lần quét 2: trống
                val boxes = when {
                    currentRun == 1 && resinScanInRun == 1 -> listOf(
                        VisionTextBox("Dùng 1 Nhựa Cô Đặc", 40, 60, 310, 92),
                        VisionTextBox("Dùng", 450, 62, 520, 90)
                    )
                    currentRun == 2 && resinScanInRun == 1 -> listOf(
                        VisionTextBox("Nhựa Dễ Vỡ (60 Nhựa)", 40, 40, 310, 72),
                        VisionTextBox("Dùng", 450, 42, 520, 70),
                        VisionTextBox("Dùng 20 Nhựa Nguyên Chất", 40, 120, 320, 152),
                        VisionTextBox("Dùng", 450, 122, 520, 150),
                        VisionTextBox("60 Nguyên Thạch", 40, 200, 280, 232),
                        VisionTextBox("Dùng", 450, 202, 520, 230)
                    )
                    else -> emptyList()
                }
                return VisionRoiScanResult(DomainVisionRois.RESIN_POPUP, roiW, roiH, boxes)
            }
            override suspend fun scanRetry(): List<VisionTextBox> = listOf(
                VisionTextBox("Tiếp Tục Khiêu Chiến", 20, 20, 240, 50)
            )
            override suspend fun detectMinimapHeadingOffsetDeg(): Float = 2f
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
                fakeClockMs += 1_000L
                stats.beginRun(fakeClockMs)
            }
            override fun onRunClaimed(completedRuns: Int) = Unit
            override fun onRunClaimed(completedRuns: Int, actualClaimMode: DomainClaimMode) {
                fakeClockMs += 15_000L
                stats.recordRunCompleted(actualClaimMode, fakeClockMs)
            }
        }

        val plan = ResinPlan(
            key = "cascade_test",
            displayName = "CascadeTest",
            steps = listOf(ResinAction("NA", BotButton.ATTACK, 80L, slot = 1))
        )
        val cfg = DomainFarmConfig(
            claimMode = DomainClaimMode.CONDENSED,
            visionModeEnabled = true,
            maxVisionRuns = 2,
            comboOnlyInPlace = true,
            autoResinCascadeEnabled = true,
            resinCascadePreset = ResinCascadePreset.CONDENSED_TO_ORIGINAL
        )

        val coordinator = VisionDomainCoordinator(
            comboEngine = engine,
            vision = vision,
            actions = actions,
            pollIntervalMs = 20L,
            watcherDispatcher = Dispatchers.Unconfined,
            delayFn = { kotlinx.coroutines.delay(2L) },
            combatPollIntervalMs = 5L
        )
        val report = coordinator.runFullAuto(plan, cfg) { fakeClockMs }

        assertEquals(VisionStopOutcome.COMPLETED_MAX_RUNS, report.outcome)
        assertEquals(2, report.completedRuns)
        assertEquals(2, stats.completedRuns)
        assertEquals(1, stats.resin40Count)
        assertEquals(1, stats.resin20Count)
        assertEquals(0, stats.resin60Count)
        assertEquals(60, stats.totalEstimatedResin)
        assertTrue(
            "Mini-log phải ghi rõ lần chuyển tầng Cô Đặc -> Nguyên Chất: $logs",
            logs.any { it.contains("Hết Cô Đặc") && it.contains("Tự chuyển xả Nguyên Chất") }
        )
    }

    @Test
    fun `backup json round-trip and backward compatibility with legacy schema v1`() {
        val snapshot = BotConfigSnapshot(
            domainFarm = DomainFarmConfig(
                claimMode = DomainClaimMode.TRANSIENT,
                visionModeEnabled = true,
                autoResinCascadeEnabled = true,
                resinCascadePreset = ResinCascadePreset.TRANSIENT_CONDENSED_ORIGINAL
            )
        )
        val json = ConfigBackupManager.exportToJson(snapshot)
        assertTrue(json.contains("\"autoResinCascadeEnabled\": true"))
        assertTrue(json.contains("\"resinCascadePreset\": \"TRANSIENT_CONDENSED_ORIGINAL\""))

        val imported = ConfigBackupManager.importFromJson(json)
        assertTrue(imported is ConfigImportResult.Success)
        val ok = imported as ConfigImportResult.Success
        assertTrue(ok.warnings.isEmpty())
        assertTrue(ok.snapshot.domainFarm.autoResinCascadeEnabled)
        assertEquals(ResinCascadePreset.TRANSIENT_CONDENSED_ORIGINAL, ok.snapshot.domainFarm.resinCascadePreset)

        // Tương thích ngược 100% với JSON schemaVersion = 1 cũ (bỏ 2 trường cascade mới khỏi snapshot hợp lệ)
        val baseV1Json = ConfigBackupManager.exportToJson(
            BotConfigSnapshot(
                domainFarm = DomainFarmConfig(
                    claimMode = DomainClaimMode.CONDENSED,
                    visionModeEnabled = true,
                    maxVisionRuns = 4
                )
            )
        )
        val legacyJson = baseV1Json
            .lines()
            .filterNot { it.contains("autoResinCascadeEnabled") || it.contains("resinCascadePreset") }
            .joinToString("\n")
            .replace(Regex("(\"menuScale\":\\s*[0-9.]+),"), "$1")
        val legacyImported = ConfigBackupManager.importFromJson(legacyJson)
        assertTrue(legacyImported is ConfigImportResult.Success)
        val legacyOk = legacyImported as ConfigImportResult.Success
        assertTrue("JSON cũ schemaVersion=1 phải khôi phục không cảnh báo: ${legacyOk.warnings}", legacyOk.warnings.isEmpty())
        assertFalse(legacyOk.snapshot.domainFarm.autoResinCascadeEnabled)
        assertEquals(ResinCascadePreset.CONDENSED_TO_ORIGINAL, legacyOk.snapshot.domainFarm.resinCascadePreset)
        assertEquals(DomainClaimMode.CONDENSED, legacyOk.snapshot.domainFarm.claimMode)
    }

    @Test
    fun `landscape two-layer panel layout stays within safe bounds across menuScale 0_55 to 1_30`() {
        val screens = listOf(
            Triple(2400, 1080, 3.0f),
            Triple(1920, 1080, 2.75f),
            Triple(1600, 720, 2.0f)
        )
        val scales = listOf(0.55f, 0.75f, 1.0f, 1.15f, 1.30f)
        val insets = OverlaySafeInsets(left = 48, top = 24, right = 48, bottom = 24)
        for ((w, h, density) in screens) {
            val usableW = w - insets.left - insets.right
            val usableH = h - insets.top - insets.bottom
            for (scale in scales) {
                val spec = OverlayRuntimePolicy.computeTwoLayerPanelLayout(w, h, density, scale, insets)
                assertTrue("outerW vượt vùng an toàn ở ${w}x${h} scale=$scale", spec.outerWidthPx <= usableW)
                assertTrue("outerH vượt vùng an toàn ở ${w}x${h} scale=$scale", spec.outerHeightPx <= usableH)
                assertTrue("innerW phải dương", spec.innerWidthPx > 0)
                assertTrue("innerH phải dương", spec.innerHeightPx > 0)
                assertEquals(scale, spec.scale, 0.001f)
            }
        }
    }
}
