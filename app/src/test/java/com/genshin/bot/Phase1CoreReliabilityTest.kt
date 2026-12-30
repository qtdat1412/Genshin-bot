package com.genshin.bot

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase1CoreReliabilityTest {

    @Test
    fun domainWatchdog_allowsOneRecoveryThenStopsWithPhaseLabel() {
        val wd = DomainWatchdog(
            timeoutsMs = mapOf(DomainWatchdogPhase.ALIGN_AND_WALK_TO_TREE to 5_000L),
            maxRecoveryPerPhase = 1
        )
        wd.beginPhase(DomainWatchdogPhase.ALIGN_AND_WALK_TO_TREE, nowMs = 1_000L)
        assertTrue(wd.checkCurrentPhase(4_000L) is WatchdogDecision.Continue)

        val d1 = wd.checkCurrentPhase(6_500L)
        assertTrue("First timeout should trigger 1 gentle rescue", d1 is WatchdogDecision.AttemptRecovery)
        assertEquals(1, wd.recoveryCount(DomainWatchdogPhase.ALIGN_AND_WALK_TO_TREE))

        // Recovery resets phase start clock; before next timeout still Continue
        assertTrue(wd.checkCurrentPhase(9_000L) is WatchdogDecision.Continue)

        // Second timeout must stop safely with exact phase name
        val d2 = wd.checkCurrentPhase(12_000L)
        assertTrue("Second timeout must stop safely", d2 is WatchdogDecision.StopStuck)
        val stuck = d2 as WatchdogDecision.StopStuck
        assertEquals(DomainWatchdogPhase.ALIGN_AND_WALK_TO_TREE, stuck.phase)
        assertTrue(stuck.reason.contains(DomainWatchdogPhase.ALIGN_AND_WALK_TO_TREE.label))
    }

    @Test
    fun gestureDispatchQueue_serializesOverlappingGesturesStrictly() {
        val queue = GestureDispatchQueue()
        val events = mutableListOf<String>()
        val releases = mutableListOf<() -> Unit>()

        queue.enqueue { release ->
            events += "start-1"
            releases += release
        }
        queue.enqueue { release ->
            events += "start-2"
            releases += release
        }
        queue.enqueue { release ->
            events += "start-3"
            releases += release
        }

        assertEquals(listOf("start-1"), events)
        assertTrue(queue.isBusy())
        assertEquals(2, queue.pendingCount())

        // Duplicate release on gesture 1 must be idempotent and only start gesture 2
        releases[0]()
        releases[0]()
        assertEquals(listOf("start-1", "start-2"), events)
        assertEquals(1, queue.pendingCount())

        releases[1]()
        assertEquals(listOf("start-1", "start-2", "start-3"), events)
        assertEquals(0, queue.pendingCount())

        releases[2]()
        assertFalse(queue.isBusy())
    }

    @Test
    fun gestureDispatchQueue_releasesSlotWhenTaskThrows() {
        val queue = GestureDispatchQueue()
        var ranSecond = false

        queue.enqueue { _ ->
            throw IllegalStateException("Simulated dispatch crash")
        }
        queue.enqueue { release ->
            ranSecond = true
            release()
        }

        assertTrue("Queue must recover and run subsequent gestures after throw", ranSecond)
        assertFalse(queue.isBusy())
    }

    @Test
    fun enforceAnimationLocks_enforcesMinPostSkillEDelayBeforeBurstCheck() {
        val steps = listOf(
            ResinAction("Skill E", BotButton.SKILL_E, delayMs = 80L, slot = 2),
            ResinAction("Check Q", BotButton.BURST_Q, delayMs = 1000L, type = ResinActionType.CHECK_BURST_Q, slot = 2)
        )
        val locked = ResinDomainConfig.enforceAnimationLocks(steps)
        assertTrue(
            "E before CHECK_BURST_Q must wait at least MIN_POST_SKILL_E_BEFORE_Q_MS",
            locked[0].delayMs >= ResinDomainConfig.MIN_POST_SKILL_E_BEFORE_Q_MS
        )
    }

    @Test
    fun burstHsv_rejectsTwoBrightSparksOnDarkUnchargedBackground() {
        val darkCenter = floatArrayOf(210f, 0.08f, 0.35f)
        val ringWithTwoSparks = listOf(
            floatArrayOf(190f, 0.90f, 0.98f),
            floatArrayOf(195f, 0.85f, 0.96f),
            floatArrayOf(210f, 0.08f, 0.32f),
            floatArrayOf(210f, 0.07f, 0.34f),
            floatArrayOf(210f, 0.09f, 0.30f),
            floatArrayOf(210f, 0.06f, 0.33f),
            floatArrayOf(210f, 0.08f, 0.31f),
            floatArrayOf(210f, 0.07f, 0.32f)
        )
        val res = PixelColorSampler.evaluateBurstHsv(darkCenter, ringWithTwoSparks)
        assertFalse("2 isolated bright sparks on dark uncharged icon must not trigger Q", res.ready)
    }

    @Test
    fun overlaySafeBounds_clampsCutoutAndPreservesMenuScale() {
        val insets = OverlaySafeInsets(left = 96, top = 48, right = 64, bottom = 72)
        val layout = OverlayRuntimePolicy.computeTwoLayerPanelLayout(
            screenW = 2400,
            screenH = 1080,
            density = 2.75f,
            menuScale = 1.15f,
            insets = insets
        )
        assertEquals(1.15f, layout.scale, 0.001f)
        assertTrue(layout.outerWidthPx <= 2400 - 96 - 64)
        assertTrue(layout.outerHeightPx <= 1080 - 48 - 72)

        val (bx, by) = OverlayRuntimePolicy.clampInSafeBounds(
            x = 0,
            y = 0,
            viewW = 154,
            viewH = 154,
            screenW = 2400,
            screenH = 1080,
            insets = insets
        )
        assertEquals(96, bx)
        assertEquals(48, by)

        // SeekBar hit-box with vertical padding works reliably at 0.6x and 1.25x
        assertTrue(
            OverlayRuntimePolicy.isPointInScaledHitBox(
                rawX = 520f,
                rawY = 290f,
                viewLeftPx = 500,
                viewTopPx = 300,
                viewWidthPx = 120,
                viewHeightPx = 30,
                menuScale = 0.60f,
                extraPadXPx = 12f,
                extraPadYPx = 24f
            )
        )
    }

    @Test
    fun visionCoordinator_stopsGracefullyWhenMediaProjectionRevokedMidRun() = runBlocking {
        var projectionAlive = true
        val logs = mutableListOf<String>()
        val engine = ComboExecutionEngine(BotSessionController())
        val vision = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady(): Boolean = projectionAlive
            override fun screenWidthPx(): Int = 2400
            override suspend fun scanTopBanner(): List<VisionTextBox> {
                projectionAlive = false
                return emptyList()
            }
            override suspend fun scanLeftObjective(): List<VisionTextBox> = emptyList()
            override suspend fun scanInteract(): List<VisionTextBox> = listOf(VisionTextBox("Bắt đầu", 0, 0, 50, 20))
            override suspend fun scanResinPopup(): VisionRoiScanResult? = null
            override suspend fun scanRetry(): List<VisionTextBox> = emptyList()
            override suspend fun detectMinimapHeadingOffsetDeg(): Float? = 0f
        }
        val actions = object : VisionActionGateway {
            override fun isAccessibilityReady(): Boolean = true
            override suspend fun collapseOverlayIfExpanded(): Boolean = false
            override suspend fun tapPercent(xPct: Float, yPct: Float) = Unit
            override suspend fun tapButton(button: BotButton) = Unit
            override suspend fun tapExtraButton(button: DomainExtraButton) = Unit
            override suspend fun tapDash() = Unit
            override suspend fun holdButton(button: BotButton, holdMs: Long, chunkMs: Long, shouldContinue: () -> Boolean) = Unit
            override suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean) = Unit
            override suspend fun swipeCameraHorizontalPx(swipePx: Int) = Unit
            override fun inspectBurstReady(slot: Int): Boolean? = true
            override fun onLog(message: String) { logs += message }
            override fun onRunClaimed(completedRuns: Int) = Unit
        }
        val coordinator = VisionDomainCoordinator(engine, vision, actions, pollIntervalMs = 10L)
        val plan = ResinDomainConfig.presetPlan(ResinTeam.MAVUIKA)
        val cfg = DomainFarmConfig(comboOnlyInPlace = true, maxVisionRuns = 2)

        val report = coordinator.runFullAuto(plan, cfg)
        assertEquals(VisionStopOutcome.STOPPED_NO_MEDIA_PROJECTION, report.outcome)
        assertTrue(logs.any { it.contains("Soi Q Tắt / Mắt Tắt") })
    }
}
