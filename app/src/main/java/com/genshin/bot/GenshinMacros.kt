package com.genshin.bot

import android.content.Context

enum class MacroSection(val title: String) {
    DIALOG_AND_COLLECT("Hội thoại & Nhặt"),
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
            COLLECT_TAP -> {
                val (ix, iy) = ButtonCoordsStore.get(context, BotButton.INTERACT)
                listOf(TapStep(ix, iy, 260L, 110L))
            }
            WOOD_HIT_3 -> {
                val (ax, ay) = ButtonCoordsStore.get(context, BotButton.ATTACK)
                WoodcuttingConfig(attackBtnX = ax, attackBtnY = ay, useGadgetInstead = false).toSteps()
            }
            WOOD_GADGET -> {
                val (gx, gy) = ButtonCoordsStore.get(context, BotButton.GADGET)
                WoodcuttingConfig(gadgetBtnX = gx, gadgetBtnY = gy, useGadgetInstead = true).toSteps()
            }
            else -> steps
        }
    }
}