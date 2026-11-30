package com.leji.scanpadof.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.File

/** Shared low-RAM bitmap decoder that respects EXIF orientation before scaling. */
object BitmapLoader {
    fun decodeOriented(
        file: File,
        maxLongEdge: Int,
        config: Bitmap.Config,
    ): Bitmap? {
        if (!file.exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val sampleSize = PdfMath.calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxLongEdge)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = config
        }
        val sampled = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null

        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val (degrees, flipX) = PdfMath.exifTransform(orientation)
        val oriented = if (degrees != 0 || flipX) {
            val matrix = Matrix().apply {
                if (flipX) postScale(-1f, 1f)
                if (degrees != 0) postRotate(degrees.toFloat())
            }
            Bitmap.createBitmap(sampled, 0, 0, sampled.width, sampled.height, matrix, true).also {
                if (it !== sampled) sampled.recycle()
            }
        } else {
            sampled
        }

        val (targetW, targetH) = PdfMath.targetDimensions(oriented.width, oriented.height, maxLongEdge)
        return if (oriented.width != targetW || oriented.height != targetH) {
            Bitmap.createScaledBitmap(oriented, targetW, targetH, true).also {
                if (it !== oriented) oriented.recycle()
            }
        } else {
            oriented
        }
    }
}
