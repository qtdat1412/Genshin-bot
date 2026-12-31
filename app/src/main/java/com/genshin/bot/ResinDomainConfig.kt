package com.genshin.bot

import android.content.Context
import android.content.SharedPreferences

enum class ResinTeam(val displayName: String, val roleNames: List<String>) {
    MAVUIKA("Mavuika", listOf("Mavuika", "Xilonen", "Bennett", "Citlali")),
    FLINS("Flins", listOf("Flins", "Ineffa", "Sucrose", "Aino"))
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

/** Chế độ nhận thưởng cuối trận tại Cổ Thụ Hóa Thạch (Petrified Tree) trong Bí Cảnh. */
enum class DomainClaimMode(val code: String, val label: String, val shortLabel: String) {
    MANUAL("MANUAL", "Thủ công (không tự xả nhựa)", "Thủ công"),
    ORIGINAL("ORIGINAL", "Nhựa Nguyên Chất", "Nguyên Chất"),
    CONDENSED("CONDENSED", "Nhựa Cô Đặc", "Cô Đặc"),
    FRAGILE("FRAGILE", "Nhựa Dễ Vỡ", "Dễ Vỡ"),
    TRANSIENT("TRANSIENT", "Nhựa Khoảnh Khắc", "Khoảnh Khắc");

    companion object {
        val CONDENSED_40: DomainClaimMode get() = CONDENSED
        val ORIGINAL_20: DomainClaimMode get() = ORIGINAL

        fun fromCode(raw: String?): DomainClaimMode {
            val clean = raw?.trim() ?: return MANUAL
            return when {
                clean.equals("CONDENSED_40", ignoreCase = true) -> CONDENSED
                clean.equals("ORIGINAL_20", ignoreCase = true) -> ORIGINAL
                else -> DomainClaimMode.entries.firstOrNull { it.code.equals(clean, ignoreCase = true) } ?: MANUAL
            }
        }
    }
}

/**
 * Chuỗi ưu tiên tự chuyển loại nhựa an toàn khi loại chính đã hết trên bảng Cổ Thụ.
 * Tuyệt đối không bao giờ tự động thêm Nhựa Dễ Vỡ (FRAGILE) vào chuỗi fallback.
 */
enum class ResinCascadePreset(
    val code: String,
    val label: String,
    val fallbackOrder: List<DomainClaimMode>
) {
    CONDENSED_TO_ORIGINAL(
        code = "CONDENSED_TO_ORIGINAL",
        label = "Cô Đặc -> Nguyên Chất",
        fallbackOrder = listOf(DomainClaimMode.CONDENSED, DomainClaimMode.ORIGINAL)
    ),
    TRANSIENT_CONDENSED_ORIGINAL(
        code = "TRANSIENT_CONDENSED_ORIGINAL",
        label = "Khoảnh Khắc -> Cô Đặc -> Nguyên Chất",
        fallbackOrder = listOf(
            DomainClaimMode.TRANSIENT,
            DomainClaimMode.CONDENSED,
            DomainClaimMode.ORIGINAL
        )
    );

    companion object {
        fun fromCode(raw: String?): ResinCascadePreset {
            val clean = raw?.trim() ?: return CONDENSED_TO_ORIGINAL
            return entries.firstOrNull { it.code.equals(clean, ignoreCase = true) }
                ?: CONDENSED_TO_ORIGINAL
        }
    }
}

// MobilePartySlotMapper được tách sang MobilePartySlotMapper.kt để quản lý ánh xạ 3 ô dự bị và timing đổi nhân vật Mobile.

/**
 * Ánh xạ vị trí ô 1..4 trong game cho 4 thành viên của 1 team (luôn là hoán vị hợp lệ của 1,2,3,4).
 * Ví dụ Mavuika mặc định: [1, 2, 3, 4] tương ứng (Mavuika=Ô1, Xilonen=Ô2, Bennett=Ô3, Citlali=Ô4).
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

/** Cấu hình thực chiến cho Bí cảnh (tự tắt Địa Mạch, di chuyển chìa, tự xả 4 loại nhựa, Đôi mắt Full Auto, ánh xạ ô 1-4). */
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
    val flinsSlotMapping: TeamSlotMapping = TeamSlotMapping.DEFAULT,
    val rewardAnimWaitMs: Long = ResinDomainConfig.REWARD_ANIM_WAIT_MS,
    val runFromGateOnStart: Boolean = true,
    val comboOnlyInPlace: Boolean = false,
    val visionModeEnabled: Boolean = false,
    val maxVisionRuns: Int = DEFAULT_MAX_VISION_RUNS,
    val menuScale: Float = DEFAULT_MENU_SCALE,
    val autoResinCascadeEnabled: Boolean = false,
    val resinCascadePreset: ResinCascadePreset = ResinCascadePreset.CONDENSED_TO_ORIGINAL,
    val switchDelayOffsetMs: Long = MobilePartySlotMapper.DEFAULT_SWAP_OFFSET_MS
) {
    val gateRunDurationMs: Long get() = doorWalkToKeyMs
    val retryRunDurationMs: Long get() = retryWalkToKeyMs

    fun sanitized(): DomainFarmConfig = DomainFarmConfig(
        autoDismissLeyLineDisorder = autoDismissLeyLineDisorder,
        doorWalkToKeyMs = doorWalkToKeyMs.coerceIn(MIN_WALK_MS, MAX_WALK_MS),
        retryWalkToKeyMs = retryWalkToKeyMs.coerceIn(MIN_WALK_MS, MAX_WALK_MS),
        walkToTreeMs = walkToTreeMs.coerceIn(MIN_WALK_MS, MAX_WALK_MS),
        claimMode = claimMode,
        combatRotationsPerRun = combatRotationsPerRun.coerceIn(MIN_ROTATIONS_PER_RUN, MAX_ROTATIONS_PER_RUN),
        bypassBurstColorCheck = true,
        mavuikaSpinHoldMs = mavuikaSpinHoldMs.coerceIn(MIN_SPIN_HOLD_MS, MAX_SPIN_HOLD_MS),
        mavuikaSlotMapping = mavuikaSlotMapping.sanitized(),
        flinsSlotMapping = flinsSlotMapping.sanitized(),
        rewardAnimWaitMs = rewardAnimWaitMs.coerceIn(MIN_REWARD_WAIT_MS, MAX_REWARD_WAIT_MS),
        runFromGateOnStart = runFromGateOnStart,
        comboOnlyInPlace = comboOnlyInPlace,
        visionModeEnabled = visionModeEnabled,
        maxVisionRuns = maxVisionRuns.coerceIn(MIN_VISION_RUNS, MAX_VISION_RUNS),
        menuScale = clampMenuScale(menuScale),
        autoResinCascadeEnabled = autoResinCascadeEnabled,
        resinCascadePreset = resinCascadePreset,
        switchDelayOffsetMs = MobilePartySlotMapper.clampSwapOffsetMs(switchDelayOffsetMs)
    )

    /**
     * Trả về danh sách loại nhựa được phép thử trên bảng Cổ Thụ theo cấu hình hiện tại.
     * - MANUAL -> rỗng.
     * - Chỉ áp dụng tự chuyển tầng khi `visionModeEnabled == true` và `autoResinCascadeEnabled == true`.
     * - Không bao giờ thêm FRAGILE vào chuỗi fallback (chỉ thử FRAGILE nếu người dùng chọn làm loại chính).
     */
    fun resolveClaimCandidates(): List<DomainClaimMode> {
        if (claimMode == DomainClaimMode.MANUAL) return emptyList()
        if (!visionModeEnabled || !autoResinCascadeEnabled) return listOf(claimMode)
        val out = ArrayList<DomainClaimMode>(4)
        out.add(claimMode)
        for (fallback in resinCascadePreset.fallbackOrder) {
            if (fallback != DomainClaimMode.FRAGILE &&
                fallback != DomainClaimMode.MANUAL &&
                fallback !in out
            ) {
                out.add(fallback)
            }
        }
        return out
    }

    /** Khi người dùng chưa học bất kỳ mẫu màu Q nào, mặc định BẬT bỏ qua soi màu Q để không làm gãy combo. */
    fun withDefaultBypassWhenUnlearned(hasAnyLearnedQSample: Boolean): DomainFarmConfig =
        if (!hasAnyLearnedQSample && !bypassBurstColorCheck) copy(bypassBurstColorCheck = true) else this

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
        const val MIN_SPIN_HOLD_MS = 1_600L
        const val MAX_SPIN_HOLD_MS = 9_000L
        const val MIN_REWARD_WAIT_MS = 800L
        const val MAX_REWARD_WAIT_MS = 8_000L
        const val MIN_VISION_RUNS = 1
        const val MAX_VISION_RUNS = 99
        const val DEFAULT_MAX_VISION_RUNS = 5
        const val MIN_MENU_SCALE = 0.55f
        const val MAX_MENU_SCALE = 1.30f
        const val DEFAULT_MENU_SCALE = 1.0f
        val DEFAULT = DomainFarmConfig()

        fun clampMenuScale(raw: Float): Float =
            if (raw.isFinite()) raw.coerceIn(MIN_MENU_SCALE, MAX_MENU_SCALE) else DEFAULT_MENU_SCALE
    }
}

object DomainFarmStore {
    const val PREFS_NAME = "genshin_bot_domain_farm"
    const val KEY_AUTO_DISMISS_LEY_LINE = "auto_dismiss_ley_line_disorder"
    const val KEY_DOOR_WALK_MS = "door_walk_to_key_ms_v3"
    const val KEY_RETRY_WALK_MS = "retry_walk_to_key_ms_v3"
    const val KEY_TREE_WALK_MS = "walk_to_tree_ms"
    const val KEY_CLAIM_MODE = "domain_claim_mode"
    const val KEY_ROTATIONS_PER_RUN = "combat_rotations_per_run"
    const val KEY_BYPASS_BURST_CHECK = "bypass_burst_color_check"
    const val KEY_MAVUIKA_SPIN_MS = "mavuika_spin_hold_ms_v2"
    const val KEY_MAVUIKA_SLOTS = "mavuika_slot_mapping_v2"
    const val KEY_FLINS_SLOTS = "flins_slot_mapping_v2"
    const val KEY_REWARD_ANIM_WAIT_MS = "reward_anim_wait_ms_v2"
    const val KEY_RUN_FROM_GATE = "run_from_gate_on_start"
    const val KEY_COMBO_ONLY_IN_PLACE = "combo_only_in_place"
    const val KEY_VISION_MODE_ENABLED = "vision_mode_enabled"
    const val KEY_MAX_VISION_RUNS = "max_vision_runs"
    const val KEY_MENU_SCALE = "menu_scale"
    const val KEY_AUTO_RESIN_CASCADE = "auto_resin_cascade_enabled"
    const val KEY_RESIN_CASCADE_PRESET = "resin_cascade_preset"
    const val KEY_SWITCH_DELAY_OFFSET_MS = "switch_delay_offset_ms"

    fun loadFrom(prefs: SharedPreferences): DomainFarmConfig {
        val d = DomainFarmConfig.DEFAULT
        val autoDismiss = SafePrefs.getBooleanSafe(prefs, KEY_AUTO_DISMISS_LEY_LINE, d.autoDismissLeyLineDisorder)
        val doorMs = SafePrefs.getIntSafe(prefs, KEY_DOOR_WALK_MS, d.doorWalkToKeyMs.toInt()).toLong()
        val retryMs = SafePrefs.getIntSafe(prefs, KEY_RETRY_WALK_MS, d.retryWalkToKeyMs.toInt()).toLong()
        val treeMs = SafePrefs.getIntSafe(prefs, KEY_TREE_WALK_MS, d.walkToTreeMs.toInt()).toLong()
        val claim = DomainClaimMode.fromCode(SafePrefs.getStringSafe(prefs, KEY_CLAIM_MODE, d.claimMode.code))
        val rots = SafePrefs.getIntSafe(prefs, KEY_ROTATIONS_PER_RUN, d.combatRotationsPerRun)
        val spinMs = SafePrefs.getIntSafe(prefs, KEY_MAVUIKA_SPIN_MS, d.mavuikaSpinHoldMs.toInt()).toLong()
        val mavSlots = TeamSlotMapping.decode(SafePrefs.getStringSafe(prefs, KEY_MAVUIKA_SLOTS, null))
        val flinsSlots = TeamSlotMapping.decode(SafePrefs.getStringSafe(prefs, KEY_FLINS_SLOTS, null))
        val rewardWaitMs = SafePrefs.getIntSafe(prefs, KEY_REWARD_ANIM_WAIT_MS, d.rewardAnimWaitMs.toInt()).toLong()
        val runFromGate = SafePrefs.getBooleanSafe(prefs, KEY_RUN_FROM_GATE, d.runFromGateOnStart)
        val comboOnly = SafePrefs.getBooleanSafe(prefs, KEY_COMBO_ONLY_IN_PLACE, d.comboOnlyInPlace)
        val visionEnabled = SafePrefs.getBooleanSafe(prefs, KEY_VISION_MODE_ENABLED, d.visionModeEnabled)
        val maxVisionRuns = SafePrefs.getIntSafe(prefs, KEY_MAX_VISION_RUNS, d.maxVisionRuns)
        val menuScale = SafePrefs.getFloatSafe(prefs, KEY_MENU_SCALE, d.menuScale)
        val autoCascade = SafePrefs.getBooleanSafe(prefs, KEY_AUTO_RESIN_CASCADE, d.autoResinCascadeEnabled)
        val cascadePreset = ResinCascadePreset.fromCode(
            SafePrefs.getStringSafe(prefs, KEY_RESIN_CASCADE_PRESET, d.resinCascadePreset.code)
        )
        val switchOffsetMs = SafePrefs.getIntSafe(prefs, KEY_SWITCH_DELAY_OFFSET_MS, d.switchDelayOffsetMs.toInt()).toLong()
        return DomainFarmConfig(
            autoDismissLeyLineDisorder = autoDismiss,
            doorWalkToKeyMs = doorMs,
            retryWalkToKeyMs = retryMs,
            walkToTreeMs = treeMs,
            claimMode = claim,
            combatRotationsPerRun = rots,
            bypassBurstColorCheck = true,
            mavuikaSpinHoldMs = spinMs,
            mavuikaSlotMapping = mavSlots,
            flinsSlotMapping = flinsSlots,
            rewardAnimWaitMs = rewardWaitMs,
            runFromGateOnStart = runFromGate,
            comboOnlyInPlace = comboOnly,
            visionModeEnabled = visionEnabled,
            maxVisionRuns = maxVisionRuns,
            menuScale = menuScale,
            autoResinCascadeEnabled = autoCascade,
            resinCascadePreset = cascadePreset,
            switchDelayOffsetMs = switchOffsetMs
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
                .putBoolean(KEY_BYPASS_BURST_CHECK, true)
                .putInt(KEY_MAVUIKA_SPIN_MS, c.mavuikaSpinHoldMs.toInt())
                .putString(KEY_MAVUIKA_SLOTS, c.mavuikaSlotMapping.encode())
                .putString(KEY_FLINS_SLOTS, c.flinsSlotMapping.encode())
                .putInt(KEY_REWARD_ANIM_WAIT_MS, c.rewardAnimWaitMs.toInt())
                .putBoolean(KEY_RUN_FROM_GATE, c.runFromGateOnStart)
                .putBoolean(KEY_COMBO_ONLY_IN_PLACE, c.comboOnlyInPlace)
                .putBoolean(KEY_VISION_MODE_ENABLED, c.visionModeEnabled)
                .putInt(KEY_MAX_VISION_RUNS, c.maxVisionRuns)
                .putFloat(KEY_MENU_SCALE, c.menuScale)
                .putBoolean(KEY_AUTO_RESIN_CASCADE, c.autoResinCascadeEnabled)
                .putString(KEY_RESIN_CASCADE_PRESET, c.resinCascadePreset.code)
                .putInt(KEY_SWITCH_DELAY_OFFSET_MS, c.switchDelayOffsetMs.toInt())
                .apply()
        }
    }
}

/**
 * Chuỗi thao tác vào Bí cảnh chuẩn trước vòng combo:
 * Thu gọn menu nổi (300ms) -> Chạm 2 lần tắt bảng Địa Mạch tại (50%, 20%) -> Chạy thẳng tới chìa
 * (1950ms từ cửa / 1500ms điểm hồi sinh; bỏ qua nếu bật "Chỉ đánh combo tại chỗ")
 * -> Bấm T.Tác mở chìa -> Chờ 700ms quái xuất hiện -> Bắt đầu combo.
 */
sealed class DomainEntryStep {
    data class CollapseOverlay(val settleAfterMs: Long) : DomainEntryStep()
    data class TapDismissLeyLine(val xPct: Float, val yPct: Float, val waitAfterMs: Long) : DomainEntryStep()
    data class PushJoystickToKey(val holdMs: Long) : DomainEntryStep()
    data class TapInteractKey(
        val settleBeforeTapMs: Long = ResinDomainConfig.KEY_PROMPT_SETTLE_MS,
        val waitMonstersSpawnMs: Long = ResinDomainConfig.AFTER_KEY_TAP_WAIT_MS
    ) : DomainEntryStep()
}

object DomainEntryPlanner {
    fun buildSteps(
        config: DomainFarmConfig,
        isFirstEntryFromDoor: Boolean = config.runFromGateOnStart,
        panelExpanded: Boolean = true,
        isRetryAfterClaim: Boolean = false
    ): List<DomainEntryStep> {
        val clean = config.sanitized()
        val list = ArrayList<DomainEntryStep>(5)
        if (panelExpanded) {
            list += DomainEntryStep.CollapseOverlay(
                settleAfterMs = ResinDomainConfig.PANEL_COLLAPSE_SETTLE_MS
            )
        }
        if (clean.comboOnlyInPlace) {
            return list
        }
        if (!isRetryAfterClaim && clean.autoDismissLeyLineDisorder) {
            for (tap in DomainMacroSteps.buildLeyLineDismissSteps()) {
                list += DomainEntryStep.TapDismissLeyLine(
                    xPct = tap.xPct,
                    yPct = tap.yPct,
                    waitAfterMs = tap.delayMs
                )
            }
        }
        val walkMs = if (!isRetryAfterClaim && isFirstEntryFromDoor) {
            clean.doorWalkToKeyMs
        } else {
            clean.retryWalkToKeyMs
        }
        if (walkMs > 0L) {
            list += DomainEntryStep.PushJoystickToKey(holdMs = walkMs)
        }
        list += DomainEntryStep.TapInteractKey(
            settleBeforeTapMs = ResinDomainConfig.KEY_PROMPT_SETTLE_MS,
            waitMonstersSpawnMs = ResinDomainConfig.AFTER_KEY_TAP_WAIT_MS
        )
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
            DomainClaimMode.MANUAL,
            DomainClaimMode.FRAGILE,
            DomainClaimMode.TRANSIENT -> return emptyList()
            DomainClaimMode.CONDENSED -> DomainExtraButton.CONDENSED_RESIN
            DomainClaimMode.ORIGINAL -> DomainExtraButton.ORIGINAL_RESIN
        }
        val list = ArrayList<DomainClaimStep>(4)
        list += DomainClaimStep.WalkToTree(
            holdMs = clean.walkToTreeMs,
            settleAfterMs = 260L
        )
        list += DomainClaimStep.TapInteractTree(waitPopupMs = ResinDomainConfig.CLAIM_POPUP_WAIT_MS)
        list += DomainClaimStep.TapResinChoice(
            extraButton = resinBtn,
            waitRewardAnimMs = clean.rewardAnimWaitMs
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
    /** true = Q nhịp nhanh (~850ms, VD Mini-Burst Flins); false = Q chuẩn 4 sao / 5 sao. */
    val isQuickBurst: Boolean = false,
    /** Tên nhân vật & ký hiệu ngắn để ghi mini-log dạng [Slot 1->4 | UI_3] Aino: E -> Q. */
    val actorName: String = "",
    val shortToken: String = "",
    /** true = Nộ 4 sao không zoom camera (~900-1050ms: Bennett, Aino, Sucrose). */
    val isFourStarBurst: Boolean = false,
    /** Nhóm bước nguyên tử: cờ `combatCompleteDetected` chỉ ngắt ở ranh giới sau khi xong cả nhóm. */
    val atomicGroupId: String? = null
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
    const val GATE_RUN_DURATION_MS = 1950L
    const val DOOR_TO_KEY_MS = GATE_RUN_DURATION_MS
    const val RETRY_RUN_DURATION_MS = 1500L
    const val RETRY_TO_KEY_MS = RETRY_RUN_DURATION_MS
    const val DEFAULT_WALK_TO_TREE_MS = 3200L
    const val KEY_PROMPT_SETTLE_MS = 180L
    const val AFTER_KEY_TAP_WAIT_MS = 700L
    const val CLAIM_POPUP_WAIT_MS = 1200L
    const val REWARD_ANIM_WAIT_MS = 2200L
    const val ARENA_RELOAD_WAIT_MS = 3500L
    const val LOOP_COOLDOWN_MS = 380L

    // Hằng số chống khóa hoạt ảnh (Animation Lock) & khóa cooldown đổi nhân vật Mobile
    const val FLINS_SWITCH_DELAY_MS = MobilePartySlotMapper.DEFAULT_SWAP_SETTLE_MS // 290ms (dải 260-320ms)
    const val MAVUIKA_SWITCH_DELAY_MS = 400L
    const val SWITCH_DELAY_MS = FLINS_SWITCH_DELAY_MS
    const val MIN_POST_SKILL_E_BEFORE_Q_MS = 350L
    const val MIN_POST_SWITCH_DELAY_MS = MobilePartySlotMapper.MIN_SWAP_SETTLE_MS // 260ms
    const val DOUBLE_SKILL_E_GAP_MS = 420L
    const val FLINS_INEFFA_E_EXIT_DELAY_MS = 720L // 290ms settle + 720ms E = 1010ms >= 1000ms swap CD
    const val FLINS_AINO_E_EXIT_DELAY_MS = 780L
    const val FLINS_AINO_Q_WAIT_MS = 450L
    const val FLINS_SUCROSE_E_EXIT_DELAY_MS = 550L
    const val FLINS_FOUR_STAR_BURST_WAIT_MS = 950L
    const val ATOMIC_GROUP_AINO_EQ = "flins_aino_eq"
    const val ATOMIC_GROUP_SUCROSE_EQ = "flins_sucrose_eq"
    const val ATOMIC_GROUP_FLINS_FIELD = "flins_on_field"
    const val FOUR_STAR_BURST_LOCK_MS = 900L
    const val FIVE_STAR_BURST_LOCK_MS = 2100L
    const val FULL_BURST_LOCK_MS = FIVE_STAR_BURST_LOCK_MS
    const val FULL_BURST_WAIT_MS = FIVE_STAR_BURST_LOCK_MS
    const val MINI_BURST_LOCK_MS = 850L
    const val QUICK_BURST_LOCK_MS = MINI_BURST_LOCK_MS
    const val QUICK_BURST_WAIT_MS = QUICK_BURST_LOCK_MS
    const val DEFAULT_MAVUIKA_SPIN_HOLD_MS = 5600L
    const val MIN_MAVUIKA_DUAL_HOLD_TOTAL_MS = 3200L
    const val MAVUIKA_FINISHER_GAP_MS = 620L
    const val MAVUIKA_POST_SPIN_RECOVERY_MS = 1600L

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

    fun minBurstLockMs(step: ResinAction, nextIsSwitch: Boolean): Long = when {
        step.atomicGroupId == ATOMIC_GROUP_AINO_EQ -> FLINS_AINO_Q_WAIT_MS
        step.isFourStarBurst -> FOUR_STAR_BURST_LOCK_MS
        step.isQuickBurst && !nextIsSwitch -> QUICK_BURST_LOCK_MS
        else -> FIVE_STAR_BURST_LOCK_MS
    }

    /**
     * Khóa an toàn chống game nuốt lệnh do animation lock:
     * - Sau mỗi bước đổi nhân vật (SLOT_1..3): chờ tối thiểu [MIN_POST_SWITCH_DELAY_MS] (260ms).
     * - Sau mỗi bước bấm Q: tôn trọng lock nguyên tử cụm Aino (450ms), Nộ 4 sao (900ms),
     *   Mini-Q đứng sân (850ms) và Nộ 5 sao (2100ms).
     */
    fun enforceAnimationLocks(steps: List<ResinAction>): List<ResinAction> {
        if (steps.isEmpty()) return steps
        return steps.mapIndexed { idx, step ->
            val nextStep = steps.getOrNull(idx + 1)
            val nextIsSwitch = nextStep?.let { MobilePartySlotMapper.isSwitchButton(it.button) } == true
            val nextIsBurst = nextStep?.button == BotButton.BURST_Q
            when {
                MobilePartySlotMapper.isSwitchButton(step.button) -> {
                    if (step.delayMs >= MIN_POST_SWITCH_DELAY_MS) step
                    else step.copy(delayMs = MIN_POST_SWITCH_DELAY_MS)
                }
                step.button == BotButton.SKILL_E && nextIsBurst -> {
                    if (step.delayMs >= MIN_POST_SKILL_E_BEFORE_Q_MS) step
                    else step.copy(delayMs = MIN_POST_SKILL_E_BEFORE_Q_MS)
                }
                step.button == BotButton.BURST_Q || step.type == ResinActionType.CHECK_BURST_Q -> {
                    val minQWait = minBurstLockMs(step, nextIsSwitch)
                    val safeDelay = step.delayMs.coerceAtLeast(minQWait)
                    val safeBurstWait = step.burstWaitMs.coerceAtLeast(minQWait)
                    if (safeDelay == step.delayMs && safeBurstWait == step.burstWaitMs && step.type == ResinActionType.TAP) {
                        step
                    } else {
                        step.copy(type = ResinActionType.TAP, delayMs = safeDelay, burstWaitMs = safeBurstWait)
                    }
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

        val teamSwitchDelayMs = when (team) {
            ResinTeam.MAVUIKA -> MAVUIKA_SWITCH_DELAY_MS
            ResinTeam.FLINS -> FLINS_SWITCH_DELAY_MS
        }

        fun switchToRole(roleIndex: Int, label: String, atomicGroupId: String? = null) {
            val targetSlot = m.slotForRole(roleIndex)
            val btn = MobilePartySlotMapper.slotButtonFor(active, targetSlot) ?: return
            active = targetSlot
            out += ResinAction(
                name = label,
                button = btn,
                delayMs = teamSwitchDelayMs,
                slot = active,
                actorName = team.roleNames[roleIndex],
                atomicGroupId = atomicGroupId
            )
        }

        when (team) {
            // Chuẩn KQM Mavuika Melt Android Mobile (switchDelayMs = 400L, chu kỳ ~18.5-19.5s khớp CD Nộ 18s):
            // 1=Mavuika E(450) -> 2=Xilonen E(420)+2NA(360,400) -> 3=Bennett E(850)+Q(1100)
            // -> 4=Citlali E(650)+Q(2100) -> 1=Mavuika Q(2350) + 2 nhịp HOLD_ATTACK dài (2800+2800) nhả Finisher Tan Chảy
            ResinTeam.MAVUIKA -> {
                val safeSpinMs = mavuikaSpinHoldMs.coerceIn(
                    DomainFarmConfig.MIN_SPIN_HOLD_MS,
                    DomainFarmConfig.MAX_SPIN_HOLD_MS
                )
                // 1. Slot 1 (Mavuika): Tap E bật vòng lửa nạp Chiến Ý -> chờ 450ms
                out += ResinAction("Mavuika E", BotButton.SKILL_E, 450L, slot = active, actorName = "Mavuika", shortToken = "E")

                // 2. Slot 2 (Xilonen): Đổi sang Slot 2 -> E (420ms) -> 2NA (đầy Dạ Hồn kích giảm kháng + bộ Cuộn Giấy)
                switchToRole(1, "Sang Xilonen")
                out += ResinAction("Xilonen E", BotButton.SKILL_E, 420L, slot = active, actorName = "Xilonen", shortToken = "E")
                out += ResinAction("Xilonen N1", BotButton.ATTACK, 360L, slot = active, actorName = "Xilonen", shortToken = "NA")
                out += ResinAction("Xilonen N2", BotButton.ATTACK, 400L, slot = active, actorName = "Xilonen", shortToken = "NA")

                // 3. Slot 3 (Bennett): Đổi sang Slot 3 -> E (850ms) -> Q (1100ms, bấm thẳng không Soi Q)
                switchToRole(2, "Sang Bennett")
                out += ResinAction("Bennett E", BotButton.SKILL_E, 850L, slot = active, actorName = "Bennett", shortToken = "E")
                out += ResinAction(
                    name = "Bennett Q",
                    button = BotButton.BURST_Q,
                    delayMs = 1100L,
                    type = ResinActionType.TAP,
                    burstWaitMs = 1100L,
                    slot = active,
                    actorName = "Bennett",
                    shortToken = "Q",
                    isFourStarBurst = true
                )

                // 4. Slot 4 (Citlali): Đổi sang Slot 4 -> E (650ms) -> Q (2100ms, bấm thẳng không Soi Q)
                switchToRole(3, "Sang Citlali")
                out += ResinAction("Citlali E", BotButton.SKILL_E, 650L, slot = active, actorName = "Citlali", shortToken = "E")
                out += ResinAction(
                    name = "Citlali Q",
                    button = BotButton.BURST_Q,
                    delayMs = FIVE_STAR_BURST_LOCK_MS,
                    type = ResinActionType.TAP,
                    burstWaitMs = FIVE_STAR_BURST_LOCK_MS,
                    slot = active,
                    actorName = "Citlali",
                    shortToken = "Q"
                )

                // 5. Slot 1 (Mavuika): Đổi sang Slot 1 -> Q (2350ms) -> HOLD_ATTACK liền mạch ra Finisher
                switchToRole(0, "Về Mavuika")
                out += ResinAction(
                    name = "Mavuika Q",
                    button = BotButton.BURST_Q,
                    delayMs = 2350L,
                    type = ResinActionType.TAP,
                    burstWaitMs = 2350L,
                    slot = active,
                    actorName = "Mavuika",
                    shortToken = "Q"
                )
                if (safeSpinMs >= MIN_MAVUIKA_DUAL_HOLD_TOTAL_MS) {
                    val firstHoldMs = safeSpinMs / 2L
                    val secondHoldMs = safeSpinMs - firstHoldMs
                    out += ResinAction(
                        name = "Mavuika Trọng kích 1",
                        button = BotButton.ATTACK,
                        delayMs = MAVUIKA_FINISHER_GAP_MS,
                        holdMs = firstHoldMs,
                        type = ResinActionType.HOLD,
                        slot = active,
                        actorName = "Mavuika",
                        shortToken = "CA"
                    )
                    out += ResinAction(
                        name = "Mavuika Trọng kích 2",
                        button = BotButton.ATTACK,
                        delayMs = MAVUIKA_POST_SPIN_RECOVERY_MS,
                        holdMs = secondHoldMs,
                        type = ResinActionType.HOLD,
                        slot = active,
                        actorName = "Mavuika",
                        shortToken = "CA"
                    )
                } else {
                    out += ResinAction(
                        name = "Mavuika Trọng kích",
                        button = BotButton.ATTACK,
                        delayMs = MAVUIKA_POST_SPIN_RECOVERY_MS,
                        holdMs = safeSpinMs,
                        type = ResinActionType.HOLD,
                        slot = active,
                        actorName = "Mavuika",
                        shortToken = "CA"
                    )
                }
            }

            // Mặc định Flins Lunar-Charged chuẩn Mobile swap cooldown >= 1000ms (1=Flins, 2=Ineffa, 3=Sucrose, 4=Aino):
            // 1) Ineffa: đổi (290ms) -> E (720ms) [tổng 1010ms >= 1000ms swap CD]
            // 2) Aino (khóa nguyên tử): đổi (290ms) -> E (780ms) -> Q (450ms) [tổng 1520ms >= 1000ms]
            // 3) Sucrose (khóa nguyên tử): đổi (290ms) -> E (550ms) -> Q (950ms)
            // 4) Flins (khóa nguyên tử đứng sân): đổi (290ms) -> E1 + 3NA + Q1 + E2 + 2NA + Q2 + 2NA
            ResinTeam.FLINS -> {
                // 1. Đổi sang Ineffa (roleIndex=1, mặc định Ô2): E (720ms đảm bảo swap CD >= 1000ms trước khi sang Aino)
                switchToRole(1, "Sang Ineffa")
                out += ResinAction(
                    name = "Ineffa E",
                    button = BotButton.SKILL_E,
                    delayMs = FLINS_INEFFA_E_EXIT_DELAY_MS,
                    slot = active,
                    actorName = "Ineffa",
                    shortToken = "E"
                )

                // 2. Cụm nguyên tử Aino (roleIndex=3, mặc định Ô4): Đổi -> chờ ổn định (290ms) -> E -> 780ms -> Q -> 450ms
                switchToRole(3, "Sang Aino", atomicGroupId = ATOMIC_GROUP_AINO_EQ)
                out += ResinAction(
                    name = "Aino E",
                    button = BotButton.SKILL_E,
                    delayMs = FLINS_AINO_E_EXIT_DELAY_MS,
                    slot = active,
                    actorName = "Aino",
                    shortToken = "E",
                    atomicGroupId = ATOMIC_GROUP_AINO_EQ
                )
                out += ResinAction(
                    name = "Aino Q",
                    button = BotButton.BURST_Q,
                    delayMs = FLINS_AINO_Q_WAIT_MS,
                    type = ResinActionType.TAP,
                    burstWaitMs = FLINS_AINO_Q_WAIT_MS,
                    slot = active,
                    actorName = "Aino",
                    shortToken = "Q",
                    isFourStarBurst = true,
                    atomicGroupId = ATOMIC_GROUP_AINO_EQ
                )

                // 3. Đổi sang Sucrose (roleIndex=2, mặc định Ô3): E (550ms) -> Q (950ms, bấm thẳng không Soi Q)
                switchToRole(2, "Sang Sucrose", atomicGroupId = ATOMIC_GROUP_SUCROSE_EQ)
                out += ResinAction(
                    name = "Sucrose E",
                    button = BotButton.SKILL_E,
                    delayMs = FLINS_SUCROSE_E_EXIT_DELAY_MS,
                    slot = active,
                    actorName = "Sucrose",
                    shortToken = "E",
                    atomicGroupId = ATOMIC_GROUP_SUCROSE_EQ
                )
                out += ResinAction(
                    name = "Sucrose Q",
                    button = BotButton.BURST_Q,
                    delayMs = FLINS_FOUR_STAR_BURST_WAIT_MS,
                    type = ResinActionType.TAP,
                    burstWaitMs = FLINS_FOUR_STAR_BURST_WAIT_MS,
                    slot = active,
                    actorName = "Sucrose",
                    shortToken = "Q",
                    isFourStarBurst = true,
                    atomicGroupId = ATOMIC_GROUP_SUCROSE_EQ
                )

                // 4. Chuỗi đứng sân nguyên tử Flins (roleIndex=0, mặc định Ô1):
                // E (350ms) + 3NA + Mini-Q (850ms) + E (350ms) + 2NA + Mini-Q (850ms) + 2NA
                switchToRole(0, "Về Flins", atomicGroupId = ATOMIC_GROUP_FLINS_FIELD)
                out += ResinAction("Flins E1", BotButton.SKILL_E, 350L, slot = active, actorName = "Flins", shortToken = "E", atomicGroupId = ATOMIC_GROUP_FLINS_FIELD)
                out += ResinAction("Flins N1", BotButton.ATTACK, 450L, slot = active, actorName = "Flins", shortToken = "NA", atomicGroupId = ATOMIC_GROUP_FLINS_FIELD)
                out += ResinAction("Flins N2", BotButton.ATTACK, 450L, slot = active, actorName = "Flins", shortToken = "NA", atomicGroupId = ATOMIC_GROUP_FLINS_FIELD)
                out += ResinAction("Flins N3", BotButton.ATTACK, 450L, slot = active, actorName = "Flins", shortToken = "NA", atomicGroupId = ATOMIC_GROUP_FLINS_FIELD)
                out += ResinAction(
                    name = "Flins Q1",
                    button = BotButton.BURST_Q,
                    delayMs = MINI_BURST_LOCK_MS,
                    type = ResinActionType.TAP,
                    burstWaitMs = MINI_BURST_LOCK_MS,
                    slot = active,
                    isQuickBurst = true,
                    actorName = "Flins",
                    shortToken = "Mini-Q",
                    atomicGroupId = ATOMIC_GROUP_FLINS_FIELD
                )
                out += ResinAction("Flins E2", BotButton.SKILL_E, 350L, slot = active, actorName = "Flins", shortToken = "E", atomicGroupId = ATOMIC_GROUP_FLINS_FIELD)
                out += ResinAction("Flins N4", BotButton.ATTACK, 450L, slot = active, actorName = "Flins", shortToken = "NA", atomicGroupId = ATOMIC_GROUP_FLINS_FIELD)
                out += ResinAction("Flins N5", BotButton.ATTACK, 450L, slot = active, actorName = "Flins", shortToken = "NA", atomicGroupId = ATOMIC_GROUP_FLINS_FIELD)
                out += ResinAction(
                    name = "Flins Q2",
                    button = BotButton.BURST_Q,
                    delayMs = MINI_BURST_LOCK_MS,
                    type = ResinActionType.TAP,
                    burstWaitMs = MINI_BURST_LOCK_MS,
                    slot = active,
                    isQuickBurst = true,
                    actorName = "Flins",
                    shortToken = "Mini-Q",
                    atomicGroupId = ATOMIC_GROUP_FLINS_FIELD
                )
                out += ResinAction("Flins N6", BotButton.ATTACK, 450L, slot = active, actorName = "Flins", shortToken = "NA", atomicGroupId = ATOMIC_GROUP_FLINS_FIELD)
                out += ResinAction("Flins N7", BotButton.ATTACK, 450L, slot = active, actorName = "Flins", shortToken = "NA", atomicGroupId = ATOMIC_GROUP_FLINS_FIELD)
            }
        }
        return enforceAnimationLocks(out)
    }
}
