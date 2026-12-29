package com.genshin.bot

import java.util.Locale

data class ThermalBatteryConfig(
    val enabled: Boolean = true,
    val maxTempCelsius: Float = DEFAULT_MAX_TEMP_C,
    val minBatteryPercent: Int = DEFAULT_MIN_BATTERY_PCT
) {
    fun sanitized(): ThermalBatteryConfig {
        val safeTemp = (if (maxTempCelsius.isFinite()) maxTempCelsius else DEFAULT_MAX_TEMP_C)
            .coerceIn(MIN_ALLOWED_TEMP_C, MAX_ALLOWED_TEMP_C)
        val safeBat = minBatteryPercent.coerceIn(MIN_ALLOWED_BATTERY_PCT, MAX_ALLOWED_BATTERY_PCT)
        return copy(maxTempCelsius = safeTemp, minBatteryPercent = safeBat)
    }

    fun shortLabel(): String {
        val s = sanitized()
        return if (!s.enabled) {
            "Tắt"
        } else {
            String.format(Locale.US, "≥%.0f°C / ≤%d%%", s.maxTempCelsius, s.minBatteryPercent)
        }
    }

    companion object {
        const val DEFAULT_MAX_TEMP_C = 42.0f
        const val DEFAULT_MIN_BATTERY_PCT = 15
        const val MIN_ALLOWED_TEMP_C = 35.0f
        const val MAX_ALLOWED_TEMP_C = 55.0f
        const val MIN_ALLOWED_BATTERY_PCT = 5
        const val MAX_ALLOWED_BATTERY_PCT = 80
        val DEFAULT = ThermalBatteryConfig()
    }
}

data class BatteryReading(
    val temperatureCelsius: Float,
    val batteryPercent: Int,
    val isCharging: Boolean = false
) {
    fun shortLabel(): String {
        val tStr = String.format(Locale.US, "%.1f°C", temperatureCelsius)
        val chargeTag = if (isCharging) " (Sạc)" else ""
        return "$tStr • ${batteryPercent}%$chargeTag"
    }

    companion object {
        // Khớp hằng số Android BatteryManager.BATTERY_STATUS_CHARGING / FULL mà không gọi stub Android.
        const val STATUS_CHARGING = 2
        const val STATUS_FULL = 5

        fun fromAndroidExtras(
            tempTenths: Int,
            level: Int,
            scale: Int,
            status: Int = 0
        ): BatteryReading? {
            if (scale <= 0 || level < 0 || tempTenths <= -500 || tempTenths > 1200) {
                return null
            }
            val pct = ((level * 100L) / scale.toLong()).toInt().coerceIn(0, 100)
            val tempC = tempTenths / 10.0f
            val charging = (status == STATUS_CHARGING || status == STATUS_FULL)
            return BatteryReading(
                temperatureCelsius = tempC,
                batteryPercent = pct,
                isCharging = charging
            )
        }
    }
}

enum class ThermalGuardState {
    NORMAL,
    WARNING,
    TRIGGERED
}

sealed class ThermalGuardAction {
    data object Ok : ThermalGuardAction()
    data class Warn(val reason: String) : ThermalGuardAction()
    data class AutoPause(val reason: String) : ThermalGuardAction()
}

/**
 * Watchdog theo dõi nhiệt độ pin và phần trăm pin (từ ACTION_BATTERY_CHANGED, không cần root).
 * Có vùng trễ (hysteresis) để tránh lặp cảnh báo liên tục khi nhiệt độ dao động quanh ngưỡng.
 */
class ThermalBatteryWatchdog(
    config: ThermalBatteryConfig = ThermalBatteryConfig.DEFAULT
) {
    var config: ThermalBatteryConfig = config.sanitized()
        set(value) {
            field = value.sanitized()
        }

    var state: ThermalGuardState = ThermalGuardState.NORMAL
        private set

    var latestReading: BatteryReading? = null
        private set

    private var warnedTemp = false
    private var warnedBattery = false

    fun evaluate(reading: BatteryReading, isBotRunning: Boolean): ThermalGuardAction {
        if (!reading.temperatureCelsius.isFinite() || reading.batteryPercent !in 0..100) {
            return ThermalGuardAction.Ok
        }
        latestReading = reading
        val cfg = config.sanitized()
        if (!cfg.enabled) {
            state = ThermalGuardState.NORMAL
            warnedTemp = false
            warnedBattery = false
            return ThermalGuardAction.Ok
        }

        val temp = reading.temperatureCelsius
        val bat = reading.batteryPercent

        // 1. Vượt ngưỡng cứng -> tự tạm dừng ngay nếu bot đang chạy
        if (temp >= cfg.maxTempCelsius) {
            state = ThermalGuardState.TRIGGERED
            warnedTemp = true
            if (isBotRunning) {
                val reason = String.format(
                    Locale.US,
                    "Quá nhiệt %.1f°C ≥ %.1f°C — tự tạm dừng an toàn",
                    temp,
                    cfg.maxTempCelsius
                )
                return ThermalGuardAction.AutoPause(reason)
            }
            return ThermalGuardAction.Ok
        }

        if (bat <= cfg.minBatteryPercent) {
            state = ThermalGuardState.TRIGGERED
            warnedBattery = true
            if (isBotRunning) {
                val reason = "Pin yếu ${bat}% ≤ ${cfg.minBatteryPercent}% — tự tạm dừng an toàn"
                return ThermalGuardAction.AutoPause(reason)
            }
            return ThermalGuardAction.Ok
        }

        // 2. Xóa cờ cảnh báo khi máy đã hạ nhiệt / sạc lại vượt vùng trễ
        if (temp <= cfg.maxTempCelsius - TEMP_RECOVERY_MARGIN_C) {
            warnedTemp = false
        }
        if (bat >= cfg.minBatteryPercent + BATTERY_RECOVERY_MARGIN_PCT) {
            warnedBattery = false
        }

        // 3. Cảnh báo sớm khi tiệm cận ngưỡng
        val nearTemp = temp >= cfg.maxTempCelsius - TEMP_WARN_MARGIN_C
        val nearBattery = bat <= cfg.minBatteryPercent + BATTERY_WARN_MARGIN_PCT

        if (nearTemp || nearBattery) {
            state = ThermalGuardState.WARNING
            if (nearTemp && !warnedTemp && isBotRunning) {
                warnedTemp = true
                val msg = String.format(
                    Locale.US,
                    "Cảnh báo nhiệt độ cao %.1f°C (ngưỡng %.1f°C)",
                    temp,
                    cfg.maxTempCelsius
                )
                return ThermalGuardAction.Warn(msg)
            }
            if (nearBattery && !warnedBattery && isBotRunning) {
                warnedBattery = true
                val msg = "Cảnh báo pin sắp chạm ngưỡng (${bat}% / ${cfg.minBatteryPercent}%)"
                return ThermalGuardAction.Warn(msg)
            }
            return ThermalGuardAction.Ok
        }

        state = ThermalGuardState.NORMAL
        return ThermalGuardAction.Ok
    }

    fun statusLabel(): String = latestReading?.shortLabel() ?: "--°C • --%"

    fun reset() {
        state = ThermalGuardState.NORMAL
        warnedTemp = false
        warnedBattery = false
    }

    companion object {
        const val TEMP_WARN_MARGIN_C = 2.0f
        const val TEMP_RECOVERY_MARGIN_C = 3.0f
        const val BATTERY_WARN_MARGIN_PCT = 5
        const val BATTERY_RECOVERY_MARGIN_PCT = 8
    }
}
