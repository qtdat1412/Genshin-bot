package com.genshin.bot

data class WoodcuttingConfig(
    val attackBtnX: Float = 0.795f,
    val attackBtnY: Float = 0.77f,
    val gadgetBtnX: Float = 0.33f,
    val gadgetBtnY: Float = 0.895f,
    val hitsPerTree: Int = 3,
    val hitDelayMs: Long = 520L,
    val jitterMs: Long = 140L,
    val cycleCooldownMs: Long = 1800L,
    val useGadgetInstead: Boolean = false
) {
    fun toSteps(): List<TapStep> {
        if (useGadgetInstead) {
            return listOf(
                TapStep(
                    xPct = gadgetBtnX,
                    yPct = gadgetBtnY,
                    delayMs = 250L,
                    jitterMs = jitterMs
                )
            )
        }
        val hits = hitsPerTree.coerceAtLeast(1)
        return List(hits) { idx ->
            TapStep(
                xPct = attackBtnX,
                yPct = attackBtnY,
                delayMs = if (idx == hits - 1) cycleCooldownMs else hitDelayMs,
                jitterMs = jitterMs
            )
        }
    }
}