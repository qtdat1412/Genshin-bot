package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

        val switchSteps = steps.filter { MobilePartySlotMapper.isSwitchButton(it.button) }
        assertTrue(switchSteps.all { it.delayMs == ResinDomainConfig.MAVUIKA_SWITCH_DELAY_MS })

        val names = steps.map { it.name }
        assertEquals("Mavuika E", names.first())
        assertEquals(450L, steps.first { it.name == "Mavuika E" }.delayMs)
        assertEquals(420L, steps.first { it.name == "Xilonen E" }.delayMs)
        assertEquals(360L, steps.first { it.name == "Xilonen N1" }.delayMs)
        assertEquals(400L, steps.first { it.name == "Xilonen N2" }.delayMs)
        assertFalse("Không đánh thừa N3 cho Xilonen", names.contains("Xilonen N3"))
        assertEquals(850L, steps.first { it.name == "Bennett E" }.delayMs)
        assertEquals(1100L, steps.first { it.name == "Bennett Q" }.burstWaitMs)
        assertTrue(steps.first { it.name == "Bennett Q" }.isFourStarBurst)
        assertEquals(650L, steps.first { it.name == "Citlali E" }.delayMs)
        assertEquals(2100L, steps.first { it.name == "Citlali Q" }.burstWaitMs)
        assertEquals(2350L, steps.first { it.name == "Mavuika Q" }.burstWaitMs)
        assertTrue(names.indexOf("Xilonen E") < names.indexOf("Xilonen N2"))
        assertTrue(names.indexOf("Xilonen N2") < names.indexOf("Bennett E"))
        assertTrue(names.indexOf("Bennett E") < names.indexOf("Bennett Q"))
        assertTrue(names.indexOf("Bennett Q") < names.indexOf("Citlali E"))
        assertTrue(names.indexOf("Citlali E") < names.indexOf("Citlali Q"))
        assertEquals("Không đánh thường thừa sau Citlali Q", names.indexOf("Citlali Q") + 1, names.indexOf("Về Mavuika"))
        assertTrue(names.indexOf("Citlali Q") < names.indexOf("Mavuika Q"))
        val holdSteps = steps.filter { it.type == ResinActionType.HOLD }
        assertTrue(holdSteps.isNotEmpty())
        assertTrue(holdSteps.all { it.button == BotButton.ATTACK && it.holdMs >= 1500L })
        assertTrue(names.indexOf("Mavuika Q") < names.indexOf(holdSteps.first().name))
        assertEquals(ResinDomainConfig.DEFAULT_MAVUIKA_SPIN_HOLD_MS, holdSteps.sumOf { it.holdMs })
        assertTrue("Tổng 1 chu kỳ phải >= 18000ms khớp hồi Nộ 18s", steps.sumOf { it.delayMs + it.holdMs } >= 18_000L)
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
                assertEquals(ResinDomainConfig.FLINS_SWITCH_DELAY_MS, step.delayMs)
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
        assertEquals(720L, steps.first { it.name == "Ineffa E" }.delayMs)
        assertEquals(780L, steps.first { it.name == "Aino E" }.delayMs)
        assertEquals(450L, steps.first { it.name == "Aino Q" }.delayMs)
        assertTrue(steps.first { it.name == "Aino Q" }.isFourStarBurst)
        assertEquals(550L, steps.first { it.name == "Sucrose E" }.delayMs)
        assertEquals(950L, steps.first { it.name == "Sucrose Q" }.burstWaitMs)
        assertTrue(steps.first { it.name == "Sucrose Q" }.isFourStarBurst)
        assertEquals(350L, steps.first { it.name == "Flins E1" }.delayMs)
        assertEquals(850L, steps.first { it.name == "Flins Q1" }.burstWaitMs)
        assertEquals(350L, steps.first { it.name == "Flins E2" }.delayMs)
        assertEquals(850L, steps.first { it.name == "Flins Q2" }.burstWaitMs)
        assertTrue(names.indexOf("Ineffa E") < names.indexOf("Sang Aino"))
        assertTrue(names.indexOf("Aino E") < names.indexOf("Aino Q"))
        assertTrue(names.indexOf("Aino Q") < names.indexOf("Sucrose E"))
        assertTrue(names.indexOf("Sucrose E") < names.indexOf("Sucrose Q"))
        assertTrue(names.indexOf("Sucrose Q") < names.indexOf("Flins E1"))
        assertTrue(names.indexOf("Flins E1") < names.indexOf("Flins N3"))
        assertTrue(names.indexOf("Flins N3") < names.indexOf("Flins Q1"))
        assertTrue(names.indexOf("Flins Q1") < names.indexOf("Flins E2"))
        assertTrue(names.indexOf("Flins E2") < names.indexOf("Flins N5"))
        assertTrue(names.indexOf("Flins N5") < names.indexOf("Flins Q2"))
        assertTrue(names.indexOf("Flins Q2") < names.indexOf("Flins N7"))
    }

    @Test
    fun checkBurstQSteps_haveSafeDirectTapDelaysWithoutSoiQ() {
        for (team in ResinTeam.entries) {
            val burstSteps = ResinDomainConfig.getCombo(team)
                .filter { it.button == BotButton.BURST_Q }
            assertTrue("Team $team should have BURST_Q steps", burstSteps.isNotEmpty())
            for (step in burstSteps) {
                assertEquals(ResinActionType.TAP, step.type)
                val minExpected = when {
                    step.atomicGroupId == ResinDomainConfig.ATOMIC_GROUP_AINO_EQ -> ResinDomainConfig.FLINS_AINO_Q_WAIT_MS
                    step.isFourStarBurst -> ResinDomainConfig.FOUR_STAR_BURST_LOCK_MS
                    step.isQuickBurst -> ResinDomainConfig.QUICK_BURST_WAIT_MS
                    else -> ResinDomainConfig.FIVE_STAR_BURST_LOCK_MS
                }
                assertTrue("Direct Q delay too short for ${step.name}", step.delayMs >= minExpected)
                assertTrue("Burst wait too short for ${step.name}", step.burstWaitMs >= minExpected)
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
