package com.genshin.bot

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.widget.LinearLayout

object UiTheme {
    // Hệ màu Dark Matte phẳng, thực dụng (1 màu nhấn champagne, viền mảnh 1dp, không gradient/glow)
    val BG_PANEL_MATTE = Color.parseColor("#E615181E")
    val BG_ROOT = Color.parseColor("#15181E")
    val BG_SURFACE = Color.parseColor("#1A1E26")
    val BG_ELEVATED = Color.parseColor("#20252F")
    val BG_NAV = Color.parseColor("#13161C")
    val BG_LOG = Color.parseColor("#12151B")
    val SCRIM_PANEL = Color.parseColor("#B312151B")
    val SCRIM_SIDEBAR = Color.parseColor("#C812151B")

    val BORDER = Color.parseColor("#2A303C")
    val BORDER_STRONG = Color.parseColor("#2A303C")

    // 1 màu nhấn duy nhất: vàng champagne dịu
    val ACCENT = Color.parseColor("#D4B36A")
    val ACCENT_PRESSED = Color.parseColor("#B89852")
    val ACCENT_SUBTLE = Color.parseColor("#26D4B36A")
    val ON_ACCENT = Color.parseColor("#15181E")

    // Phân cấp chữ
    val TEXT_PRIMARY = Color.parseColor("#ECEFF4")
    val TEXT_SECONDARY = Color.parseColor("#949BA8")
    val TEXT_MUTED = Color.parseColor("#767E8D")

    // Nút hành động thực dụng
    val BTN_START = Color.parseColor("#2F855A")
    val BTN_START_PRESSED = Color.parseColor("#256B48")
    val BTN_STOP = Color.parseColor("#C53030")
    val BTN_STOP_PRESSED = Color.parseColor("#9B2C2C")

    // Trạng thái ngữ nghĩa trầm
    val SUCCESS_TEXT = Color.parseColor("#68D391")
    val SUCCESS_BG = Color.parseColor("#1A2B23")
    val SUCCESS_BORDER = Color.parseColor("#2F855A")

    val WARN_TEXT = Color.parseColor("#D4B36A")
    val WARN_BG = Color.parseColor("#242018")
    val WARN_BORDER = Color.parseColor("#D4B36A")

    val DANGER_FILL = BTN_STOP
    val DANGER_PRESSED = BTN_STOP_PRESSED
    val DANGER_TEXT = Color.parseColor("#F2A6A6")
    val DANGER_BG = Color.parseColor("#29191B")
    val DANGER_BORDER = Color.parseColor("#7D2828")

    fun dp(value: Int, density: Float): Int = (value * density).toInt()

    fun hairlineDivider(context: Context, density: Float, verticalMarginDp: Int = 6): View {
        return View(context).apply {
            setBackgroundColor(BORDER)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(1, density).coerceAtLeast(1)
            ).apply {
                val m = dp(verticalMarginDp, density)
                topMargin = m
                bottomMargin = m
            }
        }
    }

    fun rounded(
        fillColor: Int,
        strokeColor: Int = Color.TRANSPARENT,
        radiusDp: Float = 12f,
        density: Float,
        strokeDp: Float = 1f
    ): GradientDrawable {
        return GradientDrawable().apply {
            cornerRadius = radiusDp * density
            setColor(fillColor)
            if (strokeColor != Color.TRANSPARENT) {
                setStroke((strokeDp * density).toInt().coerceAtLeast(1), strokeColor)
            }
        }
    }

    fun interactiveButtonBg(
        fillColor: Int,
        pressedColor: Int,
        strokeColor: Int = Color.TRANSPARENT,
        radiusDp: Float = 8f,
        density: Float
    ): StateListDrawable {
        return StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_pressed),
                rounded(pressedColor, strokeColor, radiusDp, density)
            )
            addState(
                intArrayOf(-android.R.attr.state_enabled),
                rounded(BG_ELEVATED, BORDER, radiusDp, density)
            )
            addState(
                intArrayOf(),
                rounded(fillColor, strokeColor, radiusDp, density)
            )
        }
    }

    fun rippleBg(
        fillColor: Int,
        strokeColor: Int = Color.TRANSPARENT,
        radiusDp: Float = 8f,
        density: Float
    ): RippleDrawable {
        val content = rounded(fillColor, strokeColor, radiusDp, density)
        val rippleColor = ColorStateList.valueOf(Color.parseColor("#1FFFFFFF"))
        return RippleDrawable(rippleColor, content, null)
    }
}
