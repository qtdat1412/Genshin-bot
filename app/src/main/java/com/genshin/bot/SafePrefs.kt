package com.genshin.bot

import android.content.SharedPreferences

/**
 * Đọc SharedPreferences an toàn trước dữ liệu hỏng (sai kiểu -> ClassCastException, NaN/Infinity,
 * hoặc backing XML lỗi) để service không bị crash giữa đêm khi treo máy dài.
 */
object SafePrefs {

    fun getFloatSafe(prefs: SharedPreferences, key: String, default: Float): Float {
        return try {
            val value = prefs.getFloat(key, default)
            if (value.isFinite()) value else default
        } catch (_: ClassCastException) {
            parseFloatFallback(prefs, key, default)
        } catch (_: RuntimeException) {
            default
        }
    }

    fun getIntSafe(prefs: SharedPreferences, key: String, default: Int): Int {
        return try {
            prefs.getInt(key, default)
        } catch (_: ClassCastException) {
            parseIntFallback(prefs, key, default)
        } catch (_: RuntimeException) {
            default
        }
    }

    fun getBooleanSafe(prefs: SharedPreferences, key: String, default: Boolean): Boolean {
        return try {
            prefs.getBoolean(key, default)
        } catch (_: ClassCastException) {
            parseBooleanFallback(prefs, key, default)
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

    private fun parseFloatFallback(prefs: SharedPreferences, key: String, default: Float): Float {
        val raw = runCatching { prefs.all[key] }.getOrNull() ?: return default
        val parsed = when (raw) {
            is Number -> raw.toFloat()
            is String -> raw.trim().toFloatOrNull()
            else -> null
        } ?: return default
        return if (parsed.isFinite()) parsed else default
    }

    private fun parseIntFallback(prefs: SharedPreferences, key: String, default: Int): Int {
        val raw = runCatching { prefs.all[key] }.getOrNull() ?: return default
        return when (raw) {
            is Int -> raw
            is Long -> raw.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
            is Float -> if (raw.isFinite()) raw.toInt() else default
            is Double -> if (raw.isFinite()) raw.toInt() else default
            is String -> raw.trim().toIntOrNull() ?: default
            else -> default
        }
    }

    private fun parseBooleanFallback(prefs: SharedPreferences, key: String, default: Boolean): Boolean {
        val raw = runCatching { prefs.all[key] }.getOrNull() ?: return default
        return when (raw) {
            is Boolean -> raw
            is String -> when (raw.trim().lowercase()) {
                "true", "1" -> true
                "false", "0" -> false
                else -> default
            }
            is Number -> raw.toInt() != 0
            else -> default
        }
    }
}

data class OverlayPrefsState(
    val panelAlpha: Int = DEFAULT_PANEL_ALPHA,
    val resinGuideDismissed: Boolean = false,
    val autoStopConfig: AutoStopConfig = AutoStopConfig(),
    val selectedResinTeam: ResinTeam? = null,
    val selectedCustomRotationId: String? = null,
    val humanizedInputEnabled: Boolean = true,
    val thermalBatteryConfig: ThermalBatteryConfig = ThermalBatteryConfig.DEFAULT,
    val resinBudgetConfig: ResinBudgetConfig = ResinBudgetConfig.DEFAULT,
    val emergencyKeyConfig: EmergencyKeyConfig = EmergencyKeyConfig.DEFAULT,
    val menuX: Int = UNSET_MENU_COORD,
    val menuY: Int = UNSET_MENU_COORD,
    val menuScale: Float = DomainFarmConfig.DEFAULT_MENU_SCALE
) {
    companion object {
        const val MIN_PANEL_ALPHA = 25
        const val MAX_PANEL_ALPHA = 100
        const val DEFAULT_PANEL_ALPHA = 95
        const val MAX_AUTO_STOP_LOOPS = 10_000
        const val MAX_AUTO_STOP_MINUTES = 1_440
        const val UNSET_MENU_COORD = Int.MIN_VALUE
    }
}

object OverlayPrefsStore {
    const val KEY_PANEL_ALPHA = "panel_ui_alpha"
    const val KEY_RESIN_GUIDE_DISMISSED = "resin_first_guide_dismissed"
    const val KEY_AUTO_STOP_LOOPS = "auto_stop_max_loops"
    const val KEY_AUTO_STOP_MINUTES = "auto_stop_max_minutes"
    const val KEY_RESIN_TEAM = "selected_resin_team"
    const val KEY_CUSTOM_ROTATION_ID = "selected_custom_rotation_id"
    const val KEY_HUMANIZED_INPUT = "humanized_input_enabled"
    const val KEY_THERMAL_ENABLED = "thermal_guard_enabled"
    const val KEY_THERMAL_MAX_TEMP = "thermal_guard_max_temp"
    const val KEY_THERMAL_MIN_BATTERY = "thermal_guard_min_battery"
    const val KEY_RESIN_BUDGET_ENABLED = "resin_budget_enabled"
    const val KEY_RESIN_COST_MODE = "resin_budget_cost_mode"
    const val KEY_RESIN_AVAILABLE = "resin_budget_available"
    const val KEY_VOL_DOWN_ENABLED = "vol_down_emergency_enabled"
    const val KEY_VOL_DOWN_ACTION = "vol_down_emergency_action"
    const val KEY_MENU_X = "menu_x"
    const val KEY_MENU_Y = "menu_y"
    const val KEY_MENU_SCALE = "menu_scale"

    private val CUSTOM_ID_REGEX = Regex("^[a-z0-9]{1,12}$")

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
            ?.takeIf { CUSTOM_ID_REGEX.matches(it) }

        val humanizedEnabled = SafePrefs.getBooleanSafe(prefs, KEY_HUMANIZED_INPUT, true)

        val thermalEnabled = SafePrefs.getBooleanSafe(prefs, KEY_THERMAL_ENABLED, true)
        val thermalMaxTemp = SafePrefs.getFloatSafe(
            prefs,
            KEY_THERMAL_MAX_TEMP,
            ThermalBatteryConfig.DEFAULT_MAX_TEMP_C
        )
        val thermalMinBattery = SafePrefs.getIntSafe(
            prefs,
            KEY_THERMAL_MIN_BATTERY,
            ThermalBatteryConfig.DEFAULT_MIN_BATTERY_PCT
        )
        val thermalConfig = ThermalBatteryConfig(
            enabled = thermalEnabled,
            maxTempCelsius = thermalMaxTemp,
            minBatteryPercent = thermalMinBattery
        ).sanitized()

        val resinEnabled = SafePrefs.getBooleanSafe(prefs, KEY_RESIN_BUDGET_ENABLED, false)
        val costModeName = SafePrefs.getStringSafe(prefs, KEY_RESIN_COST_MODE, null)?.trim()
        val costMode = if (costModeName.isNullOrEmpty()) {
            ResinCostMode.ORIGINAL_20
        } else {
            runCatching { ResinCostMode.valueOf(costModeName) }.getOrDefault(ResinCostMode.ORIGINAL_20)
        }
        val availableResin = SafePrefs.getIntSafe(
            prefs,
            KEY_RESIN_AVAILABLE,
            ResinBudgetConfig.DEFAULT_AVAILABLE_RESIN
        )
        val resinBudget = ResinBudgetConfig(
            enabled = resinEnabled,
            costMode = costMode,
            availableResin = availableResin
        ).sanitized()

        val volEnabled = SafePrefs.getBooleanSafe(prefs, KEY_VOL_DOWN_ENABLED, true)
        val volActionName = SafePrefs.getStringSafe(prefs, KEY_VOL_DOWN_ACTION, null)?.trim()
        val volAction = if (volActionName.isNullOrEmpty()) {
            EmergencyKeyAction.STOP
        } else {
            runCatching { EmergencyKeyAction.valueOf(volActionName) }.getOrDefault(EmergencyKeyAction.STOP)
        }

        val menuX = SafePrefs.getIntSafe(prefs, KEY_MENU_X, OverlayPrefsState.UNSET_MENU_COORD)
        val menuY = SafePrefs.getIntSafe(prefs, KEY_MENU_Y, OverlayPrefsState.UNSET_MENU_COORD)
        val menuScale = DomainFarmConfig.clampMenuScale(
            SafePrefs.getFloatSafe(prefs, KEY_MENU_SCALE, DomainFarmConfig.DEFAULT_MENU_SCALE)
        )

        return OverlayPrefsState(
            panelAlpha = alpha,
            resinGuideDismissed = guideDismissed,
            autoStopConfig = AutoStopConfig(maxLoops = maxLoops, maxMinutes = maxMinutes),
            selectedResinTeam = team,
            selectedCustomRotationId = customId,
            humanizedInputEnabled = humanizedEnabled,
            thermalBatteryConfig = thermalConfig,
            resinBudgetConfig = resinBudget,
            emergencyKeyConfig = EmergencyKeyConfig(enabled = volEnabled, action = volAction),
            menuX = menuX,
            menuY = menuY,
            menuScale = menuScale
        )
    }
}
