package com.genshin.bot

import android.app.Service
import android.content.Intent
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
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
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
    private lateinit var panelStatusText: TextView
    private lateinit var rightContentContainer: LinearLayout
    private var panelBgImageView: ImageView? = null
    private var calibrationView: View? = null

    private val tabViews = mutableMapOf<MacroSection, TextView>()
    private val modeSwitches = mutableMapOf<MacroMode, Switch>()

    private val handler = Handler(Looper.getMainLooper())
    @Volatile
    private var running = false
    @Volatile
    private var runningResinMode = false
    private var expanded = false
    private var calibrating = false
    private var runToken = 0
    private var loopCount = 0
    private var nextRunAtMs = 0L
    private var suppressSwitchEvents = false
    private var currentMode = MacroMode.DIALOG_SKIP
    private var selectedSection = MacroSection.entries.first()
    private var uiAlphaPercent = 95

    private var resinEnabled = false
    private var selectedResinTeam: ResinTeam? = null
    private var resinFirstEntryFromDoor = true
    private var resinFirstGuideDismissed = false

    private var bubbleBitmap: Bitmap? = null
    private var panelBgDrawable: Drawable? = null

    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var panelParams: WindowManager.LayoutParams

    private val countdownRunnable = object : Runnable {
        override fun run() {
            if (!running) {
                updateCooldownUi(0)
                return
            }
            val remainMs = nextRunAtMs - System.currentTimeMillis()
            if (remainMs > 200L) {
                val sec = ceil(remainMs / 1000.0).toInt()
                updateCooldownUi(sec)
                handler.postDelayed(this, 400L)
            } else {
                updateCooldownUi(0)
            }
        }
    }

    private fun scheduleLoop(token: Int, delayMs: Long = 0L) {
        if (delayMs >= 2000L) {
            nextRunAtMs = System.currentTimeMillis() + delayMs
            handler.removeCallbacks(countdownRunnable)
            handler.post(countdownRunnable)
        } else {
            nextRunAtMs = 0L
            updateCooldownUi(0)
        }

        handler.postDelayed({
            if (!running || runningResinMode || token != runToken) return@postDelayed
            nextRunAtMs = 0L
            updateCooldownUi(0)

            val service = BotAccessibilityService.instance
            if (service == null) {
                refreshPanelInfo("Chưa bật Trợ năng (Accessibility)!")
                scheduleLoop(token, 1000L)
                return@postDelayed
            }
            val steps = currentMode.resolveSteps(this)
            if (steps.isEmpty()) {
                stopBot("Chế độ này chưa có bước bấm.")
                return@postDelayed
            }
            loopCount++
            refreshPanelInfo()

            runSteps(service, steps, 0, token) {
                if (running && !runningResinMode && token == runToken) {
                    val nextDelay = (currentMode.loopDelayMs + Random.nextLong(0L, 250L))
                        .coerceAtLeast(100L)
                    scheduleLoop(token, nextDelay)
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
        if (!running || runningResinMode || token != runToken || index >= steps.size) {
            onFinished()
            return
        }
        val step = steps[index]
        service.tapPercent(step.xPct, step.yPct) {
            if (!running || runningResinMode || token != runToken) return@tapPercent
            val halfJitter = (step.jitterMs / 2L).coerceAtLeast(0L)
            val jitter = if (halfJitter > 0L) Random.nextLong(-halfJitter, halfJitter + 1L) else 0L
            val wait = (step.delayMs + jitter).coerceAtLeast(80L)
            handler.postDelayed({
                runSteps(service, steps, index + 1, token, onFinished)
            }, wait)
        }
    }

    private fun startResinBot(team: ResinTeam) {
        if (BotAccessibilityService.instance == null) {
            running = false
            runningResinMode = false
            refreshPanelInfo("Chưa bật Trợ năng — quay lại app bật bước 2!")
            return
        }

        running = true
        runningResinMode = true
        selectedResinTeam = team
        loopCount = 0
        nextRunAtMs = 0L
        runToken++
        val token = runToken
        handler.removeCallbacksAndMessages(null)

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

        handler.postDelayed({
            if (!running || !runningResinMode || token != runToken) return@postDelayed
            val service = BotAccessibilityService.instance
            if (service == null) {
                stopBot("Chưa bật Trợ năng (Accessibility)!")
                return@postDelayed
            }
            runOpenKeyThenCombo(service, team, moveDuration, token)
        }, 400L)
    }

    private fun runOpenKeyThenCombo(
        service: BotAccessibilityService,
        team: ResinTeam,
        moveDuration: Long,
        token: Int
    ) {
        if (!running || !runningResinMode || token != runToken) return
        val afterMove: () -> Unit = {
            if (running && runningResinMode && token == runToken) {
                handler.postDelayed({
                    if (!running || !runningResinMode || token != runToken) return@postDelayed
                    val (ix, iy) = ButtonCoordsStore.get(this, BotButton.INTERACT)
                    service.tapPercent(ix, iy) {
                        if (!running || !runningResinMode || token != runToken) return@tapPercent
                        handler.postDelayed({
                            if (!running || !runningResinMode || token != runToken) return@postDelayed
                            service.tapPercent(ix, iy) {
                                if (!running || !runningResinMode || token != runToken) return@tapPercent
                                scheduleResinLoop(team, token, ResinDomainConfig.AFTER_KEY_TAP_WAIT_MS)
                            }
                        }, 260L)
                    }
                }, 220L)
            }
        }

        val doMove: () -> Unit = {
            if (running && runningResinMode && token == runToken) {
                if (moveDuration > 0L) {
                    val (jx, jy) = ButtonCoordsStore.get(this, BotButton.JOYSTICK)
                    val endY = (jy - ResinDomainConfig.JOYSTICK_DRAG_UP_PCT).coerceAtLeast(0.15f)
                    service.dragAndHoldPercent(
                        jx,
                        jy,
                        jx,
                        endY,
                        holdMs = moveDuration,
                        dragMs = 140L,
                        jitterPx = 0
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
                jitterPx = 4
            ) {
                if (!running || !runningResinMode || token != runToken) return@tapPercent
                handler.postDelayed({ doMove() }, 320L)
            }
        } else {
            doMove()
        }
    }

    private fun scheduleResinLoop(team: ResinTeam, token: Int, delayMs: Long = 0L) {
        handler.postDelayed({
            if (!running || !runningResinMode || token != runToken) return@postDelayed
            val service = BotAccessibilityService.instance
            if (service == null) {
                refreshPanelInfo("Chưa bật Trợ năng (Accessibility)!")
                scheduleResinLoop(team, token, 1000L)
                return@postDelayed
            }
            val steps = ResinDomainConfig.getCombo(team)
            if (steps.isEmpty()) {
                stopBot("Combo team ${team.displayName} chưa có bước bấm.")
                return@postDelayed
            }
            loopCount++
            refreshPanelInfo()

            runResinSteps(service, steps, 0, token) {
                if (running && runningResinMode && token == runToken) {
                    val nextDelay = (ResinDomainConfig.LOOP_COOLDOWN_MS + Random.nextLong(0L, 180L))
                        .coerceAtLeast(150L)
                    scheduleResinLoop(team, token, nextDelay)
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
        if (!running || !runningResinMode || token != runToken || index >= steps.size) {
            onFinished()
            return
        }
        val step = steps[index]
        val (xPct, yPct) = ButtonCoordsStore.get(this, step.button)
        val advance: (Long) -> Unit = { baseWait ->
            if (running && runningResinMode && token == runToken) {
                val halfJitter = (step.jitterMs / 2L).coerceAtLeast(0L)
                val jitter = if (halfJitter > 0L) Random.nextLong(-halfJitter, halfJitter + 1L) else 0L
                val wait = (baseWait + jitter).coerceAtLeast(80L)
                handler.postDelayed({
                    runResinSteps(service, steps, index + 1, token, onFinished)
                }, wait)
            }
        }

        when (step.type) {
            ResinActionType.HOLD -> {
                service.holdPercent(xPct, yPct, step.holdMs.coerceAtLeast(200L)) {
                    advance(step.delayMs)
                }
            }
            ResinActionType.CHECK_BURST_Q -> {
                val burstStatus = ScreenCaptureService.instance?.inspectBurst(xPct, yPct)
                when {
                    burstStatus?.ready == true -> {
                        service.tapPercent(xPct, yPct) { advance(step.burstWaitMs) }
                    }
                    burstStatus == null -> {
                        service.tapPercent(xPct, yPct) { advance(step.delayMs) }
                    }
                    else -> {
                        val (fx, fy) = ButtonCoordsStore.get(this, step.fallbackButton)
                        service.tapPercent(fx, fy) { advance(step.fallbackWaitMs) }
                    }
                }
            }
            ResinActionType.TAP -> {
                service.tapPercent(xPct, yPct) { advance(step.delayMs) }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra(EXTRA_MODE)?.let { name ->
            currentMode = runCatching { MacroMode.valueOf(name) }.getOrDefault(MacroMode.DIALOG_SKIP)
            selectedSection = currentMode.section
        }
        BotAccessibilityService.onEmergencyStop = {
            if (!running) {
                false
            } else {
                handler.post {
                    stopBot("Đã dừng khẩn cấp (Phím Giảm âm lượng)")
                    Toast.makeText(this, "GenshinBot: Đã dừng khẩn cấp", Toast.LENGTH_SHORT).show()
                }
                true
            }
        }
        if (!::bubbleContainer.isInitialized) {
            val prefs = getSharedPreferences("genshin_bot_assets", MODE_PRIVATE)
            uiAlphaPercent = prefs.getInt("panel_ui_alpha", 100).coerceIn(20, 100)
            resinFirstGuideDismissed = prefs.getBoolean("resin_first_guide_dismissed", false)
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

    private fun loadBubbleBitmap(): Bitmap? {
        val candidates = listOf(
            "overlaybubble_small.png",
            "bubble_small.png",
            "bubble_small.webp",
            "bubble_small.jpg",
            "bubble_small.jpeg"
        )
        for (name in candidates) {
            runCatching {
                assets.open(name).use { return BitmapFactory.decodeStream(it) }
            }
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
                    val bmp = BitmapFactory.decodeFile(customFile.absolutePath)
                    if (bmp != null) return BitmapDrawable(resources, bmp)
                }
            }
        }

        val candidates = listOf(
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
                    return ImageDecoder.decodeDrawable(ImageDecoder.createSource(assets, name))
                } else {
                    assets.open(name).use {
                        val bmp = BitmapFactory.decodeStream(it)
                        if (bmp != null) return BitmapDrawable(resources, bmp)
                    }
                }
            }
        }
        return null
    }

    private fun reloadPanelBackground() {
        stopPanelAnimation()
        panelBgDrawable = loadPanelDrawable()
        panelBgImageView?.let { iv ->
            iv.setImageDrawable(panelBgDrawable)
            iv.visibility = if (panelBgDrawable != null) View.VISIBLE else View.GONE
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
        Toast.makeText(this, "Đã về ảnh nền mặc định", Toast.LENGTH_SHORT).show()
    }

    private fun startColorCapturePermission() {
        collapsePanel()
        val intent = Intent(this, ScreenCapturePermissionActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(intent) }
            .onFailure {
                Toast.makeText(this, "Không mở được xin quyền chụp màn hình", Toast.LENGTH_SHORT).show()
                expandPanel()
            }
    }

    private fun testBurstColor() {
        val (qx, qy) = ButtonCoordsStore.get(this, BotButton.BURST_Q)
        val res = ScreenCaptureService.instance?.inspectBurst(qx, qy)
        if (res == null) {
            Toast.makeText(this, "Chưa bật Soi Q hoặc chưa có khung hình", Toast.LENGTH_SHORT).show()
            return
        }
        val msg = "Q(${"%.2f".format(qx)},${"%.2f".format(qy)}) ready=${res.ready} | S=${"%.2f".format(res.avgRingSat)} V=${"%.2f".format(res.avgRingVal)}"
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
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

    private fun openCalibrationMode() {
        if (calibrating) return
        if (running) stopBot("Đã dừng để chỉnh vị trí nút")

        if (expanded) {
            stopPanelAnimation()
            runCatching { windowManager.removeView(panelView) }
            expanded = false
        } else {
            runCatching { windowManager.removeView(bubbleContainer) }
        }

        val density = resources.displayMetrics.density
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val calParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType,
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
            setBackgroundColor(Color.argb(70, 0, 0, 0))
        }

        val draftCoords = mutableMapOf<BotButton, Pair<Float, Float>>()
        val markerViews = mutableMapOf<BotButton, View>()
        val markerSize = (38 * density).toInt()

        val coordHintTv = TextView(this).apply {
            text = "Kéo chấm tròn vào đúng tâm từng nút game"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding((8 * density).toInt(), 0, (10 * density).toInt(), 0)
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10 * density).toInt(), (6 * density).toInt(), (10 * density).toInt(), (6 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 10 * density
                setColor(Color.parseColor("#E60B1120"))
                setStroke((1.2f * density).toInt(), Color.parseColor("#60A5FA"))
            }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = (12 * density).toInt()
            }
        }

        fun makeCalButton(label: String, bgHex: String, strokeHex: String, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = label
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 7 * density
                    setColor(Color.parseColor(bgHex))
                    setStroke((1 * density).toInt(), Color.parseColor(strokeHex))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = (6 * density).toInt()
                }
                setOnClickListener { onClick() }
            }
        }

        fun placeMarkers() {
            val (rw, rh) = getRealScreenSize()
            val rootLoc = IntArray(2)
            root.getLocationOnScreen(rootLoc)
            markerViews.forEach { (btn, v) ->
                val (px, py) = draftCoords[btn] ?: (btn.defaultX to btn.defaultY)
                v.x = (px * rw) - rootLoc[0] - markerSize / 2f
                v.y = (py * rh) - rootLoc[1] - markerSize / 2f
            }
        }

        topBar.addView(coordHintTv)
        topBar.addView(makeCalButton("Lưu", "#166534", "#4ADE80") {
            ButtonCoordsStore.saveAll(this, draftCoords)
            Toast.makeText(this, "Đã lưu tọa độ các nút!", Toast.LENGTH_SHORT).show()
            closeCalibrationMode(reopenPanel = true)
        })
        topBar.addView(makeCalButton("Mặc định", "#334155", "#64748B") {
            ButtonCoordsStore.resetAll(this)
            BotButton.entries.forEach { btn ->
                draftCoords[btn] = btn.defaultX to btn.defaultY
            }
            placeMarkers()
            coordHintTv.text = "Đã về tọa độ mặc định"
        })
        topBar.addView(makeCalButton("Hủy", "#991B1B", "#FCA5A5") {
            closeCalibrationMode(reopenPanel = true)
        })
        root.addView(topBar)

        BotButton.entries.forEach { btn ->
            draftCoords[btn] = ButtonCoordsStore.get(this, btn)
            val baseColor = Color.parseColor(btn.badgeColorHex)
            val fillColor = Color.argb(175, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))

            val marker = FrameLayout(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(fillColor)
                    setStroke((1.8f * density).toInt(), Color.WHITE)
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
                        val px = (centerRawX / rw).coerceIn(0.01f, 0.99f)
                        val py = (centerRawY / rh).coerceIn(0.01f, 0.99f)
                        draftCoords[btn] = px to py
                        coordHintTv.text = "${btn.shortLabel}: (${"%.3f".format(px)}, ${"%.3f".format(py)})"
                        true
                    }
                    MotionEvent.ACTION_UP -> true
                    else -> false
                }
            }

            markerViews[btn] = marker
            root.addView(marker)
        }

        calibrationView = root
        calibrating = true
        runCatching { windowManager.addView(root, calParams) }
        root.post {
            placeMarkers()
            topBar.bringToFront()
        }
    }

    private fun closeCalibrationMode(reopenPanel: Boolean) {
        if (!calibrating) return
        calibrationView?.let { v ->
            runCatching { windowManager.removeView(v) }
        }
        calibrationView = null
        calibrating = false

        if (reopenPanel) {
            if (selectedSection == MacroSection.RESIN_FARM) {
                rebuildRightContent(resources.displayMetrics.density)
            }
            refreshPanelInfo()
            runCatching {
                windowManager.addView(panelView, panelParams)
                expanded = true
                startPanelAnimation()
            }
        } else {
            runCatching { windowManager.addView(bubbleContainer, bubbleParams) }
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

    private fun initOverlays() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val density = resources.displayMetrics.density
        val bubbleSize = (58 * density).toInt()

        bubbleParams = WindowManager.LayoutParams(
            bubbleSize,
            bubbleSize,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (24 * density).toInt()
            y = (140 * density).toInt()
        }

        bubbleContainer = buildBubbleView(density, bubbleSize)
        attachDragAndClick(bubbleContainer, bubbleParams) { expandPanel() }

        val minScreenSide = minOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        val safePanelHeight = minOf((335 * density).toInt(), (minScreenSide * 0.90f).toInt())

        panelParams = WindowManager.LayoutParams(
            (465 * density).toInt(),
            safePanelHeight,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (48 * density).toInt()
            y = (28 * density).toInt()
        }

        panelView = buildPanelView(density)
        runCatching { windowManager.addView(bubbleContainer, bubbleParams) }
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
                setStroke((2.5f * density).toInt(), Color.parseColor("#60A5FA"))
            }
            layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
        }
        root.addView(bubbleBorderView)

        bubbleCooldownText = TextView(this).apply {
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#E6C687"))
            gravity = Gravity.CENTER
            setPadding((5 * density).toInt(), (1 * density).toInt(), (5 * density).toInt(), (1 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 8 * density
                setColor(Color.parseColor("#CC0B1120"))
                setStroke((1 * density).toInt(), Color.parseColor("#E6C687"))
            }
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        root.addView(bubbleCooldownText)

        val dotSize = (13 * density).toInt()
        bubbleStatusDot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#60A5FA"))
                setStroke((2 * density).toInt(), Color.parseColor("#0B1120"))
            }
            layoutParams = FrameLayout.LayoutParams(dotSize, dotSize, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, (2 * density).toInt(), (2 * density).toInt())
            }
        }
        root.addView(bubbleStatusDot)

        return root
    }

    private fun buildPanelView(density: Float): View {
        val cornerPx = 14 * density
        val rootFrame = FrameLayout(this).apply {
            alpha = uiAlphaPercent / 100f
            background = GradientDrawable().apply {
                cornerRadius = cornerPx
                setColor(Color.parseColor("#F00B1120"))
                setStroke((1.5f * density).toInt(), Color.parseColor("#334155"))
            }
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
            setBackgroundColor(Color.argb(120, 11, 17, 32))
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

        val sidebar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
            setBackgroundColor(Color.parseColor("#99090E1A"))
            layoutParams = LinearLayout.LayoutParams(
                (128 * density).toInt(),
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }

        val btnMinimize = TextView(this).apply {
            text = "X"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = 8 * density
                setColor(Color.parseColor("#4F8DFD"))
            }
            layoutParams = LinearLayout.LayoutParams((36 * density).toInt(), (36 * density).toInt()).apply {
                bottomMargin = (10 * density).toInt()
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
                textSize = 12f
                setPadding((10 * density).toInt(), (9 * density).toInt(), (8 * density).toInt(), (9 * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (6 * density).toInt()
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
            setTextColor(Color.parseColor("#FCA5A5"))
            gravity = Gravity.CENTER
            setPadding(0, (7 * density).toInt(), 0, (7 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 8 * density
                setColor(Color.parseColor("#40DC2626"))
                setStroke((1 * density).toInt(), Color.parseColor("#7F1D1D"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * density).toInt()
            }
            setOnClickListener { stopSelf() }
        }
        sidebar.addView(btnExit)

        mainRow.addView(sidebar)

        val rightCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12 * density).toInt(), (8 * density).toInt(), (12 * density).toInt(), (8 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }

        val headerBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (2 * density).toInt(), 0, (2 * density).toInt())
        }
        val titleTv = TextView(this).apply {
            text = "GenshinBot V1"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#93C5FD"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val killHintTv = TextView(this).apply {
            text = "Vol- : Dừng"
            textSize = 10.5f
            setTextColor(Color.parseColor("#94A3B8"))
        }
        headerBar.addView(titleTv)
        headerBar.addView(killHintTv)
        attachDragAndClick(headerBar, panelParams, null)
        rightCol.addView(headerBar)

        panelServiceBadge = TextView(this).apply {
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, (2 * density).toInt())
        }
        rightCol.addView(panelServiceBadge)

        panelStatusText = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.parseColor("#9CA3AF"))
            setPadding(0, 0, 0, (4 * density).toInt())
        }
        rightCol.addView(panelStatusText)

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

        val bgActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (6 * density).toInt(), 0, (2 * density).toInt())
        }
        val btnPickBg = TextView(this).apply {
            text = "Chọn ảnh nền"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 7 * density
                setColor(Color.parseColor("#334155"))
                setStroke((1 * density).toInt(), Color.parseColor("#60A5FA"))
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (6 * density).toInt()
            }
            setOnClickListener { openPanelBgPicker() }
        }
        val btnResetBg = TextView(this).apply {
            text = "Mặc định"
            textSize = 11f
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.CENTER
            setPadding((10 * density).toInt(), (5 * density).toInt(), (10 * density).toInt(), (5 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 7 * density
                setColor(Color.parseColor("#1E293B"))
                setStroke((1 * density).toInt(), Color.parseColor("#475569"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { resetCustomPanelBg() }
        }
        bgActionRow.addView(btnPickBg)
        bgActionRow.addView(btnResetBg)
        rightCol.addView(bgActionRow)

        val qActionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (2 * density).toInt(), 0, (2 * density).toInt())
        }
        val btnStartCapture = TextView(this).apply {
            text = "Bật soi Q"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding((8 * density).toInt(), (5 * density).toInt(), (8 * density).toInt(), (5 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 7 * density
                setColor(Color.parseColor("#1E3A8A"))
                setStroke((1 * density).toInt(), Color.parseColor("#60A5FA"))
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (5 * density).toInt()
            }
            setOnClickListener { startColorCapturePermission() }
        }
        val btnTestQ = TextView(this).apply {
            text = "Test Q"
            textSize = 10.5f
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.CENTER
            setPadding((8 * density).toInt(), (5 * density).toInt(), (8 * density).toInt(), (5 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 7 * density
                setColor(Color.parseColor("#1E293B"))
                setStroke((1 * density).toInt(), Color.parseColor("#475569"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (5 * density).toInt()
            }
            setOnClickListener { testBurstColor() }
        }
        val btnCalibrate = TextView(this).apply {
            text = "Chỉnh nút"
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FDE68A"))
            gravity = Gravity.CENTER
            setPadding((8 * density).toInt(), (5 * density).toInt(), (8 * density).toInt(), (5 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 7 * density
                setColor(Color.parseColor("#422006"))
                setStroke((1 * density).toInt(), Color.parseColor("#EAB308"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { openCalibrationMode() }
        }
        qActionRow.addView(btnStartCapture)
        qActionRow.addView(btnTestQ)
        qActionRow.addView(btnCalibrate)
        rightCol.addView(qActionRow)

        val opacityRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (4 * density).toInt(), 0, 0)
        }
        val opacityLabel = TextView(this).apply {
            text = "Độ trong suốt UI"
            textSize = 11f
            setTextColor(Color.parseColor("#CBD5E1"))
        }
        val opacitySeek = SeekBar(this).apply {
            max = 80
            progress = (100 - uiAlphaPercent).coerceIn(0, 80)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    uiAlphaPercent = 100 - progress
                    rootFrame.alpha = uiAlphaPercent / 100f
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    getSharedPreferences("genshin_bot_assets", MODE_PRIVATE)
                        .edit()
                        .putInt("panel_ui_alpha", uiAlphaPercent)
                        .apply()
                }
            })
        }
        opacityRow.addView(opacityLabel)
        opacityRow.addView(opacitySeek)
        rightCol.addView(opacityRow)

        mainRow.addView(rightCol)
        rootFrame.addView(mainRow)

        rebuildRightContent(density)
        refreshTabStyles(density)
        return rootFrame
    }

    private fun rebuildRightContent(density: Float) {
        rightContentContainer.removeAllViews()
        modeSwitches.clear()

        if (selectedSection == MacroSection.RESIN_FARM) {
            buildResinSection(density)
            return
        }

        val modesInSection = MacroMode.entries.filter { it.section == selectedSection }
        val grouped = modesInSection.groupBy { it.subGroup }

        grouped.forEach { (subTitle, modes) ->
            val divider = View(this).apply {
                setBackgroundColor(Color.parseColor("#334155"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (1 * density).toInt()
                ).apply {
                    topMargin = (6 * density).toInt()
                    bottomMargin = (6 * density).toInt()
                }
            }
            rightContentContainer.addView(divider)

            val subHeader = TextView(this).apply {
                text = subTitle
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#60A5FA"))
                setPadding(0, (2 * density).toInt(), 0, (4 * density).toInt())
            }
            rightContentContainer.addView(subHeader)

            modes.chunked(2).forEach { pair ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                }

                pair.forEachIndexed { colIdx, mode ->
                    val sw = createStyledSwitch(mode.label).apply {
                        isChecked = (running && !runningResinMode && mode == currentMode)
                        layoutParams = LinearLayout.LayoutParams(
                            0,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            1f
                        ).apply {
                            if (colIdx == 0) marginEnd = (8 * density).toInt()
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
                            } else if (mode == currentMode && running && !runningResinMode) {
                                stopBot()
                            }
                        }
                    }
                    modeSwitches[mode] = sw
                    row.addView(sw)
                }

                if (pair.size == 1) {
                    row.addView(View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                    })
                }

                rightContentContainer.addView(row)
            }
        }
    }

    private fun buildResinSection(density: Float) {
        val divider = View(this).apply {
            setBackgroundColor(Color.parseColor("#334155"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (1 * density).toInt()
            ).apply {
                topMargin = (6 * density).toInt()
                bottomMargin = (6 * density).toInt()
            }
        }
        rightContentContainer.addView(divider)

        val subHeader = TextView(this).apply {
            text = "Hỗ trợ xả nhựa (Bí cảnh)"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#60A5FA"))
            setPadding(0, (2 * density).toInt(), 0, (4 * density).toInt())
        }
        rightContentContainer.addView(subHeader)

        val swResin = createStyledSwitch("Bật xả nhựa").apply {
            isChecked = resinEnabled
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnCheckedChangeListener { _, isChecked ->
                if (isChecked) {
                    if (running && !runningResinMode) {
                        stopBot()
                    }
                    resinEnabled = true
                    selectedResinTeam = null
                } else {
                    resinEnabled = false
                    selectedResinTeam = null
                    if (runningResinMode) stopBot()
                }
                rightContentContainer.post { rebuildRightContent(density) }
            }
        }
        rightContentContainer.addView(swResin)

        if (!resinEnabled) {
            val hint = TextView(this).apply {
                text = "Gạt bật công tắc để chọn combo team (Mavuika / Flins)."
                textSize = 11f
                setTextColor(Color.parseColor("#94A3B8"))
                setPadding(0, (6 * density).toInt(), 0, 0)
            }
            rightContentContainer.addView(hint)
            return
        }

        if (!resinFirstGuideDismissed) {
            val guideBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((10 * density).toInt(), (8 * density).toInt(), (10 * density).toInt(), (8 * density).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 8 * density
                    setColor(Color.parseColor("#CC1E293B"))
                    setStroke((1 * density).toInt(), Color.parseColor("#60A5FA"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (8 * density).toInt()
                }
            }
            val guideTitle = TextView(this).apply {
                text = "Hướng dẫn lần đầu"
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#93C5FD"))
            }
            val guideBody = TextView(this).apply {
                text = ResinDomainConfig.FIRST_GUIDE_MESSAGE
                textSize = 11f
                setTextColor(Color.parseColor("#E2E8F0"))
                setPadding(0, (4 * density).toInt(), 0, 0)
            }
            guideBox.addView(guideTitle)
            guideBox.addView(guideBody)
            rightContentContainer.addView(guideBox)

            val btnSkipGuide = TextView(this).apply {
                text = "Bỏ qua"
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding((12 * density).toInt(), (7 * density).toInt(), (12 * density).toInt(), (7 * density).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 7 * density
                    setColor(Color.parseColor("#2563EB"))
                    setStroke((1 * density).toInt(), Color.parseColor("#93C5FD"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (8 * density).toInt()
                }
                setOnClickListener {
                    resinFirstGuideDismissed = true
                    getSharedPreferences("genshin_bot_assets", MODE_PRIVATE)
                        .edit()
                        .putBoolean("resin_first_guide_dismissed", true)
                        .apply()
                    rightContentContainer.post { rebuildRightContent(density) }
                }
            }
            rightContentContainer.addView(btnSkipGuide)
            return
        }

        val chooseTitle = TextView(this).apply {
            text = "Chọn combo team:"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#E2E8F0"))
            setPadding(0, (6 * density).toInt(), 0, (4 * density).toInt())
        }
        rightContentContainer.addView(chooseTitle)

        val teamRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        ResinTeam.entries.forEachIndexed { idx, team ->
            val isSelected = (selectedResinTeam == team)
            val btn = TextView(this).apply {
                text = "Team ${team.displayName}"
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding((8 * density).toInt(), (7 * density).toInt(), (8 * density).toInt(), (7 * density).toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 7 * density
                    setColor(Color.parseColor(if (isSelected) "#2563EB" else "#1E293B"))
                    setStroke(
                        (1.2f * density).toInt(),
                        Color.parseColor(if (isSelected) "#93C5FD" else "#475569")
                    )
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx == 0) marginEnd = (6 * density).toInt()
                }
                setOnClickListener {
                    if (runningResinMode && selectedResinTeam != team) {
                        stopBot()
                    }
                    selectedResinTeam = team
                    rightContentContainer.post { rebuildRightContent(density) }
                }
            }
            teamRow.addView(btn)
        }
        rightContentContainer.addView(teamRow)

        val chosen = selectedResinTeam ?: return

        val noticeBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((10 * density).toInt(), (8 * density).toInt(), (10 * density).toInt(), (8 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 8 * density
                setColor(Color.parseColor("#CC1E293B"))
                setStroke((1 * density).toInt(), Color.parseColor("#EAB308"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (8 * density).toInt()
            }
        }
        val noticeHeader = TextView(this).apply {
            text = "Đã chọn: Team ${chosen.displayName}"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#93C5FD"))
        }
        val noticeBody = TextView(this).apply {
            text = ResinDomainConfig.getNoticeForTeam(chosen)
            textSize = 11f
            setTextColor(Color.parseColor("#FDE68A"))
            setPadding(0, (3 * density).toInt(), 0, 0)
        }
        noticeBox.addView(noticeHeader)
        noticeBox.addView(noticeBody)
        rightContentContainer.addView(noticeBox)

        val swDoor = createStyledSwitch("Mới vào (chạy từ cửa tới chìa)").apply {
            textSize = 11f
            isChecked = resinFirstEntryFromDoor
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
            }
            setOnCheckedChangeListener { _, isChecked ->
                resinFirstEntryFromDoor = isChecked
            }
        }
        rightContentContainer.addView(swDoor)

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (4 * density).toInt()
            }
        }
        val isResinActive = running && runningResinMode
        val btnStartOrStop = TextView(this).apply {
            text = if (isResinActive) "Dừng" else "Bắt đầu (${chosen.displayName})"
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding((10 * density).toInt(), (7 * density).toInt(), (10 * density).toInt(), (7 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 7 * density
                setColor(Color.parseColor(if (isResinActive) "#991B1B" else "#166534"))
                setStroke(
                    (1 * density).toInt(),
                    Color.parseColor(if (isResinActive) "#FCA5A5" else "#4ADE80")
                )
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (6 * density).toInt()
            }
            setOnClickListener {
                if (running && runningResinMode) {
                    stopBot()
                } else {
                    startResinBot(chosen)
                }
            }
        }
        val btnChangeTeam = TextView(this).apply {
            text = "Đổi team"
            textSize = 11f
            setTextColor(Color.parseColor("#CBD5E1"))
            gravity = Gravity.CENTER
            setPadding((10 * density).toInt(), (7 * density).toInt(), (10 * density).toInt(), (7 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 7 * density
                setColor(Color.parseColor("#334155"))
                setStroke((1 * density).toInt(), Color.parseColor("#64748B"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                if (runningResinMode) stopBot()
                selectedResinTeam = null
                rightContentContainer.post { rebuildRightContent(density) }
            }
        }
        actionRow.addView(btnStartOrStop)
        actionRow.addView(btnChangeTeam)
        rightContentContainer.addView(actionRow)
    }

    private fun createStyledSwitch(label: String): Switch {
        return Switch(this).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(0, 10, 0, 10)
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.parseColor("#60A5FA"), Color.parseColor("#475569"))
            )
        }
    }

    private fun refreshTabStyles(density: Float) {
        tabViews.forEach { (section, tv) ->
            val active = section == selectedSection
            tv.setTextColor(if (active) Color.WHITE else Color.parseColor("#94A3B8"))
            tv.background = GradientDrawable().apply {
                cornerRadius = 8 * density
                setColor(Color.parseColor(if (active) "#334155" else "#00000000"))
                if (active) {
                    setStroke((1 * density).toInt(), Color.parseColor("#60A5FA"))
                }
            }
        }
    }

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
                    params.x = initX + dx
                    params.y = initY + dy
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
        if (expanded || calibrating) return
        if (selectedSection == MacroSection.RESIN_FARM) {
            rebuildRightContent(resources.displayMetrics.density)
        }
        refreshPanelInfo()
        runCatching {
            windowManager.removeView(bubbleContainer)
            windowManager.addView(panelView, panelParams)
            expanded = true
            startPanelAnimation()
        }
    }

    private fun collapsePanel() {
        if (!expanded) return
        stopPanelAnimation()
        runCatching {
            windowManager.removeView(panelView)
            windowManager.addView(bubbleContainer, bubbleParams)
            expanded = false
        }
        refreshPanelInfo()
    }

    private fun startBot() {
        if (BotAccessibilityService.instance == null) {
            running = false
            runningResinMode = false
            refreshPanelInfo("Chưa bật Trợ năng — quay lại app bật bước 2!")
            return
        }
        running = true
        runningResinMode = false
        resinEnabled = false
        selectedResinTeam = null
        loopCount = 0
        nextRunAtMs = 0L
        runToken++
        handler.removeCallbacksAndMessages(null)
        collapsePanel()
        scheduleLoop(runToken, 400L)
        refreshPanelInfo()
    }

    private fun stopBot(reason: String? = null) {
        running = false
        runningResinMode = false
        nextRunAtMs = 0L
        runToken++
        handler.removeCallbacksAndMessages(null)
        updateCooldownUi(0)
        if (selectedSection == MacroSection.RESIN_FARM && ::rightContentContainer.isInitialized) {
            rightContentContainer.post { rebuildRightContent(resources.displayMetrics.density) }
        }
        refreshPanelInfo(reason)
    }

    private fun activeRunLabel(): String {
        return if (runningResinMode && selectedResinTeam != null) {
            "Xả nhựa (${selectedResinTeam!!.displayName})"
        } else {
            currentMode.label
        }
    }

    private fun updateCooldownUi(remainSec: Int) {
        if (::bubbleCooldownText.isInitialized) {
            if (running && remainSec > 0) {
                bubbleCooldownText.text = "${remainSec}s"
                bubbleCooldownText.visibility = View.VISIBLE
            } else {
                bubbleCooldownText.visibility = View.GONE
            }
        }
        if (running && ::panelStatusText.isInitialized) {
            val cdPart = if (remainSec > 0) " • Hồi chiêu ${remainSec}s" else ""
            panelStatusText.text = "Đang chạy: ${activeRunLabel()} • #$loopCount$cdPart"
        }
    }

    private fun refreshPanelInfo(warning: String? = null) {
        val density = resources.displayMetrics.density
        if (::panelServiceBadge.isInitialized) {
            val accOk = BotAccessibilityService.instance != null
            val capOk = ScreenCaptureService.instance != null
            val accLabel = if (accOk) "Trợ năng: OK" else "Trợ năng: TẮT"
            val capLabel = if (capOk) "Soi Q: Bật" else "Soi Q: Tắt"
            panelServiceBadge.text = "$accLabel  •  $capLabel"
            panelServiceBadge.setTextColor(
                Color.parseColor(if (accOk) "#4ADE80" else "#FCA5A5")
            )
        }
        if (::panelStatusText.isInitialized) {
            panelStatusText.text = warning
                ?: if (running) "Đang chạy: ${activeRunLabel()} • #$loopCount" else "Trạng thái: ĐANG DỪNG"
        }

        suppressSwitchEvents = true
        modeSwitches.forEach { (mode, sw) ->
            val shouldBeChecked = running && !runningResinMode && (mode == currentMode)
            if (sw.isChecked != shouldBeChecked) {
                sw.isChecked = shouldBeChecked
            }
        }
        suppressSwitchEvents = false

        val statusColor = Color.parseColor(if (running) "#EF4444" else "#60A5FA")
        if (::bubbleBorderView.isInitialized) {
            (bubbleBorderView.background as? GradientDrawable)?.setStroke(
                (2.5f * density).toInt(),
                statusColor
            )
        }
        if (::bubbleStatusDot.isInitialized) {
            (bubbleStatusDot.background as? GradientDrawable)?.setColor(statusColor)
        }
    }

    override fun onDestroy() {
        BotAccessibilityService.onEmergencyStop = null
        running = false
        runningResinMode = false
        nextRunAtMs = 0L
        runToken++
        handler.removeCallbacksAndMessages(null)
        stopPanelAnimation()
        if (calibrating && calibrationView != null) {
            runCatching { windowManager.removeView(calibrationView) }
            calibrationView = null
            calibrating = false
        } else if (expanded && ::panelView.isInitialized) {
            runCatching { windowManager.removeView(panelView) }
            expanded = false
        } else if (::bubbleContainer.isInitialized) {
            runCatching { windowManager.removeView(bubbleContainer) }
        }
        bubbleBitmap?.recycle()
        bubbleBitmap = null
        panelBgDrawable = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val EXTRA_MODE = "extra_mode"
        const val ACTION_RELOAD_BG = "com.genshin.bot.ACTION_RELOAD_BG"
        const val CUSTOM_PANEL_BG_FILE = "custom_panel_bg"
    }
}