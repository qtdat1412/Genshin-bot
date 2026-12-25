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
    private val maxLogLines: Int = 3
) {
    @Volatile
    var state: BotRunState = BotRunState.IDLE
        private set

    var loopCount: Int = 0
        private set

    var autoStopConfig: AutoStopConfig = AutoStopConfig()

    private var startedAtMs: Long = 0L
    private var pausedAtMs: Long = 0L
    private var accumulatedActiveMs: Long = 0L
    private val logLines = ArrayDeque<String>()

    val isRunning: Boolean get() = state == BotRunState.RUNNING
    val isPaused: Boolean get() = state == BotRunState.PAUSED
    val isActive: Boolean get() = state != BotRunState.IDLE

    /** Số thứ tự của lượt sắp chạy. loopCount chỉ tăng khi một lượt đã chạy xong. */
    val nextLoopNumber: Int get() = loopCount + 1

    fun start(nowMs: Long, label: String) {
        state = BotRunState.RUNNING
        loopCount = 0
        startedAtMs = nowMs
        pausedAtMs = 0L
        accumulatedActiveMs = 0L
        appendLog("Bắt đầu: $label")
    }

    fun pause(nowMs: Long): Boolean {
        if (state != BotRunState.RUNNING) return false
        accumulatedActiveMs += (nowMs - startedAtMs).coerceAtLeast(0L)
        pausedAtMs = nowMs
        state = BotRunState.PAUSED
        appendLog("Tạm dừng (#$loopCount)")
        return true
    }

    fun resume(nowMs: Long): Boolean {
        if (state != BotRunState.PAUSED) return false
        startedAtMs = nowMs
        pausedAtMs = 0L
        state = BotRunState.RUNNING
        appendLog("Tiếp tục chạy")
        return true
    }

    fun stop(nowMs: Long, reason: String? = null) {
        if (state == BotRunState.RUNNING) {
            accumulatedActiveMs += (nowMs - startedAtMs).coerceAtLeast(0L)
        }
        state = BotRunState.IDLE
        startedAtMs = 0L
        pausedAtMs = 0L
        if (!reason.isNullOrBlank()) {
            appendLog(reason)
        }
    }

    /** Gọi khi một lượt đã hoàn tất, để Tự dừng N lượt không cắt ngang lượt thứ N. */
    fun recordLoop(): Int {
        loopCount++
        return loopCount
    }

    fun elapsedMs(nowMs: Long): Long {
        return when (state) {
            BotRunState.RUNNING -> accumulatedActiveMs + (nowMs - startedAtMs).coerceAtLeast(0L)
            BotRunState.PAUSED -> accumulatedActiveMs
            BotRunState.IDLE -> accumulatedActiveMs
        }
    }

    fun checkAutoStop(nowMs: Long): String? {
        if (state != BotRunState.RUNNING) return null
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

    fun appendLog(message: String) {
        val clean = message.trim()
        if (clean.isEmpty()) return
        if (logLines.size >= maxLogLines) {
            logLines.removeFirst()
        }
        logLines.addLast(clean)
    }

    fun recentLogs(): List<String> = logLines.toList()

    fun clearLogs() {
        logLines.clear()
    }

    companion object {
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
