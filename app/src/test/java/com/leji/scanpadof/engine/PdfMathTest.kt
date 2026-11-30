package com.leji.scanpadof.engine

import com.leji.scanpadof.data.PdfQualityPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfMathTest {
    @Test
    fun calculateInSampleSize_downsamplesLargeImagesByPowersOfTwo() {
        assertEquals(1, PdfMath.calculateInSampleSize(1200, 1600, 1600))
        assertEquals(2, PdfMath.calculateInSampleSize(3200, 2400, 1600))
        assertEquals(4, PdfMath.calculateInSampleSize(4000, 6400, 1600))
    }

    @Test
    fun targetDimensions_preservesAspectRatioWithinMaxLongEdge() {
        val (w, h) = PdfMath.targetDimensions(3000, 4000, 1000)
        assertEquals(750, w)
        assertEquals(1000, h)
    }

    @Test
    fun targetDimensions_doesNotUpscaleSmallImages() {
        val (w, h) = PdfMath.targetDimensions(800, 1100, 1600)
        assertEquals(800, w)
        assertEquals(1100, h)
    }

    @Test
    fun pdfPageHeightForWidth_computesA4ProportionalHeight() {
        assertEquals(841, PdfMath.pdfPageHeightForWidth(2480, 3508, 595))
    }

    @Test
    fun qualityPresets_monotonicallyIncreaseResolutionAndQuality() {
        assertTrue(PdfQualityPreset.EMAIL.maxLongEdgePx < PdfQualityPreset.STANDARD.maxLongEdgePx)
        assertTrue(PdfQualityPreset.STANDARD.maxLongEdgePx < PdfQualityPreset.PRINT.maxLongEdgePx)
        assertTrue(PdfQualityPreset.EMAIL.jpegQuality < PdfQualityPreset.STANDARD.jpegQuality)
        assertTrue(PdfQualityPreset.STANDARD.jpegQuality < PdfQualityPreset.PRINT.jpegQuality)
    }
}
