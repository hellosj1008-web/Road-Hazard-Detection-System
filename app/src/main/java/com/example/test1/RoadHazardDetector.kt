package com.example.test1

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class RoadHazardDetector(context: Context) {

    var onResult: ((List<Detection>, Int, Int) -> Unit)? = null

    // Latest upright camera frame (original, no boxes), used for saving photos
    @Volatile var latestFrame: Bitmap? = null

    // Night enhancement: 0 = auto, 1 = always on, 2 = off
    @Volatile var nightMode = 0
    @Volatile var boostActive = false

    // Put YOUR class names here, in training order
    private val labels = listOf("pothole")

    private val interpreter: Interpreter
    private val inputW: Int
    private val inputH: Int
    private val channelsFirst: Boolean
    private val channels: Int
    private val boxes: Int
    private val inputBuffer: ByteBuffer
    private val pixels: IntArray
    private val output: Array<Array<FloatArray>>
    private val lut = IntArray(256)
    private val padBitmap: Bitmap
    private val padCanvas: Canvas
    private val padPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var coordsArePixels = false

    init {
        val fd = context.assets.openFd("best.tflite")
        val model = FileInputStream(fd.fileDescriptor).channel
            .map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
        interpreter = Interpreter(model, Interpreter.Options().apply { setNumThreads(4) })

        val inShape = interpreter.getInputTensor(0).shape()
        channelsFirst = inShape[1] == 3
        inputH = if (channelsFirst) inShape[2] else inShape[1]
        inputW = if (channelsFirst) inShape[3] else inShape[2]

        val outShape = interpreter.getOutputTensor(0).shape()
        channels = outShape[1]
        boxes = outShape[2]
        Log.d(TAG, "in=${inShape.toList()} out=${outShape.toList()}")

        inputBuffer = ByteBuffer.allocateDirect(4 * inputW * inputH * 3)
            .order(ByteOrder.nativeOrder())
        pixels = IntArray(inputW * inputH)
        output = Array(1) { Array(channels) { FloatArray(boxes) } }
        padBitmap = Bitmap.createBitmap(inputW, inputH, Bitmap.Config.ARGB_8888)
        padCanvas = Canvas(padBitmap)
    }

    fun createImageAnalyzer(): ImageAnalysis.Analyzer = ImageAnalysis.Analyzer { image ->
        try {
            detect(image)
        } catch (e: Exception) {
            Log.e(TAG, "Detection failed", e)
        } finally {
            image.close()
        }
    }

    private fun detect(image: ImageProxy) {
        val bitmap = image.toBitmap()
        val rotation = image.imageInfo.rotationDegrees
        val upright = if (rotation != 0) {
            Bitmap.createBitmap(
                bitmap, 0, 0, bitmap.width, bitmap.height,
                Matrix().apply { postRotate(rotation.toFloat()) }, true
            )
        } else bitmap

        // Letterbox: keep the aspect ratio, pad the rest with grey
        val srcW = upright.width
        val srcH = upright.height
        val scale = min(inputW.toFloat() / srcW, inputH.toFloat() / srcH)
        val newW = srcW * scale
        val newH = srcH * scale
        val dx = (inputW - newW) / 2f
        val dy = (inputH - newH) / 2f

        padCanvas.drawColor(Color.rgb(114, 114, 114))
        padCanvas.drawBitmap(upright, null, RectF(dx, dy, dx + newW, dy + newH), padPaint)
        padBitmap.getPixels(pixels, 0, inputW, 0, 0, inputW, inputH)

        // Night enhancement: brighten dark frames before the model sees them
        val mean = meanBrightness(dx.toInt(), dy.toInt(), (dx + newW).toInt(), (dy + newH).toInt())
        val boost = when (nightMode) {
            1 -> true
            2 -> false
            else -> mean < DARK_THRESHOLD
        }
        boostActive = boost
        buildLut(if (boost) mean else 255f)

        inputBuffer.rewind()
        if (channelsFirst) {
            for (p in pixels) inputBuffer.putFloat(lut[(p shr 16) and 0xFF] / 255f)
            for (p in pixels) inputBuffer.putFloat(lut[(p shr 8) and 0xFF] / 255f)
            for (p in pixels) inputBuffer.putFloat(lut[p and 0xFF] / 255f)
        } else {
            for (p in pixels) {
                inputBuffer.putFloat(lut[(p shr 16) and 0xFF] / 255f)
                inputBuffer.putFloat(lut[(p shr 8) and 0xFF] / 255f)
                inputBuffer.putFloat(lut[p and 0xFF] / 255f)
            }
        }

        interpreter.run(inputBuffer, output)

        val results = nms(parse(srcW, srcH, scale, dx, dy))
        latestFrame = upright
        onResult?.invoke(results, srcW, srcH)
    }

    // Average brightness (0..255) of the image area (not the grey padding)
    private fun meanBrightness(x0: Int, y0: Int, x1: Int, y1: Int): Float {
        var sum = 0L
        var n = 0
        val xe = min(x1, inputW)
        val ye = min(y1, inputH)
        var y = max(0, y0)
        while (y < ye) {
            var x = max(0, x0)
            while (x < xe) {
                val p = pixels[y * inputW + x]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                sum += (0.299f * r + 0.587f * g + 0.114f * b).toInt()
                n++
                x += 4
            }
            y += 4
        }
        return if (n == 0) 255f else sum.toFloat() / n
    }

    // Gamma curve that lifts the average brightness toward ~45%.
    // meanForGamma = 255 means "no boost" (identity curve).
    private fun buildLut(meanForGamma: Float) {
        val m = (meanForGamma / 255f).coerceIn(0.02f, 0.99f)
        val gamma = if (m >= 0.45f) 1.0f
        else (ln(0.45f) / ln(m)).coerceIn(MIN_GAMMA, 1.0f)
        for (i in 0..255) {
            lut[i] = (255f * (i / 255f).pow(gamma)).toInt().coerceIn(0, 255)
        }
    }

    private fun parse(srcW: Int, srcH: Int, scale: Float, dx: Float, dy: Float): List<Detection> {
        // Some exports give pixel coords, others 0..1. Once pixels are seen, it stays that way.
        if (!coordsArePixels && output[0][2].any { it > 1.5f }) coordsArePixels = true
        val mx = if (coordsArePixels) 1f else inputW.toFloat()
        val my = if (coordsArePixels) 1f else inputH.toFloat()
        val threshold = if (boostActive) NIGHT_CONFIDENCE else CONFIDENCE_THRESHOLD

        val list = ArrayList<Detection>()
        for (i in 0 until boxes) {
            var best = -1
            var bestScore = 0f
            for (c in 4 until channels) {
                val s = output[0][c][i]
                if (s > bestScore) { bestScore = s; best = c - 4 }
            }
            if (bestScore < threshold) continue

            val cx = output[0][0][i] * mx
            val cy = output[0][1][i] * my
            val w = output[0][2][i] * mx
            val h = output[0][3][i] * my

            // Map from the padded model input back to the original frame (0..1)
            val x1 = (((cx - w / 2) - dx) / scale / srcW).coerceIn(0f, 1f)
            val y1 = (((cy - h / 2) - dy) / scale / srcH).coerceIn(0f, 1f)
            val x2 = (((cx + w / 2) - dx) / scale / srcW).coerceIn(0f, 1f)
            val y2 = (((cy + h / 2) - dy) / scale / srcH).coerceIn(0f, 1f)
            if (x2 - x1 < 0.005f || y2 - y1 < 0.005f) continue

            list.add(
                Detection(labels.getOrElse(best) { "class $best" }, bestScore, RectF(x1, y1, x2, y2))
            )
        }
        return list
    }

    // Non-max suppression: removes overlapping duplicate boxes
    private fun nms(dets: List<Detection>): List<Detection> {
        val sorted = dets.sortedByDescending { it.score }.toMutableList()
        val keep = ArrayList<Detection>()
        while (sorted.isNotEmpty()) {
            val top = sorted.removeAt(0)
            keep.add(top)
            sorted.removeAll { it.label == top.label && iou(it.box, top.box) > IOU_THRESHOLD }
        }
        return keep
    }

    private fun iou(a: RectF, b: RectF): Float {
        val l = max(a.left, b.left); val t = max(a.top, b.top)
        val r = min(a.right, b.right); val bt = min(a.bottom, b.bottom)
        val inter = max(0f, r - l) * max(0f, bt - t)
        val union = a.width() * a.height() + b.width() * b.height() - inter
        return if (union <= 0f) 0f else inter / union
    }

    fun close() = interpreter.close()

    companion object {
        private const val TAG = "RoadHazardDetector"
        private const val CONFIDENCE_THRESHOLD = 0.4f   // boxes drawn in daylight
        private const val NIGHT_CONFIDENCE = 0.4f       // boxes drawn when night boost is active
        private const val IOU_THRESHOLD = 0.6f          // higher = keeps neighbouring potholes
        private const val DARK_THRESHOLD = 90f
        private const val MIN_GAMMA = 0.4f
    }
}