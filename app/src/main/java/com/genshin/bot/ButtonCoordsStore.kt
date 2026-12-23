package com.genshin.bot

import android.content.Context

enum class BotButton(
    val key: String,
    val shortLabel: String,
    val defaultX: Float,
    val defaultY: Float,
    val badgeColorHex: String
) {
    JOYSTICK("btn_joystick", "Cần đi", 0.182f, 0.75f, "#EC4899"),
    ATTACK("btn_attack", "Đánh", 0.795f, 0.77f, "#EF4444"),
    SKILL_E("btn_skill_e", "E", 0.725f, 0.86f, "#3B82F6"),
    BURST_Q("btn_burst_q", "Q", 0.655f, 0.86f, "#F59E0B"),
    INTERACT("btn_interact", "T.Tác", 0.73f, 0.52f, "#10B981"),
    GADGET("btn_gadget", "Đ.Cụ", 0.33f, 0.895f, "#A855F7"),
    SLOT_1("btn_slot_1", "S1", 0.89f, 0.25f, "#06B6D4"),
    SLOT_2("btn_slot_2", "S2", 0.89f, 0.35f, "#06B6D4"),
    SLOT_3("btn_slot_3", "S3", 0.89f, 0.45f, "#06B6D4")
}

object ButtonCoordsStore {
    private const val PREFS_NAME = "genshin_bot_coords"

    fun get(context: Context, button: BotButton): Pair<Float, Float> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val x = prefs.getFloat("${button.key}_x", button.defaultX).coerceIn(0.01f, 0.99f)
        val y = prefs.getFloat("${button.key}_y", button.defaultY).coerceIn(0.01f, 0.99f)
        return x to y
    }

    fun saveAll(context: Context, coords: Map<BotButton, Pair<Float, Float>>) {
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        coords.forEach { (btn, pair) ->
            editor.putFloat("${btn.key}_x", pair.first.coerceIn(0.01f, 0.99f))
            editor.putFloat("${btn.key}_y", pair.second.coerceIn(0.01f, 0.99f))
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