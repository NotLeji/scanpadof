package com.leji.scanpadof.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.leji.scanpadof.R
import com.leji.scanpadof.data.DocumentEntity
import com.leji.scanpadof.data.DocumentHelpers
import com.leji.scanpadof.data.FolderEntity
import com.leji.scanpadof.data.PageEntity
import com.leji.scanpadof.data.PdfQualityPreset
import com.leji.scanpadof.engine.ImageExportFormat
import com.leji.scanpadof.engine.ScanFilter
import com.leji.scanpadof.ui.UiError
import java.io.File

sealed interface EditorDocLoadState {
    data object Loading : EditorDocLoadState
    data object Missing : EditorDocLoadState
    data class Loaded(val document: DocumentEntity) : EditorDocLoadState
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DocumentEditorScreen(
    docState: EditorDocLoadState,
    pages: List<PageEntity>,
    folders: List<FolderEntity>,
    isBusy: Boolean,
    busyMessage: String,
    ocrProgress: String?,
    error: UiError?,
    onDismissError: () -> Unit,
    onBack: () -> Unit,
    onRename: (String) -> Unit,
    onAssignFolder: (Long?) -> Unit,
    onAdjustCleanPage: (PageEntity) -> Unit,
    onQuickFilterPage: (PageEntity, ScanFilter) -> Unit,
    onAddMorePages: () -> Unit,
    onMovePage: (Int, Int) -> Unit,
    onDeletePage: (PageEntity) -> Unit,
    onRunOcr: () -> Unit,
    onChangePreset: (PdfQualityPreset, Boolean) -> Unit,
    onSharePdf: (DocumentEntity) -> Unit,
    onShareImages: (DocumentEntity, List<PageEntity>, ImageExportFormat) -> Unit,
) {
    when (docState) {
        EditorDocLoadState.Loading -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                LoadingIndicator(modifier = Modifier.size(36.dp))
            }
            return
        }
        EditorDocLoadState.Missing -> {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            ) {
                Text(stringResource(R.string.editor_doc_not_found), style = MaterialTheme.typography.titleMedium)
                Button(onClick = onBack, shape = RoundedCornerShape(12.dp)) {
                    Text(stringResource(R.string.editor_back_to_library))
                }
            }
            return
        }
        is EditorDocLoadState.Loaded -> Unit
    }

    val document = docState.document
    var selectedPageId by rememberSaveable { mutableLongStateOf(-1L) }
    val safeIndex = pages.indexOfFirst { it.id == selectedPageId }.let { if (it >= 0) it else 0 }
    val activePage = pages.getOrNull(safeIndex)

    var showRenameDialog by remember { mutableStateOf(false) }
    var showExportSheet by remember { mutableStateOf(false) }
    var pagePendingDelete by remember { mutableStateOf<PageEntity?>(null) }

    val folderName = folders.firstOrNull { it.id == document.folderId }?.name ?: stringResource(R.string.label_unfiled)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    onClick = onBack,
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.size(44.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = document.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(
                            R.string.doc_meta_format,
                            pages.size,
                            DocumentHelpers.formatByteSize(document.fileSizeBytes),
                            folderName,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                FilledTonalButton(
                    onClick = { showRenameDialog = true },
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    modifier = Modifier.height(36.dp),
                ) {
                    Text(stringResource(R.string.action_rename), style = MaterialTheme.typography.labelMedium)
                }
            }
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            val target = activePage ?: return@Button
                            if (pages.size <= 1) {
                                pagePendingDelete = target
                            } else {
                                onDeletePage(target)
                            }
                        },
                        enabled = activePage != null && !isBusy,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier
                            .weight(0.26f)
                            .height(48.dp),
                    ) {
                        Text(stringResource(R.string.action_delete), maxLines = 1)
                    }

                    FilledTonalButton(
                        onClick = {
                            if (activePage != null && activePage.ocrText.isBlank()) onRunOcr()
                            showExportSheet = true
                        },
                        enabled = activePage != null,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier
                            .weight(0.34f)
                            .height(48.dp),
                    ) {
                        Text(stringResource(R.string.editor_ocr_text), maxLines = 1)
                    }

                    Button(
                        onClick = { showExportSheet = true },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier
                            .weight(0.40f)
                            .height(48.dp),
                    ) {
                        Text(stringResource(R.string.editor_export_pdf), maxLines = 1)
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (isBusy && !showExportSheet) {
                BusyBanner(message = busyMessage.ifEmpty { stringResource(R.string.editor_updating_doc) })
            }

            error?.let { err ->
                ErrorBanner(
                    error = err,
                    onRetryScan = activePage?.let { page ->
                        {
                            onDismissError()
                            onAdjustCleanPage(page)
                        }
                    },
                    onDismiss = onDismissError,
                )
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                ) {
                    if (activePage != null) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(vertical = 8.dp)
                                .shadow(4.dp, RoundedCornerShape(6.dp)),
                        ) {
                            AsyncImage(
                                model = ImageRequest.Builder(LocalContext.current)
                                    .data(File(activePage.imagePath))
                                    .crossfade(true)
                                    .build(),
                                contentDescription = stringResource(R.string.editor_scanned_page_cd, safeIndex + 1),
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.85f),
                            modifier = Modifier.align(Alignment.TopEnd),
                        ) {
                            Text(
                                text = stringResource(R.string.editor_page_indicator, safeIndex + 1, pages.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.background,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }

                        OutlinedButton(
                            onClick = { onAdjustCleanPage(activePage) },
                            enabled = !isBusy,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                            ),
                            modifier = Modifier.align(Alignment.BottomEnd),
                        ) {
                            Text(stringResource(R.string.editor_crop_clean), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            if (activePage != null) {
                val activeFilter = activePage.filter()
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(ScanFilter.entries) { filter ->
                        val selected = filter == activeFilter
                        Surface(
                            onClick = { if (!selected && !isBusy) onQuickFilterPage(activePage, filter) },
                            enabled = !isBusy,
                            shape = RoundedCornerShape(8.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                width = if (selected) 1.5.dp else 1.dp,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            ),
                        ) {
                            Text(
                                text = stringResource(filter.labelRes),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }

            Text(
                text = stringResource(R.string.editor_pages_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold,
            )

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(bottom = 8.dp),
            ) {
                itemsIndexed(pages, key = { _, p -> p.id }) { idx, page ->
                    val selected = idx == safeIndex
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            width = if (selected) 2.dp else 1.dp,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        ),
                        modifier = Modifier
                            .size(width = 68.dp, height = 88.dp)
                            .clickable { selectedPageId = page.id },
                    ) {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            AsyncImage(
                                model = ImageRequest.Builder(LocalContext.current)
                                    .data(File(page.imagePath))
                                    .build(),
                                contentDescription = stringResource(R.string.editor_page_cd, idx + 1),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                            )
                            if (selected) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TextButton(
                                        onClick = {
                                            if (idx > 0 && !isBusy) {
                                                selectedPageId = page.id
                                                onMovePage(idx, idx - 1)
                                            }
                                        },
                                        enabled = idx > 0 && !isBusy,
                                        contentPadding = PaddingValues(0.dp),
                                        modifier = Modifier.size(width = 24.dp, height = 24.dp),
                                    ) { Text("<") }
                                    Text(
                                        text = "${idx + 1}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    TextButton(
                                        onClick = {
                                            if (idx < pages.lastIndex && !isBusy) {
                                                selectedPageId = page.id
                                                onMovePage(idx, idx + 1)
                                            }
                                        },
                                        enabled = idx < pages.lastIndex && !isBusy,
                                        contentPadding = PaddingValues(0.dp),
                                        modifier = Modifier.size(width = 24.dp, height = 24.dp),
                                    ) { Text(">") }
                                }
                            } else {
                                Text(
                                    text = "${idx + 1}",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(vertical = 3.dp),
                                )
                            }
                        }
                    }
                }

                item {
                    Surface(
                        onClick = onAddMorePages,
                        enabled = !isBusy,
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.size(width = 68.dp, height = 88.dp),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                text = "+",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = stringResource(R.string.editor_add_page),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showRenameDialog) {
        TextInputDialog(
            title = stringResource(R.string.dialog_rename_file),
            initialValue = document.title,
            confirmLabel = stringResource(R.string.action_save),
            onDismiss = { showRenameDialog = false },
            onConfirm = {
                onRename(it)
                showRenameDialog = false
            },
        )
    }

    pagePendingDelete?.let { target ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.dialog_delete_document),
            message = stringResource(R.string.editor_delete_last_page_msg, document.title),
            onDismiss = { pagePendingDelete = null },
            onConfirm = {
                pagePendingDelete = null
                onDeletePage(target)
            },
        )
    }

    if (showExportSheet) {
        ExportOcrSheet(
            document = document,
            activePage = activePage,
            activePageNumber = safeIndex + 1,
            pageCount = pages.size,
            folders = folders,
            isBusy = isBusy,
            ocrProgress = ocrProgress,
            onDismiss = { showExportSheet = false },
            onRename = onRename,
            onAssignFolder = onAssignFolder,
            onChangePreset = onChangePreset,
            onRunOcr = onRunOcr,
            onSharePdf = {
                showExportSheet = false
                onSharePdf(document)
            },
            onShareImages = { format, allPages ->
                val targets = if (allPages) pages else listOfNotNull(activePage)
                if (targets.isNotEmpty()) {
                    showExportSheet = false
                    onShareImages(document, targets, format)
                }
            },
        )
    }
}
