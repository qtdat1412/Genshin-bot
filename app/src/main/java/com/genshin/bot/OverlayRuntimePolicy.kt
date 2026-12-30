package com.genshin.bot

import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Bộ chống bấm liên tục (debounce) cho nút Pause/Resume/Stop trên overlay,
 * tránh race condition khi chạm nhanh nhiều lần liên tiếp.
 */
class ToggleDebouncer(
    private val minIntervalMs: Long = DEFAULT_DEBOUNCE_MS
) {
    private var lastAcceptedMs: Long = Long.MIN_VALUE

    fun tryAcquire(nowMs: Long): Boolean {
        if (lastAcceptedMs != Long.MIN_VALUE && nowMs >= lastAcceptedMs && (nowMs - lastAcceptedMs) < minIntervalMs) {
            return false
        }
        lastAcceptedMs = nowMs
        return true
    }

    fun reset() {
        lastAcceptedMs = Long.MIN_VALUE
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 250L
    }
}

data class OverlaySafeInsets(
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0
)

data class TwoLayerPanelLayout(
    val scale: Float,
    val baseWidthPx: Int,
    val baseHeightPx: Int,
    val outerWidthPx: Int,
    val outerHeightPx: Int,
    val innerWidthPx: Int,
    val innerHeightPx: Int
)

/**
 * Chính sách hình học & tiết kiệm CPU/pin thuần Kotlin cho FloatingOverlayService.
 */
object OverlayRuntimePolicy {
    const val TICK_PANEL_EXPANDED_MS = 500L
    const val TICK_COLLAPSED_COOLDOWN_MS = 1_000L
    const val TICK_COLLAPSED_IDLE_LOOP_MS = 2_000L

    /**
     * Tính chu kỳ đánh thức uiTickRunnable để giảm wake-up Main Thread khi treo máy 6–8 tiếng:
     * - Panel đang mở: 500ms (đồng hồ mượt)
     * - Panel thu gọn & đang hiện đếm ngược trên bong bóng: 1000ms
     * - Panel thu gọn & chạy bình thường (không có đếm ngược): 2000ms (giảm 75% wake-up)
     * - Đang tạm dừng & panel thu gọn: 0ms (ngủ hoàn toàn, không tốn CPU)
     */
    fun computeAdaptiveUiTickMs(
        expanded: Boolean,
        state: BotRunState,
        hasVisibleCooldown: Boolean
    ): Long {
        if (state == BotRunState.IDLE) return 0L
        if (expanded) return TICK_PANEL_EXPANDED_MS
        if (state == BotRunState.PAUSED) return 0L
        return if (hasVisibleCooldown) TICK_COLLAPSED_COOLDOWN_MS else TICK_COLLAPSED_IDLE_LOOP_MS
    }

    /**
     * Kẹp tọa độ bong bóng / panel nằm gọn trong vùng an toàn (tránh tai thỏ & thanh vuốt điều hướng).
     */
    fun clampInSafeBounds(
        x: Int,
        y: Int,
        viewW: Int,
        viewH: Int,
        screenW: Int,
        screenH: Int,
        insets: OverlaySafeInsets = OverlaySafeInsets()
    ): Pair<Int, Int> {
        val safeW = screenW.coerceAtLeast(1)
        val safeH = screenH.coerceAtLeast(1)
        val minX = insets.left.coerceIn(0, (safeW - 1).coerceAtLeast(0))
        val minY = insets.top.coerceIn(0, (safeH - 1).coerceAtLeast(0))
        val maxX = (safeW - insets.right.coerceAtLeast(0) - viewW.coerceAtLeast(0)).coerceAtLeast(minX)
        val maxY = (safeH - insets.bottom.coerceAtLeast(0) - viewH.coerceAtLeast(0)).coerceAtLeast(minY)
        return x.coerceIn(minX, maxX) to y.coerceIn(minY, maxY)
    }

    /**
     * Tính kích thước panel thích ứng cho cả màn dọc và màn ngang nhỏ.
     */
    fun computePanelSize(screenW: Int, screenH: Int, density: Float): Pair<Int, Int> {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val dp = { v: Int -> (v * safeDensity).toInt() }
        val safeW = screenW.coerceAtLeast(1)
        val safeH = screenH.coerceAtLeast(1)
        val maxW = (safeW * 0.94f).toInt().coerceAtLeast(minOf(dp(280), safeW))
        val maxH = (safeH * 0.90f).toInt().coerceAtLeast(minOf(dp(240), safeH))
        return minOf(dp(470), maxW) to minOf(dp(360), maxH)
    }

    fun clampMenuScale(rawScale: Float): Float = DomainFarmConfig.clampMenuScale(rawScale)

    const val MIN_PINCH_SPAN_PX = 24f

    /** Khoảng cách 2 ngón tay `hypot(dx, dy)` để tính tỷ lệ thu phóng. */
    fun computePinchDistance(x0: Float, y0: Float, x1: Float, y1: Float): Float =
        hypot(x1 - x0, y1 - y0)

    /** Tính tỷ lệ `menuScale` mới từ khoảng cách 2 ngón tay ban đầu & hiện tại, kẹp cứng trong [0.55f..1.30f]. */
    fun computePinchScale(startScale: Float, startSpanPx: Float, currentSpanPx: Float): Float {
        val safeStart = clampMenuScale(startScale)
        if (!startSpanPx.isFinite() || startSpanPx < MIN_PINCH_SPAN_PX || !currentSpanPx.isFinite() || currentSpanPx <= 0f) {
            return safeStart
        }
        return clampMenuScale(safeStart * (currentSpanPx / startSpanPx))
    }

    /** Kẹp tọa độ kéo thả 2D tự do `x in 0..maxX`, `y in 0..maxY` ra đủ 4 góc trên màn hình ngang/dọc hiện tại. */
    fun clampFreeDragPosition(
        x: Int,
        y: Int,
        viewW: Int,
        viewH: Int,
        screenW: Int,
        screenH: Int
    ): Pair<Int, Int> {
        val maxX = (screenW.coerceAtLeast(1) - viewW.coerceAtLeast(0)).coerceAtLeast(0)
        val maxY = (screenH.coerceAtLeast(1) - viewH.coerceAtLeast(0)).coerceAtLeast(0)
        return x.coerceIn(0, maxX) to y.coerceIn(0, maxY)
    }

    /**
     * Kiến trúc thu phóng 2 lớp (`0.55f..1.30f`):
     * - Lớp ngoài (`PinchDragOverlayLayout`) giữ `scale = 1f`, đổi `WindowManager.LayoutParams` theo `baseSize * menuScale`.
     * - Lớp ruột bên trong giữ `pivot = (0, 0)` và `scaleX = scaleY = menuScale`; nếu `baseSize * menuScale` chạm trần màn hình
     *   thì tự thu `innerSize = outerSize / menuScale` để phần dưới (SeekBar/nút Đóng) không bao giờ bị cắt khuất.
     */
    fun computeTwoLayerPanelLayout(
        screenW: Int,
        screenH: Int,
        density: Float,
        menuScale: Float,
        insets: OverlaySafeInsets = OverlaySafeInsets()
    ): TwoLayerPanelLayout {
        val safeW = screenW.coerceAtLeast(1)
        val safeH = screenH.coerceAtLeast(1)
        val usableW = (safeW - insets.left.coerceAtLeast(0) - insets.right.coerceAtLeast(0)).coerceAtLeast(1)
        val usableH = (safeH - insets.top.coerceAtLeast(0) - insets.bottom.coerceAtLeast(0)).coerceAtLeast(1)
        val scale = clampMenuScale(menuScale)
        val (baseW, baseH) = computePanelSize(safeW, safeH, density)
        val rawOuterW = (baseW * scale).roundToInt().coerceAtLeast(1)
        val rawOuterH = (baseH * scale).roundToInt().coerceAtLeast(1)
        val outerW = rawOuterW.coerceIn(1, usableW)
        val outerH = rawOuterH.coerceIn(1, usableH)
        val innerW = if (rawOuterW <= usableW) baseW else (outerW / scale).roundToInt().coerceAtLeast(1)
        val innerH = if (rawOuterH <= usableH) baseH else (outerH / scale).roundToInt().coerceAtLeast(1)
        return TwoLayerPanelLayout(
            scale = scale,
            baseWidthPx = baseW,
            baseHeightPx = baseH,
            outerWidthPx = outerW,
            outerHeightPx = outerH,
            innerWidthPx = innerW,
            innerHeightPx = innerH
        )
    }

    /** Kiểm tra điểm chạm màn hình có nằm trong vùng mục tiêu đã scale kèm vùng đệm (dùng cho SeekBar/nút khi 0.6x..1.25x). */
    fun isPointInScaledHitBox(
        rawX: Float,
        rawY: Float,
        viewLeftPx: Int,
        viewTopPx: Int,
        viewWidthPx: Int,
        viewHeightPx: Int,
        menuScale: Float,
        extraPadXPx: Float = 0f,
        extraPadYPx: Float = 0f
    ): Boolean {
        if (viewWidthPx <= 0 || viewHeightPx <= 0) return false
        val s = clampMenuScale(menuScale)
        val padX = extraPadXPx.coerceAtLeast(0f)
        val padY = extraPadYPx.coerceAtLeast(0f)
        val scaledW = viewWidthPx * s
        val scaledH = viewHeightPx * s
        return rawX >= viewLeftPx - padX && rawX <= viewLeftPx + scaledW + padX &&
            rawY >= viewTopPx - padY && rawY <= viewTopPx + scaledH + padY
    }

    /**
     * Tính kích thước panel theo tỷ lệ thu phóng 2 ngón tay [menuScale] (kẹp `0.55f..1.30f`)
     * và luôn nằm gọn trong khung hiển thị an toàn (trừ tai thỏ / thanh điều hướng [insets]).
     */
    fun computeScaledPanelSize(
        screenW: Int,
        screenH: Int,
        density: Float,
        menuScale: Float,
        insets: OverlaySafeInsets = OverlaySafeInsets()
    ): Pair<Int, Int> {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val scale = clampMenuScale(menuScale)
        val safeW = screenW.coerceAtLeast(1)
        val safeH = screenH.coerceAtLeast(1)
        val usableW = (safeW - insets.left.coerceAtLeast(0) - insets.right.coerceAtLeast(0)).coerceAtLeast(1)
        val usableH = (safeH - insets.top.coerceAtLeast(0) - insets.bottom.coerceAtLeast(0)).coerceAtLeast(1)
        val (baseW, baseH) = computePanelSize(safeW, safeH, safeDensity)
        val maxW = minOf((safeW * 0.96f).toInt().coerceAtLeast(1), usableW)
        val maxH = minOf((safeH * 0.94f).toInt().coerceAtLeast(1), usableH)
        val minW = minOf((220f * safeDensity * DomainFarmConfig.MIN_MENU_SCALE).toInt().coerceAtLeast(1), maxW)
        val minH = minOf((175f * safeDensity * DomainFarmConfig.MIN_MENU_SCALE).toInt().coerceAtLeast(1), maxH)
        val scaledW = (baseW * scale).roundToInt().coerceIn(minW, maxW)
        val scaledH = (baseH * scale).roundToInt().coerceIn(minH, maxH)
        return scaledW to scaledH
    }

    /** Tách xung đột cử chỉ: khóa kéo 1 ngón khi đang thu phóng 2 ngón hoặc còn >= 2 ngón trên màn hình. */
    fun canDragSingleFinger(
        pointerCount: Int,
        isScaleInProgress: Boolean,
        multiTouchLocked: Boolean
    ): Boolean = pointerCount == 1 && !isScaleInProgress && !multiTouchLocked
}
