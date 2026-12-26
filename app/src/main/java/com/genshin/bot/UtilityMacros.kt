package com.genshin.bot

import android.content.Context
import android.content.SharedPreferences

/** Tốc độ chạm cho Skip hội thoại & Nhặt đồ (giảm ấn nhầm khi chọn Chậm/Vừa). */
enum class TapSpeed(
    val code: String,
    val label: String,
    val stepScale: Float,
    val loopScale: Float,
    val minStepMs: Long,
    val minLoopMs: Long
) {
    SLOW("SLOW", "Chậm", 1.45f, 1.50f, 280L, 450L),
    NORMAL("NORMAL", "Vừa", 1.00f, 1.00f, 180L, 300L),
    FAST("FAST", "Nhanh", 0.62f, 0.60f, 110L, 170L);

    companion object {
        fun fromCode(raw: String?): TapSpeed {
            val clean = raw?.trim() ?: return NORMAL
            return TapSpeed.entries.firstOrNull { it.code.equals(clean, ignoreCase = true) } ?: NORMAL
        }
    }
}

/** Cấu hình thông minh cho chế độ Skip hội thoại & Nhặt / Tương tác. */
data class SmartSkipLootConfig(
    val speed: TapSpeed = TapSpeed.NORMAL,
    val maxLoops: Int = 0
) {
    val safeMaxLoops: Int
        get() = maxLoops.coerceIn(0, MAX_LOOPS)

    fun scaleSteps(baseSteps: List<TapStep>): List<TapStep> {
        return baseSteps.map { step ->
            val (nx, ny) = ButtonCoordsStore.normalizeCoord(step.xPct, step.yPct, 0.75f, 0.65f)
            val scaledDelay = (step.delayMs * speed.stepScale).toLong()
                .coerceIn(speed.minStepMs, MAX_STEP_DELAY_MS)
            val scaledJitter = (step.jitterMs * speed.stepScale).toLong()
                .coerceIn(10L, (scaledDelay / 2L).coerceAtLeast(10L))
            TapStep(xPct = nx, yPct = ny, delayMs = scaledDelay, jitterMs = scaledJitter)
        }
    }

    fun scaleLoopDelay(baseLoopDelayMs: Long): Long {
        return (baseLoopDelayMs * speed.loopScale).toLong()
            .coerceIn(speed.minLoopMs, MAX_LOOP_DELAY_MS)
    }

    fun checkAutoStop(mode: MacroMode, completedLoops: Int): String? {
        if (mode != MacroMode.DIALOG_SKIP && mode != MacroMode.COLLECT_TAP) return null
        val limit = safeMaxLoops
        if (limit > 0 && completedLoops >= limit) {
            return "Tự dừng ${mode.label}: đạt $limit lượt"
        }
        return null
    }

    companion object {
        const val MAX_LOOPS = 5_000
        private const val MAX_STEP_DELAY_MS = 5_000L
        private const val MAX_LOOP_DELAY_MS = 10_000L
    }
}

object SmartSkipLootStore {
    const val PREFS_NAME = "genshin_bot_utility"
    const val KEY_SPEED = "smart_tap_speed"
    const val KEY_MAX_LOOPS = "smart_skip_loot_max_loops"

    fun loadFrom(prefs: SharedPreferences): SmartSkipLootConfig {
        val speed = TapSpeed.fromCode(SafePrefs.getStringSafe(prefs, KEY_SPEED, TapSpeed.NORMAL.code))
        val loops = SafePrefs.getIntSafe(prefs, KEY_MAX_LOOPS, 0)
            .coerceIn(0, SmartSkipLootConfig.MAX_LOOPS)
        return SmartSkipLootConfig(speed = speed, maxLoops = loops)
    }

    fun load(context: Context): SmartSkipLootConfig = runCatching {
        loadFrom(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    }.getOrDefault(SmartSkipLootConfig())

    fun save(context: Context, config: SmartSkipLootConfig) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_SPEED, config.speed.code)
                .putInt(KEY_MAX_LOOPS, config.safeMaxLoops)
                .apply()
        }
    }
}

/**
 * Cấu hình chế độ Lặp chạm nhanh (Multi-Tap Utility):
 * 1–3 điểm chạm với chu kỳ ms và số lượt lặp cố định (chế tạo, nấu ăn, đổi đồ, nhận thưởng).
 */
data class MultiTapConfig(
    val pointCount: Int = 1,
    val points: List<Pair<Float, Float>> = DEFAULT_POINTS,
    val intervalMs: Long = DEFAULT_INTERVAL_MS,
    val repeatCount: Int = DEFAULT_REPEATS
) {
    val safePointCount: Int
        get() = pointCount.coerceIn(MIN_POINTS, MAX_POINTS)

    val safeIntervalMs: Long
        get() = intervalMs.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)

    /** 0 = không giới hạn (chỉ phụ thuộc Tự dừng chung); >0 = dừng đúng sau N lượt. */
    val safeRepeatCount: Int
        get() = repeatCount.coerceIn(0, MAX_REPEATS)

    /** Luôn trả về đủ 3 điểm đã kẹp biên an toàn từ [ButtonCoordsStore.MIN_PCT] tới [ButtonCoordsStore.MAX_PCT]. */
    fun normalizedPoints(): List<Pair<Float, Float>> {
        return List(MAX_POINTS) { idx ->
            val fallback = DEFAULT_POINTS[idx]
            val raw = points.getOrNull(idx) ?: fallback
            ButtonCoordsStore.normalizeCoord(raw.first, raw.second, fallback.first, fallback.second)
        }
    }

    fun normalized(): MultiTapConfig = MultiTapConfig(
        pointCount = safePointCount,
        points = normalizedPoints(),
        intervalMs = safeIntervalMs,
        repeatCount = safeRepeatCount
    )

    fun withPoint(index: Int, x: Float, y: Float): MultiTapConfig {
        if (index !in 0 until MAX_POINTS) return normalized()
        val updated = normalizedPoints().toMutableList()
        val fallback = DEFAULT_POINTS[index]
        updated[index] = ButtonCoordsStore.normalizeCoord(x, y, fallback.first, fallback.second)
        return normalized().copy(points = updated)
    }

    fun toSteps(): List<TapStep> {
        val wait = safeIntervalMs
        val jitter = (wait / 6L).coerceIn(15L, 120L)
        return normalizedPoints().take(safePointCount).map { (x, y) ->
            TapStep(xPct = x, yPct = y, delayMs = wait, jitterMs = jitter)
        }
    }

    fun checkAutoStop(completedLoops: Int): String? {
        val limit = safeRepeatCount
        if (limit > 0 && completedLoops >= limit) {
            return "Tự dừng Lặp chạm nhanh: hoàn tất $limit lượt"
        }
        return null
    }

    fun shortSummary(): String {
        val repLabel = if (safeRepeatCount > 0) "$safeRepeatCount lượt" else "Không giới hạn"
        return "$safePointCount điểm • ${safeIntervalMs}ms • $repLabel"
    }

    companion object {
        const val MIN_POINTS = 1
        const val MAX_POINTS = 3
        const val MIN_INTERVAL_MS = 120L
        const val MAX_INTERVAL_MS = 10_000L
        const val DEFAULT_INTERVAL_MS = 400L
        const val MAX_REPEATS = 999
        const val DEFAULT_REPEATS = 20

        val DEFAULT_POINTS: List<Pair<Float, Float>> = listOf(
            0.820f to 0.900f, // Đ1: nút Chế tạo / Nấu / Đổi góc phải dưới
            0.500f to 0.720f, // Đ2: nút Xác nhận giữa dưới
            0.500f to 0.860f  // Đ3: vùng chạm đóng bảng nhận thưởng
        )
    }
}

object MultiTapStore {
    const val KEY_MULTI_TAP = "multi_tap_config_v1"
    private const val HEADER = "v1"

    fun encode(config: MultiTapConfig): String {
        val c = config.normalized()
        val pts = c.normalizedPoints().joinToString(";") { "${it.first},${it.second}" }
        return "$HEADER;${c.safePointCount};${c.safeIntervalMs};${c.safeRepeatCount};$pts"
    }

    fun decode(raw: String?): MultiTapConfig {
        if (raw.isNullOrBlank()) return MultiTapConfig()
        val parts = raw.trim().split(';')
        if (parts.size != 7 || parts[0] != HEADER) return MultiTapConfig()
        val count = parts[1].toIntOrNull() ?: return MultiTapConfig()
        val interval = parts[2].toLongOrNull() ?: return MultiTapConfig()
        val repeats = parts[3].toIntOrNull() ?: return MultiTapConfig()
        val parsedPoints = List(MultiTapConfig.MAX_POINTS) { idx ->
            val fallback = MultiTapConfig.DEFAULT_POINTS[idx]
            val xy = parts[4 + idx].split(',')
            if (xy.size != 2) {
                fallback
            } else {
                val x = xy[0].toFloatOrNull() ?: fallback.first
                val y = xy[1].toFloatOrNull() ?: fallback.second
                ButtonCoordsStore.normalizeCoord(x, y, fallback.first, fallback.second)
            }
        }
        return MultiTapConfig(
            pointCount = count,
            points = parsedPoints,
            intervalMs = interval,
            repeatCount = repeats
        ).normalized()
    }

    fun loadFrom(prefs: SharedPreferences): MultiTapConfig =
        decode(SafePrefs.getStringSafe(prefs, KEY_MULTI_TAP, null))

    fun load(context: Context): MultiTapConfig = runCatching {
        loadFrom(context.getSharedPreferences(SmartSkipLootStore.PREFS_NAME, Context.MODE_PRIVATE))
    }.getOrDefault(MultiTapConfig())

    fun save(context: Context, config: MultiTapConfig) {
        runCatching {
            context.getSharedPreferences(SmartSkipLootStore.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_MULTI_TAP, encode(config))
                .apply()
        }
    }
}
