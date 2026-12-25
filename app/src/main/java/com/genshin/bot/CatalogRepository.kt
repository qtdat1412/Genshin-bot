package com.genshin.bot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import org.json.JSONObject
import java.util.Calendar

data class CatalogItem(
    val id: String,
    val nameVi: String,
    val nameEn: String,
    val category: String,
    val subcategory: String,
    val regions: List<String>,
    val tags: List<String>,
    val iconLocal: String
) {
    val displayName: String
        get() = nameVi.ifBlank { nameEn }
}

object CatalogRepository {
    private const val WOOD_JSON = "7.3.wood_catalog.json"
    private const val MATERIAL_JSON = "7.4.materials_catalog.json"

    private var woodsCache: List<CatalogItem>? = null
    private var materialsCache: List<CatalogItem>? = null

    private val iconCache = object : LruCache<String, Bitmap>(12 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    fun getWoods(context: Context): List<CatalogItem> {
        woodsCache?.let { return it }
        return parseCatalog(context, WOOD_JSON).also { woodsCache = it }
    }

    fun getMaterials(context: Context): List<CatalogItem> {
        materialsCache?.let { return it }
        return parseCatalog(context, MATERIAL_JSON).also { materialsCache = it }
    }

    /** Lọc Sách Thiên Phú & Nguyên Liệu Vũ Khí mở trong ngày hôm nay */
    fun getTodayDomains(context: Context): List<CatalogItem> {
        val dayTag = when (Calendar.getInstance().get(Calendar.DAY_OF_WEEK)) {
            Calendar.MONDAY, Calendar.THURSDAY -> "monday_thursday_sunday"
            Calendar.TUESDAY, Calendar.FRIDAY -> "tuesday_friday_sunday"
            Calendar.WEDNESDAY, Calendar.SATURDAY -> "wednesday_saturday_sunday"
            else -> "sunday"
        }
        return getMaterials(context).filter { item ->
            if (dayTag == "sunday") {
                item.tags.any { it.endsWith("_sunday") }
            } else {
                dayTag in item.tags
            }
        }
    }

    /** Load icon PNG từ assets (tự cache trong RAM) */
    fun loadIcon(context: Context, assetPath: String): Bitmap? {
        if (assetPath.isBlank()) return null
        iconCache.get(assetPath)?.let { if (!it.isRecycled) return it }
        return runCatching {
            context.assets.open(assetPath).use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        }.getOrNull()?.also { bmp ->
            iconCache.put(assetPath, bmp)
        }
    }

    /** Giải phóng bộ đệm icon khi app xuống nền hoặc thiếu RAM */
    fun clearIconCache() {
        iconCache.evictAll()
    }

    private fun parseCatalog(context: Context, fileName: String): List<CatalogItem> {
        return runCatching {
            val raw = context.assets.open(fileName).bufferedReader().use { it.readText() }
            val arr = JSONObject(raw).optJSONArray("items") ?: return emptyList()
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        CatalogItem(
                            id = o.optString("id", ""),
                            nameVi = if (o.isNull("name_vi")) "" else o.optString("name_vi", ""),
                            nameEn = o.optString("name_en", ""),
                            category = o.optString("category", ""),
                            subcategory = o.optString("subcategory", ""),
                            regions = o.optJSONArray("regions").toStringList(),
                            tags = o.optJSONArray("tags").toStringList(),
                            iconLocal = if (o.isNull("icon_local")) "" else o.optString("icon_local", "")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun org.json.JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return List(length()) { optString(it, "") }.filter { it.isNotBlank() }
    }
}