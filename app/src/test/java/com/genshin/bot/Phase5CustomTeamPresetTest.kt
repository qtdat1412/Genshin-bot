package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase5CustomTeamPresetTest {

    @Test
    fun defaultPreset_compilesExact5StageSlotOrderAndSafeAnimationDelays() {
        // Default: Slot 1 E -> Slot 2 E+Q -> Slot 3 E+Q -> Slot 4 E+Q -> Slot 1 Q+CA
        val plan = CustomTeamRotationConfig.DEFAULT.compileToPlan()
        assertEquals(CustomTeamRotationConfig.PLAN_KEY, plan.key)
        assertEquals("Tự chỉnh", plan.displayName)
        assertEquals(1, plan.startActiveSlot)
        assertTrue(plan.steps.isNotEmpty())

        // Verify mobile 3-slot party mapping switches produce the exact slot sequence 1 -> 2 -> 3 -> 4 -> 1
        var active = plan.startActiveSlot
        val visitedSlots = mutableListOf(active)
        for (step in plan.steps) {
            if (MobilePartySlotMapper.isSwitchButton(step.button)) {
                assertTrue(
                    "Switch delay must meet MIN_POST_SWITCH_DELAY_MS",
                    step.delayMs >= ResinDomainConfig.MIN_POST_SWITCH_DELAY_MS
                )
                active = MobilePartySlotMapper.nextActiveSlot(active, step.button)
                visitedSlots += active
            }
        }
        assertEquals(listOf(1, 2, 3, 4, 1), visitedSlots)

        // Every E immediately before BURST_Q must respect MIN_POST_SKILL_E_BEFORE_Q_MS
        for (i in 0 until plan.steps.lastIndex) {
            val cur = plan.steps[i]
            val next = plan.steps[i + 1]
            if (cur.button == BotButton.SKILL_E && next.button == BotButton.BURST_Q) {
                assertTrue(
                    "E -> Q exit delay must be >= ${ResinDomainConfig.MIN_POST_SKILL_E_BEFORE_Q_MS}ms",
                    cur.delayMs >= ResinDomainConfig.MIN_POST_SKILL_E_BEFORE_Q_MS
                )
            }
        }

        // Verify direct TAP BURST_Q steps (no Soi Q) and final HOLD CA exists
        assertEquals(4, plan.steps.count { it.button == BotButton.BURST_Q && it.type == ResinActionType.TAP })
        assertEquals(0, plan.steps.count { it.type == ResinActionType.CHECK_BURST_Q })
        val holdStep = plan.steps.last()
        assertEquals(ResinActionType.HOLD, holdStep.type)
        assertEquals(BotButton.ATTACK, holdStep.button)
        assertEquals(2_400L, holdStep.holdMs)
    }

    @Test
    fun emptyStageList_compilesSafelyWithoutCrash() {
        val emptyCfg = CustomTeamRotationConfig(emptyList())
        val plan = emptyCfg.compileToPlan()
        assertEquals(1, plan.startActiveSlot)
        assertEquals(1, plan.steps.size)
        assertEquals(BotButton.ATTACK, plan.steps.first().button)
    }

    @Test
    fun allActionKinds_encodeDecodeAndJsonBackupRoundTrip() {
        val customStages = listOf(
            CustomTeamStage(2, CustomStageAction.Q_THEN_E, 550L),
            CustomTeamStage(4, CustomStageAction.E_PLUS_2NA, 450L),
            CustomTeamStage(3, CustomStageAction.BURST_Q, 1_800L),
            CustomTeamStage(1, CustomStageAction.NORMAL_ATTACK_ONLY, 400L),
            CustomTeamStage(1, CustomStageAction.Q_PLUS_HOLD_CA, 3_200L)
        )
        val cfg = CustomTeamRotationConfig(customStages)
        val decoded = CustomTeamRotationConfig.decode(cfg.encode())
        assertEquals(cfg.sanitized(), decoded)

        val plan = decoded.compileToPlan()
        assertEquals(2, plan.startActiveSlot)
        assertTrue(plan.steps.any { it.type == ResinActionType.HOLD && it.holdMs == 3_200L })

        // Round-trip through Phase 4 ConfigBackupManager JSON
        val snapshot = BotConfigSnapshot(
            useCustomTeamPreset = true,
            customTeamPreset = cfg
        )
        val json = ConfigBackupManager.exportToJson(snapshot)
        assertTrue(json.contains("\"customTeamPreset\""))
        val imported = ConfigBackupManager.importFromJson(json)
        assertTrue(imported is ConfigImportResult.Success)
        val restored = (imported as ConfigImportResult.Success).snapshot
        assertTrue(restored.useCustomTeamPreset)
        assertEquals(cfg.sanitized(), restored.customTeamPreset.sanitized())
    }

    @Test
    fun existingPresetsMavuikaAndFlins_remainUntouched() {
        assertEquals(listOf(ResinTeam.MAVUIKA, ResinTeam.FLINS), ResinTeam.entries)
        val mavuikaPlan = ResinDomainConfig.presetPlan(ResinTeam.MAVUIKA)
        val flinsPlan = ResinDomainConfig.presetPlan(ResinTeam.FLINS)
        assertTrue(mavuikaPlan.steps.isNotEmpty())
        assertTrue(flinsPlan.steps.isNotEmpty())
    }
}
