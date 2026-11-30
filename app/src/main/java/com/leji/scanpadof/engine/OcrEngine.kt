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

    suspend fun recognizeFile(file: File): PageOcrResult? {
        val bitmap = BitmapLoader.decodeOriented(file, maxLongEdge = 1600, config = Bitmap.Config.ARGB_8888)
            ?: return null
        return try {
            val visionText = recognizer.process(InputImage.fromBitmap(bitmap, 0)).await()
            val lines = visionText.textBlocks.flatMap { block ->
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
            PageOcrResult(
                imageWidth = bitmap.width.coerceAtLeast(1),
                imageHeight = bitmap.height.coerceAtLeast(1),
                fullText = visionText.text.trim(),
                lines = lines,
            )
        } finally {
            bitmap.recycle()
        }
    }
}
