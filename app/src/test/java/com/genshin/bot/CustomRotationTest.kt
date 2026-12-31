package com.genshin.bot

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomRotationTest {

    private class FakePrefs(private val map: MutableMap<String, Any?> = mutableMapOf()) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String?, defValue: String?): String? =
            if (map.containsKey(key)) map[key] as String? else defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    @Test
    fun createEditReorderRemoveAndClampSteps_enforcesBounds() {
        var list = emptyList<CustomRotation>()
        val created = CustomRotationStore.newRotation(list)
        assertEquals("c1", created.id)
        assertTrue(created.isValid)
        assertEquals(3, created.steps.size)

        // Sửa bước với tham số vượt ngưỡng -> tự kẹp biên hợp lệ
        val edited = created
            .withStepReplaced(0, RotationStep(slot = 99, kind = RotationActionKind.HOLD_E, param = 99_999))
            .withStepReplaced(1, RotationStep(slot = -2, kind = RotationActionKind.ATTACK_N, param = 0))
            .withStepAdded(RotationStep(slot = 3, kind = RotationActionKind.DASH, param = 10))
            .withStepAdded(RotationStep(slot = 2, kind = RotationActionKind.WAIT, param = 25_000))

        assertEquals(4, edited.steps[0].slot)
        assertEquals(RotationActionKind.HOLD_E.maxParam, edited.steps[0].param)
        assertEquals(1, edited.steps[1].slot)
        assertEquals(RotationActionKind.ATTACK_N.minParam, edited.steps[1].param)
        assertEquals(RotationActionKind.DASH.minParam, edited.steps[3].param)
        assertEquals(RotationActionKind.WAIT.maxParam, edited.steps[4].param)

        // Đổi thứ tự bước
        val moved = edited.withStepMoved(0, 1)
        assertEquals(RotationActionKind.ATTACK_N, moved.steps[0].kind)
        assertEquals(RotationActionKind.HOLD_E, moved.steps[1].kind)
        // Kẹp biên khi di chuyển ngoài phạm vi
        assertEquals(moved, moved.withStepMoved(0, -1))
        assertEquals(moved, moved.withStepMoved(moved.steps.lastIndex, 1))

        // Xóa bước: không bao giờ xóa rỗng dưới MIN_STEPS = 1
        var shrinking = moved
        repeat(10) { shrinking = shrinking.withStepRemoved(0) }
        assertEquals(CustomRotationStore.MIN_STEPS, shrinking.steps.size)

        // Không vượt quá MAX_STEPS = 40
        var growing = shrinking
        repeat(50) { growing = growing.withStepAdded() }
        assertEquals(CustomRotationStore.MAX_STEPS, growing.steps.size)

        // Lưu/cập nhật/nhân bản/xóa trong danh sách
        list = CustomRotationStore.upsert(list, edited)
        assertEquals(1, list.size)
        list = CustomRotationStore.duplicate(list, edited.id)
        assertEquals(2, list.size)
        assertEquals("c2", list[1].id)
        assertEquals(edited.steps, list[1].steps)

        list = CustomRotationStore.delete(list, "c1")
        assertEquals(1, list.size)
        assertEquals("c2", list.first().id)
    }

    @Test
    fun cloneFromBuiltInPresets_producesValidRunnableRotations() {
        var list = emptyList<CustomRotation>()
        val mavClone = CustomRotationStore.fromPreset(list, ResinTeam.MAVUIKA)
        list = CustomRotationStore.upsert(list, mavClone)
        val mavClone2 = CustomRotationStore.fromPreset(list, ResinTeam.MAVUIKA)
        list = CustomRotationStore.upsert(list, mavClone2)
        val flinsClone = CustomRotationStore.fromPreset(list, ResinTeam.FLINS)
        list = CustomRotationStore.upsert(list, flinsClone)

        assertEquals(3, list.size)
        assertTrue(mavClone.name != mavClone2.name)
        for (rot in list) {
            assertTrue(rot.isValid)
            val actions = RotationCompiler.compile(rot)
            assertTrue(actions.isNotEmpty())
            assertTrue(RotationCompiler.estimatedDurationMs(rot) >= 8_000L)
        }
    }

    @Test
    fun encodeDecodeRoundTrip_andCorruptedDataRecovery() {
        val r1 = CustomRotation(
            id = "c1",
            name = "  Hyperbloom\t\nTeam  VeryLongNameExceedingLimit ",
            steps = listOf(
                RotationStep(1, RotationActionKind.TAP_E, 500),
                RotationStep(2, RotationActionKind.HOLD_E, 1100),
                RotationStep(3, RotationActionKind.BURST_Q, 1700),
                RotationStep(4, RotationActionKind.DASH, 300),
                RotationStep(1, RotationActionKind.ATTACK_N, 4),
                RotationStep(1, RotationActionKind.WAIT, 600)
            )
        )
        val encoded = CustomRotationStore.encode(listOf(r1))
        val decoded = CustomRotationStore.decode(encoded)
        assertEquals(1, decoded.size)
        assertEquals("c1", decoded[0].id)
        assertTrue(decoded[0].name.length <= CustomRotationStore.MAX_NAME_LEN)
        assertFalse(decoded[0].name.contains('\t'))
        assertEquals(r1.steps, decoded[0].steps)

        // Dữ liệu hỏng hoàn toàn -> trả về rỗng an toàn
        assertTrue(CustomRotationStore.decode(null).isEmpty())
        assertTrue(CustomRotationStore.decode("").isEmpty())
        assertTrue(CustomRotationStore.decode("corrupt_header\nc1\tTest\t1:E:500").isEmpty())
        assertTrue(CustomRotationStore.decode("v1\nBAD_ID!\tTest\t1:E:500").isEmpty())
        assertTrue(CustomRotationStore.decode("v1\nc1\tTest\t9:E:500,1:UNKNOWN:100").isEmpty())

        // Trộn dòng hỏng + dòng tốt + trùng ID + tham số vượt trần -> giữ lại dòng tốt và tự kẹp tham số
        val mixed = "v1\n" +
            "badline\n" +
            "c1\tGood\t1:E:50,2:Q:99999,9:E:400,3:N:5\n" +
            "c1\tDuplicateId\t1:E:500"
        val recovered = CustomRotationStore.decode(mixed)
        assertEquals(1, recovered.size)
        assertEquals("Good", recovered[0].name)
        assertEquals(3, recovered[0].steps.size)
        assertEquals(RotationActionKind.TAP_E.minParam, recovered[0].steps[0].param)
        assertEquals(RotationActionKind.BURST_Q.maxParam, recovered[0].steps[1].param)
        assertEquals(5, recovered[0].steps[2].param)

        // SharedPreferences bị sai kiểu dữ liệu (Int thay vì String) -> không crash
        val badPrefs = FakePrefs(mutableMapOf(CustomRotationStore.KEY_ROTATIONS to 12345))
        assertTrue(CustomRotationStore.load(badPrefs).isEmpty())
    }

    @Test
    fun compiler_tracksDynamicPartySlotsAccuratelyAndAlwaysReturnsToSlot1() {
        val rot = CustomRotation(
            id = "c1",
            name = "Test Cycle",
            steps = listOf(
                RotationStep(1, RotationActionKind.TAP_E, 500),
                RotationStep(2, RotationActionKind.HOLD_E, 900),
                RotationStep(4, RotationActionKind.BURST_Q, 1600),
                RotationStep(3, RotationActionKind.DASH, 350),
                RotationStep(3, RotationActionKind.WAIT, 400),
                RotationStep(2, RotationActionKind.ATTACK_N, 2)
            )
        )
        val compiled = RotationCompiler.compile(rot)

        // Mô phỏng cơ chế 3 nút S1..S3 của Genshin qua nhiều chu kỳ liên tiếp
        var active = 1
        for (cycle in 1..3) {
            for (action in compiled) {
                active = ResinDomainConfig.nextActiveSlot(active, action.button)
                assertEquals("Chu kỳ $cycle bước ${action.name} sai slot", active, action.slot)
            }
            // Cuối mỗi chu kỳ bắt buộc quay về nhân vật #1 để chu kỳ kế không lệch đội hình
            assertEquals(1, active)
        }

        assertTrue(compiled.any { it.type == ResinActionType.HOLD && it.holdMs == 900L })
        assertTrue(compiled.any { it.button == BotButton.BURST_Q && it.type == ResinActionType.TAP && it.slot == 4 })
        assertTrue(compiled.any { it.type == ResinActionType.DASH && it.slot == 3 })
        assertTrue(compiled.any { it.type == ResinActionType.WAIT && it.jitterMs == 0L })
        assertEquals(2, compiled.count { it.name.startsWith("NV2 Đánh") })

        // Kiểm tra cả 2 preset gốc cũng được gắn đúng slot 1..4 cho từng bước Q bấm thẳng
        val mavPlan = ResinDomainConfig.presetPlan(ResinTeam.MAVUIKA)
        assertEquals(3, mavPlan.steps.first { it.name == "Bennett Q" }.slot)
        assertEquals(4, mavPlan.steps.first { it.name == "Citlali Q" }.slot)
        assertEquals(1, mavPlan.steps.first { it.name == "Mavuika Q" }.slot)
        val flinsPlan = ResinDomainConfig.presetPlan(ResinTeam.FLINS)
        assertEquals(4, flinsPlan.steps.first { it.name == "Aino Q" }.slot)
        assertEquals(3, flinsPlan.steps.first { it.name == "Sucrose Q" }.slot)
        assertEquals(1, flinsPlan.steps.first { it.name == "Flins Q1" }.slot)

        assertNull(ResinDomainConfig.slotButtonFor(1, 1))
        assertNull(ResinDomainConfig.slotButtonFor(1, 5))
        assertNotNull(ResinDomainConfig.slotButtonFor(1, 4))
    }
}
