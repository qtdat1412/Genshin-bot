package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResinDomainConfigTest {

    @Test
    fun mavuikaCombo_followsExactRotationAndReturnsToSlot1() {
        val steps = ResinDomainConfig.getCombo(ResinTeam.MAVUIKA)
        assertTrue(steps.isNotEmpty())

        var activeChar = 1 // Ô1 Mavuika
        val visited = mutableListOf(activeChar)
        val switchButtons = mutableListOf<BotButton>()
        for (step in steps) {
            if (MobilePartySlotMapper.isSwitchButton(step.button)) {
                switchButtons.add(step.button)
                activeChar = MobilePartySlotMapper.nextActiveSlot(activeChar, step.button)
                visited.add(activeChar)
            }
        }
        // Ô1 Mavuika -> Ô2 Xilonen -> Ô3 Bennett -> Ô4 Citlali -> Ô1 Mavuika
        assertEquals(listOf(1, 2, 3, 4, 1), visited)
        // Chuỗi phím UI 3 ô bên phải: UI_1 -> UI_2 -> UI_3 -> UI_1
        assertEquals(
            listOf(BotButton.SLOT_1, BotButton.SLOT_2, BotButton.SLOT_3, BotButton.SLOT_1),
            switchButtons
        )

        val names = steps.map { it.name }
        assertEquals("Mavuika E", names.first())
        assertTrue(names.indexOf("Xilonen E") < names.indexOf("Xilonen N3"))
        assertTrue(names.indexOf("Xilonen N3") < names.indexOf("Bennett E"))
        assertTrue(names.indexOf("Bennett E") < names.indexOf("Bennett Q"))
        assertTrue(names.indexOf("Bennett Q") < names.indexOf("Citlali E"))
        assertTrue(names.indexOf("Citlali E") < names.indexOf("Citlali Q"))
        assertTrue(names.indexOf("Citlali Q") < names.indexOf("Mavuika Q"))
        assertTrue(names.indexOf("Mavuika Q") < names.indexOf("Mavuika Trọng kích"))
        val spinStep = steps.last()
        assertEquals(ResinActionType.HOLD, spinStep.type)
        assertEquals(BotButton.ATTACK, spinStep.button)
        assertEquals(ResinDomainConfig.DEFAULT_MAVUIKA_SPIN_HOLD_MS, spinStep.holdMs)
    }

    @Test
    fun flinsCombo_followsExactRotationAndReturnsToSlot1() {
        val steps = ResinDomainConfig.getCombo(ResinTeam.FLINS)
        assertTrue(steps.isNotEmpty())

        var activeChar = 1 // Ô1 Flins đứng sân ban đầu
        val visited = mutableListOf(activeChar)
        val switchButtons = mutableListOf<BotButton>()
        for (step in steps) {
            if (MobilePartySlotMapper.isSwitchButton(step.button)) {
                switchButtons.add(step.button)
                activeChar = MobilePartySlotMapper.nextActiveSlot(activeChar, step.button)
                visited.add(activeChar)
            }
        }
        // Mặc định đội hình Flins: 1=Flins, 2=Ineffa, 3=Sucrose, 4=Aino
        // Thứ tự ra sân: Ô1 Flins -> Ô2 Ineffa (UI_1) -> Ô4 Aino (UI_3) -> Ô3 Sucrose (UI_3) -> Ô1 Flins (UI_1)
        assertEquals(listOf(1, 2, 4, 3, 1), visited)
        assertEquals(
            listOf(BotButton.SLOT_1, BotButton.SLOT_3, BotButton.SLOT_3, BotButton.SLOT_1),
            switchButtons
        )

        val names = steps.map { it.name }
        assertEquals("Sang Ineffa", names.first())
        assertTrue(names.indexOf("Ineffa E") < names.indexOf("Sang Aino"))
        assertTrue(names.indexOf("Aino E1") < names.indexOf("Aino E2"))
        assertEquals(ResinDomainConfig.DOUBLE_SKILL_E_GAP_MS, steps.first { it.name == "Aino E1" }.delayMs)
        assertTrue(names.indexOf("Aino E2") < names.indexOf("Aino Q"))
        assertTrue(names.indexOf("Aino Q") < names.indexOf("Sucrose E"))
        assertTrue(names.indexOf("Sucrose E") < names.indexOf("Sucrose Q"))
        assertTrue(names.indexOf("Sucrose Q") < names.indexOf("Flins E (Trạng thái)"))
        assertTrue(names.indexOf("Flins E (Trạng thái)") < names.indexOf("Flins E1"))
        assertTrue(names.indexOf("Flins E1") < names.indexOf("Flins N2"))
        assertTrue(names.indexOf("Flins N2") < names.indexOf("Flins Q1"))
        assertTrue(names.indexOf("Flins Q1") < names.indexOf("Flins E2"))
        assertTrue(names.indexOf("Flins E2") < names.indexOf("Flins N10"))
        assertTrue(names.indexOf("Flins N10") < names.indexOf("Flins Q2"))
    }

    @Test
    fun checkBurstQSteps_haveSafeFallbackAndNonCaptureDelays() {
        for (team in ResinTeam.entries) {
            val burstSteps = ResinDomainConfig.getCombo(team)
                .filter { it.type == ResinActionType.CHECK_BURST_Q }
            assertTrue("Team $team should have CHECK_BURST_Q steps", burstSteps.isNotEmpty())
            for (step in burstSteps) {
                assertEquals(BotButton.BURST_Q, step.button)
                val minExpected = if (step.isQuickBurst) {
                    ResinDomainConfig.QUICK_BURST_WAIT_MS
                } else {
                    ResinDomainConfig.FULL_BURST_WAIT_MS
                }
                assertTrue("Non-capture delay too short for ${step.name}", step.delayMs >= minExpected)
                assertTrue("Burst wait too short for ${step.name}", step.burstWaitMs >= minExpected)
                assertTrue("Fallback wait must be positive", step.fallbackWaitMs in 100L..800L)
            }
        }
    }

    @Test
    fun joystickDragTarget_alwaysMovesUpAndStaysInBounds() {
        val (tx, ty) = ResinDomainConfig.computeJoystickDragTarget(0.190f, 0.750f)
        assertEquals(0.190f, tx, 0.0001f)
        assertEquals(0.750f - ResinDomainConfig.JOYSTICK_DRAG_UP_PCT, ty, 0.0001f)

        val (_, edgeY) = ResinDomainConfig.computeJoystickDragTarget(0.15f, 0.12f)
        assertTrue(edgeY >= 0.05f)
        assertTrue(edgeY < 0.12f)
    }
}
