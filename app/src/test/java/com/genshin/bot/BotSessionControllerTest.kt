package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotSessionControllerTest {

    @Test
    fun pauseResumeAndElapsedTimer_excludePausedDuration() {
        val ctrl = BotSessionController(maxLogLines = 3)
        ctrl.start(nowMs = 1_000L, label = "Mavuika")
        assertEquals(BotRunState.RUNNING, ctrl.state)

        // 5 seconds active
        assertEquals(5_000L, ctrl.elapsedMs(6_000L))
        assertTrue(ctrl.pause(6_000L))
        assertEquals(BotRunState.PAUSED, ctrl.state)

        // 10 seconds paused -> elapsed must remain 5s
        assertEquals(5_000L, ctrl.elapsedMs(16_000L))
        assertTrue(ctrl.resume(16_000L))
        assertEquals(BotRunState.RUNNING, ctrl.state)

        // 3 more seconds active -> total 8s
        assertEquals(8_000L, ctrl.elapsedMs(19_000L))
        assertEquals("00:08", BotSessionController.formatDuration(ctrl.elapsedMs(19_000L)))

        ctrl.stop(19_000L, "Dừng")
        assertEquals(BotRunState.IDLE, ctrl.state)
        assertFalse(ctrl.isActive)
    }

    @Test
    fun autoStop_triggersOnMaxLoopsOrMaxMinutes() {
        val ctrl = BotSessionController()
        ctrl.autoStopConfig = AutoStopConfig(maxLoops = 3, maxMinutes = 10)
        ctrl.start(nowMs = 0L, label = "Test")

        ctrl.recordLoop()
        ctrl.recordLoop()
        assertNull(ctrl.checkAutoStop(60_000L))

        ctrl.recordLoop()
        val loopReason = ctrl.checkAutoStop(60_000L)
        assertNotNull(loopReason)
        assertTrue(loopReason!!.contains("3"))

        // Time-only limit
        val timeCtrl = BotSessionController()
        timeCtrl.autoStopConfig = AutoStopConfig(maxLoops = 0, maxMinutes = 15)
        timeCtrl.start(nowMs = 0L, label = "Overnight")
        assertNull(timeCtrl.checkAutoStop(14 * 60_000L))
        val timeReason = timeCtrl.checkAutoStop(15 * 60_000L)
        assertNotNull(timeReason)
        assertTrue(timeReason!!.contains("15"))
    }

    @Test
    fun miniLog_keepsOnlyLastThreeLines() {
        val ctrl = BotSessionController(maxLogLines = 3)
        ctrl.appendLog("Bước 1")
        ctrl.appendLog("Bước 2")
        ctrl.appendLog("Bước 3")
        ctrl.appendLog("Bước 4")
        assertEquals(listOf("Bước 2", "Bước 3", "Bước 4"), ctrl.recentLogs())
    }

    @Test
    fun clampOverlayPosition_keepsViewsInsideScreenBounds() {
        // Negative coordinates
        assertEquals(0 to 0, BotSessionController.clampOverlayPosition(-50, -30, 120, 120, 1080, 2400))
        // Overflow right & bottom
        assertEquals(960 to 2280, BotSessionController.clampOverlayPosition(1200, 2500, 120, 120, 1080, 2400))
        // Landscape
        assertEquals(1930 to 720, BotSessionController.clampOverlayPosition(2200, 900, 470, 360, 2400, 1080))
    }
}
