package com.genshin.bot

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale

data class BotConfigSnapshot(
    val schemaVersion: Int = BotConfigBackup.CURRENT_SCHEMA_VERSION,
    val selectedTeam: ResinTeam? = null,
    val panelAlpha: Int = OverlayPrefsState.DEFAULT_PANEL_ALPHA,
    val autoStop: AutoStopConfig = AutoStopConfig(),
    val buttons: Map<BotButton, Pair<Float, Float>> = BotButton.entries.associateWith { it.defaultX to it.defaultY },
    val burstThresholds: BurstThresholds = BurstThresholds.DEFAULT,
    val humanizedInputEnabled: Boolean = true,
    val thermalBattery: ThermalBatteryConfig = ThermalBatteryConfig.DEFAULT,
    val resinBudget: ResinBudgetConfig = ResinBudgetConfig.DEFAULT,
    val emergencyKey: EmergencyKeyConfig = EmergencyKeyConfig.DEFAULT
)

sealed class ConfigImportResult {
    data class Success(
        val snapshot: BotConfigSnapshot,
        val warnings: List<String> = emptyList()
    ) : ConfigImportResult()

    data class Failure(val errorMessage: String) : ConfigImportResult()
}

object BurstThresholdsStore {
    private const val PREFS_NAME = "genshin_bot_burst_thresholds"
    const val MIN_THRESHOLD = 0.01f
    const val MAX_THRESHOLD = 1.0f

    @Volatile
    private var cached: BurstThresholds? = null

    fun clearCache() {
        cached = null
    }

    fun sanitize(raw: BurstThresholds): BurstThresholds {
        fun clamp(v: Float, def: Float): Float =
            if (v.isFinite()) v.coerceIn(MIN_THRESHOLD, MAX_THRESHOLD) else def

        val d = BurstThresholds.DEFAULT
        return BurstThresholds(
            minColoredSat = clamp(raw.minColoredSat, d.minColoredSat),
            minColoredVal = clamp(raw.minColoredVal, d.minColoredVal),
            minGlowSat = clamp(raw.minGlowSat, d.minGlowSat),
            minGlowVal = clamp(raw.minGlowVal, d.minGlowVal),
            minGlowRingVal = clamp(raw.minGlowRingVal, d.minGlowRingVal),
            minBrightCoreVal = clamp(raw.minBrightCoreVal, d.minBrightCoreVal),
            minBrightRingVal = clamp(raw.minBrightRingVal, d.minBrightRingVal),
            minBrightMinSat = clamp(raw.minBrightMinSat, d.minBrightMinSat)
        )
    }

    fun readFrom(prefs: SharedPreferences): BurstThresholds {
        val d = BurstThresholds.DEFAULT
        return sanitize(
            BurstThresholds(
                minColoredSat = SafePrefs.getFloatSafe(prefs, "minColoredSat", d.minColoredSat),
                minColoredVal = SafePrefs.getFloatSafe(prefs, "minColoredVal", d.minColoredVal),
                minGlowSat = SafePrefs.getFloatSafe(prefs, "minGlowSat", d.minGlowSat),
                minGlowVal = SafePrefs.getFloatSafe(prefs, "minGlowVal", d.minGlowVal),
                minGlowRingVal = SafePrefs.getFloatSafe(prefs, "minGlowRingVal", d.minGlowRingVal),
                minBrightCoreVal = SafePrefs.getFloatSafe(prefs, "minBrightCoreVal", d.minBrightCoreVal),
                minBrightRingVal = SafePrefs.getFloatSafe(prefs, "minBrightRingVal", d.minBrightRingVal),
                minBrightMinSat = SafePrefs.getFloatSafe(prefs, "minBrightMinSat", d.minBrightMinSat)
            )
        )
    }

    fun get(context: Context): BurstThresholds {
        cached?.let { return it }
        val loaded = runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            readFrom(prefs)
        }.getOrDefault(BurstThresholds.DEFAULT)
        cached = loaded
        return loaded
    }

    fun save(context: Context, thresholds: BurstThresholds) {
        val clean = sanitize(thresholds)
        cached = clean
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putFloat("minColoredSat", clean.minColoredSat)
                .putFloat("minColoredVal", clean.minColoredVal)
                .putFloat("minGlowSat", clean.minGlowSat)
                .putFloat("minGlowVal", clean.minGlowVal)
                .putFloat("minGlowRingVal", clean.minGlowRingVal)
                .putFloat("minBrightCoreVal", clean.minBrightCoreVal)
                .putFloat("minBrightRingVal", clean.minBrightRingVal)
                .putFloat("minBrightMinSat", clean.minBrightMinSat)
                .apply()
        }
    }

    fun reset(context: Context) {
        cached = BurstThresholds.DEFAULT
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply()
        }
    }
}

/**
 * Sao lưu & khôi phục cấu hình GenshinBot dưới dạng chuỗi JSON thuần Kotlin
 * (không phụ thuộc org.json stub của Android, an toàn với R8 và chạy tốt trên JVM JUnit).
 */
object BotConfigBackup {
    const val CURRENT_SCHEMA_VERSION = 1
    const val MAX_SUPPORTED_SCHEMA_VERSION = 1
    private const val MAX_JSON_LENGTH = 32_768
    private const val PREFS_OVERLAY = "genshin_bot_assets"

    fun captureFromContext(context: Context): BotConfigSnapshot {
        val overlayPrefs = context.getSharedPreferences(PREFS_OVERLAY, Context.MODE_PRIVATE)
        val overlayState = OverlayPrefsStore.load(overlayPrefs)
        return BotConfigSnapshot(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            selectedTeam = overlayState.selectedResinTeam,
            panelAlpha = overlayState.panelAlpha,
            autoStop = overlayState.autoStopConfig,
            buttons = ButtonCoordsStore.getAll(context),
            burstThresholds = BurstThresholdsStore.get(context),
            humanizedInputEnabled = overlayState.humanizedInputEnabled,
            thermalBattery = overlayState.thermalBatteryConfig,
            resinBudget = overlayState.resinBudgetConfig,
            emergencyKey = overlayState.emergencyKeyConfig
        )
    }

    fun applyToContext(context: Context, snapshot: BotConfigSnapshot) {
        ButtonCoordsStore.saveAll(context, snapshot.buttons)
        BurstThresholdsStore.save(context, snapshot.burstThresholds)
        val cleanThermal = snapshot.thermalBattery.sanitized()
        val cleanResin = snapshot.resinBudget.sanitized()
        runCatching {
            context.getSharedPreferences(PREFS_OVERLAY, Context.MODE_PRIVATE)
                .edit()
                .putInt(
                    OverlayPrefsStore.KEY_PANEL_ALPHA,
                    snapshot.panelAlpha.coerceIn(
                        OverlayPrefsState.MIN_PANEL_ALPHA,
                        OverlayPrefsState.MAX_PANEL_ALPHA
                    )
                )
                .putInt(
                    OverlayPrefsStore.KEY_AUTO_STOP_LOOPS,
                    snapshot.autoStop.safeMaxLoops.coerceIn(0, OverlayPrefsState.MAX_AUTO_STOP_LOOPS)
                )
                .putInt(
                    OverlayPrefsStore.KEY_AUTO_STOP_MINUTES,
                    snapshot.autoStop.safeMaxMinutes.coerceIn(0, OverlayPrefsState.MAX_AUTO_STOP_MINUTES)
                )
                .putString(OverlayPrefsStore.KEY_RESIN_TEAM, snapshot.selectedTeam?.name ?: "")
                .putBoolean(OverlayPrefsStore.KEY_HUMANIZED_INPUT, snapshot.humanizedInputEnabled)
                .putBoolean(OverlayPrefsStore.KEY_THERMAL_ENABLED, cleanThermal.enabled)
                .putFloat(OverlayPrefsStore.KEY_THERMAL_MAX_TEMP, cleanThermal.maxTempCelsius)
                .putInt(OverlayPrefsStore.KEY_THERMAL_MIN_BATTERY, cleanThermal.minBatteryPercent)
                .putBoolean(OverlayPrefsStore.KEY_RESIN_BUDGET_ENABLED, cleanResin.enabled)
                .putString(OverlayPrefsStore.KEY_RESIN_COST_MODE, cleanResin.costMode.name)
                .putInt(OverlayPrefsStore.KEY_RESIN_AVAILABLE, cleanResin.safeAvailableResin)
                .putBoolean(OverlayPrefsStore.KEY_VOL_DOWN_ENABLED, snapshot.emergencyKey.enabled)
                .putString(OverlayPrefsStore.KEY_VOL_DOWN_ACTION, snapshot.emergencyKey.action.name)
                .apply()
        }
    }

    fun exportJson(snapshot: BotConfigSnapshot): String {
        val cleanButtons = BotButton.entries.associateWith { btn ->
            val raw = snapshot.buttons[btn] ?: (btn.defaultX to btn.defaultY)
            ButtonCoordsStore.normalizeCoord(raw.first, raw.second, btn.defaultX, btn.defaultY)
        }
        val cleanThresholds = BurstThresholdsStore.sanitize(snapshot.burstThresholds)
        val cleanAlpha = snapshot.panelAlpha.coerceIn(
            OverlayPrefsState.MIN_PANEL_ALPHA,
            OverlayPrefsState.MAX_PANEL_ALPHA
        )
        val cleanLoops = snapshot.autoStop.safeMaxLoops.coerceIn(0, OverlayPrefsState.MAX_AUTO_STOP_LOOPS)
        val cleanMins = snapshot.autoStop.safeMaxMinutes.coerceIn(0, OverlayPrefsState.MAX_AUTO_STOP_MINUTES)
        val cleanThermal = snapshot.thermalBattery.sanitized()
        val cleanResin = snapshot.resinBudget.sanitized()
        val cleanKey = snapshot.emergencyKey

        fun fmt(v: Float): String = String.format(Locale.US, "%.4f", v)

        return buildString {
            appendLine("{")
            appendLine("  \"schemaVersion\": $CURRENT_SCHEMA_VERSION,")
            appendLine("  \"selectedTeam\": ${if (snapshot.selectedTeam != null) "\"${snapshot.selectedTeam.name}\"" else "null"},")
            appendLine("  \"panelAlpha\": $cleanAlpha,")
            appendLine("  \"humanizedInputEnabled\": ${snapshot.humanizedInputEnabled},")
            appendLine("  \"autoStop\": {")
            appendLine("    \"maxLoops\": $cleanLoops,")
            appendLine("    \"maxMinutes\": $cleanMins")
            appendLine("  },")
            appendLine("  \"thermalBattery\": {")
            appendLine("    \"enabled\": ${cleanThermal.enabled},")
            appendLine("    \"maxTempCelsius\": ${String.format(Locale.US, "%.1f", cleanThermal.maxTempCelsius)},")
            appendLine("    \"minBatteryPercent\": ${cleanThermal.minBatteryPercent}")
            appendLine("  },")
            appendLine("  \"resinBudget\": {")
            appendLine("    \"enabled\": ${cleanResin.enabled},")
            appendLine("    \"costMode\": \"${cleanResin.costMode.name}\",")
            appendLine("    \"availableResin\": ${cleanResin.safeAvailableResin}")
            appendLine("  },")
            appendLine("  \"emergencyKey\": {")
            appendLine("    \"enabled\": ${cleanKey.enabled},")
            appendLine("    \"action\": \"${cleanKey.action.name}\"")
            appendLine("  },")
            appendLine("  \"buttons\": {")
            BotButton.entries.forEachIndexed { idx, btn ->
                val (x, y) = cleanButtons.getValue(btn)
                val comma = if (idx < BotButton.entries.lastIndex) "," else ""
                appendLine("    \"${btn.key}\": { \"x\": ${fmt(x)}, \"y\": ${fmt(y)} }$comma")
            }
            appendLine("  },")
            appendLine("  \"burstThresholds\": {")
            appendLine("    \"minColoredSat\": ${fmt(cleanThresholds.minColoredSat)},")
            appendLine("    \"minColoredVal\": ${fmt(cleanThresholds.minColoredVal)},")
            appendLine("    \"minGlowSat\": ${fmt(cleanThresholds.minGlowSat)},")
            appendLine("    \"minGlowVal\": ${fmt(cleanThresholds.minGlowVal)},")
            appendLine("    \"minGlowRingVal\": ${fmt(cleanThresholds.minGlowRingVal)},")
            appendLine("    \"minBrightCoreVal\": ${fmt(cleanThresholds.minBrightCoreVal)},")
            appendLine("    \"minBrightRingVal\": ${fmt(cleanThresholds.minBrightRingVal)},")
            appendLine("    \"minBrightMinSat\": ${fmt(cleanThresholds.minBrightMinSat)}")
            appendLine("  }")
            append("}")
        }
    }

    fun importJson(rawJson: String): ConfigImportResult {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return ConfigImportResult.Failure("Chuỗi cấu hình trống.")
        }
        if (trimmed.length > MAX_JSON_LENGTH) {
            return ConfigImportResult.Failure("Chuỗi JSON quá lớn (tối đa 32KB).")
        }

        val rootAny = try {
            MiniJsonParser(trimmed).parse()
        } catch (e: IllegalArgumentException) {
            return ConfigImportResult.Failure("JSON không hợp lệ: ${e.message ?: "lỗi cú pháp"}")
        }

        @Suppress("UNCHECKED_CAST")
        val root = rootAny as? Map<String, Any?>
            ?: return ConfigImportResult.Failure("Dữ liệu cấu hình phải là một đối tượng JSON {...}.")

        val warnings = mutableListOf<String>()

        // 1. Validate schemaVersion (optional for legacy configs)
        val schemaVersion = when (val sv = root["schemaVersion"]) {
            null -> {
                warnings.add("Thiếu schemaVersion — áp dụng tương thích ngược v1")
                CURRENT_SCHEMA_VERSION
            }
            is Number -> {
                val v = sv.toInt()
                if (v < 1 || v > MAX_SUPPORTED_SCHEMA_VERSION) {
                    return ConfigImportResult.Failure("Phiên bản cấu hình không hỗ trợ (schemaVersion=$v).")
                }
                v
            }
            else -> return ConfigImportResult.Failure("Trường schemaVersion không phải số hợp lệ.")
        }

        val hasRecognizedSection = listOf(
            "buttons",
            "burstThresholds",
            "selectedTeam",
            "autoStop",
            "panelAlpha",
            "humanizedInputEnabled",
            "thermalBattery",
            "resinBudget",
            "emergencyKey"
        ).any { root.containsKey(it) }
        if (!hasRecognizedSection) {
            return ConfigImportResult.Failure("JSON không chứa trường cấu hình GenshinBot nào hợp lệ.")
        }

        // 2. Parse team
        val selectedTeam: ResinTeam? = when (val teamRaw = root["selectedTeam"]) {
            null -> null
            is String -> {
                val t = teamRaw.trim()
                if (t.isEmpty()) {
                    null
                } else {
                    runCatching { ResinTeam.valueOf(t.uppercase(Locale.US)) }.getOrNull().also {
                        if (it == null) warnings.add("Tên đội hình không hợp lệ ('$t') — đặt về chưa chọn")
                    }
                }
            }
            else -> {
                warnings.add("Trường selectedTeam sai kiểu — đặt về chưa chọn")
                null
            }
        }

        // 3. Parse panelAlpha
        val panelAlpha = when (val alphaRaw = root["panelAlpha"]) {
            null -> OverlayPrefsState.DEFAULT_PANEL_ALPHA
            is Number -> {
                val rawInt = alphaRaw.toInt()
                val clamped = rawInt.coerceIn(
                    OverlayPrefsState.MIN_PANEL_ALPHA,
                    OverlayPrefsState.MAX_PANEL_ALPHA
                )
                if (clamped != rawInt) warnings.add("Độ mờ panel ($rawInt) đã kẹp về $clamped%")
                clamped
            }
            else -> {
                warnings.add("Trường panelAlpha sai kiểu — dùng mặc định 95%")
                OverlayPrefsState.DEFAULT_PANEL_ALPHA
            }
        }

        // 4. Parse autoStop
        val autoStop = when (val stopRaw = root["autoStop"]) {
            null -> AutoStopConfig()
            is Map<*, *> -> {
                val loops = (stopRaw["maxLoops"] as? Number)?.toInt()
                    ?.coerceIn(0, OverlayPrefsState.MAX_AUTO_STOP_LOOPS) ?: 0
                val mins = (stopRaw["maxMinutes"] as? Number)?.toInt()
                    ?.coerceIn(0, OverlayPrefsState.MAX_AUTO_STOP_MINUTES) ?: 0
                AutoStopConfig(maxLoops = loops, maxMinutes = mins)
            }
            else -> {
                warnings.add("Trường autoStop sai kiểu — dùng mặc định Tắt")
                AutoStopConfig()
            }
        }

        // 5. Parse 9 buttons (accepts both btn.key and btn.name for backward compatibility)
        val buttonsMap = mutableMapOf<BotButton, Pair<Float, Float>>()
        val buttonsRaw = root["buttons"]
        if (buttonsRaw == null) {
            BotButton.entries.forEach { buttonsMap[it] = it.defaultX to it.defaultY }
            warnings.add("Thiếu mục buttons — giữ tọa độ 9 nút mặc định")
        } else if (buttonsRaw !is Map<*, *>) {
            return ConfigImportResult.Failure("Trường buttons phải là đối tượng JSON.")
        } else {
            var missingCount = 0
            var clampedCount = 0
            for (btn in BotButton.entries) {
                val entry = (buttonsRaw[btn.key] ?: buttonsRaw[btn.name]) as? Map<*, *>
                if (entry == null) {
                    buttonsMap[btn] = btn.defaultX to btn.defaultY
                    missingCount++
                    continue
                }
                val rawX = (entry["x"] as? Number)?.toFloat()
                val rawY = (entry["y"] as? Number)?.toFloat()
                if (rawX == null || rawY == null || !rawX.isFinite() || !rawY.isFinite()) {
                    buttonsMap[btn] = btn.defaultX to btn.defaultY
                    missingCount++
                    continue
                }
                val (nx, ny) = ButtonCoordsStore.normalizeCoord(rawX, rawY, btn.defaultX, btn.defaultY)
                if (nx != rawX || ny != rawY) clampedCount++
                buttonsMap[btn] = nx to ny
            }
            if (missingCount > 0) warnings.add("Thiếu/lỗi $missingCount nút — đã bù bằng tọa độ mặc định")
            if (clampedCount > 0) warnings.add("Đã kẹp biên an toàn cho $clampedCount nút vượt khung")
        }

        // 6. Parse burstThresholds
        val d = BurstThresholds.DEFAULT
        val thresholds = when (val thrRaw = root["burstThresholds"]) {
            null -> d
            is Map<*, *> -> {
                fun readThr(key: String, def: Float): Float {
                    val n = (thrRaw[key] as? Number)?.toFloat() ?: return def
                    return if (n.isFinite()) n else def
                }
                BurstThresholdsStore.sanitize(
                    BurstThresholds(
                        minColoredSat = readThr("minColoredSat", d.minColoredSat),
                        minColoredVal = readThr("minColoredVal", d.minColoredVal),
                        minGlowSat = readThr("minGlowSat", d.minGlowSat),
                        minGlowVal = readThr("minGlowVal", d.minGlowVal),
                        minGlowRingVal = readThr("minGlowRingVal", d.minGlowRingVal),
                        minBrightCoreVal = readThr("minBrightCoreVal", d.minBrightCoreVal),
                        minBrightRingVal = readThr("minBrightRingVal", d.minBrightRingVal),
                        minBrightMinSat = readThr("minBrightMinSat", d.minBrightMinSat)
                    )
                )
            }
            else -> {
                warnings.add("Trường burstThresholds sai kiểu — dùng ngưỡng soi Q mặc định")
                d
            }
        }

        // 7. Parse humanizedInputEnabled (optional for backward compatibility)
        val humanizedInputEnabled = when (val hRaw = root["humanizedInputEnabled"]) {
            null -> true
            is Boolean -> hRaw
            else -> {
                warnings.add("Trường humanizedInputEnabled sai kiểu — dùng mặc định Bật")
                true
            }
        }

        // 8. Parse thermalBattery (optional for backward compatibility)
        val thermalBattery = when (val tRaw = root["thermalBattery"]) {
            null -> ThermalBatteryConfig.DEFAULT
            is Map<*, *> -> {
                val en = (tRaw["enabled"] as? Boolean) ?: true
                val temp = (tRaw["maxTempCelsius"] as? Number)?.toFloat()
                    ?: ThermalBatteryConfig.DEFAULT_MAX_TEMP_C
                val bat = (tRaw["minBatteryPercent"] as? Number)?.toInt()
                    ?: ThermalBatteryConfig.DEFAULT_MIN_BATTERY_PCT
                ThermalBatteryConfig(enabled = en, maxTempCelsius = temp, minBatteryPercent = bat).sanitized()
            }
            else -> {
                warnings.add("Trường thermalBattery sai kiểu — dùng mặc định 42°C / 15%")
                ThermalBatteryConfig.DEFAULT
            }
        }

        // 9. Parse resinBudget (optional for backward compatibility)
        val resinBudget = when (val rRaw = root["resinBudget"]) {
            null -> ResinBudgetConfig.DEFAULT
            is Map<*, *> -> {
                val en = (rRaw["enabled"] as? Boolean) ?: false
                val modeStr = (rRaw["costMode"] as? String)?.trim()?.uppercase(Locale.US)
                val mode = if (modeStr.isNullOrEmpty()) {
                    ResinCostMode.ORIGINAL_20
                } else {
                    runCatching { ResinCostMode.valueOf(modeStr) }.getOrElse {
                        warnings.add("Loại Nhựa không hợp lệ ('$modeStr') — đặt về 20 Nhựa")
                        ResinCostMode.ORIGINAL_20
                    }
                }
                val avail = (rRaw["availableResin"] as? Number)?.toInt()
                    ?: ResinBudgetConfig.DEFAULT_AVAILABLE_RESIN
                ResinBudgetConfig(enabled = en, costMode = mode, availableResin = avail).sanitized()
            }
            else -> {
                warnings.add("Trường resinBudget sai kiểu — dùng mặc định Tắt")
                ResinBudgetConfig.DEFAULT
            }
        }

        // 10. Parse emergencyKey (optional for backward compatibility)
        val emergencyKey = when (val eRaw = root["emergencyKey"]) {
            null -> EmergencyKeyConfig.DEFAULT
            is Map<*, *> -> {
                val en = (eRaw["enabled"] as? Boolean) ?: true
                val actStr = (eRaw["action"] as? String)?.trim()?.uppercase(Locale.US)
                val act = if (actStr.isNullOrEmpty()) {
                    EmergencyKeyAction.STOP
                } else {
                    runCatching { EmergencyKeyAction.valueOf(actStr) }.getOrElse {
                        warnings.add("Hành động phím Vol- không hợp lệ ('$actStr') — đặt về Dừng hẳn")
                        EmergencyKeyAction.STOP
                    }
                }
                EmergencyKeyConfig(enabled = en, action = act)
            }
            else -> {
                warnings.add("Trường emergencyKey sai kiểu — dùng mặc định Bật (Dừng hẳn)")
                EmergencyKeyConfig.DEFAULT
            }
        }

        return ConfigImportResult.Success(
            snapshot = BotConfigSnapshot(
                schemaVersion = schemaVersion,
                selectedTeam = selectedTeam,
                panelAlpha = panelAlpha,
                autoStop = autoStop,
                buttons = buttonsMap,
                burstThresholds = thresholds,
                humanizedInputEnabled = humanizedInputEnabled,
                thermalBattery = thermalBattery,
                resinBudget = resinBudget,
                emergencyKey = emergencyKey
            ),
            warnings = warnings
        )
    }

    /** Parser JSON đệ quy thuần Kotlin, giới hạn độ sâu để chống đầu vào gây tràn stack. */
    private class MiniJsonParser(private val src: String) {
        private var pos = 0

        fun parse(): Any? {
            val value = parseValue(depth = 0)
            skipWs()
            if (pos != src.length) {
                throw IllegalArgumentException("Ký tự thừa tại vị trí $pos")
            }
            return value
        }

        private fun parseValue(depth: Int): Any? {
            if (depth > 16) throw IllegalArgumentException("JSON lồng quá sâu")
            skipWs()
            if (pos >= src.length) throw IllegalArgumentException("Kết thúc JSON bất ngờ")
            return when (val c = src[pos]) {
                '{' -> parseObject(depth + 1)
                '[' -> parseArray(depth + 1)
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Ký tự không hợp lệ '$c' tại vị trí $pos")
            }
        }

        private fun parseObject(depth: Int): Map<String, Any?> {
            expect('{')
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (peek() == '}') {
                pos++
                return map
            }
            while (true) {
                skipWs()
                if (peek() != '"') throw IllegalArgumentException("Thiếu tên khóa tại vị trí $pos")
                val key = parseString()
                skipWs()
                expect(':')
                val value = parseValue(depth)
                map[key] = value
                skipWs()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Thiếu ',' hoặc '}' tại vị trí $pos")
                }
            }
        }

        private fun parseArray(depth: Int): List<Any?> {
            expect('[')
            val list = ArrayList<Any?>()
            skipWs()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue(depth))
                skipWs()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Thiếu ',' hoặc ']' tại vị trí $pos")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) throw IllegalArgumentException("Chuỗi escape chưa đóng")
                        when (val esc = src[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) throw IllegalArgumentException("Mã unicode \\u không đủ 4 ký tự")
                                val hex = src.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16)
                                    ?: throw IllegalArgumentException("Mã unicode không hợp lệ: $hex")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("Escape không hợp lệ: \\$esc")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("Chuỗi chưa đóng dấu ngoặc kép")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (peek() == '-') pos++
            if (pos >= src.length || src[pos] !in '0'..'9') {
                throw IllegalArgumentException("Số không hợp lệ tại vị trí $start")
            }
            while (pos < src.length && src[pos] in '0'..'9') pos++
            var isFloat = false
            if (peek() == '.') {
                isFloat = true
                pos++
                if (pos >= src.length || src[pos] !in '0'..'9') {
                    throw IllegalArgumentException("Số thập phân không hợp lệ tại vị trí $start")
                }
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            if (peek() == 'e' || peek() == 'E') {
                isFloat = true
                pos++
                if (peek() == '+' || peek() == '-') pos++
                if (pos >= src.length || src[pos] !in '0'..'9') {
                    throw IllegalArgumentException("Số mũ không hợp lệ tại vị trí $start")
                }
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            val token = src.substring(start, pos)
            return if (isFloat) {
                token.toDoubleOrNull()
                    ?: throw IllegalArgumentException("Không đọc được số thực: $token")
            } else {
                token.toLongOrNull() ?: token.toDoubleOrNull()
                    ?: throw IllegalArgumentException("Không đọc được số nguyên: $token")
            }
        }

        private fun parseLiteral(expected: String, result: Any?): Any? {
            if (!src.startsWith(expected, pos)) {
                throw IllegalArgumentException("Giá trị không hợp lệ tại vị trí $pos")
            }
            pos += expected.length
            return result
        }

        private fun skipWs() {
            while (pos < src.length && src[pos] in charArrayOf(' ', '\t', '\n', '\r')) pos++
        }

        private fun peek(): Char? = if (pos < src.length) src[pos] else null

        private fun expect(c: Char) {
            if (pos >= src.length || src[pos] != c) {
                throw IllegalArgumentException("Mong đợi '$c' tại vị trí $pos")
            }
            pos++
        }
    }
}
