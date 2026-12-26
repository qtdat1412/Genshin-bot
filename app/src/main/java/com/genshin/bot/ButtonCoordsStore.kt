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

object ButtonCoordsStore {
    private const val PREFS_NAME = "genshin_bot_coords"
    const val MIN_PCT = 0.01f
    const val MAX_PCT = 0.99f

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
        val safeFx = if (fallbackX.isFinite()) fallbackX.coerceIn(0f, 1f) else 0.5f
        val safeFy = if (fallbackY.isFinite()) fallbackY.coerceIn(0f, 1f) else 0.5f
        val clampedX = (if (xPct.isFinite()) xPct else safeFx).coerceIn(0f, 1f)
        val clampedY = (if (yPct.isFinite()) yPct else safeFy).coerceIn(0f, 1f)
        val px = (safeW * clampedX + jitterX).coerceIn(1f, maxX)
        val py = (safeH * clampedY + jitterY).coerceIn(1f, maxY)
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

    // Nút Lướt không nằm trong 9 nút chuẩn: lưu riêng để không đổi giao diện chỉnh 9 nút.
    const val DASH_KEY = "btn_dash"
    const val DASH_DEFAULT_X = 0.915f
    const val DASH_DEFAULT_Y = 0.865f

    fun readDashFrom(prefs: SharedPreferences): Pair<Float, Float> {
        val rawX = SafePrefs.getFloatSafe(prefs, "${DASH_KEY}_x", DASH_DEFAULT_X)
        val rawY = SafePrefs.getFloatSafe(prefs, "${DASH_KEY}_y", DASH_DEFAULT_Y)
        return normalizeCoord(rawX, rawY, DASH_DEFAULT_X, DASH_DEFAULT_Y)
    }

    fun getDash(context: Context): Pair<Float, Float> = runCatching {
        readDashFrom(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    }.getOrElse { DASH_DEFAULT_X to DASH_DEFAULT_Y }

    fun setDash(context: Context, x: Float, y: Float) {
        val (nx, ny) = normalizeCoord(x, y, DASH_DEFAULT_X, DASH_DEFAULT_Y)
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putFloat("${DASH_KEY}_x", nx)
                .putFloat("${DASH_KEY}_y", ny)
                .apply()
        }
    }

    fun get(context: Context, button: BotButton): Pair<Float, Float> {
        return runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            readFrom(prefs, button)
        }.getOrElse {
            normalizeCoord(button.defaultX, button.defaultY, button.defaultX, button.defaultY)
        }
    }

    fun getAll(context: Context): Map<BotButton, Pair<Float, Float>> {
        return runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            readAllFrom(prefs)
        }.getOrElse {
            BotButton.entries.associateWith { btn -> btn.defaultX to btn.defaultY }
        }
    }

    fun set(context: Context, button: BotButton, x: Float, y: Float) {
        val (nx, ny) = normalizeCoord(x, y, button.defaultX, button.defaultY)
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putFloat("${button.key}_x", nx)
                .putFloat("${button.key}_y", ny)
                .apply()
        }
    }

    fun saveAll(context: Context, coords: Map<BotButton, Pair<Float, Float>>) {
        runCatching {
            val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            coords.forEach { (btn, pair) ->
                val (nx, ny) = normalizeCoord(pair.first, pair.second, btn.defaultX, btn.defaultY)
                editor.putFloat("${btn.key}_x", nx)
                editor.putFloat("${btn.key}_y", ny)
            }
            editor.apply()
        }
    }

    fun resetAll(context: Context) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply()
        }
    }
}
