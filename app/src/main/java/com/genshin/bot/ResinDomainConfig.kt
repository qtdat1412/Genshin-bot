package com.genshin.bot

enum class ResinTeam(val displayName: String) {
    MAVUIKA("Mavuika"),
    FLINS("Flins")
}

enum class ResinActionType {
    TAP,
    CHECK_BURST_Q
}

data class ResinAction(
    val name: String,
    val xPct: Float,
    val yPct: Float,
    val delayMs: Long,
    val jitterMs: Long = 80L,
    val type: ResinActionType = ResinActionType.TAP,
    val burstWaitMs: Long = 1600L,
    val fallbackAttackX: Float = ResinDomainConfig.ATTACK_X,
    val fallbackAttackY: Float = ResinDomainConfig.ATTACK_Y,
    val fallbackWaitMs: Long = 350L
)

object ResinDomainConfig {
    const val FIRST_GUIDE_MESSAGE =
        "Người chơi vui lòng tự đến bí cảnh cần khiêu chiến, sau đó vào khiêu chiến trước khi bật bot."

    const val NOTICE_MESSAGE =
        "Chỉ thực hiện mở chìa, đánh quái và người chơi tự xả nhựa để tránh bot sử dụng sai nhựa.\n" +
            "Cảm ơn bạn đã chú ý, đây chỉ là bản thử nghiệm."

    // Tọa độ mở chìa (chỉnh lại theo máy thực tế nếu lệch)
    const val JOYSTICK_X = 0.145f
    const val JOYSTICK_Y = 0.72f
    const val JOYSTICK_UP_Y = 0.50f
    const val DOOR_TO_KEY_MS = 3200L
    const val RETRY_TO_KEY_MS = 650L
    const val INTERACT_X = 0.73f
    const val INTERACT_Y = 0.52f
    const val AFTER_KEY_TAP_WAIT_MS = 900L

    // Tọa độ nút đánh & chiêu mẫu (E/Q/Slot là mốc tạm chờ video combo của bạn)
    const val ATTACK_X = 0.795f
    const val ATTACK_Y = 0.77f
    const val SKILL_E_X = 0.725f
    const val SKILL_E_Y = 0.87f
    const val BURST_Q_X = 0.68f
    const val BURST_Q_Y = 0.86f
    const val SLOT_1_X = 0.89f
    const val SLOT_1_Y = 0.25f
    const val SLOT_2_X = 0.89f
    const val SLOT_2_Y = 0.35f
    const val SLOT_3_X = 0.89f
    const val SLOT_3_Y = 0.45f

    const val LOOP_COOLDOWN_MS = 450L

    fun getCombo(team: ResinTeam): List<ResinAction> = when (team) {
        ResinTeam.MAVUIKA -> listOf(
            ResinAction("Slot 1", SLOT_1_X, SLOT_1_Y, 320L),
            ResinAction("E", SKILL_E_X, SKILL_E_Y, 450L),
            ResinAction("Q", BURST_Q_X, BURST_Q_Y, 500L, type = ResinActionType.CHECK_BURST_Q, burstWaitMs = 1550L),
            ResinAction("Slot 2", SLOT_2_X, SLOT_2_Y, 320L),
            ResinAction("E", SKILL_E_X, SKILL_E_Y, 450L),
            ResinAction("Q", BURST_Q_X, BURST_Q_Y, 500L, type = ResinActionType.CHECK_BURST_Q, burstWaitMs = 1550L),
            ResinAction("Slot 3", SLOT_3_X, SLOT_3_Y, 320L),
            ResinAction("E", SKILL_E_X, SKILL_E_Y, 450L),
            ResinAction("Q", BURST_Q_X, BURST_Q_Y, 500L, type = ResinActionType.CHECK_BURST_Q, burstWaitMs = 1700L),
            ResinAction("Đánh 1", ATTACK_X, ATTACK_Y, 420L),
            ResinAction("Đánh 2", ATTACK_X, ATTACK_Y, 420L),
            ResinAction("Đánh 3", ATTACK_X, ATTACK_Y, 480L)
        )

        ResinTeam.FLINS -> listOf(
            ResinAction("Slot 1", SLOT_1_X, SLOT_1_Y, 320L),
            ResinAction("E", SKILL_E_X, SKILL_E_Y, 450L),
            ResinAction("Q", BURST_Q_X, BURST_Q_Y, 500L, type = ResinActionType.CHECK_BURST_Q, burstWaitMs = 1550L),
            ResinAction("Slot 2", SLOT_2_X, SLOT_2_Y, 320L),
            ResinAction("E", SKILL_E_X, SKILL_E_Y, 450L),
            ResinAction("Q", BURST_Q_X, BURST_Q_Y, 500L, type = ResinActionType.CHECK_BURST_Q, burstWaitMs = 1550L),
            ResinAction("Slot 3", SLOT_3_X, SLOT_3_Y, 320L),
            ResinAction("E", SKILL_E_X, SKILL_E_Y, 450L),
            ResinAction("Q", BURST_Q_X, BURST_Q_Y, 500L, type = ResinActionType.CHECK_BURST_Q, burstWaitMs = 1600L),
            ResinAction("Đánh 1", ATTACK_X, ATTACK_Y, 400L),
            ResinAction("Đánh 2", ATTACK_X, ATTACK_Y, 400L),
            ResinAction("Đánh 3", ATTACK_X, ATTACK_Y, 450L)
        )
    }
}