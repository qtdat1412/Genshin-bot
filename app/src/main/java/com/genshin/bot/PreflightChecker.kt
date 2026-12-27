package com.genshin.bot

import kotlin.math.hypot

enum class CheckSeverity {
    OK,
    WARNING,
    BLOCKER
}

data class PreflightCheckItem(
    val title: String,
    val detail: String,
    val severity: CheckSeverity
)

data class PreflightInput(
    val hasOverlayPermission: Boolean,
    val hasAccessibilityService: Boolean,
    val hasScreenCapture: Boolean,
    val isIgnoringBatteryOptimizations: Boolean,
    val buttonCoords: Map<BotButton, Pair<Float, Float>>,
    val requiresBurstDetection: Boolean = false
)

data class PreflightReport(
    val items: List<PreflightCheckItem>
) {
    val blockerCount: Int get() = items.count { it.severity == CheckSeverity.BLOCKER }
    val warningCount: Int get() = items.count { it.severity == CheckSeverity.WARNING }
    val canStart: Boolean get() = blockerCount == 0
    val hasWarnings: Boolean get() = warningCount > 0

    fun summaryLine(): String = when {
        blockerCount > 0 -> "Chưa thể chạy: thiếu $blockerCount mục bắt buộc"
        warningCount > 0 -> "Sẵn sàng (có $warningCount cảnh báo treo dài)"
        else -> "Kiểm tra đạt 100% — sẵn sàng treo máy"
    }

    fun formatDetail(): String = buildString {
        appendLine(summaryLine())
        items.forEach { item ->
            val icon = when (item.severity) {
                CheckSeverity.OK -> "[Đạt]"
                CheckSeverity.WARNING -> "[Cảnh báo]"
                CheckSeverity.BLOCKER -> "[Thiếu]"
            }
            appendLine("$icon ${item.title}: ${item.detail}")
        }
    }.trimEnd()
}

/**
 * Kiểm tra nhanh 1 chạm trước khi chạy (Pre-flight Self-Check):
 * quyền Hiển thị nổi, Trợ năng, Soi màu nút Q, tọa độ 9 nút và tối ưu hóa pin.
 */
object PreflightChecker {
    private const val MIN_BUTTON_SEPARATION_PCT = 0.015f

    fun evaluate(input: PreflightInput): PreflightReport {
        val items = mutableListOf<PreflightCheckItem>()

        // 1. Quyền hiển thị nổi
        items.add(
            if (input.hasOverlayPermission) {
                PreflightCheckItem("Hiển thị nổi", "Đã cấp quyền", CheckSeverity.OK)
            } else {
                PreflightCheckItem("Hiển thị nổi", "Chưa cấp — bật mục 1 trong Cài đặt", CheckSeverity.BLOCKER)
            }
        )

        // 2. Dịch vụ Trợ năng
        items.add(
            if (input.hasAccessibilityService) {
                PreflightCheckItem("Dịch vụ Trợ năng", "Đang kết nối", CheckSeverity.OK)
            } else {
                PreflightCheckItem("Dịch vụ Trợ năng", "Chưa bật — bật mục 2 trong Cài đặt", CheckSeverity.BLOCKER)
            }
        )

        // 3. Soi màu nút Q (MediaProjection)
        items.add(
            when {
                input.hasScreenCapture ->
                    PreflightCheckItem("Soi màu nút Q", "Đang hoạt động", CheckSeverity.OK)
                input.requiresBurstDetection ->
                    PreflightCheckItem("Soi màu nút Q", "Đang tắt (nên bật khi đánh Bí cảnh)", CheckSeverity.WARNING)
                else ->
                    PreflightCheckItem("Soi màu nút Q", "Không bắt buộc cho chế độ hiện tại", CheckSeverity.OK)
            }
        )

        // 4. Tọa độ 9 nút
        items.add(evaluateButtonCoords(input.buttonCoords))

        // 5. Tối ưu hóa pin (tránh bị hệ điều hành giết ngầm khi treo 6-8 tiếng)
        items.add(
            if (input.isIgnoringBatteryOptimizations) {
                PreflightCheckItem("Tối ưu hóa pin", "Đã tắt giới hạn pin nền", CheckSeverity.OK)
            } else {
                PreflightCheckItem("Tối ưu hóa pin", "Chưa bỏ giới hạn — nên chọn Không hạn chế để treo 6-8 tiếng", CheckSeverity.WARNING)
            }
        )

        return PreflightReport(items)
    }

    private fun evaluateButtonCoords(coords: Map<BotButton, Pair<Float, Float>>): PreflightCheckItem {
        val missingOrInvalid = mutableListOf<String>()
        val validPoints = mutableListOf<Pair<BotButton, Pair<Float, Float>>>()

        for (btn in BotButton.entries) {
            val pair = coords[btn]
            if (pair == null || !pair.first.isFinite() || !pair.second.isFinite() ||
                pair.first !in ButtonCoordsStore.MIN_PCT..ButtonCoordsStore.MAX_PCT ||
                pair.second !in ButtonCoordsStore.MIN_PCT..ButtonCoordsStore.MAX_PCT
            ) {
                missingOrInvalid.add(btn.shortLabel)
            } else {
                validPoints.add(btn to pair)
            }
        }

        if (missingOrInvalid.isNotEmpty()) {
            return PreflightCheckItem(
                "Tọa độ 9 nút",
                "Lỗi ${missingOrInvalid.size} nút (${missingOrInvalid.joinToString(", ")})",
                CheckSeverity.BLOCKER
            )
        }

        val overlapping = mutableListOf<String>()
        for (i in validPoints.indices) {
            for (j in i + 1 until validPoints.size) {
                val (b1, p1) = validPoints[i]
                val (b2, p2) = validPoints[j]
                val dist = hypot((p1.first - p2.first).toDouble(), (p1.second - p2.second).toDouble()).toFloat()
                if (dist < MIN_BUTTON_SEPARATION_PCT) {
                    overlapping.add("${b1.shortLabel}/${b2.shortLabel}")
                }
            }
        }

        if (overlapping.isNotEmpty()) {
            return PreflightCheckItem(
                "Tọa độ 9 nút",
                "Có nút đặt quá sát nhau (${overlapping.joinToString(", ")}) — nên căn lại",
                CheckSeverity.WARNING
            )
        }

        return PreflightCheckItem("Tọa độ 9 nút", "Đủ 9/9 nút trong vùng an toàn", CheckSeverity.OK)
    }
}
