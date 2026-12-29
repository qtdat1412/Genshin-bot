package com.genshin.bot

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

    /**
     * Tính kích thước panel theo tỷ lệ thu phóng 2 ngón tay [menuScale] (kẹp `0.65f..1.35f`)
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
        val minW = minOf((240f * safeDensity * DomainFarmConfig.MIN_MENU_SCALE).toInt().coerceAtLeast(1), maxW)
        val minH = minOf((190f * safeDensity * DomainFarmConfig.MIN_MENU_SCALE).toInt().coerceAtLeast(1), maxH)
        val scaledW = (baseW * scale).toInt().coerceIn(minW, maxW)
        val scaledH = (baseH * scale).toInt().coerceIn(minH, maxH)
        return scaledW to scaledH
    }

    /** Tách xung đột cử chỉ: khóa kéo 1 ngón khi đang thu phóng 2 ngón hoặc còn >= 2 ngón trên màn hình. */
    fun canDragSingleFinger(
        pointerCount: Int,
        isScaleInProgress: Boolean,
        multiTouchLocked: Boolean
    ): Boolean = pointerCount == 1 && !isScaleInProgress && !multiTouchLocked
}
