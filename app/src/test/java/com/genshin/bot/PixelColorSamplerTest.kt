package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PixelColorSamplerTest {

    @Test
    fun rgbToHsv_convertsPrimaryAndNeutralColorsAccurately() {
        val red = PixelColorSampler.rgbToHsv(255, 0, 0)
        assertEquals(0f, red[0], 0.5f)
        assertEquals(1f, red[1], 0.01f)
        assertEquals(1f, red[2], 0.01f)

        val gray = PixelColorSampler.rgbToHsv(128, 128, 128)
        assertEquals(0f, gray[1], 0.01f)
        assertEquals(128f / 255f, gray[2], 0.01f)
    }

    @Test
    fun evaluateBurstHsv_detectsElementalReadyStates() {
        // Pyro ready (orange-red)
        val pyroCenter = PixelColorSampler.rgbToHsv(235, 95, 45)
        val pyroRing = List(8) { PixelColorSampler.rgbToHsv(245, 130, 50) }
        assertTrue(PixelColorSampler.evaluateBurstHsv(pyroCenter, pyroRing).ready)

        // Electro ready (purple)
        val electroCenter = PixelColorSampler.rgbToHsv(175, 95, 240)
        val electroRing = List(8) { PixelColorSampler.rgbToHsv(190, 120, 250) }
        assertTrue(PixelColorSampler.evaluateBurstHsv(electroCenter, electroRing).ready)

        // Cryo glow ready (pale ice-cyan with bright rim)
        val cryoCenter = PixelColorSampler.rgbToHsv(170, 225, 240)
        val cryoRing = List(8) { PixelColorSampler.rgbToHsv(185, 235, 245) }
        assertTrue(PixelColorSampler.evaluateBurstHsv(cryoCenter, cryoRing).ready)
    }

    @Test
    fun evaluateBurstHsv_rejectsUnchargedAndBrightNeutralSky() {
        // Dark uncharged Q icon
        val darkCenter = PixelColorSampler.rgbToHsv(85, 88, 92)
        val darkRing = List(8) { PixelColorSampler.rgbToHsv(75, 78, 82) }
        assertFalse(PixelColorSampler.evaluateBurstHsv(darkCenter, darkRing).ready)

        // Bright white/gray sky behind translucent uncharged Q (low saturation)
        val skyCenter = PixelColorSampler.rgbToHsv(225, 228, 232)
        val skyRing = List(8) { PixelColorSampler.rgbToHsv(215, 220, 225) }
        assertFalse(PixelColorSampler.evaluateBurstHsv(skyCenter, skyRing).ready)
    }
}
