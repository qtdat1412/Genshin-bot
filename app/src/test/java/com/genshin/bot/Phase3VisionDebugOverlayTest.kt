package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase3VisionDebugOverlayTest {

    @Test
    fun roiToPixelRect_mapsStandardLandscapeRoisAccurately() {
        val w = 2400
        val h = 1080

        val topPx = VisionRoiGeometry.roiToPixelRect(DomainVisionRois.TOP_BANNER, w, h)
        assertEquals(384, topPx.left)    // 0.16 * 2400
        assertEquals(86, topPx.top)      // round(0.08 * 1080)
        assertEquals(2016, topPx.right)  // 0.84 * 2400
        assertEquals(432, topPx.bottom)  // 0.40 * 1080
        assertTrue(topPx.width > 0 && topPx.height > 0)

        val miniPx = VisionRoiGeometry.roiToPixelRect(DomainVisionRois.MINIMAP, w, h)
        assertEquals(72, miniPx.left)    // 0.03 * 2400
        assertEquals(32, miniPx.top)     // round(0.03 * 1080)
        assertEquals(384, miniPx.right)  // 0.16 * 2400
        assertEquals(259, miniPx.bottom) // round(0.24 * 1080)

        val popupPx = VisionRoiGeometry.roiToPixelRect(DomainVisionRois.RESIN_POPUP, w, h)
        assertEquals(480, popupPx.left)
        assertEquals(238, popupPx.top)
        assertEquals(1920, popupPx.right)
        assertEquals(842, popupPx.bottom)
    }

    @Test
    fun roiToPixelRect_clampsOutOfBoundsAndDynamicEdgeRois() {
        val w = 1920
        val h = 1080

        val nearCorner = DomainVisionRois.interactRoi(0.99f, 0.99f)
        val px = VisionRoiGeometry.roiToPixelRect(nearCorner, w, h)
        assertTrue(px.left in 0 until w)
        assertTrue(px.top in 0 until h)
        assertTrue(px.right in (px.left + 1)..w)
        assertTrue(px.bottom in (px.top + 1)..h)

        val invalidRoi = VisionRoi(Float.NaN, -0.5f, 2.0f, Float.POSITIVE_INFINITY)
        val clampedPx = VisionRoiGeometry.roiToPixelRect(invalidRoi, w, h)
        assertEquals(0, clampedPx.left)
        assertEquals(0, clampedPx.top)
        assertEquals(w, clampedPx.right)
        assertEquals(h, clampedPx.bottom)

        val zeroScreen = VisionRoiGeometry.roiToPixelRect(DomainVisionRois.TOP_BANNER, 0, 1080)
        assertEquals(RoiPixelRect(0, 0, 0, 0), zeroScreen)
    }

    @Test
    fun formatLabels_clipsLongOcrAndFormatsHeadingDegrees() {
        assertEquals("TOP_BANNER: --", VisionRoiGeometry.formatCompactLabel("TOP_BANNER", "   "))
        assertEquals(
            "INTERACT: Nhận báu vật Cổ Thụ",
            VisionRoiGeometry.formatCompactLabel("INTERACT", "Nhận  báu  vật\nCổ Thụ")
        )
        val longClipped = VisionRoiGeometry.formatCompactLabel(
            "RESIN_POPUP",
            "Sử dụng Nhựa Cô Đặc để nhận gấp đôi phần thưởng bí cảnh",
            maxTextChars = 20
        )
        assertTrue(longClipped.endsWith("..."))
        assertEquals("MINIMAP: +14.5°", VisionRoiGeometry.formatHeadingLabel(14.5f))
        assertEquals("MINIMAP: -8.0°", VisionRoiGeometry.formatHeadingLabel(-8.0f))
        assertEquals("MINIMAP: --°", VisionRoiGeometry.formatHeadingLabel(null))
    }
}
