package com.leji.scanpadof.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class OcrPostProcessTest {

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
