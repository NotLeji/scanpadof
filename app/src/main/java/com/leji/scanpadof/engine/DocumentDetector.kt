package com.leji.scanpadof.engine

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Pure-Kotlin document boundary detector operating on low-res grayscale frames.
 * Separates math from Android Bitmap so JVM unit tests run without Robolectric.
 */
object DocumentDetector {

    fun detectFromBitmap(bitmap: Bitmap): NormalizedQuad {
        val maxEdge = 240
        val (tw, th) = PdfMath.targetDimensions(bitmap.width, bitmap.height, maxEdge)
        val scaled = if (bitmap.width != tw || bitmap.height != th) {
            Bitmap.createScaledBitmap(bitmap, tw, th, true)
        } else {
            bitmap
        }
        return try {
            val px = IntArray(tw * th)
            scaled.getPixels(px, 0, tw, 0, 0, tw, th)
            val luma = ByteArray(tw * th) { i ->
                val c = px[i]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                ((77 * r + 150 * g + 29 * b) ushr 8).toByte()
            }
            detectQuad(luma, tw, th) ?: NormalizedQuad.DEFAULT_INSET
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    /**
     * Finds the dominant convex quadrilateral document contour in an unsigned [0..255] luma buffer.
     * Returns null when no clear page-sized quadrilateral is present.
     */
    fun detectQuad(luma: ByteArray, width: Int, height: Int): NormalizedQuad? {
        if (width < 24 || height < 24 || luma.size < width * height) return null

        val blurred = boxBlur5x5(luma, width, height)
        val grad = IntArray(width * height)
        var sum = 0L
        var sumSq = 0L
        var count = 0

        for (y in 2 until height - 2) {
            val row = y * width
            for (x in 2 until width - 2) {
                val p00 = blurred[row - width + x - 1]
                val p01 = blurred[row - width + x]
                val p02 = blurred[row - width + x + 1]
                val p10 = blurred[row + x - 1]
                val p12 = blurred[row + x + 1]
                val p20 = blurred[row + width + x - 1]
                val p21 = blurred[row + width + x]
                val p22 = blurred[row + width + x + 1]
                val gx = (p02 + 2 * p12 + p22) - (p00 + 2 * p10 + p20)
                val gy = (p20 + 2 * p21 + p22) - (p00 + 2 * p01 + p02)
                val mag = abs(gx) + abs(gy)
                grad[row + x] = mag
                sum += mag
                sumSq += mag.toLong() * mag.toLong()
                count++
            }
        }
        if (count == 0) return null

        val mean = sum.toDouble() / count
        val variance = (sumSq.toDouble() / count - mean * mean).coerceAtLeast(0.0)
        val threshold = (mean + 1.4 * sqrt(variance)).toInt().coerceAtLeast(36)

        val edgeMask = BooleanArray(width * height)
        for (i in grad.indices) {
            if (grad[i] >= threshold) edgeMask[i] = true
        }
        val dilated = dilate3x3(edgeMask, width, height)

        val visited = BooleanArray(width * height)
        val queue = IntArray(width * height)
        var bestQuad: NormalizedQuad? = null
        var bestScore = 0f

        for (startY in 2 until height - 2) {
            for (startX in 2 until width - 2) {
                val startIdx = startY * width + startX
                if (!dilated[startIdx] || visited[startIdx]) continue

                var head = 0
                var tail = 0
                queue[tail++] = startIdx
                visited[startIdx] = true

                var minX = startX
                var maxX = startX
                var minY = startY
                var maxY = startY

                var tlX = startX; var tlY = startY; var minSum = startX + startY
                var brX = startX; var brY = startY; var maxSum = startX + startY
                var trX = startX; var trY = startY; var maxDiff = startX - startY
                var blX = startX; var blY = startY; var minDiff = startX - startY

                while (head < tail) {
                    val idx = queue[head++]
                    val cx = idx % width
                    val cy = idx / width
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    val s = cx + cy
                    val d = cx - cy
                    if (s < minSum) { minSum = s; tlX = cx; tlY = cy }
                    if (s > maxSum) { maxSum = s; brX = cx; brY = cy }
                    if (d > maxDiff) { maxDiff = d; trX = cx; trY = cy }
                    if (d < minDiff) { minDiff = d; blX = cx; blY = cy }

                    for (dy in -1..1) {
                        val ny = cy + dy
                        if (ny !in 1 until height - 1) continue
                        for (dx in -1..1) {
                            val nx = cx + dx
                            if (nx !in 1 until width - 1) continue
                            val nIdx = ny * width + nx
                            if (dilated[nIdx] && !visited[nIdx]) {
                                visited[nIdx] = true
                                queue[tail++] = nIdx
                            }
                        }
                    }
                }

                if (tail < (width + height) / 3) continue
                val boxArea = (maxX - minX).toFloat() * (maxY - minY).toFloat()
                if (boxArea < width * height * 0.12f) continue

                val candidate = NormalizedQuad(
                    tlX = tlX.toFloat() / (width - 1),
                    tlY = tlY.toFloat() / (height - 1),
                    trX = trX.toFloat() / (width - 1),
                    trY = trY.toFloat() / (height - 1),
                    brX = brX.toFloat() / (width - 1),
                    brY = brY.toFloat() / (height - 1),
                    blX = blX.toFloat() / (width - 1),
                    blY = blY.toFloat() / (height - 1),
                ).clamped()

                val area = polygonArea(candidate)
                if (area >= 0.12f && isValidConvexQuad(candidate) && area > bestScore) {
                    bestScore = area
                    bestQuad = candidate
                }
            }
        }
        return bestQuad
    }

    private fun boxBlur5x5(luma: ByteArray, w: Int, h: Int): IntArray {
        val temp = IntArray(w * h)
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var s = 0
                var c = 0
                for (kx in -2..2) {
                    val nx = (x + kx).coerceIn(0, w - 1)
                    s += luma[row + nx].toInt() and 0xFF
                    c++
                }
                temp[row + x] = s / c
            }
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                var s = 0
                var c = 0
                for (ky in -2..2) {
                    val ny = (y + ky).coerceIn(0, h - 1)
                    s += temp[ny * w + x]
                    c++
                }
                out[y * w + x] = s / c
            }
        }
        return out
    }

    private fun dilate3x3(src: BooleanArray, w: Int, h: Int): BooleanArray {
        val out = BooleanArray(src.size)
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                if (src[row + x]) {
                    for (dy in -1..1) {
                        val nRow = (y + dy) * w
                        out[nRow + x - 1] = true
                        out[nRow + x] = true
                        out[nRow + x + 1] = true
                    }
                }
            }
        }
        return out
    }

    private fun polygonArea(q: NormalizedQuad): Float {
        val xs = floatArrayOf(q.tlX, q.trX, q.brX, q.blX)
        val ys = floatArrayOf(q.tlY, q.trY, q.brY, q.blY)
        var area = 0f
        for (i in 0 until 4) {
            val j = (i + 1) % 4
            area += xs[i] * ys[j] - xs[j] * ys[i]
        }
        return abs(area) * 0.5f
    }

    private fun isValidConvexQuad(q: NormalizedQuad): Boolean {
        val xs = floatArrayOf(q.tlX, q.trX, q.brX, q.blX)
        val ys = floatArrayOf(q.tlY, q.trY, q.brY, q.blY)
        var sign = 0f
        for (i in 0 until 4) {
            val p0 = (i + 3) % 4
            val p1 = i
            val p2 = (i + 1) % 4
            val v1x = xs[p0] - xs[p1]
            val v1y = ys[p0] - ys[p1]
            val v2x = xs[p2] - xs[p1]
            val v2y = ys[p2] - ys[p1]
            val len1 = hypot(v1x, v1y)
            val len2 = hypot(v2x, v2y)
            if (len1 < 0.08f || len2 < 0.08f) return false

            val cross = v1x * v2y - v1y * v2x
            if (abs(cross) < 1e-5f) return false
            if (sign == 0f) sign = cross else if (sign * cross < 0f) return false

            val cosAngle = ((v1x * v2x + v1y * v2y) / (len1 * len2)).coerceIn(-1f, 1f)
            val deg = Math.toDegrees(acos(cosAngle.toDouble()))
            if (deg < 35.0 || deg > 145.0) return false
        }
        return true
    }

    /** Exponential smoother for jitter-free live preview quad tracking & auto-shutter stability. */
    class QuadSmoother(private val alpha: Float = 0.35f) {
        private var current: NormalizedQuad? = null
        private var stableFrames = 0

        fun update(detected: NormalizedQuad?): NormalizedQuad? {
            if (detected == null) {
                stableFrames = 0
                return current
            }
            val prev = current
            if (prev == null) {
                current = detected
                stableFrames = 1
                return detected
            }
            val maxDelta = maxOf(
                abs(detected.tlX - prev.tlX), abs(detected.tlY - prev.tlY),
                abs(detected.trX - prev.trX), abs(detected.trY - prev.trY),
                abs(detected.brX - prev.brX), abs(detected.brY - prev.brY),
                abs(detected.blX - prev.blX), abs(detected.blY - prev.blY),
            )
            stableFrames = if (maxDelta < 0.018f) stableFrames + 1 else 0
            val smoothed = NormalizedQuad(
                tlX = lerp(prev.tlX, detected.tlX),
                tlY = lerp(prev.tlY, detected.tlY),
                trX = lerp(prev.trX, detected.trX),
                trY = lerp(prev.trY, detected.trY),
                brX = lerp(prev.brX, detected.brX),
                brY = lerp(prev.brY, detected.brY),
                blX = lerp(prev.blX, detected.blX),
                blY = lerp(prev.blY, detected.blY),
            )
            current = smoothed
            return smoothed
        }

        fun isReadyForAutoCapture(requiredFrames: Int = 8): Boolean = stableFrames >= requiredFrames

        fun reset() {
            current = null
            stableFrames = 0
        }

        private fun lerp(a: Float, b: Float): Float = a + alpha * (b - a)
    }
}
