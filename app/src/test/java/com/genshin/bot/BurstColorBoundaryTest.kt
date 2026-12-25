package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BurstColorBoundaryTest {

    @Test
    fun evaluateBurstHsv_detectsAllSevenElementsAtNormalAndDimScreenBrightness() {
        val elementalNormalRgb = listOf(
            "Pyro" to Triple(240, 96, 40),
            "Hydro" to Triple(45, 165, 245),
            "Electro" to Triple(178, 92, 245),
            "Cryo" to Triple(150, 228, 245),
            "Anemo" to Triple(85, 225, 190),
            "Geo" to Triple(235, 185, 65),
            "Dendro" to Triple(135, 215, 65)
        )

        for ((element, rgb) in elementalNormalRgb) {
            val (r, g, b) = rgb
            val center = PixelColorSampler.rgbToHsv(r, g, b)
            val ring = List(8) { PixelColorSampler.rgbToHsv(r, g, b) }
            val normalRes = PixelColorSampler.evaluateBurstHsv(center, ring)
            assertTrue("$element normal brightness should be ready", normalRes.ready)

            // Dim phone brightness (~55% luminance) -> still colored & above minColoredVal (0.46)
            val dimCenter = PixelColorSampler.rgbToHsv((r * 0.58f).toInt(), (g * 0.58f).toInt(), (b * 0.58f).toInt())
            val dimRing = List(8) {
                PixelColorSampler.rgbToHsv((r * 0.58f).toInt(), (g * 0.58f).toInt(), (b * 0.58f).toInt())
            }
            val dimRes = PixelColorSampler.evaluateBurstHsv(dimCenter, dimRing)
            assertTrue("$element dim screen should still be ready (S=${dimRes.avgRingSat}, V=${dimRes.avgRingVal})", dimRes.ready)
        }
    }

    @Test
    fun evaluateBurstHsv_detectsBrightCoreBloomAndPartialElementalRimGlow() {
        // HDR / washed-out white core with pale elemental cyan rim (Cryo/Anemo bloom)
        val bloomCenter = floatArrayOf(195f, 0.10f, 0.92f)
        val bloomRing = List(8) { floatArrayOf(195f, 0.16f, 0.80f) }
        val bloomRes = PixelColorSampler.evaluateBurstHsv(bloomCenter, bloomRing)
        assertTrue("HDR bright core + pale colored rim should be ready", bloomRes.ready)
        assertEquals("Lõi sáng mạnh", bloomRes.reason)

        // Dark icon silhouette in center, but >= 2 ring samples carry bright Pyro rim glow
        val darkCenter = floatArrayOf(0f, 0.08f, 0.35f)
        val partialRing = listOf(
            floatArrayOf(22f, 0.60f, 0.78f),
            floatArrayOf(24f, 0.55f, 0.74f),
            floatArrayOf(20f, 0.45f, 0.65f),
            floatArrayOf(0f, 0.08f, 0.40f),
            floatArrayOf(0f, 0.06f, 0.38f),
            floatArrayOf(0f, 0.07f, 0.42f),
            floatArrayOf(0f, 0.08f, 0.36f),
            floatArrayOf(0f, 0.09f, 0.39f)
        )
        val partialRes = PixelColorSampler.evaluateBurstHsv(darkCenter, partialRing)
        assertTrue("Partial multi-pixel elemental rim should be ready", partialRes.ready)
    }

    @Test
    fun evaluateBurstHsv_rejectsIsolatedSinglePixelVfxSparkOnUnchargedQ() {
        // Translucent uncharged Q over moderately lit domain stone floor (S=0.08, V=0.50),
        // with ONE stray fire/electro particle hitting 1 of 8 ring points.
        val floorCenter = floatArrayOf(35f, 0.08f, 0.50f)
        val ringWithOneSpark = listOf(
            floatArrayOf(18f, 0.92f, 0.95f), // isolated VFX spark outlier
            floatArrayOf(35f, 0.08f, 0.50f),
            floatArrayOf(35f, 0.09f, 0.51f),
            floatArrayOf(35f, 0.07f, 0.49f),
            floatArrayOf(35f, 0.08f, 0.50f),
            floatArrayOf(35f, 0.06f, 0.48f),
            floatArrayOf(35f, 0.08f, 0.50f),
            floatArrayOf(35f, 0.09f, 0.50f)
        )
        val res = PixelColorSampler.evaluateBurstHsv(floorCenter, ringWithOneSpark)
        assertFalse("Single stray VFX spark on 1/8 ring points must NOT trigger ready", res.ready)
    }

    @Test
    fun evaluateBurstHsv_rejectsFlashbangNeutralWhiteAndVeryDarkCooldown() {
        // Pure white / overcast sky / flashbang (V=0.98, S=0.03)
        val flashCenter = floatArrayOf(0f, 0.03f, 0.98f)
        val flashRing = List(8) { floatArrayOf(0f, 0.04f, 0.96f) }
        assertFalse(PixelColorSampler.evaluateBurstHsv(flashCenter, flashRing).ready)

        // Very dark uncharged icon even with warm ambient color (S=0.45, V=0.38 < 0.46)
        val darkWarmCenter = floatArrayOf(25f, 0.45f, 0.38f)
        val darkWarmRing = List(8) { floatArrayOf(25f, 0.42f, 0.36f) }
        assertFalse(PixelColorSampler.evaluateBurstHsv(darkWarmCenter, darkWarmRing).ready)
    }

    @Test
    fun evaluateBurstHsv_exactThresholdBoundaries() {
        val t = BurstThresholds.DEFAULT

        // Just below minColoredSat & minColoredVal -> false
        val belowColored = PixelColorSampler.evaluateBurstHsv(
            floatArrayOf(120f, t.minColoredSat - 0.01f, t.minColoredVal),
            List(8) { floatArrayOf(120f, t.minColoredSat - 0.01f, t.minColoredVal) }
        )
        assertFalse(belowColored.ready)

        // Exact minColoredSat & minColoredVal -> true ("Màu nguyên tố")
        val atColored = PixelColorSampler.evaluateBurstHsv(
            floatArrayOf(120f, t.minColoredSat, t.minColoredVal),
            List(8) { floatArrayOf(120f, t.minColoredSat, t.minColoredVal) }
        )
        assertTrue(atColored.ready)
        assertEquals("Màu nguyên tố", atColored.reason)

        // Exact elemental glow threshold -> true ("Viền phát sáng")
        val atGlow = PixelColorSampler.evaluateBurstHsv(
            floatArrayOf(200f, t.minGlowSat, t.minGlowVal),
            List(8) { floatArrayOf(200f, t.minGlowSat, t.minGlowRingVal) }
        )
        assertTrue(atGlow.ready)
        assertEquals("Viền phát sáng", atGlow.reason)

        // Exact bright core glow threshold -> true ("Lõi sáng mạnh")
        val atBrightCore = PixelColorSampler.evaluateBurstHsv(
            floatArrayOf(180f, t.minBrightMinSat, t.minBrightCoreVal),
            List(8) { floatArrayOf(180f, t.minBrightMinSat, t.minBrightRingVal) }
        )
        assertTrue(atBrightCore.ready)
        assertEquals("Lõi sáng mạnh", atBrightCore.reason)
    }

    @Test
    fun evaluateBurstHsv_handlesMalformedEmptyAndNonFiniteInputsSafely() {
        // Empty center & empty ring
        val emptyRes = PixelColorSampler.evaluateBurstHsv(floatArrayOf(), emptyList())
        assertFalse(emptyRes.ready)
        assertEquals(0f, emptyRes.centerSat, 0.0001f)
        assertEquals(0f, emptyRes.avgRingVal, 0.0001f)

        // NaN & Infinity inputs must never propagate NaN or falsely return ready
        val nanCenter = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
        val nanRing = List(8) { floatArrayOf(Float.NaN, Float.NaN, Float.POSITIVE_INFINITY) }
        val nanRes = PixelColorSampler.evaluateBurstHsv(nanCenter, nanRing)
        assertFalse(nanRes.ready)
        assertTrue(nanRes.centerHue.isFinite())
        assertTrue(nanRes.centerSat.isFinite())
        assertTrue(nanRes.centerVal.isFinite())
        assertTrue(nanRes.avgRingSat.isFinite())
        assertTrue(nanRes.avgRingVal.isFinite())
    }

    @Test
    fun rgbToHsv_coversAllSixHueSectorsAndClampsOutOfRangeChannels() {
        assertEquals(0f, PixelColorSampler.rgbToHsv(255, 0, 0)[0], 0.5f)
        assertEquals(60f, PixelColorSampler.rgbToHsv(255, 255, 0)[0], 0.5f)
        assertEquals(120f, PixelColorSampler.rgbToHsv(0, 255, 0)[0], 0.5f)
        assertEquals(180f, PixelColorSampler.rgbToHsv(0, 255, 255)[0], 0.5f)
        assertEquals(240f, PixelColorSampler.rgbToHsv(0, 0, 255)[0], 0.5f)
        assertEquals(300f, PixelColorSampler.rgbToHsv(255, 0, 255)[0], 0.5f)

        // Out-of-range RGB values clamp safely to 0..255
        val clamped = PixelColorSampler.rgbToHsv(500, -100, 0)
        assertEquals(0f, clamped[0], 0.5f)
        assertEquals(1f, clamped[1], 0.01f)
        assertEquals(1f, clamped[2], 0.01f)
    }
}
