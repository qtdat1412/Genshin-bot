package com.genshin.bot

import android.graphics.Color
import android.media.Image
import kotlin.math.cos
import kotlin.math.sin

data class BurstCheckResult(
    val ready: Boolean,
    val centerHue: Float,
    val centerSat: Float,
    val centerVal: Float,
    val avgRingSat: Float,
    val avgRingVal: Float
)

object PixelColorSampler {

    fun sampleAverageRgb(image: Image, xPct: Float, yPct: Float, radiusPx: Int = 2): Int? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null

        val cx = (width * xPct.coerceIn(0f, 1f)).toInt().coerceIn(0, width - 1)
        val cy = (height * yPct.coerceIn(0f, 1f)).toInt().coerceIn(0, height - 1)
        val limit = buffer.limit()

        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        var count = 0

        for (dy in -radiusPx..radiusPx) {
            val y = cy + dy
            if (y !in 0 until height) continue
            for (dx in -radiusPx..radiusPx) {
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
        return Color.rgb((rSum / count).toInt(), (gSum / count).toInt(), (bSum / count).toInt())
    }

    fun checkBurstReady(
        image: Image,
        qCenterXPct: Float,
        qCenterYPct: Float,
        ringRadiusXPct: Float = 0.012f,
        ringRadiusYPct: Float = 0.026f,
        minSat: Float = 0.28f,
        minVal: Float = 0.48f,
        minBrightGlowVal: Float = 0.82f
    ): BurstCheckResult? {
        val centerColor = sampleAverageRgb(image, qCenterXPct, qCenterYPct, radiusPx = 2) ?: return null
        val centerHsv = FloatArray(3)
        Color.colorToHSV(centerColor, centerHsv)

        var ringSatSum = 0f
        var ringValSum = 0f
        var ringCount = 0
        val tmpHsv = FloatArray(3)

        val angles = doubleArrayOf(Math.PI / 4, 3 * Math.PI / 4, 5 * Math.PI / 4, 7 * Math.PI / 4)
        for (ang in angles) {
            val sx = (qCenterXPct + cos(ang).toFloat() * ringRadiusXPct).coerceIn(0f, 1f)
            val sy = (qCenterYPct + sin(ang).toFloat() * ringRadiusYPct).coerceIn(0f, 1f)
            val c = sampleAverageRgb(image, sx, sy, radiusPx = 2) ?: continue
            Color.colorToHSV(c, tmpHsv)
            ringSatSum += tmpHsv[1]
            ringValSum += tmpHsv[2]
            ringCount++
        }
        val avgRingSat = if (ringCount > 0) ringSatSum / ringCount else centerHsv[1]
        val avgRingVal = if (ringCount > 0) ringValSum / ringCount else centerHsv[2]

        val bestSat = maxOf(centerHsv[1], avgRingSat)
        val bestVal = maxOf(centerHsv[2], avgRingVal)
        val isColoredReady = bestSat >= minSat && bestVal >= minVal
        val isBrightGlow = bestVal >= minBrightGlowVal && (centerHsv[2] >= 0.72f || avgRingVal >= 0.72f)
        val ready = isColoredReady || isBrightGlow

        return BurstCheckResult(
            ready = ready,
            centerHue = centerHsv[0],
            centerSat = centerHsv[1],
            centerVal = centerHsv[2],
            avgRingSat = avgRingSat,
            avgRingVal = avgRingVal
        )
    }
}