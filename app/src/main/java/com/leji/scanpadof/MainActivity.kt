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
import com.leji.scanpadof.engine.ScannerLauncher
import com.leji.scanpadof.engine.ShareHelper
import com.leji.scanpadof.ui.MainViewModel
import com.leji.scanpadof.ui.screens.DocumentEditorScreen
import com.leji.scanpadof.ui.screens.EditorDocLoadState
import com.leji.scanpadof.ui.screens.LibraryScreen
import com.leji.scanpadof.ui.theme.ScanPadofTheme
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private const val TARGET_NEW = "NEW"
private const val TARGET_APPEND = "APPEND"
private const val TARGET_REPLACE = "REPLACE"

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
                    factory = MainViewModel.Factory(app.container.repository),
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
                var pendingPageId by rememberSaveable { mutableLongStateOf(-1L) }

                val scannerResultLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartIntentSenderForResult(),
                ) { result ->
                    if (result.resultCode != RESULT_OK) return@rememberLauncherForActivityResult
                    val scanResult = GmsDocumentScanningResult.fromActivityResultIntent(result.data)
                    val uris = scanResult?.pages?.map { it.imageUri }.orEmpty()
                    if (uris.isEmpty()) return@rememberLauncherForActivityResult

                    when (pendingAction) {
                        TARGET_APPEND -> if (pendingDocId > 0) vm.appendPages(pendingDocId, uris)
                        TARGET_REPLACE -> if (pendingDocId > 0 && pendingPageId > 0) {
                            vm.replacePage(pendingPageId, pendingDocId, uris.first())
                        }
                        else -> vm.importOrScanNewDocument(uris) { docId ->
                            navController.navigate("editor/$docId")
                        }
                    }
                }

                val photoPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.PickMultipleVisualMedia(50),
                ) { uris ->
                    if (uris.isEmpty()) return@rememberLauncherForActivityResult
                    vm.importOrScanNewDocument(uris) { docId ->
                        navController.navigate("editor/$docId")
                    }
                }

                fun launchScanner(action: String, docId: Long = -1L, pageId: Long = -1L, pageLimit: Int = 50) {
                    pendingAction = action
                    pendingDocId = docId
                    pendingPageId = pageId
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
                                title = "Scanner unavailable",
                                message = err.message ?: "Google Play Services scanner module is updating or offline. Retry or import a photo from Gallery.",
                                isScannerError = true,
                            )
                        }
                    }
                }

                fun shareDocumentPdf(pdfPath: String, title: String) {
                    ShareHelper.sharePdf(this@MainActivity, pdfPath, title).onFailure { err ->
                        vm.reportError(
                            title = "Share failed",
                            message = err.message ?: "Unable to share PDF.",
                            isScannerError = false,
                        )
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
                                launchScanner(TARGET_REPLACE, docId = docId, pageId = page.id, pageLimit = 1)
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
                        )
                    }
                }
            }
        }
    }
}
