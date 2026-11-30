package com.leji.scanpadof.engine

import kotlin.math.abs

/** Pure-Kotlin OCR post-processing helpers. */
object OcrPostProcess {

    /**
     * Clusters text boxes into visual rows (handling slight baseline skew) and sorts
     * top-to-bottom, left-to-right.
     */
    fun sortReadingOrder(lines: List<OcrLineBox>): List<OcrLineBox> {
        if (lines.size <= 1) return lines
        val sortedByTop = lines.sortedBy { (it.top + it.bottom) * 0.5f }
        val rows = mutableListOf<MutableList<OcrLineBox>>()

        for (line in sortedByTop) {
            val cy = (line.top + line.bottom) * 0.5f
            val h = (line.bottom - line.top).coerceAtLeast(1)
            val targetRow = rows.lastOrNull()?.let { lastRow ->
                val rowCy = lastRow.map { (it.top + it.bottom) * 0.5f }.average().toFloat()
                val rowH = lastRow.map { (it.bottom - it.top).coerceAtLeast(1) }.average().toFloat()
                if (abs(cy - rowCy) <= maxOf(h.toFloat(), rowH) * 0.55f) lastRow else null
            }
            if (targetRow != null) {
                targetRow += line
            } else {
                rows += mutableListOf(line)
            }
        }
        return rows.flatMap { row -> row.sortedBy { it.left } }
    }
}
