package com.leji.scanpadof.engine

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLoggerTest {

    @Test
    fun logger_writesReadsAndClearsCleanly() {
        val dir = Files.createTempDirectory("scanpadof_log_test").toFile()
        try {
            AppLogger.initForDirectory(dir, header = "HEADER\n")
            AppLogger.setEnabled(true)
            AppLogger.clear()

            AppLogger.d("Perf", "step A")
            val result = AppLogger.trace("Perf", "compute") { 42 }
            assertEquals(42, result)

            val combined = AppLogger.buildCombinedLogText()
            assertTrue(combined.contains("HEADER"))
            assertTrue(combined.contains("step A"))
            assertTrue(combined.contains("compute done in"))
            assertTrue(AppLogger.logSizeBytes() > 0L)

            AppLogger.clear()
            assertEquals(0L, AppLogger.logSizeBytes())
        } finally {
            dir.deleteRecursively()
        }
    }
}
