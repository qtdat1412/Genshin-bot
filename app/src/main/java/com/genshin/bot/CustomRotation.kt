package com.genshin.bot

import android.content.Context
import android.content.SharedPreferences

/** Hành động cho 1 bước combo tùy biến. [param] mang nghĩa khác nhau tùy loại (xem [unit]). */
enum class RotationActionKind(
    val code: String,
    val label: String,
    val defaultParam: Int,
    val minParam: Int,
    val maxParam: Int,
    val stepSize: Int,
    val unit: String
) {
    TAP_E("E", "Chạm E", 550, 200, 3000, 50, "ms"),
    HOLD_E("HE", "Giữ E", 1000, 300, 5000, 100, "ms"),
    BURST_Q("Q", "Bấm Q", 2000, 800, 3500, 100, "ms"),
    QUICK_BURST_Q("QQ", "Q nhanh", 1000, 500, 2500, 100, "ms"),
    ATTACK_N("N", "Đánh thường", 3, 1, 20, 1, "phát"),
    HOLD_ATTACK("HA", "Giữ đánh", 2600, 300, 6000, 100, "ms"),
    DASH("D", "Lướt", 350, 150, 2000, 50, "ms"),
    WAIT("W", "Chờ", 500, 50, 10000, 50, "ms");

    fun clampParam(value: Int): Int = value.coerceIn(minParam, maxParam)

    fun next(): RotationActionKind =
        RotationActionKind.entries[(ordinal + 1) % RotationActionKind.entries.size]

    companion object {
        fun fromCode(code: String): RotationActionKind? =
            RotationActionKind.entries.firstOrNull { it.code == code }
    }
}

data class RotationStep(
    val slot: Int,
    val kind: RotationActionKind,
    val param: Int = kind.defaultParam
) {
    fun normalized(): RotationStep = RotationStep(slot.coerceIn(1, 4), kind, kind.clampParam(param))

    fun label(): String = "NV$slot · ${kind.label} $param${kind.unit}"
}

data class CustomRotation(
    val id: String,
    val name: String,
    val steps: List<RotationStep>
) {
    val isValid: Boolean
        get() = steps.size in CustomRotationStore.MIN_STEPS..CustomRotationStore.MAX_STEPS

    fun normalized(): CustomRotation = copy(
        name = CustomRotationStore.sanitizeName(name, "Combo"),
        steps = steps.take(CustomRotationStore.MAX_STEPS).map { it.normalized() }
    )

    fun withStepAdded(step: RotationStep = steps.lastOrNull()?.let { RotationStep(it.slot, RotationActionKind.TAP_E) }
        ?: RotationStep(1, RotationActionKind.TAP_E)): CustomRotation {
        if (steps.size >= CustomRotationStore.MAX_STEPS) return this
        return copy(steps = steps + step.normalized())
    }

    fun withStepRemoved(index: Int): CustomRotation {
        if (index !in steps.indices || steps.size <= CustomRotationStore.MIN_STEPS) return this
        return copy(steps = steps.filterIndexed { i, _ -> i != index })
    }

    fun withStepReplaced(index: Int, step: RotationStep): CustomRotation {
        if (index !in steps.indices) return this
        return copy(steps = steps.mapIndexed { i, s -> if (i == index) step.normalized() else s })
    }

    fun withStepMoved(index: Int, delta: Int): CustomRotation {
        val target = index + delta
        if (index !in steps.indices || target !in steps.indices) return this
        val list = steps.toMutableList()
        val item = list.removeAt(index)
        list.add(target, item)
        return copy(steps = list)
    }
}

/** Biên dịch combo tùy biến thành chuỗi [ResinAction] chạy được bởi bot bí cảnh. */
object RotationCompiler {
    const val ATTACK_GAP_MS = 330L
    const val HOLD_AFTER_MS = 350L
    const val SWITCH_WAIT_MS = ResinDomainConfig.MIN_POST_SWITCH_DELAY_MS
    const val BURST_FALLBACK_MS = 280L

    /**
     * Mỗi lượt giả định bắt đầu ở nhân vật #1 và luôn kết thúc lại ở #1 (tự chèn bước đổi về)
     * để lượt sau khởi động đúng vị trí, giống 2 preset gốc.
     */
    fun compile(rotation: CustomRotation): List<ResinAction> {
        val out = ArrayList<ResinAction>()
        var active = 1
        for (raw in rotation.steps.take(CustomRotationStore.MAX_STEPS)) {
            val step = raw.normalized()
            if (step.slot != active) {
                val btn = MobilePartySlotMapper.slotButtonFor(active, step.slot) ?: continue
                out += ResinAction("Sang NV${step.slot}", btn, SWITCH_WAIT_MS, slot = step.slot)
                active = step.slot
            }
            val p = step.param.toLong()
            val tag = "NV$active"
            when (step.kind) {
                RotationActionKind.TAP_E ->
                    out += ResinAction("$tag Chạm E", BotButton.SKILL_E, p, slot = active)
                RotationActionKind.HOLD_E ->
                    out += ResinAction(
                        "$tag Giữ E", BotButton.SKILL_E, HOLD_AFTER_MS,
                        holdMs = p, type = ResinActionType.HOLD, slot = active
                    )
                RotationActionKind.BURST_Q ->
                    out += ResinAction(
                        name = "$tag Q",
                        button = BotButton.BURST_Q,
                        delayMs = p,
                        type = ResinActionType.CHECK_BURST_Q,
                        burstWaitMs = p,
                        fallbackWaitMs = BURST_FALLBACK_MS,
                        slot = active,
                        isQuickBurst = false
                    )
                RotationActionKind.QUICK_BURST_Q ->
                    out += ResinAction(
                        name = "$tag Q nhanh",
                        button = BotButton.BURST_Q,
                        delayMs = p,
                        type = ResinActionType.CHECK_BURST_Q,
                        burstWaitMs = p,
                        fallbackWaitMs = BURST_FALLBACK_MS,
                        slot = active,
                        isQuickBurst = true
                    )
                RotationActionKind.ATTACK_N -> repeat(step.param) { i ->
                    out += ResinAction("$tag Đánh ${i + 1}", BotButton.ATTACK, ATTACK_GAP_MS, slot = active)
                }
                RotationActionKind.HOLD_ATTACK ->
                    out += ResinAction(
                        "$tag Giữ đánh", BotButton.ATTACK, HOLD_AFTER_MS,
                        holdMs = p, type = ResinActionType.HOLD, slot = active
                    )
                RotationActionKind.DASH ->
                    out += ResinAction("$tag Lướt", BotButton.ATTACK, p, type = ResinActionType.DASH, slot = active)
                RotationActionKind.WAIT ->
                    out += ResinAction(
                        "$tag Chờ ${step.param}ms", BotButton.ATTACK, p,
                        jitterMs = 0L, type = ResinActionType.WAIT, slot = active
                    )
            }
        }
        if (active != 1) {
            MobilePartySlotMapper.slotButtonFor(active, 1)?.let { btn ->
                out += ResinAction("Về NV1", btn, SWITCH_WAIT_MS, slot = 1)
            }
        }
        return ResinDomainConfig.enforceAnimationLocks(out)
    }

    fun plan(rotation: CustomRotation): ResinPlan =
        ResinPlan("custom:${rotation.id}", rotation.name, compile(rotation), startActiveSlot = 1)

    /** Thời lượng ước tính (không tính jitter / thời gian chạm). */
    fun estimatedDurationMs(rotation: CustomRotation): Long =
        compile(rotation).sumOf { it.delayMs + it.holdMs }
}

/**
 * Lưu combo tùy biến dạng văn bản thuần (không phụ thuộc org.json để test JVM được).
 * Định dạng: dòng đầu "v1", mỗi dòng sau: `id<TAB>tên<TAB>slot:mã:tham_số,...`.
 */
object CustomRotationStore {
    const val PREFS_NAME = "genshin_bot_rotations"
    const val KEY_ROTATIONS = "custom_rotations_v1"
    const val HEADER = "v1"
    const val MAX_ROTATIONS = 8
    const val MIN_STEPS = 1
    const val MAX_STEPS = 40
    const val MAX_NAME_LEN = 24
    private val ID_REGEX = Regex("^[a-z0-9]{1,12}$")

    fun sanitizeName(raw: String?, fallback: String): String {
        val cleaned = raw.orEmpty()
            .replace('\t', ' ')
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(MAX_NAME_LEN)
            .trim()
        return cleaned.ifEmpty { fallback }
    }

    fun encode(rotations: List<CustomRotation>): String {
        val sb = StringBuilder(HEADER)
        for (rot in rotations.take(MAX_ROTATIONS)) {
            val r = rot.normalized()
            if (!ID_REGEX.matches(r.id) || r.steps.isEmpty()) continue
            sb.append('\n').append(r.id).append('\t').append(r.name).append('\t')
            r.steps.joinTo(sb, ",") { "${it.slot}:${it.kind.code}:${it.param}" }
        }
        return sb.toString()
    }

    /** Dữ liệu lỗi/khác phiên bản -> danh sách rỗng (chỉ còn 2 preset gốc). */
    fun decode(raw: String?): List<CustomRotation> {
        if (raw.isNullOrBlank()) return emptyList()
        val lines = raw.split('\n')
        if (lines.firstOrNull()?.trim() != HEADER) return emptyList()
        val out = ArrayList<CustomRotation>()
        val seenIds = HashSet<String>()
        for (line in lines.drop(1)) {
            if (out.size >= MAX_ROTATIONS) break
            val parts = line.split('\t')
            if (parts.size != 3) continue
            val id = parts[0].trim()
            if (!ID_REGEX.matches(id) || !seenIds.add(id)) continue
            val steps = parts[2].split(',').mapNotNull { parseStep(it) }.take(MAX_STEPS)
            if (steps.size < MIN_STEPS) continue
            out += CustomRotation(id, sanitizeName(parts[1], "Combo"), steps)
        }
        return out
    }

    fun parseStep(token: String): RotationStep? {
        val bits = token.trim().split(':')
        if (bits.size != 3) return null
        val slot = bits[0].toIntOrNull() ?: return null
        if (slot !in 1..4) return null
        val kind = RotationActionKind.fromCode(bits[1]) ?: return null
        val param = bits[2].toIntOrNull() ?: return null
        return RotationStep(slot, kind, kind.clampParam(param))
    }

    fun load(prefs: SharedPreferences): List<CustomRotation> =
        decode(SafePrefs.getStringSafe(prefs, KEY_ROTATIONS, null))

    fun load(context: Context): List<CustomRotation> = runCatching {
        load(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    }.getOrDefault(emptyList())

    fun save(context: Context, rotations: List<CustomRotation>) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ROTATIONS, encode(rotations))
                .apply()
        }
    }

    fun nextId(existing: List<CustomRotation>): String {
        val maxN = existing.mapNotNull { it.id.removePrefix("c").toIntOrNull() }.maxOrNull() ?: 0
        return "c${maxN + 1}"
    }

    fun canAdd(existing: List<CustomRotation>): Boolean = existing.size < MAX_ROTATIONS

    fun newRotation(existing: List<CustomRotation>): CustomRotation {
        var n = existing.size + 1
        val names = existing.map { it.name }.toSet()
        while ("Combo $n" in names) n++
        return CustomRotation(
            id = nextId(existing),
            name = "Combo $n",
            steps = listOf(
                RotationStep(1, RotationActionKind.TAP_E),
                RotationStep(1, RotationActionKind.BURST_Q),
                RotationStep(1, RotationActionKind.ATTACK_N)
            )
        )
    }

    fun upsert(existing: List<CustomRotation>, rotation: CustomRotation): List<CustomRotation> {
        val clean = rotation.normalized()
        if (clean.steps.isEmpty()) return existing
        val idx = existing.indexOfFirst { it.id == clean.id }
        if (idx >= 0) return existing.mapIndexed { i, r -> if (i == idx) clean else r }
        return if (canAdd(existing)) existing + clean else existing
    }

    fun delete(existing: List<CustomRotation>, id: String): List<CustomRotation> =
        existing.filterNot { it.id == id }

    fun duplicate(existing: List<CustomRotation>, id: String): List<CustomRotation> {
        val src = existing.firstOrNull { it.id == id } ?: return existing
        if (!canAdd(existing)) return existing
        val copyName = sanitizeName("${src.name.take(MAX_NAME_LEN - 7)} (sao)", "Combo")
        return existing + src.copy(id = nextId(existing), name = copyName)
    }

    /** Nhân bản từ 1 trong 2 preset gốc (Mavuika / Flins) theo đúng ánh xạ ô hiện tại để người dùng sửa tiếp. */
    fun fromPreset(
        existing: List<CustomRotation>,
        team: ResinTeam,
        mapping: TeamSlotMapping = TeamSlotMapping.DEFAULT,
        mavuikaSpinHoldMs: Long = ResinDomainConfig.DEFAULT_MAVUIKA_SPIN_HOLD_MS
    ): CustomRotation {
        val m = mapping.sanitized()
        val s0 = m.slotForRole(0)
        val s1 = m.slotForRole(1)
        val s2 = m.slotForRole(2)
        val s3 = m.slotForRole(3)
        val steps = when (team) {
            // Mavuika (s0) -> Xilonen (s1) -> Bennett (s2) -> Citlali (s3) -> Mavuika (s0)
            ResinTeam.MAVUIKA -> {
                val safeSpin = mavuikaSpinHoldMs.coerceIn(
                    DomainFarmConfig.MIN_SPIN_HOLD_MS,
                    DomainFarmConfig.MAX_SPIN_HOLD_MS
                ).toInt()
                val firstHold = if (safeSpin >= ResinDomainConfig.MIN_MAVUIKA_DUAL_HOLD_TOTAL_MS.toInt()) safeSpin / 2 else safeSpin
                val secondHold = safeSpin - firstHold
                buildList {
                    add(RotationStep(s0, RotationActionKind.TAP_E, 450))
                    add(RotationStep(s1, RotationActionKind.TAP_E, 420))
                    add(RotationStep(s1, RotationActionKind.ATTACK_N, 2))
                    add(RotationStep(s2, RotationActionKind.TAP_E, 850))
                    add(RotationStep(s2, RotationActionKind.BURST_Q, 1100))
                    add(RotationStep(s3, RotationActionKind.TAP_E, 650))
                    add(RotationStep(s3, RotationActionKind.BURST_Q, 2100))
                    add(RotationStep(s0, RotationActionKind.BURST_Q, 2350))
                    add(RotationStep(s0, RotationActionKind.HOLD_ATTACK, firstHold))
                    if (secondHold >= 1500) {
                        add(RotationStep(s0, RotationActionKind.HOLD_ATTACK, secondHold))
                    }
                }
            }
            // Flins (s0) -> Ineffa (s1) -> Aino (s3) -> Sucrose (s2) -> Flins (s0)
            ResinTeam.FLINS -> listOf(
                RotationStep(s1, RotationActionKind.TAP_E, 420),
                RotationStep(s3, RotationActionKind.TAP_E, 780),
                RotationStep(s3, RotationActionKind.BURST_Q, 950),
                RotationStep(s2, RotationActionKind.TAP_E, 550),
                RotationStep(s2, RotationActionKind.BURST_Q, 950),
                RotationStep(s0, RotationActionKind.TAP_E, 350),
                RotationStep(s0, RotationActionKind.ATTACK_N, 3),
                RotationStep(s0, RotationActionKind.QUICK_BURST_Q, 850),
                RotationStep(s0, RotationActionKind.TAP_E, 350),
                RotationStep(s0, RotationActionKind.ATTACK_N, 2),
                RotationStep(s0, RotationActionKind.QUICK_BURST_Q, 850),
                RotationStep(s0, RotationActionKind.ATTACK_N, 2)
            )
        }
        val baseName = "${team.displayName} (sao)"
        val existingNames = existing.map { it.name }.toSet()
        var candidate = sanitizeName(baseName, "Combo")
        var suffix = 2
        while (candidate in existingNames) {
            candidate = sanitizeName("${team.displayName} ($suffix)", "Combo")
            suffix++
        }
        return CustomRotation(
            id = nextId(existing),
            name = candidate,
            steps = steps
        )
    }

    fun fromCustomTeamPreset(
        existing: List<CustomRotation>,
        preset: CustomTeamRotationConfig
    ): CustomRotation {
        val cleanStages = preset.sanitized().stages
        val steps = buildList {
            for (stage in cleanStages) {
                val s = stage.slot
                val dur = stage.durationMs.toInt()
                when (stage.action) {
                    CustomStageAction.SKILL_E -> add(RotationStep(s, RotationActionKind.TAP_E, dur))
                    CustomStageAction.BURST_Q -> add(RotationStep(s, RotationActionKind.BURST_Q, dur))
                    CustomStageAction.E_THEN_Q -> {
                        add(RotationStep(s, RotationActionKind.TAP_E, dur))
                        add(RotationStep(s, RotationActionKind.BURST_Q, 2000))
                    }
                    CustomStageAction.Q_THEN_E -> {
                        add(RotationStep(s, RotationActionKind.BURST_Q, 2000))
                        add(RotationStep(s, RotationActionKind.TAP_E, dur))
                    }
                    CustomStageAction.E_PLUS_2NA -> {
                        add(RotationStep(s, RotationActionKind.TAP_E, dur))
                        add(RotationStep(s, RotationActionKind.ATTACK_N, 2))
                    }
                    CustomStageAction.Q_PLUS_HOLD_CA -> {
                        add(RotationStep(s, RotationActionKind.BURST_Q, 2000))
                        add(RotationStep(s, RotationActionKind.HOLD_ATTACK, dur))
                    }
                    CustomStageAction.NORMAL_ATTACK_ONLY -> add(RotationStep(s, RotationActionKind.ATTACK_N, 3))
                }
            }
        }.ifEmpty {
            listOf(RotationStep(1, RotationActionKind.ATTACK_N, 3))
        }.take(MAX_STEPS).map { it.normalized() }

        val existingNames = existing.map { it.name }.toSet()
        var candidate = sanitizeName("Tự chỉnh (sao)", "Combo")
        var suffix = 2
        while (candidate in existingNames) {
            candidate = sanitizeName("Tự chỉnh ($suffix)", "Combo")
            suffix++
        }
        return CustomRotation(
            id = nextId(existing),
            name = candidate,
            steps = steps
        )
    }
}
