package com.leji.scanpadof.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import com.leji.scanpadof.data.PageEntity
import com.leji.scanpadof.data.PdfQualityPreset
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

class PdfBuilder {
    fun buildPdf(
        pages: List<PageEntity>,
        preset: PdfQualityPreset,
        includeSearchableOcr: Boolean,
        outputFile: File,
    ) {
        outputFile.parentFile?.mkdirs()
        val pdfDocument = PdfDocument()
        val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
        val ocrPaint = Paint().apply {
            color = Color.TRANSPARENT
            isAntiAlias = false
        }

        try {
            pages.forEachIndexed { index, pageEntity ->
                val imgFile = File(pageEntity.imagePath)
                if (!imgFile.exists()) return@forEachIndexed

                val decoded = decodeScaledBitmap(imgFile, preset) ?: return@forEachIndexed
                try {
                    val pageWidth = 595
                    val pageHeight = PdfMath.pdfPageHeightForWidth(decoded.width, decoded.height, pageWidth)
                    val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, index + 1).create()
                    val page = pdfDocument.startPage(pageInfo)

                    page.canvas.drawBitmap(
                        decoded,
                        null,
                        Rect(0, 0, pageWidth, pageHeight),
                        imagePaint,
                    )

                    if (includeSearchableOcr && pageEntity.ocrLinesJson.isNotEmpty()) {
                        val ocr = PageOcrResult.fromJson(pageEntity.ocrLinesJson)
                        if (ocr != null && ocr.imageWidth > 0 && ocr.imageHeight > 0) {
                            val sx = pageWidth.toFloat() / ocr.imageWidth.toFloat()
                            val sy = pageHeight.toFloat() / ocr.imageHeight.toFloat()
                            ocr.lines.forEach { line ->
                                val boxHeight = ((line.bottom - line.top) * sy).coerceAtLeast(6f)
                                ocrPaint.textSize = boxHeight * 0.85f
                                page.canvas.drawText(
                                    line.text,
                                    line.left * sx,
                                    line.bottom * sy,
                                    ocrPaint,
                                )
                            }
                        }
                    }

                    pdfDocument.finishPage(page)
                } finally {
                    decoded.recycle()
                }
            }

            FileOutputStream(outputFile).use { out ->
                pdfDocument.writeTo(out)
            }
        } finally {
            pdfDocument.close()
        }
    }

    private fun decodeScaledBitmap(file: File, preset: PdfQualityPreset): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val sampleSize = PdfMath.calculateInSampleSize(
            bounds.outWidth,
            bounds.outHeight,
            preset.maxLongEdgePx,
        )
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val sampled = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
        val (targetW, targetH) = PdfMath.targetDimensions(
            sampled.width,
            sampled.height,
            preset.maxLongEdgePx,
        )
        val resized = if (sampled.width != targetW || sampled.height != targetH) {
            Bitmap.createScaledBitmap(sampled, targetW, targetH, true).also {
                if (it !== sampled) sampled.recycle()
            }
        } else {
            sampled
        }

        // Re-compress at preset JPEG quality so Email preset stays compact on low-end storage.
        val jpegStream = ByteArrayOutputStream()
        resized.compress(Bitmap.CompressFormat.JPEG, preset.jpegQuality, jpegStream)
        resized.recycle()
        val bytes = jpegStream.toByteArray()
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }
}
