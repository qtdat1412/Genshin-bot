package com.genshin.bot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Metadata chuẩn hóa của 1 mẫu 2D lưu tại `filesDir/vision_templates/<id>.json`. */
data class VisionTemplateMeta(
    val slot: VisionTemplateSlot,
    val roi: VisionRoi,
    val scaleDivisor: Int,
    val savedAtMs: Long
) {
    val centerXPct: Float get() = (roi.leftPct + roi.rightPct) * 0.5f
    val centerYPct: Float get() = (roi.topPct + roi.bottomPct) * 0.5f

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", slot.id)
        put("leftPct", roi.leftPct.toDouble())
        put("topPct", roi.topPct.toDouble())
        put("rightPct", roi.rightPct.toDouble())
        put("bottomPct", roi.bottomPct.toDouble())
        put("scaleDivisor", scaleDivisor)
        put("savedAtMs", savedAtMs)
    }

    companion object {
        fun fromJson(slot: VisionTemplateSlot, json: JSONObject): VisionTemplateMeta? {
            val l = json.optDouble("leftPct", Double.NaN).toFloat()
            val t = json.optDouble("topPct", Double.NaN).toFloat()
            val r = json.optDouble("rightPct", Double.NaN).toFloat()
            val b = json.optDouble("bottomPct", Double.NaN).toFloat()
            if (!l.isFinite() || !t.isFinite() || !r.isFinite() || !b.isFinite()) return null
            val div = json.optInt("scaleDivisor", 1).coerceIn(1, 32)
            val savedAt = json.optLong("savedAtMs", 0L)
            return VisionTemplateMeta(
                slot = slot,
                roi = VisionRoi(l, t, r, b).clamped(),
                scaleDivisor = div,
                savedAtMs = savedAt
            )
        }
    }
}

/**
 * Kho lưu trữ và so khớp 5 mẫu ảnh 2D học 1 chạm trong `filesDir/vision_templates/`.
 * Cache ảnh xám đã giảm kích thước trên RAM để mỗi lần so khớp ZNCC không phải đọc ổ đĩa.
 */
object VisionTemplateStore {

    const val DIR_NAME = "vision_templates"

    private data class CachedTemplate(
        val meta: VisionTemplateMeta,
        val gray: GrayImage
    )

    private val cache = ConcurrentHashMap<VisionTemplateSlot, CachedTemplate>()

    fun templatesDir(context: Context): File {
        val dir = File(context.applicationContext.filesDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun imageFile(context: Context, slot: VisionTemplateSlot): File =
        File(templatesDir(context), "${slot.id}.png")

    private fun metaFile(context: Context, slot: VisionTemplateSlot): File =
        File(templatesDir(context), "${slot.id}.json")

    /** ROI mặc định gọn để chụp mẫu 1 chạm theo đúng tọa độ nút đã căn của người dùng. */
    fun defaultCaptureRoi(
        context: Context,
        slot: VisionTemplateSlot,
        claimMode: DomainClaimMode = DomainClaimMode.CONDENSED
    ): VisionRoi = when (slot) {
        VisionTemplateSlot.INTERACT_KEY,
        VisionTemplateSlot.ANCIENT_TREE -> {
            val (ix, iy) = ButtonCoordsStore.get(context, BotButton.INTERACT)
            VisionRoi.around(ix, iy, halfWidthPct = 0.085f, halfHeightPct = 0.055f)
        }
        VisionTemplateSlot.DOMAIN_COMPLETE -> {
            VisionRoi(0.32f, 0.14f, 0.68f, 0.27f)
        }
        VisionTemplateSlot.RESIN_TARGET -> {
            val extraBtn = when (claimMode) {
                DomainClaimMode.ORIGINAL -> DomainExtraButton.ORIGINAL_RESIN
                else -> DomainExtraButton.CONDENSED_RESIN
            }
            val (rx, ry) = ButtonCoordsStore.getExtra(context, extraBtn)
            VisionRoi.around(rx, ry, halfWidthPct = 0.11f, halfHeightPct = 0.050f)
        }
        VisionTemplateSlot.CONTINUE_BUTTON -> {
            val (cx, cy) = ButtonCoordsStore.getExtra(context, DomainExtraButton.CONTINUE_CHALLENGE)
            VisionRoi.around(cx, cy, halfWidthPct = 0.10f, halfHeightPct = 0.050f)
        }
    }

    /** Chụp mẫu thật từ `MediaProjection`, lưu PNG + JSON xuống `filesDir/vision_templates/` và cập nhật cache. */
    fun captureFromScreen(
        context: Context,
        slot: VisionTemplateSlot,
        captureRoi: VisionRoi
    ): VisionTemplateMeta? {
        val capture = ScreenCaptureService.instance ?: return null
        val roi = captureRoi.clamped()
        val bmp = capture.cropRoiBitmap(roi.leftPct, roi.topPct, roi.rightPct, roi.bottomPct) ?: return null
        return try {
            saveTemplateBitmap(context, slot, bmp, roi)
        } finally {
            if (!bmp.isRecycled) runCatching { bmp.recycle() }
        }
    }

    fun saveTemplateBitmap(
        context: Context,
        slot: VisionTemplateSlot,
        bitmap: Bitmap,
        roi: VisionRoi
    ): VisionTemplateMeta? {
        if (bitmap.isRecycled || bitmap.width < 8 || bitmap.height < 8) return null
        val clamped = roi.clamped()
        val div = TemplateVisionEngine.computeScaleDivisor(bitmap.width, bitmap.height)
        val gray = TemplateVisionEngine.bitmapToGrayImage(bitmap, div)
        val meta = VisionTemplateMeta(
            slot = slot,
            roi = clamped,
            scaleDivisor = div,
            savedAtMs = System.currentTimeMillis()
        )
        return runCatching {
            val png = imageFile(context, slot)
            png.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            metaFile(context, slot).writeText(meta.toJson().toString())
            cache[slot] = CachedTemplate(meta, gray)
            meta
        }.getOrNull()
    }

    fun hasTemplate(context: Context, slot: VisionTemplateSlot): Boolean {
        if (cache.containsKey(slot)) return true
        return imageFile(context, slot).exists() && metaFile(context, slot).exists()
    }

    fun learnedCount(context: Context): Int =
        VisionTemplateSlot.entries.count { hasTemplate(context, it) }

    fun getMeta(context: Context, slot: VisionTemplateSlot): VisionTemplateMeta? =
        loadCached(context, slot)?.meta

    fun deleteTemplate(context: Context, slot: VisionTemplateSlot): Boolean {
        cache.remove(slot)
        val a = imageFile(context, slot).delete()
        val b = metaFile(context, slot).delete()
        return a || b
    }

    private fun loadCached(context: Context, slot: VisionTemplateSlot): CachedTemplate? {
        cache[slot]?.let { return it }
        val png = imageFile(context, slot)
        val jsonFile = metaFile(context, slot)
        if (!png.exists() || !jsonFile.exists()) return null
        return runCatching {
            val json = JSONObject(jsonFile.readText())
            val meta = VisionTemplateMeta.fromJson(slot, json) ?: return@runCatching null
            val bmp = BitmapFactory.decodeFile(png.absolutePath) ?: return@runCatching null
            try {
                val gray = TemplateVisionEngine.bitmapToGrayImage(bmp, meta.scaleDivisor)
                CachedTemplate(meta, gray).also { cache[slot] = it }
            } finally {
                if (!bmp.isRecycled) runCatching { bmp.recycle() }
            }
        }.getOrNull()
    }

    /** So khớp ZNCC mẫu [slot] trên vùng ROI ±8% quanh vị trí đã học từ màn hình thật hiện tại. */
    fun matchFromScreen(
        context: Context,
        slot: VisionTemplateSlot,
        thresholdOverride: Float? = null
    ): TemplateMatchResult? {
        val entry = loadCached(context, slot) ?: return null
        val capture = ScreenCaptureService.instance ?: return null
        val searchRoi = TemplateVisionEngine.expandSearchRoi(entry.meta.roi, TemplateVisionEngine.SEARCH_MARGIN_PCT)
        val bmp = capture.cropRoiBitmap(searchRoi.leftPct, searchRoi.topPct, searchRoi.rightPct, searchRoi.bottomPct)
            ?: return null
        return try {
            val searchGray = TemplateVisionEngine.bitmapToGrayImage(bmp, entry.meta.scaleDivisor)
            TemplateVisionEngine.matchInGrayRoi(
                searchGray = searchGray,
                templateGray = entry.gray,
                searchRoi = searchRoi,
                threshold = thresholdOverride ?: slot.defaultThreshold,
                slot = slot
            )
        } finally {
            if (!bmp.isRecycled) runCatching { bmp.recycle() }
        }
    }

    fun matchAllFromScreen(context: Context): List<Pair<VisionTemplateSlot, TemplateMatchResult?>> =
        VisionTemplateSlot.entries.map { slot -> slot to matchFromScreen(context, slot) }
}
