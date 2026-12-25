package com.genshin.bot

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable

object UiTheme {
    // Flat dark Android utility palette (single accent, 1dp borders, no gradients/glow)
    val BG_ROOT = Color.parseColor("#121214")
    val BG_SURFACE = Color.parseColor("#1C1C20")
    val BG_ELEVATED = Color.parseColor("#26262C")
    val BG_NAV = Color.parseColor("#161619")
    val BG_LOG = Color.parseColor("#141417")
    val SCRIM_PANEL = Color.parseColor("#D6121214")
    val SCRIM_SIDEBAR = Color.parseColor("#E3161619")

    val BORDER = Color.parseColor("#2E2E35")
    val BORDER_STRONG = Color.parseColor("#3F3F48")

    // Single accent color
    val ACCENT = Color.parseColor("#E5A93C")
    val ACCENT_PRESSED = Color.parseColor("#C9922F")
    val ACCENT_SUBTLE = Color.parseColor("#292216")
    val ON_ACCENT = Color.parseColor("#121214")

    // Text hierarchy
    val TEXT_PRIMARY = Color.parseColor("#F4F4F6")
    val TEXT_SECONDARY = Color.parseColor("#A1A1AA")
    val TEXT_MUTED = Color.parseColor("#71717A")

    // Semantic status
    val SUCCESS_TEXT = Color.parseColor("#4ADE80")
    val SUCCESS_BG = Color.parseColor("#16291E")
    val SUCCESS_BORDER = Color.parseColor("#274D36")

    val WARN_TEXT = Color.parseColor("#FBBF24")
    val WARN_BG = Color.parseColor("#2B2415")
    val WARN_BORDER = Color.parseColor("#57451D")

    val DANGER_FILL = Color.parseColor("#991B1B")
    val DANGER_PRESSED = Color.parseColor("#7F1D1D")
    val DANGER_TEXT = Color.parseColor("#FCA5A5")
    val DANGER_BG = Color.parseColor("#2B181A")
    val DANGER_BORDER = Color.parseColor("#5C2428")

    fun dp(value: Int, density: Float): Int = (value * density).toInt()

    fun rounded(
        fillColor: Int,
        strokeColor: Int = Color.TRANSPARENT,
        radiusDp: Float = 10f,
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
        radiusDp: Float = 10f,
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
        radiusDp: Float = 10f,
        density: Float
    ): RippleDrawable {
        val content = rounded(fillColor, strokeColor, radiusDp, density)
        val rippleColor = ColorStateList.valueOf(Color.parseColor("#26FFFFFF"))
        return RippleDrawable(rippleColor, content, null)
    }
}
