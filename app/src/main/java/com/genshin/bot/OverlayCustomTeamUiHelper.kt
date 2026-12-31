package com.genshin.bot

import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Helper dựng khung gập gọn Dark Matte chỉnh preset đội hình thứ 3 (Tự chỉnh 4 Slot, tối đa 5 chặng)
 * cho [FloatingOverlayService].
 */
internal class OverlayCustomTeamUiHelper(
    private val host: FloatingOverlayService
) {

    fun buildCustomTeamPresetCollapsibleCard(density: Float): LinearLayout {
        val cfg = host.customTeamRotationConfig.sanitized()
        val card = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(6, density), UiTheme.dp(8, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(6, density) }
        }

        val header = TextView(host).apply {
            val mark = if (host.customTeamPresetExpanded) "[-]" else "[+]"
            text = "Tự chỉnh (${cfg.stages.size} chặng) $mark"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.ACCENT)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setOnClickListener {
                host.customTeamPresetExpanded = !host.customTeamPresetExpanded
                host.scheduleRebuildRightContent(density)
            }
        }
        card.addView(header)

        card.addView(TextView(host).apply {
            text = cfg.summaryLine()
            textSize = 9.5f
            setTextColor(UiTheme.TEXT_SECONDARY)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, UiTheme.dp(2, density), 0, 0)
        })

        if (!host.customTeamPresetExpanded) return card

        card.addView(UiTheme.hairlineDivider(host, density, verticalMarginDp = 5))

        fun commitStages(nextStages: List<CustomTeamStage>) {
            if (host.runningResinMode && host.useCustomTeamPreset) host.stopBot("Đổi chặng Tự chỉnh")
            host.customTeamRotationConfig = CustomTeamRotationConfig(nextStages).sanitized()
            CustomTeamRotationStore.save(host, host.customTeamRotationConfig)
            host.scheduleRebuildRightContent(density)
        }

        cfg.stages.forEachIndexed { idx, stage ->
            val row = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiTheme.dp(4, density) }
            }

            row.addView(TextView(host).apply {
                text = "Ô${stage.slot}"
                textSize = 10f
                setTypeface(null, Typeface.BOLD)
                setTextColor(UiTheme.ACCENT)
                gravity = Gravity.CENTER
                minHeight = UiTheme.dp(26, density)
                setPadding(UiTheme.dp(6, density), UiTheme.dp(2, density), UiTheme.dp(6, density), UiTheme.dp(2, density))
                background = UiTheme.interactiveButtonBg(UiTheme.ACCENT_SUBTLE, UiTheme.BG_ELEVATED, UiTheme.ACCENT, 5f, density)
                layoutParams = LinearLayout.LayoutParams(UiTheme.dp(34, density), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = UiTheme.dp(4, density)
                }
                setOnClickListener {
                    val nextSlot = (stage.slot % 4) + 1
                    val updated = cfg.stages.toMutableList()
                    updated[idx] = stage.copy(slot = nextSlot)
                    commitStages(updated)
                }
            })

            row.addView(TextView(host).apply {
                text = stage.action.label
                textSize = 9.5f
                setTextColor(UiTheme.TEXT_PRIMARY)
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                minHeight = UiTheme.dp(26, density)
                setPadding(UiTheme.dp(6, density), UiTheme.dp(2, density), UiTheme.dp(6, density), UiTheme.dp(2, density))
                background = UiTheme.interactiveButtonBg(UiTheme.BG_ELEVATED, UiTheme.BG_ROOT, UiTheme.BORDER, 5f, density)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = UiTheme.dp(4, density)
                }
                setOnClickListener {
                    val nextAction = stage.action.next()
                    val updated = cfg.stages.toMutableList()
                    updated[idx] = stage.copy(action = nextAction, durationMs = nextAction.defaultDurationMs)
                    commitStages(updated)
                }
            })

            val stepMs = if (stage.action == CustomStageAction.Q_PLUS_HOLD_CA) 400L else 150L
            row.addView(host.makeStepSmallBtn("-", density) {
                val updated = cfg.stages.toMutableList()
                updated[idx] = stage.copy(durationMs = stage.durationMs - stepMs).sanitized()
                commitStages(updated)
            }.apply { minWidth = UiTheme.dp(28, density) })
            row.addView(TextView(host).apply {
                text = "${stage.durationMs}"
                textSize = 9.5f
                setTextColor(UiTheme.TEXT_SECONDARY)
                gravity = Gravity.CENTER
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(UiTheme.dp(36, density), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            row.addView(host.makeStepSmallBtn("+", density) {
                val updated = cfg.stages.toMutableList()
                updated[idx] = stage.copy(durationMs = stage.durationMs + stepMs).sanitized()
                commitStages(updated)
            }.apply { minWidth = UiTheme.dp(28, density) })

            if (cfg.stages.size > 1) {
                row.addView(TextView(host).apply {
                    text = "x"
                    textSize = 10f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(UiTheme.DANGER_TEXT)
                    gravity = Gravity.CENTER
                    setPadding(UiTheme.dp(5, density), UiTheme.dp(2, density), UiTheme.dp(5, density), UiTheme.dp(2, density))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = UiTheme.dp(3, density) }
                    setOnClickListener {
                        val updated = cfg.stages.toMutableList()
                        updated.removeAt(idx)
                        commitStages(updated)
                    }
                })
            }

            card.addView(row)
        }

        val footerActionRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(2, density) }
        }
        if (cfg.stages.size < CustomTeamRotationConfig.MAX_STAGES) {
            footerActionRow.addView(host.makeMiniBtn("+ Chặng", density, endMarginDp = 4, accent = true) {
                val nextSlot = ((cfg.stages.lastOrNull()?.slot ?: 0) % 4) + 1
                commitStages(cfg.stages + CustomTeamStage(nextSlot, CustomStageAction.E_THEN_Q, 600L))
            })
        }
        footerActionRow.addView(host.makeMiniBtn("Mẫu chuẩn", density, endMarginDp = 0) {
            commitStages(CustomTeamRotationConfig.DEFAULT_STAGES)
        })
        card.addView(footerActionRow)

        return card
    }
}
