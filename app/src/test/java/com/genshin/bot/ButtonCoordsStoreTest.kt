package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ButtonCoordsStoreTest {

    @Test
    fun allNineButtonsExistWithUniqueKeysAndValidDefaults() {
        val buttons = BotButton.entries
        assertEquals(9, buttons.size)
        assertTrue(buttons.contains(BotButton.JOYSTICK))
        assertEquals(9, buttons.map { it.key }.toSet().size)

        for (btn in buttons) {
            assertTrue("${btn.name} X out of range", btn.defaultX in ButtonCoordsStore.MIN_PCT..ButtonCoordsStore.MAX_PCT)
            assertTrue("${btn.name} Y out of range", btn.defaultY in ButtonCoordsStore.MIN_PCT..ButtonCoordsStore.MAX_PCT)
        }
    }

    @Test
    fun normalizeCoord_clampsOutOfBoundsAndRecoversFromNaN() {
        val (x1, y1) = ButtonCoordsStore.normalizeCoord(-0.5f, 1.5f, 0.5f, 0.5f)
        assertEquals(ButtonCoordsStore.MIN_PCT, x1, 0.0001f)
        assertEquals(ButtonCoordsStore.MAX_PCT, y1, 0.0001f)

        val (x2, y2) = ButtonCoordsStore.normalizeCoord(Float.NaN, Float.POSITIVE_INFINITY, 0.2f, 0.8f)
        assertEquals(0.2f, x2, 0.0001f)
        assertEquals(0.8f, y2, 0.0001f)
    }
}
