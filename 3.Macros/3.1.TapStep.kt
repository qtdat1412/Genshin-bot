package com.genshin.bot

data class TapStep(
    val xPct: Float,
    val yPct: Float,
    val delayMs: Long,
    val jitterMs: Long = 160L
) {
    init {
        require(xPct in 0f..1f) { "xPct phải nằm trong 0f..1f (hiện tại: $xPct)" }
        require(yPct in 0f..1f) { "yPct phải nằm trong 0f..1f (hiện tại: $yPct)" }
        require(delayMs >= 0L) { "delayMs không được âm (hiện tại: $delayMs)" }
        require(jitterMs >= 0L) { "jitterMs không được âm (hiện tại: $jitterMs)" }
    }
}