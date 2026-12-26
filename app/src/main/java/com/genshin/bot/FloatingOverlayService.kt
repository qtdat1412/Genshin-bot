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
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.View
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
    private var humanizedInputEnabled = true
    private var emergencyKeyConfig = EmergencyKeyConfig.DEFAULT
    private var screenReceiverRegistered = false
    private var batteryReceiverRegistered = false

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
            when (val act = thermalWatchdog.evaluate(reading, session.isRunning)) {
                is ThermalGuardAction.Warn -> logAndRefresh(act.reason)
                is ThermalGuardAction.AutoPause -> {
                    pauseForSafetyGuard(act.reason)
                    Toast.makeText(this@FloatingOverlayService, act.reason, Toast.LENGTH_LONG).show()
                }
                is ThermalGuardAction.Ok -> {
                    publishLiveStats()
                    if (expanded) updateStatsUi()
                }
            }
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
    private var currentMode = MacroMode.DIALOG_SKIP
    private var selectedSection = MacroSection.entries.first()
    private var uiAlphaPercent = OverlayPrefsState.DEFAULT_PANEL_ALPHA

    private var resinEnabled = false
    private var selectedResinTeam: ResinTeam? = null
    private var resinFirstEntryFromDoor = true
    private var resinFirstGuideDismissed = false

    private var bubbleBitmap: Bitmap? = null
    private var panelBgDrawable: Drawable? = null

    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var panelParams: WindowManager.LayoutParams

    private fun nowMs(): Long = SystemClock.elapsedRealtime()

    private enum class OverlayMode {
        NONE,
        PREVIEW,
        CALIBRATE
    }

    private val uiTickRunnable = object : Runnable {
        override fun run() {
            if (isServiceDestroyed || !session.isActive) {
                updateCooldownUi(0)
                return
            }
            val now = nowMs()
            if (session.isRunning) {
                val autoStopReason = session.checkAutoStop(now)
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

    // ==================== MACRO EXECUTION ====================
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
            val stopReason = session.checkAutoStop(now)
            if (stopReason != null) {
                stopBot(stopReason)
                Toast.makeText(this, stopReason, Toast.LENGTH_SHORT).show()
                return@postDelayed
            }

            if (BotAccessibilityService.instance == null) {
                pauseForAccessibilityLoss()
                return@postDelayed
            }

            val steps = currentMode.resolveSteps(this)
            if (steps.isEmpty()) {
                stopBot("Chế độ này chưa có bước bấm")
                return@postDelayed
            }

            val startIndex = if (pausedMacroStepIndex in steps.indices) pausedMacroStepIndex else 0
            if (startIndex == 0) {
                val count = session.recordLoop()
                logAndRefresh("${currentMode.label} • Lượt #$count")
            } else {
                logAndRefresh("Tiếp tục ${currentMode.label} (bước ${startIndex + 1}/${steps.size})")
            }

            runSteps(steps, startIndex, token) {
                if (isServiceDestroyed || !session.isRunning || runningResinMode || token != runToken) return@runSteps
                pausedMacroStepIndex = 0
                val afterStop = session.checkAutoStop(nowMs())
                if (afterStop != null) {
                    stopBot(afterStop)
                    Toast.makeText(this, afterStop, Toast.LENGTH_SHORT).show()
                } else {
                    val nextDelay = (currentMode.loopDelayMs + Random.nextLong(0L, 220L))
                        .coerceAtLeast(100L)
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
                minMs = 80L,
                config = BotAccessibilityService.humanizedInputConfig
            )
            val timing = macroFrameDropGuard.onGestureResult(
                stepName = "${currentMode.label}#${index + 1}",
                outcome = outcome,
                expectedGestureMs = EXPECTED_TAP_MS,
                actualElapsedMs = elapsedMs,
                baseDelayMs = baseWait
            )
            if (timing.lagDriftMs > 0L) {
                session.recordLagSpike()
            }
            if (timing.retrySameStep) {
                session.recordRetry()
            }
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

    private fun startResinBot(team: ResinTeam) {
        if (BotAccessibilityService.instance == null) {
            logAndRefresh("Chưa bật Trợ năng — vào app bật bước 2")
            return
        }

        runningResinMode = true
        pausedMacroByAccLoss = false
        pausedMacroStepIndex = 0
        selectedResinTeam = team
        saveResinTeamPref(team)
        nextRunAtMs = 0L
        handler.removeCallbacksAndMessages(null)
        val token = comboEngine.startCombo(team, nowMs())
        runToken = token
        foregroundGameGuard.onSessionStarted()

        suppressSwitchEvents = true
        modeSwitches.values.forEach { it.isChecked = false }
        suppressSwitchEvents = false

        val moveDuration = if (resinFirstEntryFromDoor) {
            resinFirstEntryFromDoor = false
            ResinDomainConfig.DOOR_TO_KEY_MS
        } else {
            ResinDomainConfig.RETRY_TO_KEY_MS
        }

        collapsePanel()
        refreshPanelInfo()
        handler.post(uiTickRunnable)

        handler.postDelayed({
            if (isServiceDestroyed || !session.isRunning || !runningResinMode || token != comboEngine.runToken) {
                return@postDelayed
            }
            if (BotAccessibilityService.instance == null) {
                pauseForAccessibilityLoss()
                return@postDelayed
            }
            runOpenKeyThenCombo(team, moveDuration, token)
        }, 400L)
    }

    private fun runOpenKeyThenCombo(
        team: ResinTeam,
        moveDuration: Long,
        token: Int
    ) {
        if (isServiceDestroyed || !session.isRunning || !runningResinMode || token != comboEngine.runToken) return

        val afterMove: () -> Unit = {
            if (!isServiceDestroyed && session.isRunning && runningResinMode && token == comboEngine.runToken) {
                logAndRefresh("Mở chìa bí cảnh")
                handler.postDelayed({
                    if (isServiceDestroyed || !session.isRunning || !runningResinMode || token != comboEngine.runToken) {
                        return@postDelayed
                    }
                    val svc1 = BotAccessibilityService.instance
                    if (svc1 == null) {
                        pauseForAccessibilityLoss()
                        return@postDelayed
                    }
                    val (ix, iy) = ButtonCoordsStore.get(this, BotButton.INTERACT)
                    svc1.tapPercent(ix, iy) firstTap@{ _, _ ->
                        if (isServiceDestroyed || !session.isRunning || !runningResinMode || token != comboEngine.runToken) {
                            return@firstTap
                        }
                        handler.postDelayed(Runnable secondDelay@{
                            if (isServiceDestroyed || !session.isRunning || !runningResinMode || token != comboEngine.runToken) {
                                return@secondDelay
                            }
                            val svc2 = BotAccessibilityService.instance
                            if (svc2 == null) {
                                pauseForAccessibilityLoss()
                                return@secondDelay
                            }
                            svc2.tapPercent(ix, iy) secondTap@{ _, _ ->
                                if (isServiceDestroyed || !session.isRunning || !runningResinMode || token != comboEngine.runToken) {
                                    return@secondTap
                                }
                                scheduleResinLoop(team, token, ResinDomainConfig.AFTER_KEY_TAP_WAIT_MS)
                            }
                        }, 260L)
                    }
                }, 220L)
            }
        }

        val doMove: () -> Unit = {
            if (!isServiceDestroyed && session.isRunning && runningResinMode && token == comboEngine.runToken) {
                val svc = BotAccessibilityService.instance
                if (svc == null) {
                    pauseForAccessibilityLoss()
                } else if (moveDuration > 0L) {
                    val (jx, jy) = ButtonCoordsStore.get(this, BotButton.JOYSTICK)
                    val (endX, endY) = ResinDomainConfig.computeJoystickDragTarget(jx, jy)
                    logAndRefresh("Di chuyển tới chìa (${moveDuration}ms)")
                    svc.dragAndHoldPercent(
                        startXPct = jx,
                        startYPct = jy,
                        endXPct = endX,
                        endYPct = endY,
                        holdMs = moveDuration,
                        dragMs = 140L,
                        jitterPx = 0,
                        shouldContinue = { !isServiceDestroyed && session.isRunning && runningResinMode && token == comboEngine.runToken }
                    ) { _, _ -> afterMove() }
                } else {
                    afterMove()
                }
            }
        }

        if (moveDuration >= ResinDomainConfig.DOOR_TO_KEY_MS) {
            val svc = BotAccessibilityService.instance
            if (svc == null) {
                pauseForAccessibilityLoss()
                return
            }
            svc.tapPercent(
                ResinDomainConfig.DISMISS_POPUP_X,
                ResinDomainConfig.DISMISS_POPUP_Y,
                jitterPx = 4
            ) { _, _ ->
                if (isServiceDestroyed || !session.isRunning || !runningResinMode || token != comboEngine.runToken) {
                    return@tapPercent
                }
                handler.postDelayed({ doMove() }, 320L)
            }
        } else {
            doMove()
        }
    }

    private fun scheduleResinLoop(team: ResinTeam, token: Int, delayMs: Long = 0L) {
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
                        logAndRefresh("Tiếp tục ${team.displayName} (bước ${decision.stepIndex + 1}/${comboEngine.steps.size})")
                    } else {
                        logAndRefresh("Combo ${team.displayName} • Lượt #${decision.loopNumber}")
                    }
                    runResinSteps(team, token)
                }
            }
        }, delayMs)
    }

    private fun runResinSteps(team: ResinTeam, token: Int) {
        if (isServiceDestroyed || !runningResinMode) return
        val decision = comboEngine.nextAction(token, nowMs(), BotAccessibilityService.instance != null)
        when (decision) {
            is StepDispatchDecision.Ignored -> return
            is StepDispatchDecision.PausedForAccessibility -> {
                onEngineAutoPaused()
                return
            }
            is StepDispatchDecision.LoopCompleted -> {
                val nextDelay = (ResinDomainConfig.LOOP_COOLDOWN_MS + Random.nextLong(0L, 180L))
                    .coerceAtLeast(150L)
                scheduleResinLoop(team, token, nextDelay)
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
                val (xPct, yPct) = ButtonCoordsStore.get(this, step.button)
                val completeStep: (GestureOutcome, Long, Long, Long) -> Unit = { outcome, expectedMs, elapsedMs, baseWait ->
                    if (!isServiceDestroyed && runningResinMode) {
                        val waitWithJitter = HumanizedInputEngine.jitterDurationMs(
                            baseMs = baseWait,
                            minMs = 80L,
                            config = BotAccessibilityService.humanizedInputConfig
                        )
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
                                handler.postDelayed({ runResinSteps(team, token) }, adv.delayMs)
                            }
                            is StepAdvanceDecision.WaitThenNextLoop -> {
                                refreshPanelInfo()
                                scheduleResinLoop(team, token, adv.delayMs)
                            }
                        }
                    }
                }

                when (step.type) {
                    ResinActionType.HOLD -> {
                        val safeHoldMs = step.holdMs.coerceAtLeast(200L)
                        logAndRefresh("${step.name} (${safeHoldMs}ms)")
                        service.holdPercent(xPct, yPct, safeHoldMs) { outcome, elapsedMs ->
                            completeStep(outcome, safeHoldMs, elapsedMs, step.delayMs)
                        }
                    }
                    ResinActionType.CHECK_BURST_Q -> {
                        val burstStatus = ScreenCaptureService.instance?.inspectBurst(xPct, yPct)
                        session.recordBurstCheck(burstStatus)
                        when {
                            burstStatus?.ready == true -> {
                                logAndRefresh(
                                    "${step.name}: Đầy (${burstStatus.reason}, S=${"%.2f".format(burstStatus.avgRingSat)})"
                                )
                                service.tapPercent(xPct, yPct) { outcome, elapsedMs ->
                                    completeStep(outcome, EXPECTED_TAP_MS, elapsedMs, step.burstWaitMs)
                                }
                            }
                            burstStatus == null -> {
                                logAndRefresh("${step.name}: Bấm thẳng (Soi Q tắt)")
                                service.tapPercent(xPct, yPct) { outcome, elapsedMs ->
                                    completeStep(outcome, EXPECTED_TAP_MS, elapsedMs, step.delayMs)
                                }
                            }
                            else -> {
                                logAndRefresh(
                                    "${step.name}: Chưa đầy (S=${"%.2f".format(burstStatus.avgRingSat)} V=${"%.2f".format(burstStatus.avgRingVal)})"
                                )
                                val (fx, fy) = ButtonCoordsStore.get(this, step.fallbackButton)
                                service.tapPercent(fx, fy) { outcome, elapsedMs ->
                                    completeStep(outcome, EXPECTED_TAP_MS, elapsedMs, step.fallbackWaitMs)
                                }
                            }
                        }
                    }
                    ResinActionType.TAP -> {
                        logAndRefresh(step.name)
                        service.tapPercent(xPct, yPct) { outcome, elapsedMs ->
                            completeStep(outcome, EXPECTED_TAP_MS, elapsedMs, step.delayMs)
                        }
                    }
                }
            }
        }
    }

    private fun pauseForSafetyGuard(reason: String) {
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
        runningResinMode = false
        nextRunAtMs = 0L
        runToken = comboEngine.runToken
        handler.removeCallbacksAndMessages(null)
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
                handler.post {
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
                handler.post {
                    if (!isServiceDestroyed) {
                        stopBot("Dừng khẩn cấp (Vol-)")
                        Toast.makeText(this, "GenshinBot: Đã dừng khẩn cấp", Toast.LENGTH_SHORT).show()
                    }
                }
                true
            }
        }
        BotAccessibilityService.onServiceDisconnected = {
            handler.post {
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
            handler.post {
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
            handler.post {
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
            ButtonCoordsStore.clearCache()
            BurstThresholdsStore.clearCache()
            loadSavedPrefs()
            if (::panelView.isInitialized) {
                panelView.alpha = uiAlphaPercent / 100f
            }
            if (::opacityLabelText.isInitialized) {
                opacityLabelText.text = "$uiAlphaPercent%"
            }
            if (::rightContentContainer.isInitialized) {
                rebuildRightContent(resources.displayMetrics.density)
            }
            logAndRefresh("Đã áp dụng cấu hình JSON mới")
        }
        refreshPanelInfo()
        return START_STICKY
    }

    private fun loadSavedPrefs() {
        val prefs = getSharedPreferences(PREFS_OVERLAY, MODE_PRIVATE)
        val loaded = OverlayPrefsStore.load(prefs)
        uiAlphaPercent = loaded.panelAlpha
        resinFirstGuideDismissed = loaded.resinGuideDismissed
        session.autoStopConfig = loaded.autoStopConfig
        session.resinBudgetConfig = loaded.resinBudgetConfig
        selectedResinTeam = loaded.selectedResinTeam
        humanizedInputEnabled = loaded.humanizedInputEnabled
        thermalWatchdog.config = loaded.thermalBatteryConfig
        emergencyKeyConfig = loaded.emergencyKeyConfig
        syncAccessibilityRuntimeConfig()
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

    private fun saveResinTeamPref(team: ResinTeam?) {
        getSharedPreferences(PREFS_OVERLAY, MODE_PRIVATE)
            .edit()
            .putString(OverlayPrefsStore.KEY_RESIN_TEAM, team?.name ?: "")
            .apply()
    }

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
                    val bmp = decodeDownsampledAsset(name, MAX_PANEL_BG_PX)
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

    private fun testBurstColor() {
        val (qx, qy) = ButtonCoordsStore.get(this, BotButton.BURST_Q)
        val res = ScreenCaptureService.instance?.inspectBurst(qx, qy)
        if (res == null) {
            logAndRefresh("Thử Q: Chưa bật Soi Q")
            Toast.makeText(this, "Chưa bật Soi Q hoặc chưa có khung hình", Toast.LENGTH_SHORT).show()
            return
        }
        val statusLabel = if (res.ready) "ĐẦY" else "CHƯA"
        val logMsg = "Thử Q: $statusLabel (${res.reason}) S=${"%.2f".format(res.avgRingSat)} V=${"%.2f".format(res.avgRingVal)}"
        logAndRefresh(logMsg)
        Toast.makeText(this, logMsg, Toast.LENGTH_LONG).show()
    }

    private fun runOverlayPreflightCheck() {
        val hasOverlay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else true
        val ignoreBattery = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(POWER_SERVICE) as? PowerManager
            runCatching { pm?.isIgnoringBatteryOptimizations(packageName) == true }.getOrDefault(false)
        } else true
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

    @Suppress("DEPRECATION")
    private fun getRealScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val (rawW, rawH) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val metrics = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels to metrics.heightPixels
        }
        val dm = getSystemService(DISPLAY_SERVICE) as? DisplayManager
        val rot = dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        val isLandscape = (rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270)
        val maxDim = maxOf(rawW, rawH)
        val minDim = minOf(rawW, rawH)
        return if (isLandscape) (maxDim to minDim) else (minDim to maxDim)
    }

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
        if (overlayMode != OverlayMode.NONE) closeMarkerOverlay(reopenPanel = false)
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
        val markerViews = mutableMapOf<BotButton, View>()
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
        }

        val safeInsets = getSafeOverlayInsets()
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(UiTheme.dp(10, density), UiTheme.dp(6, density), UiTheme.dp(10, density), UiTheme.dp(6, density))
            background = UiTheme.rounded(UiTheme.BG_SURFACE, UiTheme.BORDER_STRONG, 8f, density)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = safeInsets.top + UiTheme.dp(10, density)
                leftMargin = safeInsets.left + UiTheme.dp(8, density)
                rightMargin = safeInsets.right + UiTheme.dp(8, density)
            }
        }
        val mainBarRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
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
            val (jx, jy) = draftCoords[BotButton.JOYSTICK]
                ?: (BotButton.JOYSTICK.defaultX to BotButton.JOYSTICK.defaultY)
            val (tx, ty) = ResinDomainConfig.computeJoystickDragTarget(jx, jy)
            dragTargetView.x = (tx * rw) - rootLoc[0] - dragTargetView.width / 2f
            dragTargetView.y = (ty * rh) - rootLoc[1] - dragTargetView.height / 2f
        }

        mainBarRow.addView(coordHintTv)
        if (editable) {
            mainBarRow.addView(
                makeBarBtn("Lưu", UiTheme.ACCENT, UiTheme.ACCENT_PRESSED, Color.TRANSPARENT, UiTheme.ON_ACCENT) {
                    ButtonCoordsStore.saveAll(this, draftCoords)
                    logAndRefresh("Đã lưu tọa độ 9 nút")
                    Toast.makeText(this, "Đã lưu tọa độ các nút", Toast.LENGTH_SHORT).show()
                    closeMarkerOverlay(reopenPanel = true)
                }
            )
            mainBarRow.addView(
                makeBarBtn("Mặc định", UiTheme.BG_ELEVATED, UiTheme.BORDER, UiTheme.BORDER, UiTheme.TEXT_PRIMARY) {
                    ButtonCoordsStore.resetAll(this)
                    BotButton.entries.forEach { btn ->
                        draftCoords[btn] = btn.defaultX to btn.defaultY
                    }
                    placeMarkers()
                    coordHintTv.text = "Đã đặt lại tọa độ mặc định"
                }
            )
            mainBarRow.addView(
                makeBarBtn("Hủy", UiTheme.DANGER_BG, UiTheme.DANGER_PRESSED, UiTheme.DANGER_BORDER, UiTheme.DANGER_TEXT) {
                    closeMarkerOverlay(reopenPanel = true)
                }
            )

            val presetRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, UiTheme.dp(5, density), 0, 0)
            }
            presetRow.addView(TextView(this).apply {
                text = "Tỷ lệ nhanh:"
                textSize = 11f
                setTextColor(UiTheme.TEXT_SECONDARY)
                setPadding(0, 0, UiTheme.dp(4, density), 0)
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
                        placeMarkers()
                        coordHintTv.text = "Đã áp mẫu tỷ lệ ${preset.label} (bấm Lưu để giữ)"
                    }
                )
            }
            topBar.addView(presetRow)
        } else {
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
                            val insets = getSafeOverlayInsets()
                            val minX = (insets.left - rootLoc[0]).coerceAtLeast(-markerSize / 2).toFloat()
                            val maxX = ((root.width - insets.right - markerSize).coerceAtLeast(minX.toInt())).toFloat()
                            val minY = (insets.top - rootLoc[1]).coerceAtLeast(-markerSize / 2).toFloat()
                            val maxY = ((root.height - insets.bottom - markerSize).coerceAtLeast(minY.toInt())).toFloat()
                            val newX = (event.rawX - rootLoc[0] - grabDx).coerceIn(minX, maxX)
                            val newY = (event.rawY - rootLoc[1] - grabDy).coerceIn(minY, maxY)
                            v.x = newX
                            v.y = newY
                            val centerRawX = newX + rootLoc[0] + markerSize / 2f
                            val centerRawY = newY + rootLoc[1] + markerSize / 2f
                            val (px, py) = ButtonCoordsStore.fromScreenPixel(
                                centerRawX,
                                centerRawY,
                                rw,
                                rh,
                                btn.defaultX,
                                btn.defaultY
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

        markerOverlayView = root
        overlayMode = if (editable) OverlayMode.CALIBRATE else OverlayMode.PREVIEW
        runCatching { windowManager.addView(root, overlayParams) }
        root.post {
            placeMarkers()
            topBar.bringToFront()
        }
    }

    private fun closeMarkerOverlay(reopenPanel: Boolean) {
        if (overlayMode == OverlayMode.NONE) return
        markerOverlayView?.let { v ->
            runCatching { windowManager.removeView(v) }
        }
        markerOverlayView = null
        overlayMode = OverlayMode.NONE

        if (reopenPanel) {
            if (selectedSection == MacroSection.RESIN_FARM) {
                rebuildRightContent(resources.displayMetrics.density)
            }
            expandPanel()
        } else {
            clampAndAddBubble()
            refreshPanelInfo()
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

    private fun computePanelDimensions(density: Float): Pair<Int, Int> {
        val (screenW, screenH) = getRealScreenSize()
        return OverlayRuntimePolicy.computePanelSize(screenW, screenH, density)
    }

    private fun initOverlays() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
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
        val (screenW, screenH) = getRealScreenSize()
        val (cx, cy) = OverlayRuntimePolicy.clampInSafeBounds(
            bubbleParams.x,
            bubbleParams.y,
            bubbleParams.width,
            bubbleParams.height,
            screenW,
            screenH,
            getSafeOverlayInsets()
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
            orientation = LinearLayout.VERTICAL
            setPadding(UiTheme.dp(8, density), UiTheme.dp(8, density), UiTheme.dp(8, density), UiTheme.dp(8, density))
            setBackgroundColor(UiTheme.SCRIM_SIDEBAR)
            layoutParams = LinearLayout.LayoutParams(
                UiTheme.dp(116, density),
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
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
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

        // Mini-log box (last 3 lines — chạm để copy log chẩn đoán 50 dòng)
        panelMiniLogText = TextView(this).apply {
            text = "Sẵn sàng. Nhấn Vol- để dừng khẩn cấp."
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(UiTheme.TEXT_SECONDARY)
            minLines = 2
            maxLines = 3
            setPadding(UiTheme.dp(8, density), UiTheme.dp(5, density), UiTheme.dp(8, density), UiTheme.dp(5, density))
            background = UiTheme.rounded(UiTheme.BG_LOG, UiTheme.BORDER, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiTheme.dp(6, density)
            }
            setOnClickListener { copyDiagnosticLogsToClipboard() }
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

        // Bottom tools row 1: Kiểm tra, Soi Q, Thử Q, Xem 9 nút, Chỉnh nút
        val toolRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiTheme.dp(6, density), 0, UiTheme.dp(4, density))
        }
        toolRow.addView(makeMiniBtn("Kiểm tra", density, endMarginDp = 4) { runOverlayPreflightCheck() })
        toolRow.addView(makeMiniBtn("Soi Q", density, endMarginDp = 4) { startColorCapturePermission() })
        toolRow.addView(makeMiniBtn("Thử Q", density, endMarginDp = 4) { testBurstColor() })
        toolRow.addView(makeMiniBtn("Xem nút", density, endMarginDp = 4) { openMarkerOverlay(editable = false) })
        toolRow.addView(makeMiniBtn("Chỉnh nút", density, endMarginDp = 0, accent = true) { openMarkerOverlay(editable = true) })
        rightCol.addView(toolRow)

        // Bottom tools row 2: Nhật ký 50 + Ảnh nền + Mặc định + Opacity slider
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
            setPadding(UiTheme.dp(7, density), UiTheme.dp(4, density), UiTheme.dp(7, density), UiTheme.dp(4, density))
            background = UiTheme.interactiveButtonBg(UiTheme.BG_ELEVATED, UiTheme.BORDER, UiTheme.BORDER, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = UiTheme.dp(4, density) }
            setOnClickListener { openPanelBgPicker() }
        }
        val btnResetBg = TextView(this).apply {
            text = "Mặc định"
            textSize = 10.5f
            setTextColor(UiTheme.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            minHeight = UiTheme.dp(30, density)
            setPadding(UiTheme.dp(6, density), UiTheme.dp(4, density), UiTheme.dp(6, density), UiTheme.dp(4, density))
            background = UiTheme.interactiveButtonBg(UiTheme.BG_SURFACE, UiTheme.BORDER, UiTheme.BORDER, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = UiTheme.dp(5, density) }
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
        val btnCopyLog = TextView(this).apply {
            text = "Nhật ký"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.ACCENT)
            gravity = Gravity.CENTER
            minHeight = UiTheme.dp(30, density)
            setPadding(UiTheme.dp(6, density), UiTheme.dp(4, density), UiTheme.dp(6, density), UiTheme.dp(4, density))
            background = UiTheme.interactiveButtonBg(UiTheme.ACCENT_SUBTLE, UiTheme.BORDER, UiTheme.ACCENT, 6f, density)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = UiTheme.dp(4, density) }
            setOnClickListener { copyDiagnosticLogsToClipboard() }
        }
        footerRow.addView(btnCopyLog)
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
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (accent) UiTheme.ACCENT else UiTheme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            minHeight = UiTheme.dp(32, density)
            setPadding(UiTheme.dp(4, density), UiTheme.dp(5, density), UiTheme.dp(4, density), UiTheme.dp(5, density))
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
        }

        if (selectedSection == MacroSection.RESIN_FARM) {
            rightContentContainer.addView(buildResinBudgetCard(density))
        }

        // Auto-stop card & Safety/Humanized card at bottom of scrollable area
        rightContentContainer.addView(buildAutoStopCard(density))
        rightContentContainer.addView(buildSafetyControlsCard(density))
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

        // Chọn loại nhựa: 20 / 40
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

        // Chọn nhanh tổng Nhựa hiện có + nút tăng giảm 20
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
            text = "An toàn & Giả lập tự nhiên (${thermalWatchdog.statusLabel()})"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(UiTheme.TEXT_SECONDARY)
            setPadding(0, 0, 0, UiTheme.dp(4, density))
        })

        // 1. Thao tác tự nhiên
        card.addView(createStyledSwitch("Thao tác tự nhiên").apply {
            textSize = 11f
            isChecked = humanizedInputEnabled
            setOnCheckedChangeListener { _, isChecked ->
                humanizedInputEnabled = isChecked
                saveSafetyAndResinPrefs()
                logAndRefresh(if (isChecked) "Bật Thao tác tự nhiên" else "Tắt Thao tác tự nhiên")
            }
        })

        // 2. Phím cứng Vol- khẩn cấp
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

        // 3. Bảo vệ Nhiệt độ & Pin
        val tCfg = thermalWatchdog.config
        card.addView(createStyledSwitch("Bảo vệ nhiệt & pin (${tCfg.shortLabel()})").apply {
            textSize = 11f
            isChecked = tCfg.enabled
            setOnCheckedChangeListener { _, isChecked ->
                thermalWatchdog.config = tCfg.copy(enabled = isChecked)
                saveSafetyAndResinPrefs()
                rightContentContainer.post { rebuildRightContent(density) }
            }
        })

        if (tCfg.enabled) {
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
            val tempPresets = listOf(40f, 42f, 45f)
            tempPresets.forEachIndexed { idx, c ->
                tempRow.addView(
                    makeChip("${c.toInt()}°C", tCfg.maxTempCelsius.toInt() == c.toInt(), density, if (idx < tempPresets.lastIndex) 4 else 0) {
                        thermalWatchdog.config = thermalWatchdog.config.copy(maxTempCelsius = c)
                        saveSafetyAndResinPrefs()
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
                    makeChip("$pct%", tCfg.minBatteryPercent == pct, density, if (idx < batPresets.lastIndex) 4 else 0) {
                        thermalWatchdog.config = thermalWatchdog.config.copy(minBatteryPercent = pct)
                        saveSafetyAndResinPrefs()
                        rightContentContainer.post { rebuildRightContent(density) }
                    }
                )
            }
            card.addView(batRow)
        }

        return card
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
            textSize = 10.5f
            setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            setTextColor(if (selected) UiTheme.ACCENT else UiTheme.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            minHeight = UiTheme.dp(28, density)
            setPadding(UiTheme.dp(4, density), UiTheme.dp(4, density), UiTheme.dp(4, density), UiTheme.dp(4, density))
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
                text = "Bật công tắc để chọn team Mavuika hoặc Flins."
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

        val teamRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiTheme.dp(6, density) }
        }
        ResinTeam.entries.forEachIndexed { idx, team ->
            val isSelected = (selectedResinTeam == team)
            val btn = TextView(this).apply {
                text = "Đội ${team.displayName}"
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (isSelected) UiTheme.ACCENT else UiTheme.TEXT_PRIMARY)
                gravity = Gravity.CENTER
                minHeight = UiTheme.dp(36, density)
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
                    if (runningResinMode && selectedResinTeam != team) {
                        stopBot("Đổi sang team ${team.displayName}")
                    }
                    selectedResinTeam = team
                    saveResinTeamPref(team)
                    rightContentContainer.post { rebuildRightContent(density) }
                }
            }
            teamRow.addView(btn)
        }
        rightContentContainer.addView(teamRow)

        val chosen = selectedResinTeam ?: return

        val noticeBox = TextView(this).apply {
            text = ResinDomainConfig.getNoticeForTeam(chosen)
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
            text = if (isResinActive) "Đang chạy (${chosen.displayName})" else "Bắt đầu (${chosen.displayName})"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (isResinActive) UiTheme.SUCCESS_TEXT else UiTheme.ON_ACCENT)
            gravity = Gravity.CENTER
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
                    startResinBot(chosen)
                }
            }
        }
        rightContentContainer.addView(btnStart)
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
            when (event.action) {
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
                    val (clampedX, clampedY) = OverlayRuntimePolicy.clampInSafeBounds(
                        initX + dx,
                        initY + dy,
                        params.width,
                        params.height,
                        screenW,
                        screenH,
                        getSafeOverlayInsets()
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

        if (selectedSection == MacroSection.RESIN_FARM) {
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
            }
        } else {
            expanded = true
            runCatching { windowManager.updateViewLayout(panelView, panelParams) }
            startPanelAnimation()
        }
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
            "Đã sao chép nhật ký chẩn đoán ($count/${BotSessionController.DEFAULT_DIAGNOSTIC_LOG_LINES} dòng)"
        } else {
            "Không thể sao chép vào bộ nhớ tạm"
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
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
                    when (val res = comboEngine.resume(now, BotAccessibilityService.instance != null)) {
                        is ResumeDecision.Resumed -> {
                            runToken = res.token
                            handler.post(uiTickRunnable)
                            scheduleResinLoop(res.team, res.token, 350L)
                            collapsePanel()
                            refreshPanelInfo()
                        }
                        is ResumeDecision.BlockedNoAccessibility -> {
                            refreshPanelInfo()
                        }
                        is ResumeDecision.NoActiveTeam -> {
                            stopBot("Chưa chọn team")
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
                    val team = selectedResinTeam
                    if (team != null) {
                        resinEnabled = true
                        startResinBot(team)
                    } else {
                        resinEnabled = true
                        logAndRefresh("Chọn team Mavuika hoặc Flins trước")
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
        runningResinMode = false
        pausedMacroStepIndex = 0
        pausedMacroByAccLoss = false
        macroFrameDropGuard.reset()
        foregroundGameGuard.onSessionStopped()
        nextRunAtMs = 0L
        handler.removeCallbacksAndMessages(null)
        if (wasResin || comboEngine.activeTeam != null) {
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
        return if (runningResinMode && selectedResinTeam != null) {
            "Bí cảnh (${selectedResinTeam!!.displayName})"
        } else {
            currentMode.label
        }
    }

    private fun logAndRefresh(message: String) {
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
                batteryReading = thermalWatchdog.latestReading,
                thermalState = thermalWatchdog.state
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
        val resinPart = if (session.resinBudgetConfig.enabled) {
            " • Nhựa:${session.resinBudgetConfig.remainingResin(session.loopCount)}"
        } else ""
        val batPart = thermalWatchdog.latestReading?.let { " • ${it.shortLabel()}" } ?: ""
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
            val capOk = ScreenCaptureService.instance != null
            val accLabel = if (accOk) "Trợ năng Bật" else "Trợ năng Tắt"
            val capLabel = if (capOk) "Soi Q Bật" else "Soi Q Tắt"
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
        if (isServiceDestroyed || !::windowManager.isInitialized) return
        layoutHandler.removeCallbacksAndMessages(null)
        layoutHandler.post { relayoutForScreenChange() }
        layoutHandler.postDelayed({ relayoutForScreenChange() }, 400L)
    }

    private fun relayoutForScreenChange() {
        if (isServiceDestroyed || !::windowManager.isInitialized || !::bubbleParams.isInitialized || !::panelParams.isInitialized) {
            return
        }
        val density = resources.displayMetrics.density
        val (screenW, screenH) = getRealScreenSize()
        val insets = getSafeOverlayInsets()

        val (bx, by) = OverlayRuntimePolicy.clampInSafeBounds(
            bubbleParams.x, bubbleParams.y, bubbleParams.width, bubbleParams.height, screenW, screenH, insets
        )
        bubbleParams.x = bx
        bubbleParams.y = by
        if (::bubbleContainer.isInitialized && bubbleContainer.isAttachedToWindow) {
            runCatching { windowManager.updateViewLayout(bubbleContainer, bubbleParams) }
        }

        val (pw, ph) = computePanelDimensions(density)
        panelParams.width = pw
        panelParams.height = ph
        val (px, py) = OverlayRuntimePolicy.clampInSafeBounds(
            panelParams.x, panelParams.y, pw, ph, screenW, screenH, insets
        )
        panelParams.x = px
        panelParams.y = py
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
        layoutHandler.removeCallbacksAndMessages(null)
        ScreenCaptureService.instance?.shutdown()
        runningResinMode = false
        nextRunAtMs = 0L
        runToken++
        handler.removeCallbacksAndMessages(null)
        comboEngine.stop(nowMs())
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
        private const val MAX_BUBBLE_BITMAP_PX = 256
        private const val MAX_PANEL_BG_PX = 1280
    }
}
