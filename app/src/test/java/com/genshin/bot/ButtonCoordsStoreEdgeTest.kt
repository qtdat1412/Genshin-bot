package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ButtonCoordsStoreEdgeTest {

    private val nasty = floatArrayOf(
        -1f, -0f, 0f, 0.5f, 1f, 2f, 1e9f, -1e9f,
        Float.MAX_VALUE, -Float.MAX_VALUE,
        Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY
    )

    @Test
    fun boundsAreStrictlyInsideUnitRange() {
        assertTrue(ButtonCoordsStore.MIN_PCT > 0f)
        assertTrue(ButtonCoordsStore.MAX_PCT < 1f)
        assertTrue(ButtonCoordsStore.MIN_PCT < ButtonCoordsStore.MAX_PCT)
    }

    @Test
    fun normalizeCoord_everyButtonStaysInsideZeroToOneForAnyInput() {
        for (btn in BotButton.entries) {
            for (x in nasty) {
                for (y in nasty) {
                    val (nx, ny) = ButtonCoordsStore.normalizeCoord(x, y, btn.defaultX, btn.defaultY)
                    assertTrue("${btn.name} x=$x -> $nx", nx in 0f..1f && nx.isFinite())
                    assertTrue("${btn.name} y=$y -> $ny", ny in 0f..1f && ny.isFinite())
                    assertTrue("${btn.name} x=$x -> $nx", nx in ButtonCoordsStore.MIN_PCT..ButtonCoordsStore.MAX_PCT)
                    assertTrue("${btn.name} y=$y -> $ny", ny in ButtonCoordsStore.MIN_PCT..ButtonCoordsStore.MAX_PCT)
                }
            }
        }
    }

    @Test
    fun normalizeCoord_keepsValidValuesUntouchedIncludingExactBounds() {
        val (x1, y1) = ButtonCoordsStore.normalizeCoord(0.3f, 0.7f, 0.5f, 0.5f)
        assertEquals(0.3f, x1, 0f)
        assertEquals(0.7f, y1, 0f)

        val (x2, y2) = ButtonCoordsStore.normalizeCoord(
            ButtonCoordsStore.MIN_PCT,
            ButtonCoordsStore.MAX_PCT,
            0.5f,
            0.5f
        )
        assertEquals(ButtonCoordsStore.MIN_PCT, x2, 0f)
        assertEquals(ButtonCoordsStore.MAX_PCT, y2, 0f)
    }

    @Test
    fun normalizeCoord_nonFiniteUsesFallbackIndependentlyPerAxis() {
        val (x, y) = ButtonCoordsStore.normalizeCoord(Float.NaN, 0.4f, 0.25f, 0.9f)
        assertEquals(0.25f, x, 0f)
        assertEquals(0.4f, y, 0f)

        val (x2, y2) = ButtonCoordsStore.normalizeCoord(0.6f, Float.NEGATIVE_INFINITY, 0.25f, 0.9f)
        assertEquals(0.6f, x2, 0f)
        assertEquals(0.9f, y2, 0f)
    }

    @Test
    fun defaultsAreDistinctEnoughToAvoidOverlappingButtons() {
        val buttons = BotButton.entries
        for (i in buttons.indices) {
            for (j in i + 1 until buttons.size) {
                val a = buttons[i]
                val b = buttons[j]
                val same = a.defaultX == b.defaultX && a.defaultY == b.defaultY
                assertTrue("${a.name} trùng vị trí ${b.name}", !same)
            }
        }
    }

    @Test
    fun joystickDragTarget_isBoundedForAnyStoredValue() {
        for (x in nasty) {
            for (y in nasty) {
                val (tx, ty) = ResinDomainConfig.computeJoystickDragTarget(x, y)
                assertTrue("x=$x -> $tx", tx in 0f..1f && tx.isFinite())
                assertTrue("y=$y -> $ty", ty in 0f..1f && ty.isFinite())
                assertTrue(ty >= 0.05f)
            }
        }
    }

    @Test
    fun joystickDragTarget_nanFallsBackToDefaultJoystick() {
        val (tx, ty) = ResinDomainConfig.computeJoystickDragTarget(Float.NaN, Float.NaN)
        assertEquals(BotButton.JOYSTICK.defaultX, tx, 0.0001f)
        assertEquals(
            BotButton.JOYSTICK.defaultY - ResinDomainConfig.JOYSTICK_DRAG_UP_PCT,
            ty,
            0.0001f
        )
    }
}
