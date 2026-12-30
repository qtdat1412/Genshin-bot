package com.genshin.bot

enum class DomainWatchdogPhase(
    val label: String,
    val defaultTimeoutMs: Long
) {
    WALK_TO_KEY("Chạy ra chìa", 9_000L),
    COMBAT("Đang đánh combo", 180_000L),
    ALIGN_AND_WALK_TO_TREE("Xoay camera / chạy về Cổ Thụ", 10_000L),
    WAIT_TREE_POPUP("Chờ bảng Cổ Thụ", 6_000L),
    WAIT_NEXT_RUN_LOADING("Chờ loading ván mới", 15_000L)
}

sealed class WatchdogDecision {
    data object Continue : WatchdogDecision()
    data class AttemptRecovery(
        val phase: DomainWatchdogPhase,
        val attemptNumber: Int,
        val reason: String
    ) : WatchdogDecision()

    data class StopStuck(
        val phase: DomainWatchdogPhase,
        val elapsedMs: Long,
        val reason: String
    ) : WatchdogDecision()
}

/**
 * Giám sát thời gian từng pha Full Auto để chống kẹt vòng lặp vô hạn.
 * Cho phép tối đa [maxRecoveryPerPhase] bước cứu hộ nhẹ mỗi pha; quá ngưỡng thì dừng an toàn và ghi rõ pha kẹt.
 */
class DomainWatchdog(
    private val timeoutsMs: Map<DomainWatchdogPhase, Long> = emptyMap(),
    private val maxRecoveryPerPhase: Int = MAX_RECOVERY_PER_PHASE
) {
    var currentPhase: DomainWatchdogPhase? = null
        private set

    private var phaseStartedAtMs: Long = 0L
    private val recoveryCounts = HashMap<DomainWatchdogPhase, Int>()

    fun beginPhase(phase: DomainWatchdogPhase, nowMs: Long) {
        currentPhase = phase
        phaseStartedAtMs = nowMs
        recoveryCounts[phase] = 0
    }

    fun reset() {
        currentPhase = null
        phaseStartedAtMs = 0L
        recoveryCounts.clear()
    }

    fun timeoutFor(phase: DomainWatchdogPhase): Long =
        (timeoutsMs[phase] ?: phase.defaultTimeoutMs).coerceAtLeast(500L)

    fun elapsedInCurrentPhase(nowMs: Long): Long {
        if (currentPhase == null) return 0L
        return (nowMs - phaseStartedAtMs).coerceAtLeast(0L)
    }

    fun recoveryCount(phase: DomainWatchdogPhase): Int = recoveryCounts[phase] ?: 0

    /** Đánh giá theo thời gian hiện tại của pha đang chạy. */
    fun checkCurrentPhase(nowMs: Long): WatchdogDecision {
        val phase = currentPhase ?: return WatchdogDecision.Continue
        val elapsed = elapsedInCurrentPhase(nowMs)
        val limit = timeoutFor(phase)
        if (elapsed < limit) return WatchdogDecision.Continue
        return requestRecoveryOrStop(phase, nowMs, "quá ${limit / 1000}s")
    }

    /**
     * Gọi khi một pha không tiến triển (timeout cục bộ hoặc không thấy mục tiêu).
     * Trả về [WatchdogDecision.AttemptRecovery] tối đa [maxRecoveryPerPhase] lần (mặc định 1),
     * lần sau trả [WatchdogDecision.StopStuck].
     */
    fun requestRecoveryOrStop(
        phase: DomainWatchdogPhase,
        nowMs: Long,
        detail: String = "không tiến triển"
    ): WatchdogDecision {
        if (currentPhase != phase) {
            beginPhase(phase, nowMs)
        }
        val elapsed = elapsedInCurrentPhase(nowMs)
        val used = recoveryCounts[phase] ?: 0
        if (used < maxRecoveryPerPhase.coerceAtLeast(0)) {
            val nextAttempt = used + 1
            recoveryCounts[phase] = nextAttempt
            phaseStartedAtMs = nowMs
            return WatchdogDecision.AttemptRecovery(
                phase = phase,
                attemptNumber = nextAttempt,
                reason = "Watchdog: pha '${phase.label}' $detail — thử cứu hộ nhẹ #$nextAttempt"
            )
        }
        return WatchdogDecision.StopStuck(
            phase = phase,
            elapsedMs = elapsed,
            reason = "Watchdog: kẹt ở pha '${phase.label}' ($detail) — dừng an toàn"
        )
    }

    companion object {
        const val MAX_RECOVERY_PER_PHASE = 1
    }
}
