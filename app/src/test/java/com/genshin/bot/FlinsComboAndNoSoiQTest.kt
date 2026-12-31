package com.genshin.bot

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.ContinuationInterceptor

class FlinsComboAndNoSoiQTest {

    @Test
    fun flinsPreset_executes100PercentChain_withSwapCooldownAtLeast1000ms_andZeroSoiQ() = runBlocking {
        val singleThread = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val plan = ResinDomainConfig.presetPlan(ResinTeam.FLINS)

        // Xác nhận toàn bộ preset Flins không còn bước CHECK_BURST_Q (Soi Q đã xóa sạch)
        assertTrue(plan.steps.none { it.type == ResinActionType.CHECK_BURST_Q })

        // Kiểm tra thông số cụm Aino: đổi (290ms) -> E (780ms) -> Q (450ms) cùng nhóm nguyên tử
        val ainoSwitch = plan.steps.first { it.name == "Sang Aino" }
        val ainoE = plan.steps.first { it.name == "Aino E" }
        val ainoQ = plan.steps.first { it.name == "Aino Q" }
        assertTrue(ainoSwitch.delayMs in MobilePartySlotMapper.MIN_SWAP_SETTLE_MS..MobilePartySlotMapper.MAX_SWAP_SETTLE_MS)
        assertEquals(780L, ainoE.delayMs)
        assertEquals(450L, ainoQ.delayMs)
        assertEquals(ResinDomainConfig.ATOMIC_GROUP_AINO_EQ, ainoSwitch.atomicGroupId)
        assertEquals(ResinDomainConfig.ATOMIC_GROUP_AINO_EQ, ainoE.atomicGroupId)
        assertEquals(ResinDomainConfig.ATOMIC_GROUP_AINO_EQ, ainoQ.atomicGroupId)

        val engine = ComboExecutionEngine(BotSessionController())
        var fakeClockMs = 10_000L
        val switchTimestamps = mutableListOf<Long>()
        val executedEvents = mutableListOf<String>()
        val logs = mutableListOf<String>()
        val soiQCalls = AtomicInteger(0)
        var finishedFullRotation = false

        val vision = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady() = true
            override fun screenWidthPx() = 2400
            override suspend fun matchTemplate(slot: VisionTemplateSlot): TemplateMatchResult? {
                if (slot != VisionTemplateSlot.DOMAIN_COMPLETE) return null
                return if (finishedFullRotation) {
                    TemplateMatchResult(slot, 0.92f, slot.defaultThreshold, true, 0.5f, 0.2f, DomainVisionRois.TOP_BANNER)
                } else null
            }
        }

        val actions = object : VisionActionGateway {
            override fun isAccessibilityReady() = true
            override suspend fun collapseOverlayIfExpanded() = false
            override suspend fun tapPercent(xPct: Float, yPct: Float) = Unit
            override suspend fun tapButton(button: BotButton) {
                val activeBefore = engine.activeSlot
                if (MobilePartySlotMapper.isSwitchButton(button)) {
                    switchTimestamps.add(fakeClockMs)
                    val target = MobilePartySlotMapper.nextActiveSlot(activeBefore, button)
                    executedEvents.add("SW:$activeBefore->$target:${button.name}")
                } else {
                    executedEvents.add("S$activeBefore:${button.name}")
                    if (executedEvents.count { it == "S1:ATTACK" } >= 7) {
                        finishedFullRotation = true
                    }
                }
            }
            override suspend fun tapExtraButton(button: DomainExtraButton) = Unit
            override suspend fun tapDash() = Unit
            override suspend fun holdButton(b: BotButton, h: Long, c: Long, s: () -> Boolean) = Unit
            override suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean) = Unit
            override suspend fun swipeCameraHorizontalPx(swipePx: Int) = Unit
            override fun inspectBurstReady(slot: Int): Boolean {
                soiQCalls.incrementAndGet()
                return false
            }
            override fun onLog(message: String) {
                logs.add(message)
            }
            override fun onRunClaimed(completedRuns: Int) = Unit
        }

        val coordinator = VisionDomainCoordinator(
            comboEngine = engine,
            vision = vision,
            actions = actions,
            pollIntervalMs = 150L,
            watcherDispatcher = singleThread,
            delayFn = { ms ->
                fakeClockMs += ms
                yield()
            },
            combatPollIntervalMs = 200L
        )
        val cfg = DomainFarmConfig.DEFAULT.copy(switchDelayOffsetMs = 0L)
        val cleared = coordinator.runCombatWithParallelWatcher(plan, cfg) { fakeClockMs }

        assertNotNull(cleared)
        assertEquals("Soi Q tuyệt đối không được gọi trong trận", 0, soiQCalls.get())

        // Kiểm tra đủ 100% chuỗi Ineffa E -> Aino E -> Q -> Sucrose E -> Q -> Flins E1 + 3NA + Q1 + E2 + 2NA + Q2 + 2NA
        val expectedOrder = listOf(
            "SW:1->2:SLOT_1", "S2:SKILL_E",
            "SW:2->4:SLOT_3", "S4:SKILL_E", "S4:BURST_Q",
            "SW:4->3:SLOT_3", "S3:SKILL_E", "S3:BURST_Q",
            "SW:3->1:SLOT_1",
            "S1:SKILL_E", "S1:ATTACK", "S1:ATTACK", "S1:ATTACK", "S1:BURST_Q",
            "S1:SKILL_E", "S1:ATTACK", "S1:ATTACK", "S1:BURST_Q",
            "S1:ATTACK", "S1:ATTACK"
        )
        assertEquals(expectedOrder, executedEvents.take(expectedOrder.size))

        // Khoảng cách giữa mọi cặp đổi nhân vật liên tiếp phải >= 1000ms chuẩn Mobile swap cooldown
        assertTrue("Phải có ít nhất 4 lần đổi nhân vật", switchTimestamps.size >= 4)
        for (i in 1 until switchTimestamps.size) {
            val gap = switchTimestamps[i] - switchTimestamps[i - 1]
            assertTrue(
                "Khoảng cách giữa swap #${i - 1} và #$i chỉ có ${gap}ms (< 1000ms)",
                gap >= MobilePartySlotMapper.MOBILE_SWAP_COOLDOWN_MS
            )
        }

        // Mini-log phải ghi rõ Slot -> nút dự bị số mấy -> E/Q
        assertTrue(
            "Mini-log phải ghi rõ đổi sang Aino (Dự bị #3, UI_3, E -> Q): $logs",
            logs.any { it.contains("Slot 2 -> 4") && it.contains("Dự bị #3") && it.contains("UI_3") && it.contains("Aino") }
        )
    }

    @Test
    fun visionV2CompleteMidAinoBlock_neverCutsBetweenAinoEAndAinoQ() = runBlocking {
        val singleThread = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val plan = ResinDomainConfig.presetPlan(ResinTeam.FLINS)
        val engine = ComboExecutionEngine(BotSessionController())
        var fakeClockMs = 5_000L
        var ainoEFired = false
        val executed = mutableListOf<String>()

        val vision = object : VisionPerceptionGateway {
            override fun isMediaProjectionReady() = true
            override fun screenWidthPx() = 2400
            override suspend fun matchTemplate(slot: VisionTemplateSlot): TemplateMatchResult? {
                if (slot != VisionTemplateSlot.DOMAIN_COMPLETE) return null
                // Ngay khi Aino vừa bấm E (chưa kịp bấm Q), Vision v2 báo hoàn thành liên tiếp!
                return if (ainoEFired) {
                    TemplateMatchResult(slot, 0.93f, slot.defaultThreshold, true, 0.5f, 0.2f, DomainVisionRois.TOP_BANNER)
                } else null
            }
        }

        val actions = object : VisionActionGateway {
            override fun isAccessibilityReady() = true
            override suspend fun collapseOverlayIfExpanded() = false
            override suspend fun tapPercent(xPct: Float, yPct: Float) = Unit
            override suspend fun tapButton(button: BotButton) {
                val activeBefore = engine.activeSlot
                if (MobilePartySlotMapper.isSwitchButton(button)) {
                    val target = MobilePartySlotMapper.nextActiveSlot(activeBefore, button)
                    executed.add("SW:$activeBefore->$target")
                } else {
                    executed.add("S$activeBefore:${button.name}")
                    if (activeBefore == 4 && button == BotButton.SKILL_E) {
                        ainoEFired = true
                    }
                }
            }
            override suspend fun tapExtraButton(button: DomainExtraButton) = Unit
            override suspend fun tapDash() = Unit
            override suspend fun holdButton(b: BotButton, h: Long, c: Long, s: () -> Boolean) = Unit
            override suspend fun pushJoystickUntil(maxHoldMs: Long, shouldContinue: () -> Boolean) = Unit
            override suspend fun swipeCameraHorizontalPx(swipePx: Int) = Unit
            override fun inspectBurstReady(slot: Int) = true
            override fun onLog(message: String) = Unit
            override fun onRunClaimed(completedRuns: Int) = Unit
        }

        val coordinator = VisionDomainCoordinator(
            comboEngine = engine,
            vision = vision,
            actions = actions,
            pollIntervalMs = 50L,
            watcherDispatcher = singleThread,
            delayFn = { ms ->
                fakeClockMs += ms
                yield()
            },
            combatPollIntervalMs = 50L
        )

        val cleared = coordinator.runCombatWithParallelWatcher(plan, DomainFarmConfig.DEFAULT) { fakeClockMs }
        assertNotNull(cleared)
        assertTrue(engine.combatCompleteDetected)
        assertTrue("Aino E phải được bấm", executed.contains("S4:SKILL_E"))
        assertTrue("TUYỆT ĐỐI không cắt giữa cụm Aino E -> Q: $executed", executed.contains("S4:BURST_Q"))
        assertFalse("Sau khi xong cụm nguyên tử Aino phải dừng sạch, không đổi sang Sucrose: $executed", executed.contains("SW:4->3"))
        assertEquals(4, engine.activeSlot)
    }

    @Test
    fun legacyBackupJsonContainingSoiQFields_restoresSafelyWithoutCrash_andPersistsSwitchOffset() {
        val legacyJson = """
            {
              "schemaVersion": 1,
              "selectedTeam": "FLINS",
              "domainFarm": {
                "claimMode": "condensed",
                "visionModeEnabled": true,
                "maxVisionRuns": 8,
                "bypassBurstColorCheck": false,
                "flinsSlotMapping": "1,2,3,4"
              },
              "burstThresholds": {
                "minColoredSat": 0.42,
                "minColoredVal": 0.55
              },
              "learnedQSamples": [
                {
                  "centerHue": 24.0, "centerSat": 0.85, "centerVal": 0.92,
                  "ringHue": 26.0, "ringSat": 0.80, "ringVal": 0.90,
                  "red": 245, "green": 110, "blue": 32
                },
                null,
                null,
                null
              ]
            }
        """.trimIndent()

        val parsed = ConfigBackupManager.importFromJson(legacyJson)
        assertTrue("Backup JSON cũ chứa trường Soi Q phải khôi phục không lỗi", parsed is ConfigImportResult.Success)
        val snap = (parsed as ConfigImportResult.Success).snapshot
        assertEquals(ResinTeam.FLINS, snap.selectedTeam)
        assertEquals(DomainClaimMode.CONDENSED, snap.domainFarm.claimMode)
        assertEquals(8, snap.domainFarm.maxVisionRuns)
        assertTrue("Sau khi xóa Soi Q, domainFarm luôn bật bypassBurstColorCheck=true", snap.domainFarm.bypassBurstColorCheck)
        assertEquals(0L, snap.domainFarm.switchDelayOffsetMs)

        // Kiểm tra round-trip switchDelayOffsetMs trong dải -100..+400ms và kẹp biên an toàn
        val exported = ConfigBackupManager.exportToJson(
            snap.copy(domainFarm = snap.domainFarm.copy(switchDelayOffsetMs = 140L))
        )
        val reimported = ConfigBackupManager.importFromJson(exported) as ConfigImportResult.Success
        assertEquals(140L, reimported.snapshot.domainFarm.switchDelayOffsetMs)
        assertEquals(-100L, MobilePartySlotMapper.clampSwapOffsetMs(-999L))
        assertEquals(400L, MobilePartySlotMapper.clampSwapOffsetMs(999L))
        assertEquals(390L, MobilePartySlotMapper.computeEffectiveSwapSettleMs(290L, 100L))
    }
}
