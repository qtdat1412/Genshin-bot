package com.genshin.bot

import android.content.Context
import android.content.SharedPreferences

enum class CustomStageAction(
    val code: String,
    val label: String,
    val defaultDurationMs: Long
) {
    SKILL_E("E", "E", 500L),
    BURST_Q("Q", "Q", 1_600L),
    E_THEN_Q("EQ", "E -> Q", 600L),
    Q_THEN_E("QE", "Q -> E", 600L),
    E_PLUS_2NA("E2NA", "E + 2NA", 450L),
    Q_PLUS_HOLD_CA("QCA", "Q + Giữ CA", 2_400L),
    NORMAL_ATTACK_ONLY("NA", "Chỉ Đánh thường", 420L);

    fun next(): CustomStageAction {
        val list = entries
        return list[(ordinal + 1) % list.size]
    }

    companion object {
        fun fromCode(raw: String?): CustomStageAction? {
            val clean = raw?.trim()?.uppercase() ?: return null
            return entries.firstOrNull { it.code.equals(clean, ignoreCase = true) || it.name.equals(clean, ignoreCase = true) }
        }
    }
}

data class CustomTeamStage(
    val slot: Int,
    val action: CustomStageAction,
    val durationMs: Long = action.defaultDurationMs
) {
    fun sanitized(): CustomTeamStage {
        val safeSlot = slot.coerceIn(1, 4)
        val safeDuration = when (action) {
            CustomStageAction.Q_PLUS_HOLD_CA -> durationMs.coerceIn(MIN_HOLD_CA_MS, MAX_HOLD_CA_MS)
            else -> durationMs.coerceIn(MIN_STAGE_DELAY_MS, MAX_STAGE_DELAY_MS)
        }
        return CustomTeamStage(safeSlot, action, safeDuration)
    }

    fun shortSummary(): String {
        val durLabel = if (action == CustomStageAction.Q_PLUS_HOLD_CA) "${durationMs}ms CA" else "${durationMs}ms"
        return "Ô$slot ${action.label} ($durLabel)"
    }

    fun encode(): String {
        val s = sanitized()
        return "${s.slot}:${s.action.code}:${s.durationMs}"
    }

    companion object {
        const val MIN_STAGE_DELAY_MS = 350L
        const val MAX_STAGE_DELAY_MS = 3_000L
        const val MIN_HOLD_CA_MS = 1_200L
        const val MAX_HOLD_CA_MS = 6_000L

        fun decode(token: String): CustomTeamStage? {
            val parts = token.trim().split(':')
            if (parts.size < 2) return null
            val slot = parts[0].toIntOrNull() ?: return null
            if (slot !in 1..4) return null
            val act = CustomStageAction.fromCode(parts[1]) ?: return null
            val dur = parts.getOrNull(2)?.toLongOrNull() ?: act.defaultDurationMs
            return CustomTeamStage(slot, act, dur).sanitized()
        }
    }
}

/**
 * Preset đội hình thứ 3 (`Tự chỉnh 4 Slot`):
 * - Tối đa 5 chặng, mỗi chặng chọn Slot 1..4 + kiểu hành động + thời gian chờ/giữ gọn.
 * - Biên dịch trực tiếp sang [ResinPlan] tương thích 100% với [MobilePartySlotMapper], `Soi Q` và Đôi Mắt.
 */
data class CustomTeamRotationConfig(
    val stages: List<CustomTeamStage> = DEFAULT_STAGES
) {
    fun sanitized(): CustomTeamRotationConfig {
        val clean = stages
            .take(MAX_STAGES)
            .map { it.sanitized() }
        return copy(stages = clean)
    }

    fun encode(): String = sanitized().stages.joinToString("|") { it.encode() }

    fun summaryLine(): String {
        val s = sanitized().stages
        if (s.isEmpty()) return "Trống (dùng fallback an toàn)"
        return s.joinToString(" -> ") { "Ô${it.slot} ${it.action.label}" }
    }

    /**
     * Biên dịch sang chuỗi bước [ResinAction] chuẩn của [ComboExecutionEngine]:
     * - Tự động sinh lệnh đổi nhân vật theo [MobilePartySlotMapper] (3 ô dự bị trên mobile).
     * - Mọi bước Q dùng [ResinActionType.CHECK_BURST_Q] để tương thích 100% với Soi Q.
     * - Chạy qua [ResinDomainConfig.enforceAnimationLocks] đảm bảo delay đổi Slot >= 360ms,
     *   delay thoát E trước Soi Q >= 350ms, delay Q an toàn.
     * - Danh sách rỗng không bao giờ crash (sinh 1 bước Đánh thường an toàn tại Slot 1).
     */
    fun compileToPlan(displayName: String = PRESET_DISPLAY_NAME): ResinPlan {
        val cleanStages = sanitized().stages
        if (cleanStages.isEmpty()) {
            val safeFallback = listOf(
                ResinAction(
                    name = "Tự chỉnh NA",
                    button = BotButton.ATTACK,
                    delayMs = 450L,
                    slot = 1,
                    actorName = "Ô1",
                    shortToken = "NA"
                )
            )
            return ResinPlan(
                key = PLAN_KEY,
                displayName = displayName,
                steps = ResinDomainConfig.enforceAnimationLocks(ResinDomainConfig.withSlots(safeFallback, startActive = 1)),
                startActiveSlot = 1
            )
        }

        val startSlot = cleanStages.first().slot.coerceIn(1, 4)
        var activeSlot = startSlot
        val out = ArrayList<ResinAction>(cleanStages.size * 4)

        fun appendSwitchIfNeeded(targetSlot: Int) {
            val target = targetSlot.coerceIn(1, 4)
            if (target == activeSlot) return
            val uiBtn = MobilePartySlotMapper.slotButtonFor(activeSlot, target) ?: return
            out += ResinAction(
                name = "Đổi Ô$target",
                button = uiBtn,
                delayMs = SWITCH_DELAY_MS,
                slot = target,
                actorName = "Ô$target",
                shortToken = "Đổi"
            )
            activeSlot = target
        }

        cleanStages.forEachIndexed { idx, stage ->
            appendSwitchIfNeeded(stage.slot)
            val actor = "Ô$activeSlot"
            val tag = "#${idx + 1} $actor"
            val waitMs = stage.durationMs

            when (stage.action) {
                CustomStageAction.SKILL_E -> {
                    out += ResinAction(
                        name = "$tag E",
                        button = BotButton.SKILL_E,
                        delayMs = waitMs,
                        slot = activeSlot,
                        actorName = actor,
                        shortToken = "E"
                    )
                }

                CustomStageAction.BURST_Q -> {
                    val qWait = waitMs.coerceAtLeast(DEFAULT_Q_WAIT_MS)
                    out += ResinAction(
                        name = "$tag Q",
                        button = BotButton.BURST_Q,
                        delayMs = qWait,
                        type = ResinActionType.TAP,
                        burstWaitMs = qWait,
                        slot = activeSlot,
                        actorName = actor,
                        shortToken = "Q"
                    )
                }

                CustomStageAction.E_THEN_Q -> {
                    val eExitMs = waitMs.coerceAtLeast(ResinDomainConfig.MIN_POST_SKILL_E_BEFORE_Q_MS)
                    val groupId = "custom_eq_$idx"
                    out += ResinAction(
                        name = "$tag E",
                        button = BotButton.SKILL_E,
                        delayMs = eExitMs,
                        slot = activeSlot,
                        actorName = actor,
                        shortToken = "E",
                        atomicGroupId = groupId
                    )
                    out += ResinAction(
                        name = "$tag Q",
                        button = BotButton.BURST_Q,
                        delayMs = DEFAULT_Q_WAIT_MS,
                        type = ResinActionType.TAP,
                        burstWaitMs = DEFAULT_Q_WAIT_MS,
                        slot = activeSlot,
                        actorName = actor,
                        shortToken = "Q",
                        atomicGroupId = groupId
                    )
                }

                CustomStageAction.Q_THEN_E -> {
                    val groupId = "custom_qe_$idx"
                    out += ResinAction(
                        name = "$tag Q",
                        button = BotButton.BURST_Q,
                        delayMs = DEFAULT_Q_WAIT_MS,
                        type = ResinActionType.TAP,
                        burstWaitMs = DEFAULT_Q_WAIT_MS,
                        slot = activeSlot,
                        actorName = actor,
                        shortToken = "Q",
                        atomicGroupId = groupId
                    )
                    out += ResinAction(
                        name = "$tag E",
                        button = BotButton.SKILL_E,
                        delayMs = waitMs,
                        slot = activeSlot,
                        actorName = actor,
                        shortToken = "E",
                        atomicGroupId = groupId
                    )
                }

                CustomStageAction.E_PLUS_2NA -> {
                    out += ResinAction(
                        name = "$tag E",
                        button = BotButton.SKILL_E,
                        delayMs = waitMs,
                        slot = activeSlot,
                        actorName = actor,
                        shortToken = "E"
                    )
                    out += ResinAction("$tag N1", BotButton.ATTACK, NA_STEP_DELAY_MS, slot = activeSlot, actorName = actor, shortToken = "NA")
                    out += ResinAction("$tag N2", BotButton.ATTACK, NA_STEP_DELAY_MS, slot = activeSlot, actorName = actor, shortToken = "NA")
                }

                CustomStageAction.Q_PLUS_HOLD_CA -> {
                    val groupId = "custom_qca_$idx"
                    out += ResinAction(
                        name = "$tag Q",
                        button = BotButton.BURST_Q,
                        delayMs = DEFAULT_Q_WAIT_MS,
                        type = ResinActionType.TAP,
                        burstWaitMs = DEFAULT_Q_WAIT_MS,
                        slot = activeSlot,
                        actorName = actor,
                        shortToken = "Q",
                        atomicGroupId = groupId
                    )
                    out += ResinAction(
                        name = "$tag Giữ CA",
                        button = BotButton.ATTACK,
                        delayMs = POST_CA_RECOVERY_MS,
                        type = ResinActionType.HOLD,
                        holdMs = waitMs.coerceIn(CustomTeamStage.MIN_HOLD_CA_MS, CustomTeamStage.MAX_HOLD_CA_MS),
                        slot = activeSlot,
                        actorName = actor,
                        shortToken = "CA"
                    )
                }

                CustomStageAction.NORMAL_ATTACK_ONLY -> {
                    out += ResinAction("$tag N1", BotButton.ATTACK, waitMs, slot = activeSlot, actorName = actor, shortToken = "NA")
                    out += ResinAction("$tag N2", BotButton.ATTACK, waitMs, slot = activeSlot, actorName = actor, shortToken = "NA")
                    out += ResinAction("$tag N3", BotButton.ATTACK, waitMs, slot = activeSlot, actorName = actor, shortToken = "NA")
                }
            }
        }

        val locked = ResinDomainConfig.enforceAnimationLocks(
            ResinDomainConfig.withSlots(out, startActive = startSlot)
        )
        return ResinPlan(
            key = PLAN_KEY,
            displayName = displayName,
            steps = locked,
            startActiveSlot = startSlot
        )
    }

    companion object {
        const val MAX_STAGES = 5
        const val PLAN_KEY = "preset:CUSTOM_TEAM_4SLOT"
        const val PRESET_DISPLAY_NAME = "Tự chỉnh"
        const val SWITCH_DELAY_MS = 380L
        const val DEFAULT_Q_WAIT_MS = 2_100L
        const val NA_STEP_DELAY_MS = 380L
        const val POST_CA_RECOVERY_MS = 650L

        /** Mẫu mặc định sẵn dùng ngay: Slot 1 E -> Slot 2 E+Q -> Slot 3 E+Q -> Slot 4 E+Q -> Slot 1 Q+CA. */
        val DEFAULT_STAGES: List<CustomTeamStage> = listOf(
            CustomTeamStage(1, CustomStageAction.SKILL_E, 500L),
            CustomTeamStage(2, CustomStageAction.E_THEN_Q, 600L),
            CustomTeamStage(3, CustomStageAction.E_THEN_Q, 600L),
            CustomTeamStage(4, CustomStageAction.E_THEN_Q, 600L),
            CustomTeamStage(1, CustomStageAction.Q_PLUS_HOLD_CA, 2_400L)
        )

        val DEFAULT = CustomTeamRotationConfig(DEFAULT_STAGES)

        fun decode(raw: String?): CustomTeamRotationConfig {
            if (raw.isNullOrBlank()) return DEFAULT
            val parsed = raw.split('|')
                .mapNotNull { CustomTeamStage.decode(it) }
                .take(MAX_STAGES)
            return if (parsed.isEmpty()) DEFAULT else CustomTeamRotationConfig(parsed)
        }
    }
}

object CustomTeamRotationStore {
    private const val PREFS_NAME = "genshin_bot_overlay"
    const val KEY_ENCODED_STAGES = "custom_team_preset_stages_v1"
    const val KEY_USE_CUSTOM_TEAM = "use_custom_team_preset_v1"

    fun loadFrom(prefs: SharedPreferences): CustomTeamRotationConfig {
        val raw = SafePrefs.getStringSafe(prefs, KEY_ENCODED_STAGES, null)
        return CustomTeamRotationConfig.decode(raw)
    }

    fun isSelectedFrom(prefs: SharedPreferences): Boolean =
        SafePrefs.getBooleanSafe(prefs, KEY_USE_CUSTOM_TEAM, false)

    fun load(context: Context): CustomTeamRotationConfig = runCatching {
        loadFrom(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    }.getOrDefault(CustomTeamRotationConfig.DEFAULT)

    fun isSelected(context: Context): Boolean = runCatching {
        isSelectedFrom(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    }.getOrDefault(false)

    fun save(context: Context, config: CustomTeamRotationConfig) {
        val encoded = config.sanitized().encode()
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ENCODED_STAGES, encoded)
                .apply()
        }
    }

    fun saveSelected(context: Context, selected: Boolean) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_USE_CUSTOM_TEAM, selected)
                .apply()
        }
    }
}
