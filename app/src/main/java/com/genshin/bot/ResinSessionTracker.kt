package com.genshin.bot

enum class ResinCostMode(val costPerRun: Int, val label: String, val shortLabel: String) {
    ORIGINAL_20(20, "Nhựa Nguyên Chất (20)", "20 Nhựa"),
    CONDENSED_40(40, "Nhựa Cô Đặc (40)", "40 Nhựa")
}

data class ResinBudgetConfig(
    val enabled: Boolean = false,
    val costMode: ResinCostMode = ResinCostMode.ORIGINAL_20,
    val availableResin: Int = DEFAULT_AVAILABLE_RESIN
) {
    val safeAvailableResin: Int get() = availableResin.coerceIn(0, MAX_AVAILABLE_RESIN)

    val plannedRuns: Int get() = safeAvailableResin / costMode.costPerRun

    fun sanitized(): ResinBudgetConfig = copy(availableResin = safeAvailableResin)

    fun remainingRuns(completedRuns: Int): Int {
        return (plannedRuns - completedRuns.coerceAtLeast(0)).coerceAtLeast(0)
    }

    fun remainingResin(completedRuns: Int): Int {
        val used = completedRuns.coerceAtLeast(0) * costMode.costPerRun
        return (safeAvailableResin - used).coerceAtLeast(0)
    }

    fun checkResinStop(completedRuns: Int): String? {
        if (!enabled) return null
        val target = plannedRuns
        if (target <= 0) {
            return "Không đủ Nhựa ($safeAvailableResin/${costMode.costPerRun}) — tự dừng"
        }
        val done = completedRuns.coerceAtLeast(0)
        if (done >= target) {
            return "Tự dừng: hết Nhựa ($done/$target lượt, ${costMode.costPerRun}/lượt)"
        }
        return null
    }

    fun shortLabel(): String {
        if (!enabled) return "Tắt"
        return "$safeAvailableResin Nhựa (${costMode.costPerRun}/lượt = $plannedRuns lượt)"
    }

    companion object {
        const val DEFAULT_AVAILABLE_RESIN = 160
        const val MAX_AVAILABLE_RESIN = 2_000
        val DEFAULT = ResinBudgetConfig()
    }
}

data class SessionLiveSnapshot(
    val state: BotRunState = BotRunState.IDLE,
    val modeLabel: String = "Chưa chạy",
    val elapsedMs: Long = 0L,
    val completedLoops: Int = 0,
    val burstCheckTotal: Int = 0,
    val burstCheckValid: Int = 0,
    val burstCheckReady: Int = 0,
    val resinBudget: ResinBudgetConfig = ResinBudgetConfig.DEFAULT,
    val batteryReading: BatteryReading? = null,
    val thermalState: ThermalGuardState = ThermalGuardState.NORMAL,
    val resinClaimsCompleted: Int = completedLoops
) {
    val burstRecognitionRatePct: Int
        get() = if (burstCheckTotal <= 0) 0 else ((burstCheckValid * 100) / burstCheckTotal).coerceIn(0, 100)

    fun formatCompactSummary(): String {
        val elapsedStr = BotSessionController.formatDuration(elapsedMs)
        val qPart = if (burstCheckTotal > 0) " • Soi Q: $burstRecognitionRatePct% ($burstCheckReady/$burstCheckTotal)" else ""
        val resinPart = if (resinBudget.enabled) {
            " • Nhựa còn: ${resinBudget.remainingResin(resinClaimsCompleted)} (${resinBudget.remainingRuns(resinClaimsCompleted)} lượt)"
        } else {
            ""
        }
        val tempPart = batteryReading?.let { " • ${it.shortLabel()}" } ?: ""
        return "Thời gian: $elapsedStr • Lượt: $completedLoops$qPart$resinPart$tempPart"
    }
}

object LiveSessionStatsHolder {
    @Volatile
    var snapshot: SessionLiveSnapshot = SessionLiveSnapshot()

    fun update(newSnapshot: SessionLiveSnapshot) {
        snapshot = newSnapshot
    }
}
