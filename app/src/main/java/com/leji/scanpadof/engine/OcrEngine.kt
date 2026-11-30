package com.leji.scanpadof.engine

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import kotlinx.coroutines.tasks.await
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

class OcrEngine {
    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    suspend fun recognizeFile(file: File, preClean: Boolean = true): PageOcrResult? {
        val raw = AppLogger.trace("OCR", "decode(${file.length() / 1024}KB)") {
            BitmapLoader.decodeOriented(file, maxLongEdge = 1600, config = Bitmap.Config.ARGB_8888)
        } ?: return null
        val inputBmp = if (preClean) {
            try {
                AppLogger.trace("OCR", "preCleanGrayscale(${raw.width}x${raw.height})") {
                    ImageEnhancer.enhanceBitmap(raw, ScanFilter.GRAYSCALE)
                }
            } finally {
                raw.recycle()
            }
        } else {
            raw
        }
        return try {
            val visionText = AppLogger.traceSuspend("OCR", "mlkitProcess(${inputBmp.width}x${inputBmp.height})") {
                recognizer.process(InputImage.fromBitmap(inputBmp, 0)).await()
            }
            val rawLines = visionText.textBlocks.flatMap { block ->
                block.lines.mapNotNull { line ->
                    val box = line.boundingBox ?: return@mapNotNull null
                    OcrLineBox(
                        text = line.text,
                        left = box.left,
                        top = box.top,
                        right = box.right,
                        bottom = box.bottom,
                    )
                }
            }
            val ordered = OcrPostProcess.sortReadingOrder(rawLines)
            val fullText = ordered.joinToString("\n") { it.text }.trim().ifBlank { visionText.text.trim() }
            AppLogger.d("OCR", "recognized lines=${ordered.size}, chars=${fullText.length}")
            PageOcrResult(
                imageWidth = inputBmp.width.coerceAtLeast(1),
                imageHeight = inputBmp.height.coerceAtLeast(1),
                fullText = fullText,
                lines = ordered,
            )
        } finally {
            inputBmp.recycle()
        }
    }
}
