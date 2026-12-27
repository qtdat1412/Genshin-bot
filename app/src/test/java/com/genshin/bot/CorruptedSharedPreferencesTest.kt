package com.genshin.bot

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CorruptedSharedPreferencesTest {

    private class FakeSharedPreferences(
        private val data: MutableMap<String, Any?> = mutableMapOf()
    ) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = data.toMutableMap()

        override fun getString(key: String?, defValue: String?): String? {
            if (!data.containsKey(key)) return defValue
            return data[key] as String?
        }

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            if (!data.containsKey(key)) return defValues
            return data[key] as MutableSet<String>?
        }

        override fun getInt(key: String?, defValue: Int): Int {
            if (!data.containsKey(key)) return defValue
            return data[key] as Int
        }

        override fun getLong(key: String?, defValue: Long): Long {
            if (!data.containsKey(key)) return defValue
            return data[key] as Long
        }

        override fun getFloat(key: String?, defValue: Float): Float {
            if (!data.containsKey(key)) return defValue
            return data[key] as Float
        }

        override fun getBoolean(key: String?, defValue: Boolean): Boolean {
            if (!data.containsKey(key)) return defValue
            return data[key] as Boolean
        }

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException("Read-only fake")

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit
    }

    private class ThrowingSharedPreferences : SharedPreferences {
        private fun fail(): Nothing = throw RuntimeException("Corrupt XML backing store")
        override fun getAll(): MutableMap<String, *> = fail()
        override fun getString(key: String?, defValue: String?): String? = fail()
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = fail()
        override fun getInt(key: String?, defValue: Int): Int = fail()
        override fun getLong(key: String?, defValue: Long): Long = fail()
        override fun getFloat(key: String?, defValue: Float): Float = fail()
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = fail()
        override fun contains(key: String?): Boolean = fail()
        override fun edit(): SharedPreferences.Editor = fail()
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit
    }

    @Test
    fun safePrefs_recoversFromWrongTypesNaNAndThrowingStore() {
        val prefs = FakeSharedPreferences(
            mutableMapOf(
                "f_str_valid" to "0.725",
                "f_str_bad" to "not-a-float",
                "f_nan" to Float.NaN,
                "f_inf" to Float.POSITIVE_INFINITY,
                "f_bool" to true,
                "i_str_valid" to "42",
                "i_str_bad" to "999999999999999999",
                "i_long_huge" to Long.MAX_VALUE,
                "b_str_true" to "true",
                "b_str_bad" to "maybe",
                "s_wrong_type" to 12345,
                "set_wrong_type" to "not-a-set",
                "set_with_blanks" to mutableSetOf("uri://a", "", "   ", "uri://b")
            )
        )

        assertEquals(0.725f, SafePrefs.getFloatSafe(prefs, "f_str_valid", 0.5f), 0.0001f)
        assertEquals(0.5f, SafePrefs.getFloatSafe(prefs, "f_str_bad", 0.5f), 0.0001f)
        assertEquals(0.5f, SafePrefs.getFloatSafe(prefs, "f_nan", 0.5f), 0.0001f)
        assertEquals(0.5f, SafePrefs.getFloatSafe(prefs, "f_inf", 0.5f), 0.0001f)
        assertEquals(0.5f, SafePrefs.getFloatSafe(prefs, "f_bool", 0.5f), 0.0001f)

        assertEquals(42, SafePrefs.getIntSafe(prefs, "i_str_valid", 7))
        assertEquals(7, SafePrefs.getIntSafe(prefs, "i_str_bad", 7))
        assertEquals(Int.MAX_VALUE, SafePrefs.getIntSafe(prefs, "i_long_huge", 7))

        assertTrue(SafePrefs.getBooleanSafe(prefs, "b_str_true", false))
        assertFalse(SafePrefs.getBooleanSafe(prefs, "b_str_bad", false))

        assertEquals("fallback", SafePrefs.getStringSafe(prefs, "s_wrong_type", "fallback"))
        assertTrue(SafePrefs.getStringSetSafe(prefs, "set_wrong_type").isEmpty())
        assertEquals(setOf("uri://a", "uri://b"), SafePrefs.getStringSetSafe(prefs, "set_with_blanks"))

        val broken = ThrowingSharedPreferences()
        assertEquals(0.3f, SafePrefs.getFloatSafe(broken, "k", 0.3f), 0.0001f)
        assertEquals(95, SafePrefs.getIntSafe(broken, "k", 95))
        assertFalse(SafePrefs.getBooleanSafe(broken, "k", false))
        assertNull(SafePrefs.getStringSafe(broken, "k", null))
        assertTrue(SafePrefs.getStringSetSafe(broken, "k").isEmpty())
    }

    @Test
    fun buttonCoordsStore_readAllFromCorruptedPrefs_clampsAndRecoversAllNineButtons() {
        val corrupted = FakeSharedPreferences(
            mutableMapOf(
                "${BotButton.JOYSTICK.key}_x" to "corrupt_text",
                "${BotButton.JOYSTICK.key}_y" to Float.NaN,
                "${BotButton.ATTACK.key}_x" to -5.0f,
                "${BotButton.ATTACK.key}_y" to 9.5f,
                "${BotButton.SKILL_E.key}_x" to Float.POSITIVE_INFINITY,
                "${BotButton.SKILL_E.key}_y" to Float.NEGATIVE_INFINITY,
                "${BotButton.BURST_Q.key}_x" to "0.660",
                "${BotButton.BURST_Q.key}_y" to "0.840",
                "${BotButton.INTERACT.key}_x" to true,
                "${BotButton.INTERACT.key}_y" to setOf("bad"),
                "${BotButton.SLOT_1.key}_x" to 0.880f,
                "${BotButton.SLOT_1.key}_y" to 0.260f
            )
        )

        val all = ButtonCoordsStore.readAllFrom(corrupted)
        assertEquals(9, all.size)

        // Corrupted JOYSTICK -> falls back to default
        assertEquals(BotButton.JOYSTICK.defaultX, all.getValue(BotButton.JOYSTICK).first, 0.0001f)
        assertEquals(BotButton.JOYSTICK.defaultY, all.getValue(BotButton.JOYSTICK).second, 0.0001f)

        // Out-of-bounds ATTACK -> clamped to MIN_PCT / MAX_PCT
        assertEquals(ButtonCoordsStore.MIN_PCT, all.getValue(BotButton.ATTACK).first, 0.0001f)
        assertEquals(ButtonCoordsStore.MAX_PCT, all.getValue(BotButton.ATTACK).second, 0.0001f)

        // Infinity SKILL_E -> falls back to default
        assertEquals(BotButton.SKILL_E.defaultX, all.getValue(BotButton.SKILL_E).first, 0.0001f)
        assertEquals(BotButton.SKILL_E.defaultY, all.getValue(BotButton.SKILL_E).second, 0.0001f)

        // String-serialized BURST_Q -> recovered cleanly
        assertEquals(0.660f, all.getValue(BotButton.BURST_Q).first, 0.0001f)
        assertEquals(0.840f, all.getValue(BotButton.BURST_Q).second, 0.0001f)

        // Valid SLOT_1 -> preserved
        assertEquals(0.880f, all.getValue(BotButton.SLOT_1).first, 0.0001f)
        assertEquals(0.260f, all.getValue(BotButton.SLOT_1).second, 0.0001f)

        // Every single button must be finite and strictly within [MIN_PCT, MAX_PCT]
        for ((btn, pair) in all) {
            assertTrue("${btn.name} X not finite", pair.first.isFinite())
            assertTrue("${btn.name} Y not finite", pair.second.isFinite())
            assertTrue("${btn.name} X out of range", pair.first in ButtonCoordsStore.MIN_PCT..ButtonCoordsStore.MAX_PCT)
            assertTrue("${btn.name} Y out of range", pair.second in ButtonCoordsStore.MIN_PCT..ButtonCoordsStore.MAX_PCT)
        }
    }

    @Test
    fun overlayPrefsStore_loadCorruptedAndOutOfRangeValues_recoversSafely() {
        val corrupted = FakeSharedPreferences(
            mutableMapOf(
                OverlayPrefsStore.KEY_PANEL_ALPHA to -999,
                OverlayPrefsStore.KEY_RESIN_GUIDE_DISMISSED to "garbage_bool",
                OverlayPrefsStore.KEY_AUTO_STOP_LOOPS to -50,
                OverlayPrefsStore.KEY_AUTO_STOP_MINUTES to 999_999,
                OverlayPrefsStore.KEY_RESIN_TEAM to "INVALID_TEAM_NAME"
            )
        )

        val state = OverlayPrefsStore.load(corrupted)
        assertEquals(OverlayPrefsState.MIN_PANEL_ALPHA, state.panelAlpha)
        assertFalse(state.resinGuideDismissed)
        assertEquals(0, state.autoStopConfig.safeMaxLoops)
        assertEquals(OverlayPrefsState.MAX_AUTO_STOP_MINUTES, state.autoStopConfig.safeMaxMinutes)
        assertNull(state.selectedResinTeam)

        // Wrong types (String where Int expected, Int where String expected)
        val wrongTypes = FakeSharedPreferences(
            mutableMapOf(
                OverlayPrefsStore.KEY_PANEL_ALPHA to "corrupt",
                OverlayPrefsStore.KEY_RESIN_GUIDE_DISMISSED to 1,
                OverlayPrefsStore.KEY_AUTO_STOP_LOOPS to "20",
                OverlayPrefsStore.KEY_AUTO_STOP_MINUTES to false,
                OverlayPrefsStore.KEY_RESIN_TEAM to 404
            )
        )
        val recovered = OverlayPrefsStore.load(wrongTypes)
        assertEquals(OverlayPrefsState.DEFAULT_PANEL_ALPHA, recovered.panelAlpha)
        assertTrue(recovered.resinGuideDismissed)
        assertEquals(20, recovered.autoStopConfig.safeMaxLoops)
        assertEquals(0, recovered.autoStopConfig.safeMaxMinutes)
        assertNull(recovered.selectedResinTeam)

        // Throwing store falls back to clean defaults
        val fromBroken = OverlayPrefsStore.load(ThrowingSharedPreferences())
        assertEquals(OverlayPrefsState.DEFAULT_PANEL_ALPHA, fromBroken.panelAlpha)
        assertFalse(fromBroken.resinGuideDismissed)
        assertFalse(fromBroken.autoStopConfig.isEnabled)
        assertNull(fromBroken.selectedResinTeam)
    }
}
