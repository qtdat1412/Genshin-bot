package com.genshin.bot

import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Helper dựng các thẻ Thống kê phiên farm, Sao lưu/Khôi phục JSON,
 * Ngân sách nhựa, Tự dừng treo máy & An toàn (Dark Matte phẳng, không emoji) cho [FloatingOverlayService].
 */
internal class OverlayBackupAndStatsUiHelper(
    private val host: FloatingOverlayService
) {

    fun buildFarmStatsStrip(density: Float): LinearLayout {
        val statsStrip = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiTheme.dp(7, density), UiTheme.dp(5, density), UiTheme.dp(7, density), UiTheme.dp(5, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(6, density) }
        }
        statsStrip.addView(TextView(host).apply {
            text = host.farmSessionStats.formatOneLineSummary()
            textSize = 9.5f
            setTextColor(UiTheme.TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiTheme.dp(6, density)
            }
        })
        statsStrip.addView(TextView(host).apply {
            text = "Xóa thống kê"
            textSize = 9f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.ACCENT)
            maxLines = 1
            setPadding(UiTheme.dp(6, density), UiTheme.dp(3, density), UiTheme.dp(6, density), UiTheme.dp(3, density))
            background = UiTheme.interactiveButtonBg(UiTheme.ACCENT_SUBTLE, UiTheme.BG_ELEVATED, UiTheme.BORDER, 5f, density)
            setOnClickListener {
                host.farmSessionStats.reset()
                host.logAndRefresh("Đã xóa thống kê phiên farm")
                host.scheduleRebuildRightContent(density)
            }
        })
        return statsStrip
    }

    fun buildBackupRow(density: Float, bottomMarginDp: Int = 6): LinearLayout {
        val backupRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (bottomMarginDp > 0) bottomMargin = UiTheme.dp(bottomMarginDp, density)
            }
        }
        backupRow.addView(host.makeMiniBtn("Sao lưu", density, endMarginDp = 4, accent = true) {
            host.handleConfigBackupExport()
        })
        backupRow.addView(host.makeMiniBtn("Khôi phục", density, endMarginDp = 0) {
            host.handleConfigBackupRestore(density)
        })
        return backupRow
    }

    fun buildResinBudgetCard(density: Float): LinearLayout {
        val budget = host.session.resinBudgetConfig
        val card = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(7, density), UiTheme.dp(8, density), UiTheme.dp(7, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 8f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = UiTheme.dp(8, density)
                bottomMargin = UiTheme.dp(2, density)
            }
        }

        val swBudget = host.createStyledSwitch("Tự dừng theo Nhựa (${budget.shortLabel()})").apply {
            textSize = 11f
            isChecked = budget.enabled
            setOnCheckedChangeListener { _, isChecked ->
                host.session.resinBudgetConfig = host.session.resinBudgetConfig.copy(enabled = isChecked)
                host.saveSafetyAndResinPrefs()
                host.scheduleRebuildRightContent(density)
            }
        }
        card.addView(swBudget)

        if (!budget.enabled) return card

        val modeRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = UiTheme.dp(4, density)
                bottomMargin = UiTheme.dp(4, density)
            }
        }
        ResinCostMode.entries.forEachIndexed { idx, mode ->
            modeRow.addView(
                host.makeChip(
                    mode.shortLabel,
                    budget.costMode == mode,
                    density,
                    endMarginDp = if (idx == 0) 4 else 0
                ) {
                    host.session.resinBudgetConfig = host.session.resinBudgetConfig.copy(costMode = mode)
                    host.saveSafetyAndResinPrefs()
                    host.scheduleRebuildRightContent(density)
                }
            )
        }
        card.addView(modeRow)

        val amountRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val resinPresets = listOf(80, 120, 160, 200)
        resinPresets.forEach { amount ->
            amountRow.addView(
                host.makeChip("$amount", budget.safeAvailableResin == amount, density, endMarginDp = 4) {
                    host.session.resinBudgetConfig = host.session.resinBudgetConfig.copy(availableResin = amount).sanitized()
                    host.saveSafetyAndResinPrefs()
                    host.scheduleRebuildRightContent(density)
                }
            )
        }
        amountRow.addView(host.makeChip("-20", false, density, endMarginDp = 4) {
            val next = (host.session.resinBudgetConfig.safeAvailableResin - 20).coerceAtLeast(0)
            host.session.resinBudgetConfig = host.session.resinBudgetConfig.copy(availableResin = next).sanitized()
            host.saveSafetyAndResinPrefs()
            host.scheduleRebuildRightContent(density)
        })
        amountRow.addView(host.makeChip("+20", false, density, endMarginDp = 0) {
            val next = (host.session.resinBudgetConfig.safeAvailableResin + 20)
                .coerceAtMost(ResinBudgetConfig.MAX_AVAILABLE_RESIN)
            host.session.resinBudgetConfig = host.session.resinBudgetConfig.copy(availableResin = next).sanitized()
            host.saveSafetyAndResinPrefs()
            host.scheduleRebuildRightContent(density)
        })
        card.addView(amountRow)
        return card
    }

    fun buildAutoStopCard(density: Float): LinearLayout {
        val card = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(7, density), UiTheme.dp(8, density), UiTheme.dp(7, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 8f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = UiTheme.dp(8, density)
                bottomMargin = UiTheme.dp(2, density)
            }
        }

        card.addView(TextView(host).apply {
            text = "Tự dừng treo máy (${host.session.autoStopConfig.shortLabel()})"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, UiTheme.dp(5, density))
        })

        val loopRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(4, density) }
        }
        loopRow.addView(TextView(host).apply {
            text = "Lượt:"
            textSize = 10.5f
            setTextColor(UiTheme.TEXT_MUTED)
            layoutParams = LinearLayout.LayoutParams(UiTheme.dp(34, density), LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        val loopPresets = listOf(0 to "Tắt", 5 to "5", 10 to "10", 20 to "20", 50 to "50")
        loopPresets.forEachIndexed { idx, (value, label) ->
            val selected = host.session.autoStopConfig.safeMaxLoops == value
            loopRow.addView(host.makeChip(label, selected, density, endMarginDp = if (idx < loopPresets.lastIndex) 4 else 0) {
                host.session.autoStopConfig = host.session.autoStopConfig.copy(maxLoops = value)
                host.saveAutoStopPrefs()
                host.scheduleRebuildRightContent(density)
            })
        }
        card.addView(loopRow)

        val minRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        minRow.addView(TextView(host).apply {
            text = "Phút:"
            textSize = 10.5f
            setTextColor(UiTheme.TEXT_MUTED)
            layoutParams = LinearLayout.LayoutParams(UiTheme.dp(34, density), LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        val minPresets = listOf(0 to "Tắt", 15 to "15p", 30 to "30p", 60 to "60p", 120 to "120p")
        minPresets.forEachIndexed { idx, (value, label) ->
            val selected = host.session.autoStopConfig.safeMaxMinutes == value
            minRow.addView(host.makeChip(label, selected, density, endMarginDp = if (idx < minPresets.lastIndex) 4 else 0) {
                host.session.autoStopConfig = host.session.autoStopConfig.copy(maxMinutes = value)
                host.saveAutoStopPrefs()
                host.scheduleRebuildRightContent(density)
            })
        }
        card.addView(minRow)

        return card
    }

    fun buildSafetyControlsCard(density: Float): LinearLayout {
        val card = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(7, density), UiTheme.dp(8, density), UiTheme.dp(7, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 8f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = UiTheme.dp(6, density)
                bottomMargin = UiTheme.dp(4, density)
            }
        }

        card.addView(TextView(host).apply {
            text = "An toàn & Giả lập tự nhiên (${host.thermalBatteryGuard.statusLabel()})"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, UiTheme.dp(4, density))
        })

        card.addView(host.createStyledSwitch("Thao tác tự nhiên").apply {
            textSize = 11f
            isChecked = host.humanizedInputEnabled
            setOnCheckedChangeListener { _, isChecked ->
                host.humanizedInputEnabled = isChecked
                host.saveSafetyAndResinPrefs()
                host.logAndRefresh(if (isChecked) "Bật Thao tác tự nhiên" else "Tắt Thao tác tự nhiên")
            }
        })

        card.addView(host.createStyledSwitch("Phím Vol- khẩn cấp (${host.emergencyKeyConfig.action.label})").apply {
            textSize = 11f
            isChecked = host.emergencyKeyConfig.enabled
            setOnCheckedChangeListener { _, isChecked ->
                host.emergencyKeyConfig = host.emergencyKeyConfig.copy(enabled = isChecked)
                host.saveSafetyAndResinPrefs()
                host.scheduleRebuildRightContent(density)
            }
        })
        if (host.emergencyKeyConfig.enabled) {
            val volRow = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiTheme.dp(4, density) }
            }
            EmergencyKeyAction.entries.forEachIndexed { idx, act ->
                volRow.addView(
                    host.makeChip(act.label, host.emergencyKeyConfig.action == act, density, endMarginDp = if (idx == 0) 4 else 0) {
                        host.emergencyKeyConfig = host.emergencyKeyConfig.copy(action = act)
                        host.saveSafetyAndResinPrefs()
                        host.scheduleRebuildRightContent(density)
                    }
                )
            }
            card.addView(volRow)
        }

        val tgCfg = host.thermalBatteryGuard.config.sanitized()
        card.addView(host.createStyledSwitch("Bảo vệ nhiệt & pin (${tgCfg.shortLabel()})").apply {
            textSize = 11f
            isChecked = tgCfg.enabled
            setOnCheckedChangeListener { _, isChecked ->
                host.updateThermalGuardConfig(tgCfg.copy(enabled = isChecked))
                host.logAndRefresh(
                    if (isChecked) "Bật Bảo vệ nhiệt & pin (${host.thermalBatteryGuard.config.shortLabel()})"
                    else "Tắt Bảo vệ nhiệt & pin"
                )
                host.scheduleRebuildRightContent(density)
            }
        })

        if (tgCfg.enabled) {
            val tempRow = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiTheme.dp(4, density) }
            }
            tempRow.addView(TextView(host).apply {
                text = "Nhiệt:"
                textSize = 10.5f
                setTextColor(UiTheme.TEXT_MUTED)
                layoutParams = LinearLayout.LayoutParams(UiTheme.dp(38, density), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            val tempPresets = listOf(41f, 43f, 45f)
            tempPresets.forEachIndexed { idx, c ->
                val selected = kotlin.math.abs(tgCfg.maxTempCelsius - c) < 0.5f
                tempRow.addView(
                    host.makeChip("${c.toInt()}°C", selected, density, if (idx < tempPresets.lastIndex) 4 else 0) {
                        host.updateThermalGuardConfig(tgCfg.copy(maxTempCelsius = c))
                        host.scheduleRebuildRightContent(density)
                    }
                )
            }
            card.addView(tempRow)

            val batRow = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            batRow.addView(TextView(host).apply {
                text = "Pin:"
                textSize = 10.5f
                setTextColor(UiTheme.TEXT_MUTED)
                layoutParams = LinearLayout.LayoutParams(UiTheme.dp(38, density), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            val batPresets = listOf(10, 15, 20, 25)
            batPresets.forEachIndexed { idx, pct ->
                batRow.addView(
                    host.makeChip("$pct%", tgCfg.minBatteryPercent == pct, density, if (idx < batPresets.lastIndex) 4 else 0) {
                        host.updateThermalGuardConfig(tgCfg.copy(minBatteryPercent = pct))
                        host.scheduleRebuildRightContent(density)
                    }
                )
            }
            card.addView(batRow)
        }

        if (host.selectedSection != MacroSection.RESIN_FARM) {
            card.addView(UiTheme.hairlineDivider(host, density, verticalMarginDp = 6))
            card.addView(buildBackupRow(density, bottomMarginDp = 0))
        }

        return card
    }
}
