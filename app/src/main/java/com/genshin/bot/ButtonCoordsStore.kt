package com.genshin.bot

import android.content.Context
import android.content.SharedPreferences

enum class BotButton(
    val key: String,
    val shortLabel: String,
    val defaultX: Float,
    val defaultY: Float,
    val badgeColorHex: String
) {
    JOYSTICK("btn_joystick", "Cần đi", 0.165f, 0.755f, "#E11D48"),
    ATTACK("btn_attack", "Đánh", 0.800f, 0.770f, "#DC2626"),
    SKILL_E("btn_skill_e", "E", 0.725f, 0.855f, "#2563EB"),
    BURST_Q("btn_burst_q", "Q", 0.650f, 0.855f, "#D97706"),
    INTERACT("btn_interact", "T.Tác", 0.730f, 0.520f, "#059669"),
    GADGET("btn_gadget", "Đ.Cụ", 0.330f, 0.890f, "#7C3AED"),
    SLOT_1("btn_slot_1", "S1", 0.890f, 0.250f, "#0891B2"),
    SLOT_2("btn_slot_2", "S2", 0.890f, 0.350f, "#0891B2"),
    SLOT_3("btn_slot_3", "S3", 0.890f, 0.450f, "#0891B2")
}

enum class ScreenAspectPreset(val label: String) {
    RATIO_16_9("16:9"),
    RATIO_19_5_9("19.5:9"),
    RATIO_20_9("20:9")
}

object ButtonCoordsStore {
    private const val PREFS_NAME = "genshin_bot_coords"
    const val MIN_PCT = 0.01f
    const val MAX_PCT = 0.99f

    // Nút Lướt không nằm trong 9 nút chuẩn: lưu riêng để không làm rối giao diện 9 nút cơ bản.
    const val DASH_KEY = "btn_dash"
    const val DASH_DEFAULT_X = 0.915f
    const val DASH_DEFAULT_Y = 0.865f

    @Volatile
    private var cachedCoords: Map<BotButton, Pair<Float, Float>>? = null

    @Volatile
    private var cachedDash: Pair<Float, Float>? = null

    fun clearCache() {
        cachedCoords = null
        cachedDash = null
    }

    fun normalizeCoord(
        x: Float,
        y: Float,
        fallbackX: Float,
        fallbackY: Float
    ): Pair<Float, Float> {
        val safeFallbackX = if (fallbackX.isFinite()) fallbackX else 0.5f
        val safeFallbackY = if (fallbackY.isFinite()) fallbackY else 0.5f
        val safeX = if (x.isFinite()) x else safeFallbackX
        val safeY = if (y.isFinite()) y else safeFallbackY
        return safeX.coerceIn(MIN_PCT, MAX_PCT) to safeY.coerceIn(MIN_PCT, MAX_PCT)
    }

    fun toScreenPixel(
        xPct: Float,
        yPct: Float,
        screenWidth: Int,
        screenHeight: Int,
        jitterX: Int = 0,
        jitterY: Int = 0,
        fallbackX: Float = 0.5f,
        fallbackY: Float = 0.5f
    ): Pair<Float, Float> {
        val safeW = screenWidth.coerceAtLeast(2)
        val safeH = screenHeight.coerceAtLeast(2)
        val maxX = (safeW - 2).coerceAtLeast(1).toFloat()
        val maxY = (safeH - 2).coerceAtLeast(1).toFloat()
        val safeFallbackX = if (fallbackX.isFinite()) fallbackX.coerceIn(0f, 1f) else 0.5f
        val safeFallbackY = if (fallbackY.isFinite()) fallbackY.coerceIn(0f, 1f) else 0.5f
        val clampedPctX = (if (xPct.isFinite()) xPct else safeFallbackX).coerceIn(0f, 1f)
        val clampedPctY = (if (yPct.isFinite()) yPct else safeFallbackY).coerceIn(0f, 1f)

        val px = (safeW * clampedPctX + jitterX).coerceIn(1f, maxX)
        val py = (safeH * clampedPctY + jitterY).coerceIn(1f, maxY)
        return px to py
    }

    fun fromScreenPixel(
        px: Float,
        py: Float,
        screenWidth: Int,
        screenHeight: Int,
        fallbackX: Float = 0.5f,
        fallbackY: Float = 0.5f
    ): Pair<Float, Float> {
        if (screenWidth <= 0 || screenHeight <= 0 || !px.isFinite() || !py.isFinite()) {
            return normalizeCoord(fallbackX, fallbackY, 0.5f, 0.5f)
        }
        return normalizeCoord(px / screenWidth.toFloat(), py / screenHeight.toFloat(), fallbackX, fallbackY)
    }

    fun readFrom(prefs: SharedPreferences, button: BotButton): Pair<Float, Float> {
        val rawX = SafePrefs.getFloatSafe(prefs, "${button.key}_x", button.defaultX)
        val rawY = SafePrefs.getFloatSafe(prefs, "${button.key}_y", button.defaultY)
        return normalizeCoord(rawX, rawY, button.defaultX, button.defaultY)
    }

    fun readAllFrom(prefs: SharedPreferences): Map<BotButton, Pair<Float, Float>> {
        return BotButton.entries.associateWith { button -> readFrom(prefs, button) }
    }

    fun readDashFrom(prefs: SharedPreferences): Pair<Float, Float> {
        val rawX = SafePrefs.getFloatSafe(prefs, "${DASH_KEY}_x", DASH_DEFAULT_X)
        val rawY = SafePrefs.getFloatSafe(prefs, "${DASH_KEY}_y", DASH_DEFAULT_Y)
        return normalizeCoord(rawX, rawY, DASH_DEFAULT_X, DASH_DEFAULT_Y)
    }

    fun getDash(context: Context): Pair<Float, Float> {
        cachedDash?.let { return it }
        val loaded = runCatching {
            readDashFrom(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
        }.getOrElse { DASH_DEFAULT_X to DASH_DEFAULT_Y }
        cachedDash = loaded
        return loaded
    }

    fun setDash(context: Context, x: Float, y: Float) {
        val (nx, ny) = normalizeCoord(x, y, DASH_DEFAULT_X, DASH_DEFAULT_Y)
        cachedDash = nx to ny
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putFloat("${DASH_KEY}_x", nx)
                .putFloat("${DASH_KEY}_y", ny)
                .apply()
        }
    }

    fun get(context: Context, button: BotButton): Pair<Float, Float> {
        cachedCoords?.get(button)?.let { return it }
        return getAll(context)[button]
            ?: normalizeCoord(button.defaultX, button.defaultY, button.defaultX, button.defaultY)
    }

    fun getAll(context: Context): Map<BotButton, Pair<Float, Float>> {
        cachedCoords?.let { return it }
        val loaded = runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            readAllFrom(prefs)
        }.getOrElse {
            BotButton.entries.associateWith { btn -> btn.defaultX to btn.defaultY }
        }
        cachedCoords = loaded
        return loaded
    }

    fun set(context: Context, button: BotButton, x: Float, y: Float) {
        val (nx, ny) = normalizeCoord(x, y, button.defaultX, button.defaultY)
        cachedCoords = cachedCoords?.toMutableMap()?.apply { put(button, nx to ny) }
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putFloat("${button.key}_x", nx)
                .putFloat("${button.key}_y", ny)
                .apply()
        }
    }

    fun saveAll(context: Context, coords: Map<BotButton, Pair<Float, Float>>) {
        val normalized = BotButton.entries.associateWith { btn ->
            val raw = coords[btn] ?: (btn.defaultX to btn.defaultY)
            normalizeCoord(raw.first, raw.second, btn.defaultX, btn.defaultY)
        }
        cachedCoords = normalized
        runCatching {
            val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            normalized.forEach { (btn, pair) ->
                editor.putFloat("${btn.key}_x", pair.first)
                editor.putFloat("${btn.key}_y", pair.second)
            }
            editor.apply()
        }
    }

    fun presetCoords(preset: ScreenAspectPreset): Map<BotButton, Pair<Float, Float>> {
        val raw = when (preset) {
            ScreenAspectPreset.RATIO_16_9 -> mapOf(
                BotButton.JOYSTICK to (0.140f to 0.755f),
                BotButton.ATTACK to (0.835f to 0.770f),
                BotButton.SKILL_E to (0.750f to 0.855f),
                BotButton.BURST_Q to (0.665f to 0.855f),
                BotButton.INTERACT to (0.745f to 0.520f),
                BotButton.GADGET to (0.310f to 0.890f),
                BotButton.SLOT_1 to (0.915f to 0.250f),
                BotButton.SLOT_2 to (0.915f to 0.355f),
                BotButton.SLOT_3 to (0.915f to 0.460f)
            )
            ScreenAspectPreset.RATIO_19_5_9 -> mapOf(
                BotButton.JOYSTICK to (0.160f to 0.755f),
                BotButton.ATTACK to (0.805f to 0.770f),
                BotButton.SKILL_E to (0.730f to 0.855f),
                BotButton.BURST_Q to (0.655f to 0.855f),
                BotButton.INTERACT to (0.735f to 0.520f),
                BotButton.GADGET to (0.325f to 0.890f),
                BotButton.SLOT_1 to (0.895f to 0.250f),
                BotButton.SLOT_2 to (0.895f to 0.350f),
                BotButton.SLOT_3 to (0.895f to 0.450f)
            )
            ScreenAspectPreset.RATIO_20_9 -> mapOf(
                BotButton.JOYSTICK to (0.170f to 0.755f),
                BotButton.ATTACK to (0.795f to 0.770f),
                BotButton.SKILL_E to (0.720f to 0.855f),
                BotButton.BURST_Q to (0.645f to 0.855f),
                BotButton.INTERACT to (0.725f to 0.520f),
                BotButton.GADGET to (0.335f to 0.890f),
                BotButton.SLOT_1 to (0.885f to 0.250f),
                BotButton.SLOT_2 to (0.885f to 0.350f),
                BotButton.SLOT_3 to (0.885f to 0.450f)
            )
        }
        return BotButton.entries.associateWith { btn ->
            val p = raw[btn] ?: (btn.defaultX to btn.defaultY)
            normalizeCoord(p.first, p.second, btn.defaultX, btn.defaultY)
        }
    }

    fun applyPreset(context: Context, preset: ScreenAspectPreset): Map<BotButton, Pair<Float, Float>> {
        val coords = presetCoords(preset)
        saveAll(context, coords)
        return coords
    }

    fun resetAll(context: Context) {
        cachedCoords = BotButton.entries.associateWith { btn -> btn.defaultX to btn.defaultY }
        cachedDash = DASH_DEFAULT_X to DASH_DEFAULT_Y
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply()
        }
    }
}
