package com.genshin.bot

import android.graphics.Bitmap
import android.os.SystemClock
import java.util.Locale
import kotlin.math.max
import kotlin.math.sqrt

/** 5 mẫu ảnh 2D học 1 chạm từ màn hình thật, lưu tại `filesDir/vision_templates/`. */
enum class VisionTemplateSlot(
    val id: String,
    val label: String,
    val defaultThreshold: Float
) {
    INTERACT_KEY("interact_key", "Nút Mở chìa / T.Tác", 0.78f),
    DOMAIN_COMPLETE("domain_complete", "Banner Hoàn thành", 0.80f),
    ANCIENT_TREE("ancient_tree", "Nút Cổ Thụ Địa Mạch", 0.78f),
    RESIN_TARGET("resin_target", "Hàng/Icon loại Nhựa", 0.78f),
    CONTINUE_BUTTON("continue_button", "Nút Khiêu chiến tiếp", 0.78f);

    companion object {
        fun fromId(id: String?): VisionTemplateSlot? = entries.firstOrNull { it.id == id }
    }
}

/** Ảnh xám 8-bit thuần Kotlin (0..255) phục vụ so khớp ZNCC tốc độ cao và chạy được JUnit thuần JVM. */
class GrayImage(
    val width: Int,
    val height: Int,
    val pixels: ByteArray
) {
    init {
        require(width > 0 && height > 0) { "GrayImage dimensions must be positive" }
        require(pixels.size >= width * height) { "GrayImage pixel buffer too small" }
    }

    fun pixelAt(x: Int, y: Int): Int = pixels[y * width + x].toInt() and 0xFF
}

/** Kết quả so khớp ZNCC của 1 mẫu 2D trên vùng ROI tìm kiếm. */
data class TemplateMatchResult(
    val slot: VisionTemplateSlot?,
    val score: Float,
    val threshold: Float,
    val matched: Boolean,
    val centerXPct: Float,
    val centerYPct: Float,
    val matchedRoi: VisionRoi,
    val elapsedMs: Long = 0L
) {
    fun formatDebugLabel(): String {
        val tag = slot?.name ?: "TPL"
        return String.format(Locale.US, "%s: %.2f%s", tag, score, if (matched) " OK" else "")
    }
}

/**
 * Mắt 2D thuần Kotlin dùng Downscaled Grayscale ZNCC (Zero-Mean Normalized Cross-Correlation).
 * Quét trên vùng ROI mở rộng ±8% quanh vị trí đã học với chiến lược coarse-to-fine (< 15ms trên mobile).
 */
object TemplateVisionEngine {

    const val SEARCH_MARGIN_PCT = 0.08f
    const val DEFAULT_MAX_TEMPLATE_DIM = 48
    const val MIN_STD_NORM = 1e-3

    /** Tính hệ số giảm kích thước sao cho cạnh lớn nhất của mẫu <= [maxDim] (giữ thời gian ZNCC < 15ms). */
    fun computeScaleDivisor(
        rawWidth: Int,
        rawHeight: Int,
        maxDim: Int = DEFAULT_MAX_TEMPLATE_DIM
    ): Int {
        val longest = max(rawWidth, rawHeight).coerceAtLeast(1)
        val safeMax = maxDim.coerceAtLeast(8)
        return ((longest + safeMax - 1) / safeMax).coerceAtLeast(1)
    }

    /** Mở rộng khung ROI đã học thêm ±[marginPct] (mặc định ±8%) theo cả 4 hướng. */
    fun expandSearchRoi(
        learnedRoi: VisionRoi,
        marginPct: Float = SEARCH_MARGIN_PCT
    ): VisionRoi {
        val c = learnedRoi.clamped()
        val m = marginPct.coerceIn(0f, 0.30f)
        return VisionRoi(
            leftPct = (c.leftPct - m).coerceIn(0f, 0.96f),
            topPct = (c.topPct - m).coerceIn(0f, 0.96f),
            rightPct = (c.rightPct + m).coerceIn(0.04f, 1f),
            bottomPct = (c.bottomPct + m).coerceIn(0.04f, 1f)
        ).clamped()
    }

    fun rgbToGrayImage(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        scaleDivisor: Int = 1
    ): GrayImage {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        val div = scaleDivisor.coerceAtLeast(1)
        val outW = (safeW / div).coerceAtLeast(1)
        val outH = (safeH / div).coerceAtLeast(1)
        val out = ByteArray(outW * outH)
        var dst = 0
        for (oy in 0 until outH) {
            val sy = (oy * div).coerceAtMost(safeH - 1)
            val rowOff = sy * safeW
            for (ox in 0 until outW) {
                val sx = (ox * div).coerceAtMost(safeW - 1)
                val px = argbPixels[rowOff + sx]
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val luma = (r * 77 + g * 150 + b * 29) shr 8
                out[dst++] = luma.toByte()
            }
        }
        return GrayImage(outW, outH, out)
    }

    fun bitmapToGrayImage(bitmap: Bitmap, scaleDivisor: Int = 1): GrayImage {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return rgbToGrayImage(pixels, w, h, scaleDivisor)
    }

    /** Tính ZNCC giữa [template] và cửa sổ cùng kích thước tại `(offsetX, offsetY)` trong [search]. */
    fun computeZnccAt(
        search: GrayImage,
        template: GrayImage,
        offsetX: Int,
        offsetY: Int,
        templateMean: Double,
        templateNorm: Double
    ): Float {
        if (templateNorm < MIN_STD_NORM) return 0f
        val tw = template.width
        val th = template.height
        if (offsetX < 0 || offsetY < 0 || offsetX + tw > search.width || offsetY + th > search.height) {
            return 0f
        }
        val n = tw * th
        val sPix = search.pixels
        val tPix = template.pixels
        val sw = search.width

        var sumS = 0L
        var sumSS = 0L
        var sumST = 0L
        var tIdx = 0
        for (y in 0 until th) {
            var sIdx = (offsetY + y) * sw + offsetX
            for (x in 0 until tw) {
                val sv = sPix[sIdx++].toInt() and 0xFF
                val tv = tPix[tIdx++].toInt() and 0xFF
                sumS += sv
                sumSS += (sv * sv).toLong()
                sumST += (sv * tv).toLong()
            }
        }

        val meanS = sumS.toDouble() / n.toDouble()
        val varS = sumSS.toDouble() - n.toDouble() * meanS * meanS
        if (varS < MIN_STD_NORM) return 0f
        val denom = templateNorm * sqrt(varS)
        if (denom < MIN_STD_NORM) return 0f

        val cov = sumST.toDouble() - sumS.toDouble() * templateMean
        return (cov / denom).toFloat().coerceIn(-1f, 1f)
    }

    /**
     * Tìm vị trí khớp ZNCC cao nhất của [templateGray] trong [searchGray] (2 vòng coarse-to-fine).
     * Trả về tâm khớp theo tỉ lệ màn hình `[0f..1f]` dựa trên [searchRoi].
     */
    fun matchInGrayRoi(
        searchGray: GrayImage,
        templateGray: GrayImage,
        searchRoi: VisionRoi,
        threshold: Float,
        slot: VisionTemplateSlot? = null,
        elapsedMsProvider: (() -> Long)? = null
    ): TemplateMatchResult {
        val startMs = elapsedMsProvider?.invoke() ?: safeElapsedMs()
        val roi = searchRoi.clamped()
        val tw = templateGray.width
        val th = templateGray.height
        val sw = searchGray.width
        val sh = searchGray.height

        if (tw > sw || th > sh) {
            return TemplateMatchResult(
                slot = slot,
                score = 0f,
                threshold = threshold,
                matched = false,
                centerXPct = (roi.leftPct + roi.rightPct) * 0.5f,
                centerYPct = (roi.topPct + roi.bottomPct) * 0.5f,
                matchedRoi = roi,
                elapsedMs = ((elapsedMsProvider?.invoke() ?: safeElapsedMs()) - startMs).coerceAtLeast(0L)
            )
        }

        val n = tw * th
        var sumT = 0L
        var sumTT = 0L
        for (i in 0 until n) {
            val tv = templateGray.pixels[i].toInt() and 0xFF
            sumT += tv
            sumTT += (tv * tv).toLong()
        }
        val meanT = sumT.toDouble() / n.toDouble()
        val varT = sumTT.toDouble() - n.toDouble() * meanT * meanT
        if (varT < MIN_STD_NORM) {
            return TemplateMatchResult(
                slot = slot,
                score = 0f,
                threshold = threshold,
                matched = false,
                centerXPct = (roi.leftPct + roi.rightPct) * 0.5f,
                centerYPct = (roi.topPct + roi.bottomPct) * 0.5f,
                matchedRoi = roi,
                elapsedMs = ((elapsedMsProvider?.invoke() ?: safeElapsedMs()) - startMs).coerceAtLeast(0L)
            )
        }
        val normT = sqrt(varT)

        val maxX = sw - tw
        val maxY = sh - th
        val coarseStep = if (max(maxX, maxY) >= 6) 2 else 1

        var bestScore = -1f
        var bestX = 0
        var bestY = 0

        var y = 0
        while (y <= maxY) {
            var x = 0
            while (x <= maxX) {
                val sc = computeZnccAt(searchGray, templateGray, x, y, meanT, normT)
                if (sc > bestScore) {
                    bestScore = sc
                    bestX = x
                    bestY = y
                }
                x += coarseStep
            }
            y += coarseStep
        }

        if (coarseStep > 1) {
            val refineMinX = (bestX - coarseStep).coerceAtLeast(0)
            val refineMaxX = (bestX + coarseStep).coerceAtMost(maxX)
            val refineMinY = (bestY - coarseStep).coerceAtLeast(0)
            val refineMaxY = (bestY + coarseStep).coerceAtMost(maxY)
            for (ry in refineMinY..refineMaxY) {
                for (rx in refineMinX..refineMaxX) {
                    val sc = computeZnccAt(searchGray, templateGray, rx, ry, meanT, normT)
                    if (sc > bestScore) {
                        bestScore = sc
                        bestX = rx
                        bestY = ry
                    }
                }
            }
        }

        val finalScore = bestScore.coerceIn(0f, 1f)
        val roiW = roi.rightPct - roi.leftPct
        val roiH = roi.bottomPct - roi.topPct
        val matchLeftPct = (roi.leftPct + (bestX.toFloat() / sw.toFloat()) * roiW).coerceIn(0f, 1f)
        val matchTopPct = (roi.topPct + (bestY.toFloat() / sh.toFloat()) * roiH).coerceIn(0f, 1f)
        val matchRightPct = (roi.leftPct + ((bestX + tw).toFloat() / sw.toFloat()) * roiW).coerceIn(0f, 1f)
        val matchBottomPct = (roi.topPct + ((bestY + th).toFloat() / sh.toFloat()) * roiH).coerceIn(0f, 1f)
        val centerX = ((matchLeftPct + matchRightPct) * 0.5f)
            .coerceIn(ButtonCoordsStore.MIN_PCT, ButtonCoordsStore.MAX_PCT)
        val centerY = ((matchTopPct + matchBottomPct) * 0.5f)
            .coerceIn(ButtonCoordsStore.MIN_PCT, ButtonCoordsStore.MAX_PCT)

        val elapsed = ((elapsedMsProvider?.invoke() ?: safeElapsedMs()) - startMs).coerceAtLeast(0L)
        return TemplateMatchResult(
            slot = slot,
            score = finalScore,
            threshold = threshold,
            matched = finalScore >= threshold,
            centerXPct = centerX,
            centerYPct = centerY,
            matchedRoi = VisionRoi(matchLeftPct, matchTopPct, matchRightPct, matchBottomPct).clamped(),
            elapsedMs = elapsed
        )
    }

    private fun safeElapsedMs(): Long = runCatching { SystemClock.elapsedRealtime() }.getOrElse { System.currentTimeMillis() }
}
