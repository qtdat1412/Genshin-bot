package com.genshin.bot

import android.graphics.Color
import android.media.Image
import kotlin.math.cos
import kotlin.math.sin

data class BurstThresholds(
    val minColoredSat: Float = 0.30f,
    val minColoredVal: Float = 0.46f,
    val minGlowSat: Float = 0.20f,
    val minGlowVal: Float = 0.68f,
    val minGlowRingVal: Float = 0.58f,
    val minBrightCoreVal: Float = 0.86f,
    val minBrightRingVal: Float = 0.76f,
    val minBrightMinSat: Float = 0.14f
) {
    companion object {
        val DEFAULT = BurstThresholds()
    }
}

data class BurstCheckResult(
    val ready: Boolean,
    val centerHue: Float,
    val centerSat: Float,
    val centerVal: Float,
    val avgRingSat: Float,
    val avgRingVal: Float,
    val maxRingSat: Float = avgRingSat,
    val maxRingVal: Float = avgRingVal,
    val reason: String = if (ready) "Đầy" else "Chưa đầy"
)

object PixelColorSampler {

    private val RING_ANGLES = doubleArrayOf(
        0.0,
        Math.PI / 4,
        Math.PI / 2,
        3 * Math.PI / 4,
        Math.PI,
        5 * Math.PI / 4,
        3 * Math.PI / 2,
        7 * Math.PI / 4
    )

    private fun safeUnit(v: Float): Float = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f

    private fun safeHue(h: Float): Float {
        if (!h.isFinite()) return 0f
        val mod = h % 360f
        return if (mod < 0f) mod + 360f else mod
    }

    fun rgbToHsv(r: Int, g: Int, b: Int): FloatArray {
        val rf = r.coerceIn(0, 255) / 255f
        val gf = g.coerceIn(0, 255) / 255f
        val bf = b.coerceIn(0, 255) / 255f

        val maxC = maxOf(rf, gf, bf)
        val minC = minOf(rf, gf, bf)
        val delta = maxC - minC

        val hue = when {
            delta <= 1e-6f -> 0f
            maxC == rf -> 60f * (((gf - bf) / delta) % 6f)
            maxC == gf -> 60f * (((bf - rf) / delta) + 2f)
            else -> 60f * (((rf - gf) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }

        val sat = if (maxC <= 1e-6f) 0f else delta / maxC
        return floatArrayOf(hue, sat, maxC)
    }

    fun evaluateBurstHsv(
        centerHsv: FloatArray,
        ringHsvs: List<FloatArray>,
        thresholds: BurstThresholds = BurstThresholds.DEFAULT
    ): BurstCheckResult {
        val cHue = safeHue(centerHsv.getOrElse(0) { 0f })
        val cSat = safeUnit(centerHsv.getOrElse(1) { 0f })
        val cVal = safeUnit(centerHsv.getOrElse(2) { 0f })

        var ringSatSum = 0f
        var ringValSum = 0f
        var maxRingSat = 0f
        var secondMaxRingSat = 0f
        var maxRingVal = 0f

        for (hsv in ringHsvs) {
            val s = safeUnit(hsv.getOrElse(1) { 0f })
            val v = safeUnit(hsv.getOrElse(2) { 0f })
            ringSatSum += s
            ringValSum += v
            if (s >= maxRingSat) {
                secondMaxRingSat = maxRingSat
                maxRingSat = s
            } else if (s > secondMaxRingSat) {
                secondMaxRingSat = s
            }
            if (v > maxRingVal) maxRingVal = v
        }

        val count = ringHsvs.size
        val avgRingSat = if (count > 0) ringSatSum / count else cSat
        val avgRingVal = if (count > 0) ringValSum / count else cVal
        if (count == 0) {
            maxRingSat = cSat
            secondMaxRingSat = cSat
            maxRingVal = cVal
        } else if (count == 1) {
            secondMaxRingSat = avgRingSat
        }

        // Use second-highest ring saturation (instead of single-pixel max) to resist isolated VFX sparks.
        val robustRingSat = secondMaxRingSat * 0.85f
        val bestSat = maxOf(cSat, avgRingSat, robustRingSat)
        val bestVal = maxOf(cVal, avgRingVal)

        val isElementalColored = bestSat >= thresholds.minColoredSat && bestVal >= thresholds.minColoredVal
        val isElementalGlow = bestSat >= thresholds.minGlowSat &&
            bestVal >= thresholds.minGlowVal &&
            (avgRingVal >= thresholds.minGlowRingVal || cVal >= thresholds.minGlowVal)
        val isBrightCoreGlow = cVal >= thresholds.minBrightCoreVal &&
            avgRingVal >= thresholds.minBrightRingVal &&
            bestSat >= thresholds.minBrightMinSat

        val (ready, reason) = when {
            isElementalColored -> true to "Màu nguyên tố"
            isElementalGlow -> true to "Viền phát sáng"
            isBrightCoreGlow -> true to "Lõi sáng mạnh"
            else -> false to "Chưa đầy"
        }

        return BurstCheckResult(
            ready = ready,
            centerHue = cHue,
            centerSat = cSat,
            centerVal = cVal,
            avgRingSat = avgRingSat,
            avgRingVal = avgRingVal,
            maxRingSat = maxRingSat,
            maxRingVal = maxRingVal,
            reason = reason
        )
    }

    fun sampleAverageRgb(image: Image, xPct: Float, yPct: Float, radiusPx: Int = 2): Int? {
        if (!xPct.isFinite() || !yPct.isFinite()) return null
        return runCatching {
            val plane = image.planes.firstOrNull() ?: return null
            val buffer = plane.buffer ?: return null
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val width = image.width
            val height = image.height
            if (width <= 0 || height <= 0 || pixelStride < 3 || rowStride < width * pixelStride) {
                return null
            }

            val cx = (width * xPct.coerceIn(0f, 1f)).toInt().coerceIn(0, width - 1)
            val cy = (height * yPct.coerceIn(0f, 1f)).toInt().coerceIn(0, height - 1)
            val limit = buffer.limit()
            val rPx = radiusPx.coerceIn(0, 8)

            var rSum = 0L
            var gSum = 0L
            var bSum = 0L
            var count = 0

            for (dy in -rPx..rPx) {
                val y = cy + dy
                if (y !in 0 until height) continue
                for (dx in -rPx..rPx) {
                    val x = cx + dx
                    if (x !in 0 until width) continue
                    val offset = y * rowStride + x * pixelStride
                    if (offset < 0 || offset + 2 >= limit) continue
                    rSum += buffer.get(offset).toInt() and 0xFF
                    gSum += buffer.get(offset + 1).toInt() and 0xFF
                    bSum += buffer.get(offset + 2).toInt() and 0xFF
                    count++
                }
            }
            if (count == 0) return null
            Color.rgb((rSum / count).toInt(), (gSum / count).toInt(), (bSum / count).toInt())
        }.getOrNull()
    }

    fun checkBurstReady(
        image: Image,
        qCenterXPct: Float,
        qCenterYPct: Float,
        ringRadiusXPct: Float = 0.013f,
        ringRadiusYPct: Float = 0.028f,
        thresholds: BurstThresholds = BurstThresholds.DEFAULT,
        sampleRadiusPx: Int = 2
    ): BurstCheckResult? {
        if (!qCenterXPct.isFinite() || !qCenterYPct.isFinite()) return null
        val centerColor = sampleAverageRgb(image, qCenterXPct, qCenterYPct, radiusPx = sampleRadiusPx) ?: return null
        val centerHsv = rgbToHsv(
            Color.red(centerColor),
            Color.green(centerColor),
            Color.blue(centerColor)
        )

        val ringHsvs = ArrayList<FloatArray>(RING_ANGLES.size)
        for (ang in RING_ANGLES) {
            val sx = (qCenterXPct + cos(ang).toFloat() * ringRadiusXPct).coerceIn(0f, 1f)
            val sy = (qCenterYPct + sin(ang).toFloat() * ringRadiusYPct).coerceIn(0f, 1f)
            val c = sampleAverageRgb(image, sx, sy, radiusPx = sampleRadiusPx) ?: continue
            ringHsvs.add(rgbToHsv(Color.red(c), Color.green(c), Color.blue(c)))
        }

        return evaluateBurstHsv(centerHsv, ringHsvs, thresholds)
    }
}
