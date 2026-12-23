package com.genshin.bot

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import java.io.File

class PanelBgPickerActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            val pickIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "image/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }
            runCatching {
                @Suppress("DEPRECATION")
                startActivityForResult(
                    Intent.createChooser(pickIntent, "Chọn ảnh nền Menu"),
                    REQ_PICK_BG
                )
            }.onFailure {
                Toast.makeText(this, "Không mở được thư viện ảnh", Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_BG && resultCode == RESULT_OK) {
            val uri = data?.data
            if (uri != null) {
                val ok = runCatching {
                    val tmpFile = File(filesDir, "${FloatingOverlayService.CUSTOM_PANEL_BG_FILE}.tmp")
                    val targetFile = File(filesDir, FloatingOverlayService.CUSTOM_PANEL_BG_FILE)
                    contentResolver.openInputStream(uri)?.use { input ->
                        tmpFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    } ?: error("Không mở được dữ liệu ảnh")
                    if (targetFile.exists()) targetFile.delete()
                    if (!tmpFile.renameTo(targetFile)) {
                        tmpFile.copyTo(targetFile, overwrite = true)
                        tmpFile.delete()
                    }
                    true
                }.getOrDefault(false)

                if (ok) {
                    Toast.makeText(this, "Đã đổi ảnh nền Menu!", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Không đọc được file ảnh này", Toast.LENGTH_SHORT).show()
                }
            }
        }

        runCatching {
            val reloadIntent = Intent(this, FloatingOverlayService::class.java).apply {
                action = FloatingOverlayService.ACTION_RELOAD_BG
            }
            startService(reloadIntent)
        }
        finish()
    }

    companion object {
        private const val REQ_PICK_BG = 4101
    }
}