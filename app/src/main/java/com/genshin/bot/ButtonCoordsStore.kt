package com.genshin.bot

import android.content.Context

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
        val safeX = if (x.isFinite()) x else fallbackX
        val safeY = if (y.isFinite()) y else fallbackY
        return safeX.coerceIn(MIN_PCT, MAX_PCT) to safeY.coerceIn(MIN_PCT, MAX_PCT)
    }

    fun get(context: Context, button: BotButton): Pair<Float, Float> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawX = prefs.getFloat("${button.key}_x", button.defaultX)
        val rawY = prefs.getFloat("${button.key}_y", button.defaultY)
        return normalizeCoord(rawX, rawY, button.defaultX, button.defaultY)
    }

    fun getAll(context: Context): Map<BotButton, Pair<Float, Float>> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return BotButton.entries.associateWith { button ->
            val rawX = prefs.getFloat("${button.key}_x", button.defaultX)
            val rawY = prefs.getFloat("${button.key}_y", button.defaultY)
            normalizeCoord(rawX, rawY, button.defaultX, button.defaultY)
        }
    }

    fun set(context: Context, button: BotButton, x: Float, y: Float) {
        val (nx, ny) = normalizeCoord(x, y, button.defaultX, button.defaultY)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat("${button.key}_x", nx)
            .putFloat("${button.key}_y", ny)
            .apply()
    }

    fun saveAll(context: Context, coords: Map<BotButton, Pair<Float, Float>>) {
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        coords.forEach { (btn, pair) ->
            val (nx, ny) = normalizeCoord(pair.first, pair.second, btn.defaultX, btn.defaultY)
            editor.putFloat("${btn.key}_x", nx)
            editor.putFloat("${btn.key}_y", ny)
        }
        editor.apply()
    }

    fun resetAll(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }
}
