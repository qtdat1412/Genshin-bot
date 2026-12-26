package com.genshin.bot

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToLong
import kotlin.random.Random

data class HumanizedInputConfig(
    val enabled: Boolean = true,
    val minOffsetPx: Int = DEFAULT_MIN_OFFSET_PX,
    val maxOffsetPx: Int = DEFAULT_MAX_OFFSET_PX,
    val minTimingJitterPct: Float = DEFAULT_MIN_TIMING_JITTER_PCT,
    val maxTimingJitterPct: Float = DEFAULT_MAX_TIMING_JITTER_PCT,
    val joystickSegments: Int = DEFAULT_JOYSTICK_SEGMENTS
) {
    fun sanitized(): HumanizedInputConfig {
        val safeMaxPx = maxOffsetPx.coerceIn(0, 24)
        val safeMinPx = minOffsetPx.coerceIn(0, safeMaxPx)
        val safeMaxPct = (if (maxTimingJitterPct.isFinite()) maxTimingJitterPct else DEFAULT_MAX_TIMING_JITTER_PCT)
            .coerceIn(0f, 0.25f)
        val safeMinPct = (if (minTimingJitterPct.isFinite()) minTimingJitterPct else DEFAULT_MIN_TIMING_JITTER_PCT)
            .coerceIn(0f, safeMaxPct)
        val safeSegs = joystickSegments.coerceIn(2, 12)
        return copy(
            minOffsetPx = safeMinPx,
            maxOffsetPx = safeMaxPx,
            minTimingJitterPct = safeMinPct,
            maxTimingJitterPct = safeMaxPct,
            joystickSegments = safeSegs
        )
    }

    companion object {
        const val DEFAULT_MIN_OFFSET_PX = 6
        const val DEFAULT_MAX_OFFSET_PX = 12
        const val DEFAULT_MIN_TIMING_JITTER_PCT = 0.05f
        const val DEFAULT_MAX_TIMING_JITTER_PCT = 0.12f
        const val DEFAULT_JOYSTICK_SEGMENTS = 6
        val DEFAULT = HumanizedInputConfig()
    }
}

/**
 * Bộ tạo thao tác tự nhiên (Humanized Input) thuần Kotlin, hỗ trợ truyền Random(seed) để test xác định:
 * - Lệch tâm nút trong vòng an toàn (±6–12px) có kẹp biên màn hình
 * - Lệch thời lượng giữ/delay ngẫu nhiên (±5%–12%)
 * - Đường vuốt joystick mượt nhiều điểm trung gian theo cung cong nhẹ thay vì đường thẳng cứng
 */
object HumanizedInputEngine {

    /**
     * Tính tọa độ pixel chạm/giữ quanh tâm nút. Khi bật humanized, cộng độ lệch ngẫu nhiên trong
     * khoảng [minOffsetPx..maxOffsetPx] (giới hạn thêm bởi [maxAllowedRadiusPx] nếu nút nhỏ) và
     * luôn kẹp chặt trong biên màn hình [1, width-2] x [1, height-2].
     */
    fun computeTapPoint(
        xPct: Float,
        yPct: Float,
        screenWidth: Int,
        screenHeight: Int,
        config: HumanizedInputConfig = HumanizedInputConfig.DEFAULT,
        maxAllowedRadiusPx: Int = config.maxOffsetPx,
        random: Random = Random.Default
    ): Pair<Float, Float> {
        val safeCfg = config.sanitized()
        if (!safeCfg.enabled || maxAllowedRadiusPx <= 0 || safeCfg.maxOffsetPx <= 0) {
            return ButtonCoordsStore.toScreenPixel(xPct, yPct, screenWidth, screenHeight, 0, 0)
        }
        val capRadius = minOf(safeCfg.maxOffsetPx, maxAllowedRadiusPx).coerceAtLeast(1)
        val floorRadius = minOf(safeCfg.minOffsetPx, capRadius).coerceAtLeast(0)

        val dx = sampleSignedOffset(floorRadius, capRadius, random)
        val dy = sampleSignedOffset(floorRadius, capRadius, random)
        return ButtonCoordsStore.toScreenPixel(xPct, yPct, screenWidth, screenHeight, dx, dy)
    }

    /**
     * Áp dụng độ lệch thời lượng ngẫu nhiên trong khoảng ±[minTimingJitterPct..maxTimingJitterPct]
     * (mặc định ±5%..12%). Khi tắt humanized, trả về chính xác baseMs (kẹp tối thiểu minMs).
     */
    fun jitterDurationMs(
        baseMs: Long,
        minMs: Long = 50L,
        maxMs: Long = 60_000L,
        config: HumanizedInputConfig = HumanizedInputConfig.DEFAULT,
        random: Random = Random.Default
    ): Long {
        val safeMin = minMs.coerceAtLeast(1L)
        val safeMax = maxMs.coerceAtLeast(safeMin)
        val clampedBase = baseMs.coerceIn(safeMin, safeMax)
        val safeCfg = config.sanitized()
        if (!safeCfg.enabled || safeCfg.maxTimingJitterPct <= 0f) {
            return clampedBase
        }
        val mag = safeCfg.minTimingJitterPct +
            random.nextFloat() * (safeCfg.maxTimingJitterPct - safeCfg.minTimingJitterPct)
        val sign = if (random.nextBoolean()) 1f else -1f
        val delta = (clampedBase * mag * sign).roundToLong()
        return (clampedBase + delta).coerceIn(safeMin, safeMax)
    }

    /**
     * Tạo chuỗi điểm trung gian mượt cho đường vuốt joystick (quadratic Bézier cong nhẹ)
     * thay vì đường thẳng tuyệt đối, mọi điểm đều được kẹp chặt trong biên màn hình.
     */
    fun buildJoystickPathPoints(
        startXPct: Float,
        startYPct: Float,
        endXPct: Float,
        endYPct: Float,
        screenWidth: Int,
        screenHeight: Int,
        config: HumanizedInputConfig = HumanizedInputConfig.DEFAULT,
        random: Random = Random.Default
    ): List<Pair<Float, Float>> {
        val safeCfg = config.sanitized()
        val safeW = screenWidth.coerceAtLeast(2)
        val safeH = screenHeight.coerceAtLeast(2)
        val maxX = (safeW - 2).coerceAtLeast(1).toFloat()
        val maxY = (safeH - 2).coerceAtLeast(1).toFloat()

        val (sx, sy) = computeTapPoint(
            startXPct,
            startYPct,
            safeW,
            safeH,
            config = safeCfg,
            maxAllowedRadiusPx = minOf(safeCfg.maxOffsetPx, 8),
            random = random
        )
        val (ex, ey) = computeTapPoint(
            endXPct,
            endYPct,
            safeW,
            safeH,
            config = safeCfg,
            maxAllowedRadiusPx = minOf(safeCfg.maxOffsetPx, 8),
            random = random
        )

        if (!safeCfg.enabled) {
            return listOf(sx to sy, ex to ey)
        }

        val dx = ex - sx
        val dy = ey - sy
        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (dist < 4f) {
            return listOf(sx to sy, ex to ey)
        }

        // Vector pháp tuyến tạo độ cong nhẹ 4%..10% chiều dài kéo (tối đa 24px)
        val nx = -dy / dist
        val ny = dx / dist
        val bowMagnitude = (dist * (0.04f + random.nextFloat() * 0.06f)).coerceIn(4f, 24f)
        val bowSign = if (random.nextBoolean()) 1f else -1f
        val ctrlX = ((sx + ex) / 2f + nx * bowMagnitude * bowSign).coerceIn(1f, maxX)
        val ctrlY = ((sy + ey) / 2f + ny * bowMagnitude * bowSign).coerceIn(1f, maxY)

        val segments = safeCfg.joystickSegments
        val points = ArrayList<Pair<Float, Float>>(segments + 1)
        for (i in 0..segments) {
            val t = i.toFloat() / segments.toFloat()
            val oneMinusT = 1f - t
            val px = (oneMinusT * oneMinusT * sx + 2f * oneMinusT * t * ctrlX + t * t * ex)
                .coerceIn(1f, maxX)
            val py = (oneMinusT * oneMinusT * sy + 2f * oneMinusT * t * ctrlY + t * t * ey)
                .coerceIn(1f, maxY)
            points.add(px to py)
        }
        return points
    }

    private fun sampleSignedOffset(minAbs: Int, maxAbs: Int, random: Random): Int {
        if (maxAbs <= 0) return 0
        val low = minAbs.coerceIn(0, maxAbs)
        val mag = if (low == maxAbs) low else random.nextInt(low, maxAbs + 1)
        if (mag == 0) return 0
        val sign = if (random.nextBoolean()) 1 else -1
        return abs(mag) * sign
    }
}
