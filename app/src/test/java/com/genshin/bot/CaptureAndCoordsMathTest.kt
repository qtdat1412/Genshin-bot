package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureAndCoordsMathTest {

    @Test
    fun captureDimensions_halfScaleKeepsAspectAndIsEven() {
        assertEquals(540 to 960, ScreenCaptureService.computeCaptureDimensions(1080, 1920))
        assertEquals(960 to 540, ScreenCaptureService.computeCaptureDimensions(1920, 1080))
        assertEquals(432 to 960, ScreenCaptureService.computeCaptureDimensions(1080, 2400))
        assertEquals(960 to 432, ScreenCaptureService.computeCaptureDimensions(2400, 1080))
    }

    @Test
    fun captureDimensions_bigScreensAreCappedAndStayEven() {
        for ((w, h) in listOf(3840 to 2160, 2160 to 3840, 5000 to 5000)) {
            val (cw, ch) = ScreenCaptureService.computeCaptureDimensions(w, h)
            assertTrue("$cw x $ch", maxOf(cw, ch) <= ScreenCaptureService.MAX_CAPTURE_LONG_EDGE)
            assertTrue(cw >= 2 && ch >= 2)
            assertEquals(0, cw % 2)
            assertEquals(0, ch % 2)
        }
    }

    @Test
    fun captureDimensions_invalidOrTinyScreensNeverProduceZeroSizedReader() {
        assertEquals(0 to 0, ScreenCaptureService.computeCaptureDimensions(0, 0))
        assertEquals(0 to 0, ScreenCaptureService.computeCaptureDimensions(1, 1000))
        assertEquals(0 to 0, ScreenCaptureService.computeCaptureDimensions(-5, 100))
        assertEquals(2 to 2, ScreenCaptureService.computeCaptureDimensions(3, 3))
    }

    @Test
    fun toScreenPixel_mapsCenterAndClampsEveryEdge() {
        assertEquals(540f to 1200f, ButtonCoordsStore.toScreenPixel(0.5f, 0.5f, 1080, 2400))

        val (maxX, maxY) = ButtonCoordsStore.toScreenPixel(2f, 9f, 1080, 2400)
        assertEquals(1078f, maxX, 0f)
        assertEquals(2398f, maxY, 0f)

        val (minX, minY) = ButtonCoordsStore.toScreenPixel(-1f, 0f, 1080, 2400, jitterX = -50, jitterY = -50)
        assertEquals(1f, minX, 0f)
        assertEquals(1f, minY, 0f)
    }

    @Test
    fun toScreenPixel_nanUsesFallbackAndZeroScreenDoesNotCrash() {
        val (x, y) = ButtonCoordsStore.toScreenPixel(Float.NaN, Float.NaN, 1000, 2000, fallbackX = 0.25f, fallbackY = 0.75f)
        assertEquals(250f, x, 0f)
        assertEquals(1500f, y, 0f)

        val (zx, zy) = ButtonCoordsStore.toScreenPixel(0.5f, 0.5f, 0, 0)
        assertEquals(1f, zx, 0f)
        assertEquals(1f, zy, 0f)
    }

    @Test
    fun fromScreenPixel_roundTripsAndClamps() {
        val (px, py) = ButtonCoordsStore.toScreenPixel(0.3f, 0.6f, 2400, 1080)
        val (x, y) = ButtonCoordsStore.fromScreenPixel(px, py, 2400, 1080)
        assertEquals(0.3f, x, 0.001f)
        assertEquals(0.6f, y, 0.001f)

        val (cx, cy) = ButtonCoordsStore.fromScreenPixel(-10f, 5000f, 1000, 1000)
        assertEquals(ButtonCoordsStore.MIN_PCT, cx, 0f)
        assertEquals(ButtonCoordsStore.MAX_PCT, cy, 0f)

        val (fx, fy) = ButtonCoordsStore.fromScreenPixel(100f, 100f, 0, 0, fallbackX = 0.2f, fallbackY = 0.9f)
        assertEquals(0.2f, fx, 0f)
        assertEquals(0.9f, fy, 0f)
    }
}
