package org.paperkit.feature.pdfeditor

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.NavigateBefore
import androidx.compose.material.icons.automirrored.rounded.NavigateNext
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FindReplace
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.Highlight
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.paperkit.core.common.RecentFileRepository
import org.paperkit.core.common.StorageManager
import org.paperkit.core.common.UnitConverter
import org.paperkit.core.designsystem.components.EmptyStateCard
import org.paperkit.core.designsystem.components.PaperKitTopBar
import org.paperkit.core.designsystem.components.ProcessingProgressDialog
import org.paperkit.core.designsystem.components.ToolActionChip
import org.paperkit.core.designsystem.theme.PaperKitColors

@Composable
fun PdfEditorRoute(
    storageManager: StorageManager,
    recentFileRepository: RecentFileRepository,
    defaultDpi: Int = 300,
    initialUri: Uri? = null,
    onBack: () -> Unit,
    onShareUri: (Uri, String) -> Unit = { _, _ -> },
    onOpenInTool: (String, Uri) -> Unit = { _, _ -> },
    onOpenSettings: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val viewModel: PdfEditorViewModel = viewModel(
        factory = PdfEditorViewModel.Factory(
            context = context,
            storageManager = storageManager,
            recentFileRepository = recentFileRepository,
            defaultDpi = defaultDpi,
        ),
    )

    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val pageBitmap by viewModel.pageBitmap.collectAsStateWithLifecycle()
    val thumbnails by viewModel.thumbnails.collectAsStateWithLifecycle()
    val embeddedTypefaces by viewModel.embeddedTypefaces.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showOverflowMenu by remember { mutableStateOf(false) }
    val isDark = isSystemInDarkTheme()

    val openPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.openPdf(uri)
    }

    val insertPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.insertPdfPages(uri)
    }

    val insertImagesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20),
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.insertImagesAsPages(uris)
    }

    LaunchedEffect(initialUri) {
        viewModel.consumeInitialUri(initialUri)
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeSnackbar()
    }

    // TopBar ← closes any open dialog/sheet/menu first, then confirms if dirty,
    // or returns immediately to Home when clean (never forcing an extra tap for toolMode).
    val handleTopBarBack: () -> Unit = {
        when {
            showOverflowMenu -> showOverflowMenu = false
            state.showExitConfirmDialog -> viewModel.dismissExitConfirmDialog()
            state.missingOcrPackMessage != null -> viewModel.dismissMissingOcrPackDialog()
            state.exportedInfo != null -> viewModel.dismissExportDialog()
            state.showOcrPicker -> viewModel.closeOcrPicker()
            state.showSearchReplace -> viewModel.closeSearchReplace()
            state.showSignaturePad -> viewModel.closeSignaturePad()
            state.showPageManager -> viewModel.closePageManager()
            state.activeTextSheet != null -> viewModel.dismissTextSheet()
            state.isDirty -> viewModel.showExitConfirmDialog()
            else -> onBack()
        }
    }

    // System Back steps out of menus, dialogs, sheets, match-mode, and non-default toolMode,
    // then prompts if dirty, or pops cleanly to Home via NavHost's safeNavigateBack.
    val hasSystemBackIntercept =
        showOverflowMenu ||
            state.showExitConfirmDialog ||
            state.missingOcrPackMessage != null ||
            state.exportedInfo != null ||
            state.showOcrPicker ||
            state.showSearchReplace ||
            state.showSignaturePad ||
            state.showPageManager ||
            state.activeTextSheet != null ||
            state.isMatchingAnotherLine ||
            state.toolMode != EditorToolMode.SELECT_MATCH ||
            state.isDirty

    val handleSystemBack: () -> Unit = {
        when {
            showOverflowMenu -> showOverflowMenu = false
            state.showExitConfirmDialog -> viewModel.dismissExitConfirmDialog()
            state.missingOcrPackMessage != null -> viewModel.dismissMissingOcrPackDialog()
            state.exportedInfo != null -> viewModel.dismissExportDialog()
            state.showOcrPicker -> viewModel.closeOcrPicker()
            state.showSearchReplace -> viewModel.closeSearchReplace()
            state.showSignaturePad -> viewModel.closeSignaturePad()
            state.showPageManager -> viewModel.closePageManager()
            state.activeTextSheet != null -> viewModel.dismissTextSheet()
            state.isMatchingAnotherLine -> viewModel.cancelMatchAnotherLine()
            state.toolMode != EditorToolMode.SELECT_MATCH -> viewModel.selectToolMode(EditorToolMode.SELECT_MATCH)
            state.isDirty -> viewModel.showExitConfirmDialog()
            else -> onBack()
        }
    }

    BackHandler(enabled = hasSystemBackIntercept) {
        handleSystemBack()
    }

    Scaffold(
        topBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 2.dp,
            ) {
                PaperKitTopBar(
                    title = state.displayName ?: "PDF Editor",
                    subtitle = if (state.hasDocument) {
                        "Page ${state.currentPageIndex + 1}/${state.pageCount} · ${state.edits.size} edit${if (state.edits.size == 1) "" else "s"}"
                    } else {
                        "Multilingual offline PDF editor"
                    },
                    onBack = handleTopBarBack,
                    actions = {
                    if (state.hasDocument) {
                        IconButton(
                            onClick = viewModel::undo,
                            enabled = state.canUndo,
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo")
                        }
                        IconButton(
                            onClick = viewModel::redo,
                            enabled = state.canRedo,
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = "Redo")
                        }
                        IconButton(onClick = viewModel::exportPdf) {
                            Icon(Icons.Rounded.Save, contentDescription = "Export PDF")
                        }
                        Box {
                            IconButton(onClick = { showOverflowMenu = true }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "More tools")
                            }
                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Search & Replace") },
                                    leadingIcon = { Icon(Icons.Rounded.FindReplace, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        viewModel.openSearchReplace()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Run Page OCR") },
                                    leadingIcon = { Icon(Icons.Rounded.DocumentScanner, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        viewModel.openOcrPicker()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Manage Pages") },
                                    leadingIcon = { Icon(Icons.Rounded.Layers, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        viewModel.openPageManager()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Open Another PDF") },
                                    leadingIcon = { Icon(Icons.Rounded.FolderOpen, contentDescription = null) },
                                    onClick = {
                                        showOverflowMenu = false
                                        openPdfLauncher.launch(arrayOf("application/pdf"))
                                    },
                                )
                            }
                        }
                    } else {
                        IconButton(onClick = { openPdfLauncher.launch(arrayOf("application/pdf")) }) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = "Open PDF")
                        }
                    }
                },
            )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (state.hasDocument) {
                Surface(tonalElevation = 3.dp, shadowElevation = 4.dp) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding(),
                    ) {
                        // Mode bar
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ToolActionChip(
                                label = EditorToolMode.SELECT_MATCH.label,
                                selected = state.toolMode == EditorToolMode.SELECT_MATCH,
                                onClick = { viewModel.selectToolMode(EditorToolMode.SELECT_MATCH) },
                                icon = Icons.Rounded.TouchApp,
                            )
                            ToolActionChip(
                                label = EditorToolMode.ADD_TEXT.label,
                                selected = state.toolMode == EditorToolMode.ADD_TEXT,
                                onClick = { viewModel.selectToolMode(EditorToolMode.ADD_TEXT) },
                                icon = Icons.Rounded.TextFields,
                            )
                            ToolActionChip(
                                label = EditorToolMode.DRAW_SIGN.label,
                                selected = state.toolMode == EditorToolMode.DRAW_SIGN,
                                onClick = { viewModel.selectToolMode(EditorToolMode.DRAW_SIGN) },
                                icon = Icons.Rounded.Draw,
                            )
                            ToolActionChip(
                                label = "Signature",
                                selected = false,
                                onClick = viewModel::openSignaturePad,
                                icon = Icons.Rounded.Gesture,
                            )
                            ToolActionChip(
                                label = EditorToolMode.HIGHLIGHT.label,
                                selected = state.toolMode == EditorToolMode.HIGHLIGHT,
                                onClick = { viewModel.selectToolMode(EditorToolMode.HIGHLIGHT) },
                                icon = Icons.Rounded.Highlight,
                            )
                            ToolActionChip(
                                label = EditorToolMode.REDACT.label,
                                selected = state.toolMode == EditorToolMode.REDACT,
                                onClick = { viewModel.selectToolMode(EditorToolMode.REDACT) },
                                icon = Icons.Rounded.Block,
                            )
                        }

                        // Page navigation + overlay toggle
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { viewModel.goToPage(state.currentPageIndex - 1) },
                                    enabled = state.currentPageIndex > 0,
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.NavigateBefore, contentDescription = "Previous page")
                                }
                                Text(
                                    text = "${state.currentPageIndex + 1} / ${state.pageCount}",
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                IconButton(
                                    onClick = { viewModel.goToPage(state.currentPageIndex + 1) },
                                    enabled = state.currentPageIndex < state.pageCount - 1,
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.NavigateNext, contentDescription = "Next page")
                                }
                            }

                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                // Legend chips (contrast-safe in light & dark mode)
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = Color(0xFF2563EB).copy(alpha = if (isDark) 0.24f else 0.14f),
                                ) {
                                    Text(
                                        text = "${state.currentPageNativeRuns.size} PDF",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isDark) Color(0xFF93C5FD) else Color(0xFF1D4ED8),
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = PaperKitColors.WarmAmber.copy(alpha = if (isDark) 0.24f else 0.18f),
                                ) {
                                    Text(
                                        text = "${state.currentPageOcrLines.size} OCR",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isDark) PaperKitColors.WarmAmber else Color(0xFFB45309),
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }
                                IconButton(onClick = viewModel::toggleOverlayBoxes) {
                                    Icon(
                                        imageVector = if (state.showOverlayBoxes) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                                        contentDescription = "Toggle text box outlines",
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (!state.hasDocument) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    EmptyStateCard(
                        icon = Icons.Rounded.EditNote,
                        title = "Multilingual PDF Editor",
                        description = "Open any digital or scanned PDF to match & edit English, Hindi, Tamil, Telugu, and Bengali text, add signatures, highlight, redact, or manage pages offline.",
                        actionLabel = "Open PDF",
                        onAction = { openPdfLauncher.launch(arrayOf("application/pdf")) },
                    )
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (state.isMatchingAnotherLine) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Style Sampling Mode: Tap any text line to copy its style",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = viewModel::cancelMatchAnotherLine) {
                                    Text("Cancel")
                                }
                            }
                        }
                    } else if (state.sampledStyle != null) {
                        val sampled = state.sampledStyle!!
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = PaperKitColors.EmeraldSuccess.copy(alpha = 0.14f),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Active sampled style: ${sampled.sourceLabel} (${"%.1f".format(sampled.fontSizePt)} pt)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = viewModel::clearSampledStyle) {
                                    Text("Reset")
                                }
                            }
                        }
                    }

                    val bmp = pageBitmap
                    if (bmp != null) {
                        PdfPageCanvas(
                            pageBitmap = bmp,
                            pageIndex = state.currentPageIndex,
                            pageWidthPt = state.pageWidthPt,
                            pageHeightPt = state.pageHeightPt,
                            toolMode = state.toolMode,
                            nativeRuns = state.currentPageNativeRuns,
                            ocrLines = state.currentPageOcrLines,
                            edits = state.currentPageEdits,
                            showOverlayBoxes = state.showOverlayBoxes,
                            isMatchingAnotherLine = state.isMatchingAnotherLine,
                            inkColorArgb = state.inkColorArgb,
                            highlightColorArgb = state.highlightColorArgb,
                            selectedBounds = state.activeTextSheet?.takeIf { !it.isAddNewMode }?.bounds,
                            embeddedTypefaces = embeddedTypefaces,
                            onNativeRunTap = viewModel::onNativeRunTapped,
                            onOcrLineTap = viewModel::onOcrLineTapped,
                            onAddTextTap = viewModel::onCanvasTapForAddText,
                            onInkStrokeComplete = { pts -> viewModel.addInkStroke(pts) },
                            onHighlightRectComplete = { rect -> viewModel.addHighlightRect(rect) },
                            onRedactRectComplete = { rect -> viewModel.addRedactRect(rect) },
                            modifier = Modifier.weight(1f),
                        )
                    } else if (!state.isLoading) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(20.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            EmptyStateCard(
                                icon = Icons.Rounded.EditNote,
                                title = "Unable to render page",
                                description = "Page ${state.currentPageIndex + 1} failed to render. Tap Retry to try again.",
                                actionLabel = "Retry",
                                onAction = viewModel::retryCurrentPage,
                            )
                        }
                    }
                }
            }
        }
    }

    // Active progress dialog
    if (state.isLoading || state.isOcrRunning || state.isExporting) {
        ProcessingProgressDialog(
            title = when {
                state.isOcrRunning -> "Running Offline OCR…"
                state.isExporting -> "Exporting PDF…"
                else -> "Processing…"
            },
            message = state.progressMessage,
            onCancel = when {
                state.isOcrRunning -> viewModel::cancelOcr
                state.isLoading -> viewModel::cancelLoading
                else -> null
            },
        )
    }

    // Missing OCR Pack Dialog with actionable guidance
    val missingPackMsg = state.missingOcrPackMessage
    if (missingPackMsg != null) {
        AlertDialog(
            onDismissRequest = viewModel::dismissMissingOcrPackDialog,
            icon = { Icon(Icons.Rounded.DocumentScanner, contentDescription = null) },
            title = { Text("OCR Language Pack Required") },
            text = { Text(missingPackMsg) },
            confirmButton = {
                if (onOpenSettings != null) {
                    Button(
                        onClick = {
                            viewModel.dismissMissingOcrPackDialog()
                            onOpenSettings()
                        },
                    ) {
                        Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Open Settings")
                    }
                } else {
                    Button(onClick = viewModel::dismissMissingOcrPackDialog) {
                        Text("OK")
                    }
                }
            },
            dismissButton = {
                if (onOpenSettings != null) {
                    TextButton(onClick = viewModel::dismissMissingOcrPackDialog) {
                        Text("Dismiss")
                    }
                }
            },
        )
    }

    // Unsaved edits exit confirmation with 3 clear choices
    if (state.showExitConfirmDialog) {
        Dialog(onDismissRequest = viewModel::dismissExitConfirmDialog) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Unsaved edits",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        text = "You have ${state.edits.size} unsaved edit${if (state.edits.size == 1) "" else "s"}. Save before returning home, discard changes, or cancel.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = {
                                viewModel.dismissExitConfirmDialog()
                                viewModel.exportPdf(onSaved = onBack)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Save & Exit")
                        }
                        OutlinedButton(
                            onClick = {
                                viewModel.discardAndExit(onExit = onBack)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Discard & Exit", color = MaterialTheme.colorScheme.error)
                        }
                        TextButton(
                            onClick = viewModel::dismissExitConfirmDialog,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Cancel")
                        }
                    }
                }
            }
        }
    }

    // Text Match & Edit Sheet
    val textSheet = state.activeTextSheet
    if (textSheet != null) {
        val groupedFonts = remember { viewModel.getFontCatalogGrouped() }
        val sheetEmbeddedTypeface = remember(textSheet.originalFontName, embeddedTypefaces) {
            val raw = textSheet.originalFontName
            if (raw.isNullOrBlank()) null else (embeddedTypefaces[raw] ?: embeddedTypefaces[raw.substringAfter('+')])
        }
        TextMatchEditSheet(
            state = textSheet,
            fontsByScript = groupedFonts,
            onUpdate = viewModel::updateActiveTextSheet,
            onMatchAnotherLine = viewModel::startMatchAnotherLine,
            onApply = viewModel::confirmTextSheet,
            onDismiss = viewModel::dismissTextSheet,
            embeddedTypeface = sheetEmbeddedTypeface,
        )
    }

    // Page Manager Sheet
    if (state.showPageManager) {
        PdfPageManagerSheet(
            pageCount = state.pageCount,
            currentPageIndex = state.currentPageIndex,
            thumbnails = thumbnails,
            failedThumbnails = state.failedThumbnails,
            hasUnsavedEdits = state.isDirty,
            onSelectPage = viewModel::goToPage,
            onMovePage = viewModel::movePage,
            onRotatePage = { idx -> viewModel.rotatePage(idx, 90) },
            onDuplicatePage = viewModel::duplicatePage,
            onDeletePage = viewModel::deletePage,
            onInsertImages = {
                insertImagesLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            },
            onInsertPdf = { insertPdfLauncher.launch(arrayOf("application/pdf")) },
            onDismiss = viewModel::closePageManager,
        )
    }

    // Signature Pad Dialog
    if (state.showSignaturePad) {
        SignaturePadDialog(
            onConfirm = viewModel::placeSignatureStamp,
            onDismiss = viewModel::closeSignaturePad,
        )
    }

    // Search & Replace Dialog
    if (state.showSearchReplace) {
        SearchReplaceDialog(
            searchQuery = state.searchQuery,
            replaceQuery = state.replaceQuery,
            caseSensitive = state.searchCaseSensitive,
            matchCount = state.searchMatchCount,
            onSearchQueryChange = viewModel::updateSearchQuery,
            onReplaceQueryChange = viewModel::updateReplaceQuery,
            onCaseSensitiveChange = viewModel::updateSearchCaseSensitive,
            onReplaceAll = viewModel::replaceAllMatches,
            onDismiss = viewModel::closeSearchReplace,
        )
    }

    // OCR Script Picker Dialog
    if (state.showOcrPicker) {
        OcrScriptPickerDialog(
            selected = state.selectedOcrOption,
            onSelect = viewModel::selectOcrOption,
            onRun = viewModel::runOcrOnCurrentPage,
            onDismiss = viewModel::closeOcrPicker,
        )
    }

    // Exported Success Dialog with Save, Share & Compress PDF handoff
    val exported = state.exportedInfo
    if (exported != null) {
        Dialog(onDismissRequest = viewModel::dismissExportDialog) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = PaperKitColors.EmeraldSuccess,
                        modifier = Modifier.size(44.dp),
                    )
                    Text("PDF Exported!", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = "${exported.fileName}\n${UnitConverter.formatBytes(exported.sizeBytes)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onShareUri(exported.shareUri, "application/pdf") },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Share")
                        }
                        Button(
                            onClick = viewModel::saveExportedToDownloads,
                            enabled = !exported.savedToDownloads,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(if (exported.savedToDownloads) "Saved" else "Save")
                        }
                    }
                    FilledTonalButton(
                        onClick = {
                            val uri = exported.shareUri
                            viewModel.dismissExportDialog()
                            onOpenInTool("pdfcompress", uri)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.Compress, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Compress PDF")
                    }
                    TextButton(onClick = viewModel::dismissExportDialog) {
                        Text("Done")
                    }
                }
            }
        }
    }
}
