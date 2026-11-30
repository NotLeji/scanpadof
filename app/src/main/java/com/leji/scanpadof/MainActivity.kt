package com.leji.scanpadof

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.leji.scanpadof.data.PageEntity
import com.leji.scanpadof.engine.AppLogger
import com.leji.scanpadof.engine.ImageExportFormat
import com.leji.scanpadof.engine.NormalizedQuad
import com.leji.scanpadof.engine.ScannerLauncher
import com.leji.scanpadof.engine.ShareHelper
import com.leji.scanpadof.ui.MainViewModel
import com.leji.scanpadof.ui.screens.CropAdjustScreen
import com.leji.scanpadof.ui.screens.DocumentEditorScreen
import com.leji.scanpadof.ui.screens.EditorDocLoadState
import com.leji.scanpadof.ui.screens.LibraryScreen
import com.leji.scanpadof.ui.screens.LogSettingsSheet
import com.leji.scanpadof.ui.theme.ScanPadofTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TARGET_NEW = "NEW"
private const val TARGET_APPEND = "APPEND"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as ScanPadofApp

        setContent {
            val systemDark = isSystemInDarkTheme()
            var darkTheme by rememberSaveable { mutableStateOf(systemDark) }

            ScanPadofTheme(darkTheme = darkTheme) {
                val vm: MainViewModel = viewModel(
                    factory = MainViewModel.Factory(app.applicationContext, app.container.repository),
                )
                val navController = rememberNavController()
                val scope = rememberCoroutineScope()
                val libraryState by vm.libraryState.collectAsStateWithLifecycle()
                val isBusy by vm.isBusy.collectAsStateWithLifecycle()
                val busyMessage by vm.busyMessage.collectAsStateWithLifecycle()
                val ocrProgress by vm.ocrProgress.collectAsStateWithLifecycle()
                val errorState by vm.errorState.collectAsStateWithLifecycle()

                var pendingAction by rememberSaveable { mutableStateOf(TARGET_NEW) }
                var pendingDocId by rememberSaveable { mutableLongStateOf(-1L) }
                var showLogSettings by rememberSaveable { mutableStateOf(false) }

                val saveLogLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.CreateDocument("text/plain"),
                ) { uri ->
                    if (uri == null) return@rememberLauncherForActivityResult
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                val text = AppLogger.buildCombinedLogText()
                                contentResolver.openOutputStream(uri)?.use { out ->
                                    out.write(text.toByteArray(Charsets.UTF_8))
                                } ?: error("Unable to open destination file.")
                            }
                        }.onFailure { err ->
                            AppLogger.e("Settings", "Save log file failed", err)
                            vm.reportError(
                                getString(R.string.err_save_log_failed),
                                err.message ?: getString(R.string.err_save_log_msg),
                            )
                        }
                    }
                }

                val scannerResultLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartIntentSenderForResult(),
                ) { result ->
                    if (result.resultCode != RESULT_OK) return@rememberLauncherForActivityResult
                    val scanResult = GmsDocumentScanningResult.fromActivityResultIntent(result.data)
                    val uris = scanResult?.pages?.map { it.imageUri }.orEmpty()
                    if (uris.isEmpty()) return@rememberLauncherForActivityResult

                    if (pendingAction == TARGET_APPEND && pendingDocId > 0) {
                        vm.appendUris(pendingDocId, uris, autoDetectCrop = false)
                    } else {
                        vm.importOrScanNewDocument(uris, autoDetectCrop = false) { docId ->
                            navController.navigate("editor/$docId")
                        }
                    }
                }

                val photoPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.PickMultipleVisualMedia(50),
                ) { uris ->
                    if (uris.isEmpty()) return@rememberLauncherForActivityResult
                    vm.importOrScanNewDocument(uris, autoDetectCrop = true) { docId ->
                        navController.navigate("editor/$docId")
                    }
                }

                fun launchScanner(action: String, docId: Long = -1L, pageLimit: Int = 50) {
                    pendingAction = action
                    pendingDocId = docId
                    scope.launch {
                        runCatching {
                            val sender = ScannerLauncher.createScanIntentSender(
                                activity = this@MainActivity,
                                allowGalleryImport = true,
                                pageLimit = pageLimit,
                            )
                            scannerResultLauncher.launch(IntentSenderRequest.Builder(sender).build())
                        }.onFailure { err ->
                            vm.reportError(
                                title = getString(R.string.err_scanner_unavailable),
                                message = err.message ?: getString(R.string.err_scanner_message),
                                isScannerError = true,
                            )
                        }
                    }
                }

                fun shareDocumentPdf(pdfPath: String, title: String) {
                    ShareHelper.sharePdf(this@MainActivity, pdfPath, title).onFailure { err ->
                        vm.reportError(
                            title = getString(R.string.err_share_failed),
                            message = err.message ?: getString(R.string.err_share_pdf_msg),
                            isScannerError = false,
                        )
                    }
                }

                fun shareDocumentImages(
                    pagesToExport: List<PageEntity>,
                    title: String,
                    format: ImageExportFormat,
                ) {
                    scope.launch {
                        val paths = pagesToExport.map { it.imagePath }
                        val result = withContext(Dispatchers.IO) {
                            ShareHelper.prepareImageShareIntent(this@MainActivity, paths, title, format)
                        }.mapCatching { intent ->
                            ShareHelper.launchChooser(
                                this@MainActivity,
                                intent,
                                getString(R.string.chooser_share_format, format.label),
                            ).getOrThrow()
                        }
                        result.onFailure { err ->
                            vm.reportError(
                                title = getString(R.string.err_image_export_failed),
                                message = err.message ?: getString(R.string.err_image_export_msg, format.label),
                                isScannerError = false,
                            )
                        }
                    }
                }

                NavHost(navController = navController, startDestination = "library") {
                    composable("library") {
                        LibraryScreen(
                            state = libraryState,
                            darkTheme = darkTheme,
                            onToggleTheme = { darkTheme = !darkTheme },
                            onSearchChange = vm::setSearchQuery,
                            onSelectFolder = vm::selectFolder,
                            onToggleSort = vm::toggleSortOrder,
                            onCreateFolder = vm::createFolder,
                            onRenameFolder = vm::renameFolder,
                            onDeleteFolder = vm::deleteFolder,
                            onOpenDocument = { docId -> navController.navigate("editor/$docId") },
                            onShareDocument = { doc -> shareDocumentPdf(doc.pdfPath, doc.title) },
                            onRenameDocument = vm::renameDocument,
                            onMoveDocument = vm::assignFolder,
                            onDeleteDocument = vm::deleteDocument,
                            onScanClick = { launchScanner(TARGET_NEW) },
                            onImportClick = {
                                photoPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                )
                            },
                            onOpenLogSettings = { showLogSettings = true },
                            onDismissError = vm::clearError,
                        )
                    }

                    composable(
                        route = "editor/{docId}",
                        arguments = listOf(navArgument("docId") { type = NavType.LongType }),
                    ) { backStackEntry ->
                        val docId = backStackEntry.arguments?.getLong("docId") ?: return@composable
                        val docFlow = remember(docId) {
                            vm.observeDocument(docId).map { doc ->
                                if (doc == null) EditorDocLoadState.Missing else EditorDocLoadState.Loaded(doc)
                            }
                        }
                        val docState by docFlow.collectAsStateWithLifecycle(initialValue = EditorDocLoadState.Loading)
                        val pages by vm.observePages(docId).collectAsStateWithLifecycle(initialValue = emptyList())

                        DocumentEditorScreen(
                            docState = docState,
                            pages = pages,
                            folders = libraryState.folders,
                            isBusy = isBusy,
                            busyMessage = busyMessage,
                            ocrProgress = ocrProgress,
                            error = errorState,
                            onDismissError = vm::clearError,
                            onBack = { navController.popBackStack() },
                            onRename = { title -> vm.renameDocument(docId, title) },
                            onAssignFolder = { folderId -> vm.assignFolder(docId, folderId) },
                            onAdjustCleanPage = { page ->
                                navController.navigate("crop/$docId/${page.id}")
                            },
                            onQuickFilterPage = { page, filter ->
                                val quad = NormalizedQuad.fromJson(page.cropQuadJson) ?: NormalizedQuad.FULL
                                vm.updatePageEnhancement(
                                    documentId = docId,
                                    pageId = page.id,
                                    quad = quad,
                                    filter = filter,
                                    rotationDegrees = page.rotationDegrees,
                                )
                            },
                            onAddMorePages = {
                                launchScanner(TARGET_APPEND, docId = docId)
                            },
                            onMovePage = { from, to -> vm.movePage(docId, from, to) },
                            onDeletePage = { page ->
                                vm.deletePage(docId, page.id) {
                                    if (navController.currentBackStackEntry == backStackEntry) {
                                        navController.popBackStack()
                                    }
                                }
                            },
                            onRunOcr = { vm.runOcr(docId) },
                            onChangePreset = { preset, searchable ->
                                vm.updateExportSettings(docId, preset, searchable)
                            },
                            onSharePdf = { currentDoc -> shareDocumentPdf(currentDoc.pdfPath, currentDoc.title) },
                            onShareImages = { currentDoc, targetPages, format ->
                                shareDocumentImages(targetPages, currentDoc.title, format)
                            },
                        )
                    }

                    composable(
                        route = "crop/{docId}/{pageId}",
                        arguments = listOf(
                            navArgument("docId") { type = NavType.LongType },
                            navArgument("pageId") { type = NavType.LongType },
                        ),
                    ) { backStackEntry ->
                        val docId = backStackEntry.arguments?.getLong("docId") ?: return@composable
                        val pageId = backStackEntry.arguments?.getLong("pageId") ?: return@composable
                        val pages by vm.observePages(docId).collectAsStateWithLifecycle(initialValue = emptyList())
                        val targetPage = pages.firstOrNull { it.id == pageId }

                        CropAdjustScreen(
                            page = targetPage,
                            pageCount = pages.size,
                            isBusy = isBusy,
                            onBack = { navController.popBackStack() },
                            onSave = { quad, filter, rotation ->
                                vm.updatePageEnhancement(docId, pageId, quad, filter, rotation) {
                                    navController.popBackStack()
                                }
                            },
                            onApplyFilterToAll = { filter ->
                                vm.applyFilterToDocument(docId, filter) {
                                    navController.popBackStack()
                                }
                            },
                        )
                    }
                }

                if (showLogSettings) {
                    LogSettingsSheet(
                        onDismiss = { showLogSettings = false },
                        onSaveLogFile = {
                            saveLogLauncher.launch("scanpadof_log_${System.currentTimeMillis()}.txt")
                        },
                        onShareLog = {
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    ShareHelper.prepareLogShareIntent(
                                        this@MainActivity,
                                        AppLogger.buildCombinedLogText(),
                                        "scanpadof_log_${System.currentTimeMillis()}.txt",
                                    )
                                }.mapCatching { intent ->
                                    ShareHelper.launchChooser(
                                        this@MainActivity,
                                        intent,
                                        getString(R.string.chooser_share_log),
                                    ).getOrThrow()
                                }
                                res.onFailure { err ->
                                    vm.reportError(
                                        getString(R.string.err_share_log_failed),
                                        err.message ?: getString(R.string.err_share_log_msg),
                                    )
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}
