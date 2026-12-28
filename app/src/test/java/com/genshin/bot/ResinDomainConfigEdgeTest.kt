package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResinDomainConfigEdgeTest {

    private val allowedButtons = setOf(
        BotButton.SKILL_E, BotButton.ATTACK, BotButton.BURST_Q,
        BotButton.SLOT_1, BotButton.SLOT_2, BotButton.SLOT_3
    )

    @Test
    fun everyAction_hasSaneTimingAndKnownButton() {
        for (team in ResinTeam.entries) {
            for (a in ResinDomainConfig.getCombo(team)) {
                val tag = "${team.name}/${a.name}"
                assertTrue("$tag: button lạ ${a.button}", a.button in allowedButtons)
                assertTrue("$tag: delay quá ngắn", a.delayMs >= 150L)
                assertTrue("$tag: delay quá dài", a.delayMs <= 3_000L)
                assertTrue("$tag: jitter phải nhỏ hơn delay", a.jitterMs / 2 < a.delayMs)
                assertTrue("$tag: jitter âm", a.jitterMs >= 0L)
                assertTrue("$tag: fallback phải là nút bấm được", a.fallbackButton in allowedButtons)
            }
        }
    }

    @Test
    fun holdActions_haveHoldDurationAndOthersDoNot() {
        for (team in ResinTeam.entries) {
            for (a in ResinDomainConfig.getCombo(team)) {
                if (a.type == ResinActionType.HOLD) {
                    assertTrue("${a.name}: giữ quá ngắn", a.holdMs >= 200L)
                    assertTrue("${a.name}: giữ quá dài", a.holdMs <= DomainFarmConfig.MAX_SPIN_HOLD_MS)
                } else {
                    assertEquals("${a.name}: không được có holdMs", 0L, a.holdMs)
                }
            }
        }
    }

    @Test
    fun actionNames_areUniquePerTeam() {
        for (team in ResinTeam.entries) {
            val names = ResinDomainConfig.getCombo(team).map { it.name }
            assertEquals("Trùng tên bước ở ${team.name}", names.size, names.toSet().size)
        }
    }

    @Test
    fun comboDuration_staysInsidePlausibleWindow() {
        for (team in ResinTeam.entries) {
            val total = ResinDomainConfig.getCombo(team).sumOf { it.delayMs + it.holdMs }
            assertTrue("${team.name} quá nhanh: $total", total >= 10_000L)
            assertTrue("${team.name} quá chậm: $total", total <= 40_000L)
        }
    }

    @Test
    fun burstSteps_waitsAreBoundedAndFallbackIsFasterThanFullWait() {
        for (team in ResinTeam.entries) {
            for (a in ResinDomainConfig.getCombo(team).filter { it.type == ResinActionType.CHECK_BURST_Q }) {
                assertTrue(a.burstWaitMs <= 3_000L)
                assertTrue("${a.name}: bấm đệm phải ngắn hơn chờ hoạt cảnh", a.fallbackWaitMs < a.burstWaitMs)
                assertEquals(BotButton.ATTACK, a.fallbackButton)
            }
        }
    }

    @Test
    fun combosEndByReturningControlToSlotOneCharacter() {
        // Mỗi lượt phải kết thúc bằng thao tác của nhân vật #1 để lượt sau bắt đầu đúng vị trí.
        val mav = ResinDomainConfig.getCombo(ResinTeam.MAVUIKA)
        assertEquals(ResinActionType.HOLD, mav.last().type)
        assertTrue(mav.last().name.startsWith("Mavuika"))
        val flins = ResinDomainConfig.getCombo(ResinTeam.FLINS)
        assertTrue(flins.last().name.startsWith("Flins"))
    }

    @Test
    fun movementConstants_areConsistent() {
        assertTrue(ResinDomainConfig.DOOR_TO_KEY_MS > ResinDomainConfig.RETRY_TO_KEY_MS)
        assertTrue(ResinDomainConfig.RETRY_TO_KEY_MS > 0L)
        assertTrue(ResinDomainConfig.DOOR_TO_KEY_MS <= 5_000L)
        assertTrue(ResinDomainConfig.AFTER_KEY_TAP_WAIT_MS > 0L)
        assertTrue(ResinDomainConfig.LOOP_COOLDOWN_MS > 0L)
        assertTrue(ResinDomainConfig.DISMISS_POPUP_X in 0f..1f)
        assertTrue(ResinDomainConfig.DISMISS_POPUP_Y in 0f..1f)
        assertTrue(ResinDomainConfig.JOYSTICK_DRAG_UP_PCT in 0.05f..0.5f)
    }

    @Test
    fun joystickDragTarget_keepsXAndNeverDragsDownwards() {
        for (btn in BotButton.entries) {
            val (tx, ty) = ResinDomainConfig.computeJoystickDragTarget(btn.defaultX, btn.defaultY)
            assertEquals(btn.defaultX, tx, 0.0001f)
            assertTrue(ty <= btn.defaultY || ty == 0.05f)
        }
    }

    @Test
    fun teamNotices_mentionTheirOwnRoster() {
        val mav = ResinDomainConfig.getNoticeForTeam(ResinTeam.MAVUIKA)
        assertTrue(mav.contains(ResinDomainConfig.NOTICE_MESSAGE))
        assertTrue(mav.contains("Xilonen") && mav.contains("Citlali") && mav.contains("Bennett"))
        val flins = ResinDomainConfig.getNoticeForTeam(ResinTeam.FLINS)
        assertTrue(flins.contains("Ineffa") && flins.contains("Sucrose") && flins.contains("Aino"))
    }
}
