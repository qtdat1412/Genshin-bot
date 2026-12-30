package com.genshin.bot

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale

data class ThermalBatteryGuardConfig(
    val enabled: Boolean = true,
    val maxTempCelsius: Float = DEFAULT_MAX_TEMP_C,
    val minBatteryPercent: Int = DEFAULT_MIN_BATTERY_PCT
) {
    fun sanitized(): ThermalBatteryGuardConfig {
        val safeTemp = (if (maxTempCelsius.isFinite()) maxTempCelsius else DEFAULT_MAX_TEMP_C)
            .coerceIn(MIN_ALLOWED_TEMP_C, MAX_ALLOWED_TEMP_C)
        val safeBat = minBatteryPercent.coerceIn(MIN_ALLOWED_BATTERY_PCT, MAX_ALLOWED_BATTERY_PCT)
        return copy(maxTempCelsius = safeTemp, minBatteryPercent = safeBat)
    }

    fun shortLabel(): String {
        val s = sanitized()
        return if (!s.enabled) "Tắt"
        else String.format(Locale.US, "≥%.0f°C / ≤%d%% (không sạc)", s.maxTempCelsius, s.minBatteryPercent)
    }

    companion object {
        const val DEFAULT_MAX_TEMP_C = 43.0f
        const val DEFAULT_MIN_BATTERY_PCT = 15
        const val MIN_ALLOWED_TEMP_C = 36.0f
        const val MAX_ALLOWED_TEMP_C = 52.0f
        const val MIN_ALLOWED_BATTERY_PCT = 5
        const val MAX_ALLOWED_BATTERY_PCT = 50
        val DEFAULT = ThermalBatteryGuardConfig()
    }
}

sealed class ThermalBatteryGuardDecision {
    data object Ok : ThermalBatteryGuardDecision()
    data class DeferStopAfterCurrentRun(val reason: String) : ThermalBatteryGuardDecision()
    data class StopNow(val reason: String) : ThermalBatteryGuardDecision()
}

/**
 * Bảo vệ nhiệt độ & pin chủ động cho chế độ Xả nhựa AFK:
 * - Mặc định BẬT, ngưỡng 43°C và 15% pin (chỉ áp dụng ngưỡng pin khi KHÔNG cắm sạc).
 * - Nếu chạm ngưỡng giữa trận: đặt `stopAfterCurrentRun = true` để bot đánh nốt + xả nhựa xong
 *   ván hiện tại rồi mới dừng hẳn, tránh bỏ dở trận.
 */
class ThermalBatteryGuard(
    config: ThermalBatteryGuardConfig = ThermalBatteryGuardConfig.DEFAULT
) {
    var config: ThermalBatteryGuardConfig = config.sanitized()
        set(value) {
            field = value.sanitized()
        }

    @Volatile
    var latestReading: BatteryReading? = null
        private set

    @Volatile
    var stopAfterCurrentRun: Boolean = false
        private set

    @Volatile
    var pendingStopReason: String? = null
        private set

    fun evaluate(
        reading: BatteryReading,
        isBotRunning: Boolean,
        isMidDomainRun: Boolean
    ): ThermalBatteryGuardDecision {
        if (!reading.temperatureCelsius.isFinite() || reading.batteryPercent !in 0..100) {
            return ThermalBatteryGuardDecision.Ok
        }
        latestReading = reading
        val cfg = config.sanitized()
        if (!cfg.enabled || !isBotRunning) {
            return ThermalBatteryGuardDecision.Ok
        }

        val triggerReason = checkViolationReason(reading, cfg) ?: return ThermalBatteryGuardDecision.Ok

        if (isMidDomainRun) {
            val alreadyDeferred = stopAfterCurrentRun
            stopAfterCurrentRun = true
            pendingStopReason = triggerReason
            return if (alreadyDeferred) {
                ThermalBatteryGuardDecision.Ok
            } else {
                ThermalBatteryGuardDecision.DeferStopAfterCurrentRun(
                    "$triggerReason — đánh nốt + xả nhựa xong ván này rồi dừng"
                )
            }
        }

        stopAfterCurrentRun = false
        pendingStopReason = null
        return ThermalBatteryGuardDecision.StopNow("$triggerReason — dừng an toàn")
    }

    /** Gọi sau khi hoàn tất xả nhựa ván hiện tại; trả về lý do dừng nếu cờ `stopAfterCurrentRun` đang bật. */
    fun consumeDeferredStopAfterRun(): String? {
        if (!stopAfterCurrentRun) return null
        val reason = pendingStopReason ?: "Bảo vệ nhiệt & pin đã kích hoạt"
        stopAfterCurrentRun = false
        pendingStopReason = null
        return "$reason — đã hoàn tất ván hiện tại, dừng an toàn"
    }

    fun clearPendingStop() {
        stopAfterCurrentRun = false
        pendingStopReason = null
    }

    fun statusLabel(): String = latestReading?.shortLabel() ?: "--°C • --%"

    private fun checkViolationReason(
        reading: BatteryReading,
        cfg: ThermalBatteryGuardConfig
    ): String? {
        if (reading.temperatureCelsius >= cfg.maxTempCelsius) {
            return String.format(
                Locale.US,
                "Quá nhiệt %.1f°C ≥ %.0f°C",
                reading.temperatureCelsius,
                cfg.maxTempCelsius
            )
        }
        if (!reading.isCharging && reading.batteryPercent <= cfg.minBatteryPercent) {
            return "Pin yếu ${reading.batteryPercent}% ≤ ${cfg.minBatteryPercent}% (không sạc)"
        }
        return null
    }
}

object ThermalBatteryGuardStore {
    private const val PREFS_NAME = "genshin_bot_overlay"
    const val KEY_ENABLED = "afk_thermal_guard_enabled"
    const val KEY_MAX_TEMP_C = "afk_thermal_guard_max_temp_c"
    const val KEY_MIN_BATTERY_PCT = "afk_thermal_guard_min_bat_pct"

    fun loadFrom(prefs: SharedPreferences): ThermalBatteryGuardConfig {
        val d = ThermalBatteryGuardConfig.DEFAULT
        val enabled = SafePrefs.getBooleanSafe(prefs, KEY_ENABLED, d.enabled)
        val maxTemp = SafePrefs.getFloatSafe(prefs, KEY_MAX_TEMP_C, d.maxTempCelsius)
        val minBat = SafePrefs.getIntSafe(prefs, KEY_MIN_BATTERY_PCT, d.minBatteryPercent)
        return ThermalBatteryGuardConfig(enabled, maxTemp, minBat).sanitized()
    }

    fun load(context: Context): ThermalBatteryGuardConfig = runCatching {
        loadFrom(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    }.getOrDefault(ThermalBatteryGuardConfig.DEFAULT)

    fun save(context: Context, config: ThermalBatteryGuardConfig) {
        val c = config.sanitized()
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ENABLED, c.enabled)
                .putFloat(KEY_MAX_TEMP_C, c.maxTempCelsius)
                .putInt(KEY_MIN_BATTERY_PCT, c.minBatteryPercent)
                .apply()
        }
    }
}
