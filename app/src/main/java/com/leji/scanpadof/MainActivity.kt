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
import com.leji.scanpadof.engine.ScannerLauncher
import com.leji.scanpadof.engine.ShareHelper
import com.leji.scanpadof.ui.MainViewModel
import com.leji.scanpadof.ui.screens.DocumentEditorScreen
import com.leji.scanpadof.ui.screens.LibraryScreen
import com.leji.scanpadof.ui.theme.ScanPadofTheme
import kotlinx.coroutines.launch

private sealed interface PendingScanTarget {
    data object NewDocument : PendingScanTarget
    data class AppendPages(val documentId: Long) : PendingScanTarget
    data class ReplacePage(val documentId: Long, val page: PageEntity) : PendingScanTarget
}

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
                val ocrProgress by vm.ocrProgress.collectAsStateWithLifecycle()

                var pendingTarget by remember { mutableStateOf<PendingScanTarget>(PendingScanTarget.NewDocument) }

                val scannerResultLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartIntentSenderForResult(),
                ) { result ->
                    if (result.resultCode != RESULT_OK) return@rememberLauncherForActivityResult
                    val scanResult = GmsDocumentScanningResult.fromActivityResultIntent(result.data)
                    val uris = scanResult?.pages?.map { it.imageUri }.orEmpty()
                    if (uris.isEmpty()) return@rememberLauncherForActivityResult

                    when (val target = pendingTarget) {
                        PendingScanTarget.NewDocument -> vm.importOrScanNewDocument(uris) { docId ->
                            navController.navigate("editor/$docId")
                        }
                        is PendingScanTarget.AppendPages -> vm.appendPages(target.documentId, uris)
                        is PendingScanTarget.ReplacePage -> vm.replacePage(target.page.id, target.documentId, uris.first())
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

                fun launchScanner(target: PendingScanTarget, pageLimit: Int = 50) {
                    pendingTarget = target
                    scope.launch {
                        runCatching {
                            ScannerLauncher.createScanIntentSender(
                                activity = this@MainActivity,
                                allowGalleryImport = true,
                                pageLimit = pageLimit,
                            )
                        }.onSuccess { sender ->
                            scannerResultLauncher.launch(IntentSenderRequest.Builder(sender).build())
                        }.onFailure { err ->
                            vm.reportError(
                                err.message ?: "Google Play Services scanner module is updating or offline. Retry or import a photo from Gallery.",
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
                            onShareDocument = { doc ->
                                ShareHelper.sharePdf(this@MainActivity, doc.pdfPath, doc.title)
                            },
                            onRenameDocument = vm::renameDocument,
                            onMoveDocument = vm::assignFolder,
                            onDeleteDocument = vm::deleteDocument,
                            onScanClick = { launchScanner(PendingScanTarget.NewDocument) },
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
                        val doc by vm.observeDocument(docId).collectAsStateWithLifecycle(initialValue = null)
                        val pages by vm.observePages(docId).collectAsStateWithLifecycle(initialValue = emptyList())

                        DocumentEditorScreen(
                            document = doc,
                            pages = pages,
                            folders = libraryState.folders,
                            ocrProgress = ocrProgress,
                            onBack = { navController.popBackStack() },
                            onRename = { title -> vm.renameDocument(docId, title) },
                            onAssignFolder = { folderId -> vm.assignFolder(docId, folderId) },
                            onAdjustCleanPage = { page ->
                                launchScanner(PendingScanTarget.ReplacePage(docId, page), pageLimit = 1)
                            },
                            onAddMorePages = {
                                launchScanner(PendingScanTarget.AppendPages(docId))
                            },
                            onMovePage = { from, to -> vm.movePage(docId, from, to) },
                            onDeletePage = { page ->
                                vm.deletePage(docId, page.id) { navController.popBackStack() }
                            },
                            onRunOcr = { vm.runOcr(docId) },
                            onChangePreset = { preset, searchable ->
                                vm.updateExportSettings(docId, preset, searchable)
                            },
                            onSharePdf = { currentDoc ->
                                ShareHelper.sharePdf(this@MainActivity, currentDoc.pdfPath, currentDoc.title)
                            },
                        )
                    }
                }
            }
        }
    }
}
