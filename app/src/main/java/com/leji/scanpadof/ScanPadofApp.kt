package com.leji.scanpadof

import android.app.Application
import com.leji.scanpadof.data.AppDatabase
import com.leji.scanpadof.data.DocumentRepository
import com.leji.scanpadof.engine.AppLogger
import com.leji.scanpadof.engine.OcrEngine
import com.leji.scanpadof.engine.PdfBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppContainer(application: Application) {
    private val database by lazy { AppDatabase.create(application) }
    private val ocrEngine by lazy { OcrEngine() }
    private val pdfBuilder by lazy { PdfBuilder() }

    val repository by lazy {
        DocumentRepository(
            context = application,
            db = database,
            ocrEngine = ocrEngine,
            pdfBuilder = pdfBuilder,
        )
    }

    fun warmUp() {
        database.documentDao()
    }
}

class ScanPadofApp : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        AppLogger.init(this)
        container = AppContainer(this)
        appScope.launch {
            runCatching { container.warmUp() }
        }
    }
}
