package com.genshin.bot

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager

/** Kích thước màn hình thật (đã theo hướng xoay hiện tại), dùng chung cho 3 service. */
object ScreenMetrics {

    @Suppress("DEPRECATION")
    fun realSize(context: Context): Pair<Int, Int> {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
        if (display != null) {
            val metrics = DisplayMetrics()
            runCatching { display.getRealMetrics(metrics) }
            if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
                return metrics.widthPixels to metrics.heightPixels
            }
        }
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.maximumWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val metrics = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }
    }
}

/** Hình học menu nổi: hàm thuần để kiểm thử được mà không cần Android runtime. */
object OverlayGeometry {
    private fun dp(value: Int, density: Float): Int = (value * density).toInt()

    /** Kích thước panel: tối đa 470x360dp nhưng không bao giờ vượt quá màn hình (kể cả ngang). */
    fun panelSize(screenW: Int, screenH: Int, density: Float): Pair<Int, Int> {
        val maxW = (screenW * 0.94f).toInt().coerceAtLeast(minOf(dp(280, density), screenW))
        val maxH = (screenH * 0.90f).toInt().coerceAtLeast(minOf(dp(240, density), screenH))
        return minOf(dp(470, density), maxW) to minOf(dp(360, density), maxH)
    }

    fun sidebarWidth(panelW: Int, density: Float): Int =
        if (panelW < dp(400, density)) dp(100, density) else dp(116, density)

    /** Panel thấp (màn ngang nhỏ) thì thu log về 2 dòng để chừa chỗ cho nút Tạm dừng/Dừng. */
    fun miniLogMaxLines(panelH: Int, density: Float): Int =
        if (panelH < dp(330, density)) 2 else 3

    fun markerBarWidth(screenW: Int, density: Float): Int =
        minOf(dp(520, density), (screenW - dp(24, density)).coerceAtLeast(1))

    /** Hệ số downsample (luỹ thừa 2) để cạnh dài nhất không vượt quá maxSidePx quá nhiều. */
    fun sampleSize(width: Int, height: Int, maxSidePx: Int): Int {
        if (width <= 0 || height <= 0 || maxSidePx <= 0) return 1
        var sample = 1
        val longest = maxOf(width, height)
        while (longest / (sample * 2) >= maxSidePx) sample *= 2
        return sample
    }
}
