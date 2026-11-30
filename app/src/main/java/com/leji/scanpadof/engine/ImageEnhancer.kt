package com.leji.scanpadof.engine

import android.graphics.Bitmap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure-Kotlin CamScanner-style document enhancement engine.
 * Uses precomputed tone LUTs, fixed-point integer math, multi-core strip parallelism,
 * and a 3-row rolling unsharp buffer to minimize GC churn and runtime latency.
 */
object ImageEnhancer {

    private val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    private val stripPool by lazy {
        Executors.newFixedThreadPool(workerCount) { r ->
            Thread(r, "scanpadof-enhance").apply { isDaemon = true }
        }
    }

    private val MAGIC_LUT = IntArray(256) { lum ->
        when {
            lum >= 212 -> 255
            lum <= 24 -> (lum * 0.55f).roundToInt()
            else -> {
                val t = (lum - 24f) / (212f - 24f)
                val s = t * t * (3f - 2f * t)
                (13f + s * 242f).roundToInt().coerceIn(0, 255)
            }
        }
    }

    private val CRISP_LUT = IntArray(256) { lum ->
        when {
            lum >= 200 -> 255
            lum <= 135 -> 0
            else -> {
                val t = (lum - 135f) / 65f
                val s = t * t * (3f - 2f * t)
                (s * 255f).roundToInt().coerceIn(0, 255)
            }
        }
    }

    private val GRAY_LUT = IntArray(256) { lum ->
        (((lum - 18) * 255) / 220).coerceIn(0, 255)
    }

    /**
     * Enhances [source]. Mutates [source] in place when it is already a mutable ARGB_8888
     * bitmap to avoid duplicating large ~16MB buffers.
     */
    fun enhanceBitmap(source: Bitmap, filter: ScanFilter): Bitmap {
        if (filter == ScanFilter.ORIGINAL) {
            return if (source.config == Bitmap.Config.ARGB_8888) source else source.copy(Bitmap.Config.ARGB_8888, false)
        }
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        enhancePixels(pixels, w, h, filter)
        val out = if (source.isMutable && source.config == Bitmap.Config.ARGB_8888) {
            source
        } else {
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    /** In-place ARGB pixel enhancement. Pure Kotlin so JVM unit tests run without Robolectric. */
    fun enhancePixels(pixels: IntArray, width: Int, height: Int, filter: ScanFilter) {
        if (filter == ScanFilter.ORIGINAL || width <= 0 || height <= 0 || pixels.size < width * height) {
            return
        }

        val dsW = (width / 4).coerceIn(24, 400).coerceAtMost(width)
        val dsH = (height / 4).coerceIn(24, 400).coerceAtMost(height)
        val bgR = IntArray(dsW * dsH)
        val bgG = IntArray(dsW * dsH)
        val bgB = IntArray(dsW * dsH)

        downsampleBrightEnvelope(pixels, width, height, dsW, dsH, bgR, bgG, bgB)
        val radius = (minOf(dsW, dsH) / 24).coerceIn(4, 14)
        morphClose2D(bgR, dsW, dsH, radius)
        morphClose2D(bgG, dsW, dsH, radius)
        morphClose2D(bgB, dsW, dsH, radius)
        smoothGrid3x3(bgR, dsW, dsH)
        smoothGrid3x3(bgG, dsW, dsH)
        smoothGrid3x3(bgB, dsW, dsH)

        val stepXFixed = ((dsW - 1) shl 16) / (width - 1).coerceAtLeast(1)
        val stepYFixed = ((dsH - 1) shl 16) / (height - 1).coerceAtLeast(1)

        if (workerCount > 1 && height >= 120 && width * height >= 32_768) {
            val latch = CountDownLatch(workerCount)
            val rowsPerStrip = (height + workerCount - 1) / workerCount
            for (s in 0 until workerCount) {
                val yStart = s * rowsPerStrip
                val yEnd = minOf(height, yStart + rowsPerStrip)
                if (yStart >= yEnd) {
                    latch.countDown()
                    continue
                }
                stripPool.execute {
                    try {
                        enhanceStrip(pixels, width, yStart, yEnd, dsW, dsH, bgR, bgG, bgB, stepXFixed, stepYFixed, filter)
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await()
        } else {
            enhanceStrip(pixels, width, 0, height, dsW, dsH, bgR, bgG, bgB, stepXFixed, stepYFixed, filter)
        }

        if (width >= 3 && height >= 3) {
            val sharpFixed = if (filter == ScanFilter.CRISP_BW) 64 else 108 // 0.25x / 0.42x in 8-bit fixed-point
            applyEdgeAwareUnsharpRolling(pixels, width, height, sharpFixed)
        }
    }

    private fun enhanceStrip(
        pixels: IntArray,
        width: Int,
        yStart: Int,
        yEnd: Int,
        dsW: Int,
        dsH: Int,
        bgR: IntArray,
        bgG: IntArray,
        bgB: IntArray,
        stepXFixed: Int,
        stepYFixed: Int,
        filter: ScanFilter,
    ) {
        val maxGx = dsW - 1
        val maxGy = dsH - 1
        for (y in yStart until yEnd) {
            val gyFixed = y * stepYFixed
            val y0 = (gyFixed ushr 16).coerceAtMost(maxGy)
            val y1 = (y0 + 1).coerceAtMost(maxGy)
            val fy = (gyFixed ushr 8) and 0xFF
            val row = y * width
            val bgRow0 = y0 * dsW
            val bgRow1 = y1 * dsW

            for (x in 0 until width) {
                val gxFixed = x * stepXFixed
                val x0 = (gxFixed ushr 16).coerceAtMost(maxGx)
                val x1 = (x0 + 1).coerceAtMost(maxGx)
                val fx = (gxFixed ushr 8) and 0xFF

                val estR = bilerpFixed(bgR, bgRow0, bgRow1, x0, x1, fx, fy).coerceAtLeast(48)
                val estG = bilerpFixed(bgG, bgRow0, bgRow1, x0, x1, fx, fy).coerceAtLeast(48)
                val estB = bilerpFixed(bgB, bgRow0, bgRow1, x0, x1, fx, fy).coerceAtLeast(48)

                val c = pixels[row + x]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF

                val nr = ((r * 255) / estR).coerceIn(0, 255)
                val ng = ((g * 255) / estG).coerceIn(0, 255)
                val nb = ((b * 255) / estB).coerceIn(0, 255)
                val lum = (77 * nr + 150 * ng + 29 * nb) ushr 8

                pixels[row + x] = when (filter) {
                    ScanFilter.MAGIC_COLOR -> {
                        val maxC = maxOf(nr, ng, nb)
                        val minC = minOf(nr, ng, nb)
                        if (lum >= 212 && maxC - minC <= 28) {
                            -0x1
                        } else {
                            val targetLum = MAGIC_LUT[lum]
                            val scaleFixed = if (lum > 0) (targetLum shl 8) / lum else 0
                            val sr = (nr * scaleFixed) ushr 8
                            val sg = (ng * scaleFixed) ushr 8
                            val sb = (nb * scaleFixed) ushr 8
                            val mean = (sr + sg + sb) / 3
                            val outR = (mean + (((sr - mean) * 328) shr 8)).coerceIn(0, 255)
                            val outG = (mean + (((sg - mean) * 328) shr 8)).coerceIn(0, 255)
                            val outB = (mean + (((sb - mean) * 328) shr 8)).coerceIn(0, 255)
                            (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
                        }
                    }

                    ScanFilter.CRISP_BW -> {
                        val bw = CRISP_LUT[lum]
                        (0xFF shl 24) or (bw shl 16) or (bw shl 8) or bw
                    }

                    ScanFilter.GRAYSCALE -> {
                        val gray = GRAY_LUT[lum]
                        (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
                    }

                    ScanFilter.ORIGINAL -> c
                }
            }
        }
    }

    private fun bilerpFixed(
        grid: IntArray,
        row0: Int,
        row1: Int,
        x0: Int,
        x1: Int,
        fx: Int,
        fy: Int,
    ): Int {
        val v00 = grid[row0 + x0]
        val v10 = grid[row0 + x1]
        val v01 = grid[row1 + x0]
        val v11 = grid[row1 + x1]
        val top = v00 + (((v10 - v00) * fx) shr 8)
        val bot = v01 + (((v11 - v01) * fx) shr 8)
        return top + (((bot - top) * fy) shr 8)
    }

    private fun downsampleBrightEnvelope(
        pixels: IntArray,
        w: Int,
        h: Int,
        dsW: Int,
        dsH: Int,
        outR: IntArray,
        outG: IntArray,
        outB: IntArray,
    ) {
        for (dy in 0 until dsH) {
            val y0 = (dy * h) / dsH
            val y1 = (((dy + 1) * h) / dsH).coerceAtLeast(y0 + 1)
            for (dx in 0 until dsW) {
                val x0 = (dx * w) / dsW
                val x1 = (((dx + 1) * w) / dsW).coerceAtLeast(x0 + 1)
                var bestLum = -1
                var bestColor = 0
                for (y in y0 until y1) {
                    val row = y * w
                    for (x in x0 until x1) {
                        val c = pixels[row + x]
                        val lum = ((c ushr 16) and 0xFF) * 77 + ((c ushr 8) and 0xFF) * 150 + (c and 0xFF) * 29
                        if (lum > bestLum) {
                            bestLum = lum
                            bestColor = c
                        }
                    }
                }
                val idx = dy * dsW + dx
                outR[idx] = (bestColor ushr 16) and 0xFF
                outG[idx] = (bestColor ushr 8) and 0xFF
                outB[idx] = bestColor and 0xFF
            }
        }
    }

    private fun morphClose2D(data: IntArray, w: Int, h: Int, radius: Int) {
        val tmp = IntArray(w * h)
        val deque = IntArray(maxOf(w, h))
        morph1D(data, tmp, w, h, radius, findMax = true, horizontal = true, deque = deque)
        morph1D(tmp, data, w, h, radius, findMax = true, horizontal = false, deque = deque)
        morph1D(data, tmp, w, h, radius, findMax = false, horizontal = true, deque = deque)
        morph1D(tmp, data, w, h, radius, findMax = false, horizontal = false, deque = deque)
    }

    private fun morph1D(
        src: IntArray,
        dst: IntArray,
        w: Int,
        h: Int,
        radius: Int,
        findMax: Boolean,
        horizontal: Boolean,
        deque: IntArray,
    ) {
        val outer = if (horizontal) h else w
        val inner = if (horizontal) w else h

        for (o in 0 until outer) {
            var head = 0
            var tail = 0
            fun getVal(i: Int): Int = if (horizontal) src[o * w + i] else src[i * w + o]
            fun setVal(i: Int, v: Int) {
                if (horizontal) dst[o * w + i] = v else dst[i * w + o] = v
            }

            for (i in 0 until inner + radius) {
                if (i < inner) {
                    val v = getVal(i)
                    while (tail > head) {
                        val lastV = getVal(deque[tail - 1])
                        if (if (findMax) lastV <= v else lastV >= v) tail-- else break
                    }
                    deque[tail++] = i
                }
                val outIdx = i - radius
                if (outIdx >= 0) {
                    val winStart = outIdx - radius
                    while (head < tail && deque[head] < winStart) head++
                    setVal(outIdx, getVal(deque[head]))
                }
            }
        }
    }

    private fun smoothGrid3x3(grid: IntArray, cols: Int, rows: Int) {
        val copy = grid.copyOf()
        for (y in 0 until rows) {
            for (x in 0 until cols) {
                var sum = 0
                var count = 0
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny !in 0 until rows) continue
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx !in 0 until cols) continue
                        sum += copy[ny * cols + nx]
                        count++
                    }
                }
                grid[y * cols + x] = sum / count
            }
        }
    }

    /** 3-row rolling luma unsharp mask (~28KB vs 16MB full-image buffer). */
    private fun applyEdgeAwareUnsharpRolling(pixels: IntArray, w: Int, h: Int, amountFixed: Int) {
        var rowPrev = IntArray(w)
        var rowCurr = IntArray(w)
        var rowNext = IntArray(w)
        fillLumaRow(pixels, w, 0, rowPrev)
        fillLumaRow(pixels, w, 1, rowCurr)

        for (y in 1 until h - 1) {
            fillLumaRow(pixels, w, y + 1, rowNext)
            val rowOffset = y * w
            for (x in 1 until w - 1) {
                val center = rowCurr[x]
                val avg = (rowPrev[x] + rowCurr[x - 1] + rowCurr[x + 1] + rowNext[x]) ushr 2
                val diff = center - avg
                if (abs(diff) < 8) continue
                val delta = (diff * amountFixed) shr 8
                if (delta == 0) continue

                val c = pixels[rowOffset + x]
                val r = (((c ushr 16) and 0xFF) + delta).coerceIn(0, 255)
                val g = (((c ushr 8) and 0xFF) + delta).coerceIn(0, 255)
                val b = ((c and 0xFF) + delta).coerceIn(0, 255)
                pixels[rowOffset + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            val tmp = rowPrev
            rowPrev = rowCurr
            rowCurr = rowNext
            rowNext = tmp
        }
    }

    private fun fillLumaRow(pixels: IntArray, w: Int, y: Int, dst: IntArray) {
        val offset = y * w
        for (x in 0 until w) {
            val c = pixels[offset + x]
            dst[x] = (((c ushr 16) and 0xFF) * 77 + ((c ushr 8) and 0xFF) * 150 + (c and 0xFF) * 29) ushr 8
        }
    }
}
