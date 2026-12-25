package com.genshin.bot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreflightAndGameGuardTest {

    private fun validCoords(): Map<BotButton, Pair<Float, Float>> =
        BotButton.entries.associateWith { it.defaultX to it.defaultY }

    // ==================== PRE-FLIGHT SELF-CHECK ====================

    @Test
    fun preflightChecker_allGreenWhenAllRequirementsSatisfied() {
        val report = PreflightChecker.evaluate(
            PreflightInput(
                hasOverlayPermission = true,
                hasAccessibilityService = true,
                hasScreenCapture = true,
                isIgnoringBatteryOptimizations = true,
                buttonCoords = validCoords(),
                requiresBurstDetection = true
            )
        )
        assertTrue(report.canStart)
        assertFalse(report.hasWarnings)
        assertEquals(0, report.blockerCount)
        assertEquals(0, report.warningCount)
        assertTrue(report.summaryLine().contains("100%"))
    }

    @Test
    fun preflightChecker_flagsBlockersAndWarningsAccurately() {
        val brokenCoords = validCoords().toMutableMap()
        brokenCoords[BotButton.BURST_Q] = Float.NaN to 0.85f

        val blocked = PreflightChecker.evaluate(
            PreflightInput(
                hasOverlayPermission = false,
                hasAccessibilityService = false,
                hasScreenCapture = false,
                isIgnoringBatteryOptimizations = false,
                buttonCoords = brokenCoords,
                requiresBurstDetection = true
            )
        )
        assertFalse(blocked.canStart)
        assertEquals(3, blocked.blockerCount) // Overlay, Accessibility, invalid Q coord
        assertEquals(2, blocked.warningCount) // ScreenCapture (Resin), Battery Optimization
        assertTrue(blocked.formatDetail().contains("[Thiếu]"))
        assertTrue(blocked.formatDetail().contains("[Cảnh báo]"))

        // Overlapping buttons produce a WARNING, not a BLOCKER
        val overlapping = validCoords().toMutableMap()
        overlapping[BotButton.SKILL_E] = overlapping.getValue(BotButton.ATTACK)
        val warnReport = PreflightChecker.evaluate(
            PreflightInput(
                hasOverlayPermission = true,
                hasAccessibilityService = true,
                hasScreenCapture = false,
                isIgnoringBatteryOptimizations = true,
                buttonCoords = overlapping,
                requiresBurstDetection = false
            )
        )
        assertTrue(warnReport.canStart)
        assertTrue(warnReport.hasWarnings)
        assertEquals(1, warnReport.warningCount)
        assertTrue(warnReport.formatDetail().contains("quá sát nhau"))
    }

    // ==================== GAME-EXIT & SCREEN-LOCK GUARD ====================

    @Test
    fun foregroundGameGuard_autoPausesOnScreenLockAndLeavingGenshin() {
        val guard = ForegroundGameGuard("com.genshin.bot")

        // Screen lock while idle -> Allow; while running -> AutoPause
        assertEquals(GameGuardAction.Allow, guard.onScreenLockedOrOff(isBotRunning = false))
        val lockPause = guard.onScreenLockedOrOff(isBotRunning = true)
        assertTrue(lockPause is GameGuardAction.AutoPause)
        assertTrue((lockPause as GameGuardAction.AutoPause).reason.contains("khóa/tắt"))

        // Recognize all Genshin packages (Global, CN, Bilibili, Samsung, Cloud)
        for (pkg in ForegroundGameGuard.GENSHIN_PACKAGES) {
            assertTrue(ForegroundGameGuard.isGenshinPackage(pkg))
        }

        // Start session inside Genshin Global
        guard.onForegroundPackageChanged("com.miHoYo.GenshinImpact", isBotRunning = false)
        guard.onSessionStarted()
        assertTrue(guard.sawGenshinInCurrentSession)

        // Transient overlay/system packages must NOT trigger auto-pause
        assertEquals(
            GameGuardAction.Allow,
            guard.onForegroundPackageChanged("com.genshin.bot", isBotRunning = true, strictGameOnly = true)
        )
        assertEquals(
            GameGuardAction.Allow,
            guard.onForegroundPackageChanged("com.android.systemui", isBotRunning = true, strictGameOnly = true)
        )
        assertEquals(
            GameGuardAction.Allow,
            guard.onForegroundPackageChanged("com.google.android.inputmethod.latin", isBotRunning = true, strictGameOnly = true)
        )

        // Switching to Home Launcher / Settings / Chat app MUST auto-pause immediately
        val exitPause = guard.onForegroundPackageChanged(
            "com.miui.home",
            isBotRunning = true,
            strictGameOnly = false
        )
        assertTrue(exitPause is GameGuardAction.AutoPause)
        assertTrue((exitPause as GameGuardAction.AutoPause).reason.contains("Rời cửa sổ game"))

        // When bot is already paused/stopped, switching apps returns Allow
        assertEquals(
            GameGuardAction.Allow,
            guard.onForegroundPackageChanged("com.android.settings", isBotRunning = false, strictGameOnly = true)
        )
    }

    @Test
    fun foregroundGameGuard_integratesWithComboEngineWithoutLosingStepIndex() {
        val session = BotSessionController(maxLogLines = 3, maxDiagnosticLines = 50)
        val engine = ComboExecutionEngine(session)
        val guard = ForegroundGameGuard()

        var now = 1_000L
        guard.onForegroundPackageChanged("com.miHoYo.GenshinImpact", isBotRunning = false)
        val token = engine.startCombo(ResinTeam.MAVUIKA, now)
        guard.onSessionStarted()
        engine.beginLoop(token, now, accessibilityAvailable = true)

        // Execute 6 steps
        repeat(6) {
            val step = engine.nextAction(token, now, accessibilityAvailable = true) as StepDispatchDecision.Execute
            now += 350L
            engine.onStepFinished(token, GestureOutcome.COMPLETED, 75L, 80L, step.action.delayMs, now)
        }
        assertEquals(6, engine.currentStepIndex)

        // User accidentally switches to Settings -> guard triggers auto-pause preserving step 6
        val action = guard.onForegroundPackageChanged("com.android.settings", session.isRunning, strictGameOnly = true)
        assertTrue(action is GameGuardAction.AutoPause)
        assertTrue(engine.pause(now))
        session.appendLog((action as GameGuardAction.AutoPause).reason, elapsedOverrideMs = session.elapsedMs(now))

        assertEquals(BotRunState.PAUSED, session.state)
        assertEquals(6, engine.currentStepIndex)
        assertEquals(StepDispatchDecision.Ignored, engine.nextAction(token, now + 100L, accessibilityAvailable = true))

        // Return to Genshin and Resume -> continues cleanly at step 6
        assertEquals(
            GameGuardAction.Allow,
            guard.onForegroundPackageChanged("com.miHoYo.GenshinImpact", isBotRunning = false)
        )
        val resumed = engine.resume(now + 5_000L, accessibilityAvailable = true) as ResumeDecision.Resumed
        assertEquals(6, resumed.resumeStepIndex)
    }

    // ==================== 9-BUTTON SCREEN ASPECT PRESETS ====================

    @Test
    fun screenAspectPresets_allThreeRatiosPassPreflightAndStayNonOverlapping() {
        val presetScreens = listOf(
            ScreenAspectPreset.RATIO_16_9 to (1920 to 1080),
            ScreenAspectPreset.RATIO_19_5_9 to (2340 to 1080),
            ScreenAspectPreset.RATIO_20_9 to (2400 to 1080)
        )

        for ((preset, dims) in presetScreens) {
            val coords = ButtonCoordsStore.presetCoords(preset)
            assertEquals(9, coords.size)

            // Every preset passes PreflightChecker with zero blockers and zero warnings
            val report = PreflightChecker.evaluate(
                PreflightInput(
                    hasOverlayPermission = true,
                    hasAccessibilityService = true,
                    hasScreenCapture = true,
                    isIgnoringBatteryOptimizations = true,
                    buttonCoords = coords,
                    requiresBurstDetection = true
                )
            )
            assertTrue("${preset.label} must pass preflight cleanly: ${report.formatDetail()}", report.canStart && !report.hasWarnings)

            // No two buttons within 50px on matching display resolution
            val (w, h) = dims
            val pixels = BotButton.entries.map { btn ->
                val (px, py) = coords.getValue(btn)
                btn to ButtonCoordsStore.toScreenPixel(px, py, w, h)
            }
            for (i in pixels.indices) {
                for (j in i + 1 until pixels.size) {
                    val (b1, p1) = pixels[i]
                    val (b2, p2) = pixels[j]
                    val distSq = (p1.first - p2.first) * (p1.first - p2.first) +
                        (p1.second - p2.second) * (p1.second - p2.second)
                    assertTrue("${preset.label}: ${b1.name} overlaps ${b2.name}", distSq > 2500f)
                }
            }
        }
    }
}
