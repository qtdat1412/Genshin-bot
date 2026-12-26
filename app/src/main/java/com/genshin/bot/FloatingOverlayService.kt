package com.genshin.bot

import android.app.Service
import android.content.Intent
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.random.Random

class FloatingOverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var bubbleContainer: FrameLayout
    private lateinit var bubbleBorderView: View
    private lateinit var bubbleStatusDot: View
    private lateinit var bubbleCooldownText: TextView

    private lateinit var panelView: View
    private lateinit var panelServiceBadge: TextView
    private lateinit var panelStatsText: TextView
    private lateinit var panelMiniLogText: TextView
    private lateinit var btnPauseResume: TextView
    private lateinit var btnStopNow: TextView
    private lateinit var opacityLabelText: TextView
    private lateinit var rightContentContainer: LinearLayout

    private var panelBgImageView: ImageView? = null
    private var markerOverlayView: View? = null

    private val tabViews = mutableMapOf<MacroSection, TextView>()
    private val modeSwitches = mutableMapOf<MacroMode, Switch>()

    private val handler = Handler(Looper.getMainLooper())

    // Handler riêng cho việc dàn lại cửa sổ khi xoay màn hình: handler chính bị xoá sạch mỗi lần Pause/Stop.
    private val layoutHandler = Handler(Looper.getMainLooper())
    private var resinResumeIndex = 0
    private var lastToggleAtMs = 0L
    private var sidebarView: View? = null
    private var displayListenerRegistered = false

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                scheduleRelayoutForScreenChange()
            }
        }
    }

    // Đồng hồ đơn điệu: không bị lệch khi giờ hệ thống đổi lúc treo máy qua đêm.
    private fun nowMs(): Long = SystemClock.elapsedRealtime()
    private val session = BotSessionController(maxLogLines = 3)

    @Volatile
    private var runningResinMode = false
    private var expanded = false
    private var overlayMode = OverlayMode.NONE
    private var runToken = 0
    private var nextRunAtMs = 0L
    private var suppressSwitchEvents = false
    private var currentMode = MacroMode.DIALOG_SKIP
    private var selectedSection = MacroSection.entries.first()
    private var uiAlphaPercent = 95

    private var resinEnabled = false
    private var selectedResinTeam: ResinTeam? = null
    private var selectedCustomRotationId: String? = null
    private var customRotations: List<CustomRotation> = emptyList()
    private var editingRotationDraft: CustomRotation? = null
    private var activeResinPlan: ResinPlan? = null
    private var learnedQSamples: Array<LearnedBurstSample?> = arrayOfNulls(4)
    private var smartSkipLootConfig: SmartSkipLootConfig = SmartSkipLootConfig()
    private var multiTapConfig: MultiTapConfig = MultiTapConfig()
    private var samplingPeekInProgress = false
    private var resinFirstEntryFromDoor = true
    private var resinFirstGuideDismissed = false

    private var bubbleBitmap: Bitmap? = null
    private var panelBgDrawable: Drawable? = null

    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var panelParams: WindowManager.LayoutParams

    private enum class OverlayMode {
        NONE,
        PREVIEW,
        CALIBRATE,
        MULTI_TAP_POINTS
    }

    private val uiTickRunnable = object : Runnable {
        override fun run() {
            if (!session.isActive) {
                updateCooldownUi(0)
                return
            }
            val now = nowMs()
            if (session.isRunning) {
                val autoStopReason = checkActiveStopReason(now)
                if (autoStopReason != null) {
                    stopBot(autoStopReason)
                    Toast.makeText(this@FloatingOverlayService, autoStopReason, Toast.LENGTH_SHORT).show()
                    return
                }
            }
            val remainMs = if (session.isRunning) nextRunAtMs - now else 0L
            val sec = if (remainMs > 200L) ceil(remainMs / 1000.0).toInt() else 0
            updateCooldownUi(sec)
            updateStatsUi()
            handler.postDelayed(this, 500L)
        }
    }

    private fun checkActiveStopReason(now: Long): String? {
        session.checkAutoStop(now)?.let { return it }
        if (!session.isRunning || runningResinMode) return null
        return when (currentMode) {
            MacroMode.DIALOG_SKIP, MacroMode.COLLECT_TAP ->
                smartSkipLootConfig.checkAutoStop(currentMode, session.loopCount)
            MacroMode.MULTI_TAP ->
                multiTapConfig.checkAutoStop(session.loopCount)
            else -> null
        }
    }

    private fun resolveActiveModeSteps(): List<TapStep> {
        return when (currentMode) {
            MacroMode.DIALOG_SKIP -> smartSkipLootConfig.scaleSteps(currentMode.steps)
            MacroMode.COLLECT_TAP -> {
                val (ix, iy) = ButtonCoordsStore.get(this, BotButton.INTERACT)
                smartSkipLootConfig.scaleSteps(listOf(TapStep(ix, iy, 260L, 110L)))
            }
            MacroMode.MULTI_TAP -> multiTapConfig.toSteps()
            else -> currentMode.resolveSteps(this)
        }
    }

    private fun resolveActiveLoopDelayMs(): Long {
        return when (currentMode) {
            MacroMode.DIALOG_SKIP, MacroMode.COLLECT_TAP ->
                smartSkipLootConfig.scaleLoopDelay(currentMode.loopDelayMs)
            MacroMode.MULTI_TAP -> 40L
            else -> currentMode.loopDelayMs
        }
    }

    // ==================== MACRO EXECUTION ====================
    private fun scheduleLoop(token: Int, delayMs: Long = 0L) {
        if (delayMs >= 1500L) {
            nextRunAtMs = nowMs() + delayMs
        } else {
            nextRunAtMs = 0L
            updateCooldownUi(0)
        }

        handler.postDelayed({
            if (!session.isRunning || runningResinMode || token != runToken) return@postDelayed
            nextRunAtMs = 0L
            updateCooldownUi(0)

            val now = nowMs()
            val stopReason = checkActiveStopReason(now)
            if (stopReason != null) {
                stopBot(stopReason)
                Toast.makeText(this, stopReason, Toast.LENGTH_SHORT).show()
                return@postDelayed
            }

            val service = BotAccessibilityService.instance
            if (service == null) {
                logAndRefresh("Thiếu Trợ năng — đang chờ bật lại")
                scheduleLoop(token, 1000L)
                return@postDelayed
            }

            val steps = resolveActiveModeSteps()
            if (steps.isEmpty()) {
                stopBot("Chế độ này chưa có bước bấm")
                return@postDelayed
            }

            logAndRefresh("${currentMode.label} • Lượt #${session.nextLoopNumber}")

            runSteps(service, steps, 0, token) {
                if (session.isRunning && !runningResinMode && token == runToken) {
                    session.recordLoop()
                    val afterStop = checkActiveStopReason(nowMs())
                    if (afterStop != null) {
                        stopBot(afterStop)
                        Toast.makeText(this, afterStop, Toast.LENGTH_SHORT).show()
                    } else {
                        val baseLoop = resolveActiveLoopDelayMs()
                        val nextDelay = if (currentMode == MacroMode.MULTI_TAP) {
                            baseLoop
                        } else {
                            (baseLoop + Random.nextLong(0L, 220L)).coerceAtLeast(100L)
                        }
                        scheduleLoop(token, nextDelay)
                    }
                }
            }
        }, delayMs)
    }

    private fun runSteps(
        service: BotAccessibilityService,
        steps: List<TapStep>,
        index: Int,
        token: Int,
        onFinished: () -> Unit
    ) {
        if (!session.isRunning || runningResinMode || token != runToken || index >= steps.size) {
            onFinished()
            return
        }
        val step = steps[index]
        service.tapPercent(
            step.xPct,
            step.yPct,
            shouldContinue = { session.isRunning && !runningResinMode && token == runToken }
        ) {
            if (!session.isRunning || runningResinMode || token != runToken) return@tapPercent
            val halfJitter = (step.jitterMs / 2L).coerceAtLeast(0L)
            val jitter = if (halfJitter > 0L) Random.nextLong(-halfJitter, halfJitter + 1L) else 0L
            val wait = (step.delayMs + jitter).coerceAtLeast(80L)
            handler.postDelayed({
                runSteps(service, steps, index + 1, token, onFinished)
            }, wait)
        }
    }

    private fun currentSelectedResinPlan(): ResinPlan? {
        val cid = selectedCustomRotationId
        if (!cid.isNullOrBlank()) {
            val rot = customRotations.firstOrNull { it.id == cid }
            if (rot != null) return RotationCompiler.plan(rot)
            selectedCustomRotationId = null
        }
        return selectedResinTeam?.let { ResinDomainConfig.presetPlan(it) }
    }

    private fun startResinPlan(plan: ResinPlan) {
        val now = nowMs()
        if (now - lastToggleAtMs < 250L) return
        lastToggleAtMs = now

        if (BotAccessibilityService.instance == null) {
            logAndRefresh("Chưa bật Trợ năng — vào app bật bước 2")
            return
        }
        if (plan.steps.isEmpty()) {
            logAndRefresh("Combo ${plan.displayName} chưa có bước nào")
            return
        }

        runningResinMode = true
        activeResinPlan = plan
        editingRotationDraft = null
        nextRunAtMs = 0L
        runToken++
        val token = runToken
        resinResumeIndex = 0
        handler.removeCallbacksAndMessages(null)
        session.start(now, "Bí cảnh (${plan.displayName})")

        suppressSwitchEvents = true
        modeSwitches.values.forEach { it.isChecked = false }
        suppressSwitchEvents = false

        val fromDoor = resinFirstEntryFromDoor
        val moveDuration = if (fromDoor) {
            ResinDomainConfig.DOOR_TO_KEY_MS
        } else {
            ResinDomainConfig.RETRY_TO_KEY_MS
        }

        collapsePanel()
        refreshPanelInfo()
        handler.post(uiTickRunnable)

        handler.postDelayed({
            if (!session.isRunning || !runningResinMode || token != runToken) return@postDelayed
            val service = BotAccessibilityService.instance
            if (service == null) {
                stopBot("Mất kết nối Trợ năng")
                return@postDelayed
            }
            if (fromDoor) resinFirstEntryFromDoor = false
            runOpenKeyThenCombo(service, plan, moveDuration, token)
        }, 400L)
    }

    private fun runOpenKeyThenCombo(
        service: BotAccessibilityService,
        plan: ResinPlan,
        moveDuration: Long,
        token: Int
    ) {
        if (!session.isRunning || !runningResinMode || token != runToken) return

        val afterMove: () -> Unit = {
            if (session.isRunning && runningResinMode && token == runToken) {
                logAndRefresh("Mở chìa bí cảnh")
                handler.postDelayed({
                    if (!session.isRunning || !runningResinMode || token != runToken) return@postDelayed
                    val (ix, iy) = ButtonCoordsStore.get(this, BotButton.INTERACT)
                    service.tapPercent(ix, iy, shouldContinue = { resinAlive(token) }) {
                        if (!session.isRunning || !runningResinMode || token != runToken) return@tapPercent
                        handler.postDelayed({
                            if (!session.isRunning || !runningResinMode || token != runToken) return@postDelayed
                            service.tapPercent(ix, iy, shouldContinue = { resinAlive(token) }) {
                                if (!session.isRunning || !runningResinMode || token != runToken) return@tapPercent
                                scheduleResinLoop(plan, token, ResinDomainConfig.AFTER_KEY_TAP_WAIT_MS)
                            }
                        }, 260L)
                    }
                }, 220L)
            }
        }

        val doMove: () -> Unit = {
            if (session.isRunning && runningResinMode && token == runToken) {
                if (moveDuration > 0L) {
                    val (jx, jy) = ButtonCoordsStore.get(this, BotButton.JOYSTICK)
                    val (endX, endY) = ResinDomainConfig.computeJoystickDragTarget(jx, jy)
                    logAndRefresh("Di chuyển tới chìa (${moveDuration}ms)")
                    service.dragAndHoldPercent(
                        startXPct = jx,
                        startYPct = jy,
                        endXPct = endX,
                        endYPct = endY,
                        holdMs = moveDuration,
                        dragMs = 140L,
                        jitterPx = 0,
                        shouldContinue = { resinAlive(token) },
                        onCancelled = {
                            if (resinAlive(token)) {
                                logAndRefresh("Kéo cần đi bị hệ thống hủy — tiếp tục mở chìa")
                            }
                        }
                    ) { afterMove() }
                } else {
                    afterMove()
                }
            }
        }

        if (moveDuration >= ResinDomainConfig.DOOR_TO_KEY_MS) {
            service.tapPercent(
                ResinDomainConfig.DISMISS_POPUP_X,
                ResinDomainConfig.DISMISS_POPUP_Y,
                jitterPx = 4,
                shouldContinue = { resinAlive(token) }
            ) {
                if (!session.isRunning || !runningResinMode || token != runToken) return@tapPercent
                handler.postDelayed({ doMove() }, 320L)
            }
        } else {
            doMove()
        }
    }

    private fun resinAlive(token: Int): Boolean =
        session.isRunning && runningResinMode && token == runToken

    private fun scheduleResinLoop(plan: ResinPlan, token: Int, delayMs: Long = 0L, startIndex: Int = 0) {
        handler.postDelayed({
            if (!resinAlive(token)) return@postDelayed

            val steps = plan.steps
            if (steps.isEmpty()) {
                stopBot("Combo ${plan.displayName} trống")
                return@postDelayed
            }

            // Tạm dừng đúng lúc vừa xong bước cuối: coi như lượt đó đã hoàn tất.
            var resumeAt = startIndex.coerceAtLeast(0)
            if (resumeAt >= steps.size) {
                session.recordLoop()
                resumeAt = 0
                resinResumeIndex = 0
            }

            val stopReason = session.checkAutoStop(nowMs())
            if (stopReason != null) {
                stopBot(stopReason)
                Toast.makeText(this, stopReason, Toast.LENGTH_SHORT).show()
                return@postDelayed
            }

            val service = BotAccessibilityService.instance
            if (service == null) {
                logAndRefresh("Thiếu Trợ năng — đang chờ bật lại")
                scheduleResinLoop(plan, token, 1000L, resumeAt)
                return@postDelayed
            }

            if (resumeAt == 0) {
                logAndRefresh("Combo ${plan.displayName} • Lượt #${session.nextLoopNumber}")
            } else {
                logAndRefresh("Tiếp tục combo ${plan.displayName} (bước ${resumeAt + 1}/${steps.size})")
            }

            runResinSteps(service, steps, resumeAt, token) {
                if (resinAlive(token)) {
                    // Chỉ tính lượt khi đã chạy xong, để "tự dừng N lượt" không cắt ngang lượt thứ N.
                    session.recordLoop()
                    resinResumeIndex = 0
                    val afterStop = session.checkAutoStop(nowMs())
                    if (afterStop != null) {
                        stopBot(afterStop)
                        Toast.makeText(this, afterStop, Toast.LENGTH_SHORT).show()
                    } else {
                        val nextDelay = (ResinDomainConfig.LOOP_COOLDOWN_MS + Random.nextLong(0L, 180L))
                            .coerceAtLeast(150L)
                        scheduleResinLoop(plan, token, nextDelay)
                    }
                }
            }
        }, delayMs)
    }

    private fun runResinSteps(
        service: BotAccessibilityService,
        steps: List<ResinAction>,
        index: Int,
        token: Int,
        onFinished: () -> Unit
    ) {
        if (!resinAlive(token) || index >= steps.size) {
            onFinished()
            return
        }
        val step = steps[index]
        val (xPct, yPct) = ButtonCoordsStore.get(this, step.button)
        val alive: () -> Boolean = { resinAlive(token) }
        val advance: (Long) -> Unit = { baseWait ->
            if (resinAlive(token)) {
                // Bước này đã bấm xong: nếu tạm dừng ở đây thì tiếp tục từ bước kế, không bấm lại (tránh đổi nhân vật sai).
                resinResumeIndex = index + 1
                val halfJitter = (step.jitterMs / 2L).coerceAtLeast(0L)
                val jitter = if (halfJitter > 0L) Random.nextLong(-halfJitter, halfJitter + 1L) else 0L
                val minWait = if (step.type == ResinActionType.WAIT) 50L else 80L
                val wait = (baseWait + jitter).coerceAtLeast(minWait)
                handler.postDelayed({
                    runResinSteps(service, steps, index + 1, token, onFinished)
                }, wait)
            }
        }

        when (step.type) {
            ResinActionType.HOLD -> {
                logAndRefresh("${step.name} (${step.holdMs}ms)")
                service.holdPercent(
                    xPct,
                    yPct,
                    step.holdMs.coerceAtLeast(200L),
                    shouldContinue = alive,
                    onCancelled = {
                        if (resinAlive(token)) logAndRefresh("${step.name}: bị hủy — sang bước kế")
                    }
                ) {
                    advance(step.delayMs)
                }
            }
            ResinActionType.CHECK_BURST_Q -> {
                val learned = if (step.slot in 1..4) learnedQSamples[step.slot - 1] else null
                val burstStatus = ScreenCaptureService.instance?.inspectBurst(xPct, yPct, learned)
                when {
                    burstStatus?.ready == true -> {
                        logAndRefresh(
                            "${step.name}: Đầy (${burstStatus.reason}, S=${"%.2f".format(burstStatus.avgRingSat)})"
                        )
                        service.tapPercent(xPct, yPct, shouldContinue = alive) { advance(step.burstWaitMs) }
                    }
                    burstStatus == null -> {
                        logAndRefresh("${step.name}: Bấm thẳng (Soi Q tắt)")
                        service.tapPercent(xPct, yPct, shouldContinue = alive) { advance(step.delayMs) }
                    }
                    else -> {
                        logAndRefresh(
                            "${step.name}: Chưa đầy (${burstStatus.reason}, S=${"%.2f".format(burstStatus.avgRingSat)})"
                        )
                        val (fx, fy) = ButtonCoordsStore.get(this, step.fallbackButton)
                        service.tapPercent(fx, fy, shouldContinue = alive) { advance(step.fallbackWaitMs) }
                    }
                }
            }
            ResinActionType.TAP -> {
                logAndRefresh(step.name)
                service.tapPercent(xPct, yPct, shouldContinue = alive) { advance(step.delayMs) }
            }
            ResinActionType.DASH -> {
                val (dx, dy) = ButtonCoordsStore.getDash(this)
                logAndRefresh(step.name)
                service.tapPercent(dx, dy, shouldContinue = alive) { advance(step.delayMs) }
            }
            ResinActionType.WAIT -> {
                logAndRefresh(step.name)
                advance(step.delayMs)
            }
        }
    }

    // ==================== SERVICE LIFECYCLE ====================
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Bấm "Bật menu nổi" lần nữa khi bot đang chạy không được đổi chế độ giữa chừng.
        if (!session.isActive) intent?.getStringExtra(EXTRA_MODE)?.let { name ->
            currentMode = runCatching { MacroMode.valueOf(name) }.getOrDefault(MacroMode.DIALOG_SKIP)
            selectedSection = currentMode.section
        }
        BotAccessibilityService.onEmergencyStop = {
            if (!session.isActive) {
                false
            } else {
                // Đăng lên layoutHandler (không bị handler.removeCallbacksAndMessages(null) xóa nhầm).
                layoutHandler.post {
                    if (session.isActive) {
                        stopBot("Dừng khẩn cấp (Vol-)")
                        Toast.makeText(this, "GenshinBot: Đã dừng khẩn cấp", Toast.LENGTH_SHORT).show()
                    }
                }
                true
            }
        }
        if (!::bubbleContainer.isInitialized) {
            loadSavedPrefs()
            bubbleBitmap = loadBubbleBitmap()
            panelBgDrawable = loadPanelDrawable()
            initOverlays()
        }
        if (intent?.action == ACTION_RELOAD_BG) {
            reloadPanelBackground()
            expandPanel()
        }
        refreshPanelInfo()
        return START_STICKY
    }

    private fun loadSavedPrefs() {
        val prefs = getSharedPreferences(PREFS_OVERLAY, MODE_PRIVATE)
        val state = OverlayPrefsStore.load(prefs)
        uiAlphaPercent = state.panelAlpha
        resinFirstGuideDismissed = state.resinGuideDismissed
        session.autoStopConfig = state.autoStopConfig
        selectedResinTeam = state.selectedResinTeam
        customRotations = CustomRotationStore.load(this)
        selectedCustomRotationId = state.selectedCustomRotationId
            ?.takeIf { id -> customRotations.any { it.id == id } }
        learnedQSamples = BurstSampleStore.load(this)
        smartSkipLootConfig = SmartSkipLootStore.load(this)
        multiTapConfig = MultiTapStore.load(this)
    }

    private fun saveAutoStopPrefs() {
        getSharedPreferences(PREFS_OVERLAY, MODE_PRIVATE)
            .edit()
            .putInt(KEY_AUTO_STOP_LOOPS, session.autoStopConfig.safeMaxLoops)
            .putInt(KEY_AUTO_STOP_MINUTES, session.autoStopConfig.safeMaxMinutes)
            .apply()
    }

    private fun saveResinSelectionPrefs(team: ResinTeam?, customId: String?) {
        selectedResinTeam = team
        selectedCustomRotationId = customId
        getSharedPreferences(PREFS_OVERLAY, MODE_PRIVATE)
            .edit()
            .putString(KEY_RESIN_TEAM, team?.name ?: "")
            .putString(OverlayPrefsStore.KEY_CUSTOM_ROTATION_ID, customId ?: "")
            .apply()
    }

    private fun loadBubbleBitmap(): Bitmap? {
        val candidates = listOf(
            "7.5.ui_icons/overlaybubble_small.png",
            "overlaybubble_small.png",
            "bubble_small.png",
            "bubble_small.webp",
            "bubble_small.jpg",
            "bubble_small.jpeg"
        )
        for (name in candidates) {
            val bmp = runCatching { decodeSampledAsset(name, 256) }.getOrNull()
            if (bmp != null) return bmp
        }
        return null
    }

    private fun decodeSampledAsset(name: String, maxSidePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        assets.open(name).use { BitmapFactory.decodeStream(it, null, bounds) }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = OverlayGeometry.sampleSize(bounds.outWidth, bounds.outHeight, maxSidePx)
        }
        return assets.open(name).use { BitmapFactory.decodeStream(it, null, opts) }
    }

    private fun decodeSampledFile(path: String, maxSidePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = OverlayGeometry.sampleSize(bounds.outWidth, bounds.outHeight, maxSidePx)
        }
        return BitmapFactory.decodeFile(path, opts)
    }

    private fun loadPanelDrawable(): Drawable? {
        val customFile = File(filesDir, CUSTOM_PANEL_BG_FILE)
        if (customFile.exists() && customFile.length() > 0L) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val source = ImageDecoder.createSource(customFile)
                    return ImageDecoder.decodeDrawable(
                        source,
                        ImageDecoder.OnHeaderDecodedListener { decoder, info, _ ->
                            val w = info.size.width
                            val h = info.size.height
                            val maxSide = 1280
                            if (w > maxSide || h > maxSide) {
                                val scale = maxSide.toFloat() / maxOf(w, h).toFloat()
                                decoder.setTargetSize(
                                    (w * scale).toInt().coerceAtLeast(1),
                                    (h * scale).toInt().coerceAtLeast(1)
                                )
                            }
                        }
                    )
                } else {
                    val bmp = decodeSampledFile(customFile.absolutePath, 1280)
                    if (bmp != null) return BitmapDrawable(resources, bmp)
                }
            }
        }

        val candidates = listOf(
            "7.5.ui_icons/overlaypanel_large.png",
            "overlaypanel_large.png",
            "panel_large.webp",
            "panel_large.gif",
            "panel_large.png",
            "panel_large.jpg",
            "panel_large.jpeg"
        )
        for (name in candidates) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    return ImageDecoder.decodeDrawable(
                        ImageDecoder.createSource(assets, name),
                        ImageDecoder.OnHeaderDecodedListener { decoder, info, _ ->
                            val w = info.size.width
                            val h = info.size.height
                            val maxSide = 1280
                            if (w > maxSide || h > maxSide) {
                                val scale = maxSide.toFloat() / maxOf(w, h).toFloat()
                                decoder.setTargetSize(
                                    (w * scale).toInt().coerceAtLeast(1),
                                    (h * scale).toInt().coerceAtLeast(1)
                                )
                            }
                        }
                    )
                } else {
                    val bmp = decodeSampledAsset(name, 1280)
                    if (bmp != null) return BitmapDrawable(resources, bmp)
                }
            }
        }
        return null
    }

    private fun releaseDrawable(old: Drawable?) {
        if (old == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { (old as? AnimatedImageDrawable)?.stop() }
        }
        if (old is BitmapDrawable) {
            val bmp = old.bitmap
            if (bmp != null && !bmp.isRecycled) {
                runCatching { bmp.recycle() }
            }
        }
    }

    private fun reloadPanelBackground() {
        stopPanelAnimation()
        val oldDrawable = panelBgDrawable
        panelBgImageView?.setImageDrawable(null)
        panelBgDrawable = loadPanelDrawable()
        panelBgImageView?.let { iv ->
            iv.setImageDrawable(panelBgDrawable)
            iv.visibility = if (panelBgDrawable != null) View.VISIBLE else View.GONE
        }
        if (oldDrawable !== panelBgDrawable) {
            releaseDrawable(oldDrawable)
        }
        if (expanded) {
            startPanelAnimation()
        }
    }

    private fun openPanelBgPicker() {
        collapsePanel()
        val intent = Intent(this, PanelBgPickerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(intent) }
            .onFailure {
                Toast.makeText(this, "Không mở được bộ chọn ảnh", Toast.LENGTH_SHORT).show()
                expandPanel()
            }
    }

    private fun resetCustomPanelBg() {
        val customFile = File(filesDir, CUSTOM_PANEL_BG_FILE)
        if (customFile.exists()) customFile.delete()
        reloadPanelBackground()
        logAndRefresh("Đã đặt lại ảnh nền mặc định")
        Toast.makeText(this, "Đã về ảnh nền mặc định", Toast.LENGTH_SHORT).show()
    }

    private fun startColorCapturePermission() {
        collapsePanel()
        val intent = Intent(this, ScreenCapturePermissionActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(intent) }
            .onFailure {
                Toast.makeText(this, "Không mở được xin quyền soi màu", Toast.LENGTH_SHORT).show()
                expandPanel()
            }
    }

    /**
     * Tạm ẩn menu 180ms trước khi đọc MediaProjection để không chụp dính chính bảng menu nổi
     * nếu menu đang đè lên vị trí nút Q (0.65, 0.855).
     */
    private fun sampleWithHiddenPanel(onSample: () -> Unit) {
        if (ScreenCaptureService.instance == null) {
            logAndRefresh("Chưa bật Soi Q — bấm nút Soi Q bên dưới")
            Toast.makeText(this, "Hãy bấm 'Soi Q' để cấp quyền trước", Toast.LENGTH_SHORT).show()
            return
        }
        if (samplingPeekInProgress) return
        samplingPeekInProgress = true
        val hidePanel = expanded && ::panelView.isInitialized && panelView.isAttachedToWindow
        if (hidePanel) {
            panelView.visibility = View.INVISIBLE
            layoutHandler.postDelayed({
                try {
                    onSample()
                } finally {
                    if (::panelView.isInitialized) panelView.visibility = View.VISIBLE
                    samplingPeekInProgress = false
                }
            }, 180L)
        } else {
            try {
                onSample()
            } finally {
                samplingPeekInProgress = false
            }
        }
    }

    private fun learnBurstColorForSlot(slot: Int, density: Float) {
        if (slot !in 1..4) return
        sampleWithHiddenPanel {
            val (qx, qy) = ButtonCoordsStore.get(this, BotButton.BURST_Q)
            val m = ScreenCaptureService.instance?.captureBurstSample(qx, qy)
            if (m == null) {
                logAndRefresh("Học Q NV$slot: Chưa có khung hình")
                Toast.makeText(this, "Chưa có khung hình — thử lại sau 1 giây", Toast.LENGTH_SHORT).show()
                return@sampleWithHiddenPanel
            }
            if (!PixelColorSampler.isPlausibleChargedSample(m)) {
                logAndRefresh("Học Q NV$slot: Nút Q quá tối/xám (chưa đầy)")
                Toast.makeText(
                    this,
                    "Màu tại nút Q quá tối/xám — hãy đứng sân NV$slot khi Q sáng đầy rồi học lại",
                    Toast.LENGTH_LONG
                ).show()
                return@sampleWithHiddenPanel
            }
            val learned = PixelColorSampler.learnBurstSample(m)
            learnedQSamples[slot - 1] = learned
            BurstSampleStore.save(this, slot, learned)
            val msg = "Đã học màu Q NV$slot (${learned.shortLabel()})"
            logAndRefresh(msg)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            if (selectedSection == MacroSection.RESIN_FARM && ::rightContentContainer.isInitialized) {
                rebuildRightContent(density)
            }
        }
    }

    private fun clearLearnedBurstSamples(density: Float) {
        learnedQSamples = arrayOfNulls(4)
        BurstSampleStore.clearAll(this)
        logAndRefresh("Đã xóa mẫu Q đã học — về soi 7 hệ tự động")
        Toast.makeText(this, "Đã về soi màu 7 nguyên tố tự động", Toast.LENGTH_SHORT).show()
        if (selectedSection == MacroSection.RESIN_FARM && ::rightContentContainer.isInitialized) {
            rebuildRightContent(density)
        }
    }

    private fun testBurstColor() {
        sampleWithHiddenPanel {
            val (qx, qy) = ButtonCoordsStore.get(this, BotButton.BURST_Q)
            val learnedSlot1 = learnedQSamples.getOrNull(0)
            val res = ScreenCaptureService.instance?.inspectBurst(qx, qy, learnedSlot1)
            if (res == null) {
                logAndRefresh("Test Q: Chưa có khung hình")
                Toast.makeText(this, "Chưa có khung hình từ Soi Q", Toast.LENGTH_SHORT).show()
                return@sampleWithHiddenPanel
            }
            val statusLabel = if (res.ready) "ĐẦY" else "CHƯA"
            val logMsg = "Test Q: $statusLabel (${res.reason}) S=${"%.2f".format(res.avgRingSat)} V=${"%.2f".format(res.avgRingVal)}"
            logAndRefresh(logMsg)
            Toast.makeText(this, logMsg, Toast.LENGTH_LONG).show()
        }
    }

    private fun getRealScreenSize(): Pair<Int, Int> = ScreenMetrics.realSize(this)

    private fun getUsableScreenSize(): Pair<Int, Int> = ScreenMetrics.usableSize(this)

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    // ==================== 9-POINT MARKER PREVIEW & CALIBRATION ====================
    private fun openMarkerOverlay(editable: Boolean) {
        if (overlayMode != OverlayMode.NONE) {
            closeMarkerOverlay(reopenPanel = false, restoreBubble = false)
        }
        if (editable && session.isActive) {
            stopBot("Dừng để chỉnh tọa độ nút")
        }

        if (expanded) {
            stopPanelAnimation()
            if (panelView.isAttachedToWindow) {
                runCatching { windowManager.removeView(panelView) }
            }
            expanded = false
        } else if (bubbleContainer.isAttachedToWindow) {
            runCatching { windowManager.removeView(bubbleContainer) }
        }

        val density = resources.displayMetrics.density
        val overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(if (editable) 90 else 55, 18, 18, 20))
        }

        val draftCoords = ButtonCoordsStore.getAll(this).toMutableMap()
        var draftDash = ButtonCoordsStore.getDash(this)
        val markerViews = mutableMapOf<BotButton, View>()
        var dashMarkerView: View? = null
        val markerSize = UiTheme.dp(40, density)

        val coordHintTv = TextView(this).apply {
            text = if (editable) {
                "Kéo chấm tròn vào tâm từng nút"
            } else {
                "Xem thử 9 điểm tọa độ nút"
            }
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            setPadding(UiTheme.dp(6, density), 0, UiTheme.dp(10, density), 0)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiTheme.dp(10, density), UiTheme.dp(6, density), UiTheme.dp(10, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER_STRONG, 8f, density)
            layoutParams = FrameLayout.LayoutParams(
                OverlayGeometry.markerBarWidth(getRealScreenSize().first, density),
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = UiTheme.dp(12, density)
            }
        }

        fun makeBarBtn(
            label: String,
            fillColor: Int,
            pressedColor: Int,
            borderColor: Int,
            textColor: Int,
            onClick: () -> Unit
        ): TextView {
            return TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textColor)
                gravity = Gravity.CENTER
                minHeight = UiTheme.dp(34, density)
                setPadding(UiTheme.dp(10, density), UiTheme.dp(6, density), UiTheme.dp(10, density), UiTheme.dp(6, density))
                background = UiTheme.interactiveButtonBg(fillColor, pressedColor, borderColor, 6f, density)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = UiTheme.dp(6, density)
                }
                setOnClickListener { onClick() }
            }
        }

        val dragTargetView = TextView(this).apply {
            text = "Đích kéo"
            textSize = 9.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.ACCENT)
            gravity = Gravity.CENTER
            isClickable = false
            isFocusable = false
            setPadding(UiTheme.dp(6, density), UiTheme.dp(2, density), UiTheme.dp(6, density), UiTheme.dp(2, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.ACCENT, 6f, density)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }
        root.addView(dragTargetView)

        fun placeMarkers() {
            val (rw, rh) = getRealScreenSize()
            val rootLoc = IntArray(2)
            root.getLocationOnScreen(rootLoc)
            markerViews.forEach { (btn, v) ->
                val (px, py) = draftCoords[btn] ?: (btn.defaultX to btn.defaultY)
                v.x = (px * rw) - rootLoc[0] - markerSize / 2f
                v.y = (py * rh) - rootLoc[1] - markerSize / 2f
            }
            dashMarkerView?.let { dv ->
                dv.x = (draftDash.first * rw) - rootLoc[0] - markerSize / 2f
                dv.y = (draftDash.second * rh) - rootLoc[1] - markerSize / 2f
            }
            val (jx, jy) = draftCoords[BotButton.JOYSTICK]
                ?: (BotButton.JOYSTICK.defaultX to BotButton.JOYSTICK.defaultY)
            val (tx, ty) = ResinDomainConfig.computeJoystickDragTarget(jx, jy)
            dragTargetView.x = (tx * rw) - rootLoc[0] - dragTargetView.width / 2f
            dragTargetView.y = (ty * rh) - rootLoc[1] - dragTargetView.height / 2f
        }

        topBar.addView(coordHintTv)
        if (editable) {
            topBar.addView(
                makeBarBtn("Lưu", UiTheme.ACCENT, UiTheme.ACCENT_PRESSED, Color.TRANSPARENT, UiTheme.ON_ACCENT) {
                    ButtonCoordsStore.saveAll(this, draftCoords)
                    ButtonCoordsStore.setDash(this, draftDash.first, draftDash.second)
                    logAndRefresh("Đã lưu tọa độ các nút")
                    Toast.makeText(this, "Đã lưu tọa độ các nút", Toast.LENGTH_SHORT).show()
                    closeMarkerOverlay(reopenPanel = true)
                }
            )
            topBar.addView(
                makeBarBtn("Mặc định", UiTheme.BG_ELEVATED, UiTheme.BORDER, UiTheme.BORDER, UiTheme.TEXT_PRIMARY) {
                    BotButton.entries.forEach { btn ->
                        draftCoords[btn] = btn.defaultX to btn.defaultY
                    }
                    draftDash = ButtonCoordsStore.DASH_DEFAULT_X to ButtonCoordsStore.DASH_DEFAULT_Y
                    placeMarkers()
                    coordHintTv.text = "Đã đặt lại mặc định • bấm Lưu để áp dụng"
                }
            )
            topBar.addView(
                makeBarBtn("Hủy", UiTheme.DANGER_BG, UiTheme.DANGER_PRESSED, UiTheme.DANGER_BORDER, UiTheme.DANGER_TEXT) {
                    closeMarkerOverlay(reopenPanel = true)
                }
            )
        } else {
            topBar.addView(
                makeBarBtn("Chỉnh sửa", UiTheme.ACCENT, UiTheme.ACCENT_PRESSED, Color.TRANSPARENT, UiTheme.ON_ACCENT) {
                    openMarkerOverlay(editable = true)
                }
            )
            topBar.addView(
                makeBarBtn("Đóng", UiTheme.BG_ELEVATED, UiTheme.BORDER, UiTheme.BORDER, UiTheme.TEXT_PRIMARY) {
                    closeMarkerOverlay(reopenPanel = true)
                }
            )
        }
        root.addView(topBar)

        BotButton.entries.forEach { btn ->
            val baseColor = Color.parseColor(btn.badgeColorHex)
            val fillColor = Color.argb(185, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))

            val marker = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(fillColor)
                    setStroke((1.6f * density).toInt().coerceAtLeast(1), Color.WHITE)
                }
                layoutParams = FrameLayout.LayoutParams(markerSize, markerSize)
            }

            val labelTv = TextView(this).apply {
                text = btn.shortLabel
                textSize = 10f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            marker.addView(labelTv)

            val centerDot = View(this).apply {
                val dotPx = (3.5f * density).toInt().coerceAtLeast(3)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.WHITE)
                }
                layoutParams = FrameLayout.LayoutParams(dotPx, dotPx, Gravity.CENTER)
            }
            marker.addView(centerDot)

            if (editable) {
                var grabDx = 0f
                var grabDy = 0f
                val rootLoc = IntArray(2)
                marker.setOnTouchListener { v, event ->
                    when (event.action) {
                        MotionEvent.ACTION_DOWN -> {
                            root.getLocationOnScreen(rootLoc)
                            grabDx = event.rawX - (v.x + rootLoc[0])
                            grabDy = event.rawY - (v.y + rootLoc[1])
                            v.bringToFront()
                            topBar.bringToFront()
                            val cur = draftCoords[btn] ?: (btn.defaultX to btn.defaultY)
                            coordHintTv.text = "${btn.shortLabel}: (${"%.3f".format(cur.first)}, ${"%.3f".format(cur.second)})"
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val (rw, rh) = getRealScreenSize()
                            val newX = (event.rawX - rootLoc[0] - grabDx)
                                .coerceIn(-markerSize / 2f, (root.width - markerSize / 2f).coerceAtLeast(0f))
                            val newY = (event.rawY - rootLoc[1] - grabDy)
                                .coerceIn(-markerSize / 2f, (root.height - markerSize / 2f).coerceAtLeast(0f))
                            v.x = newX
                            v.y = newY
                            val centerRawX = newX + rootLoc[0] + markerSize / 2f
                            val centerRawY = newY + rootLoc[1] + markerSize / 2f
                            val (px, py) = ButtonCoordsStore.fromScreenPixel(
                                centerRawX, centerRawY, rw, rh, btn.defaultX, btn.defaultY
                            )
                            draftCoords[btn] = px to py
                            if (btn == BotButton.JOYSTICK) {
                                val (tx, ty) = ResinDomainConfig.computeJoystickDragTarget(px, py)
                                dragTargetView.x = (tx * rw) - rootLoc[0] - dragTargetView.width / 2f
                                dragTargetView.y = (ty * rh) - rootLoc[1] - dragTargetView.height / 2f
                            }
                            coordHintTv.text = "${btn.shortLabel}: (${"%.3f".format(px)}, ${"%.3f".format(py)})"
                            true
                        }
                        MotionEvent.ACTION_UP -> true
                        else -> false
                    }
                }
            } else {
                marker.setOnClickListener {
                    val cur = draftCoords[btn] ?: (btn.defaultX to btn.defaultY)
                    coordHintTv.text = "${btn.shortLabel}: (${"%.3f".format(cur.first)}, ${"%.3f".format(cur.second)})"
                }
            }

            markerViews[btn] = marker
            root.addView(marker)
        }

        // Chấm phụ cho nút Lướt (phục vụ Combo tùy biến mà không ảnh hưởng danh sách 9 nút chuẩn).
        val dashBase = Color.parseColor("#0EA5E9")
        val dashFill = Color.argb(185, Color.red(dashBase), Color.green(dashBase), Color.blue(dashBase))
        val dashMarker = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(dashFill)
                setStroke((1.6f * density).toInt().coerceAtLeast(1), Color.WHITE)
            }
            layoutParams = FrameLayout.LayoutParams(markerSize, markerSize)
        }
        dashMarker.addView(TextView(this).apply {
            text = "Lướt"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        })
        dashMarker.addView(View(this).apply {
            val dotPx = (3.5f * density).toInt().coerceAtLeast(3)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            layoutParams = FrameLayout.LayoutParams(dotPx, dotPx, Gravity.CENTER)
        })
        if (editable) {
            var grabDx = 0f
            var grabDy = 0f
            val rootLoc = IntArray(2)
            dashMarker.setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        root.getLocationOnScreen(rootLoc)
                        grabDx = event.rawX - (v.x + rootLoc[0])
                        grabDy = event.rawY - (v.y + rootLoc[1])
                        v.bringToFront()
                        topBar.bringToFront()
                        coordHintTv.text = "Lướt: (${"%.3f".format(draftDash.first)}, ${"%.3f".format(draftDash.second)})"
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val (rw, rh) = getRealScreenSize()
                        val newX = (event.rawX - rootLoc[0] - grabDx)
                            .coerceIn(-markerSize / 2f, (root.width - markerSize / 2f).coerceAtLeast(0f))
                        val newY = (event.rawY - rootLoc[1] - grabDy)
                            .coerceIn(-markerSize / 2f, (root.height - markerSize / 2f).coerceAtLeast(0f))
                        v.x = newX
                        v.y = newY
                        val centerRawX = newX + rootLoc[0] + markerSize / 2f
                        val centerRawY = newY + rootLoc[1] + markerSize / 2f
                        draftDash = ButtonCoordsStore.fromScreenPixel(
                            centerRawX, centerRawY, rw, rh,
                            ButtonCoordsStore.DASH_DEFAULT_X, ButtonCoordsStore.DASH_DEFAULT_Y
                        )
                        coordHintTv.text = "Lướt: (${"%.3f".format(draftDash.first)}, ${"%.3f".format(draftDash.second)})"
                        true
                    }
                    MotionEvent.ACTION_UP -> true
                    else -> false
                }
            }
        } else {
            dashMarker.setOnClickListener {
                coordHintTv.text = "Lướt: (${"%.3f".format(draftDash.first)}, ${"%.3f".format(draftDash.second)})"
            }
        }
        dashMarkerView = dashMarker
        root.addView(dashMarker)

        // Xoay màn hình khi đang xem/chỉnh: dàn lại thanh điều khiển và các chấm theo kích thước mới.
        root.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) {
                topBar.layoutParams = (topBar.layoutParams as FrameLayout.LayoutParams).apply {
                    width = OverlayGeometry.markerBarWidth(getRealScreenSize().first, density)
                }
                root.post {
                    placeMarkers()
                    topBar.bringToFront()
                }
            }
        }

        markerOverlayView = root
        overlayMode = if (editable) OverlayMode.CALIBRATE else OverlayMode.PREVIEW
        val added = runCatching { windowManager.addView(root, overlayParams) }.isSuccess
        if (!added) {
            markerOverlayView = null
            overlayMode = OverlayMode.NONE
            clampAndAddBubble()
            return
        }
        root.post {
            placeMarkers()
            topBar.bringToFront()
        }
    }

    private fun closeMarkerOverlay(reopenPanel: Boolean, restoreBubble: Boolean = true) {
        if (overlayMode == OverlayMode.NONE) return
        markerOverlayView?.let { v ->
            runCatching { windowManager.removeView(v) }
        }
        markerOverlayView = null
        overlayMode = OverlayMode.NONE

        if (reopenPanel) {
            if (selectedSection == MacroSection.RESIN_FARM || selectedSection == MacroSection.MULTI_TAP) {
                rebuildRightContent(resources.displayMetrics.density)
            }
            expandPanel()
        } else if (restoreBubble) {
            clampAndAddBubble()
            refreshPanelInfo()
        }
    }

    /** Màn hình kéo thả 1–3 điểm cho chế độ Lặp chạm nhanh (chế tạo / nấu ăn / nhận thưởng). */
    private fun openMultiTapPointsOverlay() {
        if (overlayMode != OverlayMode.NONE) {
            closeMarkerOverlay(reopenPanel = false, restoreBubble = false)
        }
        if (session.isActive) {
            stopBot("Dừng để đặt điểm lặp chạm")
        }

        if (expanded) {
            stopPanelAnimation()
            if (panelView.isAttachedToWindow) {
                runCatching { windowManager.removeView(panelView) }
            }
            expanded = false
        } else if (bubbleContainer.isAttachedToWindow) {
            runCatching { windowManager.removeView(bubbleContainer) }
        }

        val density = resources.displayMetrics.density
        val overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(85, 18, 18, 20))
        }

        val activeCount = multiTapConfig.safePointCount
        val draftPoints = multiTapConfig.normalizedPoints().toMutableList()
        val pointViews = ArrayList<View>(activeCount)
        val markerSize = UiTheme.dp(40, density)

        val hintTv = TextView(this).apply {
            text = "Kéo Đ1..Đ$activeCount vào vị trí cần chạm"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            setPadding(UiTheme.dp(6, density), 0, UiTheme.dp(10, density), 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiTheme.dp(10, density), UiTheme.dp(6, density), UiTheme.dp(10, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER_STRONG, 8f, density)
            layoutParams = FrameLayout.LayoutParams(
                OverlayGeometry.markerBarWidth(getRealScreenSize().first, density),
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = UiTheme.dp(12, density)
            }
        }

        fun makeTopBtn(
            label: String,
            fill: Int,
            pressed: Int,
            border: Int,
            textColor: Int,
            onClick: () -> Unit
        ): TextView {
            return TextView(this).apply {
                text = label
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textColor)
                gravity = Gravity.CENTER
                minHeight = UiTheme.dp(34, density)
                setPadding(UiTheme.dp(10, density), UiTheme.dp(6, density), UiTheme.dp(10, density), UiTheme.dp(6, density))
                background = UiTheme.interactiveButtonBg(fill, pressed, border, 6f, density)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = UiTheme.dp(6, density) }
                setOnClickListener { onClick() }
            }
        }

        fun placePoints() {
            val (rw, rh) = getRealScreenSize()
            val rootLoc = IntArray(2)
            root.getLocationOnScreen(rootLoc)
            for (i in 0 until activeCount) {
                val (px, py) = draftPoints[i]
                pointViews[i].x = (px * rw) - rootLoc[0] - markerSize / 2f
                pointViews[i].y = (py * rh) - rootLoc[1] - markerSize / 2f
            }
        }

        topBar.addView(hintTv)
        topBar.addView(
            makeTopBtn("Lưu", UiTheme.ACCENT, UiTheme.ACCENT_PRESSED, Color.TRANSPARENT, UiTheme.ON_ACCENT) {
                multiTapConfig = multiTapConfig.copy(points = draftPoints).normalized()
                MultiTapStore.save(this, multiTapConfig)
                logAndRefresh("Đã lưu $activeCount điểm lặp chạm")
                Toast.makeText(this, "Đã lưu vị trí điểm lặp chạm", Toast.LENGTH_SHORT).show()
                closeMarkerOverlay(reopenPanel = true)
            }
        )
        topBar.addView(
            makeTopBtn("Mặc định", UiTheme.BG_ELEVATED, UiTheme.BORDER, UiTheme.BORDER, UiTheme.TEXT_PRIMARY) {
                for (i in 0 until MultiTapConfig.MAX_POINTS) {
                    draftPoints[i] = MultiTapConfig.DEFAULT_POINTS[i]
                }
                placePoints()
                hintTv.text = "Đã đặt lại mặc định • bấm Lưu để áp dụng"
            }
        )
        topBar.addView(
            makeTopBtn("Hủy", UiTheme.DANGER_BG, UiTheme.DANGER_PRESSED, UiTheme.DANGER_BORDER, UiTheme.DANGER_TEXT) {
                closeMarkerOverlay(reopenPanel = true)
            }
        )
        root.addView(topBar)

        val palette = listOf("#E5A93C", "#10B981", "#0EA5E9")
        for (idx in 0 until activeCount) {
            val c = Color.parseColor(palette[idx % palette.size])
            val fill = Color.argb(200, Color.red(c), Color.green(c), Color.blue(c))
            val marker = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(fill)
                    setStroke((1.6f * density).toInt().coerceAtLeast(1), Color.WHITE)
                }
                layoutParams = FrameLayout.LayoutParams(markerSize, markerSize)
            }
            marker.addView(TextView(this).apply {
                text = "Đ${idx + 1}"
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            })
            var grabDx = 0f
            var grabDy = 0f
            val rootLoc = IntArray(2)
            val fallback = MultiTapConfig.DEFAULT_POINTS[idx]
            marker.setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        root.getLocationOnScreen(rootLoc)
                        grabDx = event.rawX - (v.x + rootLoc[0])
                        grabDy = event.rawY - (v.y + rootLoc[1])
                        v.bringToFront()
                        topBar.bringToFront()
                        val cur = draftPoints[idx]
                        hintTv.text = "Đ${idx + 1}: (${"%.3f".format(cur.first)}, ${"%.3f".format(cur.second)})"
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val (rw, rh) = getRealScreenSize()
                        val newX = (event.rawX - rootLoc[0] - grabDx)
                            .coerceIn(-markerSize / 2f, (root.width - markerSize / 2f).coerceAtLeast(0f))
                        val newY = (event.rawY - rootLoc[1] - grabDy)
                            .coerceIn(-markerSize / 2f, (root.height - markerSize / 2f).coerceAtLeast(0f))
                        v.x = newX
                        v.y = newY
                        val cx = newX + rootLoc[0] + markerSize / 2f
                        val cy = newY + rootLoc[1] + markerSize / 2f
                        val norm = ButtonCoordsStore.fromScreenPixel(cx, cy, rw, rh, fallback.first, fallback.second)
                        draftPoints[idx] = norm
                        hintTv.text = "Đ${idx + 1}: (${"%.3f".format(norm.first)}, ${"%.3f".format(norm.second)})"
                        true
                    }
                    MotionEvent.ACTION_UP -> true
                    else -> false
                }
            }
            pointViews.add(marker)
            root.addView(marker)
        }

        root.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) {
                topBar.layoutParams = (topBar.layoutParams as FrameLayout.LayoutParams).apply {
                    width = OverlayGeometry.markerBarWidth(getRealScreenSize().first, density)
                }
                root.post {
                    placePoints()
                    topBar.bringToFront()
                }
            }
        }

        markerOverlayView = root
        overlayMode = OverlayMode.MULTI_TAP_POINTS
        val added = runCatching { windowManager.addView(root, overlayParams) }.isSuccess
        if (!added) {
            markerOverlayView = null
            overlayMode = OverlayMode.NONE
            clampAndAddBubble()
            return
        }
        root.post {
            placePoints()
            topBar.bringToFront()
        }
    }

    private fun startPanelAnimation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            (panelBgDrawable as? AnimatedImageDrawable)?.start()
        }
    }

    private fun stopPanelAnimation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            (panelBgDrawable as? AnimatedImageDrawable)?.stop()
        }
    }

    // ==================== OVERLAY INITIALIZATION ====================
    private fun computePanelDimensions(density: Float): Pair<Int, Int> {
        val (screenW, screenH) = getUsableScreenSize()
        return OverlayGeometry.panelSize(screenW, screenH, density)
    }

    /** Đồng bộ sidebar và mật độ dòng theo kích thước panel hiện tại (dọc/ngang). */
    private fun applyPanelSizing(density: Float) {
        sidebarView?.let { sb ->
            sb.layoutParams = sb.layoutParams.apply {
                width = OverlayGeometry.sidebarWidth(panelParams.width, density)
            }
        }
        val compact = OverlayGeometry.isCompactHeight(panelParams.height, density)
        if (::panelStatsText.isInitialized) {
            panelStatsText.maxLines = if (compact) 1 else 2
        }
        if (::panelMiniLogText.isInitialized) {
            panelMiniLogText.minLines = if (compact) 1 else 2
            panelMiniLogText.maxLines = OverlayGeometry.miniLogMaxLines(panelParams.height, density)
        }
    }

    private fun initOverlays() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        if (!displayListenerRegistered) {
            (getSystemService(DISPLAY_SERVICE) as? DisplayManager)
                ?.registerDisplayListener(displayListener, layoutHandler)
            displayListenerRegistered = true
        }
        val density = resources.displayMetrics.density
        val bubbleSize = UiTheme.dp(56, density)

        bubbleParams = WindowManager.LayoutParams(
            bubbleSize,
            bubbleSize,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = UiTheme.dp(20, density)
            y = UiTheme.dp(120, density)
        }

        bubbleContainer = buildBubbleView(density, bubbleSize)
        attachDragAndClick(bubbleContainer, bubbleParams) { expandPanel() }

        val (panelW, panelH) = computePanelDimensions(density)
        panelParams = WindowManager.LayoutParams(
            panelW,
            panelH,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = UiTheme.dp(24, density)
            y = UiTheme.dp(24, density)
        }

        panelView = buildPanelView(density)
        clampAndAddBubble()
    }

    private fun clampAndAddBubble() {
        val (screenW, screenH) = getUsableScreenSize()
        val (cx, cy) = BotSessionController.clampOverlayPosition(
            bubbleParams.x,
            bubbleParams.y,
            bubbleParams.width,
            bubbleParams.height,
            screenW,
            screenH
        )
        bubbleParams.x = cx
        bubbleParams.y = cy
        if (!bubbleContainer.isAttachedToWindow) {
            runCatching { windowManager.addView(bubbleContainer, bubbleParams) }
        } else {
            runCatching { windowManager.updateViewLayout(bubbleContainer, bubbleParams) }
        }
    }

    private fun buildBubbleView(density: Float, sizePx: Int): FrameLayout {
        val root = FrameLayout(this)

        val avatarView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            if (bubbleBitmap != null) setImageBitmap(bubbleBitmap) else setImageResource(applicationInfo.icon)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
            layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
        }
        root.addView(avatarView)

        bubbleBorderView = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke((2f * density).toInt().coerceAtLeast(2), UiTheme.ACCENT)
            }
            layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
        }
        root.addView(bubbleBorderView)

        bubbleCooldownText = TextView(this).apply {
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            setPadding(UiTheme.dp(5, density), UiTheme.dp(1, density), UiTheme.dp(5, density), UiTheme.dp(1, density))
            background = UiTheme.rounded(UiTheme.BG_ROOT, UiTheme.ACCENT, 6f, density)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        root.addView(bubbleCooldownText)

        val dotSize = UiTheme.dp(12, density)
        bubbleStatusDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(UiTheme.ACCENT)
                setStroke((2 * density).toInt(), UiTheme.BG_ROOT)
            }
            layoutParams = FrameLayout.LayoutParams(dotSize, dotSize, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, UiTheme.dp(2, density), UiTheme.dp(2, density))
            }
        }
        root.addView(bubbleStatusDot)

        return root
    }

    private fun buildPanelView(density: Float): View {
        val cornerPx = 12 * density
        val rootFrame = FrameLayout(this).apply {
            alpha = uiAlphaPercent / 100f
            background = UiTheme.rounded(UiTheme.BG_ROOT, UiTheme.BORDER_STRONG, 12f, density, strokeDp = 1f)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, cornerPx)
                }
            }
            clipToOutline = true
        }

        val bgImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageDrawable(panelBgDrawable)
            visibility = if (panelBgDrawable != null) View.VISIBLE else View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        panelBgImageView = bgImage
        rootFrame.addView(bgImage)

        val scrimView = View(this).apply {
            setBackgroundColor(UiTheme.SCRIM_PANEL)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        rootFrame.addView(scrimView)

        val mainRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // ==================== SIDEBAR ====================
        val sidebar = LinearLayout(this).apply {
            sidebarView = this
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(8, density), UiTheme.dp(8, density), UiTheme.dp(8, density))
            setBackgroundColor(UiTheme.SCRIM_SIDEBAR)
            layoutParams = LinearLayout.LayoutParams(
                OverlayGeometry.sidebarWidth(panelParams.width, density),
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }

        val btnMinimize = TextView(this).apply {
            text = "Thu gọn"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.ON_ACCENT)
            gravity = Gravity.CENTER
            minHeight = UiTheme.dp(34, density)
            background = UiTheme.interactiveButtonBg(
                UiTheme.ACCENT,
                UiTheme.ACCENT_PRESSED,
                Color.TRANSPARENT,
                7f,
                density
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiTheme.dp(8, density)
            }
            setOnClickListener { collapsePanel() }
        }
        sidebar.addView(btnMinimize)

        val tabScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val tabList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tabViews.clear()
        MacroSection.entries.forEach { section ->
            val tv = TextView(this).apply {
                text = section.title
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                minHeight = UiTheme.dp(36, density)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(UiTheme.dp(8, density), UiTheme.dp(7, density), UiTheme.dp(6, density), UiTheme.dp(7, density))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = UiTheme.dp(5, density)
                }
                setOnClickListener {
                    selectedSection = section
                    rebuildRightContent(density)
                    refreshTabStyles(density)
                }
            }
            tabViews[section] = tv
            tabList.addView(tv)
        }
        tabScroll.addView(tabList)
        sidebar.addView(tabScroll)

        val btnExit = TextView(this).apply {
            text = "Tắt Bot"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.DANGER_TEXT)
            gravity = Gravity.CENTER
            minHeight = UiTheme.dp(34, density)
            background = UiTheme.interactiveButtonBg(
                UiTheme.DANGER_BG,
                UiTheme.DANGER_PRESSED,
                UiTheme.DANGER_BORDER,
                7f,
                density
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = UiTheme.dp(6, density)
            }
            setOnClickListener { stopSelf() }
        }
        sidebar.addView(btnExit)

        mainRow.addView(sidebar)

        // Vertical divider
        mainRow.addView(View(this).apply {
            setBackgroundColor(UiTheme.BORDER)
            layoutParams = LinearLayout.LayoutParams(
                UiTheme.dp(1, density).coerceAtLeast(1),
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        })

        // ==================== RIGHT COLUMN ====================
        val rightCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(10, density), UiTheme.dp(8, density), UiTheme.dp(10, density), UiTheme.dp(8, density))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }

        // Draggable header
        val headerBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiTheme.dp(2, density), 0, UiTheme.dp(4, density))
        }
        val titleTv = TextView(this).apply {
            text = "GenshinBot"
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
        }
        panelServiceBadge = TextView(this).apply {
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.END
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = UiTheme.dp(6, density)
            }
        }
        headerBar.addView(titleTv)
        headerBar.addView(panelServiceBadge)
        attachDragAndClick(headerBar, panelParams, null)
        rightCol.addView(headerBar)

        // Quick Control Bar (Pause/Resume + Stop + Live Counter)
        val controlCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(6, density), UiTheme.dp(8, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 8f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiTheme.dp(6, density)
            }
        }

        panelStatsText = TextView(this).apply {
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            setPadding(0, 0, 0, UiTheme.dp(5, density))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        controlCard.addView(panelStatsText)

        val quickBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        btnPauseResume = TextView(this).apply {
            text = "Tạm dừng"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minHeight = UiTheme.dp(34, density)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiTheme.dp(6, density)
            }
            setOnClickListener { togglePauseResume() }
        }
        btnStopNow = TextView(this).apply {
            text = "Dừng ngay"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minHeight = UiTheme.dp(34, density)
            background = UiTheme.interactiveButtonBg(
                UiTheme.DANGER_FILL,
                UiTheme.DANGER_PRESSED,
                UiTheme.DANGER_BORDER,
                7f,
                density
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                if (session.isActive) {
                    stopBot("Đã dừng thủ công")
                }
            }
        }
        quickBtnRow.addView(btnPauseResume)
        quickBtnRow.addView(btnStopNow)
        controlCard.addView(quickBtnRow)
        rightCol.addView(controlCard)

        // Mini-log box (last 3 lines)
        panelMiniLogText = TextView(this).apply {
            text = "Sẵn sàng. Nhấn Vol- để dừng khẩn cấp."
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(UiTheme.TEXT_SECONDARY)
            minLines = 2
            maxLines = OverlayGeometry.miniLogMaxLines(panelParams.height, density)
            setPadding(UiTheme.dp(8, density), UiTheme.dp(5, density), UiTheme.dp(8, density), UiTheme.dp(5, density))
            background = UiTheme.rounded(UiTheme.BG_LOG, UiTheme.BORDER, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiTheme.dp(6, density)
            }
        }
        rightCol.addView(panelMiniLogText)

        // Scrollable mode / team / auto-stop content
        val contentScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        rightContentContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        contentScroll.addView(rightContentContainer)
        rightCol.addView(contentScroll)

        // Bottom tools row 1: Soi Q, Test Q, Xem 9 nút, Chỉnh nút
        val toolRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiTheme.dp(6, density), 0, UiTheme.dp(4, density))
        }
        toolRow.addView(makeMiniBtn("Soi Q", density, endMarginDp = 4) { startColorCapturePermission() })
        toolRow.addView(makeMiniBtn("Test Q", density, endMarginDp = 4) { testBurstColor() })
        toolRow.addView(makeMiniBtn("Xem nút", density, endMarginDp = 4) { openMarkerOverlay(editable = false) })
        toolRow.addView(makeMiniBtn("Chỉnh nút", density, endMarginDp = 0, accent = true) { openMarkerOverlay(editable = true) })
        rightCol.addView(toolRow)

        // Bottom tools row 2: Ảnh nền + Mặc định + Opacity slider
        val footerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val btnBg = TextView(this).apply {
            text = "Ảnh nền"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            minHeight = UiTheme.dp(30, density)
            setPadding(UiTheme.dp(8, density), UiTheme.dp(4, density), UiTheme.dp(8, density), UiTheme.dp(4, density))
            background = UiTheme.interactiveButtonBg(UiTheme.BG_ELEVATED, UiTheme.BORDER, UiTheme.BORDER, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = UiTheme.dp(4, density) }
            setOnClickListener { openPanelBgPicker() }
        }
        val btnResetBg = TextView(this).apply {
            text = "Reset"
            textSize = 10.5f
            setTextColor(UiTheme.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            minHeight = UiTheme.dp(30, density)
            setPadding(UiTheme.dp(7, density), UiTheme.dp(4, density), UiTheme.dp(7, density), UiTheme.dp(4, density))
            background = UiTheme.interactiveButtonBg(UiTheme.BG_SURFACE, UiTheme.BORDER, UiTheme.BORDER, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = UiTheme.dp(6, density) }
            setOnClickListener { resetCustomPanelBg() }
        }
        opacityLabelText = TextView(this).apply {
            text = "$uiAlphaPercent%"
            textSize = 10.5f
            setTextColor(UiTheme.TEXT_SECONDARY)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = UiTheme.dp(2, density) }
        }
        val opacitySeek = SeekBar(this).apply {
            max = 75
            progress = (uiAlphaPercent - 25).coerceIn(0, 75)
            thumbTintList = ColorStateList.valueOf(UiTheme.ACCENT)
            progressTintList = ColorStateList.valueOf(UiTheme.ACCENT)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    uiAlphaPercent = (25 + progress).coerceIn(25, 100)
                    rootFrame.alpha = uiAlphaPercent / 100f
                    opacityLabelText.text = "$uiAlphaPercent%"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    getSharedPreferences(PREFS_OVERLAY, MODE_PRIVATE)
                        .edit()
                        .putInt(KEY_PANEL_ALPHA, uiAlphaPercent)
                        .apply()
                }
            })
        }
        footerRow.addView(btnBg)
        footerRow.addView(btnResetBg)
        footerRow.addView(opacityLabelText)
        footerRow.addView(opacitySeek)
        rightCol.addView(footerRow)

        mainRow.addView(rightCol)
        rootFrame.addView(mainRow)

        rebuildRightContent(density)
        refreshTabStyles(density)
        return rootFrame
    }

    private fun makeMiniBtn(
        label: String,
        density: Float,
        endMarginDp: Int,
        accent: Boolean = false,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (accent) UiTheme.ACCENT else UiTheme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minHeight = UiTheme.dp(30, density)
            setPadding(UiTheme.dp(3, density), UiTheme.dp(4, density), UiTheme.dp(3, density), UiTheme.dp(4, density))
            background = UiTheme.interactiveButtonBg(
                if (accent) UiTheme.ACCENT_SUBTLE else UiTheme.BG_ELEVATED,
                UiTheme.BORDER,
                if (accent) UiTheme.ACCENT else UiTheme.BORDER,
                6f,
                density
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (endMarginDp > 0) marginEnd = UiTheme.dp(endMarginDp, density)
            }
            setOnClickListener { onClick() }
        }
    }

    // ==================== RIGHT CONTENT & AUTO-STOP ====================
    private fun rebuildRightContent(density: Float) {
        rightContentContainer.removeAllViews()
        modeSwitches.clear()

        if (selectedSection == MacroSection.RESIN_FARM) {
            buildResinSection(density)
        } else {
            val modesInSection = MacroMode.entries.filter { it.section == selectedSection }
            val grouped = modesInSection.groupBy { it.subGroup }

            grouped.forEach { (subTitle, modes) ->
                val subHeader = TextView(this).apply {
                    text = subTitle
                    textSize = 11.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(UiTheme.TEXT_SECONDARY)
                    setPadding(0, UiTheme.dp(2, density), 0, UiTheme.dp(4, density))
                }
                rightContentContainer.addView(subHeader)

                modes.forEach { mode ->
                    val sw = createStyledSwitch(mode.label).apply {
                        isChecked = (session.isActive && !runningResinMode && mode == currentMode)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = UiTheme.dp(4, density)
                        }
                        setOnCheckedChangeListener { _, isChecked ->
                            if (suppressSwitchEvents) return@setOnCheckedChangeListener
                            if (isChecked) {
                                currentMode = mode
                                suppressSwitchEvents = true
                                modeSwitches.forEach { (m, other) ->
                                    if (m != mode && other.isChecked) other.isChecked = false
                                }
                                suppressSwitchEvents = false
                                startBot()
                            } else if (mode == currentMode && session.isActive && !runningResinMode) {
                                stopBot("Đã tắt ${mode.label}")
                            }
                        }
                    }
                    modeSwitches[mode] = sw
                    rightContentContainer.addView(sw)
                }
            }

            if (selectedSection == MacroSection.DIALOG_AND_COLLECT) {
                rightContentContainer.addView(buildSmartSkipLootCard(density))
            } else if (selectedSection == MacroSection.MULTI_TAP) {
                rightContentContainer.addView(buildMultiTapCard(density))
            }
        }

        // Auto-stop card at bottom of scrollable area
        rightContentContainer.addView(buildAutoStopCard(density))
    }

    private fun buildSmartSkipLootCard(density: Float): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(7, density), UiTheme.dp(8, density), UiTheme.dp(7, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 8f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(6, density) }
        }

        val limitLabel = if (smartSkipLootConfig.safeMaxLoops > 0) {
            "${smartSkipLootConfig.safeMaxLoops} lượt"
        } else {
            "Không giới hạn"
        }
        card.addView(TextView(this).apply {
            text = "Tốc độ & Tự dừng (${smartSkipLootConfig.speed.label} • $limitLabel)"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, UiTheme.dp(5, density))
        })

        val speedRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(4, density) }
        }
        speedRow.addView(TextView(this).apply {
            text = "Nhịp:"
            textSize = 10.5f
            setTextColor(UiTheme.TEXT_MUTED)
            layoutParams = LinearLayout.LayoutParams(UiTheme.dp(34, density), LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        TapSpeed.entries.forEachIndexed { idx, sp ->
            val selected = smartSkipLootConfig.speed == sp
            speedRow.addView(
                makeChip(sp.label, selected, density, endMarginDp = if (idx < TapSpeed.entries.lastIndex) 4 else 0) {
                    smartSkipLootConfig = smartSkipLootConfig.copy(speed = sp)
                    SmartSkipLootStore.save(this, smartSkipLootConfig)
                    rightContentContainer.post { rebuildRightContent(density) }
                }
            )
        }
        card.addView(speedRow)

        val stopRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        stopRow.addView(TextView(this).apply {
            text = "Dừng:"
            textSize = 10.5f
            setTextColor(UiTheme.TEXT_MUTED)
            layoutParams = LinearLayout.LayoutParams(UiTheme.dp(34, density), LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        val loopStops = listOf(0 to "Tắt", 15 to "15", 30 to "30", 60 to "60", 120 to "120")
        loopStops.forEachIndexed { idx, (value, label) ->
            val selected = smartSkipLootConfig.safeMaxLoops == value
            stopRow.addView(
                makeChip(label, selected, density, endMarginDp = if (idx < loopStops.lastIndex) 4 else 0) {
                    smartSkipLootConfig = smartSkipLootConfig.copy(maxLoops = value)
                    SmartSkipLootStore.save(this, smartSkipLootConfig)
                    rightContentContainer.post { rebuildRightContent(density) }
                }
            )
        }
        card.addView(stopRow)

        return card
    }

    private fun buildMultiTapCard(density: Float): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(7, density), UiTheme.dp(8, density), UiTheme.dp(7, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 8f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(4, density) }
        }

        card.addView(TextView(this).apply {
            text = "Cấu hình (${multiTapConfig.shortSummary()})"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, UiTheme.dp(5, density))
        })

        // Số điểm chạm (1..3)
        val ptRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(5, density) }
        }
        ptRow.addView(TextView(this).apply {
            text = "Điểm:"
            textSize = 10.5f
            setTextColor(UiTheme.TEXT_MUTED)
            layoutParams = LinearLayout.LayoutParams(UiTheme.dp(36, density), LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        for (cnt in 1..MultiTapConfig.MAX_POINTS) {
            val selected = multiTapConfig.safePointCount == cnt
            ptRow.addView(
                makeChip("$cnt điểm", selected, density, endMarginDp = if (cnt < MultiTapConfig.MAX_POINTS) 4 else 0) {
                    multiTapConfig = multiTapConfig.copy(pointCount = cnt).normalized()
                    MultiTapStore.save(this, multiTapConfig)
                    rightContentContainer.post { rebuildRightContent(density) }
                }
            )
        }
        card.addView(ptRow)

        val btnPlacePts = TextView(this).apply {
            text = "Đặt vị trí Đ1..Đ${multiTapConfig.safePointCount} trên màn hình"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.ACCENT)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minHeight = UiTheme.dp(32, density)
            setPadding(UiTheme.dp(6, density), UiTheme.dp(4, density), UiTheme.dp(6, density), UiTheme.dp(4, density))
            background = UiTheme.interactiveButtonBg(UiTheme.ACCENT_SUBTLE, UiTheme.BORDER, UiTheme.ACCENT, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(6, density) }
            setOnClickListener { openMultiTapPointsOverlay() }
        }
        card.addView(btnPlacePts)

        // Chu kỳ ms (-50 / +50 + presets)
        val intervalAdjustRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(4, density) }
        }
        intervalAdjustRow.addView(TextView(this).apply {
            text = "Chu kỳ:"
            textSize = 10.5f
            setTextColor(UiTheme.TEXT_MUTED)
            layoutParams = LinearLayout.LayoutParams(UiTheme.dp(44, density), LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        intervalAdjustRow.addView(makeStepSmallBtn("-50", density) {
            multiTapConfig = multiTapConfig.copy(intervalMs = multiTapConfig.safeIntervalMs - 50L).normalized()
            MultiTapStore.save(this, multiTapConfig)
            rightContentContainer.post { rebuildRightContent(density) }
        })
        intervalAdjustRow.addView(TextView(this).apply {
            text = "${multiTapConfig.safeIntervalMs} ms"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        intervalAdjustRow.addView(makeStepSmallBtn("+50", density) {
            multiTapConfig = multiTapConfig.copy(intervalMs = multiTapConfig.safeIntervalMs + 50L).normalized()
            MultiTapStore.save(this, multiTapConfig)
            rightContentContainer.post { rebuildRightContent(density) }
        })
        card.addView(intervalAdjustRow)

        val intervalPresets = listOf(200L to "200ms", 400L to "400ms", 800L to "800ms", 1500L to "1.5s")
        val intervalPresetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(6, density) }
        }
        intervalPresets.forEachIndexed { idx, (ms, lbl) ->
            val sel = multiTapConfig.safeIntervalMs == ms
            intervalPresetRow.addView(
                makeChip(lbl, sel, density, endMarginDp = if (idx < intervalPresets.lastIndex) 4 else 0) {
                    multiTapConfig = multiTapConfig.copy(intervalMs = ms).normalized()
                    MultiTapStore.save(this, multiTapConfig)
                    rightContentContainer.post { rebuildRightContent(density) }
                }
            )
        }
        card.addView(intervalPresetRow)

        // Số lượt lặp cố định
        val repAdjustRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(4, density) }
        }
        repAdjustRow.addView(TextView(this).apply {
            text = "Số lượt:"
            textSize = 10.5f
            setTextColor(UiTheme.TEXT_MUTED)
            layoutParams = LinearLayout.LayoutParams(UiTheme.dp(44, density), LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        repAdjustRow.addView(makeStepSmallBtn("-5", density) {
            val next = (multiTapConfig.safeRepeatCount - 5).coerceAtLeast(0)
            multiTapConfig = multiTapConfig.copy(repeatCount = next).normalized()
            MultiTapStore.save(this, multiTapConfig)
            rightContentContainer.post { rebuildRightContent(density) }
        })
        repAdjustRow.addView(TextView(this).apply {
            text = if (multiTapConfig.safeRepeatCount > 0) "${multiTapConfig.safeRepeatCount} lượt" else "Không giới hạn"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        repAdjustRow.addView(makeStepSmallBtn("+5", density) {
            val next = (multiTapConfig.safeRepeatCount + 5).coerceAtMost(MultiTapConfig.MAX_REPEATS)
            multiTapConfig = multiTapConfig.copy(repeatCount = next).normalized()
            MultiTapStore.save(this, multiTapConfig)
            rightContentContainer.post { rebuildRightContent(density) }
        })
        card.addView(repAdjustRow)

        val repPresets = listOf(10 to "10", 20 to "20", 50 to "50", 99 to "99", 0 to "∞")
        val repPresetRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        repPresets.forEachIndexed { idx, (rep, lbl) ->
            val sel = multiTapConfig.safeRepeatCount == rep
            repPresetRow.addView(
                makeChip(lbl, sel, density, endMarginDp = if (idx < repPresets.lastIndex) 4 else 0) {
                    multiTapConfig = multiTapConfig.copy(repeatCount = rep).normalized()
                    MultiTapStore.save(this, multiTapConfig)
                    rightContentContainer.post { rebuildRightContent(density) }
                }
            )
        }
        card.addView(repPresetRow)

        return card
    }

    private fun makeStepSmallBtn(label: String, density: Float, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            maxLines = 1
            minWidth = UiTheme.dp(34, density)
            minHeight = UiTheme.dp(28, density)
            setPadding(UiTheme.dp(6, density), UiTheme.dp(3, density), UiTheme.dp(6, density), UiTheme.dp(3, density))
            background = UiTheme.interactiveButtonBg(UiTheme.BG_ELEVATED, UiTheme.BORDER, UiTheme.BORDER, 6f, density)
            setOnClickListener { onClick() }
        }
    }

    private fun buildAutoStopCard(density: Float): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(7, density), UiTheme.dp(8, density), UiTheme.dp(7, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 8f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = UiTheme.dp(8, density)
                bottomMargin = UiTheme.dp(4, density)
            }
        }

        val header = TextView(this).apply {
            text = "Tự dừng treo máy (${session.autoStopConfig.shortLabel()})"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_SECONDARY)
            setPadding(0, 0, 0, UiTheme.dp(5, density))
        }
        card.addView(header)

        // Loop presets
        val loopRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(4, density) }
        }
        loopRow.addView(TextView(this).apply {
            text = "Lượt:"
            textSize = 10.5f
            setTextColor(UiTheme.TEXT_MUTED)
            layoutParams = LinearLayout.LayoutParams(UiTheme.dp(34, density), LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        val loopPresets = listOf(0 to "Tắt", 5 to "5", 10 to "10", 20 to "20", 50 to "50")
        loopPresets.forEachIndexed { idx, (value, label) ->
            val selected = session.autoStopConfig.safeMaxLoops == value
            loopRow.addView(makeChip(label, selected, density, endMarginDp = if (idx < loopPresets.lastIndex) 4 else 0) {
                session.autoStopConfig = session.autoStopConfig.copy(maxLoops = value)
                saveAutoStopPrefs()
                rightContentContainer.post { rebuildRightContent(density) }
            })
        }
        card.addView(loopRow)

        // Minute presets
        val minRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        minRow.addView(TextView(this).apply {
            text = "Phút:"
            textSize = 10.5f
            setTextColor(UiTheme.TEXT_MUTED)
            layoutParams = LinearLayout.LayoutParams(UiTheme.dp(34, density), LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        val minPresets = listOf(0 to "Tắt", 15 to "15p", 30 to "30p", 60 to "60p", 120 to "120p")
        minPresets.forEachIndexed { idx, (value, label) ->
            val selected = session.autoStopConfig.safeMaxMinutes == value
            minRow.addView(makeChip(label, selected, density, endMarginDp = if (idx < minPresets.lastIndex) 4 else 0) {
                session.autoStopConfig = session.autoStopConfig.copy(maxMinutes = value)
                saveAutoStopPrefs()
                rightContentContainer.post { rebuildRightContent(density) }
            })
        }
        card.addView(minRow)

        return card
    }

    private fun makeChip(
        label: String,
        selected: Boolean,
        density: Float,
        endMarginDp: Int,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            textSize = 10f
            setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(if (selected) UiTheme.ACCENT else UiTheme.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minHeight = UiTheme.dp(28, density)
            setPadding(UiTheme.dp(2, density), UiTheme.dp(4, density), UiTheme.dp(2, density), UiTheme.dp(4, density))
            background = UiTheme.rounded(
                if (selected) UiTheme.ACCENT_SUBTLE else UiTheme.BG_ELEVATED,
                if (selected) UiTheme.ACCENT else UiTheme.BORDER,
                6f,
                density
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (endMarginDp > 0) marginEnd = UiTheme.dp(endMarginDp, density)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun buildResinSection(density: Float) {
        val swResin = createStyledSwitch("Bật chế độ Bí cảnh").apply {
            isChecked = resinEnabled
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnCheckedChangeListener { _, isChecked ->
                if (isChecked) {
                    if (session.isActive && !runningResinMode) {
                        stopBot("Chuyển sang Bí cảnh")
                    }
                    resinEnabled = true
                } else {
                    resinEnabled = false
                    if (runningResinMode) stopBot("Tắt chế độ Bí cảnh")
                }
                rightContentContainer.post { rebuildRightContent(density) }
            }
        }
        rightContentContainer.addView(swResin)

        if (!resinEnabled) {
            rightContentContainer.addView(TextView(this).apply {
                text = "Bật công tắc để chọn preset Mavuika/Flins hoặc tạo Combo riêng."
                textSize = 11f
                setTextColor(UiTheme.TEXT_MUTED)
                setPadding(0, UiTheme.dp(4, density), 0, 0)
            })
            return
        }

        if (!resinFirstGuideDismissed) {
            val guideBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(UiTheme.dp(8, density), UiTheme.dp(8, density), UiTheme.dp(8, density), UiTheme.dp(8, density))
                background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER_STRONG, 8f, density)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = UiTheme.dp(6, density) }
            }
            guideBox.addView(TextView(this).apply {
                text = ResinDomainConfig.FIRST_GUIDE_MESSAGE
                textSize = 11f
                setTextColor(UiTheme.TEXT_PRIMARY)
            })
            guideBox.addView(TextView(this).apply {
                text = "Đã hiểu"
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(UiTheme.ON_ACCENT)
                gravity = Gravity.CENTER
                minHeight = UiTheme.dp(34, density)
                background = UiTheme.interactiveButtonBg(UiTheme.ACCENT, UiTheme.ACCENT_PRESSED, Color.TRANSPARENT, 6f, density)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = UiTheme.dp(8, density) }
                setOnClickListener {
                    resinFirstGuideDismissed = true
                    getSharedPreferences(PREFS_OVERLAY, MODE_PRIVATE)
                        .edit()
                        .putBoolean(KEY_RESIN_GUIDE_DISMISSED, true)
                        .apply()
                    rightContentContainer.post { rebuildRightContent(density) }
                }
            })
            rightContentContainer.addView(guideBox)
            return
        }

        // Nếu đang mở trình sửa combo tùy biến thì hiển thị gọn toàn bộ trình sửa tại đây.
        val draft = editingRotationDraft
        if (draft != null) {
            rightContentContainer.addView(buildCustomRotationEditor(draft, density))
            return
        }

        // Hàng chọn 2 preset gốc
        val teamRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(6, density) }
        }
        ResinTeam.entries.forEachIndexed { idx, team ->
            val isSelected = (selectedCustomRotationId == null && selectedResinTeam == team)
            val btn = TextView(this).apply {
                text = "Team ${team.displayName}"
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (isSelected) UiTheme.ACCENT else UiTheme.TEXT_PRIMARY)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                minHeight = UiTheme.dp(34, density)
                background = UiTheme.rounded(
                    if (isSelected) UiTheme.ACCENT_SUBTLE else UiTheme.BG_ELEVATED,
                    if (isSelected) UiTheme.ACCENT else UiTheme.BORDER,
                    7f,
                    density
                )
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx == 0) marginEnd = UiTheme.dp(6, density)
                }
                setOnClickListener {
                    val wasOtherActive = runningResinMode && (selectedCustomRotationId != null || selectedResinTeam != team)
                    saveResinSelectionPrefs(team = team, customId = null)
                    if (wasOtherActive) {
                        stopBot("Đổi sang team ${team.displayName}")
                    } else {
                        rightContentContainer.post { rebuildRightContent(density) }
                    }
                }
            }
            teamRow.addView(btn)
        }
        rightContentContainer.addView(teamRow)

        // Danh sách combo tùy biến của người dùng
        if (customRotations.isNotEmpty()) {
            customRotations.forEach { rot ->
                val isSelected = (selectedCustomRotationId == rot.id)
                val secEst = "%.1fs".format(RotationCompiler.estimatedDurationMs(rot) / 1000f)
                val rotBtn = TextView(this).apply {
                    text = "${rot.name}  •  ${rot.steps.size} bước (~$secEst)"
                    textSize = 11f
                    setTypeface(null, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(if (isSelected) UiTheme.ACCENT else UiTheme.TEXT_PRIMARY)
                    gravity = Gravity.CENTER_VERTICAL
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    minHeight = UiTheme.dp(32, density)
                    setPadding(UiTheme.dp(8, density), UiTheme.dp(5, density), UiTheme.dp(8, density), UiTheme.dp(5, density))
                    background = UiTheme.rounded(
                        if (isSelected) UiTheme.ACCENT_SUBTLE else UiTheme.BG_ELEVATED,
                        if (isSelected) UiTheme.ACCENT else UiTheme.BORDER,
                        7f,
                        density
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = UiTheme.dp(4, density) }
                    setOnClickListener {
                        val wasOtherActive = runningResinMode && selectedCustomRotationId != rot.id
                        saveResinSelectionPrefs(team = null, customId = rot.id)
                        if (wasOtherActive) {
                            stopBot("Đổi sang ${rot.name}")
                        } else {
                            rightContentContainer.post { rebuildRightContent(density) }
                        }
                    }
                }
                rightContentContainer.addView(rotBtn)
            }
        }

        // Hàng thao tác combo tùy biến: +Tạo / Nhân bản / Sửa / Xóa
        val selectedCustom = selectedCustomRotationId?.let { cid -> customRotations.firstOrNull { it.id == cid } }
        val rotActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(5, density) }
        }
        rotActionRow.addView(makeMiniBtn("+ Tạo", density, endMarginDp = 4, accent = true) {
            if (!CustomRotationStore.canAdd(customRotations)) {
                Toast.makeText(this, "Tối đa ${CustomRotationStore.MAX_ROTATIONS} combo tùy biến", Toast.LENGTH_SHORT).show()
                return@makeMiniBtn
            }
            if (runningResinMode) stopBot("Dừng để tạo combo mới")
            editingRotationDraft = CustomRotationStore.newRotation(customRotations)
            rightContentContainer.post { rebuildRightContent(density) }
        })
        rotActionRow.addView(makeMiniBtn("Nhân bản", density, endMarginDp = 4) {
            if (!CustomRotationStore.canAdd(customRotations)) {
                Toast.makeText(this, "Tối đa ${CustomRotationStore.MAX_ROTATIONS} combo tùy biến", Toast.LENGTH_SHORT).show()
                return@makeMiniBtn
            }
            val presetTeam = selectedResinTeam
            if (selectedCustom != null) {
                customRotations = CustomRotationStore.duplicate(customRotations, selectedCustom.id)
                CustomRotationStore.save(this, customRotations)
                val newest = customRotations.lastOrNull()
                if (newest != null) saveResinSelectionPrefs(team = null, customId = newest.id)
                logAndRefresh("Đã nhân bản ${selectedCustom.name}")
                rightContentContainer.post { rebuildRightContent(density) }
            } else if (presetTeam != null) {
                val cloned = CustomRotationStore.fromPreset(customRotations, presetTeam)
                customRotations = CustomRotationStore.upsert(customRotations, cloned)
                CustomRotationStore.save(this, customRotations)
                saveResinSelectionPrefs(team = null, customId = cloned.id)
                logAndRefresh("Đã nhân bản preset ${presetTeam.displayName}")
                rightContentContainer.post { rebuildRightContent(density) }
            } else {
                Toast.makeText(this, "Chọn 1 team hoặc combo trước để nhân bản", Toast.LENGTH_SHORT).show()
            }
        })
        val btnEditRot = makeMiniBtn("Sửa", density, endMarginDp = 4) {
            val target = selectedCustom ?: return@makeMiniBtn
            if (runningResinMode) stopBot("Dừng để sửa ${target.name}")
            editingRotationDraft = target
            rightContentContainer.post { rebuildRightContent(density) }
        }.apply {
            isEnabled = selectedCustom != null
            alpha = if (selectedCustom != null) 1f else 0.45f
        }
        val btnDelRot = makeMiniBtn("Xóa", density, endMarginDp = 0) {
            val target = selectedCustom ?: return@makeMiniBtn
            if (runningResinMode) stopBot("Xóa ${target.name}")
            customRotations = CustomRotationStore.delete(customRotations, target.id)
            CustomRotationStore.save(this, customRotations)
            val fallbackCustom = customRotations.firstOrNull()
            if (fallbackCustom != null) {
                saveResinSelectionPrefs(team = null, customId = fallbackCustom.id)
            } else {
                saveResinSelectionPrefs(team = ResinTeam.MAVUIKA, customId = null)
            }
            logAndRefresh("Đã xóa ${target.name}")
            rightContentContainer.post { rebuildRightContent(density) }
        }.apply {
            isEnabled = selectedCustom != null
            alpha = if (selectedCustom != null) 1f else 0.45f
        }
        rotActionRow.addView(btnEditRot)
        rotActionRow.addView(btnDelRot)
        rightContentContainer.addView(rotActionRow)

        // Khung Học mẫu màu Q trực tiếp cho từng vị trí nhân vật 1..4
        rightContentContainer.addView(buildLiveQCalibrationCard(density))

        val plan = currentSelectedResinPlan() ?: return

        val noticeText = if (selectedCustom != null) {
            val preview = selectedCustom.steps.take(4).joinToString(" → ") { it.label() }
            val more = if (selectedCustom.steps.size > 4) " …" else ""
            "${ResinDomainConfig.NOTICE_MESSAGE}\n$preview$more"
        } else {
            ResinDomainConfig.getNoticeForTeam(selectedResinTeam ?: ResinTeam.MAVUIKA)
        }
        val noticeBox = TextView(this).apply {
            text = noticeText
            textSize = 10.5f
            setTextColor(UiTheme.TEXT_SECONDARY)
            setPadding(UiTheme.dp(8, density), UiTheme.dp(6, density), UiTheme.dp(8, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 7f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(6, density) }
        }
        rightContentContainer.addView(noticeBox)

        val swDoor = createStyledSwitch("Chạy từ cửa tới chìa").apply {
            textSize = 11.5f
            isChecked = resinFirstEntryFromDoor
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(4, density) }
            setOnCheckedChangeListener { _, isChecked ->
                resinFirstEntryFromDoor = isChecked
            }
        }
        rightContentContainer.addView(swDoor)

        val isResinActive = session.isActive && runningResinMode
        val btnStart = TextView(this).apply {
            text = if (isResinActive) "Đang chạy (${plan.displayName})" else "Bắt đầu (${plan.displayName})"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (isResinActive) UiTheme.SUCCESS_TEXT else UiTheme.ON_ACCENT)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minHeight = UiTheme.dp(38, density)
            background = if (isResinActive) {
                UiTheme.rounded(UiTheme.SUCCESS_BG, UiTheme.SUCCESS_BORDER, 7f, density)
            } else {
                UiTheme.interactiveButtonBg(UiTheme.ACCENT, UiTheme.ACCENT_PRESSED, Color.TRANSPARENT, 7f, density)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(6, density) }
            setOnClickListener {
                if (!isResinActive) {
                    startResinPlan(plan)
                }
            }
        }
        rightContentContainer.addView(btnStart)
    }

    private fun buildLiveQCalibrationCard(density: Float): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(6, density), UiTheme.dp(8, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 8f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(6, density) }
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(4, density) }
        }
        val learnedSlots = (1..4).filter { learnedQSamples[it - 1] != null }
        headerRow.addView(TextView(this).apply {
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
            headerRow.addView(TextView(this).apply {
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
                setOnClickListener { clearLearnedBurstSamples(density) }
            })
        }
        card.addView(headerRow)

        val slotRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        for (slot in 1..4) {
            val sample = learnedQSamples[slot - 1]
            val borderColor = if (sample != null) {
                Color.rgb(sample.red.coerceIn(40, 255), sample.green.coerceIn(40, 255), sample.blue.coerceIn(40, 255))
            } else {
                UiTheme.BORDER
            }
            val btn = TextView(this).apply {
                text = if (sample != null) "NV$slot ✓" else "Học NV$slot"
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
                setOnClickListener { learnBurstColorForSlot(slot, density) }
            }
            slotRow.addView(btn)
        }
        card.addView(slotRow)

        return card
    }

    private fun buildCustomRotationEditor(draft: CustomRotation, density: Float): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(6, density), UiTheme.dp(6, density), UiTheme.dp(6, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER_STRONG, 8f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(6, density) }
        }

        val secEst = "%.1fs".format(RotationCompiler.estimatedDurationMs(draft) / 1000f)
        box.addView(TextView(this).apply {
            text = "Sửa ${draft.name} (${draft.steps.size}/${CustomRotationStore.MAX_STEPS} bước • ~$secEst)"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.ACCENT)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, UiTheme.dp(4, density))
        })

        draft.steps.forEachIndexed { index, step ->
            val stepCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(UiTheme.dp(6, density), UiTheme.dp(5, density), UiTheme.dp(6, density), UiTheme.dp(5, density))
                background = UiTheme.rounded(UiTheme.BG_ROOT, UiTheme.BORDER, 6f, density)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiTheme.dp(4, density) }
            }

            // Hàng 1: Số thứ tự + Nhân vật (NV1..4) + Hành động + Lên / Xuống / Xóa
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiTheme.dp(3, density) }
            }
            topRow.addView(TextView(this).apply {
                text = "#${index + 1}"
                textSize = 10f
                setTypeface(null, Typeface.BOLD)
                setTextColor(UiTheme.TEXT_MUTED)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = UiTheme.dp(4, density) }
            })
            topRow.addView(makeStepSmallBtn("NV${step.slot}", density) {
                val nextSlot = (step.slot % 4) + 1
                editingRotationDraft = draft.withStepReplaced(index, step.copy(slot = nextSlot))
                rightContentContainer.post { rebuildRightContent(density) }
            }.apply {
                (layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )).also {
                    it.marginEnd = UiTheme.dp(4, density)
                    layoutParams = it
                }
            })
            topRow.addView(TextView(this).apply {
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
                    editingRotationDraft = draft.withStepReplaced(
                        index,
                        RotationStep(step.slot, nextKind, nextKind.defaultParam)
                    )
                    rightContentContainer.post { rebuildRightContent(density) }
                }
            })
            topRow.addView(makeIconTinyBtn("↑", index > 0, density, endMarginDp = 2) {
                editingRotationDraft = draft.withStepMoved(index, -1)
                rightContentContainer.post { rebuildRightContent(density) }
            })
            topRow.addView(makeIconTinyBtn("↓", index < draft.steps.lastIndex, density, endMarginDp = 2) {
                editingRotationDraft = draft.withStepMoved(index, 1)
                rightContentContainer.post { rebuildRightContent(density) }
            })
            topRow.addView(makeIconTinyBtn("✕", draft.steps.size > CustomRotationStore.MIN_STEPS, density, endMarginDp = 0, danger = true) {
                editingRotationDraft = draft.withStepRemoved(index)
                rightContentContainer.post { rebuildRightContent(density) }
            })
            stepCard.addView(topRow)

            // Hàng 2: Chỉnh tham số (- / giá trị / +)
            val paramRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val paramHint = when (step.kind) {
                RotationActionKind.ATTACK_N -> "Số đòn:"
                RotationActionKind.HOLD_E -> "Giữ nút:"
                RotationActionKind.WAIT -> "Đợi:"
                else -> "Chờ sau:"
            }
            paramRow.addView(TextView(this).apply {
                text = paramHint
                textSize = 10f
                setTextColor(UiTheme.TEXT_SECONDARY)
                layoutParams = LinearLayout.LayoutParams(UiTheme.dp(52, density), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            paramRow.addView(makeStepSmallBtn("-${step.kind.stepSize}", density) {
                val nextVal = step.kind.clampParam(step.param - step.kind.stepSize)
                editingRotationDraft = draft.withStepReplaced(index, step.copy(param = nextVal))
                rightContentContainer.post { rebuildRightContent(density) }
            })
            paramRow.addView(TextView(this).apply {
                text = "${step.param} ${step.kind.unit}"
                textSize = 10.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(UiTheme.TEXT_PRIMARY)
                gravity = Gravity.CENTER
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            paramRow.addView(makeStepSmallBtn("+${step.kind.stepSize}", density) {
                val nextVal = step.kind.clampParam(step.param + step.kind.stepSize)
                editingRotationDraft = draft.withStepReplaced(index, step.copy(param = nextVal))
                rightContentContainer.post { rebuildRightContent(density) }
            })
            stepCard.addView(paramRow)

            box.addView(stepCard)
        }

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(4, density) }
        }
        footer.addView(makeMiniBtn("+ Bước", density, endMarginDp = 4) {
            editingRotationDraft = draft.withStepAdded()
            rightContentContainer.post { rebuildRightContent(density) }
        })
        footer.addView(makeMiniBtn("Lưu combo", density, endMarginDp = 4, accent = true) {
            val saved = draft.normalized()
            customRotations = CustomRotationStore.upsert(customRotations, saved)
            CustomRotationStore.save(this, customRotations)
            saveResinSelectionPrefs(team = null, customId = saved.id)
            editingRotationDraft = null
            logAndRefresh("Đã lưu ${saved.name} (${saved.steps.size} bước)")
            rightContentContainer.post { rebuildRightContent(density) }
        })
        footer.addView(makeMiniBtn("Hủy", density, endMarginDp = 0) {
            editingRotationDraft = null
            rightContentContainer.post { rebuildRightContent(density) }
        })
        box.addView(footer)

        return box
    }

    private fun makeIconTinyBtn(
        symbol: String,
        enabled: Boolean,
        density: Float,
        endMarginDp: Int,
        danger: Boolean = false,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = symbol
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (danger) UiTheme.DANGER_TEXT else UiTheme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            minWidth = UiTheme.dp(26, density)
            minHeight = UiTheme.dp(28, density)
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.35f
            background = UiTheme.interactiveButtonBg(
                if (danger) UiTheme.DANGER_BG else UiTheme.BG_ELEVATED,
                if (danger) UiTheme.DANGER_PRESSED else UiTheme.BORDER,
                if (danger) UiTheme.DANGER_BORDER else UiTheme.BORDER,
                5f,
                density
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (endMarginDp > 0) marginEnd = UiTheme.dp(endMarginDp, density)
            }
            setOnClickListener { if (enabled) onClick() }
        }
    }

    private fun createStyledSwitch(label: String): Switch {
        return Switch(this).apply {
            text = label
            textSize = 12f
            setTextColor(UiTheme.TEXT_PRIMARY)
            setPadding(0, 8, 0, 8)
            thumbTintList = ColorStateList.valueOf(UiTheme.TEXT_PRIMARY)
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(UiTheme.ACCENT, UiTheme.BORDER_STRONG)
            )
        }
    }

    private fun refreshTabStyles(density: Float) {
        tabViews.forEach { (section, tv) ->
            val active = section == selectedSection
            tv.setTextColor(if (active) UiTheme.ACCENT else UiTheme.TEXT_SECONDARY)
            tv.background = UiTheme.rounded(
                if (active) UiTheme.ACCENT_SUBTLE else Color.TRANSPARENT,
                if (active) UiTheme.ACCENT else Color.TRANSPARENT,
                7f,
                density
            )
        }
    }

    // ==================== DRAG & CLAMP ====================
    private fun attachDragAndClick(
        targetView: View,
        params: WindowManager.LayoutParams,
        onClick: (() -> Unit)?
    ) {
        var downX = 0f
        var downY = 0f
        var initX = 0
        var initY = 0
        var moved = false

        targetView.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    initX = params.x
                    initY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > 12 || abs(dy) > 12) moved = true
                    val (screenW, screenH) = getUsableScreenSize()
                    val (clampedX, clampedY) = BotSessionController.clampOverlayPosition(
                        initX + dx,
                        initY + dy,
                        params.width,
                        params.height,
                        screenW,
                        screenH
                    )
                    params.x = clampedX
                    params.y = clampedY
                    val rootToUpdate = if (targetView == bubbleContainer) bubbleContainer else panelView
                    runCatching { windowManager.updateViewLayout(rootToUpdate, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onClick?.invoke()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    moved = false
                    true
                }
                else -> false
            }
        }
    }

    private fun expandPanel() {
        if (expanded || overlayMode != OverlayMode.NONE) return
        val density = resources.displayMetrics.density
        val (panelW, panelH) = computePanelDimensions(density)
        panelParams.width = panelW
        panelParams.height = panelH
        val (screenW, screenH) = getUsableScreenSize()
        val (cx, cy) = BotSessionController.clampOverlayPosition(
            panelParams.x,
            panelParams.y,
            panelW,
            panelH,
            screenW,
            screenH
        )
        panelParams.x = cx
        panelParams.y = cy
        applyPanelSizing(density)

        if (selectedSection == MacroSection.RESIN_FARM || selectedSection == MacroSection.MULTI_TAP) {
            rebuildRightContent(density)
        }
        refreshPanelInfo()
        if (bubbleContainer.isAttachedToWindow) {
            runCatching { windowManager.removeView(bubbleContainer) }
        }
        if (!panelView.isAttachedToWindow) {
            runCatching {
                windowManager.addView(panelView, panelParams)
                expanded = true
                startPanelAnimation()
            }.onFailure {
                expanded = false
                clampAndAddBubble()
            }
        } else {
            expanded = true
            runCatching { windowManager.updateViewLayout(panelView, panelParams) }
            startPanelAnimation()
        }
    }

    private fun collapsePanel() {
        if (!expanded) return
        stopPanelAnimation()
        if (panelView.isAttachedToWindow) {
            runCatching { windowManager.removeView(panelView) }
        }
        expanded = false
        clampAndAddBubble()
        refreshPanelInfo()
    }

    // ==================== START / PAUSE / RESUME / STOP ====================
    private fun startBot() {
        val now = nowMs()
        if (now - lastToggleAtMs < 250L) return
        lastToggleAtMs = now

        if (BotAccessibilityService.instance == null) {
            logAndRefresh("Chưa bật Trợ năng — vào app bật bước 2")
            return
        }
        runningResinMode = false
        resinEnabled = false
        nextRunAtMs = 0L
        runToken++
        handler.removeCallbacksAndMessages(null)
        session.start(now, currentMode.label)
        collapsePanel()
        scheduleLoop(runToken, 400L)
        handler.post(uiTickRunnable)
        refreshPanelInfo()
    }

    private fun togglePauseResume() {
        val now = nowMs()
        // Chống bấm liên tục: mỗi lần đổi trạng thái phải cách nhau đủ xa để token/handler kịp dọn.
        if (now - lastToggleAtMs < 250L) return
        lastToggleAtMs = now
        when (session.state) {
            BotRunState.RUNNING -> {
                runToken++
                handler.removeCallbacksAndMessages(null)
                nextRunAtMs = 0L
                session.pause(now)
                updateCooldownUi(0)
                refreshPanelInfo()
            }
            BotRunState.PAUSED -> {
                if (BotAccessibilityService.instance == null) {
                    logAndRefresh("Chưa bật Trợ năng để tiếp tục")
                    return
                }
                session.resume(now)
                runToken++
                val token = runToken
                handler.post(uiTickRunnable)
                if (runningResinMode) {
                    val plan = activeResinPlan ?: currentSelectedResinPlan()
                    if (plan != null) {
                        activeResinPlan = plan
                        scheduleResinLoop(plan, token, 350L, resinResumeIndex)
                    } else {
                        stopBot("Chưa chọn combo")
                        return
                    }
                } else {
                    scheduleLoop(token, 350L)
                }
                collapsePanel()
                refreshPanelInfo()
            }
            BotRunState.IDLE -> {
                if (selectedSection == MacroSection.RESIN_FARM) {
                    val plan = currentSelectedResinPlan()
                    if (plan != null) {
                        resinEnabled = true
                        startResinPlan(plan)
                    } else {
                        resinEnabled = true
                        logAndRefresh("Chọn team hoặc combo tùy biến trước")
                        rebuildRightContent(resources.displayMetrics.density)
                    }
                } else {
                    startBot()
                }
            }
        }
    }

    private fun stopBot(reason: String? = null) {
        runningResinMode = false
        activeResinPlan = null
        resinResumeIndex = 0
        nextRunAtMs = 0L
        runToken++
        handler.removeCallbacksAndMessages(null)
        session.stop(nowMs(), reason)
        updateCooldownUi(0)
        if (selectedSection == MacroSection.RESIN_FARM && ::rightContentContainer.isInitialized) {
            rightContentContainer.post { rebuildRightContent(resources.displayMetrics.density) }
        }
        refreshPanelInfo()
    }

    private fun activeRunLabel(): String {
        val planName = activeResinPlan?.displayName ?: currentSelectedResinPlan()?.displayName
        return if (runningResinMode && planName != null) {
            "Bí cảnh ($planName)"
        } else {
            currentMode.label
        }
    }

    private fun logAndRefresh(message: String) {
        session.appendLog(message)
        refreshPanelInfo()
    }

    private fun updateCooldownUi(remainSec: Int) {
        if (::bubbleCooldownText.isInitialized) {
            if (session.isRunning && remainSec > 0) {
                bubbleCooldownText.text = "${remainSec}s"
                bubbleCooldownText.visibility = View.VISIBLE
            } else if (session.isPaused) {
                bubbleCooldownText.text = "||"
                bubbleCooldownText.visibility = View.VISIBLE
            } else {
                bubbleCooldownText.visibility = View.GONE
            }
        }
    }

    private fun updateStatsUi() {
        if (!::panelStatsText.isInitialized) return
        val elapsedStr = BotSessionController.formatDuration(session.elapsedMs(nowMs()))
        val stateLabel = when (session.state) {
            BotRunState.RUNNING -> "Đang chạy: ${activeRunLabel()}"
            BotRunState.PAUSED -> "Tạm dừng: ${activeRunLabel()}"
            BotRunState.IDLE -> "Đang dừng"
        }
        panelStatsText.text = "$stateLabel  •  Lượt: ${session.loopCount}  •  $elapsedStr"
        panelStatsText.setTextColor(
            when (session.state) {
                BotRunState.RUNNING -> UiTheme.SUCCESS_TEXT
                BotRunState.PAUSED -> UiTheme.WARN_TEXT
                BotRunState.IDLE -> UiTheme.TEXT_PRIMARY
            }
        )
    }

    private fun refreshPanelInfo() {
        val density = resources.displayMetrics.density
        if (::panelServiceBadge.isInitialized) {
            val accOk = BotAccessibilityService.instance != null
            val capOk = ScreenCaptureService.instance != null
            val accLabel = if (accOk) "Trợ năng OK" else "Trợ năng Tắt"
            val capLabel = if (capOk) "Soi Q Bật" else "Soi Q Tắt"
            panelServiceBadge.text = "$accLabel • $capLabel"
            panelServiceBadge.setTextColor(if (accOk) UiTheme.SUCCESS_TEXT else UiTheme.DANGER_TEXT)
        }

        updateStatsUi()

        if (::btnPauseResume.isInitialized) {
            when (session.state) {
                BotRunState.RUNNING -> {
                    btnPauseResume.text = "Tạm dừng"
                    btnPauseResume.setTextColor(UiTheme.WARN_TEXT)
                    btnPauseResume.background = UiTheme.interactiveButtonBg(
                        UiTheme.WARN_BG,
                        UiTheme.BORDER,
                        UiTheme.WARN_BORDER,
                        7f,
                        density
                    )
                }
                BotRunState.PAUSED -> {
                    btnPauseResume.text = "Tiếp tục"
                    btnPauseResume.setTextColor(UiTheme.ON_ACCENT)
                    btnPauseResume.background = UiTheme.interactiveButtonBg(
                        UiTheme.ACCENT,
                        UiTheme.ACCENT_PRESSED,
                        Color.TRANSPARENT,
                        7f,
                        density
                    )
                }
                BotRunState.IDLE -> {
                    btnPauseResume.text = "Chạy nhanh"
                    btnPauseResume.setTextColor(UiTheme.TEXT_PRIMARY)
                    btnPauseResume.background = UiTheme.interactiveButtonBg(
                        UiTheme.BG_ELEVATED,
                        UiTheme.BORDER,
                        UiTheme.BORDER,
                        7f,
                        density
                    )
                }
            }
        }

        if (::btnStopNow.isInitialized) {
            btnStopNow.isEnabled = session.isActive
            btnStopNow.alpha = if (session.isActive) 1f else 0.45f
        }

        if (::panelMiniLogText.isInitialized) {
            val logs = session.recentLogs()
            panelMiniLogText.text = if (logs.isEmpty()) {
                "Sẵn sàng. Nhấn Vol- để dừng khẩn cấp."
            } else {
                logs.joinToString("\n")
            }
        }

        suppressSwitchEvents = true
        modeSwitches.forEach { (mode, sw) ->
            val shouldBeChecked = session.isActive && !runningResinMode && (mode == currentMode)
            if (sw.isChecked != shouldBeChecked) {
                sw.isChecked = shouldBeChecked
            }
        }
        suppressSwitchEvents = false

        val statusColor = when (session.state) {
            BotRunState.RUNNING -> UiTheme.SUCCESS_TEXT
            BotRunState.PAUSED -> UiTheme.WARN_TEXT
            BotRunState.IDLE -> UiTheme.ACCENT
        }
        if (::bubbleBorderView.isInitialized) {
            (bubbleBorderView.background as? GradientDrawable)?.setStroke(
                (2f * density).toInt().coerceAtLeast(2),
                statusColor
            )
        }
        if (::bubbleStatusDot.isInitialized) {
            (bubbleStatusDot.background as? GradientDrawable)?.setColor(statusColor)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            CatalogRepository.clearIconCache()
        }
    }

    override fun onDestroy() {
        BotAccessibilityService.onEmergencyStop = null
        if (displayListenerRegistered) {
            (getSystemService(DISPLAY_SERVICE) as? DisplayManager)
                ?.unregisterDisplayListener(displayListener)
            displayListenerRegistered = false
        }
        layoutHandler.removeCallbacksAndMessages(null)
        // Nhả MediaProjection cùng menu nổi để không để luồng chụp màn hình chạy mồ côi.
        ScreenCaptureService.instance?.shutdown()
        runningResinMode = false
        activeResinPlan = null
        samplingPeekInProgress = false
        nextRunAtMs = 0L
        runToken++
        handler.removeCallbacksAndMessages(null)
        session.stop(nowMs())
        stopPanelAnimation()
        if (::windowManager.isInitialized) {
            markerOverlayView?.let { runCatching { windowManager.removeView(it) } }
            if (::panelView.isInitialized && panelView.isAttachedToWindow) {
                runCatching { windowManager.removeView(panelView) }
            }
            if (::bubbleContainer.isInitialized && bubbleContainer.isAttachedToWindow) {
                runCatching { windowManager.removeView(bubbleContainer) }
            }
        }
        markerOverlayView = null
        overlayMode = OverlayMode.NONE
        expanded = false
        panelBgImageView?.setImageDrawable(null)
        releaseDrawable(panelBgDrawable)
        panelBgDrawable = null
        bubbleBitmap?.let { if (!it.isRecycled) runCatching { it.recycle() } }
        bubbleBitmap = null
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        scheduleRelayoutForScreenChange()
    }

    private fun scheduleRelayoutForScreenChange() {
        if (!::windowManager.isInitialized) return
        layoutHandler.removeCallbacksAndMessages(null)
        layoutHandler.post { relayoutForScreenChange() }
        // Metrics của một số máy cập nhật trễ sau xoay; dàn lại lần 2 cho chắc.
        layoutHandler.postDelayed({ relayoutForScreenChange() }, 400L)
    }

    private fun relayoutForScreenChange() {
        if (!::windowManager.isInitialized || !::bubbleParams.isInitialized || !::panelParams.isInitialized) return
        val density = resources.displayMetrics.density
        val (screenW, screenH) = getUsableScreenSize()

        val (bx, by) = BotSessionController.clampOverlayPosition(
            bubbleParams.x, bubbleParams.y, bubbleParams.width, bubbleParams.height, screenW, screenH
        )
        bubbleParams.x = bx
        bubbleParams.y = by
        if (::bubbleContainer.isInitialized && bubbleContainer.isAttachedToWindow) {
            runCatching { windowManager.updateViewLayout(bubbleContainer, bubbleParams) }
        }

        val (pw, ph) = OverlayGeometry.panelSize(screenW, screenH, density)
        panelParams.width = pw
        panelParams.height = ph
        val (px, py) = BotSessionController.clampOverlayPosition(
            panelParams.x, panelParams.y, pw, ph, screenW, screenH
        )
        panelParams.x = px
        panelParams.y = py
        applyPanelSizing(density)
        if (::panelView.isInitialized && panelView.isAttachedToWindow) {
            runCatching { windowManager.updateViewLayout(panelView, panelParams) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val EXTRA_MODE = "extra_mode"
        const val ACTION_RELOAD_BG = "com.genshin.bot.ACTION_RELOAD_BG"
        const val CUSTOM_PANEL_BG_FILE = "custom_panel_bg"

        private const val PREFS_OVERLAY = "genshin_bot_assets"
        private const val KEY_PANEL_ALPHA = "panel_ui_alpha"
        private const val KEY_RESIN_GUIDE_DISMISSED = "resin_first_guide_dismissed"
        private const val KEY_AUTO_STOP_LOOPS = "auto_stop_max_loops"
        private const val KEY_AUTO_STOP_MINUTES = "auto_stop_max_minutes"
        private const val KEY_RESIN_TEAM = "selected_resin_team"
    }
}
