package com.genshin.bot

enum class ResinTeam(val displayName: String) {
    MAVUIKA("Mavuika"),
    FLINS("Flins")
}

enum class ResinActionType {
    TAP,
    HOLD,
    CHECK_BURST_Q,
    /** Chờ thuần (không chạm), dùng cho combo tùy biến. */
    WAIT,
    /** Chạm nút Lướt (tọa độ riêng, không nằm trong 9 nút). */
    DASH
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
    val fallbackWaitMs: Long = 300L,
    /** Nhân vật đang đứng sân (1..4) khi thực hiện bước này; 0 = chưa xác định. */
    val slot: Int = 0
)

/** Một combo sẵn sàng chạy (preset hoặc tùy biến), đã gắn nhân vật cho từng bước. */
data class ResinPlan(
    val key: String,
    val displayName: String,
    val steps: List<ResinAction>
)

object ResinDomainConfig {
    const val FIRST_GUIDE_MESSAGE =
        "Tự vào bí cảnh trước rồi mới bật bot. Bot sẽ tự chạy tới chìa, mở khiêu chiến và xoay combo."

    const val NOTICE_MESSAGE =
        "Bot chỉ mở chìa và đánh quái, không tự nhận thưởng để tránh dùng sai nhựa."

    fun getNoticeForTeam(team: ResinTeam): String {
        val hint = when (team) {
            ResinTeam.MAVUIKA -> "Đội hình: #1 Mavuika -> #2 Xilonen -> #3 Citlali -> #4 Bennett."
            ResinTeam.FLINS -> "Đội hình: #1 Flins -> #2 Ineffa -> #3 Sucrose -> #4 Aino."
        }
        return "$NOTICE_MESSAGE\n$hint"
    }

    const val DISMISS_POPUP_X = 0.50f
    const val DISMISS_POPUP_Y = 0.22f
    const val JOYSTICK_DRAG_UP_PCT = 0.22f
    const val DOOR_TO_KEY_MS = 1850L
    const val RETRY_TO_KEY_MS = 480L
    const val AFTER_KEY_TAP_WAIT_MS = 950L
    const val LOOP_COOLDOWN_MS = 380L

    /**
     * Nút đổi nhân vật: S1..S3 là 3 nhân vật đang ngoài sân theo thứ tự tăng dần.
     * Trả về null nếu target trùng active hoặc ngoài 1..4.
     */
    fun slotButtonFor(active: Int, target: Int): BotButton? {
        if (target !in 1..4 || active !in 1..4 || target == active) return null
        val offField = (1..4).filter { it != active }
        return when (offField.indexOf(target)) {
            0 -> BotButton.SLOT_1
            1 -> BotButton.SLOT_2
            else -> BotButton.SLOT_3
        }
    }

    /** Nhân vật đứng sân sau khi bấm nút đổi [button] từ [active]. */
    fun nextActiveSlot(active: Int, button: BotButton): Int {
        val safeActive = active.coerceIn(1, 4)
        val offField = (1..4).filter { it != safeActive }
        return when (button) {
            BotButton.SLOT_1 -> offField[0]
            BotButton.SLOT_2 -> offField[1]
            BotButton.SLOT_3 -> offField[2]
            else -> safeActive
        }
    }

    /** Gắn nhân vật đứng sân cho từng bước (bắt đầu từ #1) để soi Q theo mẫu đã học. */
    fun withSlots(steps: List<ResinAction>, startActive: Int = 1): List<ResinAction> {
        var active = startActive.coerceIn(1, 4)
        return steps.map { step ->
            active = nextActiveSlot(active, step.button)
            if (step.slot in 1..4) step else step.copy(slot = active)
        }
    }

    fun presetPlan(team: ResinTeam): ResinPlan =
        ResinPlan("preset:${team.name}", team.displayName, withSlots(getCombo(team)))

    fun computeJoystickDragTarget(jx: Float, jy: Float): Pair<Float, Float> {
        val (safeX, safeY) = ButtonCoordsStore.normalizeCoord(
            jx,
            jy,
            BotButton.JOYSTICK.defaultX,
            BotButton.JOYSTICK.defaultY
        )
        val endY = (safeY - JOYSTICK_DRAG_UP_PCT).coerceAtLeast(0.05f)
        return safeX to endY
    }

    fun getCombo(team: ResinTeam): List<ResinAction> = when (team) {
        // #1 Mavuika (E) -> #2 Xilonen (E, N3) -> #4 Bennett (E, Q) -> #3 Citlali (E, Q) -> #1 Mavuika (Q, giữ Trọng kích)
        ResinTeam.MAVUIKA -> listOf(
            // #1 Mavuika: E tạo vòng Hỏa
            ResinAction("Mavuika E", BotButton.SKILL_E, 520L),

            // #1 Mavuika -> S1 = #2 Xilonen: E + N3 kích giảm kháng & Chiến Ý
            ResinAction("Sang Xilonen", BotButton.SLOT_1, 380L),
            ResinAction("Xilonen E", BotButton.SKILL_E, 550L),
            ResinAction("Xilonen N1", BotButton.ATTACK, 320L),
            ResinAction("Xilonen N2", BotButton.ATTACK, 340L),
            ResinAction("Xilonen N3", BotButton.ATTACK, 360L),

            // #2 Xilonen -> S3 = #4 Bennett: E + Q (soi Q nếu đang bật capture)
            ResinAction("Sang Bennett", BotButton.SLOT_3, 380L),
            ResinAction("Bennett E", BotButton.SKILL_E, 580L),
            ResinAction(
                name = "Bennett Q",
                button = BotButton.BURST_Q,
                delayMs = 1550L,
                type = ResinActionType.CHECK_BURST_Q,
                burstWaitMs = 1550L,
                fallbackWaitMs = 280L
            ),

            // #4 Bennett -> S3 = #3 Citlali: E + Q (soi Q nếu đang bật capture)
            ResinAction("Sang Citlali", BotButton.SLOT_3, 380L),
            ResinAction("Citlali E", BotButton.SKILL_E, 620L),
            ResinAction(
                name = "Citlali Q",
                button = BotButton.BURST_Q,
                delayMs = 1800L,
                type = ResinActionType.CHECK_BURST_Q,
                burstWaitMs = 1800L,
                fallbackWaitMs = 280L
            ),

            // #3 Citlali -> S1 = quay về #1 Mavuika: Q + 3 nhịp giữ Trọng kích (~7s)
            ResinAction("Về Mavuika", BotButton.SLOT_1, 380L),
            ResinAction("Mavuika Q", BotButton.BURST_Q, 2000L),
            ResinAction("Mavuika Trọng kích 1", BotButton.ATTACK, 200L, holdMs = 2600L, type = ResinActionType.HOLD),
            ResinAction("Mavuika Trọng kích 2", BotButton.ATTACK, 200L, holdMs = 2600L, type = ResinActionType.HOLD),
            ResinAction("Mavuika Trọng kích 3", BotButton.ATTACK, 300L, holdMs = 1800L, type = ResinActionType.HOLD)
        )

        // #1 Flins -> #2 Ineffa (E, Q) -> #4 Aino (E, Q) -> #3 Sucrose (E) -> #1 Flins (E1, E2, Q1, đánh thường, E3, Q2)
        ResinTeam.FLINS -> listOf(
            // #1 Flins -> S1 = #2 Ineffa: E + Q
            ResinAction("Sang Ineffa", BotButton.SLOT_1, 380L),
            ResinAction("Ineffa E", BotButton.SKILL_E, 600L),
            ResinAction(
                name = "Ineffa Q",
                button = BotButton.BURST_Q,
                delayMs = 1750L,
                type = ResinActionType.CHECK_BURST_Q,
                burstWaitMs = 1750L,
                fallbackWaitMs = 280L
            ),

            // #2 Ineffa -> S3 = #4 Aino: E + Q
            ResinAction("Sang Aino", BotButton.SLOT_3, 380L),
            ResinAction("Aino E", BotButton.SKILL_E, 600L),
            ResinAction(
                name = "Aino Q",
                button = BotButton.BURST_Q,
                delayMs = 1550L,
                type = ResinActionType.CHECK_BURST_Q,
                burstWaitMs = 1550L,
                fallbackWaitMs = 280L
            ),

            // #4 Aino -> S3 = #3 Sucrose: E
            ResinAction("Sang Sucrose", BotButton.SLOT_3, 380L),
            ResinAction("Sucrose E", BotButton.SKILL_E, 720L),

            // #3 Sucrose -> S1 = quay về #1 Flins: E1, E2, Q1, đánh thường, E3, Q2
            ResinAction("Về Flins", BotButton.SLOT_1, 360L),
            ResinAction("Flins E1", BotButton.SKILL_E, 420L),
            ResinAction("Flins E2", BotButton.SKILL_E, 480L),
            ResinAction("Flins Q1", BotButton.BURST_Q, 1150L),

            // Đánh thường chờ hồi E3 (~6s)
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

            // E3 + Q2 + kết thúc
            ResinAction("Flins E3", BotButton.SKILL_E, 480L),
            ResinAction("Flins Q2", BotButton.BURST_Q, 1150L),
            ResinAction("Flins đánh cuối 1", BotButton.ATTACK, 350L),
            ResinAction("Flins đánh cuối 2", BotButton.ATTACK, 350L),
            ResinAction("Flins đánh cuối 3", BotButton.ATTACK, 350L)
        )
    }
}
