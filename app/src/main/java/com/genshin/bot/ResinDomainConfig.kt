package com.genshin.bot

import android.content.Context
import android.content.SharedPreferences

enum class ResinTeam(val displayName: String, val roleNames: List<String>) {
    MAVUIKA("Mavuika", listOf("Mavuika", "Xilonen", "Citlali", "Bennett")),
    FLINS("Flins", listOf("Flins", "Aino", "Ineffa", "Sucrose"))
}

enum class ResinActionType {
    TAP,
    HOLD,
    CHECK_BURST_Q,
    /** Chờ thuần (không chạm), dùng cho combo tùy biến. */
    WAIT,
    /** Chạm nút Lướt (tọa độ riêng). */
    DASH
}

/** Chế độ nhận thưởng cuối trận tại Cây Cổ Thụ (Hoa Địa Mạch Bí cảnh). */
enum class DomainClaimMode(val code: String, val label: String, val shortLabel: String) {
    MANUAL("MANUAL", "Thủ công (không tự mở Cây)", "Thủ công"),
    CONDENSED_40("CONDENSED_40", "Nhựa Cô Đặc (40)", "Cô Đặc (40)"),
    ORIGINAL_20("ORIGINAL_20", "Nhựa Nguyên Chất (20)", "Thường (20)");

    companion object {
        fun fromCode(raw: String?): DomainClaimMode {
            val clean = raw?.trim() ?: return MANUAL
            return DomainClaimMode.entries.firstOrNull { it.code.equals(clean, ignoreCase = true) } ?: MANUAL
        }
    }
}

/**
 * Cơ chế đổi nhân vật 3 ô trên Genshin Impact Mobile:
 * Nhân vật đang đứng sân [activeSlot] (1..4) bị ẩn khỏi cột phải, chỉ hiện 3 ô dự bị:
 * - UI_1 ([BotButton.SLOT_1] - trên)
 * - UI_2 ([BotButton.SLOT_2] - giữa)
 * - UI_3 ([BotButton.SLOT_3] - dưới)
 * Khi đổi sang [targetSlot]:
 * - targetSlot == activeSlot: không bấm (null).
 * - targetSlot < activeSlot: bấm UI số targetSlot (1..3).
 * - targetSlot > activeSlot: bấm UI số targetSlot - 1 (1..3).
 */
object MobilePartySlotMapper {

    fun uiSlotIndex(activeSlot: Int, targetSlot: Int): Int? {
        if (activeSlot !in 1..4 || targetSlot !in 1..4 || targetSlot == activeSlot) return null
        return if (targetSlot < activeSlot) targetSlot else targetSlot - 1
    }

    fun buttonForUiIndex(uiIndex: Int): BotButton? = when (uiIndex) {
        1 -> BotButton.SLOT_1
        2 -> BotButton.SLOT_2
        3 -> BotButton.SLOT_3
        else -> null
    }

    fun slotButtonFor(activeSlot: Int, targetSlot: Int): BotButton? =
        uiSlotIndex(activeSlot, targetSlot)?.let { buttonForUiIndex(it) }

    fun isSwitchButton(button: BotButton): Boolean =
        button == BotButton.SLOT_1 || button == BotButton.SLOT_2 || button == BotButton.SLOT_3

    fun nextActiveSlot(activeSlot: Int, button: BotButton): Int {
        val safeActive = activeSlot.coerceIn(1, 4)
        val uiIdx = when (button) {
            BotButton.SLOT_1 -> 1
            BotButton.SLOT_2 -> 2
            BotButton.SLOT_3 -> 3
            else -> return safeActive
        }
        return if (uiIdx < safeActive) uiIdx else uiIdx + 1
    }
}

/**
 * Ánh xạ vị trí ô 1..4 trong game cho 4 thành viên của 1 team (luôn là hoán vị hợp lệ của 1,2,3,4).
 * Ví dụ Mavuika mặc định: [1, 2, 3, 4] tương ứng (Mavuika=Ô1, Xilonen=Ô2, Citlali=Ô3, Bennett=Ô4).
 */
data class TeamSlotMapping(
    val slots: List<Int> = DEFAULT_SLOTS
) {
    fun sanitized(): TeamSlotMapping {
        if (slots.size == 4 && slots.toSet() == DEFAULT_SLOT_SET) return this
        return DEFAULT
    }

    fun slotForRole(roleIndex: Int): Int =
        sanitized().slots[roleIndex.coerceIn(0, 3)]

    /** Đổi ô của thành viên [roleIndex] sang ô kế tiếp (1->2->3->4->1) và hoán vị với người đang giữ ô đó. */
    fun cycleRoleSlot(roleIndex: Int): TeamSlotMapping {
        if (roleIndex !in 0..3) return sanitized()
        val cur = sanitized().slots.toMutableList()
        val oldSlot = cur[roleIndex]
        val nextSlot = (oldSlot % 4) + 1
        val otherIdx = cur.indexOf(nextSlot)
        if (otherIdx >= 0) {
            cur[otherIdx] = oldSlot
        }
        cur[roleIndex] = nextSlot
        return TeamSlotMapping(cur)
    }

    fun withRoleAtSlot(roleIndex: Int, targetSlot: Int): TeamSlotMapping {
        if (roleIndex !in 0..3 || targetSlot !in 1..4) return sanitized()
        val cur = sanitized().slots.toMutableList()
        val oldSlot = cur[roleIndex]
        if (oldSlot == targetSlot) return TeamSlotMapping(cur)
        val otherIdx = cur.indexOf(targetSlot)
        if (otherIdx >= 0) {
            cur[otherIdx] = oldSlot
        }
        cur[roleIndex] = targetSlot
        return TeamSlotMapping(cur)
    }

    fun encode(): String = sanitized().slots.joinToString(",")

    companion object {
        val DEFAULT_SLOTS = listOf(1, 2, 3, 4)
        private val DEFAULT_SLOT_SET = setOf(1, 2, 3, 4)
        val DEFAULT = TeamSlotMapping(DEFAULT_SLOTS)

        fun decode(raw: String?): TeamSlotMapping {
            if (raw.isNullOrBlank()) return DEFAULT
            val parsed = raw.trim().split(',').mapNotNull { it.trim().toIntOrNull() }
            if (parsed.size != 4 || parsed.toSet() != DEFAULT_SLOT_SET) return DEFAULT
            return TeamSlotMapping(parsed)
        }
    }
}

/** Cấu hình thực chiến cho Bí cảnh (tự tắt Địa Mạch, di chuyển chìa, tự xả Nhựa Cô Đặc, ánh xạ ô 1-4, bỏ qua soi Q). */
data class DomainFarmConfig(
    val autoDismissLeyLineDisorder: Boolean = true,
    val doorWalkToKeyMs: Long = ResinDomainConfig.DOOR_TO_KEY_MS,
    val retryWalkToKeyMs: Long = ResinDomainConfig.RETRY_TO_KEY_MS,
    val walkToTreeMs: Long = ResinDomainConfig.DEFAULT_WALK_TO_TREE_MS,
    val claimMode: DomainClaimMode = DomainClaimMode.MANUAL,
    val combatRotationsPerRun: Int = DEFAULT_ROTATIONS_PER_RUN,
    val bypassBurstColorCheck: Boolean = true,
    val mavuikaSpinHoldMs: Long = ResinDomainConfig.DEFAULT_MAVUIKA_SPIN_HOLD_MS,
    val mavuikaSlotMapping: TeamSlotMapping = TeamSlotMapping.DEFAULT,
    val flinsSlotMapping: TeamSlotMapping = TeamSlotMapping.DEFAULT
) {
    fun sanitized(): DomainFarmConfig = DomainFarmConfig(
        autoDismissLeyLineDisorder = autoDismissLeyLineDisorder,
        doorWalkToKeyMs = doorWalkToKeyMs.coerceIn(MIN_WALK_MS, MAX_WALK_MS),
        retryWalkToKeyMs = retryWalkToKeyMs.coerceIn(MIN_WALK_MS, MAX_WALK_MS),
        walkToTreeMs = walkToTreeMs.coerceIn(MIN_WALK_MS, MAX_WALK_MS),
        claimMode = claimMode,
        combatRotationsPerRun = combatRotationsPerRun.coerceIn(MIN_ROTATIONS_PER_RUN, MAX_ROTATIONS_PER_RUN),
        bypassBurstColorCheck = bypassBurstColorCheck,
        mavuikaSpinHoldMs = mavuikaSpinHoldMs.coerceIn(MIN_SPIN_HOLD_MS, MAX_SPIN_HOLD_MS),
        mavuikaSlotMapping = mavuikaSlotMapping.sanitized(),
        flinsSlotMapping = flinsSlotMapping.sanitized()
    )

    fun mappingFor(team: ResinTeam): TeamSlotMapping = when (team) {
        ResinTeam.MAVUIKA -> mavuikaSlotMapping.sanitized()
        ResinTeam.FLINS -> flinsSlotMapping.sanitized()
    }

    fun withMapping(team: ResinTeam, mapping: TeamSlotMapping): DomainFarmConfig = when (team) {
        ResinTeam.MAVUIKA -> copy(mavuikaSlotMapping = mapping.sanitized())
        ResinTeam.FLINS -> copy(flinsSlotMapping = mapping.sanitized())
    }

    companion object {
        const val MIN_WALK_MS = 400L
        const val MAX_WALK_MS = 12_000L
        const val MIN_ROTATIONS_PER_RUN = 1
        const val MAX_ROTATIONS_PER_RUN = 10
        const val DEFAULT_ROTATIONS_PER_RUN = 2
        const val MIN_SPIN_HOLD_MS = 800L
        const val MAX_SPIN_HOLD_MS = 5_000L
        val DEFAULT = DomainFarmConfig()
    }
}

object DomainFarmStore {
    const val PREFS_NAME = "genshin_bot_domain_farm"
    const val KEY_AUTO_DISMISS_LEY_LINE = "auto_dismiss_ley_line_disorder"
    const val KEY_DOOR_WALK_MS = "door_walk_to_key_ms"
    const val KEY_RETRY_WALK_MS = "retry_walk_to_key_ms"
    const val KEY_TREE_WALK_MS = "walk_to_tree_ms"
    const val KEY_CLAIM_MODE = "domain_claim_mode"
    const val KEY_ROTATIONS_PER_RUN = "combat_rotations_per_run"
    const val KEY_BYPASS_BURST_CHECK = "bypass_burst_color_check"
    const val KEY_MAVUIKA_SPIN_MS = "mavuika_spin_hold_ms"
    const val KEY_MAVUIKA_SLOTS = "mavuika_slot_mapping"
    const val KEY_FLINS_SLOTS = "flins_slot_mapping"

    fun loadFrom(prefs: SharedPreferences): DomainFarmConfig {
        val d = DomainFarmConfig.DEFAULT
        val autoDismiss = SafePrefs.getBooleanSafe(prefs, KEY_AUTO_DISMISS_LEY_LINE, d.autoDismissLeyLineDisorder)
        val doorMs = SafePrefs.getIntSafe(prefs, KEY_DOOR_WALK_MS, d.doorWalkToKeyMs.toInt()).toLong()
        val retryMs = SafePrefs.getIntSafe(prefs, KEY_RETRY_WALK_MS, d.retryWalkToKeyMs.toInt()).toLong()
        val treeMs = SafePrefs.getIntSafe(prefs, KEY_TREE_WALK_MS, d.walkToTreeMs.toInt()).toLong()
        val claim = DomainClaimMode.fromCode(SafePrefs.getStringSafe(prefs, KEY_CLAIM_MODE, d.claimMode.code))
        val rots = SafePrefs.getIntSafe(prefs, KEY_ROTATIONS_PER_RUN, d.combatRotationsPerRun)
        val bypass = SafePrefs.getBooleanSafe(prefs, KEY_BYPASS_BURST_CHECK, d.bypassBurstColorCheck)
        val spinMs = SafePrefs.getIntSafe(prefs, KEY_MAVUIKA_SPIN_MS, d.mavuikaSpinHoldMs.toInt()).toLong()
        val mavSlots = TeamSlotMapping.decode(SafePrefs.getStringSafe(prefs, KEY_MAVUIKA_SLOTS, null))
        val flinsSlots = TeamSlotMapping.decode(SafePrefs.getStringSafe(prefs, KEY_FLINS_SLOTS, null))
        return DomainFarmConfig(
            autoDismissLeyLineDisorder = autoDismiss,
            doorWalkToKeyMs = doorMs,
            retryWalkToKeyMs = retryMs,
            walkToTreeMs = treeMs,
            claimMode = claim,
            combatRotationsPerRun = rots,
            bypassBurstColorCheck = bypass,
            mavuikaSpinHoldMs = spinMs,
            mavuikaSlotMapping = mavSlots,
            flinsSlotMapping = flinsSlots
        ).sanitized()
    }

    fun load(context: Context): DomainFarmConfig = runCatching {
        loadFrom(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    }.getOrDefault(DomainFarmConfig.DEFAULT)

    fun save(context: Context, config: DomainFarmConfig) {
        val c = config.sanitized()
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_AUTO_DISMISS_LEY_LINE, c.autoDismissLeyLineDisorder)
                .putInt(KEY_DOOR_WALK_MS, c.doorWalkToKeyMs.toInt())
                .putInt(KEY_RETRY_WALK_MS, c.retryWalkToKeyMs.toInt())
                .putInt(KEY_TREE_WALK_MS, c.walkToTreeMs.toInt())
                .putString(KEY_CLAIM_MODE, c.claimMode.code)
                .putInt(KEY_ROTATIONS_PER_RUN, c.combatRotationsPerRun)
                .putBoolean(KEY_BYPASS_BURST_CHECK, c.bypassBurstColorCheck)
                .putInt(KEY_MAVUIKA_SPIN_MS, c.mavuikaSpinHoldMs.toInt())
                .putString(KEY_MAVUIKA_SLOTS, c.mavuikaSlotMapping.encode())
                .putString(KEY_FLINS_SLOTS, c.flinsSlotMapping.encode())
                .apply()
        }
    }
}

/**
 * Chuỗi thao tác vào Bí cảnh trước khi mở chìa:
 * Thu gọn menu nổi (chờ 300ms) -> Chạm 2 lần tắt bảng Địa Mạch Bất Thường tại (50%, 20%) cách 350ms,
 * chờ 450ms -> Đẩy Joystick chạy tới chìa (4200ms lần đầu / 1800ms đánh lại).
 */
sealed class DomainEntryStep {
    data class CollapseOverlay(val settleAfterMs: Long) : DomainEntryStep()
    data class TapDismissLeyLine(val xPct: Float, val yPct: Float, val waitAfterMs: Long) : DomainEntryStep()
    data class PushJoystickToKey(val holdMs: Long) : DomainEntryStep()
}

object DomainEntryPlanner {
    fun buildSteps(
        config: DomainFarmConfig,
        isFirstEntryFromDoor: Boolean,
        panelExpanded: Boolean
    ): List<DomainEntryStep> {
        val clean = config.sanitized()
        val list = ArrayList<DomainEntryStep>(4)
        if (panelExpanded) {
            list += DomainEntryStep.CollapseOverlay(
                settleAfterMs = ResinDomainConfig.PANEL_COLLAPSE_SETTLE_MS
            )
        }
        if (isFirstEntryFromDoor && clean.autoDismissLeyLineDisorder) {
            list += DomainEntryStep.TapDismissLeyLine(
                xPct = ResinDomainConfig.DISMISS_POPUP_X,
                yPct = ResinDomainConfig.DISMISS_POPUP_Y,
                waitAfterMs = ResinDomainConfig.DISMISS_POPUP_TAP_GAP_MS
            )
            list += DomainEntryStep.TapDismissLeyLine(
                xPct = ResinDomainConfig.DISMISS_POPUP_X,
                yPct = ResinDomainConfig.DISMISS_POPUP_Y,
                waitAfterMs = ResinDomainConfig.DISMISS_POPUP_AFTER_WAIT_MS
            )
        }
        val walkMs = if (isFirstEntryFromDoor) clean.doorWalkToKeyMs else clean.retryWalkToKeyMs
        if (walkMs > 0L) {
            list += DomainEntryStep.PushJoystickToKey(holdMs = walkMs)
        }
        return list
    }
}

/** Chuỗi thao tác nhận thưởng cuối trận tại Cây Cổ Thụ & Khiêu chiến lại (thuần Kotlin để kiểm thử). */
sealed class DomainClaimStep {
    data class WalkToTree(val holdMs: Long, val settleAfterMs: Long) : DomainClaimStep()
    data class TapInteractTree(val waitPopupMs: Long) : DomainClaimStep()
    data class TapResinChoice(val extraButton: DomainExtraButton, val waitRewardAnimMs: Long) : DomainClaimStep()
    data class TapContinueChallenge(val waitArenaReloadMs: Long) : DomainClaimStep()
}

object DomainClaimPlanner {
    fun buildSteps(
        config: DomainFarmConfig,
        continueNextRun: Boolean
    ): List<DomainClaimStep> {
        val clean = config.sanitized()
        val resinBtn = when (clean.claimMode) {
            DomainClaimMode.MANUAL -> return emptyList()
            DomainClaimMode.CONDENSED_40 -> DomainExtraButton.CONDENSED_RESIN
            DomainClaimMode.ORIGINAL_20 -> DomainExtraButton.ORIGINAL_RESIN
        }
        val list = ArrayList<DomainClaimStep>(4)
        list += DomainClaimStep.WalkToTree(
            holdMs = clean.walkToTreeMs,
            settleAfterMs = 260L
        )
        list += DomainClaimStep.TapInteractTree(waitPopupMs = ResinDomainConfig.CLAIM_POPUP_WAIT_MS)
        list += DomainClaimStep.TapResinChoice(
            extraButton = resinBtn,
            waitRewardAnimMs = ResinDomainConfig.REWARD_ANIM_WAIT_MS
        )
        if (continueNextRun) {
            list += DomainClaimStep.TapContinueChallenge(
                waitArenaReloadMs = ResinDomainConfig.ARENA_RELOAD_WAIT_MS
            )
        }
        return list
    }
}

data class ResinAction(
    val name: String,
    val button: BotButton,
    val delayMs: Long,
    val holdMs: Long = 0L,
    val jitterMs: Long = 60L,
    val type: ResinActionType = ResinActionType.TAP,
    val burstWaitMs: Long = ResinDomainConfig.FULL_BURST_WAIT_MS,
    val fallbackButton: BotButton = BotButton.ATTACK,
    val fallbackWaitMs: Long = 300L,
    /** Nhân vật đang đứng sân (1..4) khi thực hiện bước này; 0 = tự suy ra từ startActiveSlot. */
    val slot: Int = 0,
    /** true = Q nhịp nhanh (~1000ms, VD Flins); false = Q hoạt ảnh dài (~2000ms). */
    val isQuickBurst: Boolean = false
)

/** Một combo sẵn sàng chạy (preset hoặc tùy biến), đã gắn nhân vật cho từng bước. */
data class ResinPlan(
    val key: String,
    val displayName: String,
    val steps: List<ResinAction>,
    val startActiveSlot: Int = 1
)

object ResinDomainConfig {
    const val FIRST_GUIDE_MESSAGE =
        "Tự vào bí cảnh trước rồi mới bật bot. Bot sẽ tự chạy tới chìa, mở khiêu chiến và xoay combo."

    const val NOTICE_MESSAGE =
        "Mặc định chế độ Nhận thưởng là Thủ công (an toàn); bật Cô Đặc (40) hoặc Thường (20) nếu muốn bot tự nhận thưởng & đánh lại."

    // Hằng số tắt bảng Địa Mạch Bất Thường, di chuyển & nhận thưởng Bí cảnh
    const val PANEL_COLLAPSE_SETTLE_MS = 300L
    const val DISMISS_POPUP_X = 0.50f
    const val DISMISS_POPUP_Y = 0.20f
    const val DISMISS_POPUP_TAP_COUNT = 2
    const val DISMISS_POPUP_TAP_GAP_MS = 350L
    const val DISMISS_POPUP_AFTER_WAIT_MS = 450L
    const val JOYSTICK_DRAG_UP_PCT = 0.22f
    const val DOOR_TO_KEY_MS = 4200L
    const val RETRY_TO_KEY_MS = 1800L
    const val DEFAULT_WALK_TO_TREE_MS = 3200L
    const val AFTER_KEY_TAP_WAIT_MS = 950L
    const val CLAIM_POPUP_WAIT_MS = 1200L
    const val REWARD_ANIM_WAIT_MS = 3800L
    const val ARENA_RELOAD_WAIT_MS = 3500L
    const val LOOP_COOLDOWN_MS = 380L

    // Hằng số chống khóa hoạt ảnh (Animation Lock)
    const val MIN_POST_SWITCH_DELAY_MS = 420L
    const val DOUBLE_SKILL_E_GAP_MS = 450L
    const val FULL_BURST_WAIT_MS = 2000L
    const val QUICK_BURST_WAIT_MS = 1000L
    const val DEFAULT_MAVUIKA_SPIN_HOLD_MS = 2600L

    fun getNoticeForTeam(
        team: ResinTeam,
        mapping: TeamSlotMapping = TeamSlotMapping.DEFAULT
    ): String {
        val m = mapping.sanitized()
        val roster = team.roleNames.mapIndexed { idx, role ->
            "Ô${m.slotForRole(idx)} $role"
        }.joinToString(" • ")
        return "$NOTICE_MESSAGE\nĐội hình: $roster."
    }

    fun slotButtonFor(active: Int, target: Int): BotButton? =
        MobilePartySlotMapper.slotButtonFor(active, target)

    fun nextActiveSlot(active: Int, button: BotButton): Int =
        MobilePartySlotMapper.nextActiveSlot(active, button)

    /** Gắn nhân vật đứng sân cho từng bước để soi Q theo đúng mẫu đã học. */
    fun withSlots(steps: List<ResinAction>, startActive: Int = 1): List<ResinAction> {
        var active = startActive.coerceIn(1, 4)
        return steps.map { step ->
            active = nextActiveSlot(active, step.button)
            if (step.slot in 1..4) step else step.copy(slot = active)
        }
    }

    /**
     * Khóa an toàn chống game nuốt lệnh do animation lock:
     * - Sau mỗi bước đổi nhân vật (SLOT_1..3): chờ tối thiểu [MIN_POST_SWITCH_DELAY_MS] (420ms).
     * - Sau mỗi bước bấm Q: chờ tối thiểu [QUICK_BURST_WAIT_MS] (1000ms), và nếu là Full Burst Q
     *   (hoặc ngay sau đó là bước đổi nhân vật) thì chờ tối thiểu [FULL_BURST_WAIT_MS] (2000ms).
     */
    fun enforceAnimationLocks(steps: List<ResinAction>): List<ResinAction> {
        if (steps.isEmpty()) return steps
        return steps.mapIndexed { idx, step ->
            val nextIsSwitch = steps.getOrNull(idx + 1)?.let { MobilePartySlotMapper.isSwitchButton(it.button) } == true
            when {
                MobilePartySlotMapper.isSwitchButton(step.button) -> {
                    if (step.delayMs >= MIN_POST_SWITCH_DELAY_MS) step
                    else step.copy(delayMs = MIN_POST_SWITCH_DELAY_MS)
                }
                step.button == BotButton.BURST_Q || step.type == ResinActionType.CHECK_BURST_Q -> {
                    val minQWait = if (step.isQuickBurst && !nextIsSwitch) {
                        QUICK_BURST_WAIT_MS
                    } else {
                        FULL_BURST_WAIT_MS
                    }
                    val safeDelay = step.delayMs.coerceAtLeast(minQWait)
                    val safeBurstWait = step.burstWaitMs.coerceAtLeast(minQWait)
                    if (safeDelay == step.delayMs && safeBurstWait == step.burstWaitMs) step
                    else step.copy(delayMs = safeDelay, burstWaitMs = safeBurstWait)
                }
                else -> step
            }
        }
    }

    fun presetPlan(
        team: ResinTeam,
        mapping: TeamSlotMapping = TeamSlotMapping.DEFAULT,
        mavuikaSpinHoldMs: Long = DEFAULT_MAVUIKA_SPIN_HOLD_MS
    ): ResinPlan {
        val m = mapping.sanitized()
        val startSlot = m.slotForRole(0)
        val combo = getCombo(team, m, mavuikaSpinHoldMs)
        return ResinPlan(
            key = "preset:${team.name}",
            displayName = team.displayName,
            steps = withSlots(combo, startActive = startSlot),
            startActiveSlot = startSlot
        )
    }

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

    fun getCombo(
        team: ResinTeam,
        mapping: TeamSlotMapping = TeamSlotMapping.DEFAULT,
        mavuikaSpinHoldMs: Long = DEFAULT_MAVUIKA_SPIN_HOLD_MS
    ): List<ResinAction> {
        val m = mapping.sanitized()
        val out = ArrayList<ResinAction>(24)
        var active = m.slotForRole(0)

        fun switchToRole(roleIndex: Int, label: String) {
            val targetSlot = m.slotForRole(roleIndex)
            val btn = MobilePartySlotMapper.slotButtonFor(active, targetSlot) ?: return
            active = targetSlot
            out += ResinAction(
                name = label,
                button = btn,
                delayMs = MIN_POST_SWITCH_DELAY_MS,
                slot = active
            )
        }

        when (team) {
            // Mặc định: Ô1=Mavuika -> Ô2=Xilonen -> Ô3=Citlali -> Ô4=Bennett -> Ô1=Mavuika
            ResinTeam.MAVUIKA -> {
                val safeSpinMs = mavuikaSpinHoldMs.coerceIn(
                    DomainFarmConfig.MIN_SPIN_HOLD_MS,
                    DomainFarmConfig.MAX_SPIN_HOLD_MS
                )
                // 1. Mavuika (đang đứng sân): chạm E
                out += ResinAction("Mavuika E", BotButton.SKILL_E, 520L, slot = active)

                // 2. Đổi Xilonen: chạm E -> Đánh thường x3
                switchToRole(1, "Sang Xilonen")
                out += ResinAction("Xilonen E", BotButton.SKILL_E, 520L, slot = active)
                out += ResinAction("Xilonen N1", BotButton.ATTACK, 320L, slot = active)
                out += ResinAction("Xilonen N2", BotButton.ATTACK, 320L, slot = active)
                out += ResinAction("Xilonen N3", BotButton.ATTACK, 360L, slot = active)

                // 3. Đổi Citlali: chạm E -> Q (full burst)
                switchToRole(2, "Sang Citlali")
                out += ResinAction("Citlali E", BotButton.SKILL_E, 580L, slot = active)
                out += ResinAction(
                    name = "Citlali Q",
                    button = BotButton.BURST_Q,
                    delayMs = FULL_BURST_WAIT_MS,
                    type = ResinActionType.CHECK_BURST_Q,
                    burstWaitMs = FULL_BURST_WAIT_MS,
                    fallbackWaitMs = 280L,
                    slot = active,
                    isQuickBurst = false
                )

                // 4. Đổi Bennett: chạm Q (full burst)
                switchToRole(3, "Sang Bennett")
                out += ResinAction(
                    name = "Bennett Q",
                    button = BotButton.BURST_Q,
                    delayMs = FULL_BURST_WAIT_MS,
                    type = ResinActionType.CHECK_BURST_Q,
                    burstWaitMs = FULL_BURST_WAIT_MS,
                    fallbackWaitMs = 280L,
                    slot = active,
                    isQuickBurst = false
                )

                // 5. Đổi Mavuika: chạm Q (full burst) -> Giữ trọng kích xoay 2 vòng
                switchToRole(0, "Về Mavuika")
                out += ResinAction(
                    name = "Mavuika Q",
                    button = BotButton.BURST_Q,
                    delayMs = FULL_BURST_WAIT_MS,
                    type = ResinActionType.CHECK_BURST_Q,
                    burstWaitMs = FULL_BURST_WAIT_MS,
                    fallbackWaitMs = 280L,
                    slot = active,
                    isQuickBurst = false
                )
                out += ResinAction(
                    name = "Mavuika Trọng kích",
                    button = BotButton.ATTACK,
                    delayMs = 320L,
                    holdMs = safeSpinMs,
                    type = ResinActionType.HOLD,
                    slot = active
                )
            }

            // Mặc định: Ô1=Flins -> Ô2=Aino -> Ô3=Ineffa -> Ô4=Sucrose -> Ô1=Flins
            ResinTeam.FLINS -> {
                // 1. Flins đứng sân ban đầu -> đổi ngay sang Aino: chạm E -> chờ 450ms -> chạm E lần 2 -> Q (full burst)
                switchToRole(1, "Sang Aino")
                out += ResinAction("Aino E1", BotButton.SKILL_E, DOUBLE_SKILL_E_GAP_MS, slot = active)
                out += ResinAction("Aino E2", BotButton.SKILL_E, 520L, slot = active)
                out += ResinAction(
                    name = "Aino Q",
                    button = BotButton.BURST_Q,
                    delayMs = FULL_BURST_WAIT_MS,
                    type = ResinActionType.CHECK_BURST_Q,
                    burstWaitMs = FULL_BURST_WAIT_MS,
                    fallbackWaitMs = 280L,
                    slot = active,
                    isQuickBurst = false
                )

                // 2. Đổi Ineffa: chạm E
                switchToRole(2, "Sang Ineffa")
                out += ResinAction("Ineffa E", BotButton.SKILL_E, 580L, slot = active)

                // 3. Đổi Sucrose: chạm E (khuếch tán) -> Q (full burst)
                switchToRole(3, "Sang Sucrose")
                out += ResinAction("Sucrose E", BotButton.SKILL_E, 620L, slot = active)
                out += ResinAction(
                    name = "Sucrose Q",
                    button = BotButton.BURST_Q,
                    delayMs = FULL_BURST_WAIT_MS,
                    type = ResinActionType.CHECK_BURST_Q,
                    burstWaitMs = FULL_BURST_WAIT_MS,
                    fallbackWaitMs = 280L,
                    slot = active,
                    isQuickBurst = false
                )

                // 4. Đổi Flins: E -> Đánh thường x3 -> Q (quick) -> E -> Đánh thường x2 -> Q (quick) -> Đánh thường x2
                switchToRole(0, "Về Flins")
                out += ResinAction("Flins E1", BotButton.SKILL_E, DOUBLE_SKILL_E_GAP_MS, slot = active)
                out += ResinAction("Flins N1", BotButton.ATTACK, 320L, slot = active)
                out += ResinAction("Flins N2", BotButton.ATTACK, 320L, slot = active)
                out += ResinAction("Flins N3", BotButton.ATTACK, 350L, slot = active)
                out += ResinAction(
                    name = "Flins Q1",
                    button = BotButton.BURST_Q,
                    delayMs = QUICK_BURST_WAIT_MS,
                    type = ResinActionType.CHECK_BURST_Q,
                    burstWaitMs = QUICK_BURST_WAIT_MS,
                    fallbackWaitMs = 260L,
                    slot = active,
                    isQuickBurst = true
                )
                out += ResinAction("Flins E2", BotButton.SKILL_E, DOUBLE_SKILL_E_GAP_MS, slot = active)
                out += ResinAction("Flins N4", BotButton.ATTACK, 320L, slot = active)
                out += ResinAction("Flins N5", BotButton.ATTACK, 350L, slot = active)
                out += ResinAction(
                    name = "Flins Q2",
                    button = BotButton.BURST_Q,
                    delayMs = QUICK_BURST_WAIT_MS,
                    type = ResinActionType.CHECK_BURST_Q,
                    burstWaitMs = QUICK_BURST_WAIT_MS,
                    fallbackWaitMs = 260L,
                    slot = active,
                    isQuickBurst = true
                )
                out += ResinAction("Flins N6", BotButton.ATTACK, 320L, slot = active)
                out += ResinAction("Flins N7", BotButton.ATTACK, 360L, slot = active)
            }
        }
        return enforceAnimationLocks(out)
    }
}
