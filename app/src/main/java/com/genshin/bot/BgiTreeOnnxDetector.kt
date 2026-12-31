package com.genshin.bot

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import java.io.File
import java.nio.FloatBuffer
import java.util.Collections
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Thông số letterbox (tỉ lệ + lề đệm) để ánh xạ ngược tọa độ từ 640x640 về màn hình gốc. */
data class BgiLetterboxTransform(
    val scale: Float,
    val padX: Float,
    val padY: Float,
    val srcWidth: Int,
    val srcHeight: Int,
    val inputSize: Int = BgiTreeOnnxDetector.INPUT_SIZE
)

/**
 * Kết quả nhận diện Cổ Thụ 3D từ `assets/models/bgi_tree.onnx` (Ultralytics YOLOv8:
 * input `images [1, 3, 640, 640]` FP32 RGB 0..1, output `output0 [1, 5, 8400]` FP32, class 0 = `petrified tree`).
 */
data class BgiTreeBox(
    val leftPct: Float,
    val topPct: Float,
    val rightPct: Float,
    val bottomPct: Float,
    val score: Float,
    val classId: Int = 0,
    val label: String = DEFAULT_LABEL
) {
    val centerXPct: Float get() = ((leftPct + rightPct) * 0.5f).coerceIn(0f, 1f)
    val centerYPct: Float get() = ((topPct + bottomPct) * 0.5f).coerceIn(0f, 1f)

    /** Độ lệch tâm ngang trong [-1.0f..+1.0f]: âm = Cổ Thụ ở bên trái tâm màn hình, dương = ở bên phải. */
    val offsetX: Float get() = ((centerXPct - 0.5f) * 2f).coerceIn(-1f, 1f)

    val widthPct: Float get() = (rightPct - leftPct).coerceAtLeast(0f)
    val heightPct: Float get() = (bottomPct - topPct).coerceAtLeast(0f)

    fun toVisionRoi(): VisionRoi = VisionRoi(leftPct, topPct, rightPct, bottomPct).clamped()

    fun formatDebugLabel(): String =
        String.format(Locale.US, "CO THU: %.2f (dx %+.2f)", score, offsetX)

    companion object {
        const val DEFAULT_LABEL = "petrified tree"
    }
}

/**
 * Mắt 3D nhận diện Cổ Thụ Địa Mạch bằng ONNX Runtime Android (CPU / XNNPACK) với model `bgi_tree.onnx` của BetterGI.
 * Các hàm giải mã YOLOv8, NMS và tính toán góc xoay `offsetX` là thuần Kotlin để chạy JUnit trên JVM.
 */
object BgiTreeOnnxDetector {

    const val MODEL_ASSET_PATH = "models/bgi_tree.onnx"
    const val INPUT_NAME = "images"
    const val INPUT_SIZE = 640
    const val LETTERBOX_PAD_VALUE = 114
    const val DEFAULT_CONF_THRESHOLD = 0.45f
    const val DEFAULT_IOU_THRESHOLD = 0.45f
    const val CENTER_TOLERANCE_OFFSET_X = 0.14f

    private const val MODEL_CACHE_DIR = "models"
    private const val MODEL_CACHE_FILE = "bgi_tree.onnx"
    private const val MIN_VALID_MODEL_BYTES = 500_000L

    private val sessionLock = Any()

    @Volatile
    private var ortEnv: OrtEnvironment? = null

    @Volatile
    private var ortSession: OrtSession? = null

    @Volatile
    private var inputTensorName: String = INPUT_NAME

    fun computeLetterbox(
        srcWidth: Int,
        srcHeight: Int,
        inputSize: Int = INPUT_SIZE
    ): BgiLetterboxTransform {
        val safeW = srcWidth.coerceAtLeast(1)
        val safeH = srcHeight.coerceAtLeast(1)
        val target = inputSize.coerceAtLeast(32)
        val scale = min(target.toFloat() / safeW.toFloat(), target.toFloat() / safeH.toFloat())
        val newW = (safeW * scale).roundToInt().coerceIn(1, target)
        val newH = (safeH * scale).roundToInt().coerceIn(1, target)
        val padX = (target - newW) * 0.5f
        val padY = (target - newH) * 0.5f
        return BgiLetterboxTransform(
            scale = scale,
            padX = padX,
            padY = padY,
            srcWidth = safeW,
            srcHeight = safeH,
            inputSize = target
        )
    }

    /**
     * Giải mã tensor đầu ra YOLOv8 (`[1, 5, 8400]` hoặc `[1, 4+C, N]`):
     * - Kênh 0..3: `cx, cy, w, h` trong hệ pixel letterbox `640x640`.
     * - Kênh 4..(4+C-1): xác suất confidence từng lớp (đã qua sigmoid trong bản export Ultralytics).
     */
    fun decodeYoloV8Output(
        output: FloatArray,
        numChannels: Int,
        numAnchors: Int,
        transform: BgiLetterboxTransform,
        confThreshold: Float = DEFAULT_CONF_THRESHOLD,
        iouThreshold: Float = DEFAULT_IOU_THRESHOLD
    ): List<BgiTreeBox> {
        if (numChannels < 5 || numAnchors <= 0 || output.size < numChannels * numAnchors) {
            return emptyList()
        }
        val scale = transform.scale
        if (!scale.isFinite() || scale <= 0f || transform.srcWidth <= 0 || transform.srcHeight <= 0) {
            return emptyList()
        }
        val invSrcW = 1f / transform.srcWidth.toFloat()
        val invSrcH = 1f / transform.srcHeight.toFloat()
        val classCount = numChannels - 4
        val candidates = ArrayList<BgiTreeBox>(16)

        for (i in 0 until numAnchors) {
            var bestScore = -1f
            var bestClass = 0
            for (c in 0 until classCount) {
                val s = output[(4 + c) * numAnchors + i]
                if (s.isFinite() && s > bestScore) {
                    bestScore = s
                    bestClass = c
                }
            }
            if (bestScore < confThreshold) continue

            val cx = output[i]
            val cy = output[numAnchors + i]
            val bw = output[2 * numAnchors + i]
            val bh = output[3 * numAnchors + i]
            if (!cx.isFinite() || !cy.isFinite() || !bw.isFinite() || !bh.isFinite()) continue
            if (bw <= 1f || bh <= 1f) continue

            val halfW = bw * 0.5f
            val halfH = bh * 0.5f
            val x1 = ((cx - halfW - transform.padX) / scale).coerceIn(0f, transform.srcWidth.toFloat())
            val y1 = ((cy - halfH - transform.padY) / scale).coerceIn(0f, transform.srcHeight.toFloat())
            val x2 = ((cx + halfW - transform.padX) / scale).coerceIn(0f, transform.srcWidth.toFloat())
            val y2 = ((cy + halfH - transform.padY) / scale).coerceIn(0f, transform.srcHeight.toFloat())
            if (x2 <= x1 + 1f || y2 <= y1 + 1f) continue

            candidates.add(
                BgiTreeBox(
                    leftPct = (x1 * invSrcW).coerceIn(0f, 1f),
                    topPct = (y1 * invSrcH).coerceIn(0f, 1f),
                    rightPct = (x2 * invSrcW).coerceIn(0f, 1f),
                    bottomPct = (y2 * invSrcH).coerceIn(0f, 1f),
                    score = bestScore.coerceIn(0f, 1f),
                    classId = bestClass
                )
            )
        }
        return nonMaxSuppression(candidates, iouThreshold)
    }

    /** Chuyển bố cục `[1, N, 5]` (nếu model export dạng transposed) sang chuẩn giải mã `[1, 5, N]`. */
    fun decodeYoloOutputWithShape(
        output: FloatArray,
        shape: LongArray,
        transform: BgiLetterboxTransform,
        confThreshold: Float = DEFAULT_CONF_THRESHOLD,
        iouThreshold: Float = DEFAULT_IOU_THRESHOLD
    ): List<BgiTreeBox> {
        if (shape.size < 3) return emptyList()
        val dim1 = shape[1].toInt()
        val dim2 = shape[2].toInt()
        if (dim1 <= 0 || dim2 <= 0) return emptyList()
        // Chuẩn YOLOv8 bgi_tree.onnx: [1, 5, 8400] (dim1 < dim2)
        if (dim1 <= dim2) {
            return decodeYoloV8Output(output, dim1, dim2, transform, confThreshold, iouThreshold)
        }
        // Trường hợp transposed [1, 8400, 5] -> chuyển về [1, 5, 8400]
        val transposed = FloatArray(dim1 * dim2)
        for (anchor in 0 until dim1) {
            val srcBase = anchor * dim2
            for (ch in 0 until dim2) {
                transposed[ch * dim1 + anchor] = output[srcBase + ch]
            }
        }
        return decodeYoloV8Output(transposed, dim2, dim1, transform, confThreshold, iouThreshold)
    }

    fun computeIoU(a: BgiTreeBox, b: BgiTreeBox): Float {
        val interL = max(a.leftPct, b.leftPct)
        val interT = max(a.topPct, b.topPct)
        val interR = min(a.rightPct, b.rightPct)
        val interB = min(a.bottomPct, b.bottomPct)
        val interW = (interR - interL).coerceAtLeast(0f)
        val interH = (interB - interT).coerceAtLeast(0f)
        val interArea = interW * interH
        if (interArea <= 0f) return 0f
        val unionArea = a.widthPct * a.heightPct + b.widthPct * b.heightPct - interArea
        return if (unionArea <= 1e-6f) 0f else (interArea / unionArea).coerceIn(0f, 1f)
    }

    fun nonMaxSuppression(
        boxes: List<BgiTreeBox>,
        iouThreshold: Float = DEFAULT_IOU_THRESHOLD
    ): List<BgiTreeBox> {
        if (boxes.size <= 1) return boxes.sortedByDescending { it.score }
        val sorted = boxes.sortedByDescending { it.score }
        val kept = ArrayList<BgiTreeBox>(sorted.size.coerceAtMost(8))
        val suppressed = BooleanArray(sorted.size)
        for (i in sorted.indices) {
            if (suppressed[i]) continue
            val current = sorted[i]
            kept.add(current)
            for (j in (i + 1) until sorted.size) {
                if (!suppressed[j] && computeIoU(current, sorted[j]) >= iouThreshold) {
                    suppressed[j] = true
                }
            }
        }
        return kept
    }

    fun isTreeCentered(
        offsetX: Float,
        tolerance: Float = CENTER_TOLERANCE_OFFSET_X
    ): Boolean = offsetX.isFinite() && abs(offsetX) <= tolerance

    /**
     * Tính bước vuốt camera ngang (pixel có dấu) để đưa tâm Cổ Thụ về giữa màn hình (`|offsetX| <= 0.14f`):
     * - `offsetX > +0.14f`: Cổ Thụ lệch phải -> vuốt sang phải (+px) để quay camera sang phải.
     * - `offsetX < -0.14f`: Cổ Thụ lệch trái -> vuốt sang trái (-px) để quay camera sang trái.
     */
    fun computeAlignSwipePx(
        offsetX: Float,
        screenWidth: Int,
        tolerance: Float = CENTER_TOLERANCE_OFFSET_X
    ): Int {
        if (!offsetX.isFinite() || screenWidth <= 0) return 0
        if (abs(offsetX) <= tolerance) return 0
        val safeW = screenWidth.coerceAtLeast(320)
        val minSwipePx = (safeW * 0.03f).roundToInt().coerceAtLeast(18)
        val maxSwipePx = (safeW * 0.20f).roundToInt().coerceAtLeast(minSwipePx)
        val mag = (abs(offsetX) * safeW * 0.22f).roundToInt().coerceIn(minSwipePx, maxSwipePx)
        return if (offsetX > 0f) mag else -mag
    }

    /** Bước vuốt ngang cố định khi chưa nhìn thấy Cổ Thụ để xoay quét đều quanh sân. */
    fun computeSearchSweepPx(screenWidth: Int): Int {
        if (screenWidth <= 0) return 0
        return (screenWidth.coerceAtLeast(320) * 0.22f).roundToInt().coerceAtLeast(80)
    }

    /** Khởi tạo lazy singleton OrtEnvironment + OrtSession (CPU/XNNPACK an toàn). */
    private fun obtainSession(context: Context): OrtSession? {
        ortSession?.let { return it }
        return synchronized(sessionLock) {
            ortSession?.let { return@synchronized it }
            runCatching {
                val modelFile = ensureModelFile(context.applicationContext) ?: return@runCatching null
                val env = ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(2)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    // Ưu tiên XNNPACK trên thiết bị hỗ trợ; lỗi thì rơi về CPU mặc định không crash.
                    runCatching { addXnnpack(Collections.emptyMap()) }
                }
                try {
                    val session = env.createSession(modelFile.absolutePath, opts)
                    inputTensorName = session.inputNames.firstOrNull() ?: INPUT_NAME
                    ortSession = session
                    session
                } finally {
                    runCatching { opts.close() }
                }
            }.getOrNull()
        }
    }

    private fun ensureModelFile(appContext: Context): File? {
        val dir = File(appContext.cacheDir, MODEL_CACHE_DIR)
        if (!dir.exists()) dir.mkdirs()
        val target = File(dir, MODEL_CACHE_FILE)
        if (target.exists() && target.length() >= MIN_VALID_MODEL_BYTES) {
            return target
        }
        return runCatching {
            val tmp = File(dir, "$MODEL_CACHE_FILE.tmp")
            appContext.assets.open(MODEL_ASSET_PATH).use { input ->
                tmp.outputStream().use { output -> input.copyTo(output, 16 * 1024) }
            }
            if (tmp.length() < MIN_VALID_MODEL_BYTES) {
                tmp.delete()
                return@runCatching null
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            target
        }.getOrNull()
    }

    /** Letterbox Bitmap về `640x640` nền RGB(114, 114, 114) và chuyển thành mảng FP32 NCHW `[0..1]`. */
    private fun preprocessBitmapToNchw(bitmap: Bitmap): Pair<FloatArray, BgiLetterboxTransform> {
        val transform = computeLetterbox(bitmap.width, bitmap.height, INPUT_SIZE)
        val newW = (bitmap.width * transform.scale).roundToInt().coerceIn(1, INPUT_SIZE)
        val newH = (bitmap.height * transform.scale).roundToInt().coerceIn(1, INPUT_SIZE)
        val left = transform.padX.roundToInt()
        val top = transform.padY.roundToInt()

        val letterboxed = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        try {
            val canvas = Canvas(letterboxed)
            canvas.drawColor(Color.rgb(LETTERBOX_PAD_VALUE, LETTERBOX_PAD_VALUE, LETTERBOX_PAD_VALUE))
            val dst = Rect(left, top, left + newW, top + newH)
            canvas.drawBitmap(bitmap, null, dst, null)
            letterboxed.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        } finally {
            if (!letterboxed.isRecycled) runCatching { letterboxed.recycle() }
        }

        val planeSize = INPUT_SIZE * INPUT_SIZE
        val nchw = FloatArray(3 * planeSize)
        val inv255 = 1f / 255f
        for (idx in 0 until planeSize) {
            val argb = pixels[idx]
            nchw[idx] = ((argb shr 16) and 0xFF) * inv255
            nchw[planeSize + idx] = ((argb shr 8) and 0xFF) * inv255
            nchw[2 * planeSize + idx] = (argb and 0xFF) * inv255
        }
        return nchw to transform
    }

    /** Chạy suy luận `bgi_tree.onnx` trên ảnh toàn màn hình và trả về box Cổ Thụ có confidence cao nhất. */
    fun detect(
        context: Context,
        fullBitmap: Bitmap,
        confThreshold: Float = DEFAULT_CONF_THRESHOLD
    ): BgiTreeBox? {
        if (fullBitmap.isRecycled || fullBitmap.width < 16 || fullBitmap.height < 16) return null
        val session = obtainSession(context) ?: return null
        val env = ortEnv ?: return null
        val (nchw, transform) = runCatching { preprocessBitmapToNchw(fullBitmap) }.getOrNull() ?: return null

        return synchronized(sessionLock) {
            runCatching {
                val shape = longArrayOf(1L, 3L, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
                OnnxTensor.createTensor(env, FloatBuffer.wrap(nchw), shape).use { inputTensor ->
                    session.run(Collections.singletonMap(inputTensorName, inputTensor)).use { result ->
                        val outTensor = result[0] as? OnnxTensor ?: return@use null
                        val outShape = outTensor.info.shape
                        val floatBuf = outTensor.floatBuffer ?: return@use null
                        val rawOut = FloatArray(floatBuf.remaining())
                        floatBuf.get(rawOut)
                        decodeYoloOutputWithShape(
                            output = rawOut,
                            shape = outShape,
                            transform = transform,
                            confThreshold = confThreshold
                        ).firstOrNull()
                    }
                }
            }.getOrNull()
        }
    }

    /** Chụp trực tiếp khung hình hiện tại từ MediaProjection, chạy ONNX và giải phóng Bitmap ngay. */
    fun detectFromCurrentScreen(
        context: Context,
        confThreshold: Float = DEFAULT_CONF_THRESHOLD
    ): BgiTreeBox? {
        val capture = ScreenCaptureService.instance ?: return null
        val bmp = capture.cropRoiBitmap(0f, 0f, 1f, 1f) ?: return null
        return try {
            detect(context, bmp, confThreshold)
        } finally {
            if (!bmp.isRecycled) runCatching { bmp.recycle() }
        }
    }

    fun release() {
        synchronized(sessionLock) {
            runCatching { ortSession?.close() }
            ortSession = null
        }
    }
}
