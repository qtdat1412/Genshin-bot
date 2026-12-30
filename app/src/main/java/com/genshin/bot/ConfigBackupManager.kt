package com.genshin.bot

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

sealed class ConfigBackupOpResult {
    data class Exported(val json: String, val message: String) : ConfigBackupOpResult()
    data class Restored(
        val snapshot: BotConfigSnapshot,
        val warnings: List<String>,
        val message: String
    ) : ConfigBackupOpResult()
    data class Failed(val errorMessage: String) : ConfigBackupOpResult()
}

/**
 * Quản lý Sao lưu / Khôi phục cấu hình JSON (schemaVersion = 1) qua Clipboard.
 * Dùng lại toàn bộ bộ phân tích & kẹp biên an toàn của [BotConfigBackup] để tránh trùng lặp mã.
 */
object ConfigBackupManager {
    const val SCHEMA_VERSION = BotConfigBackup.CURRENT_SCHEMA_VERSION

    fun exportToJson(snapshot: BotConfigSnapshot): String = BotConfigBackup.exportJson(snapshot)

    fun importFromJson(rawJson: String): ConfigImportResult = BotConfigBackup.importJson(rawJson)

    fun exportToClipboard(context: Context): ConfigBackupOpResult {
        val snapshot = runCatching { BotConfigBackup.captureFromContext(context) }.getOrNull()
            ?: return ConfigBackupOpResult.Failed("Không thể đọc cấu hình hiện tại")
        val json = exportToJson(snapshot)
        val copied = runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return@runCatching false
            cm.setPrimaryClip(ClipData.newPlainText("GenshinBot Config v$SCHEMA_VERSION", json))
            true
        }.getOrDefault(false)
        return if (copied) {
            ConfigBackupOpResult.Exported(
                json = json,
                message = "Đã sao lưu cấu hình JSON (v$SCHEMA_VERSION, ${json.length} ký tự) vào Clipboard"
            )
        } else {
            ConfigBackupOpResult.Failed("Không thể chép JSON vào Clipboard")
        }
    }

    fun restoreFromClipboard(context: Context): ConfigBackupOpResult {
        val rawText = runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return@runCatching null
            val clip = cm.primaryClip ?: return@runCatching null
            if (clip.itemCount <= 0) return@runCatching null
            clip.getItemAt(0)?.coerceToText(context)?.toString()
        }.getOrNull()

        if (rawText.isNullOrBlank()) {
            return ConfigBackupOpResult.Failed("Khôi phục thất bại: Clipboard trống")
        }

        return when (val parsed = importFromJson(rawText)) {
            is ConfigImportResult.Failure -> {
                ConfigBackupOpResult.Failed("Khôi phục thất bại: ${parsed.errorMessage}")
            }
            is ConfigImportResult.Success -> {
                val applied = runCatching {
                    BotConfigBackup.applyToContext(context, parsed.snapshot)
                    true
                }.getOrDefault(false)
                if (!applied) {
                    ConfigBackupOpResult.Failed("Khôi phục thất bại: lỗi ghi cấu hình")
                } else {
                    val warnSuffix = if (parsed.warnings.isEmpty()) "" else " (${parsed.warnings.size} cảnh báo tự kẹp)"
                    ConfigBackupOpResult.Restored(
                        snapshot = parsed.snapshot,
                        warnings = parsed.warnings,
                        message = "Đã khôi phục cấu hình JSON (v${parsed.snapshot.schemaVersion})$warnSuffix"
                    )
                }
            }
        }
    }
}
