package com.genshin.bot

/**
 * Ánh xạ 3 ô nhân vật dự bị trên Mobile (UI_1, UI_2, UI_3) và chuẩn hóa timing đổi nhân vật
 * chống lệch pha trên Android / HyperOS:
 * - Quy tắc danh sách 3 ô dự bị:
 *   - `targetSlot < activeSlot`: bấm `UI_targetSlot` (1..3).
 *   - `targetSlot > activeSlot`: bấm `UI_(targetSlot - 1)` (1..3).
 * - Khóa thời gian hồi đổi nhân vật Mobile: tối thiểu `1000ms` giữa 2 lần đổi Slot.
 * - Thời gian chờ ổn định sau đổi nhân vật (`swapSettleMs`): mặc định `290ms` (dải chuẩn `260–320ms`),
 *   cộng bù người dùng `switchDelayOffsetMs` (`-100ms..+400ms`).
 * - Thời lượng chạm nút chuẩn HyperOS: `55–70ms` dứt khoát.
 */
object MobilePartySlotMapper {

    const val MOBILE_SWAP_COOLDOWN_MS = 1_000L
    const val MIN_SWAP_SETTLE_MS = 260L
    const val DEFAULT_SWAP_SETTLE_MS = 290L
    const val MAX_SWAP_SETTLE_MS = 320L

    const val MIN_SWAP_OFFSET_MS = -100L
    const val MAX_SWAP_OFFSET_MS = 400L
    const val DEFAULT_SWAP_OFFSET_MS = 0L

    const val HYPEROS_TAP_MIN_MS = 55L
    const val HYPEROS_TAP_MAX_MS = 70L
    const val HYPEROS_TAP_DEFAULT_MS = 62L

    fun uiSlotIndex(activeSlot: Int, targetSlot: Int): Int? {
        if (activeSlot !in 1..4 || targetSlot !in 1..4 || targetSlot == activeSlot) return null
        return if (targetSlot < activeSlot) targetSlot else targetSlot - 1
    }

    fun buttonForUiIndex(uiIndex: Int): BotButton? = when (uiIndex) {
        1 -> BotButton.SLOT_1
        2 -> BotButton.SLOT_2
        3 -> BotButton.SLOT_3
        else -> null
    }

    fun slotButtonFor(activeSlot: Int, targetSlot: Int): BotButton? =
        uiSlotIndex(activeSlot, targetSlot)?.let { buttonForUiIndex(it) }

    fun isSwitchButton(button: BotButton): Boolean =
        button == BotButton.SLOT_1 || button == BotButton.SLOT_2 || button == BotButton.SLOT_3

    fun reserveSlotNumber(button: BotButton): Int? = when (button) {
        BotButton.SLOT_1 -> 1
        BotButton.SLOT_2 -> 2
        BotButton.SLOT_3 -> 3
        else -> null
    }

    fun uiLabel(button: BotButton): String? = when (button) {
        BotButton.SLOT_1 -> "UI_1"
        BotButton.SLOT_2 -> "UI_2"
        BotButton.SLOT_3 -> "UI_3"
        else -> null
    }

    fun nextActiveSlot(activeSlot: Int, button: BotButton): Int {
        val safeActive = activeSlot.coerceIn(1, 4)
        val uiIdx = reserveSlotNumber(button) ?: return safeActive
        return if (uiIdx < safeActive) uiIdx else uiIdx + 1
    }

    fun clampSwapOffsetMs(rawOffsetMs: Long): Long =
        rawOffsetMs.coerceIn(MIN_SWAP_OFFSET_MS, MAX_SWAP_OFFSET_MS)

    /** Tính thời gian chờ ổn định sau khi bấm đổi nhân vật (đã cộng `switchDelayOffsetMs`). */
    fun computeEffectiveSwapSettleMs(
        baseSettleMs: Long = DEFAULT_SWAP_SETTLE_MS,
        userOffsetMs: Long = DEFAULT_SWAP_OFFSET_MS
    ): Long {
        val safeBase = baseSettleMs.coerceAtLeast(MIN_SWAP_SETTLE_MS)
        val safeOffset = clampSwapOffsetMs(userOffsetMs)
        return (safeBase + safeOffset).coerceAtLeast(160L)
    }

    /**
     * Tính khoảng chờ bù bắt buộc trước lần đổi nhân vật tiếp theo để đảm bảo khoảng cách
     * giữa 2 lần đổi nhân vật luôn >= [minCooldownMs] (mặc định 1000ms chuẩn Mobile).
     */
    fun computeRemainingSwapCooldownMs(
        lastSwitchAtMs: Long,
        nowMs: Long,
        minCooldownMs: Long = MOBILE_SWAP_COOLDOWN_MS
    ): Long {
        if (lastSwitchAtMs <= 0L) return 0L
        val elapsed = (nowMs - lastSwitchAtMs).coerceAtLeast(0L)
        return (minCooldownMs - elapsed).coerceAtLeast(0L)
    }

    /** Định dạng Mini-log đổi nhân vật rõ: Slot hiện tại -> Slot mới, nút dự bị số mấy, chuỗi E/Q sắp chạy. */
    fun formatDetailedSwitchLog(
        fromSlot: Int,
        toSlot: Int,
        uiButton: BotButton,
        actorName: String,
        upcomingTokens: String
    ): String {
        val uiTag = uiLabel(uiButton) ?: uiButton.shortLabel
        val reserveNum = reserveSlotNumber(uiButton)
        val reserveTag = if (reserveNum != null) "Dự bị #$reserveNum ($uiTag)" else uiTag
        val charLabel = actorName.ifBlank { "NV$toSlot" }
        return if (upcomingTokens.isBlank()) {
            "[Slot $fromSlot -> $toSlot | $reserveTag] $charLabel"
        } else {
            "[Slot $fromSlot -> $toSlot | $reserveTag] $charLabel: $upcomingTokens"
        }
    }
}
