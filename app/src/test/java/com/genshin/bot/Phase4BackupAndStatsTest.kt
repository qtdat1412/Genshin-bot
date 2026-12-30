package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase4BackupAndStatsTest {

    @Test
    fun configBackupManager_roundTripPreservesFullConfigAndClampsCoords() {
        val original = BotConfigSnapshot(
            schemaVersion = ConfigBackupManager.SCHEMA_VERSION,
            selectedTeam = ResinTeam.FLINS,
            panelAlpha = 88,
            buttons = BotButton.entries.associateWith { btn ->
                if (btn == BotButton.BURST_Q) 0.9125f to 0.7850f else btn.defaultX to btn.defaultY
            },
            domainFarm = DomainFarmConfig(
                claimMode = DomainClaimMode.CONDENSED,
                rewardAnimWaitMs = 3_200L,
                runFromGateOnStart = false,
                comboOnlyInPlace = true,
                visionModeEnabled = true,
                maxVisionRuns = 8,
                menuScale = 0.85f
            ),
            smartSkipLoot = SmartSkipLootConfig(speed = TapSpeed.FAST, maxLoops = 60),
            multiTap = MultiTapConfig(pointCount = 2, intervalMs = 350L, repeatCount = 45),
            menuX = 140,
            menuY = 90,
            thermalBatteryGuard = ThermalBatteryGuardConfig(
                enabled = true,
                maxTempCelsius = 45.0f,
                minBatteryPercent = 20
            )
        )

        val json = ConfigBackupManager.exportToJson(original)
        assertTrue(json.contains("\"schemaVersion\": 1"))
        assertTrue(json.contains("\"menuPosition\""))
        assertTrue(json.contains("\"thermalBatteryGuard\""))

        val imported = ConfigBackupManager.importFromJson(json)
        assertTrue("Round-trip JSON must succeed", imported is ConfigImportResult.Success)
        val snap = (imported as ConfigImportResult.Success).snapshot
        assertEquals(1, snap.schemaVersion)
        assertEquals(ResinTeam.FLINS, snap.selectedTeam)
        assertEquals(88, snap.panelAlpha)
        assertEquals(0.9125f, snap.buttons[BotButton.BURST_Q]!!.first, 0.001f)
        assertEquals(0.7850f, snap.buttons[BotButton.BURST_Q]!!.second, 0.001f)
        assertEquals(0.85f, snap.domainFarm.menuScale, 0.001f)
        assertEquals(3_200L, snap.domainFarm.rewardAnimWaitMs)
        assertEquals(false, snap.domainFarm.runFromGateOnStart)
        assertEquals(true, snap.domainFarm.comboOnlyInPlace)
        assertEquals(TapSpeed.FAST, snap.smartSkipLoot.speed)
        assertEquals(60, snap.smartSkipLoot.safeMaxLoops)
        assertEquals(2, snap.multiTap.safePointCount)
        assertEquals(350L, snap.multiTap.safeIntervalMs)
        assertEquals(45, snap.multiTap.safeRepeatCount)
        assertEquals(140, snap.menuX)
        assertEquals(90, snap.menuY)
        assertEquals(45.0f, snap.thermalBatteryGuard.maxTempCelsius, 0.01f)
        assertEquals(20, snap.thermalBatteryGuard.minBatteryPercent)
    }

    @Test
    fun configBackupManager_handlesCorruptedMissingFieldsAndOutOfBoundsValuesSafely() {
        // 1. Corrupted / truncated JSON -> clean Failure without crash
        assertTrue(ConfigBackupManager.importFromJson("{not valid json") is ConfigImportResult.Failure)
        assertTrue(ConfigBackupManager.importFromJson("   ") is ConfigImportResult.Failure)

        // 2. Partial JSON with missing sections + out-of-bounds coords & thermal thresholds -> safe fallback & clamp
        val partialJson = """
            {
              "schemaVersion": 1,
              "buttons": {
                "burst_q": { "x": 1.85, "y": -0.40 }
              },
              "domainFarm": {
                "menuScale": 9.9
              },
              "thermalBatteryGuard": {
                "enabled": true,
                "maxTempCelsius": 99.0,
                "minBatteryPercent": 1
              }
            }
        """.trimIndent()

        val res = ConfigBackupManager.importFromJson(partialJson)
        assertTrue("Partial JSON with out-of-bounds fields must succeed with clamping", res is ConfigImportResult.Success)
        val ok = res as ConfigImportResult.Success
        val qCoord = ok.snapshot.buttons[BotButton.BURST_Q]!!
        assertTrue("X must be clamped inside 0..1", qCoord.first in 0f..1f)
        assertTrue("Y must be clamped inside 0..1", qCoord.second in 0f..1f)
        assertEquals(DomainFarmConfig.MAX_MENU_SCALE, ok.snapshot.domainFarm.menuScale, 0.001f)
        assertEquals(ThermalBatteryGuardConfig.MAX_ALLOWED_TEMP_C, ok.snapshot.thermalBatteryGuard.maxTempCelsius, 0.01f)
        assertEquals(ThermalBatteryGuardConfig.MIN_ALLOWED_BATTERY_PCT, ok.snapshot.thermalBatteryGuard.minBatteryPercent)
        assertEquals(OverlayPrefsState.UNSET_MENU_COORD, ok.snapshot.menuX)
    }

    @Test
    fun farmSessionStats_tracksRunsAveragesResinBreakdownVisionInterruptsAndReset() {
        val stats = FarmSessionStats()
        stats.beginRun(nowMs = 1_000L)
        stats.recordVisionInterrupt()
        stats.recordRunCompleted(DomainClaimMode.CONDENSED, nowMs = 41_000L) // 40s, 40N

        stats.beginRun(nowMs = 45_000L)
        stats.recordVisionInterrupt()
        stats.recordRunCompleted(DomainClaimMode.ORIGINAL, nowMs = 75_000L) // 30s, 20N

        stats.beginRun(nowMs = 80_000L)
        stats.recordRunCompleted(DomainClaimMode.FRAGILE, nowMs = 130_000L) // 50s, 60N
        stats.recordStopReason("Hết Nhựa Cô Đặc")

        assertEquals(3, stats.completedRuns)
        assertEquals(40_000L, stats.averageRunDurationMs)
        assertEquals(1, stats.resin20Count)
        assertEquals(1, stats.resin40Count)
        assertEquals(1, stats.resin60Count)
        assertEquals(120, stats.totalEstimatedResin)
        assertEquals(2, stats.visionInterruptCount)
        assertEquals("Hết Nhựa Cô Đặc", stats.lastStopReason)

        val summary = stats.formatOneLineSummary()
        assertTrue(summary.contains("Ván: 3"))
        assertTrue(summary.contains("40s/ván"))
        assertTrue(summary.contains("120N"))
        assertTrue(summary.contains("Mắt ngắt: 2"))
        assertTrue(summary.contains("Hết Nhựa Cô Đặc"))

        stats.reset()
        assertEquals(0, stats.completedRuns)
        assertEquals(0, stats.totalEstimatedResin)
        assertEquals(0, stats.visionInterruptCount)
        assertNull(stats.lastStopReason)
    }
}
