package com.genshin.bot

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafePrefsAndRecoveryTest {

    /** SharedPreferences giả trong bộ nhớ hỗ trợ nhét sai kiểu dữ liệu để kiểm thử crash recovery. */
    private class MapPrefs(
        private val data: MutableMap<String, Any?> = mutableMapOf(),
        private val throwOnRead: Boolean = false
    ) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> {
            if (throwOnRead) throw RuntimeException("Corrupt XML")
            return data
        }

        override fun getString(key: String?, defValue: String?): String? {
            if (throwOnRead) throw RuntimeException("Corrupt XML")
            if (!data.containsKey(key)) return defValue
            return data[key] as String?
        }

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            if (throwOnRead) throw RuntimeException("Corrupt XML")
            if (!data.containsKey(key)) return defValues
            return data[key] as MutableSet<String>?
        }

        override fun getInt(key: String?, defValue: Int): Int {
            if (throwOnRead) throw RuntimeException("Corrupt XML")
            if (!data.containsKey(key)) return defValue
            return data[key] as Int
        }

        override fun getLong(key: String?, defValue: Long): Long {
            if (throwOnRead) throw RuntimeException("Corrupt XML")
            if (!data.containsKey(key)) return defValue
            return data[key] as Long
        }

        override fun getFloat(key: String?, defValue: Float): Float {
            if (throwOnRead) throw RuntimeException("Corrupt XML")
            if (!data.containsKey(key)) return defValue
            return data[key] as Float
        }

        override fun getBoolean(key: String?, defValue: Boolean): Boolean {
            if (throwOnRead) throw RuntimeException("Corrupt XML")
            if (!data.containsKey(key)) return defValue
            return data[key] as Boolean
        }

        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    @Test
    fun safePrefs_recoversFromWrongTypesAndCorruptValues() {
        val prefs = MapPrefs(
            mutableMapOf(
                "f_str" to "0.42",
                "f_int" to 1,
                "f_nan" to Float.NaN,
                "f_bad" to "not_a_number",
                "i_str" to "45",
                "i_long" to 999999999999L,
                "i_bad" to "abc",
                "b_str_true" to "true",
                "b_str_1" to "1",
                "b_str_0" to "0",
                "b_num" to 2,
                "s_wrong" to 12345,
                "set_wrong" to "not_a_set",
                "set_mixed" to mutableSetOf("a", "", "   ", "b")
            )
        )

        assertEquals(0.42f, SafePrefs.getFloatSafe(prefs, "f_str", 0.5f), 0.0001f)
        assertEquals(1.0f, SafePrefs.getFloatSafe(prefs, "f_int", 0.5f), 0.0001f)
        assertEquals(0.5f, SafePrefs.getFloatSafe(prefs, "f_nan", 0.5f), 0.0001f)
        assertEquals(0.5f, SafePrefs.getFloatSafe(prefs, "f_bad", 0.5f), 0.0001f)

        assertEquals(45, SafePrefs.getIntSafe(prefs, "i_str", 0))
        assertEquals(Int.MAX_VALUE, SafePrefs.getIntSafe(prefs, "i_long", 0))
        assertEquals(7, SafePrefs.getIntSafe(prefs, "i_bad", 7))

        assertTrue(SafePrefs.getBooleanSafe(prefs, "b_str_true", false))
        assertTrue(SafePrefs.getBooleanSafe(prefs, "b_str_1", false))
        assertFalse(SafePrefs.getBooleanSafe(prefs, "b_str_0", true))
        assertTrue(SafePrefs.getBooleanSafe(prefs, "b_num", false))

        assertEquals("fallback", SafePrefs.getStringSafe(prefs, "s_wrong", "fallback"))
        assertTrue(SafePrefs.getStringSetSafe(prefs, "set_wrong").isEmpty())
        assertEquals(setOf("a", "b"), SafePrefs.getStringSetSafe(prefs, "set_mixed"))
    }

    @Test
    fun safePrefs_survivesRuntimeExceptionsFromBackingStore() {
        val broken = MapPrefs(throwOnRead = true)
        assertEquals(0.3f, SafePrefs.getFloatSafe(broken, "k", 0.3f), 0f)
        assertEquals(9, SafePrefs.getIntSafe(broken, "k", 9))
        assertTrue(SafePrefs.getBooleanSafe(broken, "k", true))
        assertEquals("def", SafePrefs.getStringSafe(broken, "k", "def"))
        assertTrue(SafePrefs.getStringSetSafe(broken, "k").isEmpty())
    }

    @Test
    fun overlayPrefsStore_clampsCorruptedAndOutOfRangeState() {
        val corrupt = MapPrefs(
            mutableMapOf(
                OverlayPrefsStore.KEY_PANEL_ALPHA to 5,
                OverlayPrefsStore.KEY_RESIN_GUIDE_DISMISSED to "true",
                OverlayPrefsStore.KEY_AUTO_STOP_LOOPS to -50,
                OverlayPrefsStore.KEY_AUTO_STOP_MINUTES to 999999,
                OverlayPrefsStore.KEY_RESIN_TEAM to "UNKNOWN_TEAM"
            )
        )
        val state = OverlayPrefsStore.load(corrupt)
        assertEquals(OverlayPrefsState.MIN_PANEL_ALPHA, state.panelAlpha)
        assertTrue(state.resinGuideDismissed)
        assertEquals(0, state.autoStopConfig.safeMaxLoops)
        assertEquals(OverlayPrefsState.MAX_AUTO_STOP_MINUTES, state.autoStopConfig.safeMaxMinutes)
        assertNull(state.selectedResinTeam)

        val valid = MapPrefs(
            mutableMapOf(
                OverlayPrefsStore.KEY_PANEL_ALPHA to 80,
                OverlayPrefsStore.KEY_RESIN_TEAM to "FLINS"
            )
        )
        val okState = OverlayPrefsStore.load(valid)
        assertEquals(80, okState.panelAlpha)
        assertEquals(ResinTeam.FLINS, okState.selectedResinTeam)
    }

    @Test
    fun buttonCoordsStore_readAllFromRecoversCorruptedNineButtonPrefs() {
        val corrupt = MapPrefs(
            mutableMapOf(
                "${BotButton.JOYSTICK.key}_x" to "corrupt",
                "${BotButton.JOYSTICK.key}_y" to Float.NaN,
                "${BotButton.BURST_Q.key}_x" to -5.0f,
                "${BotButton.BURST_Q.key}_y" to 9.0f,
                "${BotButton.ATTACK.key}_x" to "0.75",
                "${BotButton.ATTACK.key}_y" to Float.POSITIVE_INFINITY
            )
        )
        val all = ButtonCoordsStore.readAllFrom(corrupt)
        assertEquals(9, all.size)

        assertEquals(BotButton.JOYSTICK.defaultX, all[BotButton.JOYSTICK]!!.first, 0.0001f)
        assertEquals(BotButton.JOYSTICK.defaultY, all[BotButton.JOYSTICK]!!.second, 0.0001f)
        assertEquals(ButtonCoordsStore.MIN_PCT, all[BotButton.BURST_Q]!!.first, 0.0001f)
        assertEquals(ButtonCoordsStore.MAX_PCT, all[BotButton.BURST_Q]!!.second, 0.0001f)
        assertEquals(0.75f, all[BotButton.ATTACK]!!.first, 0.0001f)
        assertEquals(BotButton.ATTACK.defaultY, all[BotButton.ATTACK]!!.second, 0.0001f)

        for ((btn, pair) in all) {
            assertTrue("${btn.name} X", pair.first in ButtonCoordsStore.MIN_PCT..ButtonCoordsStore.MAX_PCT)
            assertTrue("${btn.name} Y", pair.second in ButtonCoordsStore.MIN_PCT..ButtonCoordsStore.MAX_PCT)
        }
    }
}
