package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResinDomainConfigTest {

    private fun simulatePartySlotSwitch(currentActive: Int, slotButton: BotButton): Int {
        val offField = (1..4).filter { it != currentActive }
        return when (slotButton) {
            BotButton.SLOT_1 -> offField[0]
            BotButton.SLOT_2 -> offField[1]
            BotButton.SLOT_3 -> offField[2]
            else -> currentActive
        }
    }

    @Test
    fun mavuikaCombo_followsExactRotationAndReturnsToSlot1() {
        val steps = ResinDomainConfig.getCombo(ResinTeam.MAVUIKA)
        assertTrue(steps.isNotEmpty())

        var activeChar = 1 // #1 Mavuika
        val visited = mutableListOf(activeChar)
        for (step in steps) {
            if (step.button in setOf(BotButton.SLOT_1, BotButton.SLOT_2, BotButton.SLOT_3)) {
                activeChar = simulatePartySlotSwitch(activeChar, step.button)
                visited.add(activeChar)
            }
        }
        // #1 Mavuika -> #2 Xilonen -> #4 Bennett -> #3 Citlali -> #1 Mavuika
        assertEquals(listOf(1, 2, 4, 3, 1), visited)

        // Verify key actions exist in order
        val names = steps.map { it.name }
        assertEquals("Mavuika E", names.first())
        assertTrue(names.contains("Xilonen E"))
        assertTrue(names.contains("Xilonen N3"))
        assertTrue(names.contains("Bennett E"))
        assertTrue(names.contains("Bennett Q"))
        assertTrue(names.contains("Citlali E"))
        assertTrue(names.contains("Citlali Q"))
        assertTrue(names.contains("Mavuika Q"))
        assertTrue(steps.count { it.type == ResinActionType.HOLD } >= 3)
    }

    @Test
    fun flinsCombo_followsExactRotationAndReturnsToSlot1() {
        val steps = ResinDomainConfig.getCombo(ResinTeam.FLINS)
        assertTrue(steps.isNotEmpty())

        var activeChar = 1 // #1 Flins
        val visited = mutableListOf(activeChar)
        for (step in steps) {
            if (step.button in setOf(BotButton.SLOT_1, BotButton.SLOT_2, BotButton.SLOT_3)) {
                activeChar = simulatePartySlotSwitch(activeChar, step.button)
                visited.add(activeChar)
            }
        }
        // #1 Flins -> #2 Ineffa -> #4 Aino -> #3 Sucrose -> #1 Flins
        assertEquals(listOf(1, 2, 4, 3, 1), visited)

        val names = steps.map { it.name }
        assertTrue(names.indexOf("Ineffa E") < names.indexOf("Ineffa Q"))
        assertTrue(names.indexOf("Aino E") < names.indexOf("Aino Q"))
        assertTrue(names.indexOf("Sucrose E") < names.indexOf("Flins E1"))
        assertTrue(names.indexOf("Flins E1") < names.indexOf("Flins E2"))
        assertTrue(names.indexOf("Flins E2") < names.indexOf("Flins Q1"))
        assertTrue(names.indexOf("Flins Q1") < names.indexOf("Flins E3"))
        assertTrue(names.indexOf("Flins E3") < names.indexOf("Flins Q2"))
    }

    @Test
    fun checkBurstQSteps_haveSafeFallbackAndNonCaptureDelays() {
        for (team in ResinTeam.entries) {
            val burstSteps = ResinDomainConfig.getCombo(team)
                .filter { it.type == ResinActionType.CHECK_BURST_Q }
            assertTrue("Team $team should have CHECK_BURST_Q steps", burstSteps.isNotEmpty())
            for (step in burstSteps) {
                assertEquals(BotButton.BURST_Q, step.button)
                assertTrue("Non-capture delay too short for ${step.name}", step.delayMs >= 1200L)
                assertTrue("Burst wait too short for ${step.name}", step.burstWaitMs >= 1200L)
                assertTrue("Fallback wait must be positive", step.fallbackWaitMs in 100L..800L)
            }
        }
    }

    @Test
    fun joystickDragTarget_alwaysMovesUpAndStaysInBounds() {
        val (tx, ty) = ResinDomainConfig.computeJoystickDragTarget(0.165f, 0.755f)
        assertEquals(0.165f, tx, 0.0001f)
        assertEquals(0.755f - ResinDomainConfig.JOYSTICK_DRAG_UP_PCT, ty, 0.0001f)

        val (_, edgeY) = ResinDomainConfig.computeJoystickDragTarget(0.15f, 0.12f)
        assertTrue(edgeY >= 0.05f)
        assertTrue(edgeY < 0.12f)
    }
}
