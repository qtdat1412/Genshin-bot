package com.genshin.bot

enum class BotRunState {
    IDLE,
    RUNNING,
    PAUSED
}

data class AutoStopConfig(
    val maxLoops: Int = 0,
    val maxMinutes: Int = 0
) {
    val safeMaxLoops: Int get() = maxLoops.coerceAtLeast(0)
    val safeMaxMinutes: Int get() = maxMinutes.coerceAtLeast(0)
    val isEnabled: Boolean get() = safeMaxLoops > 0 || safeMaxMinutes > 0

    fun shortLabel(): String {
        val parts = mutableListOf<String>()
        if (safeMaxLoops > 0) parts.add("${safeMaxLoops} lượt")
        if (safeMaxMinutes > 0) parts.add("${safeMaxMinutes} phút")
        return if (parts.isEmpty()) "Không giới hạn" else parts.joinToString(" / ")
    }
}

class BotSessionController(
    private val maxLogLines: Int = 3,
    private val maxDiagnosticLines: Int = DEFAULT_DIAGNOSTIC_LOG_LINES
) {
    @Volatile
    var state: BotRunState = BotRunState.IDLE
        private set

    var loopCount: Int = 0
        private set

    var lagSpikeCount: Int = 0
        private set

    var retryCount: Int = 0
        private set

    var accessibilityLossCount: Int = 0
        private set

    var burstCheckTotal: Int = 0
        private set

    var burstCheckValid: Int = 0
        private set

    var burstCheckReady: Int = 0
        private set

    var autoStopConfig: AutoStopConfig = AutoStopConfig()
    var resinBudgetConfig: ResinBudgetConfig = ResinBudgetConfig.DEFAULT
    /** Khi bật tự nhận thưởng Bí cảnh, đếm lượt Nhựa theo số lần mở Cây Cổ Thụ thực tế thay vì số vòng combo. */
    var domainClaimCountOverride: Int? = null

    private var startedAtMs: Long = 0L
    private var pausedAtMs: Long = 0L
    private var accumulatedActiveMs: Long = 0L
    private var lastElapsedForLogMs: Long = 0L
    private val logLines = ArrayDeque<String>()
    private val diagnosticLogLines = ArrayDeque<String>()

    val isRunning: Boolean get() = state == BotRunState.RUNNING
    val isPaused: Boolean get() = state == BotRunState.PAUSED
    val isActive: Boolean get() = state != BotRunState.IDLE

    /** Số thứ tự của lượt sắp chạy. loopCount chỉ tăng khi một lượt đã chạy xong. */
    val nextLoopNumber: Int get() = loopCount + 1

    fun start(nowMs: Long, label: String) {
        state = BotRunState.RUNNING
        loopCount = 0
        lagSpikeCount = 0
        retryCount = 0
        accessibilityLossCount = 0
        burstCheckTotal = 0
        burstCheckValid = 0
        burstCheckReady = 0
        domainClaimCountOverride = null
        startedAtMs = nowMs
        pausedAtMs = 0L
        accumulatedActiveMs = 0L
        lastElapsedForLogMs = 0L
        appendLog("Bắt đầu: $label", elapsedOverrideMs = 0L)
    }

    fun pause(nowMs: Long): Boolean {
        if (state != BotRunState.RUNNING) return false
        accumulatedActiveMs += (nowMs - startedAtMs).coerceAtLeast(0L)
        pausedAtMs = nowMs
        state = BotRunState.PAUSED
        lastElapsedForLogMs = accumulatedActiveMs
        appendLog("Tạm dừng (#$loopCount)", elapsedOverrideMs = accumulatedActiveMs)
        return true
    }

    fun resume(nowMs: Long): Boolean {
        if (state != BotRunState.PAUSED) return false
        startedAtMs = nowMs
        pausedAtMs = 0L
        state = BotRunState.RUNNING
        lastElapsedForLogMs = accumulatedActiveMs
        appendLog("Tiếp tục chạy", elapsedOverrideMs = accumulatedActiveMs)
        return true
    }

    fun stop(nowMs: Long, reason: String? = null) {
        if (state == BotRunState.RUNNING) {
            accumulatedActiveMs += (nowMs - startedAtMs).coerceAtLeast(0L)
        }
        state = BotRunState.IDLE
        startedAtMs = 0L
        pausedAtMs = 0L
        lastElapsedForLogMs = accumulatedActiveMs
        if (!reason.isNullOrBlank()) {
            appendLog(reason, elapsedOverrideMs = accumulatedActiveMs)
        }
    }

    /** Gọi khi một lượt đã hoàn tất, để Tự dừng N lượt không cắt ngang lượt thứ N. */
    fun recordLoop(): Int {
        loopCount++
        return loopCount
    }

    fun recordLagSpike() {
        lagSpikeCount++
    }

    fun recordRetry() {
        retryCount++
    }

    fun recordAccessibilityLoss() {
        accessibilityLossCount++
    }

    fun recordBurstCheck(result: BurstCheckResult?) {
        burstCheckTotal++
        if (result != null) {
            burstCheckValid++
            if (result.ready) burstCheckReady++
        }
    }

    fun burstRecognitionRatePercent(): Int {
        return if (burstCheckTotal <= 0) 0 else ((burstCheckValid * 100) / burstCheckTotal).coerceIn(0, 100)
    }

    fun elapsedMs(nowMs: Long): Long {
        val elapsed = when (state) {
            BotRunState.RUNNING -> accumulatedActiveMs + (nowMs - startedAtMs).coerceAtLeast(0L)
            BotRunState.PAUSED -> accumulatedActiveMs
            BotRunState.IDLE -> accumulatedActiveMs
        }
        lastElapsedForLogMs = elapsed
        return elapsed
    }

    fun checkAutoStop(nowMs: Long): String? {
        if (state != BotRunState.RUNNING) return null
        val resinRuns = domainClaimCountOverride ?: loopCount
        val resinReason = resinBudgetConfig.checkResinStop(resinRuns)
        if (resinReason != null) {
            return resinReason
        }
        val maxL = autoStopConfig.safeMaxLoops
        if (maxL > 0 && loopCount >= maxL) {
            return "Tự dừng: đạt $maxL lượt"
        }
        val maxM = autoStopConfig.safeMaxMinutes
        if (maxM > 0 && elapsedMs(nowMs) >= maxM * 60_000L) {
            return "Tự dừng: đạt $maxM phút"
        }
        return null
    }

    fun appendLog(message: String, elapsedOverrideMs: Long? = null) {
        val normalized = message
            .replace('\n', ' ')
            .replace('\r', ' ')
            .trim()
        if (normalized.isEmpty()) return
        val clean = if (normalized.length > MAX_LOG_MESSAGE_CHARS) {
            normalized.substring(0, MAX_LOG_MESSAGE_CHARS - 3) + "..."
        } else {
            normalized
        }

        val miniCap = maxLogLines.coerceAtLeast(1)
        while (logLines.size >= miniCap) {
            logLines.removeFirst()
        }
        logLines.addLast(clean)

        val diagCap = maxDiagnosticLines.coerceAtLeast(1)
        val ts = formatDuration((elapsedOverrideMs ?: lastElapsedForLogMs).coerceAtLeast(0L))
        while (diagnosticLogLines.size >= diagCap) {
            diagnosticLogLines.removeFirst()
        }
        diagnosticLogLines.addLast("[$ts] $clean")
    }

    fun recentLogs(): List<String> = logLines.toList()

    fun diagnosticLogs(): List<String> = diagnosticLogLines.toList()

    fun formatDiagnosticReport(nowMs: Long, modeLabel: String): String {
        val elapsedStr = formatDuration(elapsedMs(nowMs))
        val logs = diagnosticLogs()
        return buildString {
            appendLine("=== GenshinBot Diagnostic (${logs.size}/$maxDiagnosticLines dòng) ===")
            appendLine("Trạng thái: ${state.name} | Chế độ: $modeLabel")
            appendLine("Lượt: $loopCount | Thời gian: $elapsedStr | Tự dừng: ${autoStopConfig.shortLabel()}")
            if (resinBudgetConfig.enabled || burstCheckTotal > 0) {
                val qRate = burstRecognitionRatePercent()
                appendLine("Nhựa: ${resinBudgetConfig.shortLabel()} | Soi Q: $qRate% ($burstCheckReady/$burstCheckTotal)")
            }
            appendLine("Thống kê sự cố: Lag=$lagSpikeCount | Retry=$retryCount | Mất Trợ năng=$accessibilityLossCount")
            appendLine("--- Log gần nhất ---")
            if (logs.isEmpty()) {
                append("(Chưa có log)")
            } else {
                logs.forEachIndexed { idx, line ->
                    if (idx > 0) appendLine()
                    append(line)
                }
            }
        }
    }

    fun clearLogs() {
        logLines.clear()
        diagnosticLogLines.clear()
    }

    companion object {
        const val DEFAULT_DIAGNOSTIC_LOG_LINES = 50
        const val MAX_LOG_MESSAGE_CHARS = 160

        fun formatDuration(ms: Long): String {
            val totalSec = (ms.coerceAtLeast(0L) / 1000L)
            val hours = totalSec / 3600L
            val mins = (totalSec % 3600L) / 60L
            val secs = totalSec % 60L
            return if (hours > 0) {
                "%02d:%02d:%02d".format(hours, mins, secs)
            } else {
                "%02d:%02d".format(mins, secs)
            }
        }

        fun clampOverlayPosition(
            x: Int,
            y: Int,
            viewW: Int,
            viewH: Int,
            screenW: Int,
            screenH: Int
        ): Pair<Int, Int> {
            val maxX = (screenW - viewW).coerceAtLeast(0)
            val maxY = (screenH - viewH).coerceAtLeast(0)
            return x.coerceIn(0, maxX) to y.coerceIn(0, maxY)
        }
    }
}
