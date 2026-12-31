package com.genshin.bot

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** Khung ROI chuẩn hóa [0f..1f] trên màn hình để cắt ảnh cục bộ. */
data class VisionRoi(
    val leftPct: Float,
    val topPct: Float,
    val rightPct: Float,
    val bottomPct: Float
) {
    fun clamped(): VisionRoi {
        val l = (if (leftPct.isFinite()) leftPct else 0f).coerceIn(0f, 0.98f)
        val t = (if (topPct.isFinite()) topPct else 0f).coerceIn(0f, 0.98f)
        val r = (if (rightPct.isFinite()) rightPct else 1f).coerceIn(l + 0.02f, 1f)
        val b = (if (bottomPct.isFinite()) bottomPct else 1f).coerceIn(t + 0.02f, 1f)
        return VisionRoi(l, t, r, b)
    }

    fun toScreenPercent(xInRoi: Int, yInRoi: Int, roiWidthPx: Int, roiHeightPx: Int): Pair<Float, Float> {
        val c = clamped()
        val safeW = roiWidthPx.coerceAtLeast(1).toFloat()
        val safeH = roiHeightPx.coerceAtLeast(1).toFloat()
        val rx = (xInRoi.toFloat() / safeW).coerceIn(0f, 1f)
        val ry = (yInRoi.toFloat() / safeH).coerceIn(0f, 1f)
        val sx = (c.leftPct + rx * (c.rightPct - c.leftPct)).coerceIn(ButtonCoordsStore.MIN_PCT, ButtonCoordsStore.MAX_PCT)
        val sy = (c.topPct + ry * (c.bottomPct - c.topPct)).coerceIn(ButtonCoordsStore.MIN_PCT, ButtonCoordsStore.MAX_PCT)
        return sx to sy
    }

    companion object {
        fun around(centerXPct: Float, centerYPct: Float, halfWidthPct: Float, halfHeightPct: Float): VisionRoi {
            val cx = (if (centerXPct.isFinite()) centerXPct else 0.5f).coerceIn(0f, 1f)
            val cy = (if (centerYPct.isFinite()) centerYPct else 0.5f).coerceIn(0f, 1f)
            return VisionRoi(
                leftPct = (cx - halfWidthPct).coerceIn(0f, 0.96f),
                topPct = (cy - halfHeightPct).coerceIn(0f, 0.96f),
                rightPct = (cx + halfWidthPct).coerceIn(0.04f, 1f),
                bottomPct = (cy + halfHeightPct).coerceIn(0.04f, 1f)
            ).clamped()
        }
    }
}

/** Khối chữ + bounding box thuần Kotlin (không phụ thuộc android.graphics.Rect để chạy JUnit thuần). */
data class VisionTextBox(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val width: Int get() = (right - left).coerceAtLeast(1)
    val height: Int get() = (bottom - top).coerceAtLeast(1)
}

data class ResinRowSelection(
    val xPct: Float,
    val yPct: Float,
    val matchedLabel: String,
    val usedMode: DomainClaimMode = DomainClaimMode.MANUAL,
    val cascadedFrom: DomainClaimMode? = null
)

enum class VisionAlertType {
    INVENTORY_FULL,
    CHALLENGE_FAILED,
    RECONNECTING
}

data class VisionAlertMatch(
    val type: VisionAlertType,
    val matchedText: String
)

/**
 * Bộ khớp từ khóa OCR thuần Kotlin cho Bí cảnh & Cổ Thụ Hóa Thạch (tiếng Việt không dấu + tiếng Anh).
 * Tích hợp chốt chặn tuyệt đối Nguyên Thạch / Primogem trên từng hàng và hộp thoại xác nhận phụ.
 */
object VisionTextMatcher {

    val RESIN_KEYWORDS: Map<DomainClaimMode, List<String>> = mapOf(
        DomainClaimMode.ORIGINAL to listOf("nhua nguyen chat", "original resin", "dung 20", "dung 40"),
        DomainClaimMode.CONDENSED to listOf("nhua co dac", "co dac", "condensed resin"),
        DomainClaimMode.FRAGILE to listOf("nhua de vo", "de vo", "fragile resin"),
        DomainClaimMode.TRANSIENT to listOf("nhua khoanh khac", "khoanh khac", "transient resin")
    )

    // Chỉ chặn khi dòng chứa Nguyên Thạch / Primogem; KHÔNG chặn số "60" đứng lẻ (vì Dễ Vỡ / Khoảnh Khắc hồi 60 Nhựa).
    val BLOCKED_PRIMOGEM: List<String> = listOf(
        "nguyen thach",
        "primogem",
        "60 nguyen thach",
        "60 primogem"
    )

    val TOP_BANNER_KEYWORDS: List<String> = listOf(
        "hoan thanh khieu chien",
        "khieu chien thanh cong",
        "challenge completed",
        "domain cleared"
    )

    private val TOP_BANNER_EXCLUDED: List<String> = listOf(
        "bat dau",
        "that bai",
        "challenge failed",
        "challenge start"
    )

    val LEFT_OBJECTIVE_KEYWORDS: List<String> = listOf(
        "nhan bau vat",
        "co thu hoa thach",
        "tu dong roi khoi",
        "dong sau"
    )

    val INTERACT_KEY_KEYWORDS: List<String> = listOf(
        "bat dau",
        "khoi dong",
        "start"
    )

    val INTERACT_TREE_KEYWORDS: List<String> = listOf(
        "nhan bau vat",
        "co thu",
        "claim"
    )

    val CONFIRM_KEYWORDS: List<String> = listOf(
        "xac nhan",
        "confirm"
    )

    val RETRY_KEYWORDS: List<String> = listOf(
        "tiep tuc",
        "khieu chien lai",
        "continue"
    )

    val INVENTORY_FULL_KEYWORDS: List<String> = listOf(
        "tui do da day",
        "thanh di vat da day",
        "da dat gioi han",
        "khong the nhan them",
        "inventory full",
        "artifact inventory is full"
    )

    val CHALLENGE_FAILED_KEYWORDS: List<String> = listOf(
        "khieu chien that bai",
        "that bai",
        "challenge failed",
        "hoi sinh"
    )

    val RECONNECTING_KEYWORDS: List<String> = listOf(
        "tai ket noi",
        "mat ket noi",
        "reconnecting"
    )

    private val USE_BUTTON_KEYWORDS: List<String> = listOf(
        "dung",
        "su dung",
        "use"
    )

    private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")

    /** Chuẩn hóa NFD bỏ dấu tiếng Việt, đổi đ/Đ -> d, chữ thường, gộp khoảng trắng đơn. */
    fun normalizeText(raw: String): String {
        if (raw.isBlank()) return ""
        val nfd = Normalizer.normalize(raw, Normalizer.Form.NFD)
        val sb = StringBuilder(nfd.length)
        for (ch in nfd) {
            val type = Character.getType(ch)
            if (type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt()) {
                continue
            }
            when (ch) {
                'đ', 'Đ' -> sb.append('d')
                else -> sb.append(ch.lowercaseChar())
            }
        }
        return sb.toString()
            .lowercase(Locale.ROOT)
            .replace(NON_ALNUM_REGEX, " ")
            .trim()
    }

    fun isBlockedPrimogem(rawText: String): Boolean {
        val norm = normalizeText(rawText)
        if (norm.isEmpty()) return false
        return BLOCKED_PRIMOGEM.any { norm.contains(it) }
    }

    fun matchesResinMode(rawText: String, mode: DomainClaimMode): Boolean {
        if (mode == DomainClaimMode.MANUAL) return false
        val keywords = RESIN_KEYWORDS[mode] ?: return false
        val norm = normalizeText(rawText)
        if (norm.isEmpty() || BLOCKED_PRIMOGEM.any { norm.contains(it) }) return false
        return keywords.any { norm.contains(it) }
    }

    fun matchTopBannerClear(rawText: String): String? {
        val norm = normalizeText(rawText)
        if (norm.isEmpty()) return null
        if (TOP_BANNER_EXCLUDED.any { norm.contains(it) }) return null
        return if (TOP_BANNER_KEYWORDS.any { norm.contains(it) }) rawText.trim() else null
    }

    fun matchLeftObjectiveClear(rawText: String): String? {
        val norm = normalizeText(rawText)
        if (norm.isEmpty()) return null
        return if (LEFT_OBJECTIVE_KEYWORDS.any { norm.contains(it) }) rawText.trim() else null
    }

    fun findDomainClearedText(topBannerBoxes: List<VisionTextBox>, leftObjectiveBoxes: List<VisionTextBox>): String? {
        for (box in topBannerBoxes) {
            matchTopBannerClear(box.text)?.let { return it }
        }
        if (topBannerBoxes.size > 1) {
            val joined = topBannerBoxes.joinToString(" ") { it.text }
            matchTopBannerClear(joined)?.let { return it }
        }
        for (box in leftObjectiveBoxes) {
            matchLeftObjectiveClear(box.text)?.let { return it }
        }
        if (leftObjectiveBoxes.size > 1) {
            val joined = leftObjectiveBoxes.joinToString(" ") { it.text }
            matchLeftObjectiveClear(joined)?.let { return it }
        }
        return null
    }

    fun matchesInteractKey(boxes: List<VisionTextBox>): String? =
        firstMatchingText(boxes, INTERACT_KEY_KEYWORDS)

    fun matchesInteractTree(boxes: List<VisionTextBox>): String? =
        firstMatchingText(boxes, INTERACT_TREE_KEYWORDS)

    fun matchesRetryContinue(boxes: List<VisionTextBox>): String? =
        firstMatchingText(boxes, RETRY_KEYWORDS)

    fun matchesInventoryFull(boxes: List<VisionTextBox>): String? =
        firstMatchingText(boxes, INVENTORY_FULL_KEYWORDS)

    fun matchesChallengeFailed(boxes: List<VisionTextBox>): String? =
        firstMatchingText(boxes, CHALLENGE_FAILED_KEYWORDS)

    fun matchesReconnecting(boxes: List<VisionTextBox>): String? =
        firstMatchingText(boxes, RECONNECTING_KEYWORDS)

    /** Quét ngoại lệ AFK theo thứ tự ưu tiên: Mất kết nối -> Khiêu chiến thất bại -> Túi Thánh Di Vật đầy. */
    fun detectAlert(
        boxes: List<VisionTextBox>,
        checkInventoryFull: Boolean = true
    ): VisionAlertMatch? {
        if (boxes.isEmpty()) return null
        matchesReconnecting(boxes)?.let { return VisionAlertMatch(VisionAlertType.RECONNECTING, it) }
        matchesChallengeFailed(boxes)?.let { return VisionAlertMatch(VisionAlertType.CHALLENGE_FAILED, it) }
        if (checkInventoryFull) {
            matchesInventoryFull(boxes)?.let { return VisionAlertMatch(VisionAlertType.INVENTORY_FULL, it) }
        }
        return null
    }

    private fun firstMatchingText(boxes: List<VisionTextBox>, keywords: List<String>): String? {
        for (box in boxes) {
            val norm = normalizeText(box.text)
            if (norm.isNotEmpty() && keywords.any { norm.contains(it) }) {
                return box.text.trim()
            }
        }
        if (boxes.size > 1) {
            val joined = boxes.joinToString(" ") { it.text }
            val norm = normalizeText(joined)
            if (norm.isNotEmpty() && keywords.any { norm.contains(it) }) {
                return joined.trim()
            }
        }
        return null
    }

    /**
     * Chọn tọa độ nút `Dùng` cùng trục Y với hàng khớp [mode] trong `RESIN_POPUP`.
     * Trả về `null` nếu không tìm thấy loại nhựa hoặc nếu hàng đó chứa từ khóa [BLOCKED_PRIMOGEM].
     */
    fun selectSafeResinUsePoint(
        mode: DomainClaimMode,
        boxes: List<VisionTextBox>,
        roiWidthPx: Int,
        roiHeightPx: Int,
        popupRoi: VisionRoi = DomainVisionRois.RESIN_POPUP
    ): ResinRowSelection? {
        if (mode == DomainClaimMode.MANUAL || boxes.isEmpty() || roiWidthPx <= 0 || roiHeightPx <= 0) {
            return null
        }
        val keywords = RESIN_KEYWORDS[mode] ?: return null

        for (anchor in boxes) {
            val anchorNorm = normalizeText(anchor.text)
            if (anchorNorm.isEmpty() || !keywords.any { anchorNorm.contains(it) }) continue

            val rowTolPx = maxOf(anchor.height, (roiHeightPx * 0.09f).toInt(), 16)
            val sameRow = boxes.filter { abs(it.centerY - anchor.centerY) <= rowTolPx }

            val rowHasPrimogem = sameRow.any { isBlockedPrimogem(it.text) } ||
                isBlockedPrimogem(sameRow.joinToString(" ") { it.text })
            if (rowHasPrimogem) {
                continue
            }

            val useBtnBox = sameRow
                .filter { it !== anchor && it.centerX > anchor.centerX }
                .firstOrNull { candidate ->
                    val cNorm = normalizeText(candidate.text)
                    USE_BUTTON_KEYWORDS.any { kw -> cNorm == kw || cNorm.contains(kw) }
                }

            val targetXInRoi = useBtnBox?.centerX ?: (roiWidthPx * DEFAULT_POPUP_USE_BTN_X_RATIO).toInt()
            val targetYInRoi = useBtnBox?.centerY ?: anchor.centerY
            val (xPct, yPct) = popupRoi.toScreenPercent(targetXInRoi, targetYInRoi, roiWidthPx, roiHeightPx)
            return ResinRowSelection(
                xPct = xPct,
                yPct = yPct,
                matchedLabel = anchor.text.trim(),
                usedMode = mode
            )
        }
        return null
    }

    /**
     * Chọn tọa độ nút `Dùng` hỗ trợ Xả nhựa nối tiếp (Resin Cascade):
     * - Khi [cascadeEnabled] == false: chỉ thử đúng [primaryMode].
     * - Khi [cascadeEnabled] == true: thử [primaryMode] trước, nếu hết thì thử tiếp theo [cascadePreset]
     *   (tuyệt đối không tự thêm [DomainClaimMode.FRAGILE] và luôn chặn cứng mọi hàng Nguyên Thạch / Primogem).
     */
    fun selectSafeResinCascadeUsePoint(
        primaryMode: DomainClaimMode,
        cascadeEnabled: Boolean,
        cascadePreset: ResinCascadePreset,
        boxes: List<VisionTextBox>,
        roiWidthPx: Int,
        roiHeightPx: Int,
        popupRoi: VisionRoi = DomainVisionRois.RESIN_POPUP
    ): ResinRowSelection? {
        if (primaryMode == DomainClaimMode.MANUAL || boxes.isEmpty() || roiWidthPx <= 0 || roiHeightPx <= 0) {
            return null
        }
        val candidates = ArrayList<DomainClaimMode>(4)
        candidates.add(primaryMode)
        if (cascadeEnabled) {
            for (fallback in cascadePreset.fallbackOrder) {
                if (fallback != DomainClaimMode.FRAGILE &&
                    fallback != DomainClaimMode.MANUAL &&
                    fallback !in candidates
                ) {
                    candidates.add(fallback)
                }
            }
        }
        for (candidate in candidates) {
            val hit = selectSafeResinUsePoint(
                mode = candidate,
                boxes = boxes,
                roiWidthPx = roiWidthPx,
                roiHeightPx = roiHeightPx,
                popupRoi = popupRoi
            )
            if (hit != null) {
                return hit.copy(
                    usedMode = candidate,
                    cascadedFrom = if (candidate != primaryMode) primaryMode else null
                )
            }
        }
        return null
    }

    /**
     * Tìm tọa độ nút `Xác nhận` / `Confirm` trên popup xác nhận phụ (nếu có).
     * Nếu toàn bộ popup có nhắc tới Nguyên Thạch / Primogem thì chặn cứng trả `null`.
     */
    fun findSafeConfirmPoint(
        boxes: List<VisionTextBox>,
        roiWidthPx: Int,
        roiHeightPx: Int,
        popupRoi: VisionRoi = DomainVisionRois.RESIN_POPUP
    ): Pair<Float, Float>? {
        if (boxes.isEmpty() || roiWidthPx <= 0 || roiHeightPx <= 0) return null
        if (boxes.any { isBlockedPrimogem(it.text) } || isBlockedPrimogem(boxes.joinToString(" ") { it.text })) {
            return null
        }
        val confirmBox = boxes.firstOrNull { box ->
            val norm = normalizeText(box.text)
            CONFIRM_KEYWORDS.any { norm.contains(it) }
        } ?: return null
        return popupRoi.toScreenPercent(confirmBox.centerX, confirmBox.centerY, roiWidthPx, roiHeightPx)
    }

    private const val DEFAULT_POPUP_USE_BTN_X_RATIO = 0.77f
}

/**
 * Bộ xác nhận liên tiếp (debounce N khung hình liên tục, mặc định 2 lần cách nhau 250-300ms)
 * trước khi cho phép bật `domainCleared = true`, chống 1 khung hình đọc nhầm cắt ngang combo.
 */
class DomainClearDebouncer(
    private val requiredConsecutiveFrames: Int = DEFAULT_REQUIRED_FRAMES
) {
    private val targetHits = requiredConsecutiveFrames.coerceAtLeast(1)

    var consecutiveHits: Int = 0
        private set

    var lastCandidateText: String? = null
        private set

    fun onMatchedText(matchedText: String?): String? {
        val clean = matchedText?.trim()?.takeIf { it.isNotEmpty() }
        if (clean == null) {
            consecutiveHits = 0
            lastCandidateText = null
            return null
        }
        consecutiveHits++
        lastCandidateText = clean
        return if (consecutiveHits >= targetHits) clean else null
    }

    fun onFrame(topBannerBoxes: List<VisionTextBox>, leftObjectiveBoxes: List<VisionTextBox>): String? =
        onMatchedText(VisionTextMatcher.findDomainClearedText(topBannerBoxes, leftObjectiveBoxes))

    fun reset() {
        consecutiveHits = 0
        lastCandidateText = null
    }

    companion object {
        const val DEFAULT_REQUIRED_FRAMES = 2
    }
}

/** Định nghĩa các khung ROI chuẩn cho chế độ Đôi mắt (Full Auto). */
object DomainVisionRois {
    val TOP_BANNER = VisionRoi(0.16f, 0.08f, 0.84f, 0.40f)
    val LEFT_OBJECTIVE = VisionRoi(0.01f, 0.24f, 0.34f, 0.54f)
    val RESIN_POPUP = VisionRoi(0.20f, 0.22f, 0.80f, 0.78f)
    val MINIMAP = VisionRoi(0.03f, 0.03f, 0.16f, 0.24f)

    const val DYNAMIC_HALF_W = 0.16f
    const val DYNAMIC_HALF_H = 0.08f

    fun interactRoi(interactXPct: Float, interactYPct: Float): VisionRoi =
        VisionRoi.around(interactXPct, interactYPct, DYNAMIC_HALF_W, DYNAMIC_HALF_H)

    fun retryRoi(retryXPct: Float, retryYPct: Float): VisionRoi =
        VisionRoi.around(retryXPct, retryYPct, DYNAMIC_HALF_W, DYNAMIC_HALF_H)
}
