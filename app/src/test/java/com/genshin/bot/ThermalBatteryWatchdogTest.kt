package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalBatteryWatchdogTest {

    @Test
    fun batteryReading_parsesAndroidExtrasAndRejectsInvalidValues() {
        val ok = BatteryReading.fromAndroidExtras(
            tempTenths = 425,
            level = 45,
            scale = 100,
            status = BatteryReading.STATUS_CHARGING
        )
        assertNotNull(ok)
        assertEquals(42.5f, ok!!.temperatureCelsius, 0.01f)
        assertEquals(45, ok.batteryPercent)
        assertTrue(ok.isCharging)
        assertTrue(ok.shortLabel().contains("42.5°C"))
        assertTrue(ok.shortLabel().contains("45%"))

        assertNull(BatteryReading.fromAndroidExtras(350, 50, 0))
        assertNull(BatteryReading.fromAndroidExtras(350, -1, 100))
        assertNull(BatteryReading.fromAndroidExtras(-600, 50, 100))
    }

    @Test
    fun thermalTransitions_normalToWarningToAutoPauseAndHysteresisRecovery() {
        val wd = ThermalBatteryWatchdog(
            ThermalBatteryConfig(enabled = true, maxTempCelsius = 42.0f, minBatteryPercent = 15)
        )

        // 1. Safe normal reading
        assertEquals(ThermalGuardAction.Ok, wd.evaluate(BatteryReading(35.0f, 80), isBotRunning = true))
        assertEquals(ThermalGuardState.NORMAL, wd.state)

        // 2. Approaching thermal threshold (40.5°C >= 40.0°C) -> Warn ONCE
        val warn1 = wd.evaluate(BatteryReading(40.5f, 75), isBotRunning = true)
        assertTrue(warn1 is ThermalGuardAction.Warn)
        assertEquals(ThermalGuardState.WARNING, wd.state)

        // Duplicate reading while still in warning zone must NOT spam Warn
        assertEquals(ThermalGuardAction.Ok, wd.evaluate(BatteryReading(41.0f, 74), isBotRunning = true))
        assertEquals(ThermalGuardState.WARNING, wd.state)

        // 3. Breach thermal limit (42.3°C >= 42.0°C) -> AutoPause immediately
        val stopAct = wd.evaluate(BatteryReading(42.3f, 73), isBotRunning = true)
        assertTrue(stopAct is ThermalGuardAction.AutoPause)
        assertTrue((stopAct as ThermalGuardAction.AutoPause).reason.contains("Quá nhiệt"))
        assertEquals(ThermalGuardState.TRIGGERED, wd.state)

        // While bot is paused/idle, breach does not emit duplicate AutoPause
        assertEquals(ThermalGuardAction.Ok, wd.evaluate(BatteryReading(42.5f, 73), isBotRunning = false))

        // 4. Cool down past hysteresis margin (<= 39.0°C) -> returns to NORMAL and re-arms warning
        assertEquals(ThermalGuardAction.Ok, wd.evaluate(BatteryReading(38.5f, 72), isBotRunning = true))
        assertEquals(ThermalGuardState.NORMAL, wd.state)
        assertTrue(wd.evaluate(BatteryReading(40.4f, 71), isBotRunning = true) is ThermalGuardAction.Warn)
    }

    @Test
    fun batteryLowTransitions_warnAndAutoPauseSafely() {
        val wd = ThermalBatteryWatchdog(
            ThermalBatteryConfig(enabled = true, maxTempCelsius = 45.0f, minBatteryPercent = 15)
        )

        // Approaching 15% (at 19% <= 20%) -> Warn once
        val warn = wd.evaluate(BatteryReading(34.0f, 19), isBotRunning = true)
        assertTrue(warn is ThermalGuardAction.Warn)
        assertTrue((warn as ThermalGuardAction.Warn).reason.contains("19%"))

        // Breach 15% -> AutoPause
        val pause = wd.evaluate(BatteryReading(34.0f, 15), isBotRunning = true)
        assertTrue(pause is ThermalGuardAction.AutoPause)
        assertTrue((pause as ThermalGuardAction.AutoPause).reason.contains("Pin yếu"))
        assertEquals(ThermalGuardState.TRIGGERED, wd.state)

        // Charge back up past hysteresis (>= 23%) -> NORMAL
        assertEquals(ThermalGuardAction.Ok, wd.evaluate(BatteryReading(34.0f, 25, isCharging = true), isBotRunning = true))
        assertEquals(ThermalGuardState.NORMAL, wd.state)
    }

    @Test
    fun disabledWatchdog_neverTriggersAndConfigSanitizesOutOfRangeInputs() {
        val wd = ThermalBatteryWatchdog(
            ThermalBatteryConfig(enabled = false, maxTempCelsius = 40.0f, minBatteryPercent = 20)
        )
        assertEquals(ThermalGuardAction.Ok, wd.evaluate(BatteryReading(52.0f, 5), isBotRunning = true))
        assertEquals(ThermalGuardState.NORMAL, wd.state)

        val sanitized = ThermalBatteryConfig(
            enabled = true,
            maxTempCelsius = Float.NaN,
            minBatteryPercent = 999
        ).sanitized()
        assertEquals(ThermalBatteryConfig.DEFAULT_MAX_TEMP_C, sanitized.maxTempCelsius, 0.01f)
        assertEquals(ThermalBatteryConfig.MAX_ALLOWED_BATTERY_PCT, sanitized.minBatteryPercent)
        assertFalse(ThermalBatteryConfig(enabled = false).shortLabel().contains("°C"))
    }
}
