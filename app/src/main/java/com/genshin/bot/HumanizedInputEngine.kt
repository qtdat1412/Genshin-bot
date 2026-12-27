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

/** Một nhịp giữ vi chuyển động 1-2px tại đỉnh Joystick để Android/HyperOS không cắt cử chỉ giữ. */
data class JoystickHoldChunk(
    val fromX: Float,
    val fromY: Float,
    val toX: Float,
    val toY: Float,
    val durationMs: Long,
    val willContinue: Boolean
)

/**
 * Kế hoạch cử chỉ đẩy Joystick 2 pha chuẩn cho Genshin Mobile (Android / HyperOS):
 * - Pha 1: vuốt thẳng đứng đúng 120ms từ tâm Joystick (centerX, centerY) lên đỉnh (centerX, apexY).
 * - Pha 2: giữ liên tục tại đỉnh kèm vi chuyển động 1-2px trong suốt holdDurationMs.
 * TUYỆT ĐỐI không áp dụng HumanizedInput lên tọa độ hay thời lượng Joystick.
 */
data class JoystickPushPlan(
    val centerX: Float,
    val centerY: Float,
    val apexX: Float,
    val apexY: Float,
    val altApexY: Float,
    val swipeDurationMs: Long,
    val totalHoldDurationMs: Long,
    val holdChunks: List<JoystickHoldChunk>
)

object JoystickGesturePlanner {
    const val DEFAULT_SWIPE_MS = 120L
    const val DEFAULT_HOLD_CHUNK_MS = 250L
    const val MICRO_MOVE_PX = 1.5f
    private const val MAX_HOLD_MS = 60_000L

    fun buildPushPlan(
        centerXPct: Float,
        centerYPct: Float,
        apexYPct: Float,
        screenWidth: Int,
        screenHeight: Int,
        holdDurationMs: Long,
        swipeDurationMs: Long = DEFAULT_SWIPE_MS,
        chunkMs: Long = DEFAULT_HOLD_CHUNK_MS
    ): JoystickPushPlan {
        val safeW = screenWidth.coerceAtLeast(10)
        val safeH = screenHeight.coerceAtLeast(10)
        val maxY = (safeH - 2).coerceAtLeast(2).toFloat()

        // Tọa độ tuyệt đối từ tâm Joystick, jitterX = 0, jitterY = 0 (không qua HumanizedInput).
        val (cx, cy) = ButtonCoordsStore.toScreenPixel(
            xPct = centerXPct,
            yPct = centerYPct,
            screenWidth = safeW,
            screenHeight = safeH,
            jitterX = 0,
            jitterY = 0,
            fallbackX = BotButton.JOYSTICK.defaultX,
            fallbackY = BotButton.JOYSTICK.defaultY
        )
        val (_, rawApexY) = ButtonCoordsStore.toScreenPixel(
            xPct = centerXPct,
            yPct = apexYPct,
            screenWidth = safeW,
            screenHeight = safeH,
            jitterX = 0,
            jitterY = 0,
            fallbackX = BotButton.JOYSTICK.defaultX,
            fallbackY = (BotButton.JOYSTICK.defaultY - ResinDomainConfig.JOYSTICK_DRAG_UP_PCT).coerceAtLeast(0.05f)
        )
        // Đảm bảo điểm đỉnh luôn nằm phía trên tâm Joystick.
        val apexY = minOf(rawApexY, (cy - 24f).coerceAtLeast(2f)).coerceIn(2f, maxY)
        // Vi chuyển động 1.5px quanh điểm đỉnh để bộ lọc cảm ứng HyperOS luôn nhận sự kiện MOVE sống.
        val altApexY = if (apexY - MICRO_MOVE_PX >= 1f) {
            apexY - MICRO_MOVE_PX
        } else {
            (apexY + MICRO_MOVE_PX).coerceAtMost(maxY)
        }

        val safeSwipeMs = swipeDurationMs.coerceIn(60L, 400L)
        val safeHoldMs = holdDurationMs.coerceIn(60L, MAX_HOLD_MS)
        val safeChunkMs = chunkMs.coerceIn(80L, 600L)

        val chunks = ArrayList<JoystickHoldChunk>()
        var remaining = safeHoldMs
        var atAlt = false
        while (remaining > 0L) {
            val step = if (remaining <= safeChunkMs + 30L) remaining else safeChunkMs
            val nextRem = remaining - step
            val fromY = if (atAlt) altApexY else apexY
            val toY = if (atAlt) apexY else altApexY
            chunks.add(
                JoystickHoldChunk(
                    fromX = cx,
                    fromY = fromY,
                    toX = cx,
                    toY = toY,
                    durationMs = step,
                    willContinue = nextRem > 0L
                )
            )
            atAlt = !atAlt
            remaining = nextRem
        }

        return JoystickPushPlan(
            centerX = cx,
            centerY = cy,
            apexX = cx,
            apexY = apexY,
            altApexY = altApexY,
            swipeDurationMs = safeSwipeMs,
            totalHoldDurationMs = safeHoldMs,
            holdChunks = chunks
        )
    }
}

/**
 * Bộ tạo thao tác tự nhiên (Humanized Input) cho các nút chạm kỹ năng / hội thoại:
 * - Lệch tâm nút trong vòng an toàn có kẹp biên màn hình
 * - Lệch thời lượng giữ/delay ngẫu nhiên
 * Lưu ý: Cử chỉ đẩy giữ Joystick dùng [JoystickGesturePlanner] riêng và tắt hoàn toàn nhiễu này.
 */
object HumanizedInputEngine {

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
