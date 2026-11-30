package com.leji.scanpadof.engine

import android.app.Activity
import android.content.IntentSender
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import kotlinx.coroutines.tasks.await

object ScannerLauncher {
    suspend fun createScanIntentSender(
        activity: Activity,
        allowGalleryImport: Boolean = true,
        pageLimit: Int = 50,
    ): IntentSender {
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(allowGalleryImport)
            .setPageLimit(pageLimit)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        return GmsDocumentScanning.getClient(options)
            .getStartScanIntent(activity)
            .await()
    }
}
