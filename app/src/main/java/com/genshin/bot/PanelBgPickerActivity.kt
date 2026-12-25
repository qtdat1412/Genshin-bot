package com.genshin.bot

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors

class PanelBgPickerActivity : Activity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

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
                copyBackgroundAsync(uri)
                return
            }
        }
        reloadOverlayAndFinish(toastMessage = null)
    }

    private fun copyBackgroundAsync(uri: Uri) {
        val appContext = applicationContext
        ioExecutor.execute {
            val resultMsg = runCatching {
                val tmpFile = File(appContext.filesDir, "${FloatingOverlayService.CUSTOM_PANEL_BG_FILE}.tmp")
                val targetFile = File(appContext.filesDir, FloatingOverlayService.CUSTOM_PANEL_BG_FILE)
                var totalBytes = 0L
                val buffer = ByteArray(16 * 1024)
                appContext.contentResolver.openInputStream(uri)?.use { input ->
                    tmpFile.outputStream().use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            totalBytes += read
                            if (totalBytes > MAX_BG_BYTES) {
                                error("Ảnh quá lớn (>25MB)")
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                } ?: error("Không mở được dữ liệu ảnh")

                if (totalBytes <= 0L) {
                    tmpFile.delete()
                    error("File ảnh rỗng")
                }
                if (targetFile.exists()) targetFile.delete()
                if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                }
                "Đã đổi ảnh nền Menu!"
            }.getOrElse { err ->
                runCatching { File(appContext.filesDir, "${FloatingOverlayService.CUSTOM_PANEL_BG_FILE}.tmp").delete() }
                if (err.message?.contains("25MB") == true) {
                    "Ảnh nền vượt quá 25MB"
                } else {
                    "Không đọc được file ảnh này"
                }
            }

            mainHandler.post {
                reloadOverlayAndFinish(toastMessage = resultMsg)
            }
        }
    }

    private fun reloadOverlayAndFinish(toastMessage: String?) {
        if (!toastMessage.isNullOrBlank()) {
            Toast.makeText(applicationContext, toastMessage, Toast.LENGTH_SHORT).show()
        }
        runCatching {
            val reloadIntent = Intent(applicationContext, FloatingOverlayService::class.java).apply {
                action = FloatingOverlayService.ACTION_RELOAD_BG
            }
            applicationContext.startService(reloadIntent)
        }
        if (!isFinishing && !isDestroyed) {
            finish()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        ioExecutor.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val REQ_PICK_BG = 4101
        private const val MAX_BG_BYTES = 25L * 1024L * 1024L
    }
}
