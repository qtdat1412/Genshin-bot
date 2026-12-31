package com.genshin.bot

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import java.util.Locale
import kotlin.math.roundToInt

/** Tọa độ pixel thuần Kotlin của 1 vùng ROI trên màn hình (dùng chung cho vẽ overlay & JUnit test). */
data class RoiPixelRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

data class VisionDebugRoiBox(
    val name: String,
    val roi: VisionRoi,
    val detailText: String,
    val highlighted: Boolean = false,
    val accentColor: Int? = null
)

/** Chuyển đổi tọa độ tỉ lệ ROI (0..1) sang khung pixel thực tế trên màn hình ngang/dọc. */
object VisionRoiGeometry {
    fun roiToPixelRect(roi: VisionRoi, screenWidthPx: Int, screenHeightPx: Int): RoiPixelRect {
        if (screenWidthPx <= 0 || screenHeightPx <= 0) return RoiPixelRect(0, 0, 0, 0)
        val c = roi.clamped()
        val l = (c.leftPct * screenWidthPx).roundToInt().coerceIn(0, (screenWidthPx - 1).coerceAtLeast(0))
        val t = (c.topPct * screenHeightPx).roundToInt().coerceIn(0, (screenHeightPx - 1).coerceAtLeast(0))
        val r = (c.rightPct * screenWidthPx).roundToInt().coerceIn((l + 1).coerceAtMost(screenWidthPx), screenWidthPx)
        val b = (c.bottomPct * screenHeightPx).roundToInt().coerceIn((t + 1).coerceAtMost(screenHeightPx), screenHeightPx)
        return RoiPixelRect(l, t, r, b)
    }

    fun formatCompactLabel(name: String, rawText: String, maxTextChars: Int = 26): String {
        val clean = rawText.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return "$name: --"
        val clipped = if (clean.length <= maxTextChars) clean else clean.take(maxTextChars - 1) + "..."
        return "$name: $clipped"
    }

    fun formatHeadingLabel(headingOffsetDeg: Float?): String {
        return if (headingOffsetDeg != null && headingOffsetDeg.isFinite()) {
            String.format(Locale.US, "MINIMAP: %+.1f°", headingOffsetDeg)
        } else {
            "MINIMAP: --°"
        }
    }
}

/**
 * Lớp overlay chỉ-đọc không chặn chạm (`FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`)
 * vẽ khung ROI trực quan cho nút `Test mắt` theo phong cách Dark Matte phẳng (`#E615181E`, `#2A303C`, `#D4B36A`).
 */
class VisionDebugOverlayView(
    context: Context,
    private val items: List<VisionDebugRoiBox>,
    private val screenWidthPx: Int,
    private val screenHeightPx: Int
) : View(context) {

    constructor(context: Context) : this(context, emptyList(), 0, 0)

    private val density = context.resources.displayMetrics.density

    private val strokeNormalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (1.5f * density).coerceAtLeast(1.5f)
        color = Color.argb(215, 212, 179, 106) // #D4B36A champagne bán trong suốt
    }

    private val strokeMutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (1.25f * density).coerceAtLeast(1.25f)
        color = Color.argb(180, 148, 155, 168) // #949BA8 khi ROI chưa có chữ
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(26, 212, 179, 106)
    }

    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = UiTheme.BG_PANEL_MATTE
    }

    private val labelBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (1f * density).coerceAtLeast(1f)
        color = UiTheme.BORDER
    }

    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.TEXT_PRIMARY
        textSize = 10.5f * density
        typeface = Typeface.DEFAULT_BOLD
    }

    private val labelAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiTheme.ACCENT
        textSize = 10.5f * density
        typeface = Typeface.DEFAULT_BOLD
    }

    private val customStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = (2.0f * density).coerceAtLeast(2.0f)
    }

    private val customFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val customTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 10.5f * density
        typeface = Typeface.DEFAULT_BOLD
    }

    private val tmpRect = RectF()
    private val badgeRect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val drawW = if (width > 0) width else screenWidthPx
        val drawH = if (height > 0) height else screenHeightPx
        if (drawW <= 0 || drawH <= 0) return

        val padX = 5f * density
        val padY = 3f * density
        val radius = 3f * density
        val fm = labelTextPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent

        for (item in items) {
            val px = VisionRoiGeometry.roiToPixelRect(item.roi, drawW, drawH)
            tmpRect.set(px.left.toFloat(), px.top.toFloat(), px.right.toFloat(), px.bottom.toFloat())
            val customColor = item.accentColor
            if (customColor != null) {
                customFillPaint.color = Color.argb(38, Color.red(customColor), Color.green(customColor), Color.blue(customColor))
                customStrokePaint.color = customColor
                canvas.drawRect(tmpRect, customFillPaint)
                canvas.drawRect(tmpRect, customStrokePaint)
            } else {
                canvas.drawRect(tmpRect, fillPaint)
                canvas.drawRect(tmpRect, if (item.highlighted) strokeNormalPaint else strokeMutedPaint)
            }

            val label = item.detailText
            val paint = if (customColor != null) {
                customTextPaint.color = customColor
                customTextPaint
            } else if (item.highlighted) {
                labelAccentPaint
            } else {
                labelTextPaint
            }
            val textW = paint.measureText(label)
            val badgeW = (textW + padX * 2f).coerceAtMost(drawW.toFloat() - 4f)
            val badgeH = textHeight + padY * 2f

            val badgeLeft = px.left.toFloat().coerceIn(2f, (drawW - badgeW - 2f).coerceAtLeast(2f))
            val aboveTop = px.top - badgeH - 2f * density
            val badgeTop = if (aboveTop >= 2f) {
                aboveTop
            } else {
                (px.top + 2f * density).coerceIn(2f, (drawH - badgeH - 2f).coerceAtLeast(2f))
            }

            badgeRect.set(badgeLeft, badgeTop, badgeLeft + badgeW, badgeTop + badgeH)
            canvas.drawRoundRect(badgeRect, radius, radius, labelBgPaint)
            canvas.drawRoundRect(badgeRect, radius, radius, labelBorderPaint)

            val baseline = badgeRect.top + padY - fm.ascent
            canvas.drawText(label, badgeRect.left + padX, baseline, paint)
        }
    }

    companion object {
        const val DISPLAY_DURATION_MS = 4_000L

        fun buildWindowLayoutParams(
            screenWidthPx: Int,
            screenHeightPx: Int,
            windowType: Int
        ): WindowManager.LayoutParams {
            return WindowManager.LayoutParams(
                screenWidthPx.coerceAtLeast(1),
                screenHeightPx.coerceAtLeast(1),
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
    }
}
