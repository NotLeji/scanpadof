package com.leji.scanpadof.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DocumentHelpers {
    private val safeTokenRegex = Regex("[\\p{L}\\p{N}]+")

    private val ftsOperators = setOf("AND", "OR", "NOT", "NEAR")

    /** Formats raw user input into a safe SQLite FTS4 prefix query matching unicode61 tokens. */
    fun sanitizeFtsQuery(raw: String): String {
        val tokens = safeTokenRegex.findAll(raw.trim())
            .map { it.value }
            .filterNot { it in ftsOperators }
            .toList()
        if (tokens.isEmpty()) return ""
        return tokens.joinToString(" ") { "${it.lowercase()}*" }
    }

    /** Moves a page from [fromIndex] to [toIndex] and normalizes positions 0..N-1. */
    fun reorderPages(pages: List<PageEntity>, fromIndex: Int, toIndex: Int): List<PageEntity> {
        if (fromIndex !in pages.indices || toIndex !in pages.indices || fromIndex == toIndex) {
            return pages
        }
        val mutable = pages.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
        return mutable.mapIndexed { idx, page -> page.copy(position = idx) }
    }

    fun defaultOfficeTitle(nowMillis: Long = System.currentTimeMillis()): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd_'Scan'_HHmm", Locale.US)
        return fmt.format(Date(nowMillis))
    }

    fun formatByteSize(bytes: Long): String {
        if (bytes <= 0L) return "0 KB"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return "${kb.toInt().coerceAtLeast(1)} KB"
        val mb = kb / 1024.0
        return String.format(Locale.US, "%.1f MB", mb)
    }

    fun sanitizeFileName(title: String): String {
        val cleaned = title.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_')
        return cleaned.ifEmpty { "ScanPadof_Document" }
    }
}
