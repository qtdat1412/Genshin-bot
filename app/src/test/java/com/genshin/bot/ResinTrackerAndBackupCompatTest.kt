package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResinTrackerAndBackupCompatTest {

    @Test
    fun resinBudgetConfig_calculatesExactRunsForOriginal20AndCondensed40() {
        val orig160 = ResinBudgetConfig(enabled = true, costMode = ResinCostMode.ORIGINAL_20, availableResin = 160)
        assertEquals(8, orig160.plannedRuns)
        assertEquals(5, orig160.remainingRuns(3))
        assertEquals(100, orig160.remainingResin(3))
        assertNull(orig160.checkResinStop(7))
        assertNotNull(orig160.checkResinStop(8))

        val orig175 = ResinBudgetConfig(enabled = true, costMode = ResinCostMode.ORIGINAL_20, availableResin = 175)
        assertEquals(8, orig175.plannedRuns)

        val cond200 = ResinBudgetConfig(enabled = true, costMode = ResinCostMode.CONDENSED_40, availableResin = 200)
        assertEquals(5, cond200.plannedRuns)
        assertEquals(2, cond200.remainingRuns(3))
        assertEquals(80, cond200.remainingResin(3))
        assertNull(cond200.checkResinStop(4))
        val stopMsg = cond200.checkResinStop(5)
        assertNotNull(stopMsg)
        assertTrue(stopMsg!!.contains("5/5"))
        assertTrue(stopMsg.contains("40/lượt"))

        // Insufficient resin stops immediately
        val tooLow = ResinBudgetConfig(enabled = true, costMode = ResinCostMode.CONDENSED_40, availableResin = 30)
        assertEquals(0, tooLow.plannedRuns)
        assertTrue(tooLow.checkResinStop(0)!!.contains("Không đủ Nhựa"))

        // Disabled budget never triggers
        val off = ResinBudgetConfig(enabled = false, costMode = ResinCostMode.CONDENSED_40, availableResin = 0)
        assertNull(off.checkResinStop(0))
        assertEquals("Tắt", off.shortLabel())
    }

    @Test
    fun sessionController_tracksBurstAccuracyAndStopsAtResinLimit() {
        val session = BotSessionController(maxLogLines = 3, maxDiagnosticLines = 50)
        session.resinBudgetConfig = ResinBudgetConfig(
            enabled = true,
            costMode = ResinCostMode.CONDENSED_40,
            availableResin = 120 // 3 runs
        )
        session.start(nowMs = 0L, label = "Bí cảnh (Mavuika)")

        // Record 4 burst checks: 2 ready, 1 not ready, 1 unavailable (null) -> 75% valid recognition
        session.recordBurstCheck(BurstCheckResult(true, 10f, 0.7f, 0.8f, 0.7f, 0.8f))
        session.recordBurstCheck(BurstCheckResult(true, 10f, 0.7f, 0.8f, 0.7f, 0.8f))
        session.recordBurstCheck(BurstCheckResult(false, 10f, 0.1f, 0.3f, 0.1f, 0.3f))
        session.recordBurstCheck(null)

        assertEquals(4, session.burstCheckTotal)
        assertEquals(3, session.burstCheckValid)
        assertEquals(2, session.burstCheckReady)
        assertEquals(75, session.burstRecognitionRatePercent())

        session.recordLoop()
        session.recordLoop()
        assertNull(session.checkAutoStop(60_000L))

        session.recordLoop()
        val reason = session.checkAutoStop(90_000L)
        assertNotNull(reason)
        assertTrue(reason!!.contains("hết Nhựa"))

        val snap = SessionLiveSnapshot(
            state = session.state,
            modeLabel = "Bí cảnh (Mavuika)",
            elapsedMs = 90_000L,
            completedLoops = session.loopCount,
            burstCheckTotal = session.burstCheckTotal,
            burstCheckValid = session.burstCheckValid,
            burstCheckReady = session.burstCheckReady,
            resinBudget = session.resinBudgetConfig,
            batteryReading = BatteryReading(37.5f, 82)
        )
        val summary = snap.formatCompactSummary()
        assertTrue(summary.contains("Soi Q: 75%"))
        assertTrue(summary.contains("Nhựa còn: 0"))
        assertTrue(summary.contains("37.5°C"))

        val report = session.formatDiagnosticReport(90_000L, "Bí cảnh (Mavuika)")
        assertTrue(report.contains("Soi Q: 75% (2/4)"))
    }

    @Test
    fun jsonBackup_roundTripsNewFieldsAndRemainsBackwardCompatibleWithOldV1Json() {
        val full = BotConfigSnapshot(
            selectedTeam = ResinTeam.MAVUIKA,
            panelAlpha = 88,
            autoStop = AutoStopConfig(maxLoops = 10, maxMinutes = 60),
            humanizedInputEnabled = false,
            thermalBattery = ThermalBatteryConfig(enabled = true, maxTempCelsius = 44.5f, minBatteryPercent = 20),
            resinBudget = ResinBudgetConfig(enabled = true, costMode = ResinCostMode.CONDENSED_40, availableResin = 200),
            emergencyKey = EmergencyKeyConfig(enabled = true, action = EmergencyKeyAction.PAUSE)
        )

        val exported = BotConfigBackup.exportJson(full)
        val imported = BotConfigBackup.importJson(exported) as ConfigImportResult.Success
        assertTrue(imported.warnings.isEmpty())
        assertFalse(imported.snapshot.humanizedInputEnabled)
        assertTrue(imported.snapshot.thermalBattery.enabled)
        assertEquals(44.5f, imported.snapshot.thermalBattery.maxTempCelsius, 0.05f)
        assertEquals(20, imported.snapshot.thermalBattery.minBatteryPercent)
        assertTrue(imported.snapshot.resinBudget.enabled)
        assertEquals(ResinCostMode.CONDENSED_40, imported.snapshot.resinBudget.costMode)
        assertEquals(200, imported.snapshot.resinBudget.availableResin)
        assertTrue(imported.snapshot.emergencyKey.enabled)
        assertEquals(EmergencyKeyAction.PAUSE, imported.snapshot.emergencyKey.action)

        // Old v1 JSON without any of the new fields must import cleanly with safe defaults & zero warnings
        val oldV1Json = """
            {
              "schemaVersion": 1,
              "selectedTeam": "FLINS",
              "panelAlpha": 90,
              "autoStop": { "maxLoops": 5, "maxMinutes": 30 },
              "buttons": {
                "btn_joystick": { "x": 0.165, "y": 0.755 },
                "btn_attack": { "x": 0.800, "y": 0.770 },
                "btn_skill_e": { "x": 0.725, "y": 0.855 },
                "btn_burst_q": { "x": 0.650, "y": 0.855 },
                "btn_interact": { "x": 0.730, "y": 0.520 },
                "btn_gadget": { "x": 0.330, "y": 0.890 },
                "btn_slot_1": { "x": 0.890, "y": 0.250 },
                "btn_slot_2": { "x": 0.890, "y": 0.350 },
                "btn_slot_3": { "x": 0.890, "y": 0.450 }
              }
            }
        """.trimIndent()
        val compat = BotConfigBackup.importJson(oldV1Json) as ConfigImportResult.Success
        assertTrue("Old v1 JSON should import with zero warnings", compat.warnings.isEmpty())
        assertEquals(ResinTeam.FLINS, compat.snapshot.selectedTeam)
        assertTrue(compat.snapshot.humanizedInputEnabled)
        assertEquals(ThermalBatteryConfig.DEFAULT, compat.snapshot.thermalBattery)
        assertEquals(ResinBudgetConfig.DEFAULT, compat.snapshot.resinBudget)
        assertEquals(EmergencyKeyConfig.DEFAULT, compat.snapshot.emergencyKey)
    }
}
