package com.leji.scanpadof.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentDetectorTest {

    @Test
    fun detectQuad_findsBrightSheetOnDarkDesk() {
        val w = 160
        val h = 200
        val luma = ByteArray(w * h) { 30 } // dark desk
        // Draw tilted white sheet inside [28..132, 30..170]
        for (y in 30..170) {
            for (x in 28..132) {
                luma[y * w + x] = 235.toByte()
            }
        }
        val quad = DocumentDetector.detectQuad(luma, w, h)
        assertNotNull(quad)
        quad!!
        assertEquals(28f / (w - 1), quad.tlX, 0.06f)
        assertEquals(30f / (h - 1), quad.tlY, 0.06f)
        assertEquals(132f / (w - 1), quad.brX, 0.06f)
        assertEquals(170f / (h - 1), quad.brY, 0.06f)
        assertTrue(quad.trX > quad.tlX && quad.blY > quad.tlY)
    }

    @Test
    fun detectQuad_returnsNullOnBlankFrame() {
        val w = 120
        val h = 120
        val flat = ByteArray(w * h) { 128.toByte() }
        assertNull(DocumentDetector.detectQuad(flat, w, h))
    }

    @Test
    fun quadJsonRoundTrip_preservesCorners() {
        val original = NormalizedQuad(0.1f, 0.15f, 0.9f, 0.12f, 0.88f, 0.92f, 0.08f, 0.9f)
        val parsed = NormalizedQuad.fromJson(original.toJson())
        assertNotNull(parsed)
        assertEquals(original.tlX, parsed!!.tlX, 1e-4f)
        assertEquals(original.brY, parsed.brY, 1e-4f)
    }
}
