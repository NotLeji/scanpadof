package com.leji.scanpadof.engine

import kotlin.math.roundToInt

/** Pure math helpers for low-RAM bitmap downsampling and PDF page scaling. */
object PdfMath {
    fun calculateInSampleSize(srcWidth: Int, srcHeight: Int, maxLongEdge: Int): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || maxLongEdge <= 0) return 1
        var inSampleSize = 1
        val longEdge = maxOf(srcWidth, srcHeight)
        while ((longEdge / (inSampleSize * 2)) >= maxLongEdge) {
            inSampleSize *= 2
        }
        return inSampleSize
    }

    fun targetDimensions(srcWidth: Int, srcHeight: Int, maxLongEdge: Int): Pair<Int, Int> {
        if (srcWidth <= 0 || srcHeight <= 0 || maxLongEdge <= 0) return 1 to 1
        val longEdge = maxOf(srcWidth, srcHeight)
        if (longEdge <= maxLongEdge) return srcWidth to srcHeight
        val scale = maxLongEdge.toFloat() / longEdge.toFloat()
        return (srcWidth * scale).roundToInt().coerceAtLeast(1) to
            (srcHeight * scale).roundToInt().coerceAtLeast(1)
    }

    fun pdfPageHeightForWidth(imgWidth: Int, imgHeight: Int, pageWidthPts: Int = 595): Int {
        if (imgWidth <= 0 || imgHeight <= 0) return 842
        return ((pageWidthPts.toFloat() * imgHeight.toFloat()) / imgWidth.toFloat())
            .roundToInt()
            .coerceAtLeast(1)
    }
}
