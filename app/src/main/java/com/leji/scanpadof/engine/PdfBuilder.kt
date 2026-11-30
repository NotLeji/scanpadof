package com.leji.scanpadof.engine

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import com.leji.scanpadof.data.PageEntity
import com.leji.scanpadof.data.PdfQualityPreset
import java.io.File
import java.io.FileOutputStream

class PdfBuilder {
    fun buildPdf(
        pages: List<PageEntity>,
        preset: PdfQualityPreset,
        includeSearchableOcr: Boolean,
        outputFile: File,
    ) {
        val parent = outputFile.parentFile?.apply { mkdirs() }
        val tempFile = File(parent, "${outputFile.name}.tmp")
        val pdfDocument = PdfDocument()
        val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
        val ocrPaint = Paint().apply {
            // Minimum non-zero alpha prevents SkPDF from culling invisible text while staying invisible visually.
            color = Color.argb(1, 0, 0, 0)
            isAntiAlias = false
        }

        var writtenPages = 0
        try {
            pages.forEachIndexed { idx, pageEntity ->
                val imgFile = File(pageEntity.imagePath)
                val decoded = AppLogger.trace("Pdf", "decodePage${idx + 1}(${preset.maxLongEdgePx}px)") {
                    BitmapLoader.decodeOriented(
                        file = imgFile,
                        maxLongEdge = preset.maxLongEdgePx,
                        config = Bitmap.Config.ARGB_8888,
                    )
                } ?: return@forEachIndexed

                try {
                    writtenPages++
                    val pageWidth = 595
                    val pageHeight = PdfMath.pdfPageHeightForWidth(decoded.width, decoded.height, pageWidth)
                    val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, writtenPages).create()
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
                                if (line.text.isBlank()) return@forEach
                                val boxHeight = ((line.bottom - line.top) * sy).coerceAtLeast(6f)
                                val targetWidth = (line.right - line.left) * sx
                                ocrPaint.textScaleX = 1f
                                ocrPaint.textSize = boxHeight * 0.85f
                                ocrPaint.textScaleX = PdfMath.computeTextScaleX(
                                    measuredWidth = ocrPaint.measureText(line.text),
                                    targetBoxWidth = targetWidth,
                                )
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

            check(writtenPages > 0) { "No readable page images to export." }
            AppLogger.trace("Pdf", "writePdf(pages=$writtenPages)") {
                FileOutputStream(tempFile).use { out ->
                    pdfDocument.writeTo(out)
                }
            }
            if (outputFile.exists() && !outputFile.delete()) {
                error("Could not replace existing PDF: ${outputFile.name}")
            }
            if (!tempFile.renameTo(outputFile)) {
                tempFile.copyTo(outputFile, overwrite = true)
                tempFile.delete()
            }
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        } finally {
            pdfDocument.close()
        }
    }
}
