package com.leji.scanpadof.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.leji.scanpadof.data.DocumentEntity
import com.leji.scanpadof.data.DocumentRepository
import com.leji.scanpadof.data.FolderEntity
import com.leji.scanpadof.data.PageEntity
import com.leji.scanpadof.data.PdfQualityPreset
import com.leji.scanpadof.data.SortOrder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class LibraryUiState(
    val query: String = "",
    val selectedFolderId: Long? = null,
    val sortOrder: SortOrder = SortOrder.RECENT,
    val folders: List<FolderEntity> = emptyList(),
    val documents: List<DocumentEntity> = emptyList(),
    val isBusy: Boolean = false,
    val busyMessage: String = "",
    val errorMessage: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(
    private val repository: DocumentRepository,
) : ViewModel() {

    private val searchQuery = MutableStateFlow("")
    private val selectedFolderId = MutableStateFlow<Long?>(null)
    private val sortOrder = MutableStateFlow(SortOrder.RECENT)
    private val busyMessage = MutableStateFlow<String?>(null)
    private val errorMessage = MutableStateFlow<String?>(null)

    private val filteredDocs = combine(searchQuery, selectedFolderId) { q, fId -> q to fId }
        .flatMapLatest { (q, fId) -> repository.observeDocuments(q, fId) }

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
    }.combine(busyMessage) { state, busy ->
        state.copy(isBusy = busy != null, busyMessage = busy.orEmpty())
    }.combine(errorMessage) { state, err ->
        state.copy(errorMessage = err)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

    val ocrProgress = MutableStateFlow<String?>(null)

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
        errorMessage.value = null
    }

    fun reportError(message: String) {
        errorMessage.value = message
    }

    fun createFolder(name: String) {
        viewModelScope.launch {
            val id = repository.createFolder(name)
            if (id != null) selectedFolderId.value = id
        }
    }

    fun renameFolder(folderId: Long, name: String) {
        viewModelScope.launch { repository.renameFolder(folderId, name) }
    }

    fun deleteFolder(folderId: Long) {
        viewModelScope.launch {
            if (selectedFolderId.value == folderId) selectedFolderId.value = null
            repository.deleteFolder(folderId)
        }
    }

    fun importOrScanNewDocument(uris: List<Uri>, onCreated: (Long) -> Unit) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            busyMessage.value = "Saving ${uris.size} scanned page(s)..."
            errorMessage.value = null
            runCatching {
                repository.createDocumentFromScanUris(uris, selectedFolderId.value)
            }.onSuccess { docId ->
                busyMessage.value = null
                onCreated(docId)
            }.onFailure { err ->
                busyMessage.value = null
                errorMessage.value = err.message ?: "Failed to save scanned pages."
            }
        }
    }

    fun observeDocument(documentId: Long) = repository.observeDocument(documentId)

    fun observePages(documentId: Long) = repository.observePages(documentId)

    fun appendPages(documentId: Long, uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            busyMessage.value = "Adding ${uris.size} page(s)..."
            runCatching { repository.appendPagesFromScanUris(documentId, uris) }
                .onFailure { errorMessage.value = it.message ?: "Failed to add pages." }
            busyMessage.value = null
        }
    }

    fun replacePage(pageId: Long, documentId: Long, newUri: Uri) {
        viewModelScope.launch {
            busyMessage.value = "Updating cleaned page..."
            runCatching { repository.replacePageImage(pageId, documentId, newUri) }
                .onFailure { errorMessage.value = it.message ?: "Failed to update page." }
            busyMessage.value = null
        }
    }

    fun movePage(documentId: Long, fromIndex: Int, toIndex: Int) {
        viewModelScope.launch { repository.movePage(documentId, fromIndex, toIndex) }
    }

    fun deletePage(documentId: Long, pageId: Long, onDocumentDeleted: () -> Unit) {
        viewModelScope.launch {
            val docDeleted = repository.deletePage(documentId, pageId)
            if (docDeleted) onDocumentDeleted()
        }
    }

    fun renameDocument(documentId: Long, title: String) {
        viewModelScope.launch { repository.renameDocument(documentId, title) }
    }

    fun assignFolder(documentId: Long, folderId: Long?) {
        viewModelScope.launch { repository.assignFolder(documentId, folderId) }
    }

    fun updateExportSettings(documentId: Long, preset: PdfQualityPreset, searchablePdf: Boolean) {
        viewModelScope.launch {
            busyMessage.value = "Rebuilding PDF (${preset.label})..."
            runCatching { repository.updateExportSettings(documentId, preset, searchablePdf) }
                .onFailure { errorMessage.value = it.message ?: "Failed to build PDF." }
            busyMessage.value = null
        }
    }

    fun runOcr(documentId: Long) {
        viewModelScope.launch {
            ocrProgress.value = "Preparing OCR..."
            runCatching {
                repository.runOcrOnDocument(documentId) { done, total ->
                    ocrProgress.value = "Recognizing text (Page $done of $total)..."
                }
            }.onFailure {
                errorMessage.value = it.message ?: "Offline OCR failed."
            }
            ocrProgress.value = null
        }
    }

    fun deleteDocument(documentId: Long) {
        viewModelScope.launch { repository.deleteDocument(documentId) }
    }

    class Factory(private val repository: DocumentRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = MainViewModel(repository) as T
    }
}
