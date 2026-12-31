package com.genshin.bot

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

class HybridVisionV2Test {

    @Test
    fun bgiTreeDecoder_unletterboxesYoloV8Output_appliesNms_andComputesOffsetX() {
        val srcW = 2400
        val srcH = 1080
        val lb = BgiTreeOnnxDetector.computeLetterbox(srcW, srcH, 640)
        assertEquals(640f / 2400f, lb.scale, 1e-5f)
        assertEquals(0f, lb.padX, 0.5f)
        assertEquals((640f - 288f) * 0.5f, lb.padY, 0.5f)

        val numAnchors = 16
        val output = FloatArray(5 * numAnchors)

        fun putAnchor(idx: Int, cx: Float, cy: Float, w: Float, h: Float, score: Float) {
            output[idx] = cx
            output[numAnchors + idx] = cy
            output[2 * numAnchors + idx] = w
            output[3 * numAnchors + idx] = h
            output[4 * numAnchors + idx] = score
        }

        // Anchor 1: Cổ Thụ ở bên phải màn hình (~75% X => cx=480, center Y => cy=320), score 0.88
        putAnchor(1, cx = 480f, cy = 320f, w = 120f, h = 160f, score = 0.88f)
        // Anchor 2: Trùng IoU cao với Anchor 1 nhưng score thấp hơn (0.72) -> phải bị NMS loại bỏ
        putAnchor(2, cx = 485f, cy = 322f, w = 118f, h = 158f, score = 0.72f)
        // Anchor 3: Dưới ngưỡng 0.45 -> phải bị lọc bỏ
        putAnchor(3, cx = 200f, cy = 320f, w = 80f, h = 120f, score = 0.39f)

        val boxes = BgiTreeOnnxDetector.decodeYoloV8Output(
            output = output,
            numChannels = 5,
            numAnchors = numAnchors,
            transform = lb,
            confThreshold = BgiTreeOnnxDetector.DEFAULT_CONF_THRESHOLD
        )

        assertEquals(1, boxes.size)
        val best = boxes.first()
        assertEquals(0.88f, best.score, 1e-4f)
        assertEquals(0.75f, best.centerXPct, 0.01f)
        assertEquals(0.50f, best.centerYPct, 0.02f)
        // centerXPct = 0.75 -> offsetX = (0.75 - 0.5) * 2 = +0.50
        assertEquals(0.50f, best.offsetX, 0.02f)

        // Kiểm tra định dạng [1, N, 5] transposed cũng giải mã đồng nhất
        val transposed = FloatArray(numAnchors * 5)
        for (a in 0 until numAnchors) {
            for (c in 0 until 5) {
                transposed[a * 5 + c] = output[c * numAnchors + a]
            }
        }
        val boxesT = BgiTreeOnnxDetector.decodeYoloOutputWithShape(
            output = transposed,
            shape = longArrayOf(1L, numAnchors.toLong(), 5L),
            transform = lb
        )
        assertEquals(1, boxesT.size)
        assertEquals(best.score, boxesT.first().score, 1e-4f)
        assertEquals(best.offsetX, boxesT.first().offsetX, 1e-4f)
    }

    @Test
    fun bgiTreeNavigator_alignsOffsetX_withinTolerance_andSweepsWhenMissing() {
        assertTrue(BgiTreeOnnxDetector.isTreeCentered(0f))
        assertTrue(BgiTreeOnnxDetector.isTreeCentered(0.14f))
        assertTrue(BgiTreeOnnxDetector.isTreeCentered(-0.14f))
        assertFalse(BgiTreeOnnxDetector.isTreeCentered(0.15f))
        assertFalse(BgiTreeOnnxDetector.isTreeCentered(-0.20f))

        assertEquals(0, BgiTreeOnnxDetector.computeAlignSwipePx(0.10f, 2400))
        assertEquals(0, BgiTreeOnnxDetector.computeAlignSwipePx(-0.14f, 2400))

        // Cây ở bên phải (+offsetX) -> vuốt phải (+px)
        val swipeRight = BgiTreeOnnxDetector.computeAlignSwipePx(0.45f, 2400)
        assertTrue("offsetX dương phải vuốt dương, nhận $swipeRight", swipeRight > 0)

        // Cây ở bên trái (-offsetX) -> vuốt trái (-px)
        val swipeLeft = BgiTreeOnnxDetector.computeAlignSwipePx(-0.45f, 2400)
        assertTrue("offsetX âm phải vuốt âm, nhận $swipeLeft", swipeLeft < 0)

        // Không thấy cây -> bước quét xoay đều dương
        assertTrue(BgiTreeOnnxDetector.computeSearchSweepPx(2400) >= 80)
    }

    @Test
    fun templateVisionEngine_znccFindsShiftedPattern_handlesBrightness_andRejectsFlatOrMismatch() {
        val tw = 24
        val th = 16
        val tplBytes = ByteArray(tw * th)
        for (y in 0 until th) {
            for (x in 0 until tw) {
                val v = ((x * 9 + y * 13) % 200) + if ((x / 4 + y / 4) % 2 == 0) 40 else 0
                tplBytes[y * tw + x] = v.coerceIn(0, 255).toByte()
            }
        }
        val template = GrayImage(tw, th, tplBytes)

        // Đặt mẫu vào vùng tìm kiếm 56x40 tại vị trí lệch (22, 15) với độ sáng thay đổi nhẹ (s = 0.85 * t + 25)
        val sw = 56
        val sh = 40
        val searchBytes = ByteArray(sw * sh) { idx ->
            val x = idx % sw
            val y = idx / sw
            (((x * 3 + y * 5) % 40) + 15).toByte()
        }
        val targetX = 22
        val targetY = 15
        for (y in 0 until th) {
            for (x in 0 until tw) {
                val tv = template.pixelAt(x, y)
                val lit = (tv * 0.85f + 25f).toInt().coerceIn(0, 255)
                searchBytes[(targetY + y) * sw + (targetX + x)] = lit.toByte()
            }
        }
        val search = GrayImage(sw, sh, searchBytes)
        val searchRoi = TemplateVisionEngine.expandSearchRoi(VisionRoi(0.60f, 0.45f, 0.76f, 0.55f))

        val res = TemplateVisionEngine.matchInGrayRoi(
            searchGray = search,
            templateGray = template,
            searchRoi = searchRoi,
            threshold = VisionTemplateSlot.INTERACT_KEY.defaultThreshold,
            slot = VisionTemplateSlot.INTERACT_KEY
        )

        assertTrue("ZNCC phải khớp >= 0.95 dưới thay đổi độ sáng, nhận ${res.score}", res.score >= 0.95f)
        assertTrue(res.matched)
        val expectedCenterX = searchRoi.leftPct + ((targetX + tw * 0.5f) / sw) * (searchRoi.rightPct - searchRoi.leftPct)
        val expectedCenterY = searchRoi.topPct + ((targetY + th * 0.5f) / sh) * (searchRoi.bottomPct - searchRoi.topPct)
        assertEquals(expectedCenterX, res.centerXPct, 0.015f)
        assertEquals(expectedCenterY, res.centerYPct, 0.015f)

        // Ảnh phẳng đồng màu không được tạo false positive
        val flatSearch = GrayImage(sw, sh, ByteArray(sw * sh) { 128.toByte() })
        val flatRes = TemplateVisionEngine.matchInGrayRoi(
            searchGray = flatSearch,
            templateGray = template,
            searchRoi = searchRoi,
            threshold = 0.78f,
            slot = VisionTemplateSlot.INTERACT_KEY
        )
        assertFalse(flatRes.matched)
        assertEquals(0f, flatRes.score, 1e-4f)

        // Mẫu phẳng đồng màu cũng phải trả 0f
        val flatTpl = GrayImage(tw, th, ByteArray(tw * th) { 200.toByte() })
        val flatTplRes = TemplateVisionEngine.matchInGrayRoi(
            searchGray = search,
            templateGray = flatTpl,
            searchRoi = searchRoi,
            threshold = 0.78f
        )
        assertFalse(flatTplRes.matched)
        assertEquals(0f, flatTplRes.score, 1e-4f)
    }

    @Test
    fun visionCoordinator_isolatesCombat_usesOnnxTreeNavigation_andBlocksPrimogemAtPopup() = runBlocking {
        val engine = ComboExecutionEngine(BotSessionController())
        val ocrCallsDuringCombat = AtomicInteger(0)
        val onnxCallsDuringCombat = AtomicInteger(0)
        val minimapCalls = AtomicInteger(0)
        var inCombat = false
        var completePolls = 0
        var treeOffsetX = 0.55f
        var treeVisibleAfterSwipes = 1
        var swipesDone = 0
        var walkedToTree = false
        val percentTaps = mutableListOf<Pair<Float, Float>>()
        val logs = mutableListOf<String>()
        var holdCompletedCleanly = false

        val vision = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady() = true
            override fun screenWidthPx() = 2400

            override suspend fun scanTopBanner(): List<VisionTextBox> {
                if (inCombat) ocrCallsDuringCombat.incrementAndGet()
                return emptyList()
            }

            override suspend fun scanLeftObjective(): List<VisionTextBox> {
                if (inCombat) ocrCallsDuringCombat.incrementAndGet()
                return emptyList()
            }

            override suspend fun scanAlertPopup(): List<VisionTextBox> {
                if (inCombat) ocrCallsDuringCombat.incrementAndGet()
                return emptyList()
            }

            override suspend fun detectMinimapHeadingOffsetDeg(): Float? {
                minimapCalls.incrementAndGet()
                return 0f
            }

            override fun hasTemplate(slot: VisionTemplateSlot): Boolean = when (slot) {
                VisionTemplateSlot.INTERACT_KEY,
                VisionTemplateSlot.DOMAIN_COMPLETE,
                VisionTemplateSlot.ANCIENT_TREE,
                VisionTemplateSlot.RESIN_TARGET,
                VisionTemplateSlot.CONTINUE_BUTTON -> true
            }

            override suspend fun matchTemplate(slot: VisionTemplateSlot): TemplateMatchResult? = when (slot) {
                VisionTemplateSlot.INTERACT_KEY -> TemplateMatchResult(
                    slot = slot,
                    score = 0.86f,
                    threshold = slot.defaultThreshold,
                    matched = true,
                    centerXPct = 0.69f,
                    centerYPct = 0.53f,
                    matchedRoi = VisionRoi(0.64f, 0.49f, 0.74f, 0.57f)
                )
                VisionTemplateSlot.DOMAIN_COMPLETE -> {
                    completePolls++
                    val hit = completePolls >= 2
                    TemplateMatchResult(
                        slot = slot,
                        score = if (hit) 0.89f else 0.30f,
                        threshold = slot.defaultThreshold,
                        matched = hit,
                        centerXPct = 0.50f,
                        centerYPct = 0.20f,
                        matchedRoi = VisionRoi(0.32f, 0.14f, 0.68f, 0.27f)
                    )
                }
                VisionTemplateSlot.ANCIENT_TREE -> {
                    val hit = walkedToTree && abs(treeOffsetX) <= 0.14f
                    TemplateMatchResult(
                        slot = slot,
                        score = if (hit) 0.84f else 0.25f,
                        threshold = slot.defaultThreshold,
                        matched = hit,
                        centerXPct = 0.71f,
                        centerYPct = 0.54f,
                        matchedRoi = VisionRoi(0.66f, 0.50f, 0.76f, 0.58f)
                    )
                }
                VisionTemplateSlot.RESIN_TARGET -> TemplateMatchResult(
                    // Giả lập mẫu nằm trùng hàng Nguyên Thạch (y=0.60) -> OCR phải chặn cứng và chuyển sang hàng Cô Đặc (y=0.35)!
                    slot = slot,
                    score = 0.90f,
                    threshold = slot.defaultThreshold,
                    matched = true,
                    centerXPct = 0.66f,
                    centerYPct = 0.60f,
                    matchedRoi = VisionRoi(0.55f, 0.56f, 0.77f, 0.64f)
                )
                VisionTemplateSlot.CONTINUE_BUTTON -> TemplateMatchResult(
                    slot = slot,
                    score = 0.88f,
                    threshold = slot.defaultThreshold,
                    matched = true,
                    centerXPct = 0.60f,
                    centerYPct = 0.86f,
                    matchedRoi = VisionRoi(0.52f, 0.82f, 0.68f, 0.90f)
                )
            }

            override suspend fun detectAncientTree(): BgiTreeBox? {
                if (inCombat) onnxCallsDuringCombat.incrementAndGet()
                if (swipesDone < treeVisibleAfterSwipes) return null
                val centerX = (0.5f + treeOffsetX * 0.5f).coerceIn(0.1f, 0.9f)
                return BgiTreeBox(
                    leftPct = centerX - 0.08f,
                    topPct = 0.25f,
                    rightPct = centerX + 0.08f,
                    bottomPct = 0.65f,
                    score = 0.86f
                )
            }

            override suspend fun scanResinPopup(): VisionRoiScanResult {
                // RESIN_POPUP ROI: topPct=0.22..bottomPct=0.78 (height=0.56)
                // Hàng 1 (y=90/400 -> screenY ~0.346): Nhựa Cô Đặc an toàn
                // Hàng 2 (y=270/400 -> screenY ~0.598): Nguyên Thạch bị chặn cứng
                return VisionRoiScanResult(
                    roi = DomainVisionRois.RESIN_POPUP,
                    bitmapWidth = 600,
                    bitmapHeight = 400,
                    boxes = listOf(
                        VisionTextBox("Dùng 1 Nhựa Cô Đặc", 30, 75, 320, 105),
                        VisionTextBox("Dùng", 450, 75, 520, 105),
                        VisionTextBox("Dùng 60 Nguyên Thạch", 30, 255, 320, 285),
                        VisionTextBox("Dùng", 450, 255, 520, 285)
                    )
                )
            }
        }

        val actions = object : VisionActionGateway {
            override fun isAccessibilityReady() = true
            override suspend fun collapseOverlayIfExpanded() = false
            override suspend fun tapPercent(xPct: Float, yPct: Float) {
                percentTaps.add(xPct to yPct)
            }
            override suspend fun tapButton(button: BotButton) = Unit
            override suspend fun tapExtraButton(button: DomainExtraButton) = Unit
            override suspend fun tapDash() = Unit
            override suspend fun holdButton(b: BotButton, h: Long, c: Long, s: () -> Boolean) {
                inCombat = true
                delay(40L)
                holdCompletedCleanly = true
                inCombat = false
            }
            override suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean) {
                if (swipesDone >= treeVisibleAfterSwipes && abs(treeOffsetX) <= 0.14f) {
                    walkedToTree = true
                }
                delay(10L)
            }
            override suspend fun swipeCameraHorizontalPx(swipePx: Int) {
                swipesDone++
                if (swipesDone > treeVisibleAfterSwipes) {
                    treeOffsetX = (treeOffsetX - swipePx / 600f).coerceIn(-0.9f, 0.9f)
                }
            }
            override fun inspectBurstReady(slot: Int) = true
            override fun onLog(message: String) {
                logs.add(message)
            }
            override fun onRunClaimed(completedRuns: Int) = Unit
        }

        val simplePlan = ResinPlan(
            key = "hybrid_test",
            displayName = "HybridTest",
            steps = listOf(
                ResinAction("Hold Attack", BotButton.ATTACK, 20L, type = ResinActionType.HOLD, holdMs = 500L),
                ResinAction("Tap E", BotButton.SKILL_E, 20L, type = ResinActionType.TAP)
            )
        )
        val cfg = DomainFarmConfig(
            claimMode = DomainClaimMode.CONDENSED,
            visionModeEnabled = true,
            maxVisionRuns = 1,
            autoDismissLeyLineDisorder = false
        )
        val coordinator = VisionDomainCoordinator(
            comboEngine = engine,
            vision = vision,
            actions = actions,
            pollIntervalMs = 5L,
            combatPollIntervalMs = 5L,
            delayFn = { delay(2L) }
        )

        val report = coordinator.runFullAuto(simplePlan, cfg)

        assertEquals(VisionStopOutcome.COMPLETED_MAX_RUNS, report.outcome)
        assertEquals(1, report.completedRuns)
        assertTrue("HOLD step phải kết thúc sạch, không bị hủy ngang", holdCompletedCleanly)
        assertEquals("Trong lúc đánh KHÔNG được gọi ML Kit OCR", 0, ocrCallsDuringCombat.get())
        assertEquals("Trong lúc đánh KHÔNG được gọi BgiTreeOnnxDetector", 0, onnxCallsDuringCombat.get())
        assertEquals("Không được xoay Minimap HSV nữa", 0, minimapCalls.get())
        // Phải bấm đúng tâm mẫu INTERACT_KEY (0.69, 0.53) và ANCIENT_TREE (0.71, 0.54)
        assertTrue(percentTaps.any { abs(it.first - 0.69f) < 0.01f && abs(it.second - 0.53f) < 0.01f })
        assertTrue(percentTaps.any { abs(it.first - 0.71f) < 0.01f && abs(it.second - 0.54f) < 0.01f })
        // Phải chặn cứng hàng Nguyên Thạch (y=0.60) và bấm hàng Nhựa Cô Đặc (~0.346)
        assertFalse("Không được bấm vào hàng Nguyên Thạch (y=0.60)", percentTaps.any { abs(it.second - 0.60f) < 0.03f })
        assertTrue("Phải bấm đúng hàng Nhựa Cô Đặc an toàn", percentTaps.any { abs(it.second - 0.346f) < 0.05f })
        assertNotNull(logs.firstOrNull { it.contains("Chặn cứng Nguyên Thạch") })
    }
}
