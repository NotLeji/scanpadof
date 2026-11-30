package com.leji.scanpadof.ui

import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.leji.scanpadof.R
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
    private val appContext: Context,
    private val repository: DocumentRepository,
) : ViewModel() {

    private fun str(@StringRes id: Int, vararg args: Any): String =
        if (args.isEmpty()) appContext.getString(id) else appContext.getString(id, *args)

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
        errorTitle: String = str(R.string.err_operation_failed),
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
                    message = t.message ?: str(R.string.err_unexpected),
                    isScannerError = false,
                )
            } finally {
                if (busyLabel != null) activeOps.update { it - busyLabel }
            }
        }
    }

    fun createFolder(name: String) = launchTracked(errorTitle = str(R.string.err_folder)) {
        val id = repository.createFolder(name)
        if (id != null) selectedFolderId.value = id
    }

    fun renameFolder(folderId: Long, name: String) = launchTracked(errorTitle = str(R.string.err_folder)) {
        repository.renameFolder(folderId, name)
    }

    fun deleteFolder(folderId: Long) = launchTracked(errorTitle = str(R.string.err_folder)) {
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
            busyLabel = str(R.string.busy_enhancing_pages, uris.size),
            errorTitle = str(R.string.err_save_failed),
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
        launchTracked(
            busyLabel = str(R.string.busy_adding_pages, captures.size),
            errorTitle = str(R.string.err_add_pages_failed),
        ) {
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
        busyLabel = str(R.string.busy_applying_filter, str(filter.labelRes)),
        errorTitle = str(R.string.err_page_update_failed),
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
        busyLabel = str(R.string.busy_applying_filter_all, str(filter.labelRes)),
        errorTitle = str(R.string.err_filter_update_failed),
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
        errorTitle = str(R.string.err_reorder_failed),
    ) {
        repository.movePage(documentId, fromIndex, toIndex)
    }

    fun deletePage(documentId: Long, pageId: Long, onDocumentDeleted: () -> Unit) = launchTracked(
        busyLabel = str(R.string.busy_deleting_page),
        errorTitle = str(R.string.err_delete_failed),
    ) {
        val docDeleted = repository.deletePage(documentId, pageId)
        if (docDeleted) onDocumentDeleted()
    }

    fun renameDocument(documentId: Long, title: String) = launchTracked(
        errorTitle = str(R.string.err_rename_failed),
    ) {
        repository.renameDocument(documentId, title)
    }

    fun assignFolder(documentId: Long, folderId: Long?) = launchTracked(
        errorTitle = str(R.string.err_move_folder_failed),
    ) {
        repository.assignFolder(documentId, folderId)
    }

    fun updateExportSettings(documentId: Long, preset: PdfQualityPreset, searchablePdf: Boolean) = launchTracked(
        busyLabel = str(R.string.busy_rebuilding_pdf, str(preset.labelRes)),
        errorTitle = str(R.string.err_pdf_export_failed),
    ) {
        repository.updateExportSettings(documentId, preset, searchablePdf)
    }

    fun runOcr(documentId: Long) {
        if (ocrProgress.value != null) return
        viewModelScope.launch {
            ocrProgress.value = str(R.string.busy_preparing_ocr)
            try {
                repository.runOcrOnDocument(documentId) { done, total ->
                    ocrProgress.value = str(R.string.busy_recognizing_page, done, total)
                }
            } catch (t: Throwable) {
                errorState.value = UiError(
                    title = str(R.string.err_ocr_failed),
                    message = t.message ?: str(R.string.err_ocr_extract),
                    isScannerError = false,
                )
            } finally {
                ocrProgress.value = null
            }
        }
    }

    fun deleteDocument(documentId: Long) = launchTracked(
        errorTitle = str(R.string.err_delete_failed),
    ) {
        repository.deleteDocument(documentId)
    }

    class Factory(
        private val appContext: Context,
        private val repository: DocumentRepository,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            MainViewModel(appContext.applicationContext, repository) as T
    }
}
