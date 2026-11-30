package com.leji.scanpadof.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Perspective de-warping and 90-degree rotation for scanned document pages. */
object PerspectiveWarp {
    fun warpAndRotate(
        source: Bitmap,
        quad: NormalizedQuad,
        rotationDegrees: Int = 0,
        maxLongEdge: Int = 2400,
    ): Bitmap {
        val clamped = quad.clamped()
        val normRot = ((rotationDegrees % 360) + 360) % 360
        if (clamped.isFullFrame() && normRot == 0 && maxOf(source.width, source.height) <= maxLongEdge) {
            return source
        }

        val sw = source.width.toFloat()
        val sh = source.height.toFloat()
        val srcPts = clamped.toPointsArray(sw, sh)

        val topW = hypot(srcPts[2] - srcPts[0], srcPts[3] - srcPts[1])
        val bottomW = hypot(srcPts[4] - srcPts[6], srcPts[5] - srcPts[7])
        val leftH = hypot(srcPts[6] - srcPts[0], srcPts[7] - srcPts[1])
        val rightH = hypot(srcPts[4] - srcPts[2], srcPts[5] - srcPts[3])

        val rawW = maxOf(topW, bottomW).roundToInt().coerceAtLeast(16)
        val rawH = maxOf(leftH, rightH).roundToInt().coerceAtLeast(16)
        val (dstW, dstH) = PdfMath.targetDimensions(rawW, rawH, maxLongEdge)

        val dstPts = floatArrayOf(
            0f, 0f,
            dstW.toFloat(), 0f,
            dstW.toFloat(), dstH.toFloat(),
            0f, dstH.toFloat(),
        )

        val matrix = Matrix().apply {
            setPolyToPoly(srcPts, 0, dstPts, 0, 4)
        }
        val warped = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
        Canvas(warped).drawBitmap(
            source,
            matrix,
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG),
        )

        if (normRot == 0) return warped

        val rotMatrix = Matrix().apply { postRotate(normRot.toFloat()) }
        return Bitmap.createBitmap(warped, 0, 0, warped.width, warped.height, rotMatrix, true).also {
            if (it !== warped) warped.recycle()
        }
    }
}
