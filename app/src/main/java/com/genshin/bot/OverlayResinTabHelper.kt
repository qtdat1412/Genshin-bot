package com.genshin.bot

import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Helper dựng toàn bộ giao diện tab Xả nhựa (Dark Matte phẳng, không emoji) cho [FloatingOverlayService],
 * bao gồm chọn đội hình, 5 loại nhựa, Xả nhựa nối tiếp (Resin Cascade), Đôi mắt Full Auto,
 * thông số ms nâng cao, ánh xạ ô nhân vật, học màu Q và trình sửa combo tùy biến.
 */
internal class OverlayResinTabHelper(
    private val host: FloatingOverlayService,
    private val customTeamHelper: OverlayCustomTeamUiHelper,
    private val backupAndStatsHelper: OverlayBackupAndStatsUiHelper
) {
    private var visionTemplateV2Expanded = false
    private var selectedTemplateSlot = VisionTemplateSlot.INTERACT_KEY

    fun buildResinSection(container: LinearLayout, density: Float) {
        host.resinEnabled = true
        val draft = host.editingRotationDraft
        if (draft != null) {
            container.addView(buildCustomRotationEditor(draft, density))
            return
        }

        if (host.selectedCustomRotationId == null && host.selectedResinTeam == null) {
            host.selectedResinTeam = ResinTeam.MAVUIKA
        }

        // 1. Chọn đội hình / combo (3 preset phẳng: Mavuika | Flins | Tự chỉnh)
        val teamRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(6, density) }
        }
        ResinTeam.entries.forEach { team ->
            val isSelected = (!host.useCustomTeamPreset && host.selectedCustomRotationId == null && host.selectedResinTeam == team)
            teamRow.addView(
                host.makeChip(
                    label = team.displayName,
                    selected = isSelected,
                    density = density,
                    endMarginDp = 4
                ) {
                    val wasOtherActive = host.runningResinMode &&
                        (host.useCustomTeamPreset || host.selectedCustomRotationId != null || host.selectedResinTeam != team)
                    host.saveResinSelectionPrefs(team = team, customId = null, customTeamPreset = false)
                    if (wasOtherActive) {
                        host.stopBot("Đổi đội ${team.displayName}")
                    } else {
                        host.scheduleRebuildRightContent(density)
                    }
                }
            )
        }
        teamRow.addView(
            host.makeChip(
                label = CustomTeamRotationConfig.PRESET_DISPLAY_NAME,
                selected = host.useCustomTeamPreset,
                density = density,
                endMarginDp = 0
            ) {
                val wasOtherActive = host.runningResinMode && !host.useCustomTeamPreset
                host.saveResinSelectionPrefs(team = null, customId = null, customTeamPreset = true)
                if (wasOtherActive) {
                    host.stopBot("Đổi đội Tự chỉnh")
                } else {
                    host.scheduleRebuildRightContent(density)
                }
            }
        )
        container.addView(teamRow)

        // Khung gập gọn Dark Matte chỉnh 4-5 chặng chỉ hiện khi đang chọn preset Tự chỉnh
        if (host.useCustomTeamPreset) {
            container.addView(customTeamHelper.buildCustomTeamPresetCollapsibleCard(density))
        }

        if (host.customRotations.isNotEmpty()) {
            host.customRotations.forEach { rot ->
                val isSelected = (host.selectedCustomRotationId == rot.id)
                val secEst = "%.1fs".format(RotationCompiler.estimatedDurationMs(rot) / 1000f)
                val rotBtn = TextView(host).apply {
                    text = "${rot.name} • ${rot.steps.size} bước (~$secEst)"
                    textSize = 10.5f
                    setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(if (isSelected) UiTheme.ACCENT else UiTheme.TEXT_PRIMARY)
                    gravity = Gravity.CENTER_VERTICAL
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    minHeight = UiTheme.dp(28, density)
                    setPadding(UiTheme.dp(8, density), UiTheme.dp(4, density), UiTheme.dp(8, density), UiTheme.dp(4, density))
                    background = UiTheme.rounded(
                        if (isSelected) UiTheme.ACCENT_SUBTLE else UiTheme.BG_SURFACE,
                        if (isSelected) UiTheme.ACCENT else UiTheme.BORDER,
                        6f,
                        density
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = UiTheme.dp(4, density) }
                    setOnClickListener {
                        val wasOtherActive = host.runningResinMode && host.selectedCustomRotationId != rot.id
                        host.saveResinSelectionPrefs(team = null, customId = rot.id)
                        if (wasOtherActive) {
                            host.stopBot("Đổi sang ${rot.name}")
                        } else {
                            host.scheduleRebuildRightContent(density)
                        }
                    }
                }
                container.addView(rotBtn)
            }
        }

        // 2. Lưới 5 chip chọn loại nhựa: Nguyên Chất, Cô Đặc, Dễ Vỡ, Khoảnh Khắc, Thủ công
        val cfg = host.domainFarmConfig.sanitized()
        container.addView(TextView(host).apply {
            text = "Loại nhựa xả tại Cổ Thụ"
            textSize = 10f
            setTextColor(UiTheme.TEXT_SECONDARY)
            setPadding(0, 0, 0, UiTheme.dp(3, density))
        })

        val resinGridRows = listOf(
            listOf(DomainClaimMode.ORIGINAL, DomainClaimMode.CONDENSED, DomainClaimMode.FRAGILE),
            listOf(DomainClaimMode.TRANSIENT, DomainClaimMode.MANUAL)
        )
        resinGridRows.forEach { modesInRow ->
            val row = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiTheme.dp(4, density) }
            }
            modesInRow.forEachIndexed { idx, mode ->
                row.addView(
                    host.makeChip(
                        label = mode.shortLabel,
                        selected = cfg.claimMode == mode,
                        density = density,
                        endMarginDp = if (idx < modesInRow.lastIndex) 4 else 0
                    ) {
                        host.domainFarmConfig = host.domainFarmConfig.copy(claimMode = mode).sanitized()
                        DomainFarmStore.save(host, host.domainFarmConfig)
                        if (mode == DomainClaimMode.CONDENSED && host.session.resinBudgetConfig.costMode != ResinCostMode.CONDENSED_40) {
                            host.session.resinBudgetConfig = host.session.resinBudgetConfig.copy(costMode = ResinCostMode.CONDENSED_40)
                            host.saveSafetyAndResinPrefs()
                        } else if (mode == DomainClaimMode.ORIGINAL && host.session.resinBudgetConfig.costMode != ResinCostMode.ORIGINAL_20) {
                            host.session.resinBudgetConfig = host.session.resinBudgetConfig.copy(costMode = ResinCostMode.ORIGINAL_20)
                            host.saveSafetyAndResinPrefs()
                        }
                        host.scheduleRebuildRightContent(density)
                    }
                )
            }
            container.addView(row)
        }

        // 2b. Xả nhựa nối tiếp (Ưu tiên tự chuyển) — chỉ hiện khi không chọn Thủ công
        if (cfg.claimMode != DomainClaimMode.MANUAL) {
            container.addView(buildResinCascadeBox(cfg, density))
        }

        // 3. Công tắc Đôi mắt (Full Auto) + nút Test mắt
        val visionRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = UiTheme.dp(2, density)
                bottomMargin = UiTheme.dp(4, density)
            }
        }
        val swVision = host.createStyledSwitch("Đôi mắt (Full Auto)").apply {
            textSize = 11f
            isChecked = cfg.visionModeEnabled
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiTheme.dp(6, density)
            }
            setOnCheckedChangeListener { _, isChecked ->
                host.domainFarmConfig = host.domainFarmConfig.copy(visionModeEnabled = isChecked).sanitized()
                DomainFarmStore.save(host, host.domainFarmConfig)
                host.logAndRefresh(
                    if (isChecked) "Bật Đôi mắt (Full Auto)"
                    else "Tắt Đôi mắt (dùng luồng hẹn giờ)"
                )
                host.scheduleRebuildRightContent(density)
            }
        }
        val btnTestEyes = TextView(host).apply {
            text = "Test mắt"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.ACCENT)
            gravity = Gravity.CENTER
            minHeight = UiTheme.dp(30, density)
            setPadding(UiTheme.dp(10, density), UiTheme.dp(4, density), UiTheme.dp(10, density), UiTheme.dp(4, density))
            background = UiTheme.interactiveButtonBg(
                UiTheme.ACCENT_SUBTLE,
                UiTheme.BG_ELEVATED,
                UiTheme.ACCENT,
                6f,
                density
            )
            setOnClickListener { host.testVisionEyesOnce() }
        }
        visionRow.addView(swVision)
        visionRow.addView(btnTestEyes)
        container.addView(visionRow)

        // 3b. Khung gập gọn Dark Matte: Học mẫu mắt v2 (5 mẫu 2D ZNCC + ONNX Cổ Thụ 3D)
        container.addView(buildVisionTemplateV2Card(density))

        // 4. Bộ chỉnh Số lượt
        val runsRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(6, density) }
        }
        val isVision = cfg.visionModeEnabled
        val currentRuns = if (isVision) cfg.maxVisionRuns else cfg.combatRotationsPerRun
        runsRow.addView(TextView(host).apply {
            text = if (isVision) "Số lượt:" else "Combo/trận:"
            textSize = 10.5f
            setTextColor(UiTheme.TEXT_SECONDARY)
            layoutParams = LinearLayout.LayoutParams(UiTheme.dp(74, density), LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        runsRow.addView(host.makeStepSmallBtn("-1", density) {
            host.domainFarmConfig = if (isVision) {
                host.domainFarmConfig.copy(maxVisionRuns = cfg.maxVisionRuns - 1).sanitized()
            } else {
                host.domainFarmConfig.copy(combatRotationsPerRun = cfg.combatRotationsPerRun - 1).sanitized()
            }
            DomainFarmStore.save(host, host.domainFarmConfig)
            host.scheduleRebuildRightContent(density)
        })
        runsRow.addView(TextView(host).apply {
            text = if (isVision) "$currentRuns lượt" else "$currentRuns vòng"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        runsRow.addView(host.makeStepSmallBtn("+1", density) {
            host.domainFarmConfig = if (isVision) {
                host.domainFarmConfig.copy(maxVisionRuns = cfg.maxVisionRuns + 1).sanitized()
            } else {
                host.domainFarmConfig.copy(combatRotationsPerRun = cfg.combatRotationsPerRun + 1).sanitized()
            }
            DomainFarmStore.save(host, host.domainFarmConfig)
            host.scheduleRebuildRightContent(density)
        })
        container.addView(runsRow)

        // 4b. Bảo vệ nhiệt & pin chủ động (Dark Matte phẳng, mặc định BẬT 43°C / 15% không sạc)
        val tgCfg = host.thermalBatteryGuard.config.sanitized()
        val thermalBox = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(6, density), UiTheme.dp(8, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(6, density) }
        }
        val swThermalGuard = host.createStyledSwitch("Bảo vệ nhiệt & pin (${host.thermalBatteryGuard.statusLabel()})").apply {
            textSize = 10.5f
            isChecked = tgCfg.enabled
            setOnCheckedChangeListener { _, isChecked ->
                host.updateThermalGuardConfig(tgCfg.copy(enabled = isChecked))
                host.logAndRefresh(
                    if (isChecked) "Bật Bảo vệ nhiệt & pin (${host.thermalBatteryGuard.config.shortLabel()})"
                    else "Tắt Bảo vệ nhiệt & pin"
                )
                host.scheduleRebuildRightContent(density)
            }
        }
        thermalBox.addView(swThermalGuard)
        if (tgCfg.enabled) {
            val tgQuickRow = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = UiTheme.dp(4, density) }
            }
            listOf(41f, 43f, 45f).forEach { tempOpt ->
                val selected = kotlin.math.abs(tgCfg.maxTempCelsius - tempOpt) < 0.5f
                tgQuickRow.addView(
                    host.makeChip("${tempOpt.toInt()}°C", selected, density, endMarginDp = 3) {
                        host.updateThermalGuardConfig(tgCfg.copy(maxTempCelsius = tempOpt))
                        host.scheduleRebuildRightContent(density)
                    }
                )
            }
            listOf(15, 20).forEachIndexed { idx, batOpt ->
                val selected = tgCfg.minBatteryPercent == batOpt
                tgQuickRow.addView(
                    host.makeChip("$batOpt%", selected, density, endMarginDp = if (idx == 0) 3 else 0) {
                        host.updateThermalGuardConfig(tgCfg.copy(minBatteryPercent = batOpt))
                        host.scheduleRebuildRightContent(density)
                    }
                )
            }
            thermalBox.addView(tgQuickRow)
        }
        container.addView(thermalBox)

        // 5. Nút Bắt đầu (#2F855A) / Dừng (#C53030)
        val plan = host.currentSelectedResinPlan() ?: ResinDomainConfig.presetPlan(ResinTeam.MAVUIKA)
        val isResinRunning = host.session.isRunning && host.runningResinMode
        val btnPrimaryAction = TextView(host).apply {
            text = if (isResinRunning) "Dừng (${plan.displayName})" else "Bắt đầu (${plan.displayName})"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minHeight = UiTheme.dp(36, density)
            background = if (isResinRunning) {
                UiTheme.interactiveButtonBg(UiTheme.BTN_STOP, UiTheme.BTN_STOP_PRESSED, Color.TRANSPARENT, 7f, density)
            } else {
                UiTheme.interactiveButtonBg(UiTheme.BTN_START, UiTheme.BTN_START_PRESSED, Color.TRANSPARENT, 7f, density)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(6, density) }
            setOnClickListener {
                if (isResinRunning) {
                    host.stopBot("Đã dừng")
                } else {
                    host.startResinPlan(host.currentSelectedResinPlan() ?: plan)
                }
            }
        }
        container.addView(btnPrimaryAction)

        // 5b. Thống kê phiên Farm gọn 1 dòng Dark Matte + nút Xóa thống kê
        container.addView(backupAndStatsHelper.buildFarmStatsStrip(density))

        // 6. Mục gập gọn các thông số ms nâng cao & tùy chỉnh combo
        val toggleHeader = TextView(host).apply {
            text = if (host.advancedMsExpanded) "Thông số ms & nâng cao [-]" else "Thông số ms & nâng cao [+]"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (host.advancedMsExpanded) UiTheme.ACCENT else UiTheme.TEXT_SECONDARY)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = UiTheme.dp(30, density)
            setPadding(UiTheme.dp(8, density), UiTheme.dp(4, density), UiTheme.dp(8, density), UiTheme.dp(4, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                host.advancedMsExpanded = !host.advancedMsExpanded
                host.scheduleRebuildRightContent(density)
            }
        }
        container.addView(toggleHeader)

        if (!host.advancedMsExpanded) return

        container.addView(UiTheme.hairlineDivider(host, density, verticalMarginDp = 6))

        // Sao lưu / Khôi phục cấu hình JSON (schemaVersion = 1) qua Clipboard
        container.addView(backupAndStatsHelper.buildBackupRow(density, bottomMarginDp = 6))

        val selectedCustom = host.selectedCustomRotationId?.let { cid -> host.customRotations.firstOrNull { it.id == cid } }
        val rotActionRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(5, density) }
        }
        rotActionRow.addView(host.makeMiniBtn("+ Tạo", density, endMarginDp = 4, accent = true) {
            if (!CustomRotationStore.canAdd(host.customRotations)) {
                Toast.makeText(host, "Tối đa ${CustomRotationStore.MAX_ROTATIONS} combo", Toast.LENGTH_SHORT).show()
                return@makeMiniBtn
            }
            if (host.runningResinMode) host.stopBot("Dừng để tạo combo")
            host.editingRotationDraft = CustomRotationStore.newRotation(host.customRotations)
            host.scheduleRebuildRightContent(density)
        })
        rotActionRow.addView(host.makeMiniBtn("Nhân bản", density, endMarginDp = 4) {
            if (!CustomRotationStore.canAdd(host.customRotations)) {
                Toast.makeText(host, "Tối đa ${CustomRotationStore.MAX_ROTATIONS} combo", Toast.LENGTH_SHORT).show()
                return@makeMiniBtn
            }
            val presetTeam = host.selectedResinTeam
            when {
                selectedCustom != null -> {
                    host.customRotations = CustomRotationStore.duplicate(host.customRotations, selectedCustom.id)
                    CustomRotationStore.save(host, host.customRotations)
                    val newest = host.customRotations.lastOrNull()
                    if (newest != null) host.saveResinSelectionPrefs(team = null, customId = newest.id)
                    host.scheduleRebuildRightContent(density)
                }
                host.useCustomTeamPreset -> {
                    val cloned = CustomRotationStore.fromCustomTeamPreset(host.customRotations, host.customTeamRotationConfig)
                    host.customRotations = CustomRotationStore.upsert(host.customRotations, cloned)
                    CustomRotationStore.save(host, host.customRotations)
                    host.saveResinSelectionPrefs(team = null, customId = cloned.id)
                    host.scheduleRebuildRightContent(density)
                }
                presetTeam != null -> {
                    val cloned = CustomRotationStore.fromPreset(
                        existing = host.customRotations,
                        team = presetTeam,
                        mapping = host.domainFarmConfig.mappingFor(presetTeam),
                        mavuikaSpinHoldMs = host.domainFarmConfig.mavuikaSpinHoldMs
                    )
                    host.customRotations = CustomRotationStore.upsert(host.customRotations, cloned)
                    CustomRotationStore.save(host, host.customRotations)
                    host.saveResinSelectionPrefs(team = null, customId = cloned.id)
                    host.scheduleRebuildRightContent(density)
                }
            }
        })
        rotActionRow.addView(host.makeMiniBtn("Sửa", density, endMarginDp = 4) {
            val target = selectedCustom ?: return@makeMiniBtn
            if (host.runningResinMode) host.stopBot("Dừng để sửa ${target.name}")
            host.editingRotationDraft = target
            host.scheduleRebuildRightContent(density)
        }.apply {
            isEnabled = selectedCustom != null
            alpha = if (selectedCustom != null) 1f else 0.45f
        })
        rotActionRow.addView(host.makeMiniBtn("Xóa", density, endMarginDp = 0) {
            val target = selectedCustom ?: return@makeMiniBtn
            if (host.runningResinMode) host.stopBot("Xóa ${target.name}")
            host.customRotations = CustomRotationStore.delete(host.customRotations, target.id)
            CustomRotationStore.save(host, host.customRotations)
            val fallbackCustom = host.customRotations.firstOrNull()
            if (fallbackCustom != null) {
                host.saveResinSelectionPrefs(team = null, customId = fallbackCustom.id)
            } else {
                host.saveResinSelectionPrefs(team = ResinTeam.MAVUIKA, customId = null)
            }
            host.scheduleRebuildRightContent(density)
        }.apply {
            isEnabled = selectedCustom != null
            alpha = if (selectedCustom != null) 1f else 0.45f
        })
        container.addView(rotActionRow)

        container.addView(buildTeamSlotAndQModeCard(density))
        container.addView(buildLiveQCalibrationCard(density))
        container.addView(buildDomainMoveAndClaimCard(density))

        val swLeyLine = host.createStyledSwitch("Tự đóng bảng Địa Mạch").apply {
            textSize = 11f
            isChecked = host.domainFarmConfig.autoDismissLeyLineDisorder
            setOnCheckedChangeListener { _, isChecked ->
                host.domainFarmConfig = host.domainFarmConfig.copy(autoDismissLeyLineDisorder = isChecked).sanitized()
                DomainFarmStore.save(host, host.domainFarmConfig)
            }
        }
        container.addView(swLeyLine)

        val swDoor = host.createStyledSwitch("Chạy từ cửa tới chìa").apply {
            textSize = 11f
            isChecked = host.domainFarmConfig.runFromGateOnStart
            isEnabled = !host.domainFarmConfig.comboOnlyInPlace
            alpha = if (host.domainFarmConfig.comboOnlyInPlace) 0.5f else 1f
            setOnCheckedChangeListener { _, isChecked ->
                host.domainFarmConfig = host.domainFarmConfig.copy(runFromGateOnStart = isChecked).sanitized()
                DomainFarmStore.save(host, host.domainFarmConfig)
            }
        }
        container.addView(swDoor)

        val swComboOnly = host.createStyledSwitch("Chỉ đánh combo tại chỗ").apply {
            textSize = 11f
            isChecked = host.domainFarmConfig.comboOnlyInPlace
            setOnCheckedChangeListener { _, isChecked ->
                host.domainFarmConfig = host.domainFarmConfig.copy(comboOnlyInPlace = isChecked).sanitized()
                DomainFarmStore.save(host, host.domainFarmConfig)
                swDoor.isEnabled = !isChecked
                swDoor.alpha = if (isChecked) 0.5f else 1f
            }
        }
        container.addView(swComboOnly)

        container.addView(backupAndStatsHelper.buildResinBudgetCard(density))
        container.addView(backupAndStatsHelper.buildAutoStopCard(density))
        container.addView(backupAndStatsHelper.buildSafetyControlsCard(density))
    }

    private fun buildResinCascadeBox(cfg: DomainFarmConfig, density: Float): LinearLayout {
        val box = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(5, density), UiTheme.dp(8, density), UiTheme.dp(5, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(5, density) }
        }

        val swCascade = host.createStyledSwitch("Tự chuyển loại nhựa khi hết").apply {
            textSize = 10.5f
            isChecked = cfg.autoResinCascadeEnabled
            setOnCheckedChangeListener { _, isChecked ->
                host.domainFarmConfig = host.domainFarmConfig.copy(autoResinCascadeEnabled = isChecked).sanitized()
                DomainFarmStore.save(host, host.domainFarmConfig)
                host.logAndRefresh(
                    if (isChecked) "Bật Tự chuyển loại nhựa (${host.domainFarmConfig.resinCascadePreset.label})"
                    else "Tắt Tự chuyển loại nhựa (chỉ xả ${host.domainFarmConfig.claimMode.shortLabel})"
                )
                host.scheduleRebuildRightContent(density)
            }
        }
        box.addView(swCascade)

        if (cfg.autoResinCascadeEnabled) {
            if (!cfg.visionModeEnabled) {
                box.addView(TextView(host).apply {
                    text = "Chỉ hoạt động khi bật Đôi mắt (Full Auto); không tự đụng Nhựa Dễ Vỡ"
                    textSize = 9f
                    setTextColor(UiTheme.TEXT_MUTED)
                    maxLines = 2
                    setPadding(0, 0, 0, UiTheme.dp(4, density))
                })
            }
            ResinCascadePreset.entries.forEachIndexed { idx, preset ->
                val selected = cfg.resinCascadePreset == preset
                val presetBtn = TextView(host).apply {
                    text = preset.label
                    textSize = 9.5f
                    setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(if (selected) UiTheme.ACCENT else UiTheme.TEXT_SECONDARY)
                    gravity = Gravity.CENTER_VERTICAL
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    minHeight = UiTheme.dp(26, density)
                    setPadding(UiTheme.dp(7, density), UiTheme.dp(3, density), UiTheme.dp(7, density), UiTheme.dp(3, density))
                    background = UiTheme.rounded(
                        if (selected) UiTheme.ACCENT_SUBTLE else UiTheme.BG_ELEVATED,
                        if (selected) UiTheme.ACCENT else UiTheme.BORDER,
                        5f,
                        density
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (idx == 0) topMargin = UiTheme.dp(3, density)
                        if (idx < ResinCascadePreset.entries.lastIndex) bottomMargin = UiTheme.dp(3, density)
                    }
                    setOnClickListener {
                        host.domainFarmConfig = host.domainFarmConfig.copy(resinCascadePreset = preset).sanitized()
                        DomainFarmStore.save(host, host.domainFarmConfig)
                        host.logAndRefresh("Chuỗi tự chuyển nhựa: ${preset.label}")
                        host.scheduleRebuildRightContent(density)
                    }
                }
                box.addView(presetBtn)
            }
        }
        return box
    }

    private fun buildTeamSlotAndQModeCard(density: Float): LinearLayout {
        val card = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(6, density), UiTheme.dp(8, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 8f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(6, density) }
        }

        val activePreset = if (!host.useCustomTeamPreset && host.selectedCustomRotationId == null) host.selectedResinTeam else null
        if (activePreset != null) {
            val mapping = host.domainFarmConfig.mappingFor(activePreset)
            val headerRow = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiTheme.dp(4, density) }
            }
            headerRow.addView(TextView(host).apply {
                text = "Ánh xạ ô nhân vật trong game (chạm để đổi ô 1–4)"
                textSize = 10.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(UiTheme.TEXT_SECONDARY)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (mapping != TeamSlotMapping.DEFAULT) {
                headerRow.addView(TextView(host).apply {
                    text = "Mặc định"
                    textSize = 9.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(UiTheme.ACCENT)
                    setPadding(UiTheme.dp(5, density), UiTheme.dp(2, density), UiTheme.dp(5, density), UiTheme.dp(2, density))
                    background = UiTheme.interactiveButtonBg(UiTheme.ACCENT_SUBTLE, UiTheme.BORDER, UiTheme.ACCENT, 5f, density)
                    setOnClickListener {
                        host.domainFarmConfig = host.domainFarmConfig.withMapping(activePreset, TeamSlotMapping.DEFAULT).sanitized()
                        DomainFarmStore.save(host, host.domainFarmConfig)
                        host.scheduleRebuildRightContent(density)
                    }
                })
            }
            card.addView(headerRow)

            for (rowIdx in 0..1) {
                val slotRow = LinearLayout(host).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = UiTheme.dp(4, density) }
                }
                for (colIdx in 0..1) {
                    val roleIdx = rowIdx * 2 + colIdx
                    val roleName = activePreset.roleNames[roleIdx]
                    val slotNum = mapping.slotForRole(roleIdx)
                    slotRow.addView(
                        host.makeChip(
                            label = "$roleName: Ô$slotNum",
                            selected = true,
                            density = density,
                            endMarginDp = if (colIdx == 0) 4 else 0
                        ) {
                            if (host.runningResinMode) host.stopBot("Đổi ánh xạ ô ${activePreset.displayName}")
                            val nextMap = mapping.cycleRoleSlot(roleIdx)
                            host.domainFarmConfig = host.domainFarmConfig.withMapping(activePreset, nextMap).sanitized()
                            DomainFarmStore.save(host, host.domainFarmConfig)
                            host.scheduleRebuildRightContent(density)
                        }
                    )
                }
                card.addView(slotRow)
            }

            if (activePreset == ResinTeam.MAVUIKA) {
                val spinRow = LinearLayout(host).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = UiTheme.dp(4, density) }
                }
                spinRow.addView(TextView(host).apply {
                    text = "Giữ Trọng kích:"
                    textSize = 10.5f
                    setTextColor(UiTheme.TEXT_MUTED)
                    layoutParams = LinearLayout.LayoutParams(UiTheme.dp(82, density), LinearLayout.LayoutParams.WRAP_CONTENT)
                })
                spinRow.addView(host.makeStepSmallBtn("-200", density) {
                    host.domainFarmConfig = host.domainFarmConfig.copy(
                        mavuikaSpinHoldMs = host.domainFarmConfig.mavuikaSpinHoldMs - 200L
                    ).sanitized()
                    DomainFarmStore.save(host, host.domainFarmConfig)
                    host.scheduleRebuildRightContent(density)
                })
                spinRow.addView(TextView(host).apply {
                    text = "${host.domainFarmConfig.mavuikaSpinHoldMs} ms"
                    textSize = 10.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(UiTheme.TEXT_PRIMARY)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                spinRow.addView(host.makeStepSmallBtn("+200", density) {
                    host.domainFarmConfig = host.domainFarmConfig.copy(
                        mavuikaSpinHoldMs = host.domainFarmConfig.mavuikaSpinHoldMs + 200L
                    ).sanitized()
                    DomainFarmStore.save(host, host.domainFarmConfig)
                    host.scheduleRebuildRightContent(density)
                })
                card.addView(spinRow)
            }
        }

        card.addView(host.createStyledSwitch("Bỏ qua soi màu Q (bấm theo nhịp)").apply {
            textSize = 11f
            isChecked = host.domainFarmConfig.bypassBurstColorCheck
            setOnCheckedChangeListener { _, isChecked ->
                host.domainFarmConfig = host.domainFarmConfig.copy(bypassBurstColorCheck = isChecked).sanitized()
                DomainFarmStore.save(host, host.domainFarmConfig)
                host.logAndRefresh(
                    if (isChecked) "Bật Bỏ qua soi màu Q (bấm theo nhịp chuẩn)"
                    else "Tắt Bỏ qua soi màu Q (dùng Soi Q / mẫu đã học)"
                )
            }
        })

        return card
    }

    private fun buildDomainMoveAndClaimCard(density: Float): LinearLayout {
        val cfg = host.domainFarmConfig.sanitized()
        val card = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(6, density), UiTheme.dp(8, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 8f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(6, density) }
        }

        card.addView(TextView(host).apply {
            text = "Di chuyển chìa & Tự nhận thưởng (${cfg.claimMode.shortLabel})"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, UiTheme.dp(4, density))
        })

        fun addMsAdjustRow(title: String, currentMs: Long, onUpdate: (Long) -> Unit) {
            val row = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiTheme.dp(4, density) }
            }
            row.addView(TextView(host).apply {
                text = title
                textSize = 10.5f
                setTextColor(UiTheme.TEXT_MUTED)
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(UiTheme.dp(70, density), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            row.addView(host.makeStepSmallBtn("-200", density) { onUpdate(currentMs - 200L) })
            row.addView(TextView(host).apply {
                text = "$currentMs ms"
                textSize = 10.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(UiTheme.TEXT_PRIMARY)
                gravity = Gravity.CENTER
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(host.makeStepSmallBtn("+200", density) { onUpdate(currentMs + 200L) })
            card.addView(row)
        }

        addMsAdjustRow("Chạy cửa:", cfg.doorWalkToKeyMs) { next ->
            host.domainFarmConfig = host.domainFarmConfig.copy(doorWalkToKeyMs = next).sanitized()
            DomainFarmStore.save(host, host.domainFarmConfig)
            host.scheduleRebuildRightContent(density)
        }
        addMsAdjustRow("Đánh lại:", cfg.retryWalkToKeyMs) { next ->
            host.domainFarmConfig = host.domainFarmConfig.copy(retryWalkToKeyMs = next).sanitized()
            DomainFarmStore.save(host, host.domainFarmConfig)
            host.scheduleRebuildRightContent(density)
        }
        addMsAdjustRow("Tới Cây:", cfg.walkToTreeMs) { next ->
            host.domainFarmConfig = host.domainFarmConfig.copy(walkToTreeMs = next).sanitized()
            DomainFarmStore.save(host, host.domainFarmConfig)
            host.scheduleRebuildRightContent(density)
        }
        addMsAdjustRow("Chờ thưởng:", cfg.rewardAnimWaitMs) { next ->
            host.domainFarmConfig = host.domainFarmConfig.copy(rewardAnimWaitMs = next).sanitized()
            DomainFarmStore.save(host, host.domainFarmConfig)
            host.scheduleRebuildRightContent(density)
        }

        val testRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        testRow.addView(host.makeMiniBtn("Căn Tâm Joystick", density, endMarginDp = 4) {
            host.openMarkerOverlay(editable = true)
        })
        testRow.addView(host.makeMiniBtn("Test chạy tới chìa", density, endMarginDp = 0, accent = true) {
            host.testWalkToKeyOnce()
        })
        card.addView(testRow)

        return card
    }

    private fun buildLiveQCalibrationCard(density: Float): LinearLayout {
        val card = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(6, density), UiTheme.dp(8, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 8f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(6, density) }
        }

        val headerRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(4, density) }
        }
        val learnedSlots = (1..4).filter { host.learnedQSamples[it - 1] != null }
        headerRow.addView(TextView(host).apply {
            text = if (learnedSlots.isEmpty()) {
                "Học mẫu màu Q (đứng sân khi Q đầy → chạm)"
            } else {
                "Mẫu Q đã học: ${learnedSlots.joinToString(",") { "NV$it" }} (còn lại: 7 hệ)"
            }
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (learnedSlots.isNotEmpty()) {
            headerRow.addView(TextView(host).apply {
                text = "Xóa mẫu"
                textSize = 9.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(UiTheme.DANGER_TEXT)
                setPadding(UiTheme.dp(6, density), UiTheme.dp(2, density), UiTheme.dp(6, density), UiTheme.dp(2, density))
                background = UiTheme.interactiveButtonBg(UiTheme.DANGER_BG, UiTheme.DANGER_PRESSED, UiTheme.DANGER_BORDER, 5f, density)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = UiTheme.dp(4, density) }
                setOnClickListener { host.clearLearnedBurstSamples(density) }
            })
        }
        card.addView(headerRow)

        val slotRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        for (slot in 1..4) {
            val sample = host.learnedQSamples[slot - 1]
            val borderColor = if (sample != null) {
                Color.rgb(sample.red.coerceIn(40, 255), sample.green.coerceIn(40, 255), sample.blue.coerceIn(40, 255))
            } else {
                UiTheme.BORDER
            }
            val btn = TextView(host).apply {
                text = if (sample != null) "NV$slot [OK]" else "Học NV$slot"
                textSize = 10f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (sample != null) UiTheme.ACCENT else UiTheme.TEXT_PRIMARY)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                minHeight = UiTheme.dp(30, density)
                setPadding(UiTheme.dp(2, density), UiTheme.dp(4, density), UiTheme.dp(2, density), UiTheme.dp(4, density))
                background = UiTheme.interactiveButtonBg(
                    if (sample != null) UiTheme.ACCENT_SUBTLE else UiTheme.BG_ELEVATED,
                    UiTheme.BORDER,
                    borderColor,
                    6f,
                    density
                )
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (slot < 4) marginEnd = UiTheme.dp(4, density)
                }
                setOnClickListener { host.learnBurstColorForSlot(slot, density) }
            }
            slotRow.addView(btn)
        }
        card.addView(slotRow)

        return card
    }

    private fun buildCustomRotationEditor(draft: CustomRotation, density: Float): LinearLayout {
        val box = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(6, density), UiTheme.dp(6, density), UiTheme.dp(6, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER_STRONG, 8f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(6, density) }
        }

        val secEst = "%.1fs".format(RotationCompiler.estimatedDurationMs(draft) / 1000f)
        box.addView(TextView(host).apply {
            text = "Sửa ${draft.name} (${draft.steps.size}/${CustomRotationStore.MAX_STEPS} bước • ~$secEst)"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.ACCENT)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, UiTheme.dp(4, density))
        })

        draft.steps.forEachIndexed { index, step ->
            val stepCard = LinearLayout(host).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(UiTheme.dp(6, density), UiTheme.dp(5, density), UiTheme.dp(6, density), UiTheme.dp(5, density))
                background = UiTheme.rounded(UiTheme.BG_ROOT, UiTheme.BORDER, 6f, density)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiTheme.dp(4, density) }
            }

            val topRow = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiTheme.dp(3, density) }
            }
            topRow.addView(TextView(host).apply {
                text = "#${index + 1}"
                textSize = 10f
                setTypeface(null, Typeface.BOLD)
                setTextColor(UiTheme.TEXT_MUTED)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = UiTheme.dp(4, density) }
            })
            topRow.addView(host.makeStepSmallBtn("NV${step.slot}", density) {
                val nextSlot = (step.slot % 4) + 1
                host.editingRotationDraft = draft.withStepReplaced(index, step.copy(slot = nextSlot))
                host.scheduleRebuildRightContent(density)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = UiTheme.dp(4, density) }
            })
            topRow.addView(TextView(host).apply {
                text = step.kind.label
                textSize = 10.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(UiTheme.ACCENT)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                minHeight = UiTheme.dp(28, density)
                setPadding(UiTheme.dp(4, density), UiTheme.dp(3, density), UiTheme.dp(4, density), UiTheme.dp(3, density))
                background = UiTheme.interactiveButtonBg(UiTheme.ACCENT_SUBTLE, UiTheme.BORDER, UiTheme.ACCENT, 6f, density)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = UiTheme.dp(4, density)
                }
                setOnClickListener {
                    val nextKind = step.kind.next()
                    host.editingRotationDraft = draft.withStepReplaced(
                        index,
                        RotationStep(step.slot, nextKind, nextKind.defaultParam)
                    )
                    host.scheduleRebuildRightContent(density)
                }
            })
            topRow.addView(host.makeIconTinyBtn("↑", index > 0, density, endMarginDp = 2) {
                host.editingRotationDraft = draft.withStepMoved(index, -1)
                host.scheduleRebuildRightContent(density)
            })
            topRow.addView(host.makeIconTinyBtn("↓", index < draft.steps.lastIndex, density, endMarginDp = 2) {
                host.editingRotationDraft = draft.withStepMoved(index, 1)
                host.scheduleRebuildRightContent(density)
            })
            topRow.addView(host.makeIconTinyBtn("X", draft.steps.size > CustomRotationStore.MIN_STEPS, density, endMarginDp = 0, danger = true) {
                host.editingRotationDraft = draft.withStepRemoved(index)
                host.scheduleRebuildRightContent(density)
            })
            stepCard.addView(topRow)

            val paramRow = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val paramHint = when (step.kind) {
                RotationActionKind.ATTACK_N -> "Số đòn:"
                RotationActionKind.HOLD_E, RotationActionKind.HOLD_ATTACK -> "Giữ nút:"
                RotationActionKind.WAIT -> "Đợi:"
                else -> "Chờ sau:"
            }
            paramRow.addView(TextView(host).apply {
                text = paramHint
                textSize = 10f
                setTextColor(UiTheme.TEXT_SECONDARY)
                layoutParams = LinearLayout.LayoutParams(UiTheme.dp(52, density), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            paramRow.addView(host.makeStepSmallBtn("-${step.kind.stepSize}", density) {
                val nextVal = step.kind.clampParam(step.param - step.kind.stepSize)
                host.editingRotationDraft = draft.withStepReplaced(index, step.copy(param = nextVal))
                host.scheduleRebuildRightContent(density)
            })
            paramRow.addView(TextView(host).apply {
                text = "${step.param} ${step.kind.unit}"
                textSize = 10.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(UiTheme.TEXT_PRIMARY)
                gravity = Gravity.CENTER
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            paramRow.addView(host.makeStepSmallBtn("+${step.kind.stepSize}", density) {
                val nextVal = step.kind.clampParam(step.param + step.kind.stepSize)
                host.editingRotationDraft = draft.withStepReplaced(index, step.copy(param = nextVal))
                host.scheduleRebuildRightContent(density)
            })
            stepCard.addView(paramRow)

            box.addView(stepCard)
        }

        val footer = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(4, density) }
        }
        footer.addView(host.makeMiniBtn("+ Bước", density, endMarginDp = 4) {
            host.editingRotationDraft = draft.withStepAdded()
            host.scheduleRebuildRightContent(density)
        })
        footer.addView(host.makeMiniBtn("Lưu combo", density, endMarginDp = 4, accent = true) {
            val saved = draft.normalized()
            host.customRotations = CustomRotationStore.upsert(host.customRotations, saved)
            CustomRotationStore.save(host, host.customRotations)
            host.saveResinSelectionPrefs(team = null, customId = saved.id)
            host.editingRotationDraft = null
            host.logAndRefresh("Đã lưu ${saved.name} (${saved.steps.size} bước)")
            host.scheduleRebuildRightContent(density)
        })
        footer.addView(host.makeMiniBtn("Hủy", density, endMarginDp = 0) {
            host.editingRotationDraft = null
            host.scheduleRebuildRightContent(density)
        })
        box.addView(footer)

        return box
    }

    private fun buildVisionTemplateV2Card(density: Float): LinearLayout {
        val learnedCount = VisionTemplateStore.learnedCount(host)
        val card = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(5, density), UiTheme.dp(8, density), UiTheme.dp(5, density))
            background = UiTheme.rounded(UiTheme.BG_PANEL_MATTE, UiTheme.BORDER, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(6, density) }
        }

        val headerRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = UiTheme.dp(28, density)
            setOnClickListener {
                visionTemplateV2Expanded = !visionTemplateV2Expanded
                host.scheduleRebuildRightContent(density)
            }
        }
        headerRow.addView(TextView(host).apply {
            text = "Học mẫu mắt v2 ($learnedCount/5)"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        headerRow.addView(TextView(host).apply {
            text = if (visionTemplateV2Expanded) "Thu gọn" else "Mở"
            textSize = 9.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.ACCENT)
        })
        card.addView(headerRow)

        if (!visionTemplateV2Expanded) return card

        card.addView(UiTheme.hairlineDivider(host, density, verticalMarginDp = 4))

        VisionTemplateSlot.entries.forEach { slot ->
            val selected = slot == selectedTemplateSlot
            val learned = VisionTemplateStore.hasTemplate(host, slot)
            val row = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = UiTheme.dp(28, density)
                setPadding(UiTheme.dp(7, density), UiTheme.dp(3, density), UiTheme.dp(7, density), UiTheme.dp(3, density))
                background = UiTheme.rounded(
                    if (selected) UiTheme.ACCENT_SUBTLE else UiTheme.BG_SURFACE,
                    if (selected) UiTheme.ACCENT else UiTheme.BORDER,
                    5f,
                    density
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiTheme.dp(3, density) }
                setOnClickListener {
                    selectedTemplateSlot = slot
                    host.scheduleRebuildRightContent(density)
                }
            }
            row.addView(TextView(host).apply {
                text = slot.label
                textSize = 9.5f
                setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (selected) UiTheme.ACCENT else UiTheme.TEXT_PRIMARY)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(host).apply {
                text = if (learned) "Đã học" else "Chưa học"
                textSize = 9.5f
                setTypeface(null, if (learned) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (learned) UiTheme.SUCCESS_TEXT else UiTheme.TEXT_MUTED)
            })
            card.addView(row)
        }

        val actionRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(3, density) }
        }
        actionRow.addView(host.makeMiniBtn("Chụp mẫu", density, endMarginDp = 4, accent = true) {
            host.captureVisionTemplateOnce(selectedTemplateSlot) {
                host.scheduleRebuildRightContent(density)
            }
        })
        if (VisionTemplateStore.hasTemplate(host, selectedTemplateSlot)) {
            actionRow.addView(host.makeMiniBtn("Xóa mẫu", density, endMarginDp = 4) {
                VisionTemplateStore.deleteTemplate(host, selectedTemplateSlot)
                host.logAndRefresh("Đã xóa mẫu v2 [${selectedTemplateSlot.label}]")
                host.scheduleRebuildRightContent(density)
            })
        }
        actionRow.addView(host.makeMiniBtn("Test khớp v2", density, endMarginDp = 0) {
            host.testVisionMatchV2Once()
        })
        card.addView(actionRow)

        return card
    }
}
