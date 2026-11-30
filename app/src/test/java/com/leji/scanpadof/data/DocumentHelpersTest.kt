package com.leji.scanpadof.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentHelpersTest {
    @Test
    fun sanitizeFtsQuery_stripsOperatorsAndAddsPrefixWildcards() {
        assertEquals("invoice* 2026*", DocumentHelpers.sanitizeFtsQuery("invoice: \"2026\" OR *"))
        assertEquals("2026* 1*", DocumentHelpers.sanitizeFtsQuery("2026-1"))
        assertEquals("", DocumentHelpers.sanitizeFtsQuery("  --- ___ \"\":;  "))
    }

    @Test
    fun reorderPages_updatesPositionsSequentially() {
        val pages = listOf(
            PageEntity(id = 10, documentId = 1, position = 0, imagePath = "a.jpg"),
            PageEntity(id = 20, documentId = 1, position = 1, imagePath = "b.jpg"),
            PageEntity(id = 30, documentId = 1, position = 2, imagePath = "c.jpg"),
        )
        val moved = DocumentHelpers.reorderPages(pages, fromIndex = 0, toIndex = 2)
        assertEquals(listOf(20L, 30L, 10L), moved.map { it.id })
        assertEquals(listOf(0, 1, 2), moved.map { it.position })
    }

    @Test
    fun sanitizeFileName_cleansUnsafeCharacters() {
        assertEquals("2026-11-30_Vendor_Invoice", DocumentHelpers.sanitizeFileName(" 2026-11-30/Vendor:Invoice "))
        assertEquals("ScanPadof_Document", DocumentHelpers.sanitizeFileName("///"))
    }

    @Test
    fun formatByteSize_formatsKilobytesAndMegabytes() {
        assertEquals("0 KB", DocumentHelpers.formatByteSize(0))
        assertEquals("480 KB", DocumentHelpers.formatByteSize(480 * 1024L))
        assertEquals("1.5 MB", DocumentHelpers.formatByteSize((1.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun defaultOfficeTitle_formatsWithoutIllegalPatternError() {
        val title = DocumentHelpers.defaultOfficeTitle(1_700_000_000_000L)
        assertTrue(Regex("""\d{4}-\d{2}-\d{2}_Scan_\d{4}""").matches(title))
    }
}
