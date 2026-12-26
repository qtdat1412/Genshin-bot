package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class HumanizedInputTest {

    @Test
    fun computeTapPoint_deterministicWithSeedAndWithinSafeOffsetAndBounds() {
        val cfg = HumanizedInputConfig(enabled = true, minOffsetPx = 6, maxOffsetPx = 12)
        val p1 = HumanizedInputEngine.computeTapPoint(0.5f, 0.5f, 2400, 1080, cfg, random = Random(12345))
        val p2 = HumanizedInputEngine.computeTapPoint(0.5f, 0.5f, 2400, 1080, cfg, random = Random(12345))
        assertEquals(p1.first, p2.first, 0.0001f)
        assertEquals(p1.second, p2.second, 0.0001f)

        val rng = Random(42)
        var negX = 0
        var posX = 0
        var negY = 0
        var posY = 0

        repeat(200) {
            val (px, py) = HumanizedInputEngine.computeTapPoint(0.5f, 0.5f, 2400, 1080, cfg, random = rng)
            val dx = px - 1200f
            val dy = py - 540f
            assertTrue("abs(dx)=$dx must be in 6..12", abs(dx) in 6f..12f)
            assertTrue("abs(dy)=$dy must be in 6..12", abs(dy) in 6f..12f)
            if (dx < 0) negX++ else posX++
            if (dy < 0) negY++ else posY++
        }
        assertTrue("Offsets should distribute across both sides on X", negX > 40 && posX > 40)
        assertTrue("Offsets should distribute across both sides on Y", negY > 40 && posY > 40)
    }

    @Test
    fun computeTapPoint_clampsAtScreenEdgesAcrossAspectRatios() {
        val cfg = HumanizedInputConfig(enabled = true, minOffsetPx = 6, maxOffsetPx = 12)
        val screens = listOf(1920 to 1080, 2400 to 1080, 2520 to 1080)
        val corners = listOf(0f to 0f, 0.01f to 0.01f, 0.99f to 0.99f, 1f to 1f)
        val rng = Random(99)

        for ((w, h) in screens) {
            val maxX = (w - 2).toFloat()
            val maxY = (h - 2).toFloat()
            for ((cx, cy) in corners) {
                repeat(20) {
                    val (px, py) = HumanizedInputEngine.computeTapPoint(cx, cy, w, h, cfg, random = rng)
                    assertTrue("X=$px out of [1,$maxX]", px in 1f..maxX)
                    assertTrue("Y=$py out of [1,$maxY]", py in 1f..maxY)
                }
            }
        }
    }

    @Test
    fun disabledHumanizedMode_producesExactCenterDurationAndStraightPath() {
        val off = HumanizedInputConfig(enabled = false)
        val (px, py) = HumanizedInputEngine.computeTapPoint(0.5f, 0.5f, 2000, 1000, off, random = Random(1))
        assertEquals(1000f, px, 0.0001f)
        assertEquals(500f, py, 0.0001f)

        assertEquals(1000L, HumanizedInputEngine.jitterDurationMs(1000L, config = off, random = Random(1)))

        val path = HumanizedInputEngine.buildJoystickPathPoints(
            0.165f, 0.755f, 0.165f, 0.535f, 2400, 1080, config = off, random = Random(1)
        )
        assertEquals(2, path.size)
        assertEquals(path[0].first, path[1].first, 0.0001f)
    }

    @Test
    fun jitterDurationMs_staysWithin5To12PercentAndRespectsBounds() {
        val cfg = HumanizedInputConfig(enabled = true, minTimingJitterPct = 0.05f, maxTimingJitterPct = 0.12f)
        val rng = Random(777)
        var shorter = 0
        var longer = 0

        repeat(200) {
            val v = HumanizedInputEngine.jitterDurationMs(1000L, minMs = 80L, maxMs = 60_000L, config = cfg, random = rng)
            assertTrue("Expected 880..1120, got $v", v in 880L..1120L)
            assertTrue("Absolute deviation should be >= 5% (50ms), got $v", abs(v - 1000L) >= 50L)
            if (v < 1000L) shorter++ else longer++
        }
        assertTrue("Both shorter and longer durations should occur", shorter > 40 && longer > 40)

        // Respects minMs floor
        val floored = HumanizedInputEngine.jitterDurationMs(50L, minMs = 80L, config = cfg, random = Random(5))
        assertTrue("Must never fall below minMs", floored >= 80L)
    }

    @Test
    fun buildJoystickPathPoints_generatesSmoothCurvedMultiPointPathInBounds() {
        val cfg = HumanizedInputConfig(enabled = true, joystickSegments = 6)
        val points = HumanizedInputEngine.buildJoystickPathPoints(
            startXPct = BotButton.JOYSTICK.defaultX,
            startYPct = BotButton.JOYSTICK.defaultY,
            endXPct = BotButton.JOYSTICK.defaultX,
            endYPct = BotButton.JOYSTICK.defaultY - ResinDomainConfig.JOYSTICK_DRAG_UP_PCT,
            screenWidth = 2400,
            screenHeight = 1080,
            config = cfg,
            random = Random(2026)
        )

        assertEquals(7, points.size)
        for ((px, py) in points) {
            assertTrue("X=$px in bounds", px in 1f..2398f)
            assertTrue("Y=$py in bounds", py in 1f..1078f)
        }
        // Midpoint should smoothly bow off the strict straight line connecting start and end
        val midStraightX = (points.first().first + points.last().first) / 2f
        val midActualX = points[3].first
        assertTrue(
            "Curved joystick midpoint should deviate organically from rigid line: actual=$midActualX vs line=$midStraightX",
            abs(midActualX - midStraightX) >= 1.5f
        )
        // Overall upward movement preserved
        assertTrue("Drag must move upward", points.last().second < points.first().second - 150f)
    }
}
