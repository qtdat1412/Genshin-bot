package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotConfigBackupTest {

    @Test
    fun exportAndImportJson_fullSnapshotRoundTripsAccurately() {
        val customButtons = ButtonCoordsStore.presetCoords(ScreenAspectPreset.RATIO_20_9).toMutableMap()
        customButtons[BotButton.BURST_Q] = 0.6425f to 0.8575f
        val customThresholds = BurstThresholds(
            minColoredSat = 0.32f,
            minColoredVal = 0.48f,
            minGlowSat = 0.22f,
            minGlowVal = 0.70f,
            minGlowRingVal = 0.60f,
            minBrightCoreVal = 0.88f,
            minBrightRingVal = 0.78f,
            minBrightMinSat = 0.16f
        )
        val original = BotConfigSnapshot(
            schemaVersion = BotConfigBackup.CURRENT_SCHEMA_VERSION,
            selectedTeam = ResinTeam.FLINS,
            panelAlpha = 82,
            autoStop = AutoStopConfig(maxLoops = 25, maxMinutes = 120),
            buttons = customButtons,
            burstThresholds = customThresholds
        )

        val json = BotConfigBackup.exportJson(original)
        val imported = BotConfigBackup.importJson(json)
        assertTrue("Valid exported JSON must import cleanly: $imported", imported is ConfigImportResult.Success)

        val success = imported as ConfigImportResult.Success
        assertTrue("Clean round-trip should produce no warnings: ${success.warnings}", success.warnings.isEmpty())
        assertEquals(ResinTeam.FLINS, success.snapshot.selectedTeam)
        assertEquals(82, success.snapshot.panelAlpha)
        assertEquals(25, success.snapshot.autoStop.safeMaxLoops)
        assertEquals(120, success.snapshot.autoStop.safeMaxMinutes)
        assertEquals(9, success.snapshot.buttons.size)
        for (btn in BotButton.entries) {
            val exp = customButtons.getValue(btn)
            val act = success.snapshot.buttons.getValue(btn)
            assertEquals("${btn.name} X", exp.first, act.first, 0.0005f)
            assertEquals("${btn.name} Y", exp.second, act.second, 0.0005f)
        }
        assertEquals(0.32f, success.snapshot.burstThresholds.minColoredSat, 0.0005f)
        assertEquals(0.88f, success.snapshot.burstThresholds.minBrightCoreVal, 0.0005f)
        assertEquals(0.16f, success.snapshot.burstThresholds.minBrightMinSat, 0.0005f)
    }

    @Test
    fun importJson_backwardCompatibleWithLegacyPartialConfigAndEnumNames() {
        // Legacy payload: missing schemaVersion, autoStop, panelAlpha, burstThresholds,
        // uses enum names (BURST_Q) and only defines 2 of 9 buttons.
        val legacyJson = """
            {
              "selectedTeam": "mavuika",
              "buttons": {
                "BURST_Q": { "x": 0.66, "y": 0.84 },
                "btn_attack": { "x": 0.81, "y": 0.76 }
              }
            }
        """.trimIndent()

        val result = BotConfigBackup.importJson(legacyJson)
        assertTrue(result is ConfigImportResult.Success)
        val ok = result as ConfigImportResult.Success

        assertEquals(ResinTeam.MAVUIKA, ok.snapshot.selectedTeam)
        assertEquals(OverlayPrefsState.DEFAULT_PANEL_ALPHA, ok.snapshot.panelAlpha)
        assertEquals(0, ok.snapshot.autoStop.safeMaxLoops)
        assertEquals(BurstThresholds.DEFAULT, ok.snapshot.burstThresholds)
        assertEquals(0.66f, ok.snapshot.buttons.getValue(BotButton.BURST_Q).first, 0.0001f)
        assertEquals(0.81f, ok.snapshot.buttons.getValue(BotButton.ATTACK).first, 0.0001f)
        // Missing buttons automatically filled with safe defaults
        assertEquals(BotButton.JOYSTICK.defaultX, ok.snapshot.buttons.getValue(BotButton.JOYSTICK).first, 0.0001f)
        assertTrue("Should warn about missing schemaVersion and partial buttons", ok.warnings.size >= 2)
    }

    @Test
    fun importJson_sanitizesOutOfBoundsValuesAndUnknownTeam() {
        val messyJson = """
            {
              "schemaVersion": 1,
              "selectedTeam": "RAIDEN_SHOGUN",
              "panelAlpha": 999,
              "autoStop": { "maxLoops": -10, "maxMinutes": 99999 },
              "buttons": {
                "btn_joystick": { "x": -2.5, "y": 4.2 },
                "btn_skill_e": { "x": "bad", "y": 0.5 }
              },
              "burstThresholds": {
                "minColoredSat": -0.5,
                "minBrightCoreVal": 5.0
              }
            }
        """.trimIndent()

        val result = BotConfigBackup.importJson(messyJson) as ConfigImportResult.Success
        assertNull(result.snapshot.selectedTeam)
        assertEquals(OverlayPrefsState.MAX_PANEL_ALPHA, result.snapshot.panelAlpha)
        assertEquals(0, result.snapshot.autoStop.safeMaxLoops)
        assertEquals(OverlayPrefsState.MAX_AUTO_STOP_MINUTES, result.snapshot.autoStop.safeMaxMinutes)

        // Clamped out-of-range joystick coords
        val joy = result.snapshot.buttons.getValue(BotButton.JOYSTICK)
        assertEquals(ButtonCoordsStore.MIN_PCT, joy.first, 0.0001f)
        assertEquals(ButtonCoordsStore.MAX_PCT, joy.second, 0.0001f)

        // Wrong-type skill_e falls back to default
        val skillE = result.snapshot.buttons.getValue(BotButton.SKILL_E)
        assertEquals(BotButton.SKILL_E.defaultX, skillE.first, 0.0001f)
        assertEquals(BotButton.SKILL_E.defaultY, skillE.second, 0.0001f)

        // Clamped burst thresholds
        assertEquals(BurstThresholdsStore.MIN_THRESHOLD, result.snapshot.burstThresholds.minColoredSat, 0.0001f)
        assertEquals(BurstThresholdsStore.MAX_THRESHOLD, result.snapshot.burstThresholds.minBrightCoreVal, 0.0001f)
        assertTrue(result.warnings.isNotEmpty())
    }

    @Test
    fun importJson_rejectsMalformedHostileAndUnsupportedPayloads() {
        val invalidPayloads = listOf(
            "",
            "   ",
            "not json at all",
            "{ \"buttons\": ",
            "[1, 2, 3]",
            "{ \"unrelated\": true }",
            "{ \"schemaVersion\": 99, \"buttons\": {} }",
            "{ \"schemaVersion\": \"v1\", \"buttons\": {} }",
            "{ \"schemaVersion\": 1, \"buttons\": [1, 2] }",
            "{".repeat(25) + "}".repeat(25),
            "{ \"schemaVersion\": 1, \"buttons\": {} } trailing_garbage",
            "{ \"pad\": \"" + "A".repeat(40_000) + "\" }"
        )

        for (payload in invalidPayloads) {
            val res = BotConfigBackup.importJson(payload)
            assertTrue("Payload must fail validation: ${payload.take(40)}", res is ConfigImportResult.Failure)
            assertTrue((res as ConfigImportResult.Failure).errorMessage.isNotBlank())
        }
    }

    @Test
    fun burstThresholdsStore_sanitizeRecoversFromNaNAndExtremes() {
        val sanitized = BurstThresholdsStore.sanitize(
            BurstThresholds(
                minColoredSat = Float.NaN,
                minColoredVal = Float.POSITIVE_INFINITY,
                minGlowSat = -1f,
                minGlowVal = 2.5f
            )
        )
        assertEquals(BurstThresholds.DEFAULT.minColoredSat, sanitized.minColoredSat, 0.0001f)
        assertEquals(BurstThresholds.DEFAULT.minColoredVal, sanitized.minColoredVal, 0.0001f)
        assertEquals(BurstThresholdsStore.MIN_THRESHOLD, sanitized.minGlowSat, 0.0001f)
        assertEquals(BurstThresholdsStore.MAX_THRESHOLD, sanitized.minGlowVal, 0.0001f)
    }
}
