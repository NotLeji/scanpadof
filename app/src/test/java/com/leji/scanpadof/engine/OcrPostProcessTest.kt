package com.leji.scanpadof.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class OcrPostProcessTest {

    @Test
    fun ctcGreedyDecode_collapsesRepeatsAndBlanks() {
        val dict = listOf("a", "b", "c", "o")
        val vocab = 6 // 0=blank, 1=a, 2=b, 3=c, 4=o, 5=space
        // Sequence: [b, b, blank, o, o, space, a, c] -> "bo ac"
        val steps = listOf(2, 2, 0, 4, 4, 5, 1, 3)
        val logits = FloatArray(steps.size * vocab) { 0.01f }
        steps.forEachIndexed { t, cls ->
            logits[t * vocab + cls] = 0.95f
        }
        val (text, conf) = OcrPostProcess.ctcGreedyDecode(logits, steps.size, vocab, dict)
        assertEquals("bo ac", text)
        assertEquals(0.95f, conf, 1e-4f)
    }

    @Test
    fun extractTextBoxes_findsRegionAndScalesToOriginal() {
        val mapW = 32
        val mapH = 32
        val prob = FloatArray(mapW * mapH)
        for (y in 8..13) {
            for (x in 6..21) {
                prob[y * mapW + x] = 0.85f
            }
        }
        val boxes = OcrPostProcess.extractTextBoxes(prob, mapW, mapH, origW = 320, origH = 640)
        assertEquals(1, boxes.size)
        val b = boxes.first()
        assertEquals(true, b.left in 30..65 && b.right in 210..260)
        assertEquals(true, b.top in 110..165 && b.bottom in 275..340)
    }

    @Test
    fun sortReadingOrder_ordersRowsTopToBottomThenLeftToRight() {
        val input = listOf(
            OcrLineBox("World", left = 200, top = 12, right = 300, bottom = 34),
            OcrLineBox("Second", left = 20, top = 80, right = 120, bottom = 102),
            OcrLineBox("Hello", left = 20, top = 10, right = 100, bottom = 32),
        )
        val sorted = OcrPostProcess.sortReadingOrder(input)
        assertEquals(listOf("Hello", "World", "Second"), sorted.map { it.text })
    }
}
