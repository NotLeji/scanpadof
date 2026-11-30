package com.leji.scanpadof.engine

import android.graphics.Bitmap
import kotlin.math.roundToInt

/**
 * Pure-Kotlin CamScanner-style document enhancement engine.
 * Removes uneven shadows and paper tint via coarse local illumination estimation,
 * then applies filter-specific contrast curves and unsharp masking.
 */
object ImageEnhancer {

    fun enhanceBitmap(source: Bitmap, filter: ScanFilter): Bitmap {
        if (filter == ScanFilter.ORIGINAL) {
            return if (source.config == Bitmap.Config.ARGB_8888 && source.isMutable) {
                source.copy(Bitmap.Config.ARGB_8888, true)
            } else {
                source.copy(Bitmap.Config.ARGB_8888, false)
            }
        }
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        enhancePixels(pixels, w, h, filter)
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, w, 0, 0, w, h)
        }
    }

    /**
     * In-place ARGB pixel enhancement. Separated from Android Bitmap for fast JVM tests.
     */
    fun enhancePixels(pixels: IntArray, width: Int, height: Int, filter: ScanFilter) {
        if (filter == ScanFilter.ORIGINAL || width <= 0 || height <= 0 || pixels.size < width * height) {
            return
        }

        val gridCols = (width / 40).coerceIn(6, 36)
        val gridRows = (height / 40).coerceIn(6, 36)
        val bgR = IntArray(gridCols * gridRows)
        val bgG = IntArray(gridCols * gridRows)
        val bgB = IntArray(gridCols * gridRows)
        estimateBackgroundGrid(pixels, width, height, gridCols, gridRows, bgR, bgG, bgB)
        smoothGrid3x3(bgR, gridCols, gridRows)
        smoothGrid3x3(bgG, gridCols, gridRows)
        smoothGrid3x3(bgB, gridCols, gridRows)

        val lumaOut = IntArray(width * height)
        val stepX = (gridCols - 1).toFloat() / (width - 1).coerceAtLeast(1)
        val stepY = (gridRows - 1).toFloat() / (height - 1).coerceAtLeast(1)

        for (y in 0 until height) {
            val gy = (y * stepY).coerceIn(0f, (gridRows - 1).toFloat())
            val y0 = gy.toInt().coerceAtMost(gridRows - 1)
            val y1 = (y0 + 1).coerceAtMost(gridRows - 1)
            val fy = gy - y0
            val row = y * width

            for (x in 0 until width) {
                val gx = (x * stepX).coerceIn(0f, (gridCols - 1).toFloat())
                val x0 = gx.toInt().coerceAtMost(gridCols - 1)
                val x1 = (x0 + 1).coerceAtMost(gridCols - 1)
                val fx = gx - x0

                val estR = bilerp(bgR, gridCols, x0, y0, x1, y1, fx, fy).coerceAtLeast(48)
                val estG = bilerp(bgG, gridCols, x0, y0, x1, y1, fx, fy).coerceAtLeast(48)
                val estB = bilerp(bgB, gridCols, x0, y0, x1, y1, fx, fy).coerceAtLeast(48)

                val c = pixels[row + x]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF

                val nr = ((r * 255) / estR).coerceIn(0, 255)
                val ng = ((g * 255) / estG).coerceIn(0, 255)
                val nb = ((b * 255) / estB).coerceIn(0, 255)
                val lum = (77 * nr + 150 * ng + 29 * nb) ushr 8

                when (filter) {
                    ScanFilter.MAGIC_COLOR -> {
                        val targetLum = magicToneCurve(lum)
                        val scale = if (lum > 0) targetLum.toFloat() / lum.toFloat() else 0f
                        val sr = (nr * scale)
                        val sg = (ng * scale)
                        val sb = (nb * scale)
                        val mean = (sr + sg + sb) / 3f
                        val sat = 1.24f
                        val outR = (mean + (sr - mean) * sat).roundToInt().coerceIn(0, 255)
                        val outG = (mean + (sg - mean) * sat).roundToInt().coerceIn(0, 255)
                        val outB = (mean + (sb - mean) * sat).roundToInt().coerceIn(0, 255)
                        pixels[row + x] = (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
                        lumaOut[row + x] = targetLum
                    }

                    ScanFilter.CRISP_BW -> {
                        val bw = crispBwCurve(lum)
                        pixels[row + x] = (0xFF shl 24) or (bw shl 16) or (bw shl 8) or bw
                        lumaOut[row + x] = bw
                    }

                    ScanFilter.GRAYSCALE -> {
                        val gray = (((lum - 20) * 255) / 218).coerceIn(0, 255)
                        pixels[row + x] = (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
                        lumaOut[row + x] = gray
                    }

                    ScanFilter.ORIGINAL -> Unit
                }
            }
        }

        if (width >= 3 && height >= 3) {
            val sharpAmount = if (filter == ScanFilter.CRISP_BW) 0.25f else 0.4f
            applyUnsharpLuma(pixels, lumaOut, width, height, sharpAmount)
        }
    }

    /**
     * Picks the 90th-percentile brightest pixel inside each coarse cell so dark text
     * does not drag down the local paper background estimate.
     */
    private fun estimateBackgroundGrid(
        pixels: IntArray,
        w: Int,
        h: Int,
        cols: Int,
        rows: Int,
        outR: IntArray,
        outG: IntArray,
        outB: IntArray,
    ) {
        val samplePixels = IntArray(64)
        for (gy in 0 until rows) {
            val yStart = (gy * h) / rows
            val yEnd = (((gy + 1) * h) / rows).coerceAtLeast(yStart + 1)
            for (gx in 0 until cols) {
                val xStart = (gx * w) / cols
                val xEnd = (((gx + 1) * w) / cols).coerceAtLeast(xStart + 1)
                val stepY = ((yEnd - yStart) / 6).coerceAtLeast(1)
                val stepX = ((xEnd - xStart) / 6).coerceAtLeast(1)

                var count = 0
                var y = yStart
                while (y < yEnd && count < samplePixels.size) {
                    var x = xStart
                    while (x < xEnd && count < samplePixels.size) {
                        samplePixels[count++] = pixels[y * w + x]
                        x += stepX
                    }
                    y += stepY
                }
                if (count == 0) continue

                // Sort by luminance ascending and pick 88th percentile to reject dark ink and hot specular dots.
                val lumas = LongArray(count)
                for (i in 0 until count) {
                    val c = samplePixels[i]
                    val lum = ((c ushr 16) and 0xFF) * 77 + ((c ushr 8) and 0xFF) * 150 + (c and 0xFF) * 29
                    lumas[i] = (lum.toLong() shl 32) or (c.toLong() and 0xFFFFFFFFL)
                }
                lumas.sort()
                val bestIdx = ((count - 1) * 88) / 100
                val chosen = lumas[bestIdx].toInt()
                val idx = gy * cols + gx
                outR[idx] = (chosen ushr 16) and 0xFF
                outG[idx] = (chosen ushr 8) and 0xFF
                outB[idx] = chosen and 0xFF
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

    private fun bilerp(grid: IntArray, cols: Int, x0: Int, y0: Int, x1: Int, y1: Int, fx: Float, fy: Float): Int {
        val v00 = grid[y0 * cols + x0]
        val v10 = grid[y0 * cols + x1]
        val v01 = grid[y1 * cols + x0]
        val v11 = grid[y1 * cols + x1]
        val top = v00 + (v10 - v00) * fx
        val bot = v01 + (v11 - v01) * fx
        return (top + (bot - top) * fy).roundToInt()
    }

    private fun magicToneCurve(lum: Int): Int {
        if (lum >= 218) return 255
        if (lum <= 24) return (lum * 0.6f).roundToInt()
        val t = (lum - 24f) / (218f - 24f)
        // Smooth S-curve: deepens ink below 0.55 and lifts paper toward white above 0.72.
        val s = t * t * (3f - 2f * t)
        return (14f + s * 241f).roundToInt().coerceIn(0, 255)
    }

    private fun crispBwCurve(lum: Int): Int {
        if (lum >= 200) return 255
        if (lum <= 130) return 0
        val t = (lum - 130f) / 70f
        val s = t * t * (3f - 2f * t)
        return (s * 255f).roundToInt().coerceIn(0, 255)
    }

    private fun applyUnsharpLuma(pixels: IntArray, luma: IntArray, w: Int, h: Int, amount: Float) {
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val center = luma[row + x]
                val avg = (
                    luma[row - w + x] +
                        luma[row + x - 1] +
                        luma[row + x + 1] +
                        luma[row + w + x]
                    ) ushr 2
                val delta = ((center - avg) * amount).roundToInt()
                if (delta == 0) continue

                val c = pixels[row + x]
                val r = (((c ushr 16) and 0xFF) + delta).coerceIn(0, 255)
                val g = (((c ushr 8) and 0xFF) + delta).coerceIn(0, 255)
                val b = ((c and 0xFF) + delta).coerceIn(0, 255)
                pixels[row + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }
}
