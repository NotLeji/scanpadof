package com.leji.scanpadof.data

import android.content.Context
import android.net.Uri
import androidx.room3.withWriteTransaction
import com.leji.scanpadof.engine.OcrEngine
import com.leji.scanpadof.engine.PageOcrResult
import com.leji.scanpadof.engine.PdfBuilder
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
    ): Long = withContext(Dispatchers.IO) {
        require(uris.isNotEmpty()) { "No scanned pages supplied" }
        val batchDir = File(scansDir, "batch_${UUID.randomUUID()}").apply { mkdirs() }
        val copiedFiles = mutableListOf<File>()
        try {
            uris.forEach { uri ->
                copiedFiles += copyUriToDir(batchDir, uri)
            }
            val now = System.currentTimeMillis()
            val title = DocumentHelpers.defaultOfficeTitle(now)
            val docId = db.withWriteTransaction {
                val id = dao.insertDocument(
                    DocumentEntity(
                        title = title,
                        folderId = folderId,
                        pageCount = copiedFiles.size,
                        thumbnailPath = copiedFiles.first().absolutePath,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
                val pages = copiedFiles.mapIndexed { index, file ->
                    PageEntity(
                        documentId = id,
                        position = index,
                        imagePath = file.absolutePath,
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

    suspend fun appendPagesFromScanUris(documentId: Long, uris: List<Uri>) = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext
        docLock(documentId).withLock {
            val targetDir = File(scansDir, "doc_$documentId").apply { mkdirs() }
            val copiedFiles = mutableListOf<File>()
            try {
                uris.forEach { uri -> copiedFiles += copyUriToDir(targetDir, uri) }
                db.withWriteTransaction {
                    val existing = dao.getPages(documentId)
                    val startPos = existing.size
                    val newPages = copiedFiles.mapIndexed { idx, file ->
                        PageEntity(
                            documentId = documentId,
                            position = startPos + idx,
                            imagePath = file.absolutePath,
                        )
                    }
                    dao.insertPages(newPages)
                }
                rebuildPdfLocked(documentId)
            } catch (t: Throwable) {
                copiedFiles.forEach { it.delete() }
                throw t
            }
        }
    }

    suspend fun replacePageImage(pageId: Long, documentId: Long, newImageUri: Uri) = withContext(Dispatchers.IO) {
        docLock(documentId).withLock {
            val pages = dao.getPages(documentId)
            val target = pages.firstOrNull { it.id == pageId } ?: return@withLock
            val targetDir = File(scansDir, "doc_$documentId").apply { mkdirs() }
            val newFile = copyUriToDir(targetDir, newImageUri)
            val oldPath = target.imagePath
            try {
                dao.updatePages(
                    listOf(
                        target.copy(
                            imagePath = newFile.absolutePath,
                            ocrText = "",
                            ocrLinesJson = "",
                        ),
                    ),
                )
                rebuildPdfLocked(documentId)
                File(oldPath).delete()
            } catch (t: Throwable) {
                newFile.delete()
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
            val pages = dao.getPages(documentId)
            if (pages.isEmpty()) return@withLock
            pages.forEachIndexed { idx, page ->
                onProgress(idx + 1, pages.size)
                if (page.ocrLinesJson.isEmpty()) {
                    val res = ocrEngine.recognizeFile(File(page.imagePath))
                        ?: error("Unable to read page ${idx + 1} for OCR.")
                    dao.updatePages(
                        listOf(
                            page.copy(
                                ocrText = res.fullText,
                                ocrLinesJson = PageOcrResult.toJson(res),
                            ),
                        ),
                    )
                }
            }
            rebuildPdfLocked(documentId)
        }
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

        pdfBuilder.buildPdf(
            pages = pages,
            preset = doc.preset(),
            includeSearchableOcr = doc.searchablePdf,
            outputFile = outFile,
        )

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

    private fun copyUriToDir(dir: File, uri: Uri): File {
        val dest = File(dir, "${UUID.randomUUID()}.jpg")
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        } ?: error("Cannot read scanned URI: $uri")
        return dest
    }
}
