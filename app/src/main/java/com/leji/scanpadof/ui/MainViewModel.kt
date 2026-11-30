package com.leji.scanpadof.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.leji.scanpadof.data.CapturedPageInput
import com.leji.scanpadof.data.DocumentEntity
import com.leji.scanpadof.data.DocumentRepository
import com.leji.scanpadof.data.FolderEntity
import com.leji.scanpadof.data.PdfQualityPreset
import com.leji.scanpadof.data.SortOrder
import com.leji.scanpadof.engine.AppLogger
import com.leji.scanpadof.engine.NormalizedQuad
import com.leji.scanpadof.engine.ScanFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class UiError(
    val title: String,
    val message: String,
    val isScannerError: Boolean = false,
)

data class LibraryUiState(
    val query: String = "",
    val selectedFolderId: Long? = null,
    val sortOrder: SortOrder = SortOrder.RECENT,
    val folders: List<FolderEntity> = emptyList(),
    val documents: List<DocumentEntity> = emptyList(),
    val isBusy: Boolean = false,
    val busyMessage: String = "",
    val error: UiError? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(
    private val repository: DocumentRepository,
) : ViewModel() {

    private val searchQuery = MutableStateFlow("")
    private val selectedFolderId = MutableStateFlow<Long?>(null)
    private val sortOrder = MutableStateFlow(SortOrder.RECENT)
    private val activeOps = MutableStateFlow<List<String>>(emptyList())
    private val silentOcrJobs = mutableMapOf<Long, Job>()
    val errorState = MutableStateFlow<UiError?>(null)
    val ocrProgress = MutableStateFlow<String?>(null)

    private val filteredDocs = combine(searchQuery, selectedFolderId) { q, fId -> q to fId }
        .flatMapLatest { (q, fId) -> repository.observeDocuments(q, fId) }

    val isBusy: StateFlow<Boolean> = activeOps
        .combine(ocrProgress) { ops, ocr -> ops.isNotEmpty() || ocr != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val busyMessage: StateFlow<String> = activeOps
        .combine(ocrProgress) { ops, ocr -> ocr ?: ops.lastOrNull().orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    val libraryState: StateFlow<LibraryUiState> = combine(
        searchQuery,
        selectedFolderId,
        sortOrder,
        repository.observeFolders(),
        filteredDocs,
    ) { q, fId, sort, folders, docs ->
        val sorted = when (sort) {
            SortOrder.RECENT -> docs.sortedByDescending { it.updatedAt }
            SortOrder.NAME -> docs.sortedBy { it.title.lowercase() }
        }
        LibraryUiState(
            query = q,
            selectedFolderId = fId,
            sortOrder = sort,
            folders = folders,
            documents = sorted,
        )
    }.combine(activeOps) { state, ops ->
        state.copy(isBusy = ops.isNotEmpty(), busyMessage = ops.lastOrNull().orEmpty())
    }.combine(errorState) { state, err ->
        state.copy(error = err)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

    fun setSearchQuery(value: String) {
        searchQuery.value = value
    }

    fun selectFolder(folderId: Long?) {
        selectedFolderId.value = folderId
    }

    fun toggleSortOrder() {
        sortOrder.value = if (sortOrder.value == SortOrder.RECENT) SortOrder.NAME else SortOrder.RECENT
    }

    fun clearError() {
        errorState.value = null
    }

    fun reportError(title: String, message: String, isScannerError: Boolean = false) {
        errorState.value = UiError(title = title, message = message, isScannerError = isScannerError)
    }

    private fun launchTracked(
        busyLabel: String? = null,
        errorTitle: String = "Operation failed",
        block: suspend () -> Unit,
    ) {
        viewModelScope.launch {
            if (busyLabel != null) activeOps.update { it + busyLabel }
            try {
                block()
            } catch (t: Throwable) {
                AppLogger.e("ViewModel", "$errorTitle ($busyLabel)", t)
                errorState.value = UiError(
                    title = errorTitle,
                    message = t.message ?: "Unexpected error occurred.",
                    isScannerError = false,
                )
            } finally {
                if (busyLabel != null) activeOps.update { it - busyLabel }
            }
        }
    }

    fun createFolder(name: String) = launchTracked(errorTitle = "Folder error") {
        val id = repository.createFolder(name)
        if (id != null) selectedFolderId.value = id
    }

    fun renameFolder(folderId: Long, name: String) = launchTracked(errorTitle = "Folder error") {
        repository.renameFolder(folderId, name)
    }

    fun deleteFolder(folderId: Long) = launchTracked(errorTitle = "Folder error") {
        if (selectedFolderId.value == folderId) selectedFolderId.value = null
        repository.deleteFolder(folderId)
    }

    fun importOrScanNewDocument(
        uris: List<Uri>,
        autoDetectCrop: Boolean = false,
        onCreated: (Long) -> Unit,
    ) {
        if (uris.isEmpty()) return
        launchTracked(
            busyLabel = "Enhancing ${uris.size} page(s)...",
            errorTitle = "Save failed",
        ) {
            errorState.value = null
            val docId = repository.createDocumentFromScanUris(
                uris = uris,
                folderId = selectedFolderId.value,
                autoDetectCrop = autoDetectCrop,
            )
            onCreated(docId)
            triggerSilentOcr(docId)
        }
    }

    fun observeDocument(documentId: Long) = repository.observeDocument(documentId)

    fun observePages(documentId: Long) = repository.observePages(documentId)

    fun appendCaptures(documentId: Long, captures: List<CapturedPageInput>) {
        if (captures.isEmpty()) return
        launchTracked(busyLabel = "Enhancing ${captures.size} page(s)...", errorTitle = "Add pages failed") {
            repository.appendCaptures(documentId, captures)
            triggerSilentOcr(documentId)
        }
    }

    fun appendUris(documentId: Long, uris: List<Uri>, autoDetectCrop: Boolean = false) {
        if (uris.isEmpty()) return
        appendCaptures(
            documentId,
            uris.map {
                CapturedPageInput(
                    uri = it,
                    quad = if (autoDetectCrop) null else NormalizedQuad.FULL,
                )
            },
        )
    }

    fun updatePageEnhancement(
        documentId: Long,
        pageId: Long,
        quad: NormalizedQuad,
        filter: ScanFilter,
        rotationDegrees: Int,
        onDone: () -> Unit = {},
    ) = launchTracked(
        busyLabel = "Applying ${filter.label}...",
        errorTitle = "Page update failed",
    ) {
        repository.updatePageEnhancement(documentId, pageId, quad, filter, rotationDegrees)
        onDone()
        triggerSilentOcr(documentId)
    }

    fun applyFilterToDocument(
        documentId: Long,
        filter: ScanFilter,
        onDone: () -> Unit = {},
    ) = launchTracked(
        busyLabel = "Applying ${filter.label} to all pages...",
        errorTitle = "Filter update failed",
    ) {
        repository.applyFilterToDocument(documentId, filter)
        onDone()
        triggerSilentOcr(documentId)
    }

    private fun triggerSilentOcr(documentId: Long) {
        silentOcrJobs.remove(documentId)?.cancel()
        silentOcrJobs[documentId] = viewModelScope.launch(Dispatchers.Default) {
            delay(800L)
            runCatching {
                AppLogger.traceSuspend("OCR", "silentOcr(doc=$documentId)") {
                    repository.runOcrIfSearchable(documentId)
                }
            }.onFailure { err ->
                AppLogger.e("OCR", "silentOcr failed(doc=$documentId)", err)
            }
        }
    }

    fun movePage(documentId: Long, fromIndex: Int, toIndex: Int) = launchTracked(
        errorTitle = "Reorder failed",
    ) {
        repository.movePage(documentId, fromIndex, toIndex)
    }

    fun deletePage(documentId: Long, pageId: Long, onDocumentDeleted: () -> Unit) = launchTracked(
        busyLabel = "Deleting page...",
        errorTitle = "Delete failed",
    ) {
        val docDeleted = repository.deletePage(documentId, pageId)
        if (docDeleted) onDocumentDeleted()
    }

    fun renameDocument(documentId: Long, title: String) = launchTracked(
        errorTitle = "Rename failed",
    ) {
        repository.renameDocument(documentId, title)
    }

    fun assignFolder(documentId: Long, folderId: Long?) = launchTracked(
        errorTitle = "Move folder failed",
    ) {
        repository.assignFolder(documentId, folderId)
    }

    fun updateExportSettings(documentId: Long, preset: PdfQualityPreset, searchablePdf: Boolean) = launchTracked(
        busyLabel = "Rebuilding PDF (${preset.label})...",
        errorTitle = "PDF export failed",
    ) {
        repository.updateExportSettings(documentId, preset, searchablePdf)
    }

    fun runOcr(documentId: Long) {
        if (ocrProgress.value != null) return
        viewModelScope.launch {
            ocrProgress.value = "Preparing OCR..."
            try {
                repository.runOcrOnDocument(documentId) { done, total ->
                    ocrProgress.value = "Recognizing text (Page $done of $total)..."
                }
            } catch (t: Throwable) {
                errorState.value = UiError(
                    title = "Offline OCR failed",
                    message = t.message ?: "Unable to extract text on device.",
                    isScannerError = false,
                )
            } finally {
                ocrProgress.value = null
            }
        }
    }

    fun deleteDocument(documentId: Long) = launchTracked(
        errorTitle = "Delete failed",
    ) {
        repository.deleteDocument(documentId)
    }

    class Factory(private val repository: DocumentRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = MainViewModel(repository) as T
    }
}
