package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayGeometryTest {

    @Test
    fun panelSize_portraitIsLimitedByScreenWidth() {
        val (w, h) = OverlayGeometry.panelSize(1080, 2400, 3f)
        assertEquals(1015, w)
        assertEquals(1080, h)
    }

    @Test
    fun panelSize_landscapeKeepsFullWidthButShrinksHeightToFit() {
        val (w, h) = OverlayGeometry.panelSize(2400, 1080, 3f)
        assertEquals(1410, w)
        assertTrue("h=$h", h in 970..972)
        assertTrue(h < 1080)
    }

    @Test
    fun panelSize_neverExceedsScreenForAnyRealisticOrTinyScreen() {
        for (density in listOf(1f, 1.5f, 2f, 2.75f, 3f, 3.5f)) {
            for (sw in listOf(100, 300, 480, 720, 1080, 1440, 2400, 3000)) {
                for (sh in listOf(100, 200, 360, 720, 1080, 2400, 3000)) {
                    val (w, h) = OverlayGeometry.panelSize(sw, sh, density)
                    assertTrue("w=$w sw=$sw d=$density", w in 1..sw)
                    assertTrue("h=$h sh=$sh d=$density", h in 1..sh)
                }
            }
        }
    }

    @Test
    fun sidebarWidth_shrinksOnNarrowPanels() {
        assertEquals(192, OverlayGeometry.sidebarWidth(799, 2f))
        assertEquals(232, OverlayGeometry.sidebarWidth(800, 2f))
    }

    @Test
    fun isCompactHeight_detectsShortLandscapePanels() {
        assertTrue(OverlayGeometry.isCompactHeight(659, 2f))
        assertTrue(!OverlayGeometry.isCompactHeight(660, 2f))
    }

    @Test
    fun miniLogMaxLines_dropsToTwoOnShortPanels() {
        assertEquals(2, OverlayGeometry.miniLogMaxLines(659, 2f))
        assertEquals(3, OverlayGeometry.miniLogMaxLines(660, 2f))
    }

    @Test
    fun markerBarWidth_fitsPortraitAndIsCappedInLandscape() {
        assertEquals(1008, OverlayGeometry.markerBarWidth(1080, 3f))
        assertEquals(1560, OverlayGeometry.markerBarWidth(2400, 3f))
        assertEquals(1, OverlayGeometry.markerBarWidth(10, 3f))
    }

    @Test
    fun sampleSize_downsamplesByPowersOfTwoAndHandlesInvalidInput() {
        assertEquals(1, OverlayGeometry.sampleSize(1280, 720, 1280))
        assertEquals(2, OverlayGeometry.sampleSize(2560, 1440, 1280))
        assertEquals(2, OverlayGeometry.sampleSize(4000, 3000, 1280))
        assertEquals(32, OverlayGeometry.sampleSize(10_000, 100, 256))
        assertEquals(1, OverlayGeometry.sampleSize(0, 0, 256))
        assertEquals(1, OverlayGeometry.sampleSize(500, 500, 0))
    }

    @Test
    fun clampKeepsBubbleAndPanelInsideAfterRotation() {
        // Panel đang ở (900, 1500) trên màn dọc rồi xoay ngang 2400x1080 với panel 972 cao.
        val (px, py) = BotSessionController.clampOverlayPosition(900, 1500, 1410, 972, 2400, 1080)
        assertEquals(900, px)
        assertEquals(108, py)
        assertTrue(px + 1410 <= 2400 && py + 972 <= 1080)
    }
}
