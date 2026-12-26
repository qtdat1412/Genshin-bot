package com.genshin.bot

import android.content.SharedPreferences

/**
 * Đọc SharedPreferences an toàn trước dữ liệu hỏng (sai kiểu -> ClassCastException, NaN/Infinity,
 * hoặc backing XML lỗi) để service không bị crash giữa đêm khi treo máy dài.
 */
object SafePrefs {

    fun getFloatSafe(prefs: SharedPreferences, key: String, default: Float): Float {
        return try {
            val v = prefs.getFloat(key, default)
            if (v.isFinite()) v else default
        } catch (_: ClassCastException) {
            val raw = runCatching { prefs.all[key] }.getOrNull() ?: return default
            val parsed = when (raw) {
                is Number -> raw.toFloat()
                is String -> raw.trim().toFloatOrNull()
                else -> null
            } ?: return default
            if (parsed.isFinite()) parsed else default
        } catch (_: RuntimeException) {
            default
        }
    }

    fun getIntSafe(prefs: SharedPreferences, key: String, default: Int): Int {
        return try {
            prefs.getInt(key, default)
        } catch (_: ClassCastException) {
            val raw = runCatching { prefs.all[key] }.getOrNull() ?: return default
            when (raw) {
                is Int -> raw
                is Long -> raw.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
                is Float -> if (raw.isFinite()) raw.toInt() else default
                is Double -> if (raw.isFinite()) raw.toInt() else default
                is String -> raw.trim().toIntOrNull() ?: default
                else -> default
            }
        } catch (_: RuntimeException) {
            default
        }
    }

    fun getBooleanSafe(prefs: SharedPreferences, key: String, default: Boolean): Boolean {
        return try {
            prefs.getBoolean(key, default)
        } catch (_: ClassCastException) {
            val raw = runCatching { prefs.all[key] }.getOrNull() ?: return default
            when (raw) {
                is Boolean -> raw
                is String -> when (raw.trim().lowercase()) {
                    "true", "1" -> true
                    "false", "0" -> false
                    else -> default
                }
                is Number -> raw.toInt() != 0
                else -> default
            }
        } catch (_: RuntimeException) {
            default
        }
    }

    fun getStringSafe(prefs: SharedPreferences, key: String, default: String? = null): String? {
        return try {
            prefs.getString(key, default)
        } catch (_: ClassCastException) {
            default
        } catch (_: RuntimeException) {
            default
        }
    }

    fun getStringSetSafe(prefs: SharedPreferences, key: String): MutableSet<String> {
        return try {
            val raw = prefs.getStringSet(key, null) ?: return mutableSetOf()
            val out = mutableSetOf<String>()
            for (item in raw) {
                if (!item.isNullOrBlank()) out.add(item)
            }
            out
        } catch (_: ClassCastException) {
            mutableSetOf()
        } catch (_: RuntimeException) {
            mutableSetOf()
        }
    }
}

data class OverlayPrefsState(
    val panelAlpha: Int = DEFAULT_PANEL_ALPHA,
    val resinGuideDismissed: Boolean = false,
    val autoStopConfig: AutoStopConfig = AutoStopConfig(),
    val selectedResinTeam: ResinTeam? = null,
    val selectedCustomRotationId: String? = null
) {
    companion object {
        const val MIN_PANEL_ALPHA = 25
        const val MAX_PANEL_ALPHA = 100
        const val DEFAULT_PANEL_ALPHA = 95
        const val MAX_AUTO_STOP_LOOPS = 10_000
        const val MAX_AUTO_STOP_MINUTES = 1_440
    }
}

object OverlayPrefsStore {
    const val KEY_PANEL_ALPHA = "panel_ui_alpha"
    const val KEY_RESIN_GUIDE_DISMISSED = "resin_first_guide_dismissed"
    const val KEY_AUTO_STOP_LOOPS = "auto_stop_max_loops"
    const val KEY_AUTO_STOP_MINUTES = "auto_stop_max_minutes"
    const val KEY_RESIN_TEAM = "selected_resin_team"
    const val KEY_CUSTOM_ROTATION_ID = "selected_custom_rotation_id"

    fun load(prefs: SharedPreferences): OverlayPrefsState {
        val alpha = SafePrefs.getIntSafe(prefs, KEY_PANEL_ALPHA, OverlayPrefsState.DEFAULT_PANEL_ALPHA)
            .coerceIn(OverlayPrefsState.MIN_PANEL_ALPHA, OverlayPrefsState.MAX_PANEL_ALPHA)
        val guideDismissed = SafePrefs.getBooleanSafe(prefs, KEY_RESIN_GUIDE_DISMISSED, false)
        val maxLoops = SafePrefs.getIntSafe(prefs, KEY_AUTO_STOP_LOOPS, 0)
            .coerceIn(0, OverlayPrefsState.MAX_AUTO_STOP_LOOPS)
        val maxMinutes = SafePrefs.getIntSafe(prefs, KEY_AUTO_STOP_MINUTES, 0)
            .coerceIn(0, OverlayPrefsState.MAX_AUTO_STOP_MINUTES)
        val teamName = SafePrefs.getStringSafe(prefs, KEY_RESIN_TEAM, null)?.trim()
        val team = if (teamName.isNullOrEmpty()) {
            null
        } else {
            runCatching { ResinTeam.valueOf(teamName) }.getOrNull()
        }
        val customId = SafePrefs.getStringSafe(prefs, KEY_CUSTOM_ROTATION_ID, null)
            ?.trim()
            ?.takeIf { it.matches(Regex("^[a-z0-9]{1,12}$")) }
        return OverlayPrefsState(
            panelAlpha = alpha,
            resinGuideDismissed = guideDismissed,
            autoStopConfig = AutoStopConfig(maxLoops = maxLoops, maxMinutes = maxMinutes),
            selectedResinTeam = team,
            selectedCustomRotationId = customId
        )
    }
}
