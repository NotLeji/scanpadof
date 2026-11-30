package com.leji.scanpadof.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

data class OcrLineBox(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

data class PageOcrResult(
    val imageWidth: Int,
    val imageHeight: Int,
    val fullText: String,
    val lines: List<OcrLineBox>,
) {
    companion object {
        fun toJson(result: PageOcrResult): String {
            val root = JSONObject()
            root.put("w", result.imageWidth)
            root.put("h", result.imageHeight)
            val arr = JSONArray()
            result.lines.forEach { line ->
                arr.put(
                    JSONObject().apply {
                        put("t", line.text)
                        put("l", line.left)
                        put("top", line.top)
                        put("r", line.right)
                        put("b", line.bottom)
                    },
                )
            }
            root.put("lines", arr)
            return root.toString()
        }

        fun fromJson(json: String): PageOcrResult? {
            if (json.isBlank()) return null
            return runCatching {
                val root = JSONObject(json)
                val w = root.getInt("w")
                val h = root.getInt("h")
                val arr = root.getJSONArray("lines")
                val lines = buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        add(
                            OcrLineBox(
                                text = o.getString("t"),
                                left = o.getInt("l"),
                                top = o.getInt("top"),
                                right = o.getInt("r"),
                                bottom = o.getInt("b"),
                            ),
                        )
                    }
                }
                PageOcrResult(
                    imageWidth = w,
                    imageHeight = h,
                    fullText = lines.joinToString("\n") { it.text },
                    lines = lines,
                )
            }.getOrNull()
        }
    }
}

/**
 * Offline PaddleOCR/RapidOCR engine powered by ONNX Runtime Android.
 * Uses PP-OCRv4 DBNet detection + PP-OCRv5 Latin mobile recognition.
 */
class OcrEngine(private val context: Context) : AutoCloseable {
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

    private val sessionLock = Any()
    private var detSession: OrtSession? = null
    private var recSession: OrtSession? = null
    private var dictCache: List<String>? = null
    private var recInputHeight: Int = 48

    private fun ensureInitialized() {
        synchronized(sessionLock) {
            if (detSession != null && recSession != null && dictCache != null) return
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(4)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            val detBytes = context.assets.open("ocr/det.onnx").use { it.readBytes() }
            val recBytes = context.assets.open("ocr/rec_latin.onnx").use { it.readBytes() }
            val dict = context.assets.open("ocr/latin_dict.txt").bufferedReader().use { reader ->
                reader.readLines()
            }

            val rec = env.createSession(recBytes, opts)
            val det = env.createSession(detBytes, opts)
            val modelH = (rec.inputInfo.values.firstOrNull()?.info as? TensorInfo)
                ?.shape
                ?.getOrNull(2)
                ?.toInt()
                ?.takeIf { it == 32 || it == 48 }
                ?: 48

            detSession = det
            recSession = rec
            dictCache = dict
            recInputHeight = modelH
        }
    }

    fun recognizeFile(file: File): PageOcrResult? {
        val bitmap = BitmapLoader.decodeOriented(file, maxLongEdge = 1600, config = Bitmap.Config.ARGB_8888)
            ?: return null
        return try {
            ensureInitialized()
            val det = checkNotNull(detSession)
            val rec = checkNotNull(recSession)
            val dict = checkNotNull(dictCache)

            val boxes = detectTextLines(det, bitmap)
            val recognized = boxes.mapNotNull { box ->
                val cropW = (box.right - box.left).coerceAtLeast(1)
                val cropH = (box.bottom - box.top).coerceAtLeast(1)
                val crop = Bitmap.createBitmap(bitmap, box.left, box.top, cropW, cropH)
                try {
                    val (text, _) = recognizeLine(rec, dict, crop, recInputHeight)
                    if (text.isBlank()) null else OcrLineBox(text, box.left, box.top, box.right, box.bottom)
                } finally {
                    crop.recycle()
                }
            }
            val ordered = OcrPostProcess.sortReadingOrder(recognized)
            PageOcrResult(
                imageWidth = bitmap.width.coerceAtLeast(1),
                imageHeight = bitmap.height.coerceAtLeast(1),
                fullText = ordered.joinToString("\n") { it.text },
                lines = ordered,
            )
        } finally {
            bitmap.recycle()
        }
    }

    private fun detectTextLines(session: OrtSession, bitmap: Bitmap): List<OcrPostProcess.RawTextBox> {
        val (scaledW, scaledH) = PdfMath.targetDimensions(bitmap.width, bitmap.height, 960)
        val detW = (((scaledW + 31) / 32) * 32).coerceAtLeast(32)
        val detH = (((scaledH + 31) / 32) * 32).coerceAtLeast(32)

        val resized = if (bitmap.width != detW || bitmap.height != detH) {
            Bitmap.createScaledBitmap(bitmap, detW, detH, true)
        } else {
            bitmap
        }

        val planeSize = detW * detH
        val pixels = IntArray(planeSize)
        val inputData = FloatArray(3 * planeSize)
        try {
            resized.getPixels(pixels, 0, detW, 0, 0, detW, detH)
        } finally {
            if (resized !== bitmap) resized.recycle()
        }

        val meanR = 0.485f; val meanG = 0.456f; val meanB = 0.406f
        val stdR = 0.229f; val stdG = 0.224f; val stdB = 0.225f
        for (i in 0 until planeSize) {
            val c = pixels[i]
            val r = ((c ushr 16) and 0xFF) / 255f
            val g = ((c ushr 8) and 0xFF) / 255f
            val b = (c and 0xFF) / 255f
            inputData[i] = (r - meanR) / stdR
            inputData[planeSize + i] = (g - meanG) / stdG
            inputData[2 * planeSize + i] = (b - meanB) / stdB
        }

        val inputName = session.inputNames.first()
        OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(inputData),
            longArrayOf(1L, 3L, detH.toLong(), detW.toLong()),
        ).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { results ->
                val outTensor = results[0] as OnnxTensor
                val buf = outTensor.floatBuffer
                val probMap = FloatArray(buf.remaining())
                buf.get(probMap)
                return OcrPostProcess.extractTextBoxes(
                    probMap = probMap,
                    mapW = detW,
                    mapH = detH,
                    origW = bitmap.width,
                    origH = bitmap.height,
                )
            }
        }
    }

    private fun recognizeLine(
        session: OrtSession,
        dict: List<String>,
        crop: Bitmap,
        targetH: Int,
    ): Pair<String, Float> {
        val ratio = targetH.toFloat() / crop.height.coerceAtLeast(1).toFloat()
        val resizedW = ceil((crop.width * ratio).toDouble()).toInt().coerceIn(8, 1024)
        val paddedW = (((resizedW + 7) / 8) * 8).coerceAtLeast(32)

        val scaled = Bitmap.createScaledBitmap(crop, resizedW, targetH, true)
        val pixels = IntArray(resizedW * targetH)
        try {
            scaled.getPixels(pixels, 0, resizedW, 0, 0, resizedW, targetH)
        } finally {
            if (scaled !== crop) scaled.recycle()
        }

        val planeSize = targetH * paddedW
        val inputData = FloatArray(3 * planeSize)
        for (y in 0 until targetH) {
            val srcRow = y * resizedW
            val dstRow = y * paddedW
            for (x in 0 until resizedW) {
                val c = pixels[srcRow + x]
                val r = ((c ushr 16) and 0xFF) / 127.5f - 1f
                val g = ((c ushr 8) and 0xFF) / 127.5f - 1f
                val b = (c and 0xFF) / 127.5f - 1f
                val dstIdx = dstRow + x
                inputData[dstIdx] = r
                inputData[planeSize + dstIdx] = g
                inputData[2 * planeSize + dstIdx] = b
            }
        }

        val inputName = session.inputNames.first()
        OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(inputData),
            longArrayOf(1L, 3L, targetH.toLong(), paddedW.toLong()),
        ).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { results ->
                val outTensor = results[0] as OnnxTensor
                val shape = outTensor.info.shape
                val timeSteps = shape.getOrNull(1)?.toInt() ?: 0
                val vocabSize = shape.getOrNull(2)?.toInt() ?: 0
                val buf = outTensor.floatBuffer
                val logits = FloatArray(buf.remaining())
                buf.get(logits)
                return OcrPostProcess.ctcGreedyDecode(logits, timeSteps, vocabSize, dict)
            }
        }
    }

    override fun close() {
        synchronized(sessionLock) {
            detSession?.close()
            recSession?.close()
            detSession = null
            recSession = null
        }
    }
}
