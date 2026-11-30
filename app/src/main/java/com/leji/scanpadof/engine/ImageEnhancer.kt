package com.leji.scanpadof.engine

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure-Kotlin CamScanner-style document enhancement engine.
 * Models local paper illumination via fast separable morphological closing (dilate -> erode),
 * removes shadows & color casts via per-channel division, suppresses bleed-through/grain,
 * and applies edge-aware unsharp masking.
 */
object ImageEnhancer {

    fun enhanceBitmap(source: Bitmap, filter: ScanFilter): Bitmap {
        if (filter == ScanFilter.ORIGINAL) {
            return source.copy(Bitmap.Config.ARGB_8888, false)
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

        val lumaOut = IntArray(width * height)
        val stepX = (dsW - 1).toFloat() / (width - 1).coerceAtLeast(1)
        val stepY = (dsH - 1).toFloat() / (height - 1).coerceAtLeast(1)

        for (y in 0 until height) {
            val gy = (y * stepY).coerceIn(0f, (dsH - 1).toFloat())
            val y0 = gy.toInt().coerceAtMost(dsH - 1)
            val y1 = (y0 + 1).coerceAtMost(dsH - 1)
            val fy = gy - y0
            val row = y * width

            for (x in 0 until width) {
                val gx = (x * stepX).coerceIn(0f, (dsW - 1).toFloat())
                val x0 = gx.toInt().coerceAtMost(dsW - 1)
                val x1 = (x0 + 1).coerceAtMost(dsW - 1)
                val fx = gx - x0

                val estR = bilerp(bgR, dsW, x0, y0, x1, y1, fx, fy).coerceAtLeast(48)
                val estG = bilerp(bgG, dsW, x0, y0, x1, y1, fx, fy).coerceAtLeast(48)
                val estB = bilerp(bgB, dsW, x0, y0, x1, y1, fx, fy).coerceAtLeast(48)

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
                        val chroma = maxOf(nr, ng, nb) - minOf(nr, ng, nb)
                        if (lum >= 212 && chroma <= 28) {
                            pixels[row + x] = -0x1 // 0xFFFFFFFF pure paper white
                            lumaOut[row + x] = 255
                        } else {
                            val targetLum = magicToneCurve(lum)
                            val scale = if (lum > 0) targetLum.toFloat() / lum.toFloat() else 0f
                            val sr = nr * scale
                            val sg = ng * scale
                            val sb = nb * scale
                            val mean = (sr + sg + sb) / 3f
                            val sat = 1.28f
                            val outR = (mean + (sr - mean) * sat).roundToInt().coerceIn(0, 255)
                            val outG = (mean + (sg - mean) * sat).roundToInt().coerceIn(0, 255)
                            val outB = (mean + (sb - mean) * sat).roundToInt().coerceIn(0, 255)
                            pixels[row + x] = (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
                            lumaOut[row + x] = targetLum
                        }
                    }

                    ScanFilter.CRISP_BW -> {
                        val bw = crispBwCurve(lum)
                        pixels[row + x] = (0xFF shl 24) or (bw shl 16) or (bw shl 8) or bw
                        lumaOut[row + x] = bw
                    }

                    ScanFilter.GRAYSCALE -> {
                        val gray = (((lum - 18) * 255) / 220).coerceIn(0, 255)
                        pixels[row + x] = (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
                        lumaOut[row + x] = gray
                    }

                    ScanFilter.ORIGINAL -> Unit
                }
            }
        }

        if (width >= 3 && height >= 3) {
            val sharpAmount = if (filter == ScanFilter.CRISP_BW) 0.25f else 0.42f
            applyEdgeAwareUnsharp(pixels, lumaOut, width, height, sharpAmount)
        }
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

    /** Separable morphological closing: dilate (max) then erode (min) in O(W*H) via monotonic deque. */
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
        if (lum >= 212) return 255
        if (lum <= 24) return (lum * 0.55f).roundToInt()
        val t = (lum - 24f) / (212f - 24f)
        val s = t * t * (3f - 2f * t)
        return (13f + s * 242f).roundToInt().coerceIn(0, 255)
    }

    private fun crispBwCurve(lum: Int): Int {
        if (lum >= 200) return 255
        if (lum <= 135) return 0
        val t = (lum - 135f) / 65f
        val s = t * t * (3f - 2f * t)
        return (s * 255f).roundToInt().coerceIn(0, 255)
    }

    private fun applyEdgeAwareUnsharp(pixels: IntArray, luma: IntArray, w: Int, h: Int, amount: Float) {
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
                val diff = center - avg
                if (abs(diff) < 8) continue
                val delta = (diff * amount).roundToInt()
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
