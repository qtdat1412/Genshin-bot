package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotSessionControllerEdgeTest {

    private val minute = 60_000L

    @Test
    fun autoStopLoops_triggersOnlyAfterNthLoopFinishes() {
        val ctrl = BotSessionController()
        ctrl.autoStopConfig = AutoStopConfig(maxLoops = 3)
        ctrl.start(0L, "Test")

        // Lượt 1 đang chạy (chưa xong): tuyệt đối chưa được dừng.
        assertEquals(1, ctrl.nextLoopNumber)
        assertNull(ctrl.checkAutoStop(1_000L))

        ctrl.recordLoop()
        ctrl.recordLoop()
        // Lượt 3 đang chạy, đã xong 2 lượt -> chưa dừng (không cắt ngang lượt thứ N).
        assertEquals(3, ctrl.nextLoopNumber)
        assertNull(ctrl.checkAutoStop(2_000L))

        ctrl.recordLoop()
        val reason = ctrl.checkAutoStop(3_000L)
        assertNotNull(reason)
        assertTrue(reason!!.contains("3"))
    }

    @Test
    fun autoStopLoops_oneLoopLimit() {
        val ctrl = BotSessionController()
        ctrl.autoStopConfig = AutoStopConfig(maxLoops = 1)
        ctrl.start(0L, "Test")
        assertNull(ctrl.checkAutoStop(0L))
        ctrl.recordLoop()
        assertNotNull(ctrl.checkAutoStop(0L))
    }

    @Test
    fun autoStopMinutes_excludesPausedTimeAndFiresExactlyAtLimit() {
        val ctrl = BotSessionController()
        ctrl.autoStopConfig = AutoStopConfig(maxMinutes = 10)
        ctrl.start(0L, "Test")

        assertTrue(ctrl.pause(6 * minute))
        // Tạm dừng 30 phút không được tính vào thời gian chạy.
        assertNull(ctrl.checkAutoStop(36 * minute))
        assertTrue(ctrl.resume(36 * minute))

        assertNull(ctrl.checkAutoStop(39 * minute))
        assertNull(ctrl.checkAutoStop(40 * minute - 1))
        val reason = ctrl.checkAutoStop(40 * minute)
        assertNotNull(reason)
        assertTrue(reason!!.contains("10"))
    }

    @Test
    fun autoStop_neverFiresWhilePausedOrIdle() {
        val ctrl = BotSessionController()
        ctrl.autoStopConfig = AutoStopConfig(maxLoops = 1, maxMinutes = 1)
        assertNull(ctrl.checkAutoStop(10 * minute)) // IDLE

        ctrl.start(0L, "Test")
        ctrl.recordLoop()
        ctrl.pause(2 * minute)
        assertNull(ctrl.checkAutoStop(100 * minute)) // PAUSED
    }

    @Test
    fun autoStop_firstConditionReachedWins() {
        val ctrl = BotSessionController()
        ctrl.autoStopConfig = AutoStopConfig(maxLoops = 100, maxMinutes = 5)
        ctrl.start(0L, "Test")
        ctrl.recordLoop()
        val reason = ctrl.checkAutoStop(5 * minute)
        assertNotNull(reason)
        assertTrue(reason!!.contains("phút"))
    }

    @Test
    fun autoStopConfig_ignoresNegativeValuesAndLabelsCorrectly() {
        val off = AutoStopConfig(maxLoops = -5, maxMinutes = -1)
        assertFalse(off.isEnabled)
        assertEquals(0, off.safeMaxLoops)
        assertEquals(0, off.safeMaxMinutes)
        assertEquals("Không giới hạn", off.shortLabel())

        val ctrl = BotSessionController()
        ctrl.autoStopConfig = off
        ctrl.start(0L, "Test")
        repeat(1000) { ctrl.recordLoop() }
        assertNull(ctrl.checkAutoStop(10_000 * minute))

        assertEquals("20 lượt / 60 phút", AutoStopConfig(20, 60).shortLabel())
        assertEquals("5 lượt", AutoStopConfig(maxLoops = 5).shortLabel())
        assertEquals("15 phút", AutoStopConfig(maxMinutes = 15).shortLabel())
    }

    @Test
    fun pauseResumeStop_validTransitionsAndRejectedOnes() {
        val ctrl = BotSessionController()
        assertEquals(BotRunState.IDLE, ctrl.state)

        // Không thể pause/resume khi đang IDLE.
        assertFalse(ctrl.pause(0L))
        assertFalse(ctrl.resume(0L))

        ctrl.start(1_000L, "Test")
        assertTrue(ctrl.isRunning)
        assertFalse(ctrl.resume(1_500L)) // đang chạy thì resume vô nghĩa

        assertTrue(ctrl.pause(2_000L))
        assertTrue(ctrl.isPaused)
        assertFalse(ctrl.pause(2_500L)) // bấm Pause 2 lần liên tiếp
        assertEquals(1_000L, ctrl.elapsedMs(9_999L))

        assertTrue(ctrl.resume(3_000L))
        assertFalse(ctrl.resume(3_100L)) // bấm Resume 2 lần liên tiếp
        assertTrue(ctrl.isRunning)

        assertTrue(ctrl.pause(4_000L))
        ctrl.stop(5_000L, "Dừng khi đang tạm dừng")
        assertEquals(BotRunState.IDLE, ctrl.state)
        assertFalse(ctrl.isActive)
        // Stop từ PAUSED không cộng thêm thời gian nghỉ.
        assertEquals(2_000L, ctrl.elapsedMs(50_000L))

        // Stop lặp lại an toàn, không đổi thời gian.
        ctrl.stop(60_000L)
        assertEquals(BotRunState.IDLE, ctrl.state)
        assertEquals(2_000L, ctrl.elapsedMs(60_000L))
        assertFalse(ctrl.pause(61_000L))
        assertFalse(ctrl.resume(61_000L))
    }

    @Test
    fun stopFromRunning_accumulatesActiveTime() {
        val ctrl = BotSessionController()
        ctrl.start(0L, "Test")
        ctrl.stop(7_000L, "Dừng")
        assertEquals(7_000L, ctrl.elapsedMs(100_000L))
    }

    @Test
    fun startAfterStop_resetsLoopsTimerAndKeepsAutoStopConfig() {
        val ctrl = BotSessionController()
        ctrl.autoStopConfig = AutoStopConfig(maxLoops = 2)
        ctrl.start(0L, "Lần 1")
        ctrl.recordLoop()
        ctrl.recordLoop()
        assertNotNull(ctrl.checkAutoStop(1_000L))
        ctrl.stop(1_000L, "Tự dừng")

        ctrl.start(10_000L, "Lần 2")
        assertEquals(0, ctrl.loopCount)
        assertEquals(0L, ctrl.elapsedMs(10_000L))
        assertNull(ctrl.checkAutoStop(10_000L))
        assertEquals(2, ctrl.autoStopConfig.safeMaxLoops)
    }

    @Test
    fun elapsed_clampsWhenClockMovesBackwards() {
        val ctrl = BotSessionController()
        ctrl.start(10_000L, "Test")
        assertEquals(0L, ctrl.elapsedMs(5_000L))
        assertTrue(ctrl.pause(5_000L))
        assertEquals(0L, ctrl.elapsedMs(20_000L))
    }

    @Test
    fun formatDuration_handlesNegativeAndHours() {
        assertEquals("00:00", BotSessionController.formatDuration(-5_000L))
        assertEquals("00:59", BotSessionController.formatDuration(59_999L))
        assertEquals("01:01:01", BotSessionController.formatDuration(3_661_000L))
        assertEquals("10:00:00", BotSessionController.formatDuration(36_000_000L))
    }

    @Test
    fun miniLog_ignoresBlankAndTrimsAndClears() {
        val ctrl = BotSessionController(maxLogLines = 2)
        ctrl.appendLog("   ")
        ctrl.appendLog("")
        assertTrue(ctrl.recentLogs().isEmpty())
        ctrl.appendLog("  A  ")
        ctrl.appendLog("B")
        ctrl.appendLog("C")
        assertEquals(listOf("B", "C"), ctrl.recentLogs())
        ctrl.clearLogs()
        assertTrue(ctrl.recentLogs().isEmpty())
    }

    @Test
    fun clampOverlayPosition_viewLargerThanScreenPinsToOrigin() {
        assertEquals(0 to 0, BotSessionController.clampOverlayPosition(300, 300, 2000, 2000, 1000, 500))
        // Xoay dọc -> ngang: bong bóng đang ở mép dưới của màn dọc phải được kéo vào trong màn ngang.
        assertEquals(960 to 1024, BotSessionController.clampOverlayPosition(960, 2280, 56, 56, 2400, 1080))
    }

    @Test
    fun rapidTeamSwitchAndPauseResumeCycles_keepCountersAndConfigConsistent() {
        val ctrl = BotSessionController(maxLogLines = 3)
        ctrl.autoStopConfig = AutoStopConfig(maxLoops = 2, maxMinutes = 10)

        // Chạy team Mavuika, hoàn tất 1 lượt, tạm dừng rồi đổi team sang Flins
        ctrl.start(0L, "Bí cảnh (Mavuika)")
        ctrl.recordLoop()
        assertTrue(ctrl.pause(2 * minute))
        ctrl.stop(3 * minute, "Đổi sang team Flins")
        assertEquals(BotRunState.IDLE, ctrl.state)
        assertFalse(ctrl.resume(4 * minute))

        // Bắt đầu team Flins: đếm lượt và đồng hồ reset sạch nhưng giữ cấu hình tự dừng
        ctrl.start(5 * minute, "Bí cảnh (Flins)")
        assertEquals(0, ctrl.loopCount)
        assertEquals(0L, ctrl.elapsedMs(5 * minute))

        // Lượt 1 xong sau 4 phút, tạm dừng 20 phút, tiếp tục rồi xong lượt 2 -> tự dừng đúng 2 lượt
        ctrl.recordLoop()
        assertNull(ctrl.checkAutoStop(9 * minute))
        assertTrue(ctrl.pause(9 * minute))
        assertTrue(ctrl.resume(29 * minute))
        assertEquals(4 * minute, ctrl.elapsedMs(29 * minute))
        ctrl.recordLoop()
        val reason = ctrl.checkAutoStop(31 * minute)
        assertNotNull(reason)
        assertTrue(reason!!.contains("2"))
    }
}
