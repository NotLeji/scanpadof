package com.leji.scanpadof.engine

import android.content.Context
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.util.Printer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors

/**
 * Lightweight non-blocking rotating file logger with operation timing and
 * main-thread stall detection (>=100ms). Writes are queued and flushed on a
 * single background daemon thread so UI and worker threads never block on disk I/O.
 */
object AppLogger {
    private const val PREFS_NAME = "scanpadof_log_prefs"
    private const val KEY_ENABLED = "log_enabled"
    private const val KEY_STALL_MONITOR = "log_stall_monitor"
    private const val MAX_LOG_BYTES = 1024L * 1024L

    private val fileLock = Any()
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val pendingLines = ConcurrentLinkedQueue<String>()
    private val writerExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "scanpadof-logger").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    @Volatile
    var isEnabled: Boolean = true
        private set

    @Volatile
    var isStallMonitorEnabled: Boolean = true
        private set

    @Volatile
    private var flushScheduled = false

    private var logsDir: File? = null
    private var appHeader: String = ""
    private var prefsContext: Context? = null

    fun init(context: Context) {
        val appCtx = context.applicationContext
        prefsContext = appCtx
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        isEnabled = prefs.getBoolean(KEY_ENABLED, true)
        isStallMonitorEnabled = prefs.getBoolean(KEY_STALL_MONITOR, true)

        val rt = Runtime.getRuntime()
        val maxHeapMb = rt.maxMemory() / (1024L * 1024L)
        val header = buildString {
            appendLine("=== ScanPadof Diagnostic Log ===")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("CPU cores: ${rt.availableProcessors()}, Max heap: ${maxHeapMb}MB")
            appendLine("================================")
        }
        initForDirectory(File(appCtx.filesDir, "logs"), header)
        updateMainThreadMonitor()
        d("App", "Logger initialized (enabled=$isEnabled, stallMonitor=$isStallMonitorEnabled)")
    }

    internal fun initForDirectory(dir: File, header: String = "") {
        synchronized(fileLock) {
            dir.mkdirs()
            logsDir = dir
            appHeader = header
        }
    }

    fun setEnabled(enabled: Boolean) {
        isEnabled = enabled
        prefsContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()?.putBoolean(KEY_ENABLED, enabled)?.apply()
        updateMainThreadMonitor()
        if (enabled) d("Settings", "Logging enabled")
    }

    fun setStallMonitorEnabled(enabled: Boolean) {
        isStallMonitorEnabled = enabled
        prefsContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()?.putBoolean(KEY_STALL_MONITOR, enabled)?.apply()
        updateMainThreadMonitor()
        d("Settings", "Main-thread stall monitor set to $enabled")
    }

    private fun updateMainThreadMonitor() {
        runCatching {
            val mainLooper = Looper.getMainLooper() ?: return
            if (isEnabled && isStallMonitorEnabled) {
                var dispatchStartMs = 0L
                var dispatchMsg = ""
                mainLooper.setMessageLogging(
                    Printer { line ->
                        if (line.startsWith(">>>>> Dispatching to ")) {
                            dispatchStartMs = SystemClock.uptimeMillis()
                            dispatchMsg = line.removePrefix(">>>>> Dispatching to ").take(120)
                        } else if (line.startsWith("<<<<< Finished to ") && dispatchStartMs > 0L) {
                            val dt = SystemClock.uptimeMillis() - dispatchStartMs
                            dispatchStartMs = 0L
                            if (dt >= 100L) {
                                d("UIStall", "Main thread blocked ${dt}ms on $dispatchMsg")
                            }
                        }
                    },
                )
            } else {
                mainLooper.setMessageLogging(null)
            }
        }
    }

    fun d(tag: String, message: String) {
        if (!isEnabled) return
        enqueueLine("D", tag, message)
    }

    fun e(tag: String, message: String, error: Throwable? = null) {
        if (!isEnabled) return
        val suffix = error?.let { " | ${it::class.java.simpleName}: ${it.message}\n${it.stackTraceToString().take(800)}" }.orEmpty()
        enqueueLine("E", tag, "$message$suffix")
    }

    inline fun <T> trace(tag: String, op: String, block: () -> T): T {
        if (!isEnabled) return block()
        val start = System.nanoTime()
        return try {
            val result = block()
            val ms = (System.nanoTime() - start) / 1_000_000L
            d(tag, "$op done in ${ms}ms | ${memorySnapshot()}")
            result
        } catch (t: Throwable) {
            val ms = (System.nanoTime() - start) / 1_000_000L
            e(tag, "$op failed after ${ms}ms", t)
            throw t
        }
    }

    suspend inline fun <T> traceSuspend(tag: String, op: String, crossinline block: suspend () -> T): T {
        if (!isEnabled) return block()
        val start = System.nanoTime()
        return try {
            val result = block()
            val ms = (System.nanoTime() - start) / 1_000_000L
            d(tag, "$op done in ${ms}ms | ${memorySnapshot()}")
            result
        } catch (t: Throwable) {
            val ms = (System.nanoTime() - start) / 1_000_000L
            e(tag, "$op failed after ${ms}ms", t)
            throw t
        }
    }

    fun memorySnapshot(): String {
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
        val maxMb = rt.maxMemory() / (1024L * 1024L)
        return "heap=${usedMb}/${maxMb}MB thr=${Thread.currentThread().name}"
    }

    fun readTail(maxChars: Int = 16_000): String {
        flushPendingToDisk()
        return synchronized(fileLock) {
            val dir = logsDir ?: return@synchronized ""
            val current = File(dir, "scanpadof.log")
            if (!current.exists()) return@synchronized ""
            val text = current.readText()
            if (text.length <= maxChars) text else "...(truncated)...\n" + text.takeLast(maxChars)
        }
    }

    fun logSizeBytes(): Long {
        flushPendingToDisk()
        return synchronized(fileLock) {
            val dir = logsDir ?: return@synchronized 0L
            val f1 = File(dir, "scanpadof.log")
            val f2 = File(dir, "scanpadof.log.1")
            (if (f1.exists()) f1.length() else 0L) + (if (f2.exists()) f2.length() else 0L)
        }
    }

    fun buildCombinedLogText(): String {
        flushPendingToDisk()
        return synchronized(fileLock) {
            val dir = logsDir ?: return@synchronized appHeader
            val prev = File(dir, "scanpadof.log.1")
            val curr = File(dir, "scanpadof.log")
            buildString {
                if (appHeader.isNotEmpty()) append(appHeader)
                if (prev.exists()) append(prev.readText())
                if (curr.exists()) append(curr.readText())
                if (!prev.exists() && !curr.exists()) appendLine("(no log entries recorded yet)")
            }
        }
    }

    fun clear() {
        pendingLines.clear()
        synchronized(fileLock) {
            val dir = logsDir ?: return
            File(dir, "scanpadof.log").delete()
            File(dir, "scanpadof.log.1").delete()
        }
    }

    private fun enqueueLine(level: String, tag: String, msg: String) {
        val stamp = synchronized(timeFmt) { timeFmt.format(Date()) }
        pendingLines.add("$stamp $level/$tag: $msg\n")
        if (!flushScheduled) {
            flushScheduled = true
            writerExecutor.execute {
                flushScheduled = false
                flushPendingToDisk()
            }
        }
    }

    private fun flushPendingToDisk() {
        if (pendingLines.isEmpty()) return
        val batch = StringBuilder()
        while (true) {
            val line = pendingLines.poll() ?: break
            batch.append(line)
        }
        if (batch.isEmpty()) return

        synchronized(fileLock) {
            val dir = logsDir ?: return
            val file = File(dir, "scanpadof.log")
            if (file.exists() && file.length() > MAX_LOG_BYTES) {
                val rotated = File(dir, "scanpadof.log.1")
                rotated.delete()
                file.renameTo(rotated)
            }
            if (!file.exists() && appHeader.isNotEmpty()) {
                file.appendText(appHeader)
            }
            file.appendText(batch.toString())
        }
    }
}
