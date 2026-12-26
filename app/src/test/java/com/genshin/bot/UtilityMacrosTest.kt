package com.genshin.bot

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UtilityMacrosTest {

    private class FakePrefs(private val map: MutableMap<String, Any?> = mutableMapOf()) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String?, defValue: String?): String? =
            if (map.containsKey(key)) map[key] as String? else defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int =
            if (map.containsKey(key)) map[key] as Int else defValue
        override fun getLong(key: String?, defValue: Long): Long =
            if (map.containsKey(key)) map[key] as Long else defValue
        override fun getFloat(key: String?, defValue: Float): Float =
            if (map.containsKey(key)) map[key] as Float else defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            if (map.containsKey(key)) map[key] as Boolean else defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    @Test
    fun smartSkipLoot_scalesSpeedMonotonicallyAndStopsAtConfiguredLoops() {
        val base = MacroMode.DIALOG_SKIP.steps
        val fast = SmartSkipLootConfig(TapSpeed.FAST, maxLoops = 15)
        val normal = SmartSkipLootConfig(TapSpeed.NORMAL, maxLoops = 15)
        val slow = SmartSkipLootConfig(TapSpeed.SLOW, maxLoops = 15)

        val fastStep = fast.scaleSteps(base).first()
        val normalStep = normal.scaleSteps(base).first()
        val slowStep = slow.scaleSteps(base).first()

        assertTrue(fastStep.delayMs < normalStep.delayMs)
        assertTrue(normalStep.delayMs < slowStep.delayMs)
        assertTrue(fast.scaleLoopDelay(350L) < normal.scaleLoopDelay(350L))
        assertTrue(normal.scaleLoopDelay(350L) < slow.scaleLoopDelay(350L))

        // Tự dừng đúng N lượt cho DIALOG_SKIP & COLLECT_TAP, không ảnh hưởng chặt gỗ
        assertNull(fast.checkAutoStop(MacroMode.DIALOG_SKIP, 14))
        assertNotNull(fast.checkAutoStop(MacroMode.DIALOG_SKIP, 15))
        assertNotNull(fast.checkAutoStop(MacroMode.COLLECT_TAP, 15))
        assertNull(fast.checkAutoStop(MacroMode.WOOD_HIT_3, 100))

        // Khi maxLoops <= 0 -> tắt giới hạn riêng
        val unlimited = SmartSkipLootConfig(TapSpeed.NORMAL, maxLoops = -5)
        assertEquals(0, unlimited.safeMaxLoops)
        assertNull(unlimited.checkAutoStop(MacroMode.DIALOG_SKIP, 1000))
    }

    @Test
    fun multiTapConfig_clampsPointCountCoordsIntervalAndRepeats() {
        val extreme = MultiTapConfig(
            pointCount = 99,
            points = listOf(-3f to 5f, Float.NaN to Float.POSITIVE_INFINITY),
            intervalMs = 5L,
            repeatCount = -10
        ).normalized()

        assertEquals(MultiTapConfig.MAX_POINTS, extreme.safePointCount)
        assertEquals(MultiTapConfig.MIN_INTERVAL_MS, extreme.safeIntervalMs)
        assertEquals(0, extreme.safeRepeatCount)

        val steps = extreme.toSteps()
        assertEquals(3, steps.size)
        for (s in steps) {
            assertTrue(s.xPct in ButtonCoordsStore.MIN_PCT..ButtonCoordsStore.MAX_PCT)
            assertTrue(s.yPct in ButtonCoordsStore.MIN_PCT..ButtonCoordsStore.MAX_PCT)
            assertEquals(MultiTapConfig.MIN_INTERVAL_MS, s.delayMs)
        }

        // Cập nhật từng điểm & số điểm 1..3
        val twoPoints = MultiTapConfig(pointCount = 2, intervalMs = 50_000L, repeatCount = 20)
            .withPoint(0, 0.45f, 0.65f)
            .withPoint(1, 1.8f, -0.4f)
        assertEquals(2, twoPoints.toSteps().size)
        assertEquals(0.45f, twoPoints.toSteps()[0].xPct, 0.0001f)
        assertEquals(0.65f, twoPoints.toSteps()[0].yPct, 0.0001f)
        assertEquals(ButtonCoordsStore.MAX_PCT, twoPoints.toSteps()[1].xPct, 0.0001f)
        assertEquals(ButtonCoordsStore.MIN_PCT, twoPoints.toSteps()[1].yPct, 0.0001f)
        assertEquals(MultiTapConfig.MAX_INTERVAL_MS, twoPoints.safeIntervalMs)

        // Đếm lượt tự dừng cố định
        assertNull(twoPoints.checkAutoStop(19))
        val stopMsg = twoPoints.checkAutoStop(20)
        assertNotNull(stopMsg)
        assertTrue(stopMsg!!.contains("20"))
        assertNull(extreme.checkAutoStop(5000)) // repeatCount = 0 -> không giới hạn
    }

    @Test
    fun storesAndDashCoord_roundTripAndRecoverFromCorruptPrefs() {
        val cfg = MultiTapConfig(
            pointCount = 3,
            points = listOf(0.25f to 0.35f, 0.55f to 0.65f, 0.80f to 0.90f),
            intervalMs = 750L,
            repeatCount = 50
        )
        val encoded = MultiTapStore.encode(cfg)
        val decoded = MultiTapStore.decode(encoded)
        assertEquals(3, decoded.safePointCount)
        assertEquals(750L, decoded.safeIntervalMs)
        assertEquals(50, decoded.safeRepeatCount)
        assertEquals(0.25f, decoded.normalizedPoints()[0].first, 0.0001f)
        assertEquals(0.90f, decoded.normalizedPoints()[2].second, 0.0001f)

        // Dữ liệu lỗi -> về mặc định an toàn
        assertEquals(MultiTapConfig().normalized(), MultiTapStore.decode(null))
        assertEquals(MultiTapConfig().normalized(), MultiTapStore.decode("corrupt;data"))
        assertEquals(MultiTapConfig().normalized(), MultiTapStore.decode("v1;abc;400;20;0.5,0.5;0.5,0.5;0.5,0.5"))

        val badPrefs = FakePrefs(
            mutableMapOf(
                SmartSkipLootStore.KEY_SPEED to 999,
                SmartSkipLootStore.KEY_MAX_LOOPS to "not_int",
                MultiTapStore.KEY_MULTI_TAP to true,
                "${ButtonCoordsStore.DASH_KEY}_x" to Float.NaN,
                "${ButtonCoordsStore.DASH_KEY}_y" to 9.5f
            )
        )
        val smart = SmartSkipLootStore.loadFrom(badPrefs)
        assertEquals(TapSpeed.NORMAL, smart.speed)
        assertEquals(0, smart.safeMaxLoops)
        assertEquals(MultiTapConfig().normalized(), MultiTapStore.loadFrom(badPrefs))

        val (dashX, dashY) = ButtonCoordsStore.readDashFrom(badPrefs)
        assertEquals(ButtonCoordsStore.DASH_DEFAULT_X, dashX, 0.0001f)
        assertEquals(ButtonCoordsStore.MAX_PCT, dashY, 0.0001f)
    }
}
