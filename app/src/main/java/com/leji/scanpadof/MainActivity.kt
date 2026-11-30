package com.leji.scanpadof

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.leji.scanpadof.engine.NormalizedQuad
import com.leji.scanpadof.engine.ShareHelper
import com.leji.scanpadof.ui.MainViewModel
import com.leji.scanpadof.ui.screens.CameraScannerScreen
import com.leji.scanpadof.ui.screens.CropAdjustScreen
import com.leji.scanpadof.ui.screens.DocumentEditorScreen
import com.leji.scanpadof.ui.screens.EditorDocLoadState
import com.leji.scanpadof.ui.screens.LibraryScreen
import com.leji.scanpadof.ui.theme.ScanPadofTheme
import kotlinx.coroutines.flow.map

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
                val libraryState by vm.libraryState.collectAsStateWithLifecycle()
                val isBusy by vm.isBusy.collectAsStateWithLifecycle()
                val busyMessage by vm.busyMessage.collectAsStateWithLifecycle()
                val ocrProgress by vm.ocrProgress.collectAsStateWithLifecycle()
                val errorState by vm.errorState.collectAsStateWithLifecycle()

                var galleryTargetDocId by rememberSaveable { mutableLongStateOf(-1L) }

                val photoPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.PickMultipleVisualMedia(50),
                ) { uris ->
                    if (uris.isEmpty()) return@rememberLauncherForActivityResult
                    val targetDoc = galleryTargetDocId
                    if (targetDoc > 0) {
                        vm.appendUris(targetDoc, uris)
                        navController.popBackStack("editor/$targetDoc", inclusive = false)
                    } else {
                        vm.importOrScanNewDocument(uris) { docId ->
                            navController.navigate("editor/$docId") {
                                popUpTo("library")
                            }
                        }
                    }
                }

                fun launchGalleryPicker(appendToDocId: Long = -1L) {
                    galleryTargetDocId = appendToDocId
                    photoPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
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
                            onScanClick = { navController.navigate("scanner?docId=-1") },
                            onImportClick = { launchGalleryPicker(-1L) },
                            onDismissError = vm::clearError,
                        )
                    }

                    composable(
                        route = "scanner?docId={docId}",
                        arguments = listOf(
                            navArgument("docId") {
                                type = NavType.LongType
                                defaultValue = -1L
                            },
                        ),
                    ) { backStackEntry ->
                        val appendDocId = backStackEntry.arguments?.getLong("docId") ?: -1L
                        CameraScannerScreen(
                            onCancel = { navController.popBackStack() },
                            onPickGallery = { launchGalleryPicker(appendDocId) },
                            onConfirmCaptures = { captures ->
                                if (appendDocId > 0) {
                                    vm.appendCaptures(appendDocId, captures)
                                    navController.popBackStack()
                                } else {
                                    vm.createDocumentFromCaptures(captures) { docId ->
                                        navController.navigate("editor/$docId") {
                                            popUpTo("library")
                                        }
                                    }
                                }
                            },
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
                                navController.navigate("scanner?docId=$docId")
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
            }
        }
    }
}
