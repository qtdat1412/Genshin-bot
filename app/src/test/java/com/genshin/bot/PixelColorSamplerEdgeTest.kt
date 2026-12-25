package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PixelColorSamplerEdgeTest {

    private fun hsv(h: Float, s: Float, v: Float) = floatArrayOf(h, s, v)
    private fun ring(s: Float, v: Float, n: Int = 8) = List(n) { hsv(0f, s, v) }

    private fun eval(centerS: Float, centerV: Float, ringS: Float, ringV: Float) =
        PixelColorSampler.evaluateBurstHsv(hsv(0f, centerS, centerV), ring(ringS, ringV))

    // ---------- Ngưỡng "màu nguyên tố" ----------

    @Test
    fun coloredThreshold_exactBoundaryIsReady() {
        val r = PixelColorSampler.evaluateBurstHsv(hsv(0f, 0.30f, 0.46f), emptyList())
        assertTrue(r.ready)
        assertEquals("Màu nguyên tố", r.reason)
    }

    @Test
    fun coloredThreshold_justBelowSaturationIsNotReady() {
        assertFalse(PixelColorSampler.evaluateBurstHsv(hsv(0f, 0.299f, 0.46f), emptyList()).ready)
    }

    @Test
    fun coloredThreshold_justBelowValueIsNotReady() {
        // Rất bão hoà nhưng tối (nền tối có màu): không phải Q đầy.
        assertFalse(PixelColorSampler.evaluateBurstHsv(hsv(0f, 0.95f, 0.459f), emptyList()).ready)
        assertFalse(eval(0.9f, 0.30f, 0.9f, 0.30f).ready)
    }

    // ---------- Viền phát sáng ----------

    @Test
    fun glowThreshold_exactBoundaryIsReady() {
        val r = eval(0.20f, 0.68f, 0.20f, 0.60f)
        assertTrue(r.ready)
        assertEquals("Viền phát sáng", r.reason)
    }

    @Test
    fun glowThreshold_brightCenterAloneIsEnoughWhenRingDark() {
        assertTrue(eval(0.25f, 0.70f, 0.25f, 0.30f).ready)
    }

    @Test
    fun glowThreshold_justBelowValueIsNotReady() {
        assertFalse(eval(0.25f, 0.679f, 0.25f, 0.57f).ready)
    }

    // ---------- Nền sáng / tối ----------

    @Test
    fun brightNeutralBackground_isNeverReady() {
        for (v in listOf(0.70f, 0.85f, 0.95f, 1.0f)) {
            assertFalse("V=$v", eval(0.0f, v, 0.0f, v).ready)
            assertFalse("V=$v", eval(0.05f, v, 0.08f, v).ready)
        }
        val white = PixelColorSampler.rgbToHsv(255, 255, 255)
        assertFalse(PixelColorSampler.evaluateBurstHsv(white, List(8) { white }).ready)
    }

    @Test
    fun brightCoreGlow_boundaryAroundMinimumSaturation() {
        val on = eval(0.14f, 0.95f, 0.14f, 0.95f)
        assertTrue(on.ready)
        assertEquals("Lõi sáng mạnh", on.reason)
        assertFalse(eval(0.139f, 0.95f, 0.139f, 0.95f).ready)
    }

    @Test
    fun darkBackgrounds_areNeverReady() {
        val black = PixelColorSampler.rgbToHsv(0, 0, 0)
        assertFalse(PixelColorSampler.evaluateBurstHsv(black, List(8) { black }).ready)
        assertFalse(eval(0.0f, 0.10f, 0.0f, 0.10f).ready)
        assertFalse(eval(0.60f, 0.20f, 0.60f, 0.20f).ready)
    }

    @Test
    fun chargedBorderWithDarkCenter_isReady() {
        // Tâm icon tối nhưng viền sáng nguyên tố -> vẫn đầy.
        assertTrue(eval(0.10f, 0.30f, 0.55f, 0.80f).ready)
    }

    @Test
    fun singleNoisyRingPixelOnDarkBackground_doesNotTrigger() {
        val ringHsvs = List(7) { hsv(0f, 0.0f, 0.30f) } + listOf(hsv(30f, 0.5f, 0.9f))
        val r = PixelColorSampler.evaluateBurstHsv(hsv(0f, 0.0f, 0.30f), ringHsvs)
        assertFalse(r.ready)
        assertEquals(0.5f, r.maxRingSat, 0f)
        assertEquals(0.9f, r.maxRingVal, 0f)
    }

    @Test
    fun oneOrTwoSkillSparksOnBrightOrMediumBackground_doNotFalseTrigger() {
        // 1 tia lửa Hỏa lướt qua viền trên nền xám sáng (V=0.55)
        val mediumBg1Spark = List(7) { hsv(0f, 0.05f, 0.55f) } + listOf(hsv(25f, 0.92f, 0.96f))
        assertFalse(PixelColorSampler.evaluateBurstHsv(hsv(0f, 0.05f, 0.55f), mediumBg1Spark).ready)

        // 2 tia lửa Lôi trên nền xám trung bình (V=0.55)
        val mediumBg2Sparks = List(6) { hsv(0f, 0.05f, 0.55f) } + List(2) { hsv(275f, 0.88f, 0.95f) }
        assertFalse(PixelColorSampler.evaluateBurstHsv(hsv(0f, 0.05f, 0.55f), mediumBg2Sparks).ready)

        // 1 tia lửa trên bầu trời trắng sáng (V=0.95)
        val skyBg1Spark = List(7) { hsv(0f, 0.02f, 0.95f) } + listOf(hsv(35f, 0.85f, 0.98f))
        assertFalse(PixelColorSampler.evaluateBurstHsv(hsv(0f, 0.02f, 0.95f), skyBg1Spark).ready)
    }

    @Test
    fun darkSaturatedRingWithBrightNeutralCenter_isNotReady() {
        // Viền tối có màu (V=0.20) + tâm xám sáng (S=0.05, V=0.75) không được ghép chéo thành Q đầy.
        assertFalse(eval(0.05f, 0.75f, 0.60f, 0.20f).ready)
    }

    @Test
    fun partiallyOccludedRealBurst_withFourVibrantRingSamples_isReady() {
        val mixedRing = List(4) { hsv(200f, 0.55f, 0.85f) } + List(4) { hsv(0f, 0.08f, 0.35f) }
        assertTrue(PixelColorSampler.evaluateBurstHsv(hsv(0f, 0.10f, 0.40f), mixedRing).ready)
    }

    @Test
    fun singleNanRingSample_doesNotPoisonValidBurst() {
        val ringWithNan = List(7) { hsv(20f, 0.80f, 0.90f) } + listOf(hsv(Float.NaN, Float.NaN, Float.NaN))
        assertTrue(PixelColorSampler.evaluateBurstHsv(hsv(20f, 0.75f, 0.88f), ringWithNan).ready)
    }

    @Test
    fun allSevenElementsReadyColors_areDetected() {
        val elementRgbs = listOf(
            Triple(235, 95, 45),   // Pyro
            Triple(55, 165, 245),  // Hydro
            Triple(175, 95, 240),  // Electro
            Triple(165, 225, 242), // Cryo
            Triple(135, 215, 65),  // Dendro
            Triple(85, 220, 185),  // Anemo
            Triple(240, 195, 75)   // Geo
        )
        for ((r, g, b) in elementRgbs) {
            val c = PixelColorSampler.rgbToHsv(r, g, b)
            assertTrue("RGB($r,$g,$b) phải nhận là Q đầy", PixelColorSampler.evaluateBurstHsv(c, List(8) { c }).ready)
        }
    }

    // ---------- Dữ liệu méo ----------

    @Test
    fun emptyRing_fallsBackToCenterValues() {
        val r = PixelColorSampler.evaluateBurstHsv(hsv(120f, 0.1f, 0.2f), emptyList())
        assertFalse(r.ready)
        assertEquals(0.1f, r.avgRingSat, 0f)
        assertEquals(0.2f, r.avgRingVal, 0f)
        assertEquals(0.1f, r.maxRingSat, 0f)
    }

    @Test
    fun shortHsvArrays_doNotCrash() {
        val r = PixelColorSampler.evaluateBurstHsv(floatArrayOf(), listOf(floatArrayOf(), floatArrayOf(1f)))
        assertFalse(r.ready)
        assertEquals(0f, r.centerSat, 0f)
    }

    @Test
    fun nanValuesNeverReportReady() {
        val nan = Float.NaN
        assertFalse(eval(nan, nan, nan, nan).ready)
    }

    // ---------- rgbToHsv ----------

    @Test
    fun rgbToHsv_clampsOutOfRangeChannels() {
        val c = PixelColorSampler.rgbToHsv(300, -5, 0)
        assertEquals(0f, c[0], 0.01f)
        assertEquals(1f, c[1], 0.001f)
        assertEquals(1f, c[2], 0.001f)
    }

    @Test
    fun rgbToHsv_hueAlwaysInsideZeroTo360() {
        val samples = listOf(
            Triple(255, 0, 1), Triple(255, 0, 128), Triple(0, 255, 0), Triple(0, 0, 255),
            Triple(1, 0, 255), Triple(255, 255, 0), Triple(0, 255, 255), Triple(255, 0, 255),
            Triple(10, 10, 11), Triple(0, 0, 0), Triple(255, 255, 255)
        )
        for ((r, g, b) in samples) {
            val hue = PixelColorSampler.rgbToHsv(r, g, b)[0]
            assertTrue("($r,$g,$b) hue=$hue", hue >= 0f && hue < 360f)
        }
        assertEquals(120f, PixelColorSampler.rgbToHsv(0, 255, 0)[0], 0.01f)
        assertEquals(240f, PixelColorSampler.rgbToHsv(0, 0, 255)[0], 0.01f)
        assertEquals(60f, PixelColorSampler.rgbToHsv(255, 255, 0)[0], 0.01f)
    }

    @Test
    fun rgbToHsv_blackHasZeroSaturationAndValue() {
        val black = PixelColorSampler.rgbToHsv(0, 0, 0)
        assertEquals(0f, black[1], 0f)
        assertEquals(0f, black[2], 0f)
    }

    // ---------- Điểm lấy mẫu quanh nút Q ----------

    @Test
    fun ringSamplePoints_alwaysInsideImageEvenAtCorners() {
        val corners = listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f, -0.3f to 1.4f)
        for ((cx, cy) in corners) {
            val pts = PixelColorSampler.ringSamplePoints(cx, cy, 0.013f, 0.028f)
            assertEquals(8, pts.size)
            for ((x, y) in pts) {
                assertTrue(x in 0f..1f && y in 0f..1f)
            }
        }
    }

    @Test
    fun ringSamplePoints_formSymmetricRingAroundCenter() {
        val pts = PixelColorSampler.ringSamplePoints(0.5f, 0.5f, 0.1f, 0.2f)
        assertEquals(0.6f, pts[0].first, 0.0001f)
        assertEquals(0.5f, pts[0].second, 0.0001f)
        assertEquals(0.5f, pts[2].first, 0.0001f)
        assertEquals(0.7f, pts[2].second, 0.0001f)
        assertEquals(0.4f, pts[4].first, 0.0001f)
        assertEquals(0.3f, pts[6].second, 0.0001f)
    }
}
