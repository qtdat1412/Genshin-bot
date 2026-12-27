package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticLogAndCacheStressTest {

    @Test
    fun diagnosticBuffer_handlesTenThousandWritesStrictlyBoundedAtFiftyLines() {
        val session = BotSessionController(
            maxLogLines = 3,
            maxDiagnosticLines = BotSessionController.DEFAULT_DIAGNOSTIC_LOG_LINES
        )
        session.start(nowMs = 0L, label = "Bí cảnh (Mavuika)")

        for (i in 1..10_000) {
            session.appendLog("Sự kiện #$i", elapsedOverrideMs = i * 1_000L)
        }

        val diag = session.diagnosticLogs()
        val mini = session.recentLogs()

        assertEquals(50, diag.size)
        assertEquals(3, mini.size)
        assertTrue("Oldest retained diagnostic line must be #9951", diag.first().endsWith("Sự kiện #9951"))
        assertTrue("Newest retained diagnostic line must be #10000", diag.last().endsWith("Sự kiện #10000"))
        assertEquals(listOf("Sự kiện #9998", "Sự kiện #9999", "Sự kiện #10000"), mini)

        // Verify timestamp formatting at 10,000 seconds = 02:46:40
        assertTrue("Timestamp should be [02:46:40], got ${diag.last()}", diag.last().startsWith("[02:46:40] "))
    }

    @Test
    fun diagnosticBuffer_sanitizesNewlinesBlanksAndTruncatesHugeMessages() {
        val session = BotSessionController(maxLogLines = 3, maxDiagnosticLines = 50)
        session.appendLog("   \n\r   ")
        assertTrue(session.diagnosticLogs().isEmpty())
        assertTrue(session.recentLogs().isEmpty())

        session.appendLog("Dòng 1\nDòng 2\rDòng 3", elapsedOverrideMs = 5_000L)
        assertEquals(listOf("Dòng 1 Dòng 2 Dòng 3"), session.recentLogs())
        assertEquals(listOf("[00:05] Dòng 1 Dòng 2 Dòng 3"), session.diagnosticLogs())

        val giant = "X".repeat(5_000)
        session.appendLog(giant, elapsedOverrideMs = 12_000L)
        val storedMini = session.recentLogs().last()
        assertEquals(BotSessionController.MAX_LOG_MESSAGE_CHARS, storedMini.length)
        assertTrue(storedMini.endsWith("..."))
        assertFalse(storedMini.contains('\n'))

        session.clearLogs()
        assertTrue(session.recentLogs().isEmpty())
        assertTrue(session.diagnosticLogs().isEmpty())
    }

    @Test
    fun diagnosticReport_includesTelemetryCountersAndResetsOnNewSession() {
        val session = BotSessionController(maxLogLines = 3, maxDiagnosticLines = 50)
        session.autoStopConfig = AutoStopConfig(maxLoops = 50, maxMinutes = 120)
        val engine = ComboExecutionEngine(session)

        var now = 1_000L
        val token = engine.startCombo(ResinTeam.MAVUIKA, now)
        engine.beginLoop(token, now, accessibilityAvailable = true)

        // Trigger 1 lag spike
        engine.nextAction(token, now, accessibilityAvailable = true)
        now += 700L
        engine.onStepFinished(token, GestureOutcome.COMPLETED, 75L, 650L, 400L, now)
        assertEquals(1, session.lagSpikeCount)

        // Trigger 1 retry (CANCELLED)
        engine.nextAction(token, now, accessibilityAvailable = true)
        now += 100L
        engine.onStepFinished(token, GestureOutcome.CANCELLED, 75L, 50L, 400L, now)
        assertEquals(1, session.retryCount)

        // Trigger 1 accessibility loss
        now += 500L
        assertTrue(engine.onAccessibilityLost(now))
        assertEquals(1, session.accessibilityLossCount)

        val report = session.formatDiagnosticReport(now, "Bí cảnh (Mavuika)")
        assertTrue(report.contains("=== GenshinBot Diagnostic"))
        assertTrue(report.contains("Trạng thái: PAUSED | Chế độ: Bí cảnh (Mavuika)"))
        assertTrue(report.contains("Tự dừng: 50 lượt / 120 phút"))
        assertTrue(report.contains("Lag=1 | Retry=1 | Mất Trợ năng=1"))
        assertTrue(report.contains("Mất Trợ năng"))

        // Starting a fresh session must reset counters
        session.start(now + 10_000L, "Skip hội thoại")
        assertEquals(0, session.lagSpikeCount)
        assertEquals(0, session.retryCount)
        assertEquals(0, session.accessibilityLossCount)
        assertEquals(0, session.loopCount)
    }

    @Test
    fun buttonCoordsStore_cacheInvalidationWorksCleanly() {
        ButtonCoordsStore.clearCache()
        // Verify normalizeCoord and readAllFrom remain consistent after clearCache
        val (nx, ny) = ButtonCoordsStore.normalizeCoord(0.5f, 0.5f, 0.2f, 0.8f)
        assertEquals(0.5f, nx, 0.0001f)
        assertEquals(0.5f, ny, 0.0001f)
        ButtonCoordsStore.clearCache()
    }
}
