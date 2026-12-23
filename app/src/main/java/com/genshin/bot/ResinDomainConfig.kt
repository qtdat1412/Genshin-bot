package com.genshin.bot

enum class ResinTeam(val displayName: String) {
    MAVUIKA("Mavuika"),
    FLINS("Flins")
}

enum class ResinActionType {
    TAP,
    HOLD,
    CHECK_BURST_Q
}

data class ResinAction(
    val name: String,
    val button: BotButton,
    val delayMs: Long,
    val holdMs: Long = 0L,
    val jitterMs: Long = 80L,
    val type: ResinActionType = ResinActionType.TAP,
    val burstWaitMs: Long = 1600L,
    val fallbackButton: BotButton = BotButton.ATTACK,
    val fallbackWaitMs: Long = 350L
)

object ResinDomainConfig {
    const val FIRST_GUIDE_MESSAGE =
        "Người chơi vui lòng tự đến bí cảnh cần khiêu chiến, sau đó vào khiêu chiến trước khi bật bot."

    const val NOTICE_MESSAGE =
        "Chỉ thực hiện mở chìa, đánh quái và người chơi tự xả nhựa để tránh bot sử dụng sai nhựa.\n" +
            "Cảm ơn bạn đã chú ý, đây chỉ là bản thử nghiệm."

    const val JOYSTICK_X = 0.145f
    const val JOYSTICK_Y = 0.72f
    const val JOYSTICK_UP_Y = 0.50f
    const val DOOR_TO_KEY_MS = 2800L
    const val RETRY_TO_KEY_MS = 500L
    const val AFTER_KEY_TAP_WAIT_MS = 900L
    const val LOOP_COOLDOWN_MS = 450L

    // Khung combo mẫu tạm thời (đã gắn sẵn nút HOLD cho Trọng kích chờ video thực tế)
    fun getCombo(team: ResinTeam): List<ResinAction> = when (team) {
        ResinTeam.MAVUIKA -> listOf(
            ResinAction("Slot 1", BotButton.SLOT_1, 320L),
            ResinAction("E", BotButton.SKILL_E, 450L),
            ResinAction("Q", BotButton.BURST_Q, 500L, type = ResinActionType.CHECK_BURST_Q, burstWaitMs = 1550L),
            ResinAction("Slot 2", BotButton.SLOT_2, 320L),
            ResinAction("E", BotButton.SKILL_E, 450L),
            ResinAction("Q", BotButton.BURST_Q, 500L, type = ResinActionType.CHECK_BURST_Q, burstWaitMs = 1550L),
            ResinAction("Slot 3", BotButton.SLOT_3, 320L),
            ResinAction("E", BotButton.SKILL_E, 450L),
            ResinAction("Q", BotButton.BURST_Q, 500L, type = ResinActionType.CHECK_BURST_Q, burstWaitMs = 1700L),
            ResinAction("Trọng kích", BotButton.ATTACK, 350L, holdMs = 1800L, type = ResinActionType.HOLD)
        )

        ResinTeam.FLINS -> listOf(
            ResinAction("Slot 1", BotButton.SLOT_1, 320L),
            ResinAction("E", BotButton.SKILL_E, 450L),
            ResinAction("Q", BotButton.BURST_Q, 500L, type = ResinActionType.CHECK_BURST_Q, burstWaitMs = 1550L),
            ResinAction("Slot 2", BotButton.SLOT_2, 320L),
            ResinAction("E", BotButton.SKILL_E, 450L),
            ResinAction("Q", BotButton.BURST_Q, 500L, type = ResinActionType.CHECK_BURST_Q, burstWaitMs = 1550L),
            ResinAction("Slot 3", BotButton.SLOT_3, 320L),
            ResinAction("E", BotButton.SKILL_E, 450L),
            ResinAction("Q", BotButton.BURST_Q, 500L, type = ResinActionType.CHECK_BURST_Q, burstWaitMs = 1600L),
            ResinAction("Đánh 1", BotButton.ATTACK, 400L),
            ResinAction("Đánh 2", BotButton.ATTACK, 400L),
            ResinAction("Đánh 3", BotButton.ATTACK, 450L)
        )
    }
}