package com.genshin.bot

/**
 * Thống kê phiên Farm Bí cảnh / Xả nhựa trong bộ nhớ (thuần Kotlin, dễ test & reset).
 */
class FarmSessionStats {
    var completedRuns: Int = 0
        private set

    var totalRunDurationMs: Long = 0L
        private set

    var resin20Count: Int = 0
        private set

    var resin40Count: Int = 0
        private set

    var resin60Count: Int = 0
        private set

    var visionInterruptCount: Int = 0
        private set

    var lastStopReason: String? = null
        private set

    private var activeRunStartedAtMs: Long? = null

    val averageRunDurationMs: Long
        get() = if (completedRuns <= 0) 0L else totalRunDurationMs / completedRuns

    val totalEstimatedResin: Int
        get() = resin20Count * 20 + resin40Count * 40 + resin60Count * 60

    fun beginRun(nowMs: Long) {
        activeRunStartedAtMs = nowMs
    }

    fun recordRunCompleted(claimMode: DomainClaimMode, nowMs: Long) {
        completedRuns++
        val started = activeRunStartedAtMs
        if (started != null && nowMs >= started) {
            totalRunDurationMs += (nowMs - started)
        }
        activeRunStartedAtMs = nowMs
        when (claimMode) {
            DomainClaimMode.ORIGINAL -> resin20Count++
            DomainClaimMode.CONDENSED -> resin40Count++
            DomainClaimMode.FRAGILE, DomainClaimMode.TRANSIENT -> resin60Count++
            DomainClaimMode.MANUAL -> Unit
        }
    }

    fun recordVisionInterrupt() {
        visionInterruptCount++
    }

    fun recordStopReason(reason: String?) {
        val clean = reason?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            lastStopReason = clean
        }
        activeRunStartedAtMs = null
    }

    fun reset() {
        completedRuns = 0
        totalRunDurationMs = 0L
        resin20Count = 0
        resin40Count = 0
        resin60Count = 0
        visionInterruptCount = 0
        lastStopReason = null
        activeRunStartedAtMs = null
    }

    /** Một dòng tóm tắt Dark Matte gọn gàng (không emoji) để hiển thị ngay trong tab Xả nhựa. */
    fun formatOneLineSummary(): String {
        val avgSec = (averageRunDurationMs / 1_000L).coerceAtLeast(0L)
        val avgPart = if (completedRuns > 0 && avgSec > 0L) "${avgSec}s/ván" else "--"
        val resinBreakdown = buildList {
            if (resin20Count > 0) add("20x$resin20Count")
            if (resin40Count > 0) add("40x$resin40Count")
            if (resin60Count > 0) add("60x$resin60Count")
        }.joinToString("+")
        val resinPart = if (resinBreakdown.isNotEmpty()) {
            "${totalEstimatedResin}N ($resinBreakdown)"
        } else {
            "${totalEstimatedResin}N"
        }
        val stopPart = lastStopReason?.let { r ->
            val clipped = if (r.length <= 24) r else r.take(23) + "..."
            " • Dừng: $clipped"
        }.orEmpty()
        return "Ván: $completedRuns • TB: $avgPart • Nhựa: $resinPart • Mắt ngắt: $visionInterruptCount$stopPart"
    }
}
