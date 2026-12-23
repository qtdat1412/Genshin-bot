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
    val jitterMs: Long = 60L,
    val type: ResinActionType = ResinActionType.TAP,
    val burstWaitMs: Long = 1600L,
    val fallbackButton: BotButton = BotButton.ATTACK,
    val fallbackWaitMs: Long = 320L
)

object ResinDomainConfig {
    const val FIRST_GUIDE_MESSAGE =
        "Người chơi vui lòng tự đến bí cảnh cần khiêu chiến, sau đó vào khiêu chiến trước khi bật bot."

    const val NOTICE_MESSAGE =
        "Chỉ thực hiện mở chìa, đánh quái và người chơi tự xả nhựa để tránh bot sử dụng sai nhựa.\n" +
            "Cảm ơn bạn đã chú ý, đây chỉ là bản thử nghiệm."

    fun getNoticeForTeam(team: ResinTeam): String {
        val hint = when (team) {
            ResinTeam.FLINS -> "\nĐội hình chuẩn: #1 Flins (đứng sân sẵn) • #2 Ineffa • #3 Sucrose • #4 Aino."
            ResinTeam.MAVUIKA -> "\nĐội hình chuẩn: #1 Mavuika (đứng sân sẵn) • #2 Xilonen • #3 Citlali • #4 Bennett."
        }
        return NOTICE_MESSAGE + hint
    }

    const val DISMISS_POPUP_X = 0.50f
    const val DISMISS_POPUP_Y = 0.22f
    const val JOYSTICK_DRAG_UP_PCT = 0.22f
    const val DOOR_TO_KEY_MS = 1850L
    const val RETRY_TO_KEY_MS = 480L
    const val AFTER_KEY_TAP_WAIT_MS = 950L
    const val LOOP_COOLDOWN_MS = 380L

    fun getCombo(team: ResinTeam): List<ResinAction> = when (team) {
        // Thứ tự đội: #1 Mavuika (đứng sân sẵn) -> #2 Xilonen -> #4 Bennett -> #3 Citlali -> #1 Mavuika
        ResinTeam.MAVUIKA -> listOf(
            // #1 Mavuika: E tạo vòng Hỏa
            ResinAction("Mavuika E", BotButton.SKILL_E, 520L),

            // #1 Mavuika -> S1 = #2 Xilonen: E + 3 nhát thường kích giảm kháng & Chiến Ý
            ResinAction("Sang Xilonen", BotButton.SLOT_1, 380L),
            ResinAction("Xilonen E", BotButton.SKILL_E, 550L),
            ResinAction("Xilonen N1", BotButton.ATTACK, 320L),
            ResinAction("Xilonen N2", BotButton.ATTACK, 340L),
            ResinAction("Xilonen N3", BotButton.ATTACK, 360L),

            // #2 Xilonen -> S3 = #4 Bennett: E + Q (bấm thẳng Q)
            ResinAction("Sang Bennett", BotButton.SLOT_3, 380L),
            ResinAction("Bennett E", BotButton.SKILL_E, 580L),
            ResinAction("Bennett Q", BotButton.BURST_Q, 1550L),

            // #4 Bennett -> S3 = #3 Citlali: E + Q (bấm thẳng Q lấy ấn Băng)
            ResinAction("Sang Citlali", BotButton.SLOT_3, 380L),
            ResinAction("Citlali E", BotButton.SKILL_E, 620L),
            ResinAction("Citlali Q", BotButton.BURST_Q, 1750L),

            // #3 Citlali -> S1 = quay về #1 Mavuika: Q + 3 nhịp giữ Trọng kích xoay xe (~7s)
            ResinAction("Về Mavuika", BotButton.SLOT_1, 380L),
            ResinAction("Mavuika Q", BotButton.BURST_Q, 1950L),
            ResinAction("Mavuika Donut 1", BotButton.ATTACK, 200L, holdMs = 2600L, type = ResinActionType.HOLD),
            ResinAction("Mavuika Donut 2", BotButton.ATTACK, 200L, holdMs = 2600L, type = ResinActionType.HOLD),
            ResinAction("Mavuika Donut 3", BotButton.ATTACK, 300L, holdMs = 1800L, type = ResinActionType.HOLD)
        )

        // Thứ tự đội: #1 Flins (đứng sân sẵn) -> #2 Ineffa -> #4 Aino -> #3 Sucrose -> #1 Flins
        ResinTeam.FLINS -> listOf(
            // #1 Flins -> S1 = #2 Ineffa
            ResinAction("Sang Ineffa", BotButton.SLOT_1, 380L),
            ResinAction("Ineffa E", BotButton.SKILL_E, 600L),
            ResinAction("Ineffa Q", BotButton.BURST_Q, 550L, type = ResinActionType.CHECK_BURST_Q, burstWaitMs = 1750L, fallbackWaitMs = 300L),

            // #2 Ineffa -> S3 = #4 Aino
            ResinAction("Sang Aino", BotButton.SLOT_3, 380L),
            ResinAction("Aino E", BotButton.SKILL_E, 600L),
            ResinAction("Aino Q", BotButton.BURST_Q, 550L, type = ResinActionType.CHECK_BURST_Q, burstWaitMs = 1550L, fallbackWaitMs = 300L),

            // #4 Aino -> S3 = #3 Sucrose
            ResinAction("Sang Sucrose", BotButton.SLOT_3, 380L),
            ResinAction("Sucrose E", BotButton.SKILL_E, 720L),

            // #3 Sucrose -> S1 = quay về #1 Flins (khép kín vòng)
            ResinAction("Về Flins", BotButton.SLOT_1, 360L),
            ResinAction("Flins E1 (Cường hóa)", BotButton.SKILL_E, 420L),
            ResinAction("Flins E2 (Đột kích 1)", BotButton.SKILL_E, 480L),
            ResinAction("Flins Q nhỏ 1", BotButton.BURST_Q, 1150L),

            // Đánh thường chờ hồi E đặc biệt (~6s)
            ResinAction("Flins đánh 1", BotButton.ATTACK, 360L),
            ResinAction("Flins đánh 2", BotButton.ATTACK, 360L),
            ResinAction("Flins đánh 3", BotButton.ATTACK, 360L),
            ResinAction("Flins đánh 4", BotButton.ATTACK, 370L),
            ResinAction("Flins đánh 5", BotButton.ATTACK, 370L),
            ResinAction("Flins đánh 6", BotButton.ATTACK, 370L),
            ResinAction("Flins đánh 7", BotButton.ATTACK, 370L),
            ResinAction("Flins đánh 8", BotButton.ATTACK, 370L),
            ResinAction("Flins đánh 9", BotButton.ATTACK, 370L),
            ResinAction("Flins đánh 10", BotButton.ATTACK, 370L),

            // Lần E đặc biệt + Q nhỏ thứ 2
            ResinAction("Flins E3 (Đột kích 2)", BotButton.SKILL_E, 480L),
            ResinAction("Flins Q nhỏ 2", BotButton.BURST_Q, 1150L),
            ResinAction("Flins đánh cuối 1", BotButton.ATTACK, 350L),
            ResinAction("Flins đánh cuối 2", BotButton.ATTACK, 350L),
            ResinAction("Flins đánh cuối 3", BotButton.ATTACK, 350L)
        )
    }
}