package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ScreenAspectRatioClampingTest {

    private data class ScreenProfile(val label: String, val width: Int, val height: Int)

    private val landscapeProfiles = listOf(
        ScreenProfile("16:9 HD", 1280, 720),
        ScreenProfile("16:9 FHD", 1920, 1080),
        ScreenProfile("20:9 FHD+", 2400, 1080),
        ScreenProfile("20:9 QHD+", 3200, 1440),
        ScreenProfile("21:9 FHD+", 2520, 1080),
        ScreenProfile("21:9 4K Sony", 3840, 1644)
    )

    @Test
    fun allNineButtons_defaultAndBoundaryCoords_clampSafelyAcross16x9_20x9_21x9() {
        val extremeCoords = listOf(
            -1.0f to -1.0f,
            0.0f to 0.0f,
            ButtonCoordsStore.MIN_PCT to ButtonCoordsStore.MIN_PCT,
            ButtonCoordsStore.MAX_PCT to ButtonCoordsStore.MAX_PCT,
            1.0f to 1.0f,
            2.5f to 3.0f,
            Float.NaN to Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY to Float.NaN
        )

        for (screen in landscapeProfiles) {
            val maxX = (screen.width - 2).toFloat()
            val maxY = (screen.height - 2).toFloat()

            // 1. All 9 default buttons with worst-case +/-10px jitter stay strictly in bounds
            for (btn in BotButton.entries) {
                for (jx in listOf(-10, 0, 10)) {
                    for (jy in listOf(-10, 0, 10)) {
                        val (px, py) = ButtonCoordsStore.toScreenPixel(
                            btn.defaultX,
                            btn.defaultY,
                            screen.width,
                            screen.height,
                            jx,
                            jy
                        )
                        assertTrue("${screen.label} ${btn.name} X=$px out of [1,$maxX]", px in 1f..maxX)
                        assertTrue("${screen.label} ${btn.name} Y=$py out of [1,$maxY]", py in 1f..maxY)
                    }
                }

                // Round-trip pixel -> percent accuracy
                val (px, py) = ButtonCoordsStore.toScreenPixel(btn.defaultX, btn.defaultY, screen.width, screen.height)
                val (rx, ry) = ButtonCoordsStore.fromScreenPixel(px, py, screen.width, screen.height, btn.defaultX, btn.defaultY)
                assertEquals("${screen.label} ${btn.name} round-trip X", btn.defaultX, rx, 0.002f)
                assertEquals("${screen.label} ${btn.name} round-trip Y", btn.defaultY, ry, 0.002f)
            }

            // 2. Extreme / invalid percentages + huge +/-500px jitter ALWAYS clamp strictly in bounds
            for ((ex, ey) in extremeCoords) {
                for (jitter in listOf(-500, 0, 500)) {
                    val (px, py) = ButtonCoordsStore.toScreenPixel(
                        ex,
                        ey,
                        screen.width,
                        screen.height,
                        jitter,
                        jitter
                    )
                    assertTrue("${screen.label} extreme X=$px must be finite", px.isFinite())
                    assertTrue("${screen.label} extreme Y=$py must be finite", py.isFinite())
                    assertTrue("${screen.label} extreme X=$px out of [1,$maxX]", px in 1f..maxX)
                    assertTrue("${screen.label} extreme Y=$py out of [1,$maxY]", py in 1f..maxY)
                }
            }

            // 3. Joystick drag target stays strictly in bounds and strictly above joystick
            val (jx, jy) = BotButton.JOYSTICK.defaultX to BotButton.JOYSTICK.defaultY
            val (tx, ty) = ResinDomainConfig.computeJoystickDragTarget(jx, jy)
            val (startPxX, startPxY) = ButtonCoordsStore.toScreenPixel(jx, jy, screen.width, screen.height)
            val (endPxX, endPxY) = ButtonCoordsStore.toScreenPixel(tx, ty, screen.width, screen.height)
            assertEquals(startPxX, endPxX, 1f)
            assertTrue("${screen.label} joystick drag must move upward", endPxY < startPxY - 50f)
            assertTrue("${screen.label} joystick target Y in bounds", endPxY in 1f..maxY)
        }
    }

    @Test
    fun allNineDefaultButtons_doNotOverlapOn16x9_20x9_21x9() {
        for (screen in landscapeProfiles) {
            val centers = BotButton.entries.map { btn ->
                btn to ButtonCoordsStore.toScreenPixel(btn.defaultX, btn.defaultY, screen.width, screen.height)
            }
            for (i in centers.indices) {
                for (j in i + 1 until centers.size) {
                    val (b1, p1) = centers[i]
                    val (b2, p2) = centers[j]
                    val distSq = (p1.first - p2.first) * (p1.first - p2.first) +
                        (p1.second - p2.second) * (p1.second - p2.second)
                    assertTrue(
                        "${screen.label}: ${b1.name} and ${b2.name} too close (distSq=$distSq)",
                        distSq > 2500f // > 50px apart
                    )
                }
            }
        }
    }

    @Test
    fun fromScreenPixel_handlesZeroNegativeAndTinyScreenDimensionsSafely() {
        val fallback = ButtonCoordsStore.fromScreenPixel(500f, 500f, 0, 0, 0.73f, 0.52f)
        assertEquals(0.73f, fallback.first, 0.0001f)
        assertEquals(0.52f, fallback.second, 0.0001f)

        val negScreen = ButtonCoordsStore.fromScreenPixel(100f, 100f, -1920, -1080, 0.65f, 0.855f)
        assertEquals(0.65f, negScreen.first, 0.0001f)
        assertEquals(0.855f, negScreen.second, 0.0001f)

        val nanInput = ButtonCoordsStore.fromScreenPixel(Float.NaN, Float.POSITIVE_INFINITY, 2400, 1080, 0.80f, 0.77f)
        assertEquals(0.80f, nanInput.first, 0.0001f)
        assertEquals(0.77f, nanInput.second, 0.0001f)

        // Tiny degenerate screen (1x1) in toScreenPixel never crashes
        val tiny = ButtonCoordsStore.toScreenPixel(0.5f, 0.5f, 1, 1)
        assertEquals(1f, tiny.first, 0.0001f)
        assertEquals(1f, tiny.second, 0.0001f)
    }

    @Test
    fun overlayAndCaptureDimensions_clampAndPreserveAspectRatioAcross16x9_20x9_21x9() {
        for (screen in landscapeProfiles) {
            // Bubble (168x168px) and Panel (1200x900px) dragged way off-screen clamp cleanly
            val (bx, by) = BotSessionController.clampOverlayPosition(
                9999, 9999, 168, 168, screen.width, screen.height
            )
            assertEquals(screen.width - 168, bx)
            assertEquals(screen.height - 168, by)

            val (negX, negY) = BotSessionController.clampOverlayPosition(
                -500, -500, 168, 168, screen.width, screen.height
            )
            assertEquals(0, negX)
            assertEquals(0, negY)

            // Capture downscaling caps long edge at 1280, stays even, preserves aspect ratio
            val (cw, ch) = ScreenCaptureService.computeCaptureDimensions(screen.width, screen.height)
            assertTrue("${screen.label} capture width <= 1280", cw <= ScreenCaptureService.MAX_CAPTURE_LONG_EDGE)
            assertTrue("${screen.label} capture height <= 1280", ch <= ScreenCaptureService.MAX_CAPTURE_LONG_EDGE)
            assertEquals("${screen.label} capture width must be even", 0, cw % 2)
            assertEquals("${screen.label} capture height must be even", 0, ch % 2)

            val origAspect = screen.width.toFloat() / screen.height.toFloat()
            val scaledAspect = cw.toFloat() / ch.toFloat()
            assertTrue(
                "${screen.label} aspect drift too large: orig=$origAspect scaled=$scaledAspect",
                abs(origAspect - scaledAspect) < 0.02f
            )
        }

        // Invalid dimensions return 0x0 safely
        assertEquals(0 to 0, ScreenCaptureService.computeCaptureDimensions(0, 1080))
        assertEquals(0 to 0, ScreenCaptureService.computeCaptureDimensions(-10, -20))
    }
}
