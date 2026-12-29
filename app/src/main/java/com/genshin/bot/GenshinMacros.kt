package com.genshin.bot

import android.content.Context

enum class MacroSection(val title: String) {
    DIALOG_AND_COLLECT("Hội thoại & Nhặt"),
    MULTI_TAP("Lặp chạm"),
    WOODCUTTING("Chặt gỗ"),
    RESIN_FARM("Xả nhựa")
}

enum class MacroMode(
    val label: String,
    val section: MacroSection,
    val subGroup: String,
    val loopDelayMs: Long,
    val steps: List<TapStep>
) {
    DIALOG_SKIP(
        label = "Bỏ qua hội thoại",
        section = MacroSection.DIALOG_AND_COLLECT,
        subGroup = "Hội thoại",
        loopDelayMs = 350L,
        steps = listOf(
            TapStep(0.76f, 0.72f, 220L, 90L),
            TapStep(0.76f, 0.58f, 220L, 90L)
        )
    ),
    COLLECT_TAP(
        label = "Nhặt / Tương tác",
        section = MacroSection.DIALOG_AND_COLLECT,
        subGroup = "Tương tác nhanh",
        loopDelayMs = 450L,
        steps = listOf(
            TapStep(0.73f, 0.52f, 260L, 110L)
        )
    ),
    MULTI_TAP(
        label = "Lặp chạm nhanh",
        section = MacroSection.MULTI_TAP,
        subGroup = "Chế tạo / Nấu ăn / Nhận thưởng",
        loopDelayMs = 40L,
        steps = MultiTapConfig().toSteps()
    ),
    WOOD_HIT_3(
        label = "Đánh thường (3 nhát)",
        section = MacroSection.WOODCUTTING,
        subGroup = "Kiểu chặt gỗ",
        loopDelayMs = 1500L,
        steps = WoodcuttingConfig(useGadgetInstead = false).toSteps()
    ),
    WOOD_GADGET(
        label = "Vương Thụ Chi Duệ",
        section = MacroSection.WOODCUTTING,
        subGroup = "Kiểu chặt gỗ",
        loopDelayMs = 15_500L,
        steps = WoodcuttingConfig(useGadgetInstead = true).toSteps()
    );

    fun resolveSteps(context: Context): List<TapStep> {
        return when (this) {
            DIALOG_SKIP -> SmartSkipLootStore.load(context).scaleSteps(steps)
            COLLECT_TAP -> {
                val (ix, iy) = ButtonCoordsStore.get(context, BotButton.INTERACT)
                SmartSkipLootStore.load(context).scaleSteps(listOf(TapStep(ix, iy, 260L, 110L)))
            }
            MULTI_TAP -> MultiTapStore.load(context).toSteps()
            WOOD_HIT_3 -> {
                val (ax, ay) = ButtonCoordsStore.get(context, BotButton.ATTACK)
                WoodcuttingConfig(attackBtnX = ax, attackBtnY = ay, useGadgetInstead = false).toSteps()
            }
            WOOD_GADGET -> {
                val (gx, gy) = ButtonCoordsStore.get(context, BotButton.GADGET)
                WoodcuttingConfig(gadgetBtnX = gx, gadgetBtnY = gy, useGadgetInstead = true).toSteps()
            }
        }
    }

    fun resolveLoopDelayMs(context: Context): Long {
        return when (this) {
            DIALOG_SKIP, COLLECT_TAP -> SmartSkipLootStore.load(context).scaleLoopDelay(loopDelayMs)
            MULTI_TAP -> 40L
            else -> loopDelayMs
        }
    }

    fun checkModeAutoStop(context: Context, completedLoops: Int): String? {
        return when (this) {
            DIALOG_SKIP, COLLECT_TAP -> SmartSkipLootStore.load(context).checkAutoStop(this, completedLoops)
            MULTI_TAP -> MultiTapStore.load(context).checkAutoStop(completedLoops)
            else -> null
        }
    }
}

/** Chuỗi chạm chuẩn khi vào Bí cảnh: đóng bảng "Địa Mạch Bất Thường" (2x tại 50%, 20%) & bấm T.Tác mở chìa (chờ 700ms). */
object DomainMacroSteps {
    fun buildLeyLineDismissSteps(): List<TapStep> = listOf(
        TapStep(
            xPct = ResinDomainConfig.DISMISS_POPUP_X,
            yPct = ResinDomainConfig.DISMISS_POPUP_Y,
            delayMs = ResinDomainConfig.DISMISS_POPUP_TAP_GAP_MS,
            jitterMs = 0L
        ),
        TapStep(
            xPct = ResinDomainConfig.DISMISS_POPUP_X,
            yPct = ResinDomainConfig.DISMISS_POPUP_Y,
            delayMs = ResinDomainConfig.DISMISS_POPUP_AFTER_WAIT_MS,
            jitterMs = 0L
        )
    )

    fun buildKeyInteractStep(
        xPct: Float = BotButton.INTERACT.defaultX,
        yPct: Float = BotButton.INTERACT.defaultY
    ): TapStep = TapStep(
        xPct = xPct,
        yPct = yPct,
        delayMs = ResinDomainConfig.AFTER_KEY_TAP_WAIT_MS,
        jitterMs = 0L
    )

    fun buildMavuikaMeltCombo(
        mapping: TeamSlotMapping = TeamSlotMapping.DEFAULT,
        mavuikaSpinHoldMs: Long = ResinDomainConfig.DEFAULT_MAVUIKA_SPIN_HOLD_MS
    ): List<ResinAction> = ResinDomainConfig.getCombo(ResinTeam.MAVUIKA, mapping, mavuikaSpinHoldMs)

    fun buildFlinsCombo(
        mapping: TeamSlotMapping = TeamSlotMapping.DEFAULT
    ): List<ResinAction> = ResinDomainConfig.getCombo(ResinTeam.FLINS, mapping)
}
