package com.genshin.bot

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

class VisionAndOverlayFullAutoTest {

    @Test
    fun normalizeText_stripsVietnameseAccentsAndConvertsDStroke() {
        assertEquals(
            "co thu hoa thach nhan bau vat",
            VisionTextMatcher.normalizeText("Cổ Thụ Hóa Thạch — Nhận Báu Vật!")
        )
        assertEquals(
            "su dung 1 nhua de vo hoi 60 nhua",
            VisionTextMatcher.normalizeText("Sử dụng 1 Nhựa Dễ Vỡ (Hồi 60 Nhựa)")
        )
        assertEquals(
            "nhua khoanh khac con 3 ngay",
            VisionTextMatcher.normalizeText("Nhựa Khoảnh Khắc [Còn 3 ngày]")
        )
        assertEquals(
            "dung 60 nguyen thach",
            VisionTextMatcher.normalizeText("Dùng 60 Nguyên Thạch")
        )
    }

    @Test
    fun resinPopupSelection_matchesAllFourResins_allows60Resin_andBlocks60Primogems() {
        val roiW = 600
        val roiH = 400

        // Popup có đủ 4 loại nhựa + dòng bẫy 60 Nguyên Thạch; dòng Dễ Vỡ và Khoảnh Khắc có chứa số "60"
        val popupBoxes = listOf(
            VisionTextBox("Sử dụng 1 Nhựa Cô Đặc", 40, 40, 280, 72),
            VisionTextBox("Dùng", 450, 42, 520, 70),

            VisionTextBox("Dùng 20 Nhựa Nguyên Chất", 40, 110, 300, 142),
            VisionTextBox("Dùng", 450, 112, 520, 140),

            VisionTextBox("Nhựa Dễ Vỡ (Hồi 60 Nhựa / x3 thưởng)", 40, 180, 360, 212),
            VisionTextBox("Sử dụng", 450, 182, 530, 210),

            VisionTextBox("Nhựa Khoảnh Khắc - 60 Nhựa", 40, 250, 330, 282),
            VisionTextBox("Use", 455, 252, 525, 280),

            VisionTextBox("Dùng 60 Nguyên Thạch đổi 60 Nhựa Nguyên Chất", 40, 320, 390, 352),
            VisionTextBox("Dùng", 450, 322, 520, 350)
        )

        val condensed = VisionTextMatcher.selectSafeResinUsePoint(DomainClaimMode.CONDENSED, popupBoxes, roiW, roiH)
        assertNotNull(condensed)
        assertTrue(condensed!!.matchedLabel.contains("Cô Đặc"))

        val original = VisionTextMatcher.selectSafeResinUsePoint(DomainClaimMode.ORIGINAL, popupBoxes, roiW, roiH)
        assertNotNull(original)
        assertTrue(original!!.matchedLabel.contains("Nhựa Nguyên Chất"))
        assertTrue("Phải bấm hàng Nguyên Chất phía trên chứ không chạm hàng Nguyên Thạch dưới", original.yPct < 0.45f)

        // Số 60 trong Dễ Vỡ & Khoảnh Khắc KHÔNG bị chặn nhầm
        val fragile = VisionTextMatcher.selectSafeResinUsePoint(DomainClaimMode.FRAGILE, popupBoxes, roiW, roiH)
        assertNotNull("Số 60 của Nhựa Dễ Vỡ không được bị chặn nhầm", fragile)
        assertFalse(VisionTextMatcher.isBlockedPrimogem("Nhựa Dễ Vỡ (60 Nhựa)"))

        val transient = VisionTextMatcher.selectSafeResinUsePoint(DomainClaimMode.TRANSIENT, popupBoxes, roiW, roiH)
        assertNotNull("Số 60 của Nhựa Khoảnh Khắc không được bị chặn nhầm", transient)
        assertFalse(VisionTextMatcher.isBlockedPrimogem("Transient Resin (60 Resin)"))

        // Khi chỉ còn hàng 60 Nguyên Thạch / 60 Primogem (dù có nhắc chữ "Nhựa Nguyên Chất" / "Original Resin") -> CẤM TUYỆT ĐỐI
        val primogemTrapPopup = listOf(
            VisionTextBox("Dùng 60 Nguyên Thạch hồi 60 Nhựa Nguyên Chất", 40, 150, 380, 185),
            VisionTextBox("Dùng", 450, 152, 520, 183),
            VisionTextBox("Use 60 Primogems to replenish Original Resin", 40, 220, 390, 255),
            VisionTextBox("Use", 450, 222, 520, 253)
        )
        assertTrue(VisionTextMatcher.isBlockedPrimogem("60 Nguyên Thạch"))
        assertTrue(VisionTextMatcher.isBlockedPrimogem("60 Primogem"))
        for (mode in DomainClaimMode.entries) {
            assertNull(
                "Chế độ $mode phải trả null khi hàng chứa Nguyên Thạch / Primogem",
                VisionTextMatcher.selectSafeResinUsePoint(mode, primogemTrapPopup, roiW, roiH)
            )
        }

        // Hộp thoại xác nhận phụ: cho phép Xác nhận của Dễ Vỡ, chặn tuyệt đối Xác nhận có Nguyên Thạch
        val safeConfirmBoxes = listOf(
            VisionTextBox("Xác nhận dùng 1 Nhựa Dễ Vỡ (60 Nhựa)?", 80, 120, 500, 160),
            VisionTextBox("Xác nhận", 380, 260, 490, 300)
        )
        assertNotNull(VisionTextMatcher.findSafeConfirmPoint(safeConfirmBoxes, roiW, roiH))

        val blockedConfirmBoxes = listOf(
            VisionTextBox("Tiêu hao 60 Nguyên Thạch để đổi Nhựa?", 80, 120, 500, 160),
            VisionTextBox("Xác nhận", 380, 260, 490, 300)
        )
        assertNull(VisionTextMatcher.findSafeConfirmPoint(blockedConfirmBoxes, roiW, roiH))
    }

    @Test
    fun domainBannerAndLeftObjective_matchClearTexts_andIgnoreChallengeStart() {
        assertNotNull(VisionTextMatcher.matchTopBannerClear("Hoàn thành khiêu chiến"))
        assertNotNull(VisionTextMatcher.matchTopBannerClear("Khiêu Chiến Thành Công"))
        assertNotNull(VisionTextMatcher.matchTopBannerClear("Challenge Completed"))
        assertNotNull(VisionTextMatcher.matchTopBannerClear("Domain Cleared"))

        // Không bắt nhầm lúc đang đánh ("Mục tiêu khiêu chiến", "Thời gian khiêu chiến"), lúc mới mở chìa hoặc thất bại
        assertNull(VisionTextMatcher.matchTopBannerClear("Khiêu Chiến Bắt Đầu"))
        assertNull(VisionTextMatcher.matchTopBannerClear("Khiêu Chiến Thất Bại"))
        assertNull(VisionTextMatcher.matchTopBannerClear("Mục tiêu khiêu chiến"))
        assertNull(VisionTextMatcher.matchTopBannerClear("Thời gian khiêu chiến 04:32"))

        // Chốt phụ LEFT_OBJECTIVE ngay dưới Minimap khi hết quái
        assertNotNull(VisionTextMatcher.matchLeftObjectiveClear("Nhận Báu Vật Cổ Thụ Hóa Thạch"))
        assertNotNull(VisionTextMatcher.matchLeftObjectiveClear("Tự động rời khỏi sau 980 giây"))
        assertNotNull(VisionTextMatcher.matchLeftObjectiveClear("Đóng sau 60s"))

        val hitFromLeft = VisionTextMatcher.findDomainClearedText(
            topBannerBoxes = emptyList(),
            leftObjectiveBoxes = listOf(VisionTextBox("Đến Cổ Thụ Hóa Thạch nhận thưởng", 10, 10, 200, 40))
        )
        assertNotNull(hitFromLeft)
    }

    @Test
    fun visionWatcher_cancelsComboJobAfterTwoConsecutiveClearFrames_withoutChoppingHoldAttack() = runBlocking {
        val session = BotSessionController()
        val engine = ComboExecutionEngine(session)
        val plan = ResinDomainConfig.presetPlan(ResinTeam.MAVUIKA, mavuikaSpinHoldMs = 5600L)
        engine.startPlan(plan, nowMs = 0L, presetTeam = ResinTeam.MAVUIKA)

        // Xác minh HOLD_ATTACK liền mạch không băm dưới 1500ms
        assertTrue(BotAccessibilityService.HOLD_ATTACK_CHUNK_MS >= 1500L)
        val microStrokes = BotAccessibilityService.buildHoldMicroShiftStrokes(1920f, 830f, 2800L)
        assertEquals(1, microStrokes.size)
        assertEquals(2800L, microStrokes.single().durationMs)

        var watcherPolls = 0
        var holdStarted = 0
        var holdCancelledEarly = false
        var postHoldStepsExecuted = 0
        val logs = mutableListOf<String>()

        val longSpinOnlyPlan = ResinPlan(
            key = "spin_test",
            displayName = "SpinTest",
            steps = listOf(
                ResinAction(
                    name = "Mavuika Trọng kích 1",
                    button = BotButton.ATTACK,
                    delayMs = 620L,
                    holdMs = 2800L,
                    type = ResinActionType.HOLD
                ),
                ResinAction(
                    name = "Bước sau không được phép chạy",
                    button = BotButton.SKILL_E,
                    delayMs = 400L,
                    type = ResinActionType.TAP
                )
            )
        )

        val fakeVision = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady(): Boolean = true
            override fun screenWidthPx(): Int = 2400
            override suspend fun scanTopBanner(): List<VisionTextBox> {
                watcherPolls++
                // Lần quét 3 & 4 liên tiếp xuất hiện chữ "Khiêu Chiến Thành Công" -> đủ 2 frame debounce
                return if (watcherPolls >= 3) {
                    listOf(VisionTextBox("Khiêu Chiến Thành Công", 200, 60, 700, 130))
                } else {
                    emptyList()
                }
            }
            override suspend fun scanLeftObjective(): List<VisionTextBox> = emptyList()
            override suspend fun scanInteract(): List<VisionTextBox> = emptyList()
            override suspend fun scanResinPopup(): VisionRoiScanResult? = null
            override suspend fun scanRetry(): List<VisionTextBox> = emptyList()
            override suspend fun detectMinimapHeadingOffsetDeg(): Float? = 0f
        }

        val fakeActions = object : VisionActionGateway {
            override fun isAccessibilityReady(): Boolean = true
            override suspend fun collapseOverlayIfExpanded(): Boolean = false
            override suspend fun tapPercent(xPct: Float, yPct: Float) = Unit
            override suspend fun tapButton(button: BotButton) {
                if (button == BotButton.SKILL_E) postHoldStepsExecuted++
            }
            override suspend fun tapExtraButton(button: DomainExtraButton) = Unit
            override suspend fun tapDash() = Unit
            override suspend fun holdButton(
                button: BotButton,
                holdMs: Long,
                chunkMs: Long,
                shouldContinue: () -> Boolean
            ) {
                assertTrue("chunkMs không được băm dưới 1500ms", chunkMs >= 1500L)
                holdStarted++
                try {
                    delay(holdMs)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    holdCancelledEarly = true
                    throw e
                }
            }
            override suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean) = Unit
            override suspend fun swipeCameraHorizontalPx(swipePx: Int) = Unit
            override fun inspectBurstReady(slot: Int): Boolean = true
            override fun onLog(message: String) {
                synchronized(logs) { logs.add(message) }
            }
            override fun onRunClaimed(completedRuns: Int) = Unit
        }

        val coordinator = VisionDomainCoordinator(engine, fakeVision, fakeActions, pollIntervalMs = 15L)
        val detected = coordinator.runCombatWithParallelWatcher(longSpinOnlyPlan, DomainFarmConfig.DEFAULT)

        assertEquals("Khiêu Chiến Thành Công", detected)
        assertTrue(engine.domainCleared)
        assertEquals(1, holdStarted)
        assertTrue("HOLD_ATTACK phải bị ngắt sớm ngay khi đủ 2 frame xác nhận hết trận", holdCancelledEarly)
        assertEquals("Không bước kỹ năng nào được bấm thêm vào không khí sau khi hết trận", 0, postHoldStepsExecuted)
        assertTrue(synchronized(logs) { logs.any { it.contains("Khiêu Chiến Thành Công") } })
    }

    @Test
    fun visionCoordinator_guardsMissingMediaProjection_andStopsWhenSelectedResinExhausted() = runBlocking {
        val session = BotSessionController()
        val engine = ComboExecutionEngine(session)
        val logs = mutableListOf<String>()

        val noProjVision = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady(): Boolean = false
            override fun screenWidthPx(): Int = 2400
            override suspend fun scanTopBanner(): List<VisionTextBox> = emptyList()
            override suspend fun scanLeftObjective(): List<VisionTextBox> = emptyList()
            override suspend fun scanInteract(): List<VisionTextBox> = emptyList()
            override suspend fun scanResinPopup(): VisionRoiScanResult? = null
            override suspend fun scanRetry(): List<VisionTextBox> = emptyList()
            override suspend fun detectMinimapHeadingOffsetDeg(): Float? = null
        }
        val noopActions = object : VisionActionGateway {
            override fun isAccessibilityReady(): Boolean = true
            override suspend fun collapseOverlayIfExpanded(): Boolean = false
            override suspend fun tapPercent(xPct: Float, yPct: Float) = Unit
            override suspend fun tapButton(button: BotButton) = Unit
            override suspend fun tapExtraButton(button: DomainExtraButton) = Unit
            override suspend fun tapDash() = Unit
            override suspend fun holdButton(b: BotButton, h: Long, c: Long, s: () -> Boolean) = Unit
            override suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean) = Unit
            override suspend fun swipeCameraHorizontalPx(swipePx: Int) = Unit
            override fun inspectBurstReady(slot: Int): Boolean = true
            override fun onLog(message: String) { logs.add(message) }
            override fun onRunClaimed(completedRuns: Int) = Unit
        }

        val plan = ResinPlan("q", "Quick", listOf(ResinAction("E", BotButton.SKILL_E, 100L)))
        val cfg = DomainFarmConfig.DEFAULT.copy(visionModeEnabled = true, claimMode = DomainClaimMode.FRAGILE)

        val repNoProj = VisionDomainCoordinator(engine, noProjVision, noopActions, pollIntervalMs = 5L)
            .runFullAuto(plan, cfg)
        assertEquals(VisionStopOutcome.STOPPED_NO_MEDIA_PROJECTION, repNoProj.outcome)
        assertTrue(logs.first().contains("MediaProjection"))

        // Kịch bản tới bảng Cổ Thụ nhưng đã hết Nhựa Khoảnh Khắc (chỉ còn Cô Đặc và 60 Nguyên Thạch) -> ghi rõ tên nhựa hết & dừng an toàn
        logs.clear()
        var interactCall = 0
        val exhaustedVision = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady(): Boolean = true
            override fun screenWidthPx(): Int = 2400
            override suspend fun scanTopBanner(): List<VisionTextBox> =
                listOf(VisionTextBox("Hoàn thành khiêu chiến", 100, 40, 500, 90))
            override suspend fun scanLeftObjective(): List<VisionTextBox> = emptyList()
            override suspend fun scanInteract(): List<VisionTextBox> {
                interactCall++
                return if (interactCall <= 2) {
                    listOf(VisionTextBox("Khởi động", 20, 20, 140, 50))
                } else {
                    listOf(VisionTextBox("Cổ Thụ Hóa Thạch", 20, 20, 200, 50))
                }
            }
            override suspend fun scanResinPopup(): VisionRoiScanResult = VisionRoiScanResult(
                roi = DomainVisionRois.RESIN_POPUP,
                bitmapWidth = 600,
                bitmapHeight = 400,
                boxes = listOf(
                    VisionTextBox("Nhựa Cô Đặc", 40, 80, 240, 115),
                    VisionTextBox("Dùng 60 Nguyên Thạch", 40, 180, 300, 215)
                )
            )
            override suspend fun scanRetry(): List<VisionTextBox> = emptyList()
            override suspend fun detectMinimapHeadingOffsetDeg(): Float = 4f
        }
        val transientCfg = DomainFarmConfig.DEFAULT.copy(
            visionModeEnabled = true,
            autoDismissLeyLineDisorder = false,
            claimMode = DomainClaimMode.TRANSIENT,
            maxVisionRuns = 3
        )
        val repExhausted = VisionDomainCoordinator(engine, exhaustedVision, noopActions, pollIntervalMs = 5L)
            .runFullAuto(plan, transientCfg)
        assertEquals(VisionStopOutcome.STOPPED_RESIN_EXHAUSTED, repExhausted.outcome)
        assertEquals(0, repExhausted.completedRuns)
        assertTrue("Mini-log phải ghi rõ tên Nhựa Khoảnh Khắc đã hết: $logs", logs.any { it.contains("Nhựa Khoảnh Khắc") })
    }

    @Test
    fun minimapHeadingDetector_computesNorthOffsetDeg_andCameraSwipeCompensation() {
        val w = 100
        val h = 100

        fun buildSyntheticMinimap(targetAngleDeg: Float): IntArray {
            val pixels = IntArray(w * h) { 0xFF2B2D30.toInt() } // nền đá xám tối
            val cx = (w - 1) * 0.5f
            val cy = (h - 1) * 0.5f
            val cyanConeRgb = (0xFF shl 24) or (90 shl 16) or (225 shl 8) or 245 // H ~ 188°, S ~ 0.63, V ~ 0.96
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val dx = x - cx
                    val dy = y - cy
                    val r = hypot(dx, dy)
                    if (r < 18f || r > 44f) continue
                    val ang = Math.toDegrees(atan2(dx.toDouble(), (-dy).toDouble())).toFloat()
                    val diff = abs(MinimapHeadingDetector.normalizeSignedDeg(ang - targetAngleDeg))
                    if (diff <= 34f) {
                        pixels[y * w + x] = cyanConeRgb
                    }
                }
            }
            return pixels
        }

        // 1. Đúng hướng 12 giờ (0° Bắc) -> không cần vuốt
        val northDeg = MinimapHeadingDetector.detectHeadingFromRgbGrid(buildSyntheticMinimap(0f), w, h)
        assertNotNull(northDeg)
        assertEquals(0f, northDeg!!, 3.0f)
        assertEquals(0, MinimapHeadingDetector.computeCameraSwipePx(northDeg, 2400))
        assertEquals(0, MinimapHeadingDetector.computeCameraSwipePx(11.5f, 2400))
        assertEquals(0, MinimapHeadingDetector.computeCameraSwipePx(-12.0f, 2400))

        // 2. Camera lệch phải +42° -> cần vuốt sang trái (swipePx < 0)
        val eastOffset = MinimapHeadingDetector.detectHeadingFromRgbGrid(buildSyntheticMinimap(42f), w, h)
        assertNotNull(eastOffset)
        assertEquals(42f, eastOffset!!, 4.0f)
        val swipeLeft = MinimapHeadingDetector.computeCameraSwipePx(eastOffset, 2400)
        assertTrue("Camera lệch phải +42° phải vuốt trái (< 0), thực tế=$swipeLeft", swipeLeft < 0)

        // 3. Camera lệch trái -55° -> cần vuốt sang phải (swipePx > 0)
        val westOffset = MinimapHeadingDetector.detectHeadingFromRgbGrid(buildSyntheticMinimap(-55f), w, h)
        assertNotNull(westOffset)
        assertEquals(-55f, westOffset!!, 4.0f)
        val swipeRight = MinimapHeadingDetector.computeCameraSwipePx(westOffset, 2400)
        assertTrue("Camera lệch trái -55° phải vuốt phải (> 0), thực tế=$swipeRight", swipeRight > 0)
    }

    @Test
    fun menuScaleClamping_2dFreeDragClamping_andGestureConflictSeparation() {
        // 1. Kẹp ngưỡng menuScale [0.55f..1.30f]
        assertEquals(0.55f, OverlayRuntimePolicy.clampMenuScale(0.20f), 0.0001f)
        assertEquals(0.55f, OverlayRuntimePolicy.clampMenuScale(-1f), 0.0001f)
        assertEquals(1.00f, OverlayRuntimePolicy.clampMenuScale(1.00f), 0.0001f)
        assertEquals(1.00f, OverlayRuntimePolicy.clampMenuScale(Float.NaN), 0.0001f)
        assertEquals(1.30f, OverlayRuntimePolicy.clampMenuScale(1.30f), 0.0001f)
        assertEquals(1.30f, OverlayRuntimePolicy.clampMenuScale(3.50f), 0.0001f)

        val sanitizedCfg = DomainFarmConfig.DEFAULT.copy(menuScale = 2.0f, maxVisionRuns = 500).sanitized()
        assertEquals(1.30f, sanitizedCfg.menuScale, 0.0001f)
        assertEquals(DomainFarmConfig.MAX_VISION_RUNS, sanitizedCfg.maxVisionRuns)

        // Kích thước thực của WindowManager.LayoutParams tăng mượt theo menuScale và không bao giờ tràn màn hình
        val (wSmall, hSmall) = OverlayRuntimePolicy.computeScaledPanelSize(2400, 1080, 3f, 0.55f)
        val (wNormal, hNormal) = OverlayRuntimePolicy.computeScaledPanelSize(2400, 1080, 3f, 1.0f)
        val (wLarge, hLarge) = OverlayRuntimePolicy.computeScaledPanelSize(2400, 1080, 3f, 1.30f)
        assertTrue(wSmall < wNormal && wNormal < wLarge)
        assertTrue(hSmall < hNormal && hNormal <= hLarge)
        assertTrue(wLarge <= 2400 && hLarge <= 1080)

        // 2. Kẹp tọa độ kéo thả 2D (x, y) tự do ra cả 4 góc cho cả màn ngang & màn dọc có insets
        val insets = OverlaySafeInsets(left = 36, top = 24, right = 48, bottom = 30)
        assertEquals(
            36 to 24,
            OverlayRuntimePolicy.clampInSafeBounds(-500, -300, 900, 600, 2400, 1080, insets)
        )
        assertEquals(
            (2400 - 48 - 900) to (1080 - 30 - 600),
            OverlayRuntimePolicy.clampInSafeBounds(9999, 9999, 900, 600, 2400, 1080, insets)
        )
        assertEquals(
            420 to 215,
            OverlayRuntimePolicy.clampInSafeBounds(420, 215, 900, 600, 2400, 1080, insets)
        )
        // Xoay dọc 1080x2400 có insets vẫn vừa khít và kẹp an toàn
        val (portraitW, portraitH) = OverlayRuntimePolicy.computeScaledPanelSize(1080, 2400, 3f, 1.2f, insets)
        val (px, py) = OverlayRuntimePolicy.clampInSafeBounds(1800, 2200, portraitW, portraitH, 1080, 2400, insets)
        assertTrue(px >= insets.left && px + portraitW <= 1080 - insets.right)
        assertTrue(py >= insets.top && py + portraitH <= 2400 - insets.bottom)

        // 3. Tách xung đột cử chỉ: khóa kéo 1 ngón khi đang pinch 2 ngón hoặc còn >= 2 pointer
        assertTrue(OverlayRuntimePolicy.canDragSingleFinger(pointerCount = 1, isScaleInProgress = false, multiTouchLocked = false))
        assertFalse(OverlayRuntimePolicy.canDragSingleFinger(pointerCount = 2, isScaleInProgress = false, multiTouchLocked = false))
        assertFalse(OverlayRuntimePolicy.canDragSingleFinger(pointerCount = 1, isScaleInProgress = true, multiTouchLocked = false))
        assertFalse(OverlayRuntimePolicy.canDragSingleFinger(pointerCount = 1, isScaleInProgress = false, multiTouchLocked = true))
    }

    @Test
    fun legacyTimerFlow_isFullyPreserved_whenVisionModeDisabledByDefault() {
        val defaultCfg = DomainFarmConfig.DEFAULT
        assertFalse("Mặc định visionModeEnabled phải TẮT để bảo toàn luồng hẹn giờ cũ", defaultCfg.visionModeEnabled)
        assertEquals(5, defaultCfg.maxVisionRuns)
        assertEquals(1.0f, defaultCfg.menuScale, 0.0001f)

        // Kiểm tra đủ 5 lựa chọn nhựa & tương thích ngược mã cũ CONDENSED_40 / ORIGINAL_20
        assertEquals(
            listOf(
                DomainClaimMode.MANUAL,
                DomainClaimMode.ORIGINAL,
                DomainClaimMode.CONDENSED,
                DomainClaimMode.FRAGILE,
                DomainClaimMode.TRANSIENT
            ),
            DomainClaimMode.entries
        )
        assertEquals(DomainClaimMode.CONDENSED, DomainClaimMode.fromCode("CONDENSED_40"))
        assertEquals(DomainClaimMode.ORIGINAL, DomainClaimMode.fromCode("ORIGINAL_20"))
        assertEquals(DomainClaimMode.FRAGILE, DomainClaimMode.fromCode("FRAGILE"))
        assertEquals(DomainClaimMode.TRANSIENT, DomainClaimMode.fromCode("TRANSIENT"))

        // Luồng hẹn giờ cũ: vào cửa -> tắt Địa Mạch 2 lần -> đẩy Joystick 1950ms -> mở chìa 700ms
        val entrySteps = DomainEntryPlanner.buildSteps(defaultCfg, isFirstEntryFromDoor = true, panelExpanded = true)
        assertEquals(5, entrySteps.size)
        assertTrue(entrySteps[0] is DomainEntryStep.CollapseOverlay)
        assertTrue(entrySteps[1] is DomainEntryStep.TapDismissLeyLine)
        assertTrue(entrySteps[2] is DomainEntryStep.TapDismissLeyLine)
        assertEquals(1950L, (entrySteps[3] as DomainEntryStep.PushJoystickToKey).holdMs)
        assertEquals(700L, (entrySteps[4] as DomainEntryStep.TapInteractKey).waitMonstersSpawnMs)

        // Luồng nhận thưởng hẹn giờ cũ với Cô Đặc & Nguyên Chất vẫn sinh đúng 4 bước chuẩn
        val condensedSteps = DomainClaimPlanner.buildSteps(
            defaultCfg.copy(visionModeEnabled = false, claimMode = DomainClaimMode.CONDENSED),
            continueNextRun = true
        )
        assertEquals(4, condensedSteps.size)
        assertEquals(DomainExtraButton.CONDENSED_RESIN, (condensedSteps[2] as DomainClaimStep.TapResinChoice).extraButton)

        // JSON backup round-trip bảo toàn cả trường mới lẫn tương thích JSON cũ
        val snap = BotConfigSnapshot(
            domainFarm = defaultCfg.copy(
                claimMode = DomainClaimMode.TRANSIENT,
                visionModeEnabled = true,
                maxVisionRuns = 8,
                menuScale = 1.15f
            )
        )
        val json = BotConfigBackup.exportJson(snap)
        val imported = (BotConfigBackup.importJson(json) as ConfigImportResult.Success).snapshot.domainFarm
        assertEquals(DomainClaimMode.TRANSIENT, imported.claimMode)
        assertTrue(imported.visionModeEnabled)
        assertEquals(8, imported.maxVisionRuns)
        assertEquals(1.15f, imported.menuScale, 0.001f)
    }
}
