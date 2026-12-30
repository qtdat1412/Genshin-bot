package com.genshin.bot

import android.graphics.Color
import android.media.Image
import kotlin.math.abs
import kotlin.math.atan2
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
    val reason: String = if (ready) "Đầy" else "Chưa đầy",
    val usedLearnedSample: Boolean = false
)

/** Khối đo thô tại nút Q: mẫu tâm + 8 điểm vòng viền + RGB trung bình tâm. */
data class BurstMeasurement(
    val centerHsv: FloatArray,
    val ringHsvs: List<FloatArray>,
    val centerRed: Int,
    val centerGreen: Int,
    val centerBlue: Int
)

/**
 * Mẫu màu Q đầy năng lượng do người dùng học trực tiếp trong game cho 1 vị trí nhân vật.
 * So khớp theo HSV (tâm + trung vị vòng viền) kèm độ lệch cho phép; RGB chỉ để hiển thị.
 */
data class LearnedBurstSample(
    val centerHue: Float,
    val centerSat: Float,
    val centerVal: Float,
    val ringHue: Float,
    val ringSat: Float,
    val ringVal: Float,
    val red: Int = 0,
    val green: Int = 0,
    val blue: Int = 0,
    val hueTol: Float = DEFAULT_HUE_TOL,
    val satTol: Float = DEFAULT_SAT_TOL,
    val valTol: Float = DEFAULT_VAL_TOL
) {
    fun encode(): String = listOf(
        HEADER, centerHue, centerSat, centerVal, ringHue, ringSat, ringVal,
        red, green, blue, hueTol, satTol, valTol
    ).joinToString(";")

    fun shortLabel(): String =
        "H${centerHue.toInt()} S${(centerSat * 100).toInt()} V${(centerVal * 100).toInt()}"

    companion object {
        const val HEADER = "v1"
        const val DEFAULT_HUE_TOL = 24f
        const val DEFAULT_SAT_TOL = 0.18f
        const val DEFAULT_VAL_TOL = 0.20f

        /** Trả về null nếu dữ liệu hỏng -> bot tự lùi về thuật toán 7 nguyên tố. */
        fun decode(raw: String?): LearnedBurstSample? {
            if (raw.isNullOrBlank()) return null
            val p = raw.trim().split(';')
            if (p.size != 13 || p[0] != HEADER) return null
            val f = p.subList(1, 7).map { it.toFloatOrNull() ?: return null }
            if (f.any { !it.isFinite() }) return null
            val (cH, cS, cV) = Triple(f[0], f[1], f[2])
            val (rH, rS, rV) = Triple(f[3], f[4], f[5])
            if (cH !in 0f..360f || rH !in 0f..360f) return null
            if (listOf(cS, cV, rS, rV).any { it !in 0f..1f }) return null
            val rgb = p.subList(7, 10).map { it.toIntOrNull() ?: return null }
            if (rgb.any { it !in 0..255 }) return null
            val tol = p.subList(10, 13).map { it.toFloatOrNull() ?: return null }
            if (tol.any { !it.isFinite() }) return null
            return LearnedBurstSample(
                cH, cS, cV, rH, rS, rV,
                rgb[0], rgb[1], rgb[2],
                tol[0].coerceIn(5f, 90f),
                tol[1].coerceIn(0.03f, 0.6f),
                tol[2].coerceIn(0.03f, 0.6f)
            )
        }
    }
}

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

    private fun sanitizeUnit(v: Float): Float = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f

    private fun sanitizeHue(v: Float): Float {
        if (!v.isFinite()) return 0f
        val mod = v % 360f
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

    /**
     * Đánh giá trạng thái nút Q từ mẫu tâm + vòng 8 điểm.
     *
     * Chống nhiễu tia lửa/hiệu ứng skill: yêu cầu tối thiểu 3/8 điểm viền đồng thời đạt ngưỡng màu
     * nguyên tố (bỏ qua 1-2 tia lửa rời rạc) và ghép độ bão hòa + độ sáng trên cùng nguồn
     * (tâm hoặc vòng viền) để tránh báo nhầm trên nền sáng trắng hoặc nền tối.
     */
    fun evaluateBurstHsv(
        centerHsv: FloatArray,
        ringHsvs: List<FloatArray>,
        thresholds: BurstThresholds = BurstThresholds.DEFAULT
    ): BurstCheckResult {
        val cHue = sanitizeHue(centerHsv.getOrElse(0) { 0f })
        val cSat = sanitizeUnit(centerHsv.getOrElse(1) { 0f })
        val cVal = sanitizeUnit(centerHsv.getOrElse(2) { 0f })

        val count = ringHsvs.size
        val ringSats = FloatArray(count)
        val ringVals = FloatArray(count)
        var ringSatSum = 0f
        var ringValSum = 0f
        var maxRingSat = 0f
        var maxRingVal = 0f
        var ringPairedColoredCount = 0

        for (i in 0 until count) {
            val hsv = ringHsvs[i]
            val s = sanitizeUnit(hsv.getOrElse(1) { 0f })
            val v = sanitizeUnit(hsv.getOrElse(2) { 0f })
            ringSats[i] = s
            ringVals[i] = v
            ringSatSum += s
            ringValSum += v
            if (s > maxRingSat) maxRingSat = s
            if (v > maxRingVal) maxRingVal = v
            if (s >= thresholds.minColoredSat && v >= thresholds.minColoredVal) {
                ringPairedColoredCount++
            }
        }

        val avgRingSat = if (count > 0) ringSatSum / count else cSat
        val avgRingVal = if (count > 0) ringValSum / count else cVal
        if (count == 0) {
            maxRingSat = cSat
            maxRingVal = cVal
        }

        // Bỏ 2 điểm dị biệt cao nhất (tia lửa skill / chớp sáng nền) khi đủ mẫu vòng viền.
        val robustRingSat = if (count >= 3) {
            ringSats.sort()
            ringSats[count - 3]
        } else {
            avgRingSat
        }
        val robustRingVal = if (count >= 3) {
            ringVals.sort()
            ringVals[count - 3]
        } else {
            avgRingVal
        }

        val ringEffectiveSat = maxOf(avgRingSat, robustRingSat * 0.85f)
        val ringEffectiveVal = minOf(avgRingVal, robustRingVal)
        val minRingMatch = if (count >= 4) 3 else count

        val centerColored = cSat >= thresholds.minColoredSat && cVal >= thresholds.minColoredVal
        val ringColored = count > 0 && ringPairedColoredCount >= minRingMatch
        val isElementalColored = centerColored || ringColored

        val centerGlow = cSat >= thresholds.minGlowSat && cVal >= thresholds.minGlowVal
        val ringGlow = count > 0 &&
            ringEffectiveSat >= thresholds.minGlowSat &&
            ringEffectiveVal >= thresholds.minGlowVal &&
            ringEffectiveVal >= thresholds.minGlowRingVal
        val isElementalGlow = centerGlow || ringGlow

        val isBrightCoreGlow = cVal >= thresholds.minBrightCoreVal &&
            ringEffectiveVal >= thresholds.minBrightRingVal &&
            maxOf(cSat, robustRingSat) >= thresholds.minBrightMinSat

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

    /** 8 điểm quanh tâm nút Q, luôn kẹp trong 0..1 để nút sát mép màn hình không đọc ngoài ảnh. */
    fun ringSamplePoints(
        centerXPct: Float,
        centerYPct: Float,
        radiusXPct: Float,
        radiusYPct: Float
    ): List<Pair<Float, Float>> {
        val safeCx = if (centerXPct.isFinite()) centerXPct else 0.5f
        val safeCy = if (centerYPct.isFinite()) centerYPct else 0.5f
        val safeRx = if (radiusXPct.isFinite()) radiusXPct else 0f
        val safeRy = if (radiusYPct.isFinite()) radiusYPct else 0f
        return RING_ANGLES.map { ang ->
            val sx = (safeCx + cos(ang).toFloat() * safeRx).coerceIn(0f, 1f)
            val sy = (safeCy + sin(ang).toFloat() * safeRy).coerceIn(0f, 1f)
            sx to sy
        }
    }

    fun checkBurstReady(
        image: Image,
        qCenterXPct: Float,
        qCenterYPct: Float,
        ringRadiusXPct: Float = 0.013f,
        ringRadiusYPct: Float = 0.028f,
        thresholds: BurstThresholds = BurstThresholds.DEFAULT,
        sampleRadiusPx: Int = 2,
        learned: LearnedBurstSample? = null
    ): BurstCheckResult? {
        val m = measureBurst(image, qCenterXPct, qCenterYPct, ringRadiusXPct, ringRadiusYPct, sampleRadiusPx)
            ?: return null
        return evaluateBurst(m.centerHsv, m.ringHsvs, learned, thresholds)
    }

    fun measureBurst(
        image: Image,
        qCenterXPct: Float,
        qCenterYPct: Float,
        ringRadiusXPct: Float = 0.013f,
        ringRadiusYPct: Float = 0.028f,
        sampleRadiusPx: Int = 2
    ): BurstMeasurement? {
        val centerColor = sampleAverageRgb(image, qCenterXPct, qCenterYPct, radiusPx = sampleRadiusPx) ?: return null
        val cr = (centerColor shr 16) and 0xFF
        val cg = (centerColor shr 8) and 0xFF
        val cb = centerColor and 0xFF
        val centerHsv = rgbToHsv(cr, cg, cb)

        val ringHsvs = ArrayList<FloatArray>(RING_ANGLES.size)
        for ((sx, sy) in ringSamplePoints(qCenterXPct, qCenterYPct, ringRadiusXPct, ringRadiusYPct)) {
            val c = sampleAverageRgb(image, sx, sy, radiusPx = sampleRadiusPx) ?: continue
            ringHsvs.add(rgbToHsv((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF))
        }
        return BurstMeasurement(centerHsv, ringHsvs, cr, cg, cb)
    }

    // ==================== MẪU MÀU Q ĐÃ HỌC ====================

    /** Dưới ngưỡng bão hòa này thì sắc độ (hue) không đáng tin. */
    const val HUE_RELIABLE_SAT = 0.18f
    private const val MIN_LEARNABLE_VAL = 0.40f
    private const val MIN_LEARNABLE_SAT = 0.10f

    /**
     * Kiểm tra khung hình có đủ độ sáng và sắc thái của nút Q đang đầy hay không
     * (chặn trường hợp bấm Học nhầm lúc Q đang tối/xám chưa nạp hoặc màn hình đen).
     */
    fun isPlausibleChargedSample(centerHsv: FloatArray, ringHsvs: List<FloatArray>): Boolean {
        val f = features(centerHsv, ringHsvs)
        return maxOf(f.cVal, f.rVal) >= MIN_LEARNABLE_VAL &&
            maxOf(f.cSat, f.rSat) >= MIN_LEARNABLE_SAT
    }

    fun isPlausibleChargedSample(m: BurstMeasurement): Boolean =
        isPlausibleChargedSample(m.centerHsv, m.ringHsvs)

    fun median(values: FloatArray): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.copyOf().also { it.sort() }
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2f
    }

    /** Khoảng cách sắc độ trên vòng tròn màu (0..180). */
    fun hueDistance(a: Float, b: Float): Float {
        val d = abs(sanitizeHue(a) - sanitizeHue(b)) % 360f
        return if (d > 180f) 360f - d else d
    }

    /** Trung bình sắc độ trên vòng tròn, trọng số theo bão hòa; null nếu toàn màu xám. */
    fun circularMeanHue(hsvs: List<FloatArray>, minSat: Float = 0.12f): Float? {
        var x = 0.0
        var y = 0.0
        var weight = 0.0
        for (hsv in hsvs) {
            val s = sanitizeUnit(hsv.getOrElse(1) { 0f })
            if (s < minSat) continue
            val rad = Math.toRadians(sanitizeHue(hsv.getOrElse(0) { 0f }).toDouble())
            x += cos(rad) * s
            y += sin(rad) * s
            weight += s
        }
        if (weight <= 1e-6) return null
        val deg = Math.toDegrees(atan2(y, x)).toFloat()
        return sanitizeHue(deg)
    }

    private data class BurstFeatures(
        val cHue: Float, val cSat: Float, val cVal: Float,
        val rHue: Float, val rSat: Float, val rVal: Float,
        val avgRingSat: Float, val avgRingVal: Float
    )

    private fun features(centerHsv: FloatArray, ringHsvs: List<FloatArray>): BurstFeatures {
        val cHue = sanitizeHue(centerHsv.getOrElse(0) { 0f })
        val cSat = sanitizeUnit(centerHsv.getOrElse(1) { 0f })
        val cVal = sanitizeUnit(centerHsv.getOrElse(2) { 0f })
        if (ringHsvs.isEmpty()) return BurstFeatures(cHue, cSat, cVal, cHue, cSat, cVal, cSat, cVal)
        val sats = FloatArray(ringHsvs.size) { sanitizeUnit(ringHsvs[it].getOrElse(1) { 0f }) }
        val vals = FloatArray(ringHsvs.size) { sanitizeUnit(ringHsvs[it].getOrElse(2) { 0f }) }
        return BurstFeatures(
            cHue, cSat, cVal,
            circularMeanHue(ringHsvs) ?: cHue,
            median(sats), median(vals),
            sats.average().toFloat(), vals.average().toFloat()
        )
    }

    /** Học mẫu 1 chạm: dùng trung vị vòng viền để 1-2 tia lửa skill không làm lệch mẫu. */
    fun learnBurstSample(
        centerHsv: FloatArray,
        ringHsvs: List<FloatArray>,
        red: Int = 0,
        green: Int = 0,
        blue: Int = 0
    ): LearnedBurstSample {
        val f = features(centerHsv, ringHsvs)
        return LearnedBurstSample(
            centerHue = f.cHue,
            centerSat = f.cSat,
            centerVal = f.cVal,
            ringHue = f.rHue,
            ringSat = f.rSat,
            ringVal = f.rVal,
            red = red.coerceIn(0, 255),
            green = green.coerceIn(0, 255),
            blue = blue.coerceIn(0, 255)
        )
    }

    fun learnBurstSample(m: BurstMeasurement): LearnedBurstSample =
        learnBurstSample(m.centerHsv, m.ringHsvs, m.centerRed, m.centerGreen, m.centerBlue)

    private fun within(measured: Float, ref: Float, tol: Float): Boolean =
        measured >= ref - tol && measured <= ref + tol * 2f

    /**
     * So khớp với mẫu đã học. Mẫu có màu rõ: chỉ cần tâm HOẶC vòng viền khớp (kể cả sắc độ).
     * Mẫu nhạt màu (VD Băng sáng): bắt buộc cả tâm VÀ viền khớp để tránh nhầm với nền trời sáng.
     */
    fun matchLearnedBurst(
        learned: LearnedBurstSample,
        centerHsv: FloatArray,
        ringHsvs: List<FloatArray>
    ): BurstCheckResult {
        val f = features(centerHsv, ringHsvs)
        val l = learned

        val centerHueOk = l.centerSat < HUE_RELIABLE_SAT || hueDistance(f.cHue, l.centerHue) <= l.hueTol
        val centerMatch = within(f.cSat, l.centerSat, l.satTol) &&
            within(f.cVal, l.centerVal, l.valTol) && centerHueOk

        val ringHueOk = l.ringSat < HUE_RELIABLE_SAT || hueDistance(f.rHue, l.ringHue) <= l.hueTol
        val ringMatch = within(f.rSat, l.ringSat, l.satTol) &&
            within(f.rVal, l.ringVal, l.valTol) && ringHueOk

        val colorful = maxOf(l.centerSat, l.ringSat) >= HUE_RELIABLE_SAT
        val ready = if (colorful) centerMatch || ringMatch else centerMatch && ringMatch

        return BurstCheckResult(
            ready = ready,
            centerHue = f.cHue,
            centerSat = f.cSat,
            centerVal = f.cVal,
            avgRingSat = f.avgRingSat,
            avgRingVal = f.avgRingVal,
            maxRingSat = f.rSat,
            maxRingVal = f.rVal,
            reason = if (ready) "Khớp mẫu đã học" else "Lệch mẫu đã học",
            usedLearnedSample = true
        )
    }

    /** Có mẫu đã học thì so khớp mẫu, chưa có thì lùi về thuật toán 7 nguyên tố. */
    fun evaluateBurst(
        centerHsv: FloatArray,
        ringHsvs: List<FloatArray>,
        learned: LearnedBurstSample?,
        thresholds: BurstThresholds = BurstThresholds.DEFAULT
    ): BurstCheckResult = if (learned != null) {
        matchLearnedBurst(learned, centerHsv, ringHsvs)
    } else {
        evaluateBurstHsv(centerHsv, ringHsvs, thresholds)
    }
}

/** Lưu mẫu màu Q đã học cho từng vị trí nhân vật 1..4. */
object BurstSampleStore {
    const val PREFS_NAME = "genshin_bot_q_samples"

    fun key(slot: Int): String = "q_sample_slot_$slot"

    fun loadFrom(prefs: android.content.SharedPreferences): Array<LearnedBurstSample?> =
        Array(4) { i -> LearnedBurstSample.decode(SafePrefs.getStringSafe(prefs, key(i + 1), null)) }

    fun load(context: android.content.Context): Array<LearnedBurstSample?> = runCatching {
        loadFrom(context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE))
    }.getOrElse { arrayOfNulls(4) }

    fun save(context: android.content.Context, slot: Int, sample: LearnedBurstSample?) {
        if (slot !in 1..4) return
        runCatching {
            val editor = context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE).edit()
            if (sample == null) editor.remove(key(slot)) else editor.putString(key(slot), sample.encode())
            editor.apply()
        }
    }

    fun clearAll(context: android.content.Context) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE).edit().clear().apply()
        }
    }
}
