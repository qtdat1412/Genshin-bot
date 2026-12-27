package com.genshin.bot

enum class EmergencyKeyAction(val label: String) {
    STOP("Dừng hẳn"),
    PAUSE("Tạm dừng")
}

data class EmergencyKeyConfig(
    val enabled: Boolean = true,
    val action: EmergencyKeyAction = EmergencyKeyAction.STOP
) {
    companion object {
        val DEFAULT = EmergencyKeyConfig()
    }
}

sealed class HardwareKeyResult {
    data object PassThrough : HardwareKeyResult()
    data object ConsumeOnly : HardwareKeyResult()
    data class TriggerEmergency(val action: EmergencyKeyAction) : HardwareKeyResult()
}

/**
 * Xử lý phím cứng Giảm âm lượng (Vol-) để Pause/Stop khẩn cấp mà không cần chạm menu nổi.
 * Thuần Kotlin (không gọi trực tiếp stub Android KeyEvent) để unit test 100% trên JVM.
 */
class HardwareKeyStopHandler {
    private var volDownConsumed = false

    fun onKeyEvent(
        keyCode: Int,
        action: Int,
        config: EmergencyKeyConfig,
        isBotActive: Boolean,
        isBotRunning: Boolean
    ): HardwareKeyResult {
        if (keyCode != KEYCODE_VOLUME_DOWN) {
            return HardwareKeyResult.PassThrough
        }

        if (!config.enabled) {
            volDownConsumed = false
            return HardwareKeyResult.PassThrough
        }

        if (action == ACTION_DOWN) {
            if (volDownConsumed) {
                return HardwareKeyResult.ConsumeOnly
            }
            if (!isBotActive) {
                return HardwareKeyResult.PassThrough
            }
            volDownConsumed = true
            val resolvedAction = when (config.action) {
                EmergencyKeyAction.STOP -> EmergencyKeyAction.STOP
                // Ở chế độ Tạm dừng: bấm lần 1 tạm dừng, nếu đang tạm dừng bấm lần 2 dừng hẳn.
                EmergencyKeyAction.PAUSE -> if (isBotRunning) EmergencyKeyAction.PAUSE else EmergencyKeyAction.STOP
            }
            return HardwareKeyResult.TriggerEmergency(resolvedAction)
        }

        if (action == ACTION_UP && volDownConsumed) {
            volDownConsumed = false
            return HardwareKeyResult.ConsumeOnly
        }

        return HardwareKeyResult.PassThrough
    }

    fun reset() {
        volDownConsumed = false
    }

    companion object {
        // Khớp KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP của Android.
        const val KEYCODE_VOLUME_DOWN = 25
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
    }
}
