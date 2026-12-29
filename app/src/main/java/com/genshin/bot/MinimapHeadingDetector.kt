package com.genshin.bot

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Xác định góc hướng nhìn camera trên Minimap (yêu cầu bật Khóa hướng Bắc trong game):
 * - Cắt ROI Minimap góc trên trái `(0.03f..0.16f, 0.03f..0.24f)`.
 * - Lọc dải HSV xanh dương nhạt / cyan của nón tầm nhìn camera (nguyên lý sector cone từ BetterGI).
 * - Trả về `headingOffsetDeg` trong `[-180°, +180°]` so với hướng 12 giờ (0° = Bắc / Cổ Thụ, +90° = Đông, -90° = Tây).
 * - [computeCameraSwipePx] tính độ vuốt ngang nửa phải màn hình để kéo camera về trong `±12°`.
 */
object MinimapHeadingDetector {

    val MINIMAP_ROI: VisionRoi = DomainVisionRois.MINIMAP

    const val ALIGN_TOLERANCE_DEG = 12f
    const val CONE_HUE_MIN = 160f
    const val CONE_HUE_MAX = 230f
    const val CONE_SAT_MIN = 0.18f
    const val CONE_SAT_MAX = 0.96f
    const val CONE_VAL_MIN = 0.55f

    const val CAMERA_SWIPE_START_X_PCT = 0.68f
    const val CAMERA_SWIPE_Y_PCT = 0.28f

    private const val INNER_RADIUS_RATIO = 0.16f
    private const val OUTER_RADIUS_RATIO = 0.46f
    private const val NUM_BINS = 72 // 5° mỗi bin
    private const val SECTOR_HALF_BINS = 7 // cửa sổ nón 75° (15 bins)
    private const val REFINE_HALF_ANGLE_DEG = 52f
    private const val MIN_CONE_PIXELS = 8

    fun isVisionConeHsv(hue: Float, sat: Float, value: Float): Boolean {
        return hue in CONE_HUE_MIN..CONE_HUE_MAX &&
            sat in CONE_SAT_MIN..CONE_SAT_MAX &&
            value >= CONE_VAL_MIN
    }

    fun detectHeading(minimapBitmap: Bitmap): Float? {
        if (minimapBitmap.isRecycled) return null
        val w = minimapBitmap.width
        val h = minimapBitmap.height
        if (w < 12 || h < 12) return null
        val pixels = IntArray(w * h)
        minimapBitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return detectHeadingFromRgbGrid(pixels, w, h)
    }

    /**
     * Tính `headingOffsetDeg` thuần Kotlin từ mảng pixel ARGB/RGB kích thước `width x height`.
     * `0°` = hướng 12 giờ (Bắc), `+` = lệch phải (theo chiều kim đồng hồ), `-` = lệch trái.
     */
    fun detectHeadingFromRgbGrid(rgbPixels: IntArray, width: Int, height: Int): Float? {
        if (width < 12 || height < 12 || rgbPixels.size < width * height) return null
        val cx = (width - 1) * 0.5f
        val cy = (height - 1) * 0.5f
        val minHalf = minOf(width, height).toFloat()
        val rMin = (minHalf * INNER_RADIUS_RATIO).coerceAtLeast(2f)
        val rMax = (minHalf * OUTER_RADIUS_RATIO).coerceAtLeast(rMin + 2f)

        val binWeights = FloatArray(NUM_BINS)
        val matchedAnglesDeg = ArrayList<Float>(128)
        val matchedWeights = ArrayList<Float>(128)

        for (y in 0 until height) {
            val dy = y - cy
            if (abs(dy) > rMax) continue
            val rowOffset = y * width
            for (x in 0 until width) {
                val dx = x - cx
                if (abs(dx) > rMax) continue
                val dist = hypot(dx, dy)
                if (dist < rMin || dist > rMax) continue

                val pixel = rgbPixels[rowOffset + x]
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                val hsv = PixelColorSampler.rgbToHsv(r, g, b)
                if (!isVisionConeHsv(hsv[0], hsv[1], hsv[2])) continue

                // 0° tại 12 giờ (dx = 0, dy < 0), +90° tại 3 giờ (dx > 0, dy = 0)
                val angleDeg = Math.toDegrees(atan2(dx.toDouble(), (-dy).toDouble())).toFloat()
                val angle360 = if (angleDeg < 0f) angleDeg + 360f else angleDeg
                val bin = ((angle360 / 360f) * NUM_BINS).toInt().coerceIn(0, NUM_BINS - 1)
                val weight = hsv[1] * hsv[2]
                binWeights[bin] += weight
                matchedAnglesDeg.add(angleDeg)
                matchedWeights.add(weight)
            }
        }

        if (matchedAnglesDeg.size < MIN_CONE_PIXELS) return null

        // Tìm hướng trung tâm của nón nhìn 75° có tổng mật độ cyan lớn nhất (loại nhiễu icon xanh lẻ).
        var bestBin = 0
        var bestSectorScore = -1f
        for (centerBin in 0 until NUM_BINS) {
            var sum = 0f
            for (offset in -SECTOR_HALF_BINS..SECTOR_HALF_BINS) {
                val idx = (centerBin + offset + NUM_BINS) % NUM_BINS
                sum += binWeights[idx]
            }
            if (sum > bestSectorScore) {
                bestSectorScore = sum
                bestBin = centerBin
            }
        }
        if (bestSectorScore <= 0f) return null

        val rawPeakDeg = (bestBin + 0.5f) * (360f / NUM_BINS)
        val peakOffsetDeg = normalizeSignedDeg(rawPeakDeg)

        var sinSum = 0.0
        var cosSum = 0.0
        for (i in matchedAnglesDeg.indices) {
            val ang = matchedAnglesDeg[i]
            if (abs(normalizeSignedDeg(ang - peakOffsetDeg)) <= REFINE_HALF_ANGLE_DEG) {
                val w = matchedWeights[i].toDouble()
                val rad = Math.toRadians(ang.toDouble())
                sinSum += sin(rad) * w
                cosSum += cos(rad) * w
            }
        }
        if (hypot(sinSum, cosSum) <= 1e-6) return peakOffsetDeg
        return normalizeSignedDeg(Math.toDegrees(atan2(sinSum, cosSum)).toFloat())
    }

    fun normalizeSignedDeg(deg: Float): Float {
        if (!deg.isFinite()) return 0f
        var d = deg % 360f
        if (d > 180f) d -= 360f
        if (d <= -180f) d += 360f
        return d
    }

    fun isAlignedNorth(headingOffsetDeg: Float, toleranceDeg: Float = ALIGN_TOLERANCE_DEG): Boolean =
        headingOffsetDeg.isFinite() && abs(headingOffsetDeg) <= toleranceDeg

    /**
     * Tính độ vuốt ngang (pixel có dấu) trên nửa phải màn hình để kéo camera về hướng Bắc `0°`:
     * - `abs(headingOffsetDeg) <= 12°` -> `0` (đã thẳng hướng Cổ Thụ).
     * - `headingOffsetDeg > +12°` (camera lệch phải) -> trả số âm (vuốt sang trái để quay camera về trái).
     * - `headingOffsetDeg < -12°` (camera lệch trái) -> trả số dương (vuốt sang phải để quay camera về phải).
     */
    fun computeCameraSwipePx(
        headingOffsetDeg: Float,
        screenWidth: Int,
        toleranceDeg: Float = ALIGN_TOLERANCE_DEG
    ): Int {
        if (!headingOffsetDeg.isFinite() || screenWidth <= 0) return 0
        if (abs(headingOffsetDeg) <= toleranceDeg) return 0
        val safeW = screenWidth.coerceAtLeast(320)
        val minSwipePx = (safeW * 0.025f).roundToInt().coerceAtLeast(16)
        val maxSwipePx = (safeW * 0.22f).roundToInt().coerceAtLeast(minSwipePx)
        val proportional = (abs(headingOffsetDeg) * safeW * 0.0024f).roundToInt()
            .coerceIn(minSwipePx, maxSwipePx)
        return if (headingOffsetDeg > 0f) -proportional else proportional
    }
}
