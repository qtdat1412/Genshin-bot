package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Test

class HardwareKeyStopHandlerTest {

    @Test
    fun stopMode_triggersOnFirstDownSuppressesRepeatsAndConsumesUp() {
        val handler = HardwareKeyStopHandler()
        val cfg = EmergencyKeyConfig(enabled = true, action = EmergencyKeyAction.STOP)

        // First press while running -> TriggerEmergency(STOP)
        assertEquals(
            HardwareKeyResult.TriggerEmergency(EmergencyKeyAction.STOP),
            handler.onKeyEvent(
                HardwareKeyStopHandler.KEYCODE_VOLUME_DOWN,
                HardwareKeyStopHandler.ACTION_DOWN,
                cfg,
                isBotActive = true,
                isBotRunning = true
            )
        )

        // Holding Vol- fires repeated ACTION_DOWN -> ConsumeOnly (no volume bar, no duplicate trigger)
        assertEquals(
            HardwareKeyResult.ConsumeOnly,
            handler.onKeyEvent(
                HardwareKeyStopHandler.KEYCODE_VOLUME_DOWN,
                HardwareKeyStopHandler.ACTION_DOWN,
                cfg,
                isBotActive = false,
                isBotRunning = false
            )
        )

        // Releasing Vol- -> ConsumeOnly and resets latch
        assertEquals(
            HardwareKeyResult.ConsumeOnly,
            handler.onKeyEvent(
                HardwareKeyStopHandler.KEYCODE_VOLUME_DOWN,
                HardwareKeyStopHandler.ACTION_UP,
                cfg,
                isBotActive = false,
                isBotRunning = false
            )
        )

        // Now bot is idle -> next Vol- passes through to Android volume control
        assertEquals(
            HardwareKeyResult.PassThrough,
            handler.onKeyEvent(
                HardwareKeyStopHandler.KEYCODE_VOLUME_DOWN,
                HardwareKeyStopHandler.ACTION_DOWN,
                cfg,
                isBotActive = false,
                isBotRunning = false
            )
        )
    }

    @Test
    fun pauseMode_firstPressPausesSecondPressStopsCompletely() {
        val handler = HardwareKeyStopHandler()
        val cfg = EmergencyKeyConfig(enabled = true, action = EmergencyKeyAction.PAUSE)

        // 1st press while running -> PAUSE
        assertEquals(
            HardwareKeyResult.TriggerEmergency(EmergencyKeyAction.PAUSE),
            handler.onKeyEvent(
                HardwareKeyStopHandler.KEYCODE_VOLUME_DOWN,
                HardwareKeyStopHandler.ACTION_DOWN,
                cfg,
                isBotActive = true,
                isBotRunning = true
            )
        )
        assertEquals(
            HardwareKeyResult.ConsumeOnly,
            handler.onKeyEvent(
                HardwareKeyStopHandler.KEYCODE_VOLUME_DOWN,
                HardwareKeyStopHandler.ACTION_UP,
                cfg,
                isBotActive = true,
                isBotRunning = false
            )
        )

        // 2nd press while paused -> escalates to STOP
        assertEquals(
            HardwareKeyResult.TriggerEmergency(EmergencyKeyAction.STOP),
            handler.onKeyEvent(
                HardwareKeyStopHandler.KEYCODE_VOLUME_DOWN,
                HardwareKeyStopHandler.ACTION_DOWN,
                cfg,
                isBotActive = true,
                isBotRunning = false
            )
        )
    }

    @Test
    fun disabledConfigAndOtherKeys_alwaysPassThrough() {
        val handler = HardwareKeyStopHandler()
        val disabledCfg = EmergencyKeyConfig(enabled = false, action = EmergencyKeyAction.STOP)

        assertEquals(
            HardwareKeyResult.PassThrough,
            handler.onKeyEvent(
                HardwareKeyStopHandler.KEYCODE_VOLUME_DOWN,
                HardwareKeyStopHandler.ACTION_DOWN,
                disabledCfg,
                isBotActive = true,
                isBotRunning = true
            )
        )

        // Volume Up (24) and Back (4) always PassThrough even when enabled
        val enabledCfg = EmergencyKeyConfig(enabled = true, action = EmergencyKeyAction.STOP)
        assertEquals(
            HardwareKeyResult.PassThrough,
            handler.onKeyEvent(24, HardwareKeyStopHandler.ACTION_DOWN, enabledCfg, true, true)
        )
        assertEquals(
            HardwareKeyResult.PassThrough,
            handler.onKeyEvent(4, HardwareKeyStopHandler.ACTION_DOWN, enabledCfg, true, true)
        )
    }
}
