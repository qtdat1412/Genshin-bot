package com.genshin.bot

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

data class VisionRoiScanResult(
    val roi: VisionRoi,
    val bitmapWidth: Int,
    val bitmapHeight: Int,
    val boxes: List<VisionTextBox>
)

/**
 * Hệ thống "Đôi Mắt" offline dùng bundled ML Kit Text Recognition + MediaProjection hiện có.
 * Chỉ cắt ROI nhỏ cho từng tác vụ và luôn `recycle()` mọi Bitmap ngay trong khối `finally`.
 */
object DomainVisionEngine {

    @Volatile
    private var recognizerRef: TextRecognizer? = null

    private val ocrCallbackExecutor = Dispatchers.Default.asExecutor()

    private fun obtainRecognizer(): TextRecognizer {
        recognizerRef?.let { return it }
        return synchronized(this) {
            recognizerRef ?: TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).also {
                recognizerRef = it
            }
        }
    }

    fun isMediaProjectionReady(): Boolean =
        ScreenCaptureService.instance?.hasActiveProjection() == true

    /** Quét OCR một vùng ROI chuẩn hóa trên Dispatchers.Default; luôn recycle() bitmap tạm. */
    suspend fun scanRoi(roi: VisionRoi): VisionRoiScanResult? = withContext(Dispatchers.Default) {
        val capture = ScreenCaptureService.instance ?: return@withContext null
        val clamped = roi.clamped()
        val cropped = capture.cropRoiBitmap(
            clamped.leftPct,
            clamped.topPct,
            clamped.rightPct,
            clamped.bottomPct
        ) ?: return@withContext null

        var ocrBitmap: Bitmap = cropped
        try {
            if (minOf(cropped.width, cropped.height) < MIN_OCR_SHORT_EDGE_PX) {
                val upW = (cropped.width * 2).coerceAtLeast(32)
                val upH = (cropped.height * 2).coerceAtLeast(32)
                val scaled = runCatching { Bitmap.createScaledBitmap(cropped, upW, upH, true) }.getOrNull()
                if (scaled != null && scaled !== cropped) {
                    runCatching { cropped.recycle() }
                    ocrBitmap = scaled
                }
            }
            val bmpW = ocrBitmap.width
            val bmpH = ocrBitmap.height
            val boxes = withTimeoutOrNull(OCR_TIMEOUT_MS) { recognizeBitmap(ocrBitmap) } ?: emptyList()
            VisionRoiScanResult(
                roi = clamped,
                bitmapWidth = bmpW,
                bitmapHeight = bmpH,
                boxes = boxes
            )
        } finally {
            if (!ocrBitmap.isRecycled) {
                runCatching { ocrBitmap.recycle() }
            }
            if (cropped !== ocrBitmap && !cropped.isRecycled) {
                runCatching { cropped.recycle() }
            }
        }
    }

    suspend fun scanTopBanner(): VisionRoiScanResult? = scanRoi(DomainVisionRois.TOP_BANNER)

    suspend fun scanLeftObjective(): VisionRoiScanResult? = scanRoi(DomainVisionRois.LEFT_OBJECTIVE)

    suspend fun scanInteract(interactXPct: Float, interactYPct: Float): VisionRoiScanResult? =
        scanRoi(DomainVisionRois.interactRoi(interactXPct, interactYPct))

    suspend fun scanResinPopup(): VisionRoiScanResult? = scanRoi(DomainVisionRois.RESIN_POPUP)

    suspend fun scanAlertPopup(): VisionRoiScanResult? = scanRoi(DomainVisionRois.RESIN_POPUP)

    suspend fun scanRetry(retryXPct: Float, retryYPct: Float): VisionRoiScanResult? =
        scanRoi(DomainVisionRois.retryRoi(retryXPct, retryYPct))

    /** Cắt Minimap góc trên trái trên Dispatchers.Default và tính `headingOffsetDeg` so với hướng 12 giờ; luôn recycle() bitmap. */
    suspend fun detectMinimapHeadingOffsetDeg(): Float? = withContext(Dispatchers.Default) {
        val capture = ScreenCaptureService.instance ?: return@withContext null
        val roi = MinimapHeadingDetector.MINIMAP_ROI
        val bmp = capture.cropRoiBitmap(roi.leftPct, roi.topPct, roi.rightPct, roi.bottomPct) ?: return@withContext null
        try {
            MinimapHeadingDetector.detectHeading(bmp)
        } finally {
            if (!bmp.isRecycled) {
                runCatching { bmp.recycle() }
            }
        }
    }

    private suspend fun recognizeBitmap(bitmap: Bitmap): List<VisionTextBox> {
        if (bitmap.isRecycled) return emptyList()
        val recognizer = runCatching { obtainRecognizer() }.getOrNull() ?: return emptyList()
        val image = runCatching { InputImage.fromBitmap(bitmap, 0) }.getOrNull() ?: return emptyList()
        return suspendCancellableCoroutine { cont ->
            recognizer.process(image)
                .addOnSuccessListener(ocrCallbackExecutor) { visionText ->
                    val out = ArrayList<VisionTextBox>(16)
                    for (block in visionText.textBlocks) {
                        for (line in block.lines) {
                            val box = line.boundingBox
                            val txt = line.text
                            if (box != null && !txt.isNullOrBlank()) {
                                out.add(VisionTextBox(txt, box.left, box.top, box.right, box.bottom))
                            }
                        }
                    }
                    if (cont.isActive) cont.resume(out)
                }
                .addOnFailureListener(ocrCallbackExecutor) {
                    if (cont.isActive) cont.resume(emptyList())
                }
                .addOnCanceledListener(ocrCallbackExecutor) {
                    if (cont.isActive) cont.resume(emptyList())
                }
        }
    }

    fun release() {
        synchronized(this) {
            runCatching { recognizerRef?.close() }
            recognizerRef = null
        }
    }

    private const val MIN_OCR_SHORT_EDGE_PX = 160
    private const val OCR_TIMEOUT_MS = 4_000L
}
