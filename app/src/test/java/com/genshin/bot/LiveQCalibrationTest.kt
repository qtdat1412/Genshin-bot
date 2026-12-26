package com.genshin.bot

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveQCalibrationTest {

    private class FakePrefs(private val map: MutableMap<String, Any?> = mutableMapOf()) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String?, defValue: String?): String? =
            if (map.containsKey(key)) map[key] as String? else defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    @Test
    fun learnAndMatch_recognizesSameElementAndRejectsUnchargedOrWrongElement() {
        // Học mẫu Lôi (tím) với 1 điểm nhiễu tia lửa vàng trong lúc bấm Học
        val electroCenter = PixelColorSampler.rgbToHsv(175, 95, 240)
        val electroRingWithSpark = List(7) { PixelColorSampler.rgbToHsv(188, 118, 248) } +
            listOf(PixelColorSampler.rgbToHsv(255, 240, 40))

        assertTrue(PixelColorSampler.isPlausibleChargedSample(electroCenter, electroRingWithSpark))
        val sample = PixelColorSampler.learnBurstSample(electroCenter, electroRingWithSpark, 175, 95, 240)

        // Lượt sau nút Q Lôi đầy (lệch nhẹ độ sáng) -> khớp mẫu đã học
        val liveReadyCenter = PixelColorSampler.rgbToHsv(168, 90, 232)
        val liveReadyRing = List(8) { PixelColorSampler.rgbToHsv(182, 112, 242) }
        val hit = PixelColorSampler.evaluateBurst(liveReadyCenter, liveReadyRing, sample)
        assertTrue(hit.ready)
        assertTrue(hit.usedLearnedSample)

        // Nút Q đang xám tối (chưa đầy) -> từ chối
        val uncharged = PixelColorSampler.rgbToHsv(82, 85, 90)
        val missDark = PixelColorSampler.evaluateBurst(uncharged, List(8) { uncharged }, sample)
        assertFalse(missDark.ready)
        assertTrue(missDark.usedLearnedSample)

        // Tia lửa Hỏa (cam đỏ) trùm lên vị trí Q của nhân vật Lôi -> khác sắc độ nên từ chối
        val pyroFlash = PixelColorSampler.rgbToHsv(240, 95, 40)
        val missWrongElement = PixelColorSampler.evaluateBurst(pyroFlash, List(8) { pyroFlash }, sample)
        assertFalse(missWrongElement.ready)
        assertTrue(missWrongElement.usedLearnedSample)
    }

    @Test
    fun redHueWrapAround_matchesAcross360Boundary() {
        assertEquals(10f, PixelColorSampler.hueDistance(355f, 5f), 0.01f)
        assertEquals(10f, PixelColorSampler.hueDistance(5f, 355f), 0.01f)

        val learnedRed = LearnedBurstSample(
            centerHue = 356f, centerSat = 0.78f, centerVal = 0.90f,
            ringHue = 358f, ringSat = 0.75f, ringVal = 0.92f
        )
        val slightlyShiftedRed = floatArrayOf(6f, 0.76f, 0.88f)
        val res = PixelColorSampler.evaluateBurst(slightlyShiftedRed, List(8) { slightlyShiftedRed }, learnedRed)
        assertTrue(res.ready)
        assertTrue(res.usedLearnedSample)
    }

    @Test
    fun paleCryoLearnedSample_requiresBothCenterAndRingToAvoidSkyFalsePositive() {
        // Mẫu Băng rất nhạt (saturation < HUE_RELIABLE_SAT = 0.18)
        val paleCryo = LearnedBurstSample(
            centerHue = 195f, centerSat = 0.15f, centerVal = 0.92f,
            ringHue = 195f, ringSat = 0.15f, ringVal = 0.90f
        )
        val matchingCryo = floatArrayOf(196f, 0.15f, 0.91f)
        assertTrue(PixelColorSampler.evaluateBurst(matchingCryo, List(8) { matchingCryo }, paleCryo).ready)

        // Tâm tối nhưng nền trời sau viền sáng trắng -> không được báo đầy
        val darkCenter = floatArrayOf(0f, 0.04f, 0.35f)
        val skyRing = List(8) { floatArrayOf(195f, 0.14f, 0.90f) }
        assertFalse(PixelColorSampler.evaluateBurst(darkCenter, skyRing, paleCryo).ready)
    }

    @Test
    fun isPlausibleChargedSample_blocksDarkAndGrayUnchargedFrames() {
        val black = PixelColorSampler.rgbToHsv(10, 10, 12)
        assertFalse(PixelColorSampler.isPlausibleChargedSample(black, List(8) { black }))

        val unchargedGray = PixelColorSampler.rgbToHsv(90, 92, 95)
        assertFalse(PixelColorSampler.isPlausibleChargedSample(unchargedGray, List(8) { unchargedGray }))

        val neutralWhiteSky = PixelColorSampler.rgbToHsv(235, 236, 238)
        assertFalse(PixelColorSampler.isPlausibleChargedSample(neutralWhiteSky, List(8) { neutralWhiteSky }))

        val dendroReady = PixelColorSampler.rgbToHsv(135, 215, 65)
        assertTrue(PixelColorSampler.isPlausibleChargedSample(dendroReady, List(8) { dendroReady }))
    }

    @Test
    fun unlearnedOrCorruptedSample_fallsBackToSevenElementAlgorithm() {
        val hydroReady = PixelColorSampler.rgbToHsv(55, 165, 245)
        val fallbackRes = PixelColorSampler.evaluateBurst(hydroReady, List(8) { hydroReady }, learned = null)
        assertTrue(fallbackRes.ready)
        assertFalse(fallbackRes.usedLearnedSample)

        // Encode -> Decode hợp lệ
        val original = PixelColorSampler.learnBurstSample(hydroReady, List(8) { hydroReady }, 55, 165, 245)
        val decoded = LearnedBurstSample.decode(original.encode())
        assertNotNull(decoded)
        assertEquals(original.centerHue, decoded!!.centerHue, 0.001f)
        assertEquals(55, decoded.red)

        // Chuỗi hỏng / NaN / ngoài biên -> trả về null để tự lùi về 7 nguyên tố
        assertNull(LearnedBurstSample.decode(null))
        assertNull(LearnedBurstSample.decode(""))
        assertNull(LearnedBurstSample.decode("v2;10;0.5;0.5;10;0.5;0.5;0;0;0;24;0.18;0.2"))
        assertNull(LearnedBurstSample.decode("v1;NaN;0.5;0.5;10;0.5;0.5;0;0;0;24;0.18;0.2"))
        assertNull(LearnedBurstSample.decode("v1;400;0.5;0.5;10;0.5;0.5;0;0;0;24;0.18;0.2"))
        assertNull(LearnedBurstSample.decode("v1;10;1.5;0.5;10;0.5;0.5;0;0;0;24;0.18;0.2"))
        assertNull(LearnedBurstSample.decode("v1;10;0.5;0.5;10;0.5;0.5;999;0;0;24;0.18;0.2"))

        val prefs = FakePrefs(
            mutableMapOf(
                BurstSampleStore.key(1) to original.encode(),
                BurstSampleStore.key(2) to "corrupted_value",
                BurstSampleStore.key(3) to 99999 // sai kiểu dữ liệu
            )
        )
        val loaded = BurstSampleStore.loadFrom(prefs)
        assertEquals(4, loaded.size)
        assertNotNull(loaded[0])
        assertNull(loaded[1])
        assertNull(loaded[2])
        assertNull(loaded[3])
    }
}
