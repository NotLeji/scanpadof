package com.leji.scanpadof.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.room3.withWriteTransaction
import com.leji.scanpadof.engine.AppLogger
import com.leji.scanpadof.engine.BitmapLoader
import com.leji.scanpadof.engine.DocumentDetector
import com.leji.scanpadof.engine.ImageEnhancer
import com.leji.scanpadof.engine.NormalizedQuad
import com.leji.scanpadof.engine.OcrEngine
import com.leji.scanpadof.engine.PageOcrResult
import com.leji.scanpadof.engine.PdfBuilder
import com.leji.scanpadof.engine.PerspectiveWarp
import com.leji.scanpadof.engine.ScanFilter
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class CapturedPageInput(
    val uri: Uri? = null,
    val rawFile: File? = null,
    val quad: NormalizedQuad? = null,
    val filter: ScanFilter = ScanFilter.MAGIC_COLOR,
    val rotationDegrees: Int = 0,
)

class DocumentRepository(
    private val context: Context,
    private val db: AppDatabase,
    private val ocrEngine: OcrEngine,
    private val pdfBuilder: PdfBuilder,
) {
    private val dao = db.documentDao()
    private val scansDir = File(context.filesDir, "scans").apply { mkdirs() }
    private val pdfsDir = File(context.filesDir, "pdfs").apply { mkdirs() }
    private val docLocks = ConcurrentHashMap<Long, Mutex>()

    private fun docLock(documentId: Long): Mutex = docLocks.computeIfAbsent(documentId) { Mutex() }

    fun observeFolders(): Flow<List<FolderEntity>> = dao.observeFolders()

    fun observeDocuments(query: String, folderId: Long?): Flow<List<DocumentEntity>> {
        val fts = DocumentHelpers.sanitizeFtsQuery(query)
        return if (fts.isEmpty()) {
            dao.observeDocuments(folderId)
        } else {
            dao.searchDocumentsFts(fts, folderId)
        }
    }

    fun observeDocument(documentId: Long): Flow<DocumentEntity?> = dao.observeDocument(documentId)

    fun observePages(documentId: Long): Flow<List<PageEntity>> = dao.observePages(documentId)

    suspend fun createFolder(name: String): Long? {
        val clean = name.trim()
        if (clean.isEmpty()) return null
        return dao.insertFolder(FolderEntity(name = clean))
    }

    suspend fun renameFolder(folderId: Long, name: String) {
        val clean = name.trim()
        if (clean.isNotEmpty()) dao.renameFolder(folderId, clean)
    }

    suspend fun deleteFolder(folderId: Long) = dao.deleteFolder(folderId)

    suspend fun createDocumentFromScanUris(
        uris: List<Uri>,
        folderId: Long? = null,
        autoDetectCrop: Boolean = false,
    ): Long = createDocumentFromCaptures(
        captures = uris.map {
            CapturedPageInput(
                uri = it,
                quad = if (autoDetectCrop) null else NormalizedQuad.FULL,
            )
        },
        folderId = folderId,
    )

    suspend fun createDocumentFromCaptures(
        captures: List<CapturedPageInput>,
        folderId: Long? = null,
    ): Long = withContext(Dispatchers.IO) {
        require(captures.isNotEmpty()) { "No scanned pages supplied" }
        val batchDir = File(scansDir, "batch_${UUID.randomUUID()}").apply { mkdirs() }
        val processed = mutableListOf<ProcessedPageFiles>()
        try {
            captures.forEach { input ->
                processed += materializeCapture(batchDir, input)
            }
            val now = System.currentTimeMillis()
            val title = DocumentHelpers.defaultOfficeTitle(now)
            val docId = db.withWriteTransaction {
                val id = dao.insertDocument(
                    DocumentEntity(
                        title = title,
                        folderId = folderId,
                        pageCount = processed.size,
                        thumbnailPath = processed.first().enhancedFile.absolutePath,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                val pages = processed.mapIndexed { index, item ->
                    PageEntity(
                        documentId = id,
                        position = index,
                        imagePath = item.enhancedFile.absolutePath,
                        rawImagePath = item.rawFile.absolutePath,
                        cropQuadJson = item.quad.toJson(),
                        filterMode = item.filter.name,
                        rotationDegrees = item.rotationDegrees,
                    )
                }
                dao.insertPages(pages)
                id
            }
            docLock(docId).withLock {
                rebuildPdfLocked(docId)
            }
            docId
        } catch (t: Throwable) {
            batchDir.deleteRecursively()
            throw t
        }
    }

    suspend fun appendCaptures(documentId: Long, captures: List<CapturedPageInput>) = withContext(Dispatchers.IO) {
        if (captures.isEmpty()) return@withContext
        docLock(documentId).withLock {
            val targetDir = File(scansDir, "doc_$documentId").apply { mkdirs() }
            val processed = mutableListOf<ProcessedPageFiles>()
            try {
                captures.forEach { input ->
                    processed += materializeCapture(targetDir, input)
                }
                db.withWriteTransaction {
                    val existing = dao.getPages(documentId)
                    val startPos = existing.size
                    val newPages = processed.mapIndexed { idx, item ->
                        PageEntity(
                            documentId = documentId,
                            position = startPos + idx,
                            imagePath = item.enhancedFile.absolutePath,
                            rawImagePath = item.rawFile.absolutePath,
                            cropQuadJson = item.quad.toJson(),
                            filterMode = item.filter.name,
                            rotationDegrees = item.rotationDegrees,
                        )
                    }
                    dao.insertPages(newPages)
                }
                rebuildPdfLocked(documentId)
            } catch (t: Throwable) {
                processed.forEach {
                    it.rawFile.delete()
                    it.enhancedFile.delete()
                }
                throw t
            }
        }
    }

    suspend fun updatePageEnhancement(
        documentId: Long,
        pageId: Long,
        quad: NormalizedQuad,
        filter: ScanFilter,
        rotationDegrees: Int,
    ) = withContext(Dispatchers.IO) {
        docLock(documentId).withLock {
            val pages = dao.getPages(documentId)
            val target = pages.firstOrNull { it.id == pageId } ?: return@withLock
            val rawFile = File(target.effectiveRawPath())
            val outDir = File(scansDir, "doc_$documentId").apply { mkdirs() }
            val newEnhanced = renderEnhancedFile(rawFile, outDir, quad, filter, rotationDegrees)
            val oldEnhancedPath = target.imagePath
            val oldQuad = NormalizedQuad.fromJson(target.cropQuadJson) ?: NormalizedQuad.FULL
            val geometryChanged = oldQuad != quad || target.rotationDegrees != rotationDegrees
            try {
                dao.updatePages(
                    listOf(
                        target.copy(
                            imagePath = newEnhanced.absolutePath,
                            rawImagePath = rawFile.absolutePath,
                            cropQuadJson = quad.toJson(),
                            filterMode = filter.name,
                            rotationDegrees = rotationDegrees,
                            ocrText = if (geometryChanged) "" else target.ocrText,
                            ocrLinesJson = if (geometryChanged) "" else target.ocrLinesJson,
                        ),
                    ),
                )
                rebuildPdfLocked(documentId)
                if (oldEnhancedPath != rawFile.absolutePath && oldEnhancedPath != newEnhanced.absolutePath) {
                    File(oldEnhancedPath).delete()
                }
            } catch (t: Throwable) {
                newEnhanced.delete()
                throw t
            }
        }
    }

    suspend fun applyFilterToDocument(documentId: Long, filter: ScanFilter) = withContext(Dispatchers.IO) {
        docLock(documentId).withLock {
            val pages = dao.getPages(documentId)
            if (pages.isEmpty()) return@withLock
            val outDir = File(scansDir, "doc_$documentId").apply { mkdirs() }
            val newFiles = mutableListOf<File>()
            val oldFilesToDelete = mutableListOf<String>()
            try {
                val updated = pages.map { page ->
                    val rawFile = File(page.effectiveRawPath())
                    val quad = NormalizedQuad.fromJson(page.cropQuadJson) ?: NormalizedQuad.FULL
                    val enhanced = renderEnhancedFile(rawFile, outDir, quad, filter, page.rotationDegrees)
                    newFiles += enhanced
                    if (page.imagePath != rawFile.absolutePath) oldFilesToDelete += page.imagePath
                    page.copy(
                        imagePath = enhanced.absolutePath,
                        rawImagePath = rawFile.absolutePath,
                        filterMode = filter.name,
                    )
                }
                dao.updatePages(updated)
                rebuildPdfLocked(documentId)
                oldFilesToDelete.forEach { File(it).delete() }
            } catch (t: Throwable) {
                newFiles.forEach { it.delete() }
                throw t
            }
        }
    }

    suspend fun movePage(documentId: Long, fromIndex: Int, toIndex: Int) = withContext(Dispatchers.IO) {
        docLock(documentId).withLock {
            val pages = dao.getPages(documentId)
            val reordered = DocumentHelpers.reorderPages(pages, fromIndex, toIndex)
            if (reordered !== pages) {
                dao.updatePages(reordered)
                rebuildPdfLocked(documentId)
            }
        }
    }

    suspend fun deletePage(documentId: Long, pageId: Long): Boolean = withContext(Dispatchers.IO) {
        docLock(documentId).withLock {
            val pages = dao.getPages(documentId)
            if (pages.size <= 1) {
                deleteDocumentLocked(documentId)
                return@withLock true
            }
            val target = pages.firstOrNull { it.id == pageId } ?: return@withLock false
            val remaining = pages.filter { it.id != pageId }
                .mapIndexed { idx, p -> p.copy(position = idx) }
            db.withWriteTransaction {
                dao.deletePage(target)
                dao.updatePages(remaining)
            }
            rebuildPdfLocked(documentId)
            File(target.imagePath).delete()
            if (target.rawImagePath.isNotBlank() && target.rawImagePath != target.imagePath) {
                File(target.rawImagePath).delete()
            }
            false
        }
    }

    suspend fun renameDocument(documentId: Long, newTitle: String) = withContext(Dispatchers.IO) {
        val clean = newTitle.trim()
        if (clean.isEmpty()) return@withContext
        docLock(documentId).withLock {
            val doc = dao.getDocument(documentId) ?: return@withContext
            val safeName = DocumentHelpers.sanitizeFileName(clean)
            val newFile = File(pdfsDir, "${safeName}_${doc.id}.pdf")
            val oldFile = doc.pdfPath.takeIf { it.isNotBlank() }?.let(::File)
            if (oldFile != null && oldFile.exists() && oldFile != newFile) {
                if (!oldFile.renameTo(newFile)) {
                    oldFile.copyTo(newFile, overwrite = true)
                    oldFile.delete()
                }
                dao.updateDocument(
                    doc.copy(
                        title = clean,
                        pdfPath = newFile.absolutePath,
                        fileSizeBytes = newFile.length(),
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            } else {
                dao.updateDocument(doc.copy(title = clean, updatedAt = System.currentTimeMillis()))
                if (oldFile == null || !oldFile.exists()) rebuildPdfLocked(documentId)
            }
        }
    }

    suspend fun assignFolder(documentId: Long, folderId: Long?) = withContext(Dispatchers.IO) {
        docLock(documentId).withLock {
            val doc = dao.getDocument(documentId) ?: return@withLock
            dao.updateDocument(doc.copy(folderId = folderId, updatedAt = System.currentTimeMillis()))
        }
    }

    suspend fun updateExportSettings(
        documentId: Long,
        preset: PdfQualityPreset,
        searchablePdf: Boolean,
    ) = withContext(Dispatchers.IO) {
        docLock(documentId).withLock {
            val doc = dao.getDocument(documentId) ?: return@withLock
            dao.updateDocument(
                doc.copy(
                    qualityPreset = preset.name,
                    searchablePdf = searchablePdf,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            rebuildPdfLocked(documentId)
        }
    }

    suspend fun runOcrOnDocument(
        documentId: Long,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ) = withContext(Dispatchers.IO) {
        docLock(documentId).withLock {
            runOcrLocked(documentId, silentFallback = false, onProgress = onProgress)
        }
    }

    suspend fun runOcrIfSearchable(documentId: Long) = withContext(Dispatchers.IO) {
        docLock(documentId).withLock {
            val doc = dao.getDocument(documentId) ?: return@withLock
            if (!doc.searchablePdf) return@withLock
            runOcrLocked(documentId, silentFallback = true)
        }
    }

    private suspend fun runOcrLocked(
        documentId: Long,
        silentFallback: Boolean,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ) {
        val pages = dao.getPages(documentId)
        if (pages.isEmpty()) return
        var anyUpdated = false
        pages.forEachIndexed { idx, page ->
            onProgress(idx + 1, pages.size)
            if (page.ocrLinesJson.isEmpty()) {
                val preClean = page.filter() == ScanFilter.ORIGINAL
                val res = if (silentFallback) {
                    runCatching { ocrEngine.recognizeFile(File(page.imagePath), preClean = preClean) }.getOrNull()
                } else {
                    ocrEngine.recognizeFile(File(page.imagePath), preClean = preClean)
                        ?: error("Unable to read page ${idx + 1} for OCR.")
                }
                if (res != null) {
                    dao.updatePages(
                        listOf(
                            page.copy(
                                ocrText = res.fullText,
                                ocrLinesJson = PageOcrResult.toJson(res),
                            ),
                        ),
                    )
                    anyUpdated = true
                }
            }
        }
        if (anyUpdated) rebuildPdfLocked(documentId)
    }

    suspend fun deleteDocument(documentId: Long) = withContext(Dispatchers.IO) {
        docLock(documentId).withLock {
            deleteDocumentLocked(documentId)
        }
        docLocks.remove(documentId)
    }

    private suspend fun deleteDocumentLocked(documentId: Long) {
        val doc = dao.getDocument(documentId) ?: return
        val pages = dao.getPages(documentId)
        if (doc.pdfPath.isNotEmpty()) File(doc.pdfPath).delete()
        pages.forEach { page ->
            val file = File(page.imagePath)
            file.delete()
            if (page.rawImagePath.isNotBlank() && page.rawImagePath != page.imagePath) {
                File(page.rawImagePath).delete()
            }
            file.parentFile?.takeIf { it.name.startsWith("batch_") && it.listFiles().isNullOrEmpty() }?.delete()
        }
        File(scansDir, "doc_$documentId").deleteRecursively()
        dao.deleteDocument(doc)
    }

    private suspend fun rebuildPdfLocked(documentId: Long): File? {
        val doc = dao.getDocument(documentId) ?: return null
        val pages = dao.getPages(documentId)
        if (pages.isEmpty()) return null

        val safeName = DocumentHelpers.sanitizeFileName(doc.title)
        val outFile = File(pdfsDir, "${safeName}_${doc.id}.pdf")

        AppLogger.trace("Repo", "rebuildPdf(doc=$documentId, pages=${pages.size}, preset=${doc.qualityPreset}, ocr=${doc.searchablePdf})") {
            pdfBuilder.buildPdf(
                pages = pages,
                preset = doc.preset(),
                includeSearchableOcr = doc.searchablePdf,
                outputFile = outFile,
            )
        }

        if (doc.pdfPath.isNotEmpty() && doc.pdfPath != outFile.absolutePath) {
            File(doc.pdfPath).delete()
        }

        val combinedOcr = pages.mapNotNull { it.ocrText.takeIf(String::isNotBlank) }
            .joinToString("\n\n")
        dao.updateDocument(
            doc.copy(
                pdfPath = outFile.absolutePath,
                thumbnailPath = pages.first().imagePath,
                pageCount = pages.size,
                fileSizeBytes = outFile.length(),
                ocrText = combinedOcr,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        return outFile
    }

    private data class ProcessedPageFiles(
        val rawFile: File,
        val enhancedFile: File,
        val quad: NormalizedQuad,
        val filter: ScanFilter,
        val rotationDegrees: Int,
    )

    private fun materializeCapture(dir: File, input: CapturedPageInput): ProcessedPageFiles {
        val rawFile = AppLogger.trace("Repo", "materializeRaw(hasFile=${input.rawFile != null})") {
            when {
                input.rawFile != null && input.rawFile.exists() -> {
                    val dest = File(dir, "raw_${UUID.randomUUID()}.jpg")
                    if (!input.rawFile.renameTo(dest)) {
                        input.rawFile.copyTo(dest, overwrite = true)
                        input.rawFile.delete()
                    }
                    dest
                }
                input.uri != null -> copyUriToDir(dir, input.uri, prefix = "raw_")
                else -> error("Missing image source")
            }
        }

        val quad = input.quad ?: run {
            val rawBitmap = AppLogger.trace("Repo", "decodeForDetect") {
                BitmapLoader.decodeOriented(rawFile, maxLongEdge = 2400, config = Bitmap.Config.ARGB_8888)
                    ?: error("Unable to decode captured image.")
            }
            try {
                AppLogger.trace("Repo", "detectQuad(${rawBitmap.width}x${rawBitmap.height})") {
                    DocumentDetector.detectFromBitmap(rawBitmap)
                }
            } finally {
                rawBitmap.recycle()
            }
        }

        val enhancedFile = renderEnhancedFile(
            rawFile = rawFile,
            outDir = dir,
            quad = quad,
            filter = input.filter,
            rotationDegrees = input.rotationDegrees,
        )
        return ProcessedPageFiles(rawFile, enhancedFile, quad, input.filter, input.rotationDegrees)
    }

    private fun renderEnhancedFile(
        rawFile: File,
        outDir: File,
        quad: NormalizedQuad,
        filter: ScanFilter,
        rotationDegrees: Int,
    ): File {
        val source = AppLogger.trace("Enhance", "decodeRaw(${rawFile.length() / 1024}KB)") {
            BitmapLoader.decodeOriented(rawFile, maxLongEdge = 2400, config = Bitmap.Config.ARGB_8888)
                ?: error("Unable to read raw page image.")
        }
        var warped: Bitmap? = null
        var enhanced: Bitmap? = null
        val outFile = File(outDir, "page_${UUID.randomUUID()}.jpg")
        try {
            warped = AppLogger.trace("Enhance", "warp(${source.width}x${source.height}, rot=$rotationDegrees)") {
                PerspectiveWarp.warpAndRotate(source, quad, rotationDegrees, maxLongEdge = 2400)
            }
            if (warped !== source) source.recycle()

            enhanced = AppLogger.trace("Enhance", "filter(${filter.name}, ${warped.width}x${warped.height})") {
                ImageEnhancer.enhanceBitmap(warped, filter)
            }
            if (enhanced !== warped) {
                warped.recycle()
                warped = null
            }

            AppLogger.trace("Enhance", "jpegCompress(${enhanced.width}x${enhanced.height})") {
                FileOutputStream(outFile).use { out ->
                    enhanced.compress(Bitmap.CompressFormat.JPEG, 92, out)
                }
            }
            return outFile
        } finally {
            enhanced?.recycle()
            if (warped != null && warped !== enhanced) warped.recycle()
            if (source !== warped && source !== enhanced && !source.isRecycled) source.recycle()
        }
    }

    private fun copyUriToDir(dir: File, uri: Uri, prefix: String = ""): File {
        val dest = File(dir, "$prefix${UUID.randomUUID()}.jpg")
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        } ?: error("Cannot read scanned URI: $uri")
        return dest
    }
}
