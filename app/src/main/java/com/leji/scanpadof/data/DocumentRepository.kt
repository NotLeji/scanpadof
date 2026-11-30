package com.leji.scanpadof.data

import android.content.Context
import android.net.Uri
import androidx.room3.withWriteTransaction
import com.leji.scanpadof.engine.OcrEngine
import com.leji.scanpadof.engine.PageOcrResult
import com.leji.scanpadof.engine.PdfBuilder
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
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
        val now = System.currentTimeMillis()
        val title = DocumentHelpers.defaultOfficeTitle(now)
        val docId = db.withWriteTransaction {
            val id = dao.insertDocument(
                DocumentEntity(
                    title = title,
                    folderId = folderId,
                    pageCount = uris.size,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            val pages = uris.mapIndexed { index, uri ->
                val dest = copyUriToInternalScan(id, uri)
                PageEntity(
                    documentId = id,
                    position = index,
                    imagePath = dest.absolutePath,
                )
            }
            dao.insertPages(pages)
            id
        }
        rebuildPdf(docId)
        docId
    }

    suspend fun appendPagesFromScanUris(documentId: Long, uris: List<Uri>) = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext
        db.withWriteTransaction {
            val existing = dao.getPages(documentId)
            val startPos = existing.size
            val newPages = uris.mapIndexed { idx, uri ->
                val dest = copyUriToInternalScan(documentId, uri)
                PageEntity(
                    documentId = documentId,
                    position = startPos + idx,
                    imagePath = dest.absolutePath,
                )
            }
            dao.insertPages(newPages)
        }
        rebuildPdf(documentId)
    }

    suspend fun replacePageImage(pageId: Long, documentId: Long, newImageUri: Uri) = withContext(Dispatchers.IO) {
        val pages = dao.getPages(documentId)
        val target = pages.firstOrNull { it.id == pageId } ?: return@withContext
        val newFile = copyUriToInternalScan(documentId, newImageUri)
        File(target.imagePath).delete()
        dao.updatePages(
            listOf(
                target.copy(
                    imagePath = newFile.absolutePath,
                    ocrText = "",
                    ocrLinesJson = "",
                ),
            ),
        )
        rebuildPdf(documentId)
    }

    suspend fun movePage(documentId: Long, fromIndex: Int, toIndex: Int) = withContext(Dispatchers.IO) {
        val pages = dao.getPages(documentId)
        val reordered = DocumentHelpers.reorderPages(pages, fromIndex, toIndex)
        if (reordered !== pages) {
            dao.updatePages(reordered)
            rebuildPdf(documentId)
        }
    }

    suspend fun deletePage(documentId: Long, pageId: Long): Boolean = withContext(Dispatchers.IO) {
        val pages = dao.getPages(documentId)
        if (pages.size <= 1) {
            deleteDocument(documentId)
            return@withContext true
        }
        val target = pages.firstOrNull { it.id == pageId } ?: return@withContext false
        File(target.imagePath).delete()
        val remaining = pages.filter { it.id != pageId }
            .mapIndexed { idx, p -> p.copy(position = idx) }
        db.withWriteTransaction {
            dao.deletePage(target)
            dao.updatePages(remaining)
        }
        rebuildPdf(documentId)
        false
    }

    suspend fun renameDocument(documentId: Long, newTitle: String) = withContext(Dispatchers.IO) {
        val clean = newTitle.trim()
        if (clean.isEmpty()) return@withContext
        val doc = dao.getDocument(documentId) ?: return@withContext
        dao.updateDocument(doc.copy(title = clean, updatedAt = System.currentTimeMillis()))
        rebuildPdf(documentId)
    }

    suspend fun assignFolder(documentId: Long, folderId: Long?) = withContext(Dispatchers.IO) {
        val doc = dao.getDocument(documentId) ?: return@withContext
        dao.updateDocument(doc.copy(folderId = folderId, updatedAt = System.currentTimeMillis()))
    }

    suspend fun updateExportSettings(
        documentId: Long,
        preset: PdfQualityPreset,
        searchablePdf: Boolean,
    ) = withContext(Dispatchers.IO) {
        val doc = dao.getDocument(documentId) ?: return@withContext
        dao.updateDocument(
            doc.copy(
                qualityPreset = preset.name,
                searchablePdf = searchablePdf,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        rebuildPdf(documentId)
    }

    suspend fun runOcrOnDocument(
        documentId: Long,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ) = withContext(Dispatchers.IO) {
        val pages = dao.getPages(documentId)
        if (pages.isEmpty()) return@withContext
        val updated = pages.mapIndexed { idx, page ->
            onProgress(idx + 1, pages.size)
            if (page.ocrLinesJson.isNotEmpty()) {
                page
            } else {
                val res = ocrEngine.recognizeFile(File(page.imagePath))
                page.copy(
                    ocrText = res.fullText,
                    ocrLinesJson = PageOcrResult.toJson(res),
                )
            }
        }
        dao.updatePages(updated)
        rebuildPdf(documentId)
    }

    suspend fun deleteDocument(documentId: Long) = withContext(Dispatchers.IO) {
        val doc = dao.getDocument(documentId) ?: return@withContext
        val pages = dao.getPages(documentId)
        pages.forEach { File(it.imagePath).delete() }
        if (doc.pdfPath.isNotEmpty()) File(doc.pdfPath).delete()
        File(scansDir, "doc_$documentId").deleteRecursively()
        dao.deleteDocument(doc)
    }

    suspend fun rebuildPdf(documentId: Long): File? = withContext(Dispatchers.IO) {
        val doc = dao.getDocument(documentId) ?: return@withContext null
        val pages = dao.getPages(documentId)
        if (pages.isEmpty()) return@withContext null

        val safeName = DocumentHelpers.sanitizeFileName(doc.title)
        val outFile = File(pdfsDir, "${safeName}_${doc.id}.pdf")
        if (doc.pdfPath.isNotEmpty() && doc.pdfPath != outFile.absolutePath) {
            File(doc.pdfPath).delete()
        }

        pdfBuilder.buildPdf(
            pages = pages,
            preset = doc.preset(),
            includeSearchableOcr = doc.searchablePdf,
            outputFile = outFile,
        )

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
        outFile
    }

    private fun copyUriToInternalScan(documentId: Long, uri: Uri): File {
        val docDir = File(scansDir, "doc_$documentId").apply { mkdirs() }
        val dest = File(docDir, "${UUID.randomUUID()}.jpg")
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        } ?: error("Cannot read scanned URI: $uri")
        return dest
    }
}
