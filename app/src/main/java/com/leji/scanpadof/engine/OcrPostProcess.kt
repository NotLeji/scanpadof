package com.leji.scanpadof.engine

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure-Kotlin post-processing for DBNet text detection, CTC recognition decoding,
 * and visual reading-order sorting.
 */
object OcrPostProcess {

    data class RawTextBox(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    )

    fun extractTextBoxes(
        probMap: FloatArray,
        mapW: Int,
        mapH: Int,
        origW: Int,
        origH: Int,
        binThreshold: Float = 0.30f,
        boxThreshold: Float = 0.50f,
        unclipRatio: Float = 1.6f,
    ): List<RawTextBox> {
        if (mapW <= 0 || mapH <= 0 || origW <= 0 || origH <= 0 || probMap.size < mapW * mapH) {
            return emptyList()
        }
        val visited = BooleanArray(mapW * mapH)
        val queue = IntArray(mapW * mapH)
        val boxes = mutableListOf<RawTextBox>()
        val scaleX = origW.toFloat() / mapW.toFloat()
        val scaleY = origH.toFloat() / mapH.toFloat()

        for (sy in 0 until mapH) {
            for (sx in 0 until mapW) {
                val startIdx = sy * mapW + sx
                if (visited[startIdx] || probMap[startIdx] < binThreshold) continue

                var head = 0
                var tail = 0
                queue[tail++] = startIdx
                visited[startIdx] = true

                var minX = sx
                var maxX = sx
                var minY = sy
                var maxY = sy
                var probSum = 0f

                while (head < tail) {
                    val idx = queue[head++]
                    probSum += probMap[idx]
                    val cx = idx % mapW
                    val cy = idx / mapW
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    for (dy in -1..1) {
                        val ny = cy + dy
                        if (ny !in 0 until mapH) continue
                        for (dx in -1..1) {
                            val nx = cx + dx
                            if (nx !in 0 until mapW) continue
                            val nIdx = ny * mapW + nx
                            if (!visited[nIdx] && probMap[nIdx] >= binThreshold) {
                                visited[nIdx] = true
                                queue[tail++] = nIdx
                            }
                        }
                    }
                }

                val boxW = maxX - minX + 1
                val boxH = maxY - minY + 1
                if (boxW < 3 || boxH < 3) continue
                val meanScore = probSum / tail.toFloat()
                if (meanScore < boxThreshold) continue

                // Approximate DBNet polygon unclip expansion proportional to short side.
                val shortSide = minOf(boxW, boxH).toFloat()
                val padX = shortSide * (unclipRatio - 1f) * 0.45f
                val padY = shortSide * (unclipRatio - 1f) * 0.55f

                val left = ((minX - padX) * scaleX).roundToInt().coerceIn(0, origW - 1)
                val top = ((minY - padY) * scaleY).roundToInt().coerceIn(0, origH - 1)
                val right = ((maxX + 1 + padX) * scaleX).roundToInt().coerceIn(left + 1, origW)
                val bottom = ((maxY + 1 + padY) * scaleY).roundToInt().coerceIn(top + 1, origH)
                if (right - left >= 4 && bottom - top >= 4) {
                    boxes += RawTextBox(left = left, top = top, right = right, bottom = bottom)
                }
            }
        }
        return boxes
    }

    fun ctcGreedyDecode(
        logits: FloatArray,
        timeSteps: Int,
        vocabSize: Int,
        dict: List<String>,
    ): Pair<String, Float> {
        if (timeSteps <= 0 || vocabSize <= 1 || logits.size < timeSteps * vocabSize) {
            return "" to 0f
        }
        val sb = StringBuilder()
        var prevIdx = -1
        var confSum = 0f
        var charCount = 0

        for (t in 0 until timeSteps) {
            val offset = t * vocabSize
            var bestIdx = 0
            var bestVal = logits[offset]
            for (c in 1 until vocabSize) {
                val v = logits[offset + c]
                if (v > bestVal) {
                    bestVal = v
                    bestIdx = c
                }
            }
            if (bestIdx != 0 && bestIdx != prevIdx) {
                val ch = when {
                    bestIdx <= dict.size -> dict[bestIdx - 1]
                    bestIdx == dict.size + 1 -> " "
                    else -> ""
                }
                if (ch.isNotEmpty()) {
                    sb.append(ch)
                    confSum += bestVal
                    charCount++
                }
            }
            prevIdx = bestIdx
        }
        val avgConf = if (charCount > 0) confSum / charCount else 0f
        return sb.toString().trim() to avgConf
    }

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
