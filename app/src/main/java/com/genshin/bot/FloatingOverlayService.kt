package com.genshin.bot

import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.content.res.Configuration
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
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt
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

    private var sidebarView: LinearLayout? = null
    private var panelInnerContainer: FrameLayout? = null
    private var panelBgImageView: ImageView? = null
    private var panelScrimView: View? = null
    private var panelContentScrollView: ScrollView? = null
    private var panelOpacitySeekBar: SeekBar? = null
    private var markerOverlayView: View? = null
    private var visionDebugOverlayView: VisionDebugOverlayView? = null
    private val visionDebugHideRunnable = Runnable { hideVisionDebugOverlay() }

    private val visionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var visionJob: Job? = null

    private val tabViews = mutableMapOf<MacroSection, TextView>()
    private val modeSwitches = mutableMapOf<MacroMode, Switch>()

    private val handler = Handler(Looper.getMainLooper())
    private val layoutHandler = Handler(Looper.getMainLooper())
    private val session = BotSessionController(
        maxLogLines = 3,
        maxDiagnosticLines = BotSessionController.DEFAULT_DIAGNOSTIC_LOG_LINES
    )
    private val comboEngine = ComboExecutionEngine(session)
    private val macroFrameDropGuard = FrameDropGuard()
    private val toggleDebouncer = ToggleDebouncer(ToggleDebouncer.DEFAULT_DEBOUNCE_MS)
    private val foregroundGameGuard = ForegroundGameGuard()
    private val thermalWatchdog = ThermalBatteryWatchdog()
    private val thermalBatteryGuard = ThermalBatteryGuard()
    private val farmSessionStats = FarmSessionStats()

    private var humanizedInputEnabled = true
    private var emergencyKeyConfig = EmergencyKeyConfig.DEFAULT
    private var screenReceiverRegistered = false
    private var batteryReceiverRegistered = false
    private var displayListenerRegistered = false

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) scheduleRelayoutForScreenChange()
        }
    }

    private val screenLockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (isServiceDestroyed) return
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                when (val act = foregroundGameGuard.onScreenLockedOrOff(session.isRunning)) {
                    is GameGuardAction.AutoPause -> pauseForSafetyGuard(act.reason)
                    is GameGuardAction.Allow -> Unit
                }
            }
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (isServiceDestroyed || intent?.action != Intent.ACTION_BATTERY_CHANGED) return
            val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, 0)
            val reading = BatteryReading.fromAndroidExtras(tempTenths, level, scale, status) ?: return
            val isMidDomainRun = runningResinMode && session.isRunning &&
                (domainFarmConfig.visionModeEnabled || domainFarmConfig.claimMode != DomainClaimMode.MANUAL)
            when (val guardAct = thermalBatteryGuard.evaluate(reading, session.isRunning, isMidDomainRun)) {
                is ThermalBatteryGuardDecision.DeferStopAfterCurrentRun -> {
                    logAndRefresh(guardAct.reason)
                }
                is ThermalBatteryGuardDecision.StopNow -> {
                    stopBot(guardAct.reason)
                    Toast.makeText(this@FloatingOverlayService, guardAct.reason, Toast.LENGTH_LONG).show()
                }
                is ThermalBatteryGuardDecision.Ok -> Unit
            }
            // Đồng bộ số đo cho bộ trạng thái trực quan (không gọi AutoPause trùng lặp với ThermalBatteryGuard).
            thermalWatchdog.evaluate(reading, isBotRunning = false)
            publishLiveStats()
            if (expanded) updateStatsUi()
        }
    }

    @Volatile
    private var runningResinMode = false

    @Volatile
    private var isServiceDestroyed = false

    private var expanded = false
    private var overlayMode = OverlayMode.NONE
    private var runToken = 0
    private var pausedMacroStepIndex = 0
    private var pausedMacroByAccLoss = false
    private var nextRunAtMs = 0L
    private var lastDisplayedCooldownLabel: String? = null
    private var lastRenderedButtonState: BotRunState? = null
    private var lastRenderedBubbleState: BotRunState? = null
    private var suppressSwitchEvents = false
    private var samplingPeekInProgress = false
    private var currentMode = MacroMode.DIALOG_SKIP
    private var selectedSection = MacroSection.entries.first()
    private var uiAlphaPercent = OverlayPrefsState.DEFAULT_PANEL_ALPHA

    // Resin & Custom Rotation + Live Q + Closed-loop Domain Farm + 2D Drag/Scale
    private var resinEnabled = true
    private var selectedResinTeam: ResinTeam? = ResinTeam.MAVUIKA
    private var useCustomTeamPreset = false
    private var customTeamPresetExpanded = false
    private var customTeamRotationConfig = CustomTeamRotationConfig.DEFAULT
    private var selectedCustomRotationId: String? = null
    private var customRotations: List<CustomRotation> = emptyList()
    private var editingRotationDraft: CustomRotation? = null
    private var learnedQSamples: Array<LearnedBurstSample?> = arrayOfNulls(4)
    private var domainFarmConfig = DomainFarmConfig.DEFAULT
    private var rotationsInCurrentClear = 0
    private var completedDomainClears = 0
    private var resinFirstGuideDismissed = true
    private var savedMenuX: Int = OverlayPrefsState.UNSET_MENU_COORD
    private var savedMenuY: Int = OverlayPrefsState.UNSET_MENU_COORD
    private var menuScale: Float = DomainFarmConfig.DEFAULT_MENU_SCALE
    private var advancedMsExpanded: Boolean = false

    // Smart Skip/Loot & Multi-Tap Utility
    private var smartSkipLootConfig = SmartSkipLootConfig()
    private var multiTapConfig = MultiTapConfig()

    private var bubbleBitmap: Bitmap? = null
    private var panelBgDrawable: Drawable? = null

    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var panelParams: WindowManager.LayoutParams

    private fun nowMs(): Long = SystemClock.elapsedRealtime()

    private enum class OverlayMode {
        NONE,
        PREVIEW,
        CALIBRATE,
        MULTI_TAP_POINTS
    }

    private val uiTickRunnable = object : Runnable {
        override fun run() {
            if (isServiceDestroyed || !session.isActive) {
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
            if (expanded) {
                updateStatsUi()
            }
            val nextTickMs = OverlayRuntimePolicy.computeAdaptiveUiTickMs(
                expanded = expanded,
                state = session.state,
                hasVisibleCooldown = sec > 0
            )
            if (nextTickMs > 0L) {
                handler.postDelayed(this, nextTickMs)
            }
        }
    }

    private fun checkActiveStopReason(now: Long): String? {
        session.checkAutoStop(now)?.let { return it }
        if (!runningResinMode) {
            return when (currentMode) {
                MacroMode.DIALOG_SKIP, MacroMode.COLLECT_TAP ->
                    smartSkipLootConfig.checkAutoStop(currentMode, session.loopCount)
                MacroMode.MULTI_TAP -> multiTapConfig.checkAutoStop(session.loopCount)
                else -> null
            }
        }
        return null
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

    // ==================== STANDARD MACRO EXECUTION ====================
    private fun scheduleLoop(token: Int, delayMs: Long = 0L) {
        if (delayMs >= 1500L) {
            nextRunAtMs = nowMs() + delayMs
        } else {
            nextRunAtMs = 0L
            updateCooldownUi(0)
        }

        handler.postDelayed({
            if (isServiceDestroyed || !session.isRunning || runningResinMode || token != runToken) return@postDelayed
            nextRunAtMs = 0L
            updateCooldownUi(0)

            val now = nowMs()
            val stopReason = checkActiveStopReason(now)
            if (stopReason != null) {
                stopBot(stopReason)
                Toast.makeText(this, stopReason, Toast.LENGTH_SHORT).show()
                return@postDelayed
            }

            if (BotAccessibilityService.instance == null) {
                pauseForAccessibilityLoss()
                return@postDelayed
            }

            val steps = resolveActiveModeSteps()
            if (steps.isEmpty()) {
                stopBot("Chế độ này chưa có bước bấm")
                return@postDelayed
            }

            val startIndex = if (pausedMacroStepIndex in steps.indices) pausedMacroStepIndex else 0
            if (startIndex == 0) {
                val count = session.nextLoopNumber
                logAndRefresh("${currentMode.label} • Lượt #$count")
            } else {
                logAndRefresh("Tiếp tục ${currentMode.label} (bước ${startIndex + 1}/${steps.size})")
            }

            runSteps(steps, startIndex, token) {
                if (isServiceDestroyed || !session.isRunning || runningResinMode || token != runToken) return@runSteps
                pausedMacroStepIndex = 0
                session.recordLoop()
                val afterStop = checkActiveStopReason(nowMs())
                if (afterStop != null) {
                    stopBot(afterStop)
                    Toast.makeText(this, afterStop, Toast.LENGTH_SHORT).show()
                } else {
                    val baseDelay = resolveActiveLoopDelayMs()
                    val jitterRange = if (currentMode == MacroMode.MULTI_TAP) 20L else 220L
                    val nextDelay = (baseDelay + Random.nextLong(0L, jitterRange)).coerceAtLeast(40L)
                    scheduleLoop(token, nextDelay)
                }
            }
        }, delayMs)
    }

    private fun runSteps(
        steps: List<TapStep>,
        index: Int,
        token: Int,
        onFinished: () -> Unit
    ) {
        if (isServiceDestroyed || !session.isRunning || runningResinMode || token != runToken) {
            return
        }
        if (index >= steps.size) {
            pausedMacroStepIndex = 0
            onFinished()
            return
        }
        val service = BotAccessibilityService.instance
        if (service == null) {
            pausedMacroStepIndex = index
            pauseForAccessibilityLoss()
            return
        }
        pausedMacroStepIndex = index
        val step = steps[index]
        service.tapPercent(step.xPct, step.yPct) { outcome, elapsedMs ->
            if (isServiceDestroyed || !session.isRunning || runningResinMode || token != runToken) return@tapPercent
            val baseWait = HumanizedInputEngine.jitterDurationMs(
                baseMs = step.delayMs,
                minMs = 60L,
                config = BotAccessibilityService.humanizedInputConfig
            )
            val timing = macroFrameDropGuard.onGestureResult(
                stepName = "${currentMode.label}#${index + 1}",
                outcome = outcome,
                expectedGestureMs = EXPECTED_TAP_MS,
                actualElapsedMs = elapsedMs,
                baseDelayMs = baseWait
            )
            if (timing.lagDriftMs > 0L) session.recordLagSpike()
            if (timing.retrySameStep) session.recordRetry()
            if (timing.pauseDueToFailures) {
                runToken++
                handler.removeCallbacksAndMessages(null)
                nextRunAtMs = 0L
                session.pause(nowMs())
                if (timing.logMessage != null) {
                    session.appendLog(timing.logMessage, elapsedOverrideMs = session.elapsedMs(nowMs()))
                }
                updateCooldownUi(0)
                refreshPanelInfo()
                return@tapPercent
            }
            if (timing.logMessage != null) {
                logAndRefresh(timing.logMessage)
            }
            val nextIdx = if (timing.retrySameStep) index else index + 1
            pausedMacroStepIndex = if (nextIdx < steps.size) nextIdx else 0
            handler.postDelayed({
                runSteps(steps, nextIdx, token, onFinished)
            }, timing.nextDelayMs)
        }
    }

    // ==================== RESIN & CUSTOM ROTATION EXECUTION ====================
    private fun currentSelectedResinPlan(): ResinPlan? {
        if (useCustomTeamPreset) {
            return customTeamRotationConfig.compileToPlan()
        }
        val cid = selectedCustomRotationId
        if (cid != null) {
            val custom = customRotations.firstOrNull { it.id == cid }
            if (custom != null) return RotationCompiler.plan(custom)
        }
        return selectedResinTeam?.let { team ->
            ResinDomainConfig.presetPlan(
                team = team,
                mapping = domainFarmConfig.mappingFor(team),
                mavuikaSpinHoldMs = domainFarmConfig.mavuikaSpinHoldMs
            )
        }
    }

    /** Hàm chạy thẳng tới chìa dùng chung cho cả nút "Bắt đầu" và "Test chạy tới chìa" (Joystick 2 pha continueStroke khóa trục X). */
    private fun dispatchRunToKey(
        svc: BotAccessibilityService,
        durationMs: Long,
        logPrefix: String,
        shouldContinue: () -> Boolean,
        onFinished: ((GestureOutcome, Long) -> Unit)? = null
    ) {
        val (jx, jy) = ButtonCoordsStore.get(this, BotButton.JOYSTICK)
        val (_, endY) = ResinDomainConfig.computeJoystickDragTarget(jx, jy)
        var coordTag = ""
        svc.runToKey(
            centerXPct = jx,
            centerYPct = jy,
            apexYPct = endY,
            durationMs = durationMs,
            shouldContinue = shouldContinue,
            onPlanReady = { p ->
                coordTag = p.formatCoordSummary()
                logAndRefresh("$logPrefix (${durationMs}ms) $coordTag")
            }
        ) { outcome, elapsedMs ->
            handler.post {
                if (!isServiceDestroyed) {
                    logAndRefresh("$logPrefix ${outcome.toCallbackLogLabel()} $coordTag (${elapsedMs}ms)")
                    onFinished?.invoke(outcome, elapsedMs)
                }
            }
        }
    }

    /** Chạy thử 1 lượt đẩy Joystick thẳng tới chìa để căn nhanh thời gian chạy mà không vào đánh. */
    private fun testWalkToKeyOnce() {
        val svc = BotAccessibilityService.instance
        if (svc == null) {
            logAndRefresh("Chưa bật Trợ năng — vào app bật bước 2")
            Toast.makeText(this, "Chưa bật dịch vụ Trợ năng", Toast.LENGTH_SHORT).show()
            return
        }
        if (session.isActive) {
            stopBot("Dừng để test chạy tới chìa")
        }
        val cfg = domainFarmConfig.sanitized()
        val moveMs = if (cfg.runFromGateOnStart) cfg.doorWalkToKeyMs else cfg.retryWalkToKeyMs
        val label = if (cfg.runFromGateOnStart) "Chạy cửa" else "Đánh lại"
        collapsePanel()
        Toast.makeText(this, "Đẩy Joystick ${moveMs}ms...", Toast.LENGTH_SHORT).show()
        handler.postDelayed({
            if (isServiceDestroyed) return@postDelayed
            val activeSvc = BotAccessibilityService.instance ?: return@postDelayed
            dispatchRunToKey(
                svc = activeSvc,
                durationMs = moveMs,
                logPrefix = "Test chìa ($label)",
                shouldContinue = { !isServiceDestroyed && !session.isActive }
            )
        }, ResinDomainConfig.PANEL_COLLAPSE_SETTLE_MS)
    }

    private fun startResinPlan(plan: ResinPlan) {
        if (BotAccessibilityService.instance == null) {
            logAndRefresh("Chưa bật Trợ năng — vào app bật bước 2")
            return
        }
        if (plan.steps.isEmpty()) {
            logAndRefresh("Combo '${plan.displayName}' chưa có bước nào")
            return
        }

        val cfg = domainFarmConfig.sanitized()
        if (cfg.visionModeEnabled && !DomainVisionEngine.isMediaProjectionReady()) {
            session.clearLogs()
            logAndRefresh("Cảnh báo: Chưa cấp quyền MediaProjection — bấm Test mắt để cấp quyền")
            Toast.makeText(this, "Chưa cấp quyền Đôi mắt (Ghi màn hình)", Toast.LENGTH_LONG).show()
            return
        }

        // Luôn reset sạch trạng thái lượt mới và thu gọn menu nổi TRƯỚC khi bật ForegroundGameGuard
        // để sự kiện đóng cửa sổ overlay không tự kích hoạt AutoPause làm hụt bước chạy tới chìa.
        visionJob?.cancel()
        visionJob = null
        handler.removeCallbacksAndMessages(null)
        foregroundGameGuard.onSessionStopped()
        val wasPanelExpanded = expanded
        if (wasPanelExpanded) {
            collapsePanel(immediate = true)
        }

        val presetTeam = if (!useCustomTeamPreset && selectedCustomRotationId == null) selectedResinTeam else null
        runningResinMode = true
        pausedMacroByAccLoss = false
        pausedMacroStepIndex = 0
        rotationsInCurrentClear = 0
        completedDomainClears = 0
        nextRunAtMs = 0L
        thermalBatteryGuard.clearPendingStop()
        val token = comboEngine.startPlan(plan, nowMs(), presetTeam = presetTeam)
        if (!cfg.visionModeEnabled) {
            farmSessionStats.beginRun(nowMs())
        }
        if (cfg.claimMode != DomainClaimMode.MANUAL || cfg.visionModeEnabled) {
            session.domainClaimCountOverride = 0
        }
        runToken = token

        suppressSwitchEvents = true
        modeSwitches.values.forEach { it.isChecked = false }
        suppressSwitchEvents = false

        if (cfg.visionModeEnabled) {
            foregroundGameGuard.onSessionStarted()
            refreshPanelInfo()
            handler.post(uiTickRunnable)
            startVisionFullAutoJob(plan, cfg, token)
            return
        }

        val entrySteps = DomainEntryPlanner.buildSteps(
            config = cfg,
            isFirstEntryFromDoor = cfg.runFromGateOnStart,
            panelExpanded = wasPanelExpanded,
            isRetryAfterClaim = false
        )
        if (!wasPanelExpanded) {
            foregroundGameGuard.onSessionStarted()
        }

        refreshPanelInfo()
        handler.post(uiTickRunnable)

        executeDomainEntrySteps(plan, entrySteps, index = 0, token = token)
    }

    private fun startVisionFullAutoJob(plan: ResinPlan, cfg: DomainFarmConfig, token: Int) {
        val visionGateway = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady(): Boolean = DomainVisionEngine.isMediaProjectionReady()
            override fun screenWidthPx(): Int = getRealScreenSize().first
            override suspend fun scanTopBanner(): List<VisionTextBox> =
                withContext(Dispatchers.Default) { DomainVisionEngine.scanTopBanner()?.boxes.orEmpty() }
            override suspend fun scanLeftObjective(): List<VisionTextBox> =
                withContext(Dispatchers.Default) { DomainVisionEngine.scanLeftObjective()?.boxes.orEmpty() }
            override suspend fun scanInteract(): List<VisionTextBox> {
                val (ix, iy) = ButtonCoordsStore.get(this@FloatingOverlayService, BotButton.INTERACT)
                return withContext(Dispatchers.Default) { DomainVisionEngine.scanInteract(ix, iy)?.boxes.orEmpty() }
            }
            override suspend fun scanResinPopup(): VisionRoiScanResult? =
                withContext(Dispatchers.Default) { DomainVisionEngine.scanResinPopup() }
            override suspend fun scanAlertPopup(): List<VisionTextBox> =
                withContext(Dispatchers.Default) { DomainVisionEngine.scanAlertPopup()?.boxes.orEmpty() }
            override suspend fun scanRetry(): List<VisionTextBox> {
                val (rx, ry) = ButtonCoordsStore.getExtra(this@FloatingOverlayService, DomainExtraButton.CONTINUE_CHALLENGE)
                return withContext(Dispatchers.Default) { DomainVisionEngine.scanRetry(rx, ry)?.boxes.orEmpty() }
            }
            override suspend fun detectMinimapHeadingOffsetDeg(): Float? =
                withContext(Dispatchers.Default) { DomainVisionEngine.detectMinimapHeadingOffsetDeg() }
        }

        val actionGateway = object : VisionActionGateway {
            override fun isAccessibilityReady(): Boolean = BotAccessibilityService.instance != null

            override suspend fun collapseOverlayIfExpanded(): Boolean {
                if (!expanded) return false
                collapsePanel(immediate = true)
                return true
            }

            override suspend fun tapPercent(xPct: Float, yPct: Float) {
                val svc = BotAccessibilityService.instance ?: return
                suspendCancellableCoroutine { cont ->
                    svc.tapPercent(xPct, yPct, jitterPx = 4) { _, _ ->
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
            }

            override suspend fun tapButton(button: BotButton) {
                val (x, y) = ButtonCoordsStore.get(this@FloatingOverlayService, button)
                tapPercent(x, y)
            }

            override suspend fun tapExtraButton(button: DomainExtraButton) {
                val (x, y) = ButtonCoordsStore.getExtra(this@FloatingOverlayService, button)
                tapPercent(x, y)
            }

            override suspend fun tapDash() {
                val (x, y) = ButtonCoordsStore.getDash(this@FloatingOverlayService)
                tapPercent(x, y)
            }

            override suspend fun holdButton(
                button: BotButton,
                holdMs: Long,
                chunkMs: Long,
                shouldContinue: () -> Boolean
            ) {
                val svc = BotAccessibilityService.instance ?: return
                val (x, y) = ButtonCoordsStore.get(this@FloatingOverlayService, button)
                suspendCancellableCoroutine { cont ->
                    val checkAlive = { resinAlive(token) && !comboEngine.domainCleared && shouldContinue() && cont.isActive }
                    val done: (GestureOutcome, Long) -> Unit = { _, _ ->
                        if (cont.isActive) cont.resume(Unit)
                    }
                    if (button == BotButton.ATTACK) {
                        svc.holdAttackPercent(x, y, holdMs, chunkMs = chunkMs, shouldContinue = checkAlive, onDone = done)
                    } else {
                        svc.holdPercent(x, y, holdMs, chunkMs = chunkMs, shouldContinue = checkAlive, onDone = done)
                    }
                }
            }

            override suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean) {
                val svc = BotAccessibilityService.instance ?: return
                val (jx, jy) = ButtonCoordsStore.get(this@FloatingOverlayService, BotButton.JOYSTICK)
                val (_, apexY) = ResinDomainConfig.computeJoystickDragTarget(jx, jy)
                suspendCancellableCoroutine { cont ->
                    svc.pushJoystickUntilStopPercent(
                        centerXPct = jx,
                        centerYPct = jy,
                        apexYPct = apexY,
                        maxHoldMs = maxHoldMs,
                        chunkMs = BotAccessibilityService.VISION_WALK_CHUNK_MS,
                        shouldContinue = { resinAlive(token) && shouldContinue() && cont.isActive }
                    ) { _, _ ->
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
            }

            override suspend fun swipeCameraHorizontalPx(swipePx: Int) {
                val svc = BotAccessibilityService.instance ?: return
                suspendCancellableCoroutine { cont ->
                    svc.swipeCameraHorizontalPx(swipePx) { _, _ ->
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
            }

            override fun inspectBurstReady(slot: Int): Boolean? {
                val (qx, qy) = ButtonCoordsStore.get(this@FloatingOverlayService, BotButton.BURST_Q)
                val learned = if (slot in 1..4) learnedQSamples[slot - 1] else null
                val res = ScreenCaptureService.instance?.inspectBurst(qx, qy, learned)
                session.recordBurstCheck(res)
                return res?.ready
            }

            override fun onLog(message: String) {
                logAndRefresh(message)
            }

            override fun onRunStarted(runNumber: Int) {
                farmSessionStats.beginRun(nowMs())
            }

            override fun onVisionComboInterrupted() {
                farmSessionStats.recordVisionInterrupt()
            }

            override fun onRunClaimed(completedRuns: Int) {
                farmSessionStats.recordRunCompleted(cfg.claimMode, nowMs())
                if (Looper.myLooper() != Looper.getMainLooper()) {
                    handler.post {
                        if (!isServiceDestroyed) {
                            completedDomainClears = completedRuns
                            session.domainClaimCountOverride = completedRuns
                            refreshPanelInfo()
                        }
                    }
                    return
                }
                completedDomainClears = completedRuns
                session.domainClaimCountOverride = completedRuns
                refreshPanelInfo()
            }

            override fun consumeDeferredThermalStopReason(): String? =
                thermalBatteryGuard.consumeDeferredStopAfterRun()
        }

        thermalBatteryGuard.clearPendingStop()
        val coordinator = VisionDomainCoordinator(comboEngine, visionGateway, actionGateway)
        visionJob = visionScope.launch {
            val report = coordinator.runFullAuto(plan, cfg) { nowMs() }
            if (!isServiceDestroyed && runningResinMode && token == comboEngine.runToken &&
                report.outcome != VisionStopOutcome.CANCELLED
            ) {
                val stopMsg = when (report.outcome) {
                    VisionStopOutcome.COMPLETED_MAX_RUNS -> "Đôi mắt: xong ${report.completedRuns} lượt"
                    VisionStopOutcome.STOPPED_AT_TREE_MANUAL -> "Đôi mắt: dừng tại Cổ Thụ (Thủ công)"
                    VisionStopOutcome.STOPPED_RESIN_EXHAUSTED -> "Đôi mắt: hết ${cfg.claimMode.shortLabel}"
                    VisionStopOutcome.STOPPED_INVENTORY_FULL -> "Túi Thánh Di Vật đầy - dừng an toàn"
                    VisionStopOutcome.STOPPED_CHALLENGE_FAILED -> "Khiêu chiến thất bại - dừng an toàn"
                    VisionStopOutcome.STOPPED_NETWORK_DISCONNECTED -> "Mất kết nối quá 25s - dừng an toàn"
                    VisionStopOutcome.STOPPED_THERMAL_BATTERY_GUARD ->
                        report.lastDetectedText ?: "Bảo vệ nhiệt & pin - dừng an toàn"
                    VisionStopOutcome.STOPPED_NO_MEDIA_PROJECTION -> "Thiếu quyền Ghi màn hình"
                    VisionStopOutcome.STOPPED_NO_ACCESSIBILITY -> "Thiếu quyền Trợ năng"
                    VisionStopOutcome.STOPPED_TREE_NOT_FOUND -> "Không thấy Cổ Thụ"
                    VisionStopOutcome.STOPPED_RETRY_NOT_FOUND -> "Không thấy nút Tiếp tục"
                    VisionStopOutcome.STOPPED_COMBAT_TIMEOUT -> "Quá thời gian đánh"
                    VisionStopOutcome.STOPPED_WATCHDOG_STUCK ->
                        "Watchdog kẹt pha: ${report.lastDetectedText ?: "không rõ"}"
                    VisionStopOutcome.STOPPED_SESSION_LIMIT -> "Đạt giới hạn phiên"
                    VisionStopOutcome.CANCELLED -> null
                }
                stopBot(stopMsg)
            }
        }
    }

    private fun hideVisionDebugOverlay(): Boolean {
        layoutHandler.removeCallbacks(visionDebugHideRunnable)
        val view = visionDebugOverlayView ?: return false
        visionDebugOverlayView = null
        if (::windowManager.isInitialized && view.isAttachedToWindow) {
            runCatching { windowManager.removeView(view) }
        }
        return true
    }

    private fun showVisionDebugOverlay(items: List<VisionDebugRoiBox>) {
        if (isServiceDestroyed || !::windowManager.isInitialized) return
        hideVisionDebugOverlay()
        val (sw, sh) = getRealScreenSize()
        val overlay = VisionDebugOverlayView(this, items, sw, sh)
        val params = VisionDebugOverlayView.buildWindowLayoutParams(sw, sh, overlayWindowType())
        val added = runCatching {
            windowManager.addView(overlay, params)
            true
        }.getOrDefault(false)
        if (added) {
            visionDebugOverlayView = overlay
            layoutHandler.postDelayed(visionDebugHideRunnable, VisionDebugOverlayView.DISPLAY_DURATION_MS)
        }
    }

    private fun testVisionEyesOnce() {
        // Nếu khung debug ROI đang hiển thị thì bấm lại nút Test mắt sẽ ẩn sớm ngay lập tức.
        if (hideVisionDebugOverlay()) {
            logAndRefresh("Đã ẩn khung Test mắt")
            return
        }
        if (!DomainVisionEngine.isMediaProjectionReady()) {
            logAndRefresh("Chưa có quyền Đôi mắt — mở hộp thoại cấp quyền")
            startColorCapturePermission()
            return
        }
        if (samplingPeekInProgress) return
        samplingPeekInProgress = true
        val hidePanel = expanded && ::panelView.isInitialized && panelView.isAttachedToWindow
        if (hidePanel) panelView.visibility = View.INVISIBLE
        layoutHandler.postDelayed({
            visionScope.launch {
                try {
                    val (ix, iy) = ButtonCoordsStore.get(this@FloatingOverlayService, BotButton.INTERACT)
                    val (rx, ry) = ButtonCoordsStore.getExtra(this@FloatingOverlayService, DomainExtraButton.CONTINUE_CHALLENGE)
                    val interactRoi = DomainVisionRois.interactRoi(ix, iy)
                    val retryRoi = DomainVisionRois.retryRoi(rx, ry)

                    val (summary, debugBoxes) = withContext(Dispatchers.Default) {
                        val heading = DomainVisionEngine.detectMinimapHeadingOffsetDeg()
                        val top = DomainVisionEngine.scanTopBanner()?.boxes.orEmpty()
                        val left = DomainVisionEngine.scanLeftObjective()?.boxes.orEmpty()
                        val interact = DomainVisionEngine.scanInteract(ix, iy)?.boxes.orEmpty()
                        val popup = DomainVisionEngine.scanResinPopup()?.boxes.orEmpty()
                        val retry = DomainVisionEngine.scanRetry(rx, ry)?.boxes.orEmpty()

                        fun joined(boxes: List<VisionTextBox>): String =
                            boxes.map { it.text.trim() }.filter { it.isNotEmpty() }.joinToString(" | ")

                        val topTxt = joined(top)
                        val leftTxt = joined(left)
                        val interactTxt = joined(interact)
                        val popupTxt = joined(popup)
                        val retryTxt = joined(retry)

                        val boxes = listOf(
                            VisionDebugRoiBox(
                                name = "TOP_BANNER",
                                roi = DomainVisionRois.TOP_BANNER,
                                detailText = VisionRoiGeometry.formatCompactLabel("TOP_BANNER", topTxt),
                                highlighted = topTxt.isNotEmpty()
                            ),
                            VisionDebugRoiBox(
                                name = "LEFT_OBJECTIVE",
                                roi = DomainVisionRois.LEFT_OBJECTIVE,
                                detailText = VisionRoiGeometry.formatCompactLabel("LEFT_OBJ", leftTxt),
                                highlighted = leftTxt.isNotEmpty()
                            ),
                            VisionDebugRoiBox(
                                name = "MINIMAP",
                                roi = DomainVisionRois.MINIMAP,
                                detailText = VisionRoiGeometry.formatHeadingLabel(heading),
                                highlighted = heading != null
                            ),
                            VisionDebugRoiBox(
                                name = "INTERACT",
                                roi = interactRoi,
                                detailText = VisionRoiGeometry.formatCompactLabel("INTERACT", interactTxt),
                                highlighted = interactTxt.isNotEmpty()
                            ),
                            VisionDebugRoiBox(
                                name = "RESIN_POPUP",
                                roi = DomainVisionRois.RESIN_POPUP,
                                detailText = VisionRoiGeometry.formatCompactLabel("RESIN_POPUP", popupTxt),
                                highlighted = popupTxt.isNotEmpty()
                            ),
                            VisionDebugRoiBox(
                                name = "RETRY",
                                roi = retryRoi,
                                detailText = VisionRoiGeometry.formatCompactLabel("RETRY", retryTxt),
                                highlighted = retryTxt.isNotEmpty()
                            )
                        )

                        val headingStr = if (heading != null) "Bắc ${"%+.1f".format(heading)}°" else "Bắc: --"
                        val sampleTexts = listOf(topTxt, leftTxt, interactTxt, popupTxt, retryTxt)
                            .filter { it.isNotEmpty() }
                            .take(3)
                        val textStr = if (sampleTexts.isEmpty()) "Chưa thấy chữ ROI" else sampleTexts.joinToString(" | ")
                        ("Test mắt: $headingStr • $textStr") to boxes
                    }

                    // Vẽ khung ROI sau khi đã chụp xong hoàn toàn để không dính khung debug vào ảnh MediaProjection.
                    showVisionDebugOverlay(debugBoxes)
                    logAndRefresh(summary)
                } finally {
                    if (::panelView.isInitialized) panelView.visibility = View.VISIBLE
                    samplingPeekInProgress = false
                }
            }
        }, if (hidePanel) 180L else 0L)
    }

    private fun resinAlive(token: Int): Boolean =
        !isServiceDestroyed && session.isRunning && runningResinMode && token == comboEngine.runToken

    private fun executeDomainEntrySteps(
        plan: ResinPlan,
        entrySteps: List<DomainEntryStep>,
        index: Int,
        token: Int
    ) {
        if (!resinAlive(token)) return
        if (index >= entrySteps.size) {
            scheduleResinLoop(plan, token, 0L)
            return
        }
        when (val step = entrySteps[index]) {
            is DomainEntryStep.CollapseOverlay -> {
                if (expanded) collapsePanel()
                handler.postDelayed({
                    if (!resinAlive(token)) return@postDelayed
                    foregroundGameGuard.onSessionStarted()
                    executeDomainEntrySteps(plan, entrySteps, index + 1, token)
                }, step.settleAfterMs)
            }
            is DomainEntryStep.TapDismissLeyLine -> {
                val svc = BotAccessibilityService.instance
                if (svc == null) {
                    pauseForAccessibilityLoss()
                    return
                }
                val tapNumber = entrySteps.take(index + 1).count { it is DomainEntryStep.TapDismissLeyLine }
                logAndRefresh("Tắt Địa Mạch #$tapNumber (50%, 20%)")
                svc.tapPercent(step.xPct, step.yPct, jitterPx = 2) { _, _ ->
                    if (!resinAlive(token)) return@tapPercent
                    handler.postDelayed({
                        executeDomainEntrySteps(plan, entrySteps, index + 1, token)
                    }, step.waitAfterMs)
                }
            }
            is DomainEntryStep.PushJoystickToKey -> {
                val svc = BotAccessibilityService.instance
                if (svc == null) {
                    pauseForAccessibilityLoss()
                    return
                }
                dispatchRunToKey(
                    svc = svc,
                    durationMs = step.holdMs,
                    logPrefix = "Chạy chìa",
                    shouldContinue = { resinAlive(token) }
                ) { _, _ ->
                    if (resinAlive(token)) {
                        executeDomainEntrySteps(plan, entrySteps, index + 1, token)
                    }
                }
            }
            is DomainEntryStep.TapInteractKey -> {
                logAndRefresh("Mở chìa bí cảnh (T.Tác)")
                handler.postDelayed({
                    if (!resinAlive(token)) return@postDelayed
                    val svc = BotAccessibilityService.instance
                    if (svc == null) {
                        pauseForAccessibilityLoss()
                        return@postDelayed
                    }
                    val (ix, iy) = ButtonCoordsStore.get(this, BotButton.INTERACT)
                    svc.tapPercent(ix, iy, jitterPx = 4) { _, _ ->
                        if (!resinAlive(token)) return@tapPercent
                        handler.postDelayed({
                            executeDomainEntrySteps(plan, entrySteps, index + 1, token)
                        }, step.waitMonstersSpawnMs)
                    }
                }, step.settleBeforeTapMs)
            }
        }
    }

    /**
     * Chu trình tự nhận thưởng cuối trận & Khiêu chiến lại:
     * Đẩy Joystick tới Cây Cổ Thụ -> Bấm Tương tác -> Chờ popup 1200ms -> Chạm Nhựa Cô Đặc / Nguyên Chất
     * -> Chờ hoạt ảnh nhận thưởng -> Kiểm tra hết lượt Nhựa -> Bấm Khiêu chiến lại -> Tải lại sàn đấu.
     */
    private fun runDomainClaimThenNextRun(plan: ResinPlan, token: Int) {
        if (!resinAlive(token)) return
        val cfg = domainFarmConfig.sanitized()
        val steps = DomainClaimPlanner.buildSteps(cfg, continueNextRun = true)
        if (steps.isEmpty()) {
            scheduleResinLoop(plan, token, ResinDomainConfig.LOOP_COOLDOWN_MS)
            return
        }
        executeClaimSteps(plan, token, steps, index = 0)
    }

    private fun executeClaimSteps(
        plan: ResinPlan,
        token: Int,
        claimSteps: List<DomainClaimStep>,
        index: Int
    ) {
        if (!resinAlive(token)) return
        if (index >= claimSteps.size) {
            rotationsInCurrentClear = 0
            val retrySteps = DomainEntryPlanner.buildSteps(
                config = domainFarmConfig,
                isFirstEntryFromDoor = false,
                panelExpanded = expanded,
                isRetryAfterClaim = true
            )
            executeDomainEntrySteps(plan, retrySteps, index = 0, token = token)
            return
        }
        val svc = BotAccessibilityService.instance
        if (svc == null) {
            pauseForAccessibilityLoss()
            return
        }
        when (val s = claimSteps[index]) {
            is DomainClaimStep.WalkToTree -> {
                val (jx, jy) = ButtonCoordsStore.get(this, BotButton.JOYSTICK)
                val (_, endY) = ResinDomainConfig.computeJoystickDragTarget(jx, jy)
                var coordTag = ""
                svc.pushJoystickForwardPercent(
                    centerXPct = jx,
                    centerYPct = jy,
                    apexYPct = endY,
                    holdMs = s.holdMs,
                    swipeMs = JoystickGesturePlanner.DEFAULT_SWIPE_MS,
                    shouldContinue = { resinAlive(token) },
                    onPlanReady = { p ->
                        coordTag = p.formatCoordSummary()
                        logAndRefresh("Chạy tới Cây $coordTag (${s.holdMs}ms)")
                    }
                ) { outcome, elapsedMs ->
                    if (!resinAlive(token)) return@pushJoystickForwardPercent
                    logAndRefresh("Tới Cây ${outcome.toCallbackLogLabel()} $coordTag (${elapsedMs}ms)")
                    handler.postDelayed({ executeClaimSteps(plan, token, claimSteps, index + 1) }, s.settleAfterMs)
                }
            }
            is DomainClaimStep.TapInteractTree -> {
                val (ix, iy) = ButtonCoordsStore.get(this, BotButton.INTERACT)
                logAndRefresh("Mở Cây Cổ Thụ (chờ ${s.waitPopupMs}ms)")
                svc.tapPercent(ix, iy, jitterPx = 4) { _, _ ->
                    if (!resinAlive(token)) return@tapPercent
                    handler.postDelayed({ executeClaimSteps(plan, token, claimSteps, index + 1) }, s.waitPopupMs)
                }
            }
            is DomainClaimStep.TapResinChoice -> {
                val (rx, ry) = ButtonCoordsStore.getExtra(this, s.extraButton)
                logAndRefresh("Nhận thưởng: ${s.extraButton.detailLabel}")
                svc.tapPercent(rx, ry, jitterPx = 5) { _, _ ->
                    if (!resinAlive(token)) return@tapPercent
                    completedDomainClears++
                    session.domainClaimCountOverride = completedDomainClears
                    farmSessionStats.recordRunCompleted(domainFarmConfig.claimMode, nowMs())
                    refreshPanelInfo()
                    handler.postDelayed({
                        if (!resinAlive(token)) return@postDelayed
                        val stopReason = thermalBatteryGuard.consumeDeferredStopAfterRun()
                            ?: session.checkAutoStop(nowMs())
                        if (stopReason != null) {
                            stopBot(stopReason)
                            Toast.makeText(this, stopReason, Toast.LENGTH_LONG).show()
                        } else {
                            farmSessionStats.beginRun(nowMs())
                            executeClaimSteps(plan, token, claimSteps, index + 1)
                        }
                    }, s.waitRewardAnimMs)
                }
            }
            is DomainClaimStep.TapContinueChallenge -> {
                val (cx, cy) = ButtonCoordsStore.getExtra(this, DomainExtraButton.CONTINUE_CHALLENGE)
                logAndRefresh("Khiêu chiến lại (lượt #${completedDomainClears + 1})")
                svc.tapPercent(cx, cy, jitterPx = 5) { _, _ ->
                    if (!resinAlive(token)) return@tapPercent
                    handler.postDelayed({ executeClaimSteps(plan, token, claimSteps, index + 1) }, s.waitArenaReloadMs)
                }
            }
        }
    }

    private fun scheduleResinLoop(plan: ResinPlan, token: Int, delayMs: Long = 0L) {
        handler.postDelayed({
            if (isServiceDestroyed || !runningResinMode) return@postDelayed
            when (val decision = comboEngine.beginLoop(token, nowMs(), BotAccessibilityService.instance != null)) {
                is LoopStartDecision.Ignored -> return@postDelayed
                is LoopStartDecision.AutoStopped -> {
                    onComboEngineStopped(decision.reason, showToast = true)
                    return@postDelayed
                }
                is LoopStartDecision.PausedForAccessibility -> {
                    onEngineAutoPaused()
                    return@postDelayed
                }
                is LoopStartDecision.Proceed -> {
                    if (decision.isResumingMidLoop) {
                        logAndRefresh("Tiếp tục ${plan.displayName} (bước ${decision.stepIndex + 1}/${comboEngine.steps.size})")
                    } else {
                        logAndRefresh("Combo ${plan.displayName} • Lượt #${decision.loopNumber}")
                    }
                    runResinSteps(plan, token)
                }
            }
        }, delayMs)
    }

    private fun runResinSteps(plan: ResinPlan, token: Int) {
        if (isServiceDestroyed || !runningResinMode) return
        val decision = comboEngine.nextAction(token, nowMs(), BotAccessibilityService.instance != null)
        when (decision) {
            is StepDispatchDecision.Ignored -> return
            is StepDispatchDecision.PausedForAccessibility -> {
                onEngineAutoPaused()
                return
            }
            is StepDispatchDecision.LoopCompleted -> {
                val nextDelay = HumanizedInputEngine.jitterDurationMs(
                    baseMs = ResinDomainConfig.LOOP_COOLDOWN_MS,
                    minMs = 150L,
                    config = BotAccessibilityService.humanizedInputConfig
                )
                scheduleResinLoop(plan, token, nextDelay)
                return
            }
            is StepDispatchDecision.Execute -> {
                val service = BotAccessibilityService.instance
                if (service == null) {
                    comboEngine.onAccessibilityLost(nowMs())
                    onEngineAutoPaused()
                    return
                }
                val step = decision.action
                val minSafeDelay = comboEngine.minSafeStepDelayMs(decision.stepIndex)
                val completeStep: (GestureOutcome, Long, Long, Long) -> Unit = { outcome, expectedMs, elapsedMs, baseWait ->
                    if (!isServiceDestroyed && runningResinMode) {
                        val waitWithJitter = if (step.type == ResinActionType.WAIT) {
                            baseWait.coerceAtLeast(50L)
                        } else {
                            HumanizedInputEngine.jitterDurationMs(
                                baseMs = baseWait,
                                minMs = minSafeDelay,
                                config = BotAccessibilityService.humanizedInputConfig
                            )
                        }
                        val loopCooldown = HumanizedInputEngine.jitterDurationMs(
                            baseMs = ResinDomainConfig.LOOP_COOLDOWN_MS,
                            minMs = 150L,
                            config = BotAccessibilityService.humanizedInputConfig
                        )
                        when (val adv = comboEngine.onStepFinished(
                            token = token,
                            outcome = outcome,
                            expectedGestureMs = expectedMs,
                            actualElapsedMs = elapsedMs,
                            baseDelayMs = waitWithJitter,
                            nowMs = nowMs(),
                            loopCooldownMs = loopCooldown
                        )) {
                            is StepAdvanceDecision.Ignored -> Unit
                            is StepAdvanceDecision.AutoPaused -> onEngineAutoPaused()
                            is StepAdvanceDecision.AutoStopped -> onComboEngineStopped(adv.reason, showToast = true)
                            is StepAdvanceDecision.WaitThenNextStep -> {
                                refreshPanelInfo()
                                handler.postDelayed({ runResinSteps(plan, token) }, adv.delayMs)
                            }
                            is StepAdvanceDecision.WaitThenNextLoop -> {
                                rotationsInCurrentClear++
                                refreshPanelInfo()
                                val cfg = domainFarmConfig.sanitized()
                                if (cfg.claimMode != DomainClaimMode.MANUAL &&
                                    rotationsInCurrentClear >= cfg.combatRotationsPerRun
                                ) {
                                    rotationsInCurrentClear = 0
                                    handler.postDelayed({ runDomainClaimThenNextRun(plan, token) }, adv.delayMs)
                                } else {
                                    scheduleResinLoop(plan, token, adv.delayMs)
                                }
                            }
                        }
                    }
                }

                when (step.type) {
                    ResinActionType.WAIT -> {
                        logAndRefresh(comboEngine.formatStepExecutionLog(decision.stepIndex, step))
                        completeStep(GestureOutcome.COMPLETED, 0L, 0L, step.delayMs)
                    }
                    ResinActionType.DASH -> {
                        val (dx, dy) = ButtonCoordsStore.getDash(this)
                        logAndRefresh(comboEngine.formatStepExecutionLog(decision.stepIndex, step))
                        service.tapPercent(dx, dy) { outcome, elapsedMs ->
                            completeStep(outcome, EXPECTED_TAP_MS, elapsedMs, step.delayMs)
                        }
                    }
                    ResinActionType.HOLD -> {
                        val (xPct, yPct) = ButtonCoordsStore.get(this, step.button)
                        val safeHoldMs = step.holdMs.coerceAtLeast(200L)
                        logAndRefresh(comboEngine.formatStepExecutionLog(decision.stepIndex, step, "(${safeHoldMs}ms)"))
                        val onHoldDone: (GestureOutcome, Long) -> Unit = { outcome, elapsedMs ->
                            completeStep(outcome, safeHoldMs, elapsedMs, step.delayMs)
                        }
                        if (step.button == BotButton.ATTACK) {
                            service.holdAttackPercent(
                                xPct = xPct,
                                yPct = yPct,
                                holdMs = safeHoldMs,
                                shouldContinue = { resinAlive(token) },
                                onDone = onHoldDone
                            )
                        } else {
                            service.holdPercent(
                                xPct = xPct,
                                yPct = yPct,
                                holdMs = safeHoldMs,
                                shouldContinue = { resinAlive(token) },
                                onDone = onHoldDone
                            )
                        }
                    }
                    ResinActionType.CHECK_BURST_Q -> {
                        val (xPct, yPct) = ButtonCoordsStore.get(this, step.button)
                        if (domainFarmConfig.bypassBurstColorCheck) {
                            logAndRefresh(
                                comboEngine.formatStepExecutionLog(
                                    decision.stepIndex,
                                    step,
                                    "(theo nhịp ${step.burstWaitMs}ms)"
                                )
                            )
                            service.tapPercent(xPct, yPct) { outcome, elapsedMs ->
                                completeStep(outcome, EXPECTED_TAP_MS, elapsedMs, step.burstWaitMs)
                            }
                        } else {
                            val learned = if (step.slot in 1..4) learnedQSamples[step.slot - 1] else null
                            val burstStatus = ScreenCaptureService.instance?.inspectBurst(xPct, yPct, learned)
                            session.recordBurstCheck(burstStatus)
                            when {
                                burstStatus?.ready == true -> {
                                    val src = if (burstStatus.usedLearnedSample) "mẫu NV${step.slot}" else burstStatus.reason
                                    logAndRefresh(
                                        comboEngine.formatStepExecutionLog(
                                            decision.stepIndex,
                                            step,
                                            "Đầy ($src, S=${"%.2f".format(burstStatus.avgRingSat)})"
                                        )
                                    )
                                    service.tapPercent(xPct, yPct) { outcome, elapsedMs ->
                                        completeStep(outcome, EXPECTED_TAP_MS, elapsedMs, step.burstWaitMs)
                                    }
                                }
                                burstStatus == null -> {
                                    logAndRefresh(
                                        comboEngine.formatStepExecutionLog(
                                            decision.stepIndex,
                                            step,
                                            "Bấm thẳng (Soi Q tắt)"
                                        )
                                    )
                                    service.tapPercent(xPct, yPct) { outcome, elapsedMs ->
                                        completeStep(outcome, EXPECTED_TAP_MS, elapsedMs, step.burstWaitMs)
                                    }
                                }
                                else -> {
                                    val detail = "Chưa đầy (${burstStatus.reason}, S=${"%.2f".format(burstStatus.avgRingSat)} V=${"%.2f".format(burstStatus.avgRingVal)})"
                                    logAndRefresh(comboEngine.formatBurstSkipLog(step.slot, step.name, detail))
                                    val (fx, fy) = ButtonCoordsStore.get(this, step.fallbackButton)
                                    service.tapPercent(fx, fy) { outcome, elapsedMs ->
                                        completeStep(outcome, EXPECTED_TAP_MS, elapsedMs, step.fallbackWaitMs)
                                    }
                                }
                            }
                        }
                    }
                    ResinActionType.TAP -> {
                        val (xPct, yPct) = ButtonCoordsStore.get(this, step.button)
                        logAndRefresh(comboEngine.formatStepExecutionLog(decision.stepIndex, step))
                        service.tapPercent(xPct, yPct) { outcome, elapsedMs ->
                            completeStep(outcome, EXPECTED_TAP_MS, elapsedMs, step.delayMs)
                        }
                    }
                }
            }
        }
    }

    private fun pauseForSafetyGuard(reason: String) {
        visionJob?.cancel()
        visionJob = null
        handler.removeCallbacksAndMessages(null)
        nextRunAtMs = 0L
        val now = nowMs()
        if (runningResinMode) {
            if (comboEngine.pause(now)) {
                runToken = comboEngine.runToken
                session.appendLog(reason, elapsedOverrideMs = session.elapsedMs(now))
                updateCooldownUi(0)
                refreshPanelInfo()
            }
        } else if (session.isRunning) {
            runToken++
            session.pause(now)
            session.appendLog(reason, elapsedOverrideMs = session.elapsedMs(now))
            updateCooldownUi(0)
            refreshPanelInfo()
        }
    }

    private fun pauseForAccessibilityLoss() {
        visionJob?.cancel()
        visionJob = null
        handler.removeCallbacksAndMessages(null)
        nextRunAtMs = 0L
        if (runningResinMode) {
            if (comboEngine.onAccessibilityLost(nowMs())) {
                onEngineAutoPaused()
            }
        } else if (session.isRunning) {
            runToken++
            pausedMacroByAccLoss = true
            session.recordAccessibilityLoss()
            session.pause(nowMs())
            session.appendLog(
                "Mất Trợ năng — tạm dừng (bước ${pausedMacroStepIndex + 1})",
                elapsedOverrideMs = session.elapsedMs(nowMs())
            )
            updateCooldownUi(0)
            refreshPanelInfo()
        }
    }

    private fun onEngineAutoPaused() {
        handler.removeCallbacksAndMessages(null)
        runToken = comboEngine.runToken
        nextRunAtMs = 0L
        updateCooldownUi(0)
        refreshPanelInfo()
    }

    private fun onComboEngineStopped(reason: String, showToast: Boolean) {
        visionJob?.cancel()
        visionJob = null
        runningResinMode = false
        nextRunAtMs = 0L
        runToken = comboEngine.runToken
        handler.removeCallbacksAndMessages(null)
        farmSessionStats.recordStopReason(reason)
        updateCooldownUi(0)
        if (selectedSection == MacroSection.RESIN_FARM && ::rightContentContainer.isInitialized) {
            rightContentContainer.post {
                if (!isServiceDestroyed) rebuildRightContent(resources.displayMetrics.density)
            }
        }
        refreshPanelInfo()
        if (showToast) {
            Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
        }
    }

    // ==================== SERVICE LIFECYCLE ====================
    override fun onCreate() {
        super.onCreate()
        runCatching {
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenLockReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(screenLockReceiver, filter)
            }
            screenReceiverRegistered = true
        }
        runCatching {
            val batFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            val sticky = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(batteryReceiver, batFilter, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(batteryReceiver, batFilter)
            }
            batteryReceiverRegistered = true
            if (sticky != null) {
                batteryReceiver.onReceive(this, sticky)
            }
        }
        ScreenCaptureService.onProjectionStopped = { revokedBySystem ->
            layoutHandler.post {
                if (!isServiceDestroyed) {
                    handleMediaProjectionStopped(revokedBySystem)
                }
            }
        }
    }

    private fun handleMediaProjectionStopped(revokedBySystem: Boolean) {
        visionJob?.cancel()
        visionJob = null
        if (runningResinMode && domainFarmConfig.visionModeEnabled) {
            val msg = if (revokedBySystem) {
                "Hệ thống thu hồi quyền quay màn hình — Soi Q Tắt / Mắt Tắt, dừng an toàn"
            } else {
                "Đã tắt quyền quay màn hình — Soi Q Tắt / Mắt Tắt"
            }
            stopBot(msg)
        } else {
            val msg = if (revokedBySystem) {
                "Hệ thống thu hồi quyền quay màn hình — Soi Q Tắt / Mắt Tắt"
            } else {
                "Soi Q Tắt / Mắt Tắt"
            }
            logAndRefresh(msg)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra(EXTRA_MODE)?.let { name ->
            currentMode = runCatching { MacroMode.valueOf(name) }.getOrDefault(MacroMode.DIALOG_SKIP)
            selectedSection = currentMode.section
        }
        BotAccessibilityService.isBotActiveProvider = { session.isActive }
        BotAccessibilityService.isBotRunningProvider = { session.isRunning }
        BotAccessibilityService.onEmergencyAction = { action ->
            if (!session.isActive) {
                false
            } else {
                layoutHandler.post {
                    if (!isServiceDestroyed) {
                        when (action) {
                            EmergencyKeyAction.STOP -> {
                                stopBot("Dừng khẩn cấp (Vol-)")
                                Toast.makeText(this, "GenshinBot: Đã dừng khẩn cấp", Toast.LENGTH_SHORT).show()
                            }
                            EmergencyKeyAction.PAUSE -> {
                                pauseForSafetyGuard("Tạm dừng khẩn cấp (Vol-)")
                                Toast.makeText(this, "GenshinBot: Đã tạm dừng (Vol-)", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                true
            }
        }
        BotAccessibilityService.onEmergencyStop = {
            if (!session.isActive) {
                false
            } else {
                layoutHandler.post {
                    if (!isServiceDestroyed) {
                        stopBot("Dừng khẩn cấp (Vol-)")
                        Toast.makeText(this, "GenshinBot: Đã dừng khẩn cấp", Toast.LENGTH_SHORT).show()
                    }
                }
                true
            }
        }
        BotAccessibilityService.onServiceDisconnected = {
            layoutHandler.post {
                if (!isServiceDestroyed) {
                    if (session.isRunning) {
                        pauseForAccessibilityLoss()
                    } else {
                        refreshPanelInfo()
                    }
                }
            }
        }
        BotAccessibilityService.onServiceReconnected = {
            layoutHandler.post {
                if (!isServiceDestroyed) {
                    if (runningResinMode) {
                        comboEngine.onAccessibilityRestored()
                    } else if (session.isPaused && pausedMacroByAccLoss) {
                        pausedMacroByAccLoss = false
                        session.appendLog("Trợ năng đã bật lại — bấm Tiếp tục")
                    }
                    refreshPanelInfo()
                }
            }
        }
        BotAccessibilityService.onForegroundPackageChanged = { pkg ->
            layoutHandler.post {
                if (!isServiceDestroyed) {
                    val action = foregroundGameGuard.onForegroundPackageChanged(
                        packageName = pkg,
                        isBotRunning = session.isRunning,
                        strictGameOnly = runningResinMode
                    )
                    if (action is GameGuardAction.AutoPause) {
                        pauseForSafetyGuard(action.reason)
                    }
                }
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
        } else if (intent?.action == ACTION_RELOAD_CONFIG) {
            if (session.isActive) stopBot("Dừng để áp dụng cấu hình mới")
            applyReloadedConfigToUi()
            logAndRefresh("Đã áp dụng cấu hình JSON mới")
        }
        refreshPanelInfo()
        return START_STICKY
    }

    private fun applyReloadedConfigToUi() {
        ButtonCoordsStore.clearCache()
        BurstThresholdsStore.clearCache()
        loadSavedPrefs()
        if (::panelView.isInitialized) {
            panelView.alpha = uiAlphaPercent / 100f
        }
        if (::opacityLabelText.isInitialized) {
            opacityLabelText.text = "$uiAlphaPercent%"
        }
        panelOpacitySeekBar?.progress = (uiAlphaPercent - 25).coerceIn(0, 75)
        if (::panelParams.isInitialized &&
            savedMenuX != OverlayPrefsState.UNSET_MENU_COORD &&
            savedMenuY != OverlayPrefsState.UNSET_MENU_COORD
        ) {
            panelParams.x = savedMenuX
            panelParams.y = savedMenuY
        }
        relayoutForScreenChange()
        if (::rightContentContainer.isInitialized) {
            rebuildRightContent(resources.displayMetrics.density)
        }
        refreshPanelInfo()
    }

    private fun updateThermalGuardConfig(next: ThermalBatteryGuardConfig) {
        val clean = next.sanitized()
        thermalBatteryGuard.config = clean
        ThermalBatteryGuardStore.save(this, clean)
        thermalWatchdog.config = ThermalBatteryConfig(
            enabled = clean.enabled,
            maxTempCelsius = clean.maxTempCelsius,
            minBatteryPercent = clean.minBatteryPercent
        ).sanitized()
        saveSafetyAndResinPrefs()
    }

    private fun handleConfigBackupExport() {
        when (val res = ConfigBackupManager.exportToClipboard(this)) {
            is ConfigBackupOpResult.Exported -> {
                logAndRefresh(res.message)
                Toast.makeText(this, "Đã sao lưu cấu hình vào Clipboard", Toast.LENGTH_SHORT).show()
            }
            is ConfigBackupOpResult.Failed -> {
                logAndRefresh(res.errorMessage)
                Toast.makeText(this, res.errorMessage, Toast.LENGTH_SHORT).show()
            }
            is ConfigBackupOpResult.Restored -> Unit
        }
    }

    private fun handleConfigBackupRestore(density: Float) {
        when (val res = ConfigBackupManager.restoreFromClipboard(this)) {
            is ConfigBackupOpResult.Restored -> {
                if (session.isActive) stopBot("Dừng để khôi phục cấu hình")
                applyReloadedConfigToUi()
                rightContentContainer.post { rebuildRightContent(density) }
                logAndRefresh(res.message)
                Toast.makeText(this, res.message, Toast.LENGTH_SHORT).show()
            }
            is ConfigBackupOpResult.Failed -> {
                logAndRefresh(res.errorMessage)
                Toast.makeText(this, res.errorMessage, Toast.LENGTH_LONG).show()
            }
            is ConfigBackupOpResult.Exported -> Unit
        }
    }

    private fun loadSavedPrefs() {
        val prefs = getSharedPreferences(PREFS_OVERLAY, MODE_PRIVATE)
        val loaded = OverlayPrefsStore.load(prefs)
        uiAlphaPercent = loaded.panelAlpha
        resinFirstGuideDismissed = true
        session.autoStopConfig = loaded.autoStopConfig
        session.resinBudgetConfig = loaded.resinBudgetConfig
        humanizedInputEnabled = loaded.humanizedInputEnabled
        thermalBatteryGuard.config = ThermalBatteryGuardStore.load(this)
        thermalWatchdog.config = ThermalBatteryConfig(
            enabled = thermalBatteryGuard.config.enabled,
            maxTempCelsius = thermalBatteryGuard.config.maxTempCelsius,
            minBatteryPercent = thermalBatteryGuard.config.minBatteryPercent
        ).sanitized()
        customTeamRotationConfig = CustomTeamRotationStore.load(this)
        customRotations = CustomRotationStore.load(this)
        selectedCustomRotationId = loaded.selectedCustomRotationId
            ?.takeIf { id -> customRotations.any { it.id == id } }
        useCustomTeamPreset = selectedCustomRotationId == null && CustomTeamRotationStore.isSelected(this)
        selectedResinTeam = when {
            useCustomTeamPreset || selectedCustomRotationId != null -> null
            else -> loaded.selectedResinTeam ?: ResinTeam.MAVUIKA
        }
        emergencyKeyConfig = loaded.emergencyKeyConfig
        savedMenuX = loaded.menuX
        savedMenuY = loaded.menuY
        learnedQSamples = BurstSampleStore.load(this)
        smartSkipLootConfig = SmartSkipLootStore.load(this)
        multiTapConfig = MultiTapStore.load(this)
        val hasLearnedQ = learnedQSamples.any { it != null }
        val loadedDomain = DomainFarmStore.load(this)
            .withDefaultBypassWhenUnlearned(hasLearnedQ)
            .sanitized()
        val resolvedScale = if (prefs.contains(OverlayPrefsStore.KEY_MENU_SCALE)) {
            loaded.menuScale
        } else {
            loadedDomain.menuScale
        }
        menuScale = DomainFarmConfig.clampMenuScale(resolvedScale)
        domainFarmConfig = loadedDomain.copy(menuScale = menuScale).sanitized()
        syncAccessibilityRuntimeConfig()
    }

    private fun saveMenuPositionPrefs(x: Int, y: Int) {
        savedMenuX = x
        savedMenuY = y
        getSharedPreferences(PREFS_OVERLAY, MODE_PRIVATE)
            .edit()
            .putInt(OverlayPrefsStore.KEY_MENU_X, x)
            .putInt(OverlayPrefsStore.KEY_MENU_Y, y)
            .apply()
    }

    private fun saveMenuScalePrefs(scale: Float) {
        val clamped = DomainFarmConfig.clampMenuScale(scale)
        menuScale = clamped
        domainFarmConfig = domainFarmConfig.copy(menuScale = clamped).sanitized()
        getSharedPreferences(PREFS_OVERLAY, MODE_PRIVATE)
            .edit()
            .putFloat(OverlayPrefsStore.KEY_MENU_SCALE, clamped)
            .apply()
        DomainFarmStore.save(this, domainFarmConfig)
    }

    private fun syncAccessibilityRuntimeConfig() {
        BotAccessibilityService.humanizedInputConfig = HumanizedInputConfig(enabled = humanizedInputEnabled)
        BotAccessibilityService.emergencyKeyConfig = emergencyKeyConfig
    }

    private fun saveSafetyAndResinPrefs() {
        val cleanThermal = thermalWatchdog.config.sanitized()
        val cleanResin = session.resinBudgetConfig.sanitized()
        getSharedPreferences(PREFS_OVERLAY, MODE_PRIVATE)
            .edit()
            .putBoolean(OverlayPrefsStore.KEY_HUMANIZED_INPUT, humanizedInputEnabled)
            .putBoolean(OverlayPrefsStore.KEY_THERMAL_ENABLED, cleanThermal.enabled)
            .putFloat(OverlayPrefsStore.KEY_THERMAL_MAX_TEMP, cleanThermal.maxTempCelsius)
            .putInt(OverlayPrefsStore.KEY_THERMAL_MIN_BATTERY, cleanThermal.minBatteryPercent)
            .putBoolean(OverlayPrefsStore.KEY_RESIN_BUDGET_ENABLED, cleanResin.enabled)
            .putString(OverlayPrefsStore.KEY_RESIN_COST_MODE, cleanResin.costMode.name)
            .putInt(OverlayPrefsStore.KEY_RESIN_AVAILABLE, cleanResin.safeAvailableResin)
            .putBoolean(OverlayPrefsStore.KEY_VOL_DOWN_ENABLED, emergencyKeyConfig.enabled)
            .putString(OverlayPrefsStore.KEY_VOL_DOWN_ACTION, emergencyKeyConfig.action.name)
            .apply()
        syncAccessibilityRuntimeConfig()
    }

    private fun saveAutoStopPrefs() {
        getSharedPreferences(PREFS_OVERLAY, MODE_PRIVATE)
            .edit()
            .putInt(OverlayPrefsStore.KEY_AUTO_STOP_LOOPS, session.autoStopConfig.safeMaxLoops)
            .putInt(OverlayPrefsStore.KEY_AUTO_STOP_MINUTES, session.autoStopConfig.safeMaxMinutes)
            .apply()
    }

    private fun saveResinSelectionPrefs(team: ResinTeam?, customId: String?, customTeamPreset: Boolean = false) {
        selectedResinTeam = team
        selectedCustomRotationId = customId
        useCustomTeamPreset = customTeamPreset
        CustomTeamRotationStore.saveSelected(this, customTeamPreset)
        getSharedPreferences(PREFS_OVERLAY, MODE_PRIVATE)
            .edit()
            .putString(OverlayPrefsStore.KEY_RESIN_TEAM, team?.name ?: "")
            .putString(OverlayPrefsStore.KEY_CUSTOM_ROTATION_ID, customId ?: "")
            .apply()
    }

    // ==================== BITMAP & BACKGROUND LOADING ====================
    private fun computeInSampleSize(srcW: Int, srcH: Int, maxSide: Int): Int {
        var sample = 1
        val longEdge = maxOf(srcW, srcH)
        while (longEdge / (sample * 2) >= maxSide) {
            sample *= 2
        }
        return sample.coerceAtLeast(1)
    }

    private fun decodeDownsampledAsset(assetName: String, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        assets.open(assetName).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxSide)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return assets.open(assetName).use { BitmapFactory.decodeStream(it, null, opts) }
    }

    private fun decodeDownsampledFile(file: File, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxSide)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    private fun recycleDrawableIfBitmap(drawable: Drawable?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            (drawable as? AnimatedImageDrawable)?.stop()
        }
        val bmp = (drawable as? BitmapDrawable)?.bitmap ?: return
        if (!bmp.isRecycled) {
            runCatching { bmp.recycle() }
        }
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
            val bmp = runCatching { decodeDownsampledAsset(name, MAX_BUBBLE_BITMAP_PX) }.getOrNull()
            if (bmp != null) return bmp
        }
        return null
    }

    /** Chỉ tải ảnh nền tùy chỉnh do người dùng chọn; mặc định trả null để giữ nền Dark Matte #E615181E phẳng. */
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
                            if (w > MAX_PANEL_BG_PX || h > MAX_PANEL_BG_PX) {
                                val scale = MAX_PANEL_BG_PX.toFloat() / maxOf(w, h).toFloat()
                                decoder.setTargetSize(
                                    (w * scale).toInt().coerceAtLeast(1),
                                    (h * scale).toInt().coerceAtLeast(1)
                                )
                            }
                        }
                    )
                } else {
                    val bmp = decodeDownsampledFile(customFile, MAX_PANEL_BG_PX)
                    if (bmp != null) return BitmapDrawable(resources, bmp)
                }
            }
        }
        return null
    }

    private fun reloadPanelBackground() {
        stopPanelAnimation()
        val oldDrawable = panelBgDrawable
        val nextDrawable = loadPanelDrawable()
        panelBgDrawable = nextDrawable
        panelBgImageView?.let { iv ->
            iv.setImageDrawable(nextDrawable)
            iv.visibility = if (nextDrawable != null) View.VISIBLE else View.GONE
        }
        panelScrimView?.visibility = if (nextDrawable != null) View.VISIBLE else View.GONE
        if (oldDrawable !== nextDrawable) {
            recycleDrawableIfBitmap(oldDrawable)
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

    // ==================== LIVE Q CALIBRATION & TEST ====================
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
                    if (!isServiceDestroyed) onSample()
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
        domainFarmConfig = domainFarmConfig.withDefaultBypassWhenUnlearned(hasAnyLearnedQSample = false).sanitized()
        DomainFarmStore.save(this, domainFarmConfig)
        logAndRefresh("Đã xóa mẫu Q — tự bật Bỏ qua soi màu Q (bấm theo nhịp)")
        Toast.makeText(this, "Đã xóa mẫu Q & bật lại Bỏ qua soi màu Q", Toast.LENGTH_SHORT).show()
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
                logAndRefresh("Thử Q: Chưa có khung hình")
                Toast.makeText(this, "Chưa bật Soi Q hoặc chưa có khung hình", Toast.LENGTH_SHORT).show()
                return@sampleWithHiddenPanel
            }
            val statusLabel = if (res.ready) "ĐẦY" else "CHƯA"
            val logMsg = "Thử Q: $statusLabel (${res.reason}) S=${"%.2f".format(res.avgRingSat)} V=${"%.2f".format(res.avgRingVal)}"
            logAndRefresh(logMsg)
            Toast.makeText(this, logMsg, Toast.LENGTH_LONG).show()
        }
    }

    private fun runOverlayPreflightCheck() {
        val hasOverlay = Settings.canDrawOverlays(this)
        val pm = getSystemService(POWER_SERVICE) as? PowerManager
        val ignoreBattery = runCatching { pm?.isIgnoringBatteryOptimizations(packageName) == true }.getOrDefault(false)
        val report = PreflightChecker.evaluate(
            PreflightInput(
                hasOverlayPermission = hasOverlay,
                hasAccessibilityService = BotAccessibilityService.instance != null,
                hasScreenCapture = ScreenCaptureService.instance != null,
                isIgnoringBatteryOptimizations = ignoreBattery,
                buttonCoords = ButtonCoordsStore.getAll(this),
                requiresBurstDetection = (selectedSection == MacroSection.RESIN_FARM)
            )
        )
        logAndRefresh(report.summaryLine())
        Toast.makeText(this, report.formatDetail(), Toast.LENGTH_LONG).show()
    }

    private fun getRealScreenSize(): Pair<Int, Int> = ScreenMetrics.realSize(this)

    private fun getSafeOverlayInsets(): OverlaySafeInsets {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return runCatching {
                val wm = getSystemService(WINDOW_SERVICE) as WindowManager
                val ins = wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.systemBars()
                )
                OverlaySafeInsets(
                    left = ins.left,
                    top = ins.top,
                    right = ins.right,
                    bottom = ins.bottom
                )
            }.getOrDefault(OverlaySafeInsets())
        }
        return OverlaySafeInsets()
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun buildFullScreenCalibrationParams(): WindowManager.LayoutParams {
        val (rw, rh) = getRealScreenSize()
        return WindowManager.LayoutParams(
            rw,
            rh,
            overlayWindowType(),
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

    // ==================== 9-BUTTON + DASH MARKER PREVIEW & CALIBRATION ====================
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
        val overlayParams = buildFullScreenCalibrationParams()

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(if (editable) 90 else 55, 18, 18, 20))
        }

        val draftCoords = ButtonCoordsStore.getAll(this).toMutableMap()
        var draftDash = ButtonCoordsStore.getDash(this)
        val draftExtras = ButtonCoordsStore.getAllExtras(this).toMutableMap()
        val markerViews = mutableMapOf<BotButton, View>()
        val extraMarkerViews = mutableMapOf<DomainExtraButton, View>()
        var dashMarkerView: View? = null
        val markerSize = UiTheme.dp(40, density)

        fun describeButton(btn: BotButton): String = when (btn) {
            BotButton.JOYSTICK -> "Tâm Joystick"
            BotButton.BURST_Q -> "Nút Q (Nộ)"
            BotButton.SLOT_1 -> "Đổi 1 (trên)"
            BotButton.SLOT_2 -> "Đổi 2 (giữa)"
            BotButton.SLOT_3 -> "Đổi 3 (dưới)"
            else -> btn.shortLabel
        }

        val coordHintTv = TextView(this).apply {
            text = if (editable) {
                "Kéo chấm tròn vào đúng Tâm Joystick, 3 nút Đổi & nút Nhựa"
            } else {
                "Xem tọa độ Tâm Joystick, 3 nút Đổi & nút Nhựa"
            }
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(UiTheme.dp(4, density), 0, UiTheme.dp(8, density), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val safeInsets = getSafeOverlayInsets()
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(UiTheme.dp(10, density), UiTheme.dp(6, density), UiTheme.dp(10, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER_STRONG, 8f, density)
            layoutParams = FrameLayout.LayoutParams(
                OverlayGeometry.markerBarWidth(getRealScreenSize().first, density),
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = safeInsets.top + UiTheme.dp(10, density)
            }
        }
        val mainBarRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        topBar.addView(mainBarRow)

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
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textColor)
                gravity = Gravity.CENTER
                maxLines = 1
                minHeight = UiTheme.dp(32, density)
                setPadding(UiTheme.dp(8, density), UiTheme.dp(5, density), UiTheme.dp(8, density), UiTheme.dp(5, density))
                background = UiTheme.interactiveButtonBg(fillColor, pressedColor, borderColor, 6f, density)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = UiTheme.dp(5, density)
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
            extraMarkerViews.forEach { (eb, ev) ->
                val (px, py) = draftExtras[eb] ?: (eb.defaultX to eb.defaultY)
                val (sx, sy) = ButtonCoordsStore.toScreenPixel(px, py, rw, rh, 0, 0, eb.defaultX, eb.defaultY)
                ev.x = sx - rootLoc[0] - markerSize / 2f
                ev.y = sy - rootLoc[1] - markerSize / 2f
            }
            dashMarkerView?.let { dv ->
                val (sx, sy) = ButtonCoordsStore.toScreenPixel(
                    draftDash.first, draftDash.second, rw, rh, 0, 0,
                    ButtonCoordsStore.DASH_DEFAULT_X, ButtonCoordsStore.DASH_DEFAULT_Y
                )
                dv.x = sx - rootLoc[0] - markerSize / 2f
                dv.y = sy - rootLoc[1] - markerSize / 2f
            }
            markerViews.forEach { (btn, v) ->
                val (px, py) = draftCoords[btn] ?: (btn.defaultX to btn.defaultY)
                val (sx, sy) = ButtonCoordsStore.toScreenPixel(px, py, rw, rh, 0, 0, btn.defaultX, btn.defaultY)
                v.x = sx - rootLoc[0] - markerSize / 2f
                v.y = sy - rootLoc[1] - markerSize / 2f
            }
            val (jx, jy) = draftCoords[BotButton.JOYSTICK]
                ?: (BotButton.JOYSTICK.defaultX to BotButton.JOYSTICK.defaultY)
            val (tx, ty) = ResinDomainConfig.computeJoystickDragTarget(jx, jy)
            val (tsx, tsy) = ButtonCoordsStore.toScreenPixel(tx, ty, rw, rh, 0, 0, tx, ty)
            dragTargetView.x = tsx - rootLoc[0] - dragTargetView.width / 2f
            dragTargetView.y = tsy - rootLoc[1] - dragTargetView.height / 2f
            // Luôn nổi rõ chấm Q trên các nút khác để không bao giờ bị đè khuất
            markerViews[BotButton.BURST_Q]?.bringToFront()
            topBar.bringToFront()
        }

        fun applyStandard20x9ResetNow() {
            ButtonCoordsStore.resetToStandard20x9(this)
            draftCoords.clear()
            draftCoords.putAll(ButtonCoordsStore.standard20x9Coords())
            draftDash = ButtonCoordsStore.DASH_DEFAULT_X to ButtonCoordsStore.DASH_DEFAULT_Y
            draftExtras.clear()
            draftExtras.putAll(ButtonCoordsStore.standard20x9ExtraCoords())
            placeMarkers()
            coordHintTv.text = "Đã ghi đè tọa độ chuẩn 20:9 mới vào bộ nhớ!"
            logAndRefresh("Đã reset & lưu tọa độ chuẩn 20:9 mới")
            Toast.makeText(this, "Đã ghi đè tọa độ chuẩn 20:9 mới", Toast.LENGTH_SHORT).show()
        }

        mainBarRow.addView(coordHintTv)
        if (editable) {
            mainBarRow.addView(
                makeBarBtn("Lưu", UiTheme.ACCENT, UiTheme.ACCENT_PRESSED, Color.TRANSPARENT, UiTheme.ON_ACCENT) {
                    ButtonCoordsStore.saveAll(this, draftCoords)
                    ButtonCoordsStore.setDash(this, draftDash.first, draftDash.second)
                    ButtonCoordsStore.saveAllExtras(this, draftExtras)
                    logAndRefresh("Đã lưu tọa độ các nút")
                    Toast.makeText(this, "Đã lưu tọa độ các nút", Toast.LENGTH_SHORT).show()
                    closeMarkerOverlay(reopenPanel = true)
                }
            )
            mainBarRow.addView(
                makeBarBtn("Mặc định", UiTheme.BG_ELEVATED, UiTheme.BORDER, UiTheme.BORDER, UiTheme.TEXT_PRIMARY) {
                    BotButton.entries.forEach { btn ->
                        draftCoords[btn] = btn.defaultX to btn.defaultY
                    }
                    draftDash = ButtonCoordsStore.DASH_DEFAULT_X to ButtonCoordsStore.DASH_DEFAULT_Y
                    DomainExtraButton.entries.forEach { eb ->
                        draftExtras[eb] = eb.defaultX to eb.defaultY
                    }
                    placeMarkers()
                    coordHintTv.text = "Đã đặt lại mặc định • bấm Lưu để giữ"
                }
            )
            mainBarRow.addView(
                makeBarBtn("Hủy", UiTheme.DANGER_BG, UiTheme.DANGER_PRESSED, UiTheme.DANGER_BORDER, UiTheme.DANGER_TEXT) {
                    closeMarkerOverlay(reopenPanel = true)
                }
            )

            // 3 mẫu tỷ lệ nhanh + nút Reset tọa độ chuẩn 20:9 mới ghi đè trực tiếp SharedPreferences
            val presetRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, UiTheme.dp(5, density), 0, 0)
            }
            presetRow.addView(TextView(this).apply {
                text = "Tỷ lệ:"
                textSize = 11f
                setTextColor(UiTheme.TEXT_SECONDARY)
                setPadding(0, 0, UiTheme.dp(2, density), 0)
            })
            ScreenAspectPreset.entries.forEach { preset ->
                presetRow.addView(
                    makeBarBtn(
                        preset.label,
                        UiTheme.ACCENT_SUBTLE,
                        UiTheme.BORDER,
                        UiTheme.ACCENT,
                        UiTheme.ACCENT
                    ) {
                        val coords = ButtonCoordsStore.presetCoords(preset)
                        draftCoords.clear()
                        draftCoords.putAll(coords)
                        if (preset == ScreenAspectPreset.RATIO_20_9) {
                            draftExtras.clear()
                            draftExtras.putAll(ButtonCoordsStore.standard20x9ExtraCoords())
                        }
                        placeMarkers()
                        coordHintTv.text = "Đã áp mẫu ${preset.label} • bấm Lưu để giữ"
                    }
                )
            }
            presetRow.addView(
                makeBarBtn(
                    "Reset tọa độ chuẩn 20:9 mới",
                    UiTheme.ACCENT,
                    UiTheme.ACCENT_PRESSED,
                    Color.TRANSPARENT,
                    UiTheme.ON_ACCENT
                ) {
                    applyStandard20x9ResetNow()
                }
            )
            topBar.addView(presetRow)
        } else {
            mainBarRow.addView(
                makeBarBtn("Reset tọa độ chuẩn 20:9 mới", UiTheme.ACCENT_SUBTLE, UiTheme.BORDER, UiTheme.ACCENT, UiTheme.ACCENT) {
                    applyStandard20x9ResetNow()
                }
            )
            mainBarRow.addView(
                makeBarBtn("Chỉnh sửa", UiTheme.ACCENT, UiTheme.ACCENT_PRESSED, Color.TRANSPARENT, UiTheme.ON_ACCENT) {
                    openMarkerOverlay(editable = true)
                }
            )
            mainBarRow.addView(
                makeBarBtn("Đóng", UiTheme.BG_ELEVATED, UiTheme.BORDER, UiTheme.BORDER, UiTheme.TEXT_PRIMARY) {
                    closeMarkerOverlay(reopenPanel = true)
                }
            )
        }
        root.addView(topBar)

        // Thêm 3 chấm nút tự nhận thưởng Bí cảnh trước để 9 nút chiến đấu (đặc biệt là chấm Q) luôn nằm lớp trên
        DomainExtraButton.entries.forEach { eb ->
            val ebBase = Color.parseColor(eb.badgeColorHex)
            val ebFill = Color.argb(190, Color.red(ebBase), Color.green(ebBase), Color.blue(ebBase))
            val ebMarker = DraggableMarkerFrame(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(ebFill)
                    setStroke((1.6f * density).toInt().coerceAtLeast(1), Color.WHITE)
                }
                layoutParams = FrameLayout.LayoutParams(markerSize, markerSize)
            }
            ebMarker.addView(TextView(this).apply {
                text = eb.shortLabel
                textSize = 8.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                maxLines = 1
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            })
            ebMarker.addView(View(this).apply {
                val dotPx = (3.5f * density).toInt().coerceAtLeast(3)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.WHITE)
                }
                layoutParams = FrameLayout.LayoutParams(dotPx, dotPx, Gravity.CENTER)
            })
            if (editable) {
                var grabOffsetCenterX = 0f
                var grabOffsetCenterY = 0f
                val rootLoc = IntArray(2)
                ebMarker.setOnTouchListener { v, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            root.getLocationOnScreen(rootLoc)
                            val curCenterRawX = v.x + rootLoc[0] + markerSize / 2f
                            val curCenterRawY = v.y + rootLoc[1] + markerSize / 2f
                            grabOffsetCenterX = event.rawX - curCenterRawX
                            grabOffsetCenterY = event.rawY - curCenterRawY
                            v.bringToFront()
                            markerViews[BotButton.BURST_Q]?.bringToFront()
                            topBar.bringToFront()
                            val cur = draftExtras[eb] ?: (eb.defaultX to eb.defaultY)
                            coordHintTv.text = "${eb.detailLabel}: (${"%.3f".format(cur.first)}, ${"%.3f".format(cur.second)})"
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            root.getLocationOnScreen(rootLoc)
                            val (rw, rh) = getRealScreenSize()
                            val centerRawX = (event.rawX - grabOffsetCenterX)
                                .coerceIn(1f, (rw - 1).coerceAtLeast(1).toFloat())
                            val centerRawY = (event.rawY - grabOffsetCenterY)
                                .coerceIn(1f, (rh - 1).coerceAtLeast(1).toFloat())
                            v.x = centerRawX - rootLoc[0] - markerSize / 2f
                            v.y = centerRawY - rootLoc[1] - markerSize / 2f
                            val norm = ButtonCoordsStore.fromScreenPixel(
                                centerRawX, centerRawY, rw, rh, eb.defaultX, eb.defaultY
                            )
                            draftExtras[eb] = norm
                            coordHintTv.text = "${eb.detailLabel}: (${"%.3f".format(norm.first)}, ${"%.3f".format(norm.second)})"
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            v.performClick()
                            true
                        }
                        else -> false
                    }
                }
            } else {
                ebMarker.setOnClickListener {
                    val cur = draftExtras[eb] ?: (eb.defaultX to eb.defaultY)
                    coordHintTv.text = "${eb.detailLabel}: (${"%.3f".format(cur.first)}, ${"%.3f".format(cur.second)})"
                }
            }
            extraMarkerViews[eb] = ebMarker
            root.addView(ebMarker)
        }

        // Chấm phụ nút Lướt (cho Combo tùy biến)
        val dashBase = Color.parseColor("#0EA5E9")
        val dashFill = Color.argb(185, Color.red(dashBase), Color.green(dashBase), Color.blue(dashBase))
        val dashMarker = DraggableMarkerFrame(this).apply {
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
            var grabOffsetCenterX = 0f
            var grabOffsetCenterY = 0f
            val rootLoc = IntArray(2)
            dashMarker.setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        root.getLocationOnScreen(rootLoc)
                        val curCenterRawX = v.x + rootLoc[0] + markerSize / 2f
                        val curCenterRawY = v.y + rootLoc[1] + markerSize / 2f
                        grabOffsetCenterX = event.rawX - curCenterRawX
                        grabOffsetCenterY = event.rawY - curCenterRawY
                        v.bringToFront()
                        topBar.bringToFront()
                        coordHintTv.text = "Lướt: (${"%.3f".format(draftDash.first)}, ${"%.3f".format(draftDash.second)})"
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        root.getLocationOnScreen(rootLoc)
                        val (rw, rh) = getRealScreenSize()
                        val centerRawX = (event.rawX - grabOffsetCenterX)
                            .coerceIn(1f, (rw - 1).coerceAtLeast(1).toFloat())
                        val centerRawY = (event.rawY - grabOffsetCenterY)
                            .coerceIn(1f, (rh - 1).coerceAtLeast(1).toFloat())
                        v.x = centerRawX - rootLoc[0] - markerSize / 2f
                        v.y = centerRawY - rootLoc[1] - markerSize / 2f
                        draftDash = ButtonCoordsStore.fromScreenPixel(
                            centerRawX, centerRawY, rw, rh,
                            ButtonCoordsStore.DASH_DEFAULT_X, ButtonCoordsStore.DASH_DEFAULT_Y
                        )
                        coordHintTv.text = "Lướt: (${"%.3f".format(draftDash.first)}, ${"%.3f".format(draftDash.second)})"
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        v.performClick()
                        true
                    }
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

        BotButton.entries.forEach { btn ->
            val isBurstQ = btn == BotButton.BURST_Q
            val baseColor = Color.parseColor(btn.badgeColorHex)
            val fillColor = Color.argb(if (isBurstQ) 235 else 195, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
            val strokeWidthPx = ((if (isBurstQ) 2.3f else 1.6f) * density).toInt().coerceAtLeast(1)

            val marker = DraggableMarkerFrame(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(fillColor)
                    setStroke(strokeWidthPx, Color.WHITE)
                }
                layoutParams = FrameLayout.LayoutParams(markerSize, markerSize)
            }

            marker.addView(TextView(this).apply {
                text = btn.shortLabel
                textSize = if (isBurstQ) 12f else 10f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            })

            marker.addView(View(this).apply {
                val dotPx = (3.5f * density).toInt().coerceAtLeast(3)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.WHITE)
                }
                layoutParams = FrameLayout.LayoutParams(dotPx, dotPx, Gravity.CENTER)
            })

            if (editable) {
                var grabOffsetCenterX = 0f
                var grabOffsetCenterY = 0f
                val rootLoc = IntArray(2)
                marker.setOnTouchListener { v, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            root.getLocationOnScreen(rootLoc)
                            val curCenterRawX = v.x + rootLoc[0] + markerSize / 2f
                            val curCenterRawY = v.y + rootLoc[1] + markerSize / 2f
                            grabOffsetCenterX = event.rawX - curCenterRawX
                            grabOffsetCenterY = event.rawY - curCenterRawY
                            v.bringToFront()
                            topBar.bringToFront()
                            val cur = draftCoords[btn] ?: (btn.defaultX to btn.defaultY)
                            coordHintTv.text = "${describeButton(btn)}: (${"%.3f".format(cur.first)}, ${"%.3f".format(cur.second)})"
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            root.getLocationOnScreen(rootLoc)
                            val (rw, rh) = getRealScreenSize()
                            val centerRawX = (event.rawX - grabOffsetCenterX)
                                .coerceIn(1f, (rw - 1).coerceAtLeast(1).toFloat())
                            val centerRawY = (event.rawY - grabOffsetCenterY)
                                .coerceIn(1f, (rh - 1).coerceAtLeast(1).toFloat())
                            v.x = centerRawX - rootLoc[0] - markerSize / 2f
                            v.y = centerRawY - rootLoc[1] - markerSize / 2f
                            val (px, py) = ButtonCoordsStore.fromScreenPixel(
                                centerRawX, centerRawY, rw, rh, btn.defaultX, btn.defaultY
                            )
                            draftCoords[btn] = px to py
                            if (btn == BotButton.JOYSTICK) {
                                val (tx, ty) = ResinDomainConfig.computeJoystickDragTarget(px, py)
                                val (tsx, tsy) = ButtonCoordsStore.toScreenPixel(tx, ty, rw, rh, 0, 0, tx, ty)
                                dragTargetView.x = tsx - rootLoc[0] - dragTargetView.width / 2f
                                dragTargetView.y = tsy - rootLoc[1] - dragTargetView.height / 2f
                            }
                            coordHintTv.text = "${describeButton(btn)}: (${"%.3f".format(px)}, ${"%.3f".format(py)})"
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            v.performClick()
                            true
                        }
                        else -> false
                    }
                }
            } else {
                marker.setOnClickListener {
                    val cur = draftCoords[btn] ?: (btn.defaultX to btn.defaultY)
                    coordHintTv.text = "${describeButton(btn)}: (${"%.3f".format(cur.first)}, ${"%.3f".format(cur.second)})"
                }
            }

            markerViews[btn] = marker
            root.addView(marker)
        }

        root.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) {
                val (rw, rh) = getRealScreenSize()
                if (overlayParams.width != rw || overlayParams.height != rh) {
                    overlayParams.width = rw
                    overlayParams.height = rh
                    runCatching { windowManager.updateViewLayout(root, overlayParams) }
                }
                topBar.layoutParams = (topBar.layoutParams as FrameLayout.LayoutParams).apply {
                    width = OverlayGeometry.markerBarWidth(rw, density)
                }
                root.post {
                    placeMarkers()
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

    /** Màn hình kéo thả 1–3 điểm cho chế độ Lặp chạm nhanh (Đ1..Đ3). */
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
        val overlayParams = buildFullScreenCalibrationParams()

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(85, 18, 18, 20))
        }

        val activeCount = multiTapConfig.safePointCount
        val draftPoints = multiTapConfig.normalizedPoints().toMutableList()
        val pointViews = ArrayList<View>(activeCount)
        val markerSize = UiTheme.dp(40, density)

        val hintTv = TextView(this).apply {
            text = "Kéo Đ1..Đ$activeCount vào vị trí cần chạm"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            setPadding(UiTheme.dp(4, density), 0, UiTheme.dp(8, density), 0)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val safeInsets = getSafeOverlayInsets()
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
                topMargin = safeInsets.top + UiTheme.dp(10, density)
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
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textColor)
                gravity = Gravity.CENTER
                minHeight = UiTheme.dp(32, density)
                setPadding(UiTheme.dp(8, density), UiTheme.dp(5, density), UiTheme.dp(8, density), UiTheme.dp(5, density))
                background = UiTheme.interactiveButtonBg(fill, pressed, border, 6f, density)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = UiTheme.dp(5, density) }
                setOnClickListener { onClick() }
            }
        }

        fun placePoints() {
            val (rw, rh) = getRealScreenSize()
            val rootLoc = IntArray(2)
            root.getLocationOnScreen(rootLoc)
            for (i in 0 until activeCount) {
                val (px, py) = draftPoints[i]
                val fallback = MultiTapConfig.DEFAULT_POINTS[i]
                val (sx, sy) = ButtonCoordsStore.toScreenPixel(px, py, rw, rh, 0, 0, fallback.first, fallback.second)
                pointViews[i].x = sx - rootLoc[0] - markerSize / 2f
                pointViews[i].y = sy - rootLoc[1] - markerSize / 2f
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
                hintTv.text = "Đã đặt lại mặc định • bấm Lưu để giữ"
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
            val marker = DraggableMarkerFrame(this).apply {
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
            var grabOffsetCenterX = 0f
            var grabOffsetCenterY = 0f
            val rootLoc = IntArray(2)
            val fallback = MultiTapConfig.DEFAULT_POINTS[idx]
            marker.setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        root.getLocationOnScreen(rootLoc)
                        val curCenterRawX = v.x + rootLoc[0] + markerSize / 2f
                        val curCenterRawY = v.y + rootLoc[1] + markerSize / 2f
                        grabOffsetCenterX = event.rawX - curCenterRawX
                        grabOffsetCenterY = event.rawY - curCenterRawY
                        v.bringToFront()
                        topBar.bringToFront()
                        val cur = draftPoints[idx]
                        hintTv.text = "Đ${idx + 1}: (${"%.3f".format(cur.first)}, ${"%.3f".format(cur.second)})"
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        root.getLocationOnScreen(rootLoc)
                        val (rw, rh) = getRealScreenSize()
                        val cx = (event.rawX - grabOffsetCenterX)
                            .coerceIn(1f, (rw - 1).coerceAtLeast(1).toFloat())
                        val cy = (event.rawY - grabOffsetCenterY)
                            .coerceIn(1f, (rh - 1).coerceAtLeast(1).toFloat())
                        v.x = cx - rootLoc[0] - markerSize / 2f
                        v.y = cy - rootLoc[1] - markerSize / 2f
                        val norm = ButtonCoordsStore.fromScreenPixel(cx, cy, rw, rh, fallback.first, fallback.second)
                        draftPoints[idx] = norm
                        hintTv.text = "Đ${idx + 1}: (${"%.3f".format(norm.first)}, ${"%.3f".format(norm.second)})"
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        v.performClick()
                        true
                    }
                    else -> false
                }
            }
            pointViews.add(marker)
            root.addView(marker)
        }

        root.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) {
                val (rw, rh) = getRealScreenSize()
                if (overlayParams.width != rw || overlayParams.height != rh) {
                    overlayParams.width = rw
                    overlayParams.height = rh
                    runCatching { windowManager.updateViewLayout(root, overlayParams) }
                }
                topBar.layoutParams = (topBar.layoutParams as FrameLayout.LayoutParams).apply {
                    width = OverlayGeometry.markerBarWidth(rw, density)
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
    private fun effectiveScaledDensity(baseDensity: Float = resources.displayMetrics.density): Float =
        baseDensity

    private fun computeTwoLayerSpec(density: Float): TwoLayerPanelLayout {
        val (screenW, screenH) = getRealScreenSize()
        return OverlayRuntimePolicy.computeTwoLayerPanelLayout(
            screenW,
            screenH,
            density,
            menuScale,
            getSafeOverlayInsets()
        )
    }

    private fun computePanelDimensions(density: Float): Pair<Int, Int> {
        val spec = computeTwoLayerSpec(density)
        return spec.outerWidthPx to spec.outerHeightPx
    }

    private fun applyPanelSizing(density: Float) {
        val spec = computeTwoLayerSpec(density)
        panelInnerContainer?.let { inner ->
            inner.pivotX = 0f
            inner.pivotY = 0f
            inner.scaleX = spec.scale
            inner.scaleY = spec.scale
            val lp = inner.layoutParams
            if (lp == null || lp.width != spec.innerWidthPx || lp.height != spec.innerHeightPx) {
                inner.layoutParams = FrameLayout.LayoutParams(spec.innerWidthPx, spec.innerHeightPx)
            }
        }
        sidebarView?.let { sb ->
            sb.layoutParams = sb.layoutParams.apply {
                width = OverlayGeometry.sidebarWidth(spec.innerWidthPx, density)
            }
        }
        val compact = OverlayGeometry.isCompactHeight(spec.innerHeightPx, density)
        if (::panelStatsText.isInitialized) {
            panelStatsText.maxLines = if (compact) 1 else 2
        }
        if (::panelMiniLogText.isInitialized) {
            panelMiniLogText.minLines = if (compact) 1 else 2
            panelMiniLogText.maxLines = OverlayGeometry.miniLogMaxLines(spec.innerHeightPx, density)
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
        val overlayFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        bubbleParams = WindowManager.LayoutParams(
            bubbleSize,
            bubbleSize,
            overlayWindowType(),
            overlayFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = UiTheme.dp(20, density)
            y = UiTheme.dp(120, density)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        bubbleContainer = buildBubbleView(density, bubbleSize)
        attachDragAndClick(bubbleContainer, bubbleParams) { expandPanel() }

        val (panelW, panelH) = computePanelDimensions(density)
        val (screenW, screenH) = getRealScreenSize()
        val safeInsets = getSafeOverlayInsets()
        val defaultX = UiTheme.dp(24, density) + safeInsets.left
        val defaultY = UiTheme.dp(24, density) + safeInsets.top
        val rawX = if (savedMenuX != OverlayPrefsState.UNSET_MENU_COORD) savedMenuX else defaultX
        val rawY = if (savedMenuY != OverlayPrefsState.UNSET_MENU_COORD) savedMenuY else defaultY
        val (clampedX, clampedY) = OverlayRuntimePolicy.clampInSafeBounds(
            rawX, rawY, panelW, panelH, screenW, screenH, safeInsets
        )
        panelParams = WindowManager.LayoutParams(
            panelW,
            panelH,
            overlayWindowType(),
            overlayFlags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = clampedX
            y = clampedY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        panelView = buildPanelView(density)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            panelView.setOnApplyWindowInsetsListener { v, insets ->
                scheduleRelayoutForScreenChange()
                v.onApplyWindowInsets(insets)
            }
            bubbleContainer.setOnApplyWindowInsetsListener { v, insets ->
                scheduleRelayoutForScreenChange()
                v.onApplyWindowInsets(insets)
            }
        }
        applyPanelSizing(density)
        clampAndAddBubble()
    }

    private fun clampAndAddBubble() {
        val (screenW, screenH) = getRealScreenSize()
        val safeInsets = getSafeOverlayInsets()
        bubbleParams.gravity = Gravity.TOP or Gravity.START
        val (cx, cy) = OverlayRuntimePolicy.clampInSafeBounds(
            bubbleParams.x,
            bubbleParams.y,
            bubbleParams.width,
            bubbleParams.height,
            screenW,
            screenH,
            safeInsets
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

    /**
     * Bảng menu nổi 2 lớp hỗ trợ thu phóng 2 ngón (`0.55f..1.30f`) & kéo thả tự do 2D (`0..maxX, 0..maxY`).
     * Ghi đè trực tiếp `dispatchTouchEvent` để các nút/Switch/ScrollView bên trong không thể nuốt cử chỉ 2 ngón
     * hoặc khóa kéo thả trên thanh tiêu đề / cột tab / vùng trống không phải SeekBar.
     */
    private inner class PinchDragOverlayLayout(context: Context) : FrameLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var downRawX = 0f
        private var downRawY = 0f
        private var startParamX = 0
        private var startParamY = 0
        private var isDragging = false
        private var isPinching = false
        private var multiTouchLocked = false
        private var downOnSeekBar = false
        private var downOnContentScroll = false
        private var pinchStartSpanPx = 0f
        private var pinchStartScale = DomainFarmConfig.DEFAULT_MENU_SCALE

        private fun isRawPointInsideScaledView(
            view: View?,
            rawX: Float,
            rawY: Float,
            extraPadXPx: Float = 0f,
            extraPadYPx: Float = 0f
        ): Boolean {
            if (view == null || !view.isShown || view.width <= 0 || view.height <= 0) return false
            val loc = IntArray(2)
            view.getLocationOnScreen(loc)
            return OverlayRuntimePolicy.isPointInScaledHitBox(
                rawX = rawX,
                rawY = rawY,
                viewLeftPx = loc[0],
                viewTopPx = loc[1],
                viewWidthPx = view.width,
                viewHeightPx = view.height,
                menuScale = menuScale,
                extraPadXPx = extraPadXPx,
                extraPadYPx = extraPadYPx
            )
        }

        private fun cancelChildTouches(sourceEvent: MotionEvent) {
            val cancelEv = MotionEvent.obtain(sourceEvent)
            cancelEv.action = MotionEvent.ACTION_CANCEL
            super.dispatchTouchEvent(cancelEv)
            cancelEv.recycle()
        }

        private fun currentTwoFingerSpan(ev: MotionEvent): Float {
            if (ev.pointerCount < 2) return 0f
            return OverlayRuntimePolicy.computePinchDistance(
                ev.getX(0),
                ev.getY(0),
                ev.getX(1),
                ev.getY(1)
            )
        }

        private fun applyLiveScale(nextScale: Float) {
            val clampedScale = OverlayRuntimePolicy.clampMenuScale(nextScale)
            if (abs(clampedScale - menuScale) < 0.002f) return
            animate().cancel()
            scaleX = 1f
            scaleY = 1f
            menuScale = clampedScale
            val baseDensity = resources.displayMetrics.density
            val oldW = panelParams.width
            val oldH = panelParams.height
            val spec = computeTwoLayerSpec(baseDensity)
            val (screenW, screenH) = getRealScreenSize()
            val centeredX = panelParams.x + (oldW - spec.outerWidthPx) / 2
            val centeredY = panelParams.y + (oldH - spec.outerHeightPx) / 2
            val (cx, cy) = OverlayRuntimePolicy.clampInSafeBounds(
                centeredX,
                centeredY,
                spec.outerWidthPx,
                spec.outerHeightPx,
                screenW,
                screenH,
                getSafeOverlayInsets()
            )
            panelParams.gravity = Gravity.TOP or Gravity.START
            panelParams.width = spec.outerWidthPx
            panelParams.height = spec.outerHeightPx
            panelParams.x = cx
            panelParams.y = cy
            applyPanelSizing(baseDensity)
            if (isAttachedToWindow) {
                runCatching { windowManager.updateViewLayout(this@PinchDragOverlayLayout, panelParams) }
            }
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.pointerCount >= 2) {
                if (!isPinching) {
                    isPinching = true
                    multiTouchLocked = true
                    isDragging = false
                    cancelChildTouches(ev)
                    pinchStartSpanPx = currentTwoFingerSpan(ev)
                    pinchStartScale = menuScale
                } else if (ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN ||
                    ev.actionMasked == MotionEvent.ACTION_POINTER_UP
                ) {
                    pinchStartSpanPx = currentTwoFingerSpan(ev)
                    pinchStartScale = menuScale
                } else if (ev.actionMasked == MotionEvent.ACTION_MOVE) {
                    val span = currentTwoFingerSpan(ev)
                    if (pinchStartSpanPx >= OverlayRuntimePolicy.MIN_PINCH_SPAN_PX && span > 0f) {
                        val targetScale = OverlayRuntimePolicy.computePinchScale(
                            startScale = pinchStartScale,
                            startSpanPx = pinchStartSpanPx,
                            currentSpanPx = span
                        )
                        applyLiveScale(targetScale)
                    }
                }
                return true
            }

            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    animate().cancel()
                    scaleX = 1f
                    scaleY = 1f
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startParamX = panelParams.x
                    startParamY = panelParams.y
                    isDragging = false
                    isPinching = false
                    multiTouchLocked = false
                    val seekPadY = 12f * resources.displayMetrics.density
                    val seekPadX = 6f * resources.displayMetrics.density
                    downOnSeekBar = isRawPointInsideScaledView(
                        panelOpacitySeekBar,
                        ev.rawX,
                        ev.rawY,
                        extraPadXPx = seekPadX,
                        extraPadYPx = seekPadY
                    )
                    downOnContentScroll = isRawPointInsideScaledView(panelContentScrollView, ev.rawX, ev.rawY)
                    return super.dispatchTouchEvent(ev)
                }

                MotionEvent.ACTION_POINTER_UP -> {
                    isPinching = false
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (!OverlayRuntimePolicy.canDragSingleFinger(ev.pointerCount, isPinching, multiTouchLocked)) {
                        return true
                    }
                    if (downOnSeekBar) {
                        return super.dispatchTouchEvent(ev)
                    }
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!isDragging) {
                        val dist = hypot(dx, dy)
                        val canScrollContentVertically =
                            panelContentScrollView?.canScrollVertically(-1) == true ||
                                panelContentScrollView?.canScrollVertically(1) == true
                        val shouldStartDrag = when {
                            !downOnContentScroll -> dist > touchSlop
                            !canScrollContentVertically -> dist > touchSlop
                            else -> abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.25f
                        }
                        if (shouldStartDrag) {
                            isDragging = true
                            cancelChildTouches(ev)
                        }
                    }
                    if (isDragging) {
                        val (screenW, screenH) = getRealScreenSize()
                        val (cx, cy) = OverlayRuntimePolicy.clampInSafeBounds(
                            startParamX + dx.roundToInt(),
                            startParamY + dy.roundToInt(),
                            panelParams.width,
                            panelParams.height,
                            screenW,
                            screenH,
                            getSafeOverlayInsets()
                        )
                        panelParams.gravity = Gravity.TOP or Gravity.START
                        panelParams.x = cx
                        panelParams.y = cy
                        if (isAttachedToWindow) {
                            runCatching { windowManager.updateViewLayout(this, panelParams) }
                        }
                        return true
                    }
                    return super.dispatchTouchEvent(ev)
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isPinching || multiTouchLocked) {
                        saveMenuScalePrefs(menuScale)
                        saveMenuPositionPrefs(panelParams.x, panelParams.y)
                        isPinching = false
                        multiTouchLocked = false
                        isDragging = false
                        downOnSeekBar = false
                        downOnContentScroll = false
                        return true
                    }
                    if (isDragging) {
                        saveMenuPositionPrefs(panelParams.x, panelParams.y)
                        isDragging = false
                        downOnSeekBar = false
                        downOnContentScroll = false
                        return true
                    }
                    downOnSeekBar = false
                    downOnContentScroll = false
                    return super.dispatchTouchEvent(ev)
                }
            }
            return super.dispatchTouchEvent(ev)
        }
    }

    private fun buildPanelView(density: Float): View {
        val cornerPx = 12f * density
        val spec = computeTwoLayerSpec(density)
        val rootFrame = PinchDragOverlayLayout(this).apply {
            scaleX = 1f
            scaleY = 1f
            alpha = uiAlphaPercent / 100f
            background = UiTheme.rounded(UiTheme.BG_PANEL_MATTE, UiTheme.BORDER, 12f, density, strokeDp = 1f)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, cornerPx)
                }
            }
            clipToOutline = true
        }

        val innerRoot = FrameLayout(this).apply {
            panelInnerContainer = this
            pivotX = 0f
            pivotY = 0f
            scaleX = spec.scale
            scaleY = spec.scale
            layoutParams = FrameLayout.LayoutParams(spec.innerWidthPx, spec.innerHeightPx)
        }
        rootFrame.addView(innerRoot)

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
        innerRoot.addView(bgImage)

        val scrimView = View(this).apply {
            setBackgroundColor(UiTheme.SCRIM_PANEL)
            visibility = if (panelBgDrawable != null) View.VISIBLE else View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        panelScrimView = scrimView
        innerRoot.addView(scrimView)

        val mainRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        // ==================== SIDEBAR TỐI GIẢN ====================
        val sidebar = LinearLayout(this).apply {
            sidebarView = this
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(7, density), UiTheme.dp(8, density), UiTheme.dp(7, density), UiTheme.dp(8, density))
            setBackgroundColor(UiTheme.SCRIM_SIDEBAR)
            layoutParams = LinearLayout.LayoutParams(
                OverlayGeometry.sidebarWidth(spec.innerWidthPx, effectiveScaledDensity(density)),
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }

        val btnMinimize = TextView(this).apply {
            text = "Thu gọn"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.ON_ACCENT)
            gravity = Gravity.CENTER
            maxLines = 1
            minHeight = UiTheme.dp(32, density)
            background = UiTheme.interactiveButtonBg(
                UiTheme.ACCENT,
                UiTheme.ACCENT_PRESSED,
                Color.TRANSPARENT,
                6f,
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
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                minHeight = UiTheme.dp(34, density)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(UiTheme.dp(8, density), UiTheme.dp(6, density), UiTheme.dp(6, density), UiTheme.dp(6, density))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = UiTheme.dp(4, density)
                }
                setOnClickListener {
                    selectedSection = section
                    rebuildRightContent(effectiveScaledDensity(density))
                    refreshTabStyles(density)
                }
            }
            tabViews[section] = tv
            tabList.addView(tv)
        }
        tabScroll.addView(tabList)
        sidebar.addView(tabScroll)

        val btnExit = TextView(this).apply {
            text = "Đóng"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            maxLines = 1
            minHeight = UiTheme.dp(30, density)
            background = UiTheme.interactiveButtonBg(
                UiTheme.BG_SURFACE,
                UiTheme.BG_ELEVATED,
                UiTheme.BORDER,
                6f,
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

        mainRow.addView(View(this).apply {
            setBackgroundColor(UiTheme.BORDER)
            layoutParams = LinearLayout.LayoutParams(
                UiTheme.dp(1, density).coerceAtLeast(1),
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        })

        // ==================== CỘT NỘI DUNG PHẲNG ====================
        val rightCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(10, density), UiTheme.dp(7, density), UiTheme.dp(10, density), UiTheme.dp(7, density))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }

        val headerBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiTheme.dp(1, density), 0, UiTheme.dp(4, density))
        }
        val titleTv = TextView(this).apply {
            text = "GenshinBot v${BuildConfig.VERSION_NAME}"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
        }
        panelServiceBadge = TextView(this).apply {
            textSize = 10f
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
        rightCol.addView(headerBar)

        panelStatsText = TextView(this).apply {
            textSize = 10f
            setTextColor(UiTheme.TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, UiTheme.dp(4, density))
        }
        rightCol.addView(panelStatsText)

        val quickBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiTheme.dp(5, density)
            }
        }
        btnPauseResume = TextView(this).apply {
            text = "Bắt đầu"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minHeight = UiTheme.dp(34, density)
            background = UiTheme.interactiveButtonBg(
                UiTheme.BTN_START,
                UiTheme.BTN_START_PRESSED,
                Color.TRANSPARENT,
                6f,
                density
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiTheme.dp(6, density)
            }
            setOnClickListener { togglePauseResume() }
        }
        btnStopNow = TextView(this).apply {
            text = "Dừng"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minHeight = UiTheme.dp(34, density)
            background = UiTheme.interactiveButtonBg(
                UiTheme.BTN_STOP,
                UiTheme.BTN_STOP_PRESSED,
                Color.TRANSPARENT,
                6f,
                density
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                if (session.isActive) {
                    stopBot("Đã dừng")
                }
            }
        }
        quickBtnRow.addView(btnPauseResume)
        quickBtnRow.addView(btnStopNow)
        rightCol.addView(quickBtnRow)

        panelMiniLogText = TextView(this).apply {
            text = "Sẵn sàng. Vol- dừng khẩn cấp."
            textSize = 9.5f
            typeface = Typeface.MONOSPACE
            setTextColor(UiTheme.TEXT_SECONDARY)
            minLines = 2
            maxLines = OverlayGeometry.miniLogMaxLines(spec.innerHeightPx, effectiveScaledDensity(density))
            setPadding(UiTheme.dp(7, density), UiTheme.dp(4, density), UiTheme.dp(7, density), UiTheme.dp(4, density))
            background = UiTheme.rounded(UiTheme.BG_LOG, UiTheme.BORDER, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiTheme.dp(5, density)
            }
            setOnClickListener { copyDiagnosticLogsToClipboard() }
        }
        rightCol.addView(panelMiniLogText)

        val contentScroll = ScrollView(this).apply {
            panelContentScrollView = this
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        rightContentContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        contentScroll.addView(rightContentContainer)
        rightCol.addView(contentScroll)

        val toolRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiTheme.dp(5, density), 0, UiTheme.dp(3, density))
        }
        toolRow.addView(makeMiniBtn("Kiểm tra", density, endMarginDp = 4) { runOverlayPreflightCheck() })
        toolRow.addView(makeMiniBtn("Cấp mắt", density, endMarginDp = 4) { startColorCapturePermission() })
        toolRow.addView(makeMiniBtn("Test mắt", density, endMarginDp = 4, accent = true) { testVisionEyesOnce() })
        toolRow.addView(makeMiniBtn("Xem nút", density, endMarginDp = 4) { openMarkerOverlay(editable = false) })
        toolRow.addView(makeMiniBtn("Chỉnh nút", density, endMarginDp = 0) { openMarkerOverlay(editable = true) })
        rightCol.addView(toolRow)

        val footerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val btnCopyLog = TextView(this).apply {
            text = "Log"
            textSize = 9.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            maxLines = 1
            minHeight = UiTheme.dp(26, density)
            setPadding(UiTheme.dp(6, density), UiTheme.dp(3, density), UiTheme.dp(6, density), UiTheme.dp(3, density))
            background = UiTheme.interactiveButtonBg(UiTheme.BG_SURFACE, UiTheme.BG_ELEVATED, UiTheme.BORDER, 5f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = UiTheme.dp(4, density) }
            setOnClickListener { copyDiagnosticLogsToClipboard() }
        }
        val btnBg = TextView(this).apply {
            text = "Ảnh nền"
            textSize = 9.5f
            setTextColor(UiTheme.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            maxLines = 1
            minHeight = UiTheme.dp(26, density)
            setPadding(UiTheme.dp(6, density), UiTheme.dp(3, density), UiTheme.dp(6, density), UiTheme.dp(3, density))
            background = UiTheme.interactiveButtonBg(UiTheme.BG_SURFACE, UiTheme.BG_ELEVATED, UiTheme.BORDER, 5f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = UiTheme.dp(4, density) }
            setOnClickListener { openPanelBgPicker() }
        }
        val btnResetBg = TextView(this).apply {
            text = "Mặc định"
            textSize = 9.5f
            setTextColor(UiTheme.TEXT_MUTED)
            gravity = Gravity.CENTER
            maxLines = 1
            minHeight = UiTheme.dp(26, density)
            setPadding(UiTheme.dp(6, density), UiTheme.dp(3, density), UiTheme.dp(6, density), UiTheme.dp(3, density))
            background = UiTheme.interactiveButtonBg(UiTheme.BG_SURFACE, UiTheme.BG_ELEVATED, UiTheme.BORDER, 5f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = UiTheme.dp(4, density) }
            setOnClickListener { resetCustomPanelBg() }
        }
        opacityLabelText = TextView(this).apply {
            text = "$uiAlphaPercent%"
            textSize = 9.5f
            setTextColor(UiTheme.TEXT_SECONDARY)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = UiTheme.dp(2, density) }
        }
        val opacitySeek = SeekBar(this).apply {
            panelOpacitySeekBar = this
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
        footerRow.addView(btnCopyLog)
        footerRow.addView(btnBg)
        footerRow.addView(btnResetBg)
        footerRow.addView(opacityLabelText)
        footerRow.addView(opacitySeek)
        rightCol.addView(footerRow)

        mainRow.addView(rightCol)
        innerRoot.addView(mainRow)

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
            textSize = 9.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (accent) UiTheme.ACCENT else UiTheme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            minHeight = UiTheme.dp(30, density)
            setPadding(UiTheme.dp(2, density), UiTheme.dp(4, density), UiTheme.dp(2, density), UiTheme.dp(4, density))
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

    // ==================== RIGHT CONTENT ====================
    private fun rebuildRightContent(density: Float) {
        if (isServiceDestroyed) return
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
                    textSize = 11f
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

            rightContentContainer.addView(buildAutoStopCard(density))
            rightContentContainer.addView(buildSafetyControlsCard(density))
        }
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

    private fun buildResinBudgetCard(density: Float): LinearLayout {
        val budget = session.resinBudgetConfig
        val card = LinearLayout(this).apply {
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

        val swBudget = createStyledSwitch("Tự dừng theo Nhựa (${budget.shortLabel()})").apply {
            textSize = 11f
            isChecked = budget.enabled
            setOnCheckedChangeListener { _, isChecked ->
                session.resinBudgetConfig = session.resinBudgetConfig.copy(enabled = isChecked)
                saveSafetyAndResinPrefs()
                rightContentContainer.post { rebuildRightContent(density) }
            }
        }
        card.addView(swBudget)

        if (!budget.enabled) return card

        val modeRow = LinearLayout(this).apply {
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
                makeChip(
                    mode.shortLabel,
                    budget.costMode == mode,
                    density,
                    endMarginDp = if (idx == 0) 4 else 0
                ) {
                    session.resinBudgetConfig = session.resinBudgetConfig.copy(costMode = mode)
                    saveSafetyAndResinPrefs()
                    rightContentContainer.post { rebuildRightContent(density) }
                }
            )
        }
        card.addView(modeRow)

        val amountRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val resinPresets = listOf(80, 120, 160, 200)
        resinPresets.forEach { amount ->
            amountRow.addView(
                makeChip("$amount", budget.safeAvailableResin == amount, density, endMarginDp = 4) {
                    session.resinBudgetConfig = session.resinBudgetConfig.copy(availableResin = amount).sanitized()
                    saveSafetyAndResinPrefs()
                    rightContentContainer.post { rebuildRightContent(density) }
                }
            )
        }
        amountRow.addView(makeChip("-20", false, density, endMarginDp = 4) {
            val next = (session.resinBudgetConfig.safeAvailableResin - 20).coerceAtLeast(0)
            session.resinBudgetConfig = session.resinBudgetConfig.copy(availableResin = next).sanitized()
            saveSafetyAndResinPrefs()
            rightContentContainer.post { rebuildRightContent(density) }
        })
        amountRow.addView(makeChip("+20", false, density, endMarginDp = 0) {
            val next = (session.resinBudgetConfig.safeAvailableResin + 20)
                .coerceAtMost(ResinBudgetConfig.MAX_AVAILABLE_RESIN)
            session.resinBudgetConfig = session.resinBudgetConfig.copy(availableResin = next).sanitized()
            saveSafetyAndResinPrefs()
            rightContentContainer.post { rebuildRightContent(density) }
        })
        card.addView(amountRow)
        return card
    }

    private fun buildSafetyControlsCard(density: Float): LinearLayout {
        val card = LinearLayout(this).apply {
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

        card.addView(TextView(this).apply {
            text = "An toàn & Giả lập tự nhiên (${thermalBatteryGuard.statusLabel()})"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, UiTheme.dp(4, density))
        })

        card.addView(createStyledSwitch("Thao tác tự nhiên").apply {
            textSize = 11f
            isChecked = humanizedInputEnabled
            setOnCheckedChangeListener { _, isChecked ->
                humanizedInputEnabled = isChecked
                saveSafetyAndResinPrefs()
                logAndRefresh(if (isChecked) "Bật Thao tác tự nhiên" else "Tắt Thao tác tự nhiên")
            }
        })

        card.addView(createStyledSwitch("Phím Vol- khẩn cấp (${emergencyKeyConfig.action.label})").apply {
            textSize = 11f
            isChecked = emergencyKeyConfig.enabled
            setOnCheckedChangeListener { _, isChecked ->
                emergencyKeyConfig = emergencyKeyConfig.copy(enabled = isChecked)
                saveSafetyAndResinPrefs()
                rightContentContainer.post { rebuildRightContent(density) }
            }
        })
        if (emergencyKeyConfig.enabled) {
            val volRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiTheme.dp(4, density) }
            }
            EmergencyKeyAction.entries.forEachIndexed { idx, act ->
                volRow.addView(
                    makeChip(act.label, emergencyKeyConfig.action == act, density, endMarginDp = if (idx == 0) 4 else 0) {
                        emergencyKeyConfig = emergencyKeyConfig.copy(action = act)
                        saveSafetyAndResinPrefs()
                        rightContentContainer.post { rebuildRightContent(density) }
                    }
                )
            }
            card.addView(volRow)
        }

        val tgCfg = thermalBatteryGuard.config.sanitized()
        card.addView(createStyledSwitch("Bảo vệ nhiệt & pin (${tgCfg.shortLabel()})").apply {
            textSize = 11f
            isChecked = tgCfg.enabled
            setOnCheckedChangeListener { _, isChecked ->
                updateThermalGuardConfig(tgCfg.copy(enabled = isChecked))
                logAndRefresh(
                    if (isChecked) "Bật Bảo vệ nhiệt & pin (${thermalBatteryGuard.config.shortLabel()})"
                    else "Tắt Bảo vệ nhiệt & pin"
                )
                rightContentContainer.post { rebuildRightContent(density) }
            }
        })

        if (tgCfg.enabled) {
            val tempRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiTheme.dp(4, density) }
            }
            tempRow.addView(TextView(this).apply {
                text = "Nhiệt:"
                textSize = 10.5f
                setTextColor(UiTheme.TEXT_MUTED)
                layoutParams = LinearLayout.LayoutParams(UiTheme.dp(38, density), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            val tempPresets = listOf(41f, 43f, 45f)
            tempPresets.forEachIndexed { idx, c ->
                val selected = kotlin.math.abs(tgCfg.maxTempCelsius - c) < 0.5f
                tempRow.addView(
                    makeChip("${c.toInt()}°C", selected, density, if (idx < tempPresets.lastIndex) 4 else 0) {
                        updateThermalGuardConfig(tgCfg.copy(maxTempCelsius = c))
                        rightContentContainer.post { rebuildRightContent(density) }
                    }
                )
            }
            card.addView(tempRow)

            val batRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            batRow.addView(TextView(this).apply {
                text = "Pin:"
                textSize = 10.5f
                setTextColor(UiTheme.TEXT_MUTED)
                layoutParams = LinearLayout.LayoutParams(UiTheme.dp(38, density), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            val batPresets = listOf(10, 15, 20, 25)
            batPresets.forEachIndexed { idx, pct ->
                batRow.addView(
                    makeChip("$pct%", tgCfg.minBatteryPercent == pct, density, if (idx < batPresets.lastIndex) 4 else 0) {
                        updateThermalGuardConfig(tgCfg.copy(minBatteryPercent = pct))
                        rightContentContainer.post { rebuildRightContent(density) }
                    }
                )
            }
            card.addView(batRow)
        }

        if (selectedSection != MacroSection.RESIN_FARM) {
            card.addView(UiTheme.hairlineDivider(this, density, verticalMarginDp = 6))
            val backupRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            backupRow.addView(makeMiniBtn("Sao lưu", density, endMarginDp = 4, accent = true) {
                handleConfigBackupExport()
            })
            backupRow.addView(makeMiniBtn("Khôi phục", density, endMarginDp = 0) {
                handleConfigBackupRestore(density)
            })
            card.addView(backupRow)
        }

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
                bottomMargin = UiTheme.dp(2, density)
            }
        }

        card.addView(TextView(this).apply {
            text = "Tự dừng treo máy (${session.autoStopConfig.shortLabel()})"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, UiTheme.dp(5, density))
        })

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

    // ==================== TAB XẢ NHỰA PHẲNG DARK MATTE ====================
    private fun buildResinSection(density: Float) {
        resinEnabled = true
        val draft = editingRotationDraft
        if (draft != null) {
            rightContentContainer.addView(buildCustomRotationEditor(draft, density))
            return
        }

        if (selectedCustomRotationId == null && selectedResinTeam == null) {
            selectedResinTeam = ResinTeam.MAVUIKA
        }

        // 1. Chọn đội hình / combo (3 preset phẳng: Mavuika | Flins | Tự chỉnh)
        val teamRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(6, density) }
        }
        ResinTeam.entries.forEach { team ->
            val isSelected = (!useCustomTeamPreset && selectedCustomRotationId == null && selectedResinTeam == team)
            teamRow.addView(
                makeChip(
                    label = team.displayName,
                    selected = isSelected,
                    density = density,
                    endMarginDp = 4
                ) {
                    val wasOtherActive = runningResinMode && (useCustomTeamPreset || selectedCustomRotationId != null || selectedResinTeam != team)
                    saveResinSelectionPrefs(team = team, customId = null, customTeamPreset = false)
                    if (wasOtherActive) {
                        stopBot("Đổi đội ${team.displayName}")
                    } else {
                        rightContentContainer.post { rebuildRightContent(density) }
                    }
                }
            )
        }
        teamRow.addView(
            makeChip(
                label = CustomTeamRotationConfig.PRESET_DISPLAY_NAME,
                selected = useCustomTeamPreset,
                density = density,
                endMarginDp = 0
            ) {
                val wasOtherActive = runningResinMode && !useCustomTeamPreset
                saveResinSelectionPrefs(team = null, customId = null, customTeamPreset = true)
                if (wasOtherActive) {
                    stopBot("Đổi đội Tự chỉnh")
                } else {
                    rightContentContainer.post { rebuildRightContent(density) }
                }
            }
        )
        rightContentContainer.addView(teamRow)

        // Khung gập gọn Dark Matte chỉnh 4-5 chặng chỉ hiện khi đang chọn preset Tự chỉnh
        if (useCustomTeamPreset) {
            rightContentContainer.addView(buildCustomTeamPresetCollapsibleCard(density))
        }

        if (customRotations.isNotEmpty()) {
            customRotations.forEach { rot ->
                val isSelected = (selectedCustomRotationId == rot.id)
                val secEst = "%.1fs".format(RotationCompiler.estimatedDurationMs(rot) / 1000f)
                val rotBtn = TextView(this).apply {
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

        // 2. Lưới 5 chip chọn loại nhựa: Nguyên Chất, Cô Đặc, Dễ Vỡ, Khoảnh Khắc, Thủ công
        val cfg = domainFarmConfig.sanitized()
        rightContentContainer.addView(TextView(this).apply {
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
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiTheme.dp(4, density) }
            }
            modesInRow.forEachIndexed { idx, mode ->
                row.addView(
                    makeChip(
                        label = mode.shortLabel,
                        selected = cfg.claimMode == mode,
                        density = density,
                        endMarginDp = if (idx < modesInRow.lastIndex) 4 else 0
                    ) {
                        domainFarmConfig = domainFarmConfig.copy(claimMode = mode).sanitized()
                        DomainFarmStore.save(this, domainFarmConfig)
                        if (mode == DomainClaimMode.CONDENSED && session.resinBudgetConfig.costMode != ResinCostMode.CONDENSED_40) {
                            session.resinBudgetConfig = session.resinBudgetConfig.copy(costMode = ResinCostMode.CONDENSED_40)
                            saveSafetyAndResinPrefs()
                        } else if (mode == DomainClaimMode.ORIGINAL && session.resinBudgetConfig.costMode != ResinCostMode.ORIGINAL_20) {
                            session.resinBudgetConfig = session.resinBudgetConfig.copy(costMode = ResinCostMode.ORIGINAL_20)
                            saveSafetyAndResinPrefs()
                        }
                        rightContentContainer.post { rebuildRightContent(density) }
                    }
                )
            }
            rightContentContainer.addView(row)
        }

        // 3. Công tắc Đôi mắt (Full Auto) + nút Test mắt
        val visionRow = LinearLayout(this).apply {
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
        val swVision = createStyledSwitch("Đôi mắt (Full Auto)").apply {
            textSize = 11f
            isChecked = cfg.visionModeEnabled
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiTheme.dp(6, density)
            }
            setOnCheckedChangeListener { _, isChecked ->
                domainFarmConfig = domainFarmConfig.copy(visionModeEnabled = isChecked).sanitized()
                DomainFarmStore.save(this@FloatingOverlayService, domainFarmConfig)
                logAndRefresh(
                    if (isChecked) "Bật Đôi mắt (Full Auto)"
                    else "Tắt Đôi mắt (dùng luồng hẹn giờ)"
                )
                rightContentContainer.post { rebuildRightContent(density) }
            }
        }
        val btnTestEyes = TextView(this).apply {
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
            setOnClickListener { testVisionEyesOnce() }
        }
        visionRow.addView(swVision)
        visionRow.addView(btnTestEyes)
        rightContentContainer.addView(visionRow)

        // 4. Bộ chỉnh Số lượt
        val runsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(6, density) }
        }
        val isVision = cfg.visionModeEnabled
        val currentRuns = if (isVision) cfg.maxVisionRuns else cfg.combatRotationsPerRun
        runsRow.addView(TextView(this).apply {
            text = if (isVision) "Số lượt:" else "Combo/trận:"
            textSize = 10.5f
            setTextColor(UiTheme.TEXT_SECONDARY)
            layoutParams = LinearLayout.LayoutParams(UiTheme.dp(74, density), LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        runsRow.addView(makeStepSmallBtn("-1", density) {
            domainFarmConfig = if (isVision) {
                domainFarmConfig.copy(maxVisionRuns = cfg.maxVisionRuns - 1).sanitized()
            } else {
                domainFarmConfig.copy(combatRotationsPerRun = cfg.combatRotationsPerRun - 1).sanitized()
            }
            DomainFarmStore.save(this, domainFarmConfig)
            rightContentContainer.post { rebuildRightContent(density) }
        })
        runsRow.addView(TextView(this).apply {
            text = if (isVision) "$currentRuns lượt" else "$currentRuns vòng"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        runsRow.addView(makeStepSmallBtn("+1", density) {
            domainFarmConfig = if (isVision) {
                domainFarmConfig.copy(maxVisionRuns = cfg.maxVisionRuns + 1).sanitized()
            } else {
                domainFarmConfig.copy(combatRotationsPerRun = cfg.combatRotationsPerRun + 1).sanitized()
            }
            DomainFarmStore.save(this, domainFarmConfig)
            rightContentContainer.post { rebuildRightContent(density) }
        })
        rightContentContainer.addView(runsRow)

        // 4b. Bảo vệ nhiệt & pin chủ động (Dark Matte phẳng, mặc định BẬT 43°C / 15% không sạc)
        val tgCfg = thermalBatteryGuard.config.sanitized()
        val thermalBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(6, density), UiTheme.dp(8, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(6, density) }
        }
        val swThermalGuard = createStyledSwitch("Bảo vệ nhiệt & pin (${thermalBatteryGuard.statusLabel()})").apply {
            textSize = 10.5f
            isChecked = tgCfg.enabled
            setOnCheckedChangeListener { _, isChecked ->
                updateThermalGuardConfig(tgCfg.copy(enabled = isChecked))
                logAndRefresh(
                    if (isChecked) "Bật Bảo vệ nhiệt & pin (${thermalBatteryGuard.config.shortLabel()})"
                    else "Tắt Bảo vệ nhiệt & pin"
                )
                rightContentContainer.post { rebuildRightContent(density) }
            }
        }
        thermalBox.addView(swThermalGuard)
        if (tgCfg.enabled) {
            val tgQuickRow = LinearLayout(this).apply {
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
                    makeChip("${tempOpt.toInt()}°C", selected, density, endMarginDp = 3) {
                        updateThermalGuardConfig(tgCfg.copy(maxTempCelsius = tempOpt))
                        rightContentContainer.post { rebuildRightContent(density) }
                    }
                )
            }
            listOf(15, 20).forEachIndexed { idx, batOpt ->
                val selected = tgCfg.minBatteryPercent == batOpt
                tgQuickRow.addView(
                    makeChip("$batOpt%", selected, density, endMarginDp = if (idx == 0) 3 else 0) {
                        updateThermalGuardConfig(tgCfg.copy(minBatteryPercent = batOpt))
                        rightContentContainer.post { rebuildRightContent(density) }
                    }
                )
            }
            thermalBox.addView(tgQuickRow)
        }
        rightContentContainer.addView(thermalBox)

        // 5. Nút Bắt đầu (#2F855A) / Dừng (#C53030)
        val plan = currentSelectedResinPlan() ?: ResinDomainConfig.presetPlan(ResinTeam.MAVUIKA)
        val isResinRunning = session.isRunning && runningResinMode
        val btnPrimaryAction = TextView(this).apply {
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
                    stopBot("Đã dừng")
                } else {
                    startResinPlan(currentSelectedResinPlan() ?: plan)
                }
            }
        }
        rightContentContainer.addView(btnPrimaryAction)

        // 5b. Thống kê phiên Farm gọn 1 dòng Dark Matte + nút Xóa thống kê
        val statsStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiTheme.dp(7, density), UiTheme.dp(5, density), UiTheme.dp(7, density), UiTheme.dp(5, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(6, density) }
        }
        statsStrip.addView(TextView(this).apply {
            text = farmSessionStats.formatOneLineSummary()
            textSize = 9.5f
            setTextColor(UiTheme.TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiTheme.dp(6, density)
            }
        })
        statsStrip.addView(TextView(this).apply {
            text = "Xóa thống kê"
            textSize = 9f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.ACCENT)
            maxLines = 1
            setPadding(UiTheme.dp(6, density), UiTheme.dp(3, density), UiTheme.dp(6, density), UiTheme.dp(3, density))
            background = UiTheme.interactiveButtonBg(UiTheme.ACCENT_SUBTLE, UiTheme.BG_ELEVATED, UiTheme.BORDER, 5f, density)
            setOnClickListener {
                farmSessionStats.reset()
                logAndRefresh("Đã xóa thống kê phiên farm")
                rightContentContainer.post { rebuildRightContent(density) }
            }
        })
        rightContentContainer.addView(statsStrip)

        // 6. Mục gập gọn các thông số ms nâng cao & tùy chỉnh combo
        val toggleHeader = TextView(this).apply {
            text = if (advancedMsExpanded) "Thông số ms & nâng cao [-]" else "Thông số ms & nâng cao [+]"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (advancedMsExpanded) UiTheme.ACCENT else UiTheme.TEXT_SECONDARY)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = UiTheme.dp(30, density)
            setPadding(UiTheme.dp(8, density), UiTheme.dp(4, density), UiTheme.dp(8, density), UiTheme.dp(4, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                advancedMsExpanded = !advancedMsExpanded
                rightContentContainer.post { rebuildRightContent(density) }
            }
        }
        rightContentContainer.addView(toggleHeader)

        if (!advancedMsExpanded) return

        rightContentContainer.addView(UiTheme.hairlineDivider(this, density, verticalMarginDp = 6))

        // Sao lưu / Khôi phục cấu hình JSON (schemaVersion = 1) qua Clipboard
        val backupRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(6, density) }
        }
        backupRow.addView(makeMiniBtn("Sao lưu", density, endMarginDp = 4, accent = true) {
            handleConfigBackupExport()
        })
        backupRow.addView(makeMiniBtn("Khôi phục", density, endMarginDp = 0) {
            handleConfigBackupRestore(density)
        })
        rightContentContainer.addView(backupRow)

        val selectedCustom = selectedCustomRotationId?.let { cid -> customRotations.firstOrNull { it.id == cid } }
        val rotActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(5, density) }
        }
        rotActionRow.addView(makeMiniBtn("+ Tạo", density, endMarginDp = 4, accent = true) {
            if (!CustomRotationStore.canAdd(customRotations)) {
                Toast.makeText(this, "Tối đa ${CustomRotationStore.MAX_ROTATIONS} combo", Toast.LENGTH_SHORT).show()
                return@makeMiniBtn
            }
            if (runningResinMode) stopBot("Dừng để tạo combo")
            editingRotationDraft = CustomRotationStore.newRotation(customRotations)
            rightContentContainer.post { rebuildRightContent(density) }
        })
        rotActionRow.addView(makeMiniBtn("Nhân bản", density, endMarginDp = 4) {
            if (!CustomRotationStore.canAdd(customRotations)) {
                Toast.makeText(this, "Tối đa ${CustomRotationStore.MAX_ROTATIONS} combo", Toast.LENGTH_SHORT).show()
                return@makeMiniBtn
            }
            val presetTeam = selectedResinTeam
            when {
                selectedCustom != null -> {
                    customRotations = CustomRotationStore.duplicate(customRotations, selectedCustom.id)
                    CustomRotationStore.save(this, customRotations)
                    val newest = customRotations.lastOrNull()
                    if (newest != null) saveResinSelectionPrefs(team = null, customId = newest.id)
                    rightContentContainer.post { rebuildRightContent(density) }
                }
                useCustomTeamPreset -> {
                    val cloned = CustomRotationStore.fromCustomTeamPreset(customRotations, customTeamRotationConfig)
                    customRotations = CustomRotationStore.upsert(customRotations, cloned)
                    CustomRotationStore.save(this, customRotations)
                    saveResinSelectionPrefs(team = null, customId = cloned.id)
                    rightContentContainer.post { rebuildRightContent(density) }
                }
                presetTeam != null -> {
                    val cloned = CustomRotationStore.fromPreset(
                        existing = customRotations,
                        team = presetTeam,
                        mapping = domainFarmConfig.mappingFor(presetTeam),
                        mavuikaSpinHoldMs = domainFarmConfig.mavuikaSpinHoldMs
                    )
                    customRotations = CustomRotationStore.upsert(customRotations, cloned)
                    CustomRotationStore.save(this, customRotations)
                    saveResinSelectionPrefs(team = null, customId = cloned.id)
                    rightContentContainer.post { rebuildRightContent(density) }
                }
            }
        })
        rotActionRow.addView(makeMiniBtn("Sửa", density, endMarginDp = 4) {
            val target = selectedCustom ?: return@makeMiniBtn
            if (runningResinMode) stopBot("Dừng để sửa ${target.name}")
            editingRotationDraft = target
            rightContentContainer.post { rebuildRightContent(density) }
        }.apply {
            isEnabled = selectedCustom != null
            alpha = if (selectedCustom != null) 1f else 0.45f
        })
        rotActionRow.addView(makeMiniBtn("Xóa", density, endMarginDp = 0) {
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
            rightContentContainer.post { rebuildRightContent(density) }
        }.apply {
            isEnabled = selectedCustom != null
            alpha = if (selectedCustom != null) 1f else 0.45f
        })
        rightContentContainer.addView(rotActionRow)

        rightContentContainer.addView(buildTeamSlotAndQModeCard(density))
        rightContentContainer.addView(buildLiveQCalibrationCard(density))
        rightContentContainer.addView(buildDomainMoveAndClaimCard(density))

        val swLeyLine = createStyledSwitch("Tự đóng bảng Địa Mạch").apply {
            textSize = 11f
            isChecked = domainFarmConfig.autoDismissLeyLineDisorder
            setOnCheckedChangeListener { _, isChecked ->
                domainFarmConfig = domainFarmConfig.copy(autoDismissLeyLineDisorder = isChecked).sanitized()
                DomainFarmStore.save(this@FloatingOverlayService, domainFarmConfig)
            }
        }
        rightContentContainer.addView(swLeyLine)

        val swDoor = createStyledSwitch("Chạy từ cửa tới chìa").apply {
            textSize = 11f
            isChecked = domainFarmConfig.runFromGateOnStart
            isEnabled = !domainFarmConfig.comboOnlyInPlace
            alpha = if (domainFarmConfig.comboOnlyInPlace) 0.5f else 1f
            setOnCheckedChangeListener { _, isChecked ->
                domainFarmConfig = domainFarmConfig.copy(runFromGateOnStart = isChecked).sanitized()
                DomainFarmStore.save(this@FloatingOverlayService, domainFarmConfig)
            }
        }
        rightContentContainer.addView(swDoor)

        val swComboOnly = createStyledSwitch("Chỉ đánh combo tại chỗ").apply {
            textSize = 11f
            isChecked = domainFarmConfig.comboOnlyInPlace
            setOnCheckedChangeListener { _, isChecked ->
                domainFarmConfig = domainFarmConfig.copy(comboOnlyInPlace = isChecked).sanitized()
                DomainFarmStore.save(this@FloatingOverlayService, domainFarmConfig)
                swDoor.isEnabled = !isChecked
                swDoor.alpha = if (isChecked) 0.5f else 1f
            }
        }
        rightContentContainer.addView(swComboOnly)

        rightContentContainer.addView(buildResinBudgetCard(density))
        rightContentContainer.addView(buildAutoStopCard(density))
        rightContentContainer.addView(buildSafetyControlsCard(density))
    }

    /** Khung gập gọn Dark Matte chỉnh preset đội hình thứ 3 (Tự chỉnh 4 Slot, tối đa 5 chặng). */
    private fun buildCustomTeamPresetCollapsibleCard(density: Float): LinearLayout {
        val cfg = customTeamRotationConfig.sanitized()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(6, density), UiTheme.dp(8, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = UiTheme.dp(6, density) }
        }

        val header = TextView(this).apply {
            val mark = if (customTeamPresetExpanded) "[-]" else "[+]"
            text = "Tự chỉnh (${cfg.stages.size} chặng) $mark"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.ACCENT)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setOnClickListener {
                customTeamPresetExpanded = !customTeamPresetExpanded
                rightContentContainer.post { rebuildRightContent(density) }
            }
        }
        card.addView(header)

        card.addView(TextView(this).apply {
            text = cfg.summaryLine()
            textSize = 9.5f
            setTextColor(UiTheme.TEXT_SECONDARY)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, UiTheme.dp(2, density), 0, 0)
        })

        if (!customTeamPresetExpanded) return card

        card.addView(UiTheme.hairlineDivider(this, density, verticalMarginDp = 5))

        fun commitStages(nextStages: List<CustomTeamStage>) {
            if (runningResinMode && useCustomTeamPreset) stopBot("Đổi chặng Tự chỉnh")
            customTeamRotationConfig = CustomTeamRotationConfig(nextStages).sanitized()
            CustomTeamRotationStore.save(this, customTeamRotationConfig)
            rightContentContainer.post { rebuildRightContent(density) }
        }

        cfg.stages.forEachIndexed { idx, stage ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiTheme.dp(4, density) }
            }

            // Nút chọn Slot 1..4
            row.addView(TextView(this).apply {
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

            // Nút xoay vòng hành động (E, Q, E->Q, Q->E, E+2NA, Q+Giữ CA, Chỉ Đánh thường)
            row.addView(TextView(this).apply {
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

            // Nút chỉnh nhanh thời gian chờ / giữ
            val stepMs = if (stage.action == CustomStageAction.Q_PLUS_HOLD_CA) 400L else 150L
            row.addView(makeStepSmallBtn("-", density) {
                val updated = cfg.stages.toMutableList()
                updated[idx] = stage.copy(durationMs = stage.durationMs - stepMs).sanitized()
                commitStages(updated)
            })
            row.addView(TextView(this).apply {
                text = "${stage.durationMs}"
                textSize = 9.5f
                setTextColor(UiTheme.TEXT_SECONDARY)
                gravity = Gravity.CENTER
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(UiTheme.dp(38, density), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            row.addView(makeStepSmallBtn("+", density) {
                val updated = cfg.stages.toMutableList()
                updated[idx] = stage.copy(durationMs = stage.durationMs + stepMs).sanitized()
                commitStages(updated)
            })

            // Nút xóa chặng (giữ tối thiểu 1 chặng)
            if (cfg.stages.size > 1) {
                row.addView(TextView(this).apply {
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

        val footerActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(2, density) }
        }
        if (cfg.stages.size < CustomTeamRotationConfig.MAX_STAGES) {
            footerActionRow.addView(makeMiniBtn("+ Chặng", density, endMarginDp = 4, accent = true) {
                val nextSlot = ((cfg.stages.lastOrNull()?.slot ?: 0) % 4) + 1
                commitStages(cfg.stages + CustomTeamStage(nextSlot, CustomStageAction.E_THEN_Q, 600L))
            })
        }
        footerActionRow.addView(makeMiniBtn("Mẫu chuẩn", density, endMarginDp = 0) {
            commitStages(CustomTeamRotationConfig.DEFAULT_STAGES)
        })
        card.addView(footerActionRow)

        return card
    }

    /** Thẻ ánh xạ vị trí ô 1..4 trong game + thời lượng Trọng kích Mavuika + công tắc Bỏ qua soi màu Q. */
    private fun buildTeamSlotAndQModeCard(density: Float): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(6, density), UiTheme.dp(8, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 8f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(6, density) }
        }

        val activePreset = if (!useCustomTeamPreset && selectedCustomRotationId == null) selectedResinTeam else null
        if (activePreset != null) {
            val mapping = domainFarmConfig.mappingFor(activePreset)
            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiTheme.dp(4, density) }
            }
            headerRow.addView(TextView(this).apply {
                text = "Ánh xạ ô nhân vật trong game (chạm để đổi ô 1–4)"
                textSize = 10.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(UiTheme.TEXT_SECONDARY)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (mapping != TeamSlotMapping.DEFAULT) {
                headerRow.addView(TextView(this).apply {
                    text = "Mặc định"
                    textSize = 9.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(UiTheme.ACCENT)
                    setPadding(UiTheme.dp(5, density), UiTheme.dp(2, density), UiTheme.dp(5, density), UiTheme.dp(2, density))
                    background = UiTheme.interactiveButtonBg(UiTheme.ACCENT_SUBTLE, UiTheme.BORDER, UiTheme.ACCENT, 5f, density)
                    setOnClickListener {
                        domainFarmConfig = domainFarmConfig.withMapping(activePreset, TeamSlotMapping.DEFAULT).sanitized()
                        DomainFarmStore.save(this@FloatingOverlayService, domainFarmConfig)
                        rightContentContainer.post { rebuildRightContent(density) }
                    }
                })
            }
            card.addView(headerRow)

            // 2x2 grid gọn gàng để tên nhân vật không bị tràn trên cả màn dọc và ngang
            for (rowIdx in 0..1) {
                val slotRow = LinearLayout(this).apply {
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
                        makeChip(
                            label = "$roleName: Ô$slotNum",
                            selected = true,
                            density = density,
                            endMarginDp = if (colIdx == 0) 4 else 0
                        ) {
                            if (runningResinMode) stopBot("Đổi ánh xạ ô ${activePreset.displayName}")
                            val nextMap = mapping.cycleRoleSlot(roleIdx)
                            domainFarmConfig = domainFarmConfig.withMapping(activePreset, nextMap).sanitized()
                            DomainFarmStore.save(this@FloatingOverlayService, domainFarmConfig)
                            rightContentContainer.post { rebuildRightContent(density) }
                        }
                    )
                }
                card.addView(slotRow)
            }

            if (activePreset == ResinTeam.MAVUIKA) {
                val spinRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = UiTheme.dp(4, density) }
                }
                spinRow.addView(TextView(this).apply {
                    text = "Giữ Trọng kích:"
                    textSize = 10.5f
                    setTextColor(UiTheme.TEXT_MUTED)
                    layoutParams = LinearLayout.LayoutParams(UiTheme.dp(82, density), LinearLayout.LayoutParams.WRAP_CONTENT)
                })
                spinRow.addView(makeStepSmallBtn("-200", density) {
                    domainFarmConfig = domainFarmConfig.copy(
                        mavuikaSpinHoldMs = domainFarmConfig.mavuikaSpinHoldMs - 200L
                    ).sanitized()
                    DomainFarmStore.save(this@FloatingOverlayService, domainFarmConfig)
                    rightContentContainer.post { rebuildRightContent(density) }
                })
                spinRow.addView(TextView(this).apply {
                    text = "${domainFarmConfig.mavuikaSpinHoldMs} ms"
                    textSize = 10.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(UiTheme.TEXT_PRIMARY)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                spinRow.addView(makeStepSmallBtn("+200", density) {
                    domainFarmConfig = domainFarmConfig.copy(
                        mavuikaSpinHoldMs = domainFarmConfig.mavuikaSpinHoldMs + 200L
                    ).sanitized()
                    DomainFarmStore.save(this@FloatingOverlayService, domainFarmConfig)
                    rightContentContainer.post { rebuildRightContent(density) }
                })
                card.addView(spinRow)
            }
        }

        card.addView(createStyledSwitch("Bỏ qua soi màu Q (bấm theo nhịp)").apply {
            textSize = 11f
            isChecked = domainFarmConfig.bypassBurstColorCheck
            setOnCheckedChangeListener { _, isChecked ->
                domainFarmConfig = domainFarmConfig.copy(bypassBurstColorCheck = isChecked).sanitized()
                DomainFarmStore.save(this@FloatingOverlayService, domainFarmConfig)
                logAndRefresh(
                    if (isChecked) "Bật Bỏ qua soi màu Q (bấm theo nhịp chuẩn)"
                    else "Tắt Bỏ qua soi màu Q (dùng Soi Q / mẫu đã học)"
                )
            }
        })

        return card
    }

    /** Thẻ chỉnh thời gian chạy tới chìa (Vào đầu / Đánh lại), Test chạy chìa & Tự nhận thưởng Nhựa Cô Đặc. */
    private fun buildDomainMoveAndClaimCard(density: Float): LinearLayout {
        val cfg = domainFarmConfig.sanitized()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(6, density), UiTheme.dp(8, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER, 8f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(6, density) }
        }

        card.addView(TextView(this).apply {
            text = "Di chuyển chìa & Tự nhận thưởng (${cfg.claimMode.shortLabel})"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, UiTheme.dp(4, density))
        })

        fun addMsAdjustRow(title: String, currentMs: Long, onUpdate: (Long) -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = UiTheme.dp(4, density) }
            }
            row.addView(TextView(this).apply {
                text = title
                textSize = 10.5f
                setTextColor(UiTheme.TEXT_MUTED)
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(UiTheme.dp(70, density), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            row.addView(makeStepSmallBtn("-200", density) { onUpdate(currentMs - 200L) })
            row.addView(TextView(this).apply {
                text = "$currentMs ms"
                textSize = 10.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(UiTheme.TEXT_PRIMARY)
                gravity = Gravity.CENTER
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(makeStepSmallBtn("+200", density) { onUpdate(currentMs + 200L) })
            card.addView(row)
        }

        addMsAdjustRow("Chạy cửa:", cfg.doorWalkToKeyMs) { next ->
            domainFarmConfig = domainFarmConfig.copy(doorWalkToKeyMs = next).sanitized()
            DomainFarmStore.save(this, domainFarmConfig)
            rightContentContainer.post { rebuildRightContent(density) }
        }
        addMsAdjustRow("Đánh lại:", cfg.retryWalkToKeyMs) { next ->
            domainFarmConfig = domainFarmConfig.copy(retryWalkToKeyMs = next).sanitized()
            DomainFarmStore.save(this, domainFarmConfig)
            rightContentContainer.post { rebuildRightContent(density) }
        }
        addMsAdjustRow("Tới Cây:", cfg.walkToTreeMs) { next ->
            domainFarmConfig = domainFarmConfig.copy(walkToTreeMs = next).sanitized()
            DomainFarmStore.save(this, domainFarmConfig)
            rightContentContainer.post { rebuildRightContent(density) }
        }
        addMsAdjustRow("Chờ thưởng:", cfg.rewardAnimWaitMs) { next ->
            domainFarmConfig = domainFarmConfig.copy(rewardAnimWaitMs = next).sanitized()
            DomainFarmStore.save(this, domainFarmConfig)
            rightContentContainer.post { rebuildRightContent(density) }
        }

        val testRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        testRow.addView(makeMiniBtn("Căn Tâm Joystick", density, endMarginDp = 4) {
            openMarkerOverlay(editable = true)
        })
        testRow.addView(makeMiniBtn("Test chạy tới chìa", density, endMarginDp = 0, accent = true) {
            testWalkToKeyOnce()
        })
        card.addView(testRow)

        return card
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
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = UiTheme.dp(4, density) }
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
            topRow.addView(makeIconTinyBtn("X", draft.steps.size > CustomRotationStore.MIN_STEPS, density, endMarginDp = 0, danger = true) {
                editingRotationDraft = draft.withStepRemoved(index)
                rightContentContainer.post { rebuildRightContent(density) }
            })
            stepCard.addView(topRow)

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
                RotationActionKind.HOLD_E, RotationActionKind.HOLD_ATTACK -> "Giữ nút:"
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
                    val (screenW, screenH) = getRealScreenSize()
                    params.gravity = Gravity.TOP or Gravity.START
                    val (clampedX, clampedY) = OverlayRuntimePolicy.clampFreeDragPosition(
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
                    if (!moved) {
                        targetView.performClick()
                        onClick?.invoke()
                    }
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

    private class DraggableMarkerFrame(context: Context) : FrameLayout(context) {
        override fun performClick(): Boolean {
            super.performClick()
            return true
        }
    }

    private fun expandPanel() {
        if (expanded || overlayMode != OverlayMode.NONE) return
        val density = resources.displayMetrics.density
        val (panelW, panelH) = computePanelDimensions(density)
        panelParams.gravity = Gravity.TOP or Gravity.START
        panelParams.width = panelW
        panelParams.height = panelH
        val (screenW, screenH) = getRealScreenSize()
        val (cx, cy) = OverlayRuntimePolicy.clampInSafeBounds(
            panelParams.x,
            panelParams.y,
            panelW,
            panelH,
            screenW,
            screenH,
            getSafeOverlayInsets()
        )
        panelParams.x = cx
        panelParams.y = cy
        applyPanelSizing(density)

        if (selectedSection == MacroSection.RESIN_FARM || selectedSection == MacroSection.MULTI_TAP) {
            rebuildRightContent(density)
        }
        refreshPanelInfo()
        bubbleContainer.animate().cancel()
        if (bubbleContainer.isAttachedToWindow) {
            runCatching { windowManager.removeView(bubbleContainer) }
        }
        panelView.animate().cancel()
        val targetAlpha = (uiAlphaPercent / 100f).coerceIn(0.25f, 1f)
        panelView.alpha = 0f
        panelView.scaleX = 1f
        panelView.scaleY = 1f
        if (!panelView.isAttachedToWindow) {
            runCatching {
                windowManager.addView(panelView, panelParams)
                expanded = true
                startPanelAnimation()
            }
        } else {
            expanded = true
            runCatching { windowManager.updateViewLayout(panelView, panelParams) }
            startPanelAnimation()
        }
        panelView.animate()
            .alpha(targetAlpha)
            .setDuration(PANEL_TRANSITION_MS)
            .setInterpolator(FastOutSlowInInterpolator())
            .start()

        if (session.isActive) {
            handler.removeCallbacks(uiTickRunnable)
            handler.post(uiTickRunnable)
        }
    }

    private fun copyDiagnosticLogsToClipboard() {
        val report = session.formatDiagnosticReport(nowMs(), activeRunLabel())
        val copied = runCatching {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("GenshinBot Diagnostic Log", report))
            true
        }.getOrDefault(false)
        val count = session.diagnosticLogs().size
        val msg = if (copied) {
            "Đã chép nhật ký ($count/${BotSessionController.DEFAULT_DIAGNOSTIC_LOG_LINES} dòng)"
        } else {
            "Không thể chép vào bộ nhớ tạm"
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun collapsePanel(immediate: Boolean = false) {
        if (!expanded && !panelView.isAttachedToWindow) return
        expanded = false
        stopPanelAnimation()
        panelView.animate().cancel()
        if (immediate || isServiceDestroyed || !panelView.isAttachedToWindow) {
            if (panelView.isAttachedToWindow) {
                runCatching { windowManager.removeView(panelView) }
            }
            panelView.alpha = uiAlphaPercent / 100f
            panelView.scaleX = 1f
            panelView.scaleY = 1f
            if (!isServiceDestroyed) {
                clampAndAddBubble()
                refreshPanelInfo()
            }
            return
        }
        panelView.animate()
            .alpha(0f)
            .setDuration(PANEL_TRANSITION_MS)
            .setInterpolator(FastOutSlowInInterpolator())
            .withEndAction {
                if (!expanded && !isServiceDestroyed) {
                    if (panelView.isAttachedToWindow) {
                        runCatching { windowManager.removeView(panelView) }
                    }
                    panelView.alpha = uiAlphaPercent / 100f
                    panelView.scaleX = 1f
                    panelView.scaleY = 1f
                    clampAndAddBubble()
                    bubbleContainer.alpha = 0f
                    bubbleContainer.scaleX = 0.85f
                    bubbleContainer.scaleY = 0.85f
                    bubbleContainer.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(160L)
                        .setInterpolator(FastOutSlowInInterpolator())
                        .start()
                    refreshPanelInfo()
                }
            }
            .start()
    }

    // ==================== START / PAUSE / RESUME / STOP ====================
    private fun startBot() {
        if (BotAccessibilityService.instance == null) {
            logAndRefresh("Chưa bật Trợ năng — vào app bật bước 2")
            return
        }
        runningResinMode = false
        resinEnabled = false
        pausedMacroStepIndex = 0
        pausedMacroByAccLoss = false
        macroFrameDropGuard.reset()
        nextRunAtMs = 0L
        runToken++
        handler.removeCallbacksAndMessages(null)
        session.start(nowMs(), currentMode.label)
        foregroundGameGuard.onSessionStarted()
        collapsePanel()
        scheduleLoop(runToken, 400L)
        handler.post(uiTickRunnable)
        refreshPanelInfo()
    }

    private fun togglePauseResume() {
        val now = nowMs()
        if (!toggleDebouncer.tryAcquire(now)) return
        when (session.state) {
            BotRunState.RUNNING -> {
                visionJob?.cancel()
                visionJob = null
                handler.removeCallbacksAndMessages(null)
                nextRunAtMs = 0L
                if (runningResinMode) {
                    comboEngine.pause(now)
                    runToken = comboEngine.runToken
                } else {
                    runToken++
                    session.pause(now)
                }
                updateCooldownUi(0)
                refreshPanelInfo()
            }
            BotRunState.PAUSED -> {
                if (runningResinMode) {
                    if (domainFarmConfig.visionModeEnabled || (session.loopCount == 0 && comboEngine.currentStepIndex == 0)) {
                        val freshPlan = currentSelectedResinPlan() ?: comboEngine.activePlan
                        if (freshPlan != null) {
                            startResinPlan(freshPlan)
                        } else {
                            stopBot("Chưa chọn đội hoặc combo")
                        }
                        return
                    }
                    when (val res = comboEngine.resume(now, BotAccessibilityService.instance != null)) {
                        is ResumeDecision.Resumed -> {
                            val plan = comboEngine.activePlan ?: ResinDomainConfig.presetPlan(res.team)
                            runToken = res.token
                            handler.post(uiTickRunnable)
                            scheduleResinLoop(plan, res.token, 350L)
                            collapsePanel()
                            refreshPanelInfo()
                        }
                        is ResumeDecision.ResumedPlan -> {
                            runToken = res.token
                            handler.post(uiTickRunnable)
                            scheduleResinLoop(res.plan, res.token, 350L)
                            collapsePanel()
                            refreshPanelInfo()
                        }
                        is ResumeDecision.BlockedNoAccessibility -> {
                            refreshPanelInfo()
                        }
                        is ResumeDecision.NoActiveTeam -> {
                            stopBot("Chưa chọn đội hoặc combo")
                        }
                        is ResumeDecision.NotPaused -> Unit
                    }
                } else {
                    if (BotAccessibilityService.instance == null) {
                        logAndRefresh("Chưa bật Trợ năng để tiếp tục")
                        return
                    }
                    pausedMacroByAccLoss = false
                    macroFrameDropGuard.reset()
                    session.resume(now)
                    runToken++
                    val token = runToken
                    handler.post(uiTickRunnable)
                    scheduleLoop(token, 350L)
                    collapsePanel()
                    refreshPanelInfo()
                }
            }
            BotRunState.IDLE -> {
                if (selectedSection == MacroSection.RESIN_FARM) {
                    val plan = currentSelectedResinPlan()
                    if (plan != null) {
                        resinEnabled = true
                        startResinPlan(plan)
                    } else {
                        resinEnabled = true
                        logAndRefresh("Chọn đội Mavuika/Flins hoặc combo riêng trước")
                        rebuildRightContent(resources.displayMetrics.density)
                    }
                } else {
                    startBot()
                }
            }
        }
    }

    private fun stopBot(reason: String? = null) {
        val wasResin = runningResinMode
        visionJob?.cancel()
        visionJob = null
        runningResinMode = false
        pausedMacroStepIndex = 0
        pausedMacroByAccLoss = false
        macroFrameDropGuard.reset()
        foregroundGameGuard.onSessionStopped()
        nextRunAtMs = 0L
        handler.removeCallbacksAndMessages(null)
        if (wasResin || comboEngine.activePlan != null) {
            farmSessionStats.recordStopReason(reason)
            comboEngine.stop(nowMs(), reason)
            runToken = comboEngine.runToken
        } else {
            runToken++
            session.stop(nowMs(), reason)
        }
        updateCooldownUi(0)
        if (selectedSection == MacroSection.RESIN_FARM && ::rightContentContainer.isInitialized) {
            rightContentContainer.post {
                if (!isServiceDestroyed) rebuildRightContent(resources.displayMetrics.density)
            }
        }
        refreshPanelInfo()
    }

    private fun activeRunLabel(): String {
        val plan = comboEngine.activePlan ?: currentSelectedResinPlan()
        return if (runningResinMode && plan != null) {
            "Bí cảnh (${plan.displayName})"
        } else {
            currentMode.label
        }
    }

    private fun logAndRefresh(message: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post {
                if (!isServiceDestroyed) {
                    session.appendLog(message, elapsedOverrideMs = session.elapsedMs(nowMs()))
                    refreshPanelInfo()
                }
            }
            return
        }
        session.appendLog(message, elapsedOverrideMs = session.elapsedMs(nowMs()))
        refreshPanelInfo()
    }

    private fun updateCooldownUi(remainSec: Int) {
        if (!::bubbleCooldownText.isInitialized) return
        val desiredLabel = when {
            session.isRunning && remainSec > 0 -> "${remainSec}s"
            session.isPaused -> "||"
            else -> null
        }
        if (desiredLabel == lastDisplayedCooldownLabel) return
        lastDisplayedCooldownLabel = desiredLabel
        if (desiredLabel != null) {
            bubbleCooldownText.text = desiredLabel
            bubbleCooldownText.visibility = View.VISIBLE
        } else {
            bubbleCooldownText.visibility = View.GONE
        }
    }

    private fun publishLiveStats() {
        val resinRuns = session.domainClaimCountOverride ?: session.loopCount
        val reading = thermalBatteryGuard.latestReading ?: thermalWatchdog.latestReading
        LiveSessionStatsHolder.update(
            SessionLiveSnapshot(
                state = session.state,
                modeLabel = activeRunLabel(),
                elapsedMs = session.elapsedMs(nowMs()),
                completedLoops = session.loopCount,
                burstCheckTotal = session.burstCheckTotal,
                burstCheckValid = session.burstCheckValid,
                burstCheckReady = session.burstCheckReady,
                resinBudget = session.resinBudgetConfig,
                batteryReading = reading,
                thermalState = thermalWatchdog.state,
                resinClaimsCompleted = resinRuns
            )
        )
    }

    private fun updateStatsUi() {
        publishLiveStats()
        if (!::panelStatsText.isInitialized) return
        val elapsedStr = BotSessionController.formatDuration(session.elapsedMs(nowMs()))
        val stateLabel = when (session.state) {
            BotRunState.RUNNING -> "Đang chạy: ${activeRunLabel()}"
            BotRunState.PAUSED -> "Tạm dừng: ${activeRunLabel()}"
            BotRunState.IDLE -> "Đang dừng"
        }
        val qPart = if (session.burstCheckTotal > 0) {
            " • Q:${session.burstRecognitionRatePercent()}%"
        } else ""
        val resinRuns = session.domainClaimCountOverride ?: session.loopCount
        val resinPart = if (session.resinBudgetConfig.enabled) {
            " • Nhựa:${session.resinBudgetConfig.remainingResin(resinRuns)}"
        } else ""
        val batPart = (thermalBatteryGuard.latestReading ?: thermalWatchdog.latestReading)?.let { " • ${it.shortLabel()}" } ?: ""
        panelStatsText.text = "$stateLabel • Lượt:${session.loopCount} • $elapsedStr$qPart$resinPart$batPart"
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
            val capOk = ScreenCaptureService.instance?.hasActiveProjection() == true
            val accLabel = if (accOk) "Trợ năng Bật" else "Trợ năng Tắt"
            val capLabel = if (capOk) "Soi Q / Mắt Bật" else "Soi Q Tắt / Mắt Tắt"
            panelServiceBadge.text = "$accLabel • $capLabel"
            panelServiceBadge.setTextColor(if (accOk) UiTheme.SUCCESS_TEXT else UiTheme.DANGER_TEXT)
        }

        updateStatsUi()

        if (::btnPauseResume.isInitialized && lastRenderedButtonState != session.state) {
            lastRenderedButtonState = session.state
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
                    btnPauseResume.text = "Bắt đầu"
                    btnPauseResume.setTextColor(UiTheme.TEXT_PRIMARY)
                    btnPauseResume.background = UiTheme.interactiveButtonBg(
                        UiTheme.BTN_START,
                        UiTheme.BTN_START_PRESSED,
                        Color.TRANSPARENT,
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

        if (lastRenderedBubbleState != session.state) {
            lastRenderedBubbleState = session.state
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
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        scheduleRelayoutForScreenChange()
    }

    private fun scheduleRelayoutForScreenChange() {
        if (isServiceDestroyed || !::windowManager.isInitialized) return
        layoutHandler.removeCallbacksAndMessages(null)
        layoutHandler.post { relayoutForScreenChange() }
        layoutHandler.postDelayed({ relayoutForScreenChange() }, 350L)
    }

    private fun relayoutForScreenChange() {
        if (isServiceDestroyed || !::windowManager.isInitialized || !::bubbleParams.isInitialized || !::panelParams.isInitialized) {
            return
        }
        val density = resources.displayMetrics.density
        val (screenW, screenH) = getRealScreenSize()
        val safeInsets = getSafeOverlayInsets()

        bubbleParams.gravity = Gravity.TOP or Gravity.START
        val (bx, by) = OverlayRuntimePolicy.clampInSafeBounds(
            bubbleParams.x, bubbleParams.y, bubbleParams.width, bubbleParams.height, screenW, screenH, safeInsets
        )
        bubbleParams.x = bx
        bubbleParams.y = by
        if (::bubbleContainer.isInitialized && bubbleContainer.isAttachedToWindow) {
            runCatching { windowManager.updateViewLayout(bubbleContainer, bubbleParams) }
        }

        val (pw, ph) = computePanelDimensions(density)
        panelParams.gravity = Gravity.TOP or Gravity.START
        panelParams.width = pw
        panelParams.height = ph
        applyPanelSizing(density)
        val (px, py) = OverlayRuntimePolicy.clampInSafeBounds(
            panelParams.x, panelParams.y, pw, ph, screenW, screenH, safeInsets
        )
        panelParams.x = px
        panelParams.y = py
        saveMenuPositionPrefs(px, py)
        if (::panelView.isInitialized && panelView.isAttachedToWindow) {
            runCatching { windowManager.updateViewLayout(panelView, panelParams) }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) {
            CatalogRepository.clearIconCache()
            session.appendLog("Dọn bộ đệm RAM (trim=$level)", elapsedOverrideMs = session.elapsedMs(nowMs()))
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        CatalogRepository.clearIconCache()
        session.appendLog("Cảnh báo thiếu RAM — đã dọn cache", elapsedOverrideMs = session.elapsedMs(nowMs()))
    }

    override fun onDestroy() {
        isServiceDestroyed = true
        if (displayListenerRegistered) {
            runCatching {
                (getSystemService(DISPLAY_SERVICE) as? DisplayManager)?.unregisterDisplayListener(displayListener)
            }
            displayListenerRegistered = false
        }
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenLockReceiver) }
            screenReceiverRegistered = false
        }
        if (batteryReceiverRegistered) {
            runCatching { unregisterReceiver(batteryReceiver) }
            batteryReceiverRegistered = false
        }
        BotAccessibilityService.isBotActiveProvider = null
        BotAccessibilityService.isBotRunningProvider = null
        BotAccessibilityService.onEmergencyAction = null
        BotAccessibilityService.onEmergencyStop = null
        BotAccessibilityService.onServiceDisconnected = null
        BotAccessibilityService.onServiceReconnected = null
        BotAccessibilityService.onForegroundPackageChanged = null
        ScreenCaptureService.onProjectionStopped = null
        layoutHandler.removeCallbacksAndMessages(null)
        visionJob?.cancel()
        visionJob = null
        visionScope.cancel()
        DomainVisionEngine.release()
        ScreenCaptureService.instance?.shutdown()
        runningResinMode = false
        nextRunAtMs = 0L
        runToken++
        handler.removeCallbacksAndMessages(null)
        comboEngine.stop(nowMs())
        stopPanelAnimation()
        if (::windowManager.isInitialized) {
            hideVisionDebugOverlay()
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
        recycleDrawableIfBitmap(panelBgDrawable)
        panelBgDrawable = null
        bubbleBitmap?.let { if (!it.isRecycled) runCatching { it.recycle() } }
        bubbleBitmap = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val EXTRA_MODE = "extra_mode"
        const val ACTION_RELOAD_BG = "com.genshin.bot.ACTION_RELOAD_BG"
        const val ACTION_RELOAD_CONFIG = "com.genshin.bot.ACTION_RELOAD_CONFIG"
        const val CUSTOM_PANEL_BG_FILE = "custom_panel_bg"

        private const val PREFS_OVERLAY = "genshin_bot_assets"
        private const val KEY_PANEL_ALPHA = OverlayPrefsStore.KEY_PANEL_ALPHA
        private const val KEY_RESIN_GUIDE_DISMISSED = OverlayPrefsStore.KEY_RESIN_GUIDE_DISMISSED
        private const val EXPECTED_TAP_MS = 75L
        private const val PANEL_TRANSITION_MS = 180L
        private const val MAX_BUBBLE_BITMAP_PX = 256
        private const val MAX_PANEL_BG_PX = 1280
    }
}
