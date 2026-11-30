package com.leji.scanpadof.engine

import org.junit.Assert.assertTrue
import org.junit.Test

class ImageEnhancerTest {

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun lum(c: Int): Int =
        (((c ushr 16) and 0xFF) * 77 + ((c ushr 8) and 0xFF) * 150 + (c and 0xFF) * 29) ushr 8

    @Test
    fun magicColor_normalizesShadowedYellowPaperAndKeepsInkDark() {
        val w = 180
        val h = 180
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            // Left half shadowed yellow paper, right half warmer brighter paper
            if (x < w / 2) argb(155, 142, 105) else argb(215, 200, 165)
        }
        // Draw dark text stroke in shadowed area
        for (y in 80..92) {
            for (x in 30..70) {
                pixels[y * w + x] = argb(42, 40, 36)
            }
        }

        ImageEnhancer.enhancePixels(pixels, w, h, ScanFilter.MAGIC_COLOR)

        val shadowPaper = pixels[20 * w + 20]
        val brightPaper = pixels[20 * w + 150]
        val inkPixel = pixels[86 * w + 50]

        assertTrue("Shadowed paper should whiten (>=235), got ${lum(shadowPaper)}", lum(shadowPaper) >= 235)
        assertTrue("Lit paper should whiten (>=240), got ${lum(brightPaper)}", lum(brightPaper) >= 240)
        assertTrue("Ink should stay dark (<=75), got ${lum(inkPixel)}", lum(inkPixel) <= 75)
    }

    @Test
    fun crispBw_separatesPaperAndInkCleanly() {
        val w = 120
        val h = 120
        val pixels = IntArray(w * h) { argb(185, 175, 155) }
        for (y in 45..60) {
            for (x in 40..80) {
                pixels[y * w + x] = argb(55, 55, 55)
            }
        }

        ImageEnhancer.enhancePixels(pixels, w, h, ScanFilter.CRISP_BW)

        assertTrue("Paper should be pure white", lum(pixels[10 * w + 10]) >= 250)
        assertTrue("Text should be deep black", lum(pixels[52 * w + 60]) <= 15)
    }

    @Test
    fun magicColor_preservesColoredInkAndFlattensSharpShadow() {
        val w = 200
        val h = 200
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            if (x < 100) argb(130, 124, 102) else argb(220, 214, 198)
        }
        // Blue signature stroke
        for (y in 80..92) {
            for (x in 120..165) {
                pixels[y * w + x] = argb(40, 85, 200)
            }
        }

        ImageEnhancer.enhancePixels(pixels, w, h, ScanFilter.MAGIC_COLOR)

        val shadowEdge = pixels[20 * w + 90]
        val blueInk = pixels[86 * w + 140]
        val r = (blueInk ushr 16) and 0xFF
        val b = blueInk and 0xFF
        assertTrue("Shadow paper should whiten (>=245), got ${lum(shadowEdge)}", lum(shadowEdge) >= 245)
        assertTrue("Blue ink should stay blue (b=$b, r=$r)", b > r + 60)
    }
}
