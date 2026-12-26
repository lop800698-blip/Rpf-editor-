package com.example

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.ThemeMode
import com.example.ui.screens.ArchiveInfoScreen
import com.example.ui.screens.BrowserScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.LogsScreen
import com.example.ui.screens.ProgressModalDialog
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.ViewerModalHost
import com.example.ui.theme.RpfEditorTheme
import com.example.ui.viewmodel.AppTab
import com.example.ui.viewmodel.MainViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: MainViewModel = viewModel()
            val uiState by vm.uiState.collectAsStateWithLifecycle()
            val isDark = when (uiState.preferences.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
            }
            RpfEditorTheme(darkTheme = isDark) {
                RpfEditorApp(vm = vm, uiState = uiState)
            }
        }
    }
}

private data class NavItemSpec(
    val tab: AppTab,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val NAV_ITEMS = listOf(
    NavItemSpec(AppTab.DASHBOARD, R.string.nav_dashboard, Icons.Filled.Home, Icons.Outlined.Home, "nav_tab_dashboard"),
    NavItemSpec(AppTab.BROWSER, R.string.nav_browser, Icons.Filled.FolderOpen, Icons.Outlined.FolderOpen, "nav_tab_browser"),
    NavItemSpec(AppTab.INFO, R.string.nav_info, Icons.Filled.Info, Icons.Outlined.Info, "nav_tab_info"),
    NavItemSpec(AppTab.LOGS, R.string.nav_logs, Icons.Filled.Terminal, Icons.Outlined.Terminal, "nav_tab_logs"),
    NavItemSpec(AppTab.SETTINGS, R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings, "nav_tab_settings")
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RpfEditorApp(
    vm: MainViewModel,
    uiState: com.example.ui.viewmodel.MainUiState
) {
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.snackbarMessage) {
        val msg = uiState.snackbarMessage
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
            vm.dismissSnackbar()
        }
    }

    // SAF Launchers (zero broad storage permissions!)
    val openRpfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) vm.openArchiveUri(uri, persistPermission = true)
    }

    val createEmptyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        if (uri != null) vm.createEmptyArchiveAtUri(uri)
    }

    val extractSingleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        if (uri != null) vm.executeSingleExtractionToUri(uri)
    }

    val extractTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) vm.executeBatchExtractionToTree(uri)
    }

    val replaceFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) vm.executeReplaceFromUri(uri)
    }

    val importFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) vm.executeImportFromUri(uri)
    }

    val rebuildSaveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        if (uri != null) vm.rebuildAndSaveToUri(uri)
    }

    val exportLogsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        if (uri != null) vm.exportLogsToUri(uri)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 720.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = when (uiState.currentTab) {
                                AppTab.DASHBOARD -> stringResource(R.string.app_full_title)
                                AppTab.BROWSER -> uiState.activeArchive?.archiveName ?: stringResource(R.string.nav_browser)
                                AppTab.INFO -> stringResource(R.string.nav_info)
                                AppTab.LOGS -> stringResource(R.string.nav_logs)
                                AppTab.SETTINGS -> stringResource(R.string.nav_settings)
                            },
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface
                    )
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        NAV_ITEMS.forEach { item ->
                            val selected = uiState.currentTab == item.tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { vm.selectTab(item.tab) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = stringResource(item.labelRes)
                                    )
                                },
                                label = {
                                    Text(
                                        text = stringResource(item.labelRes),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.testTag(item.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail {
                        NAV_ITEMS.forEach { item ->
                            val selected = uiState.currentTab == item.tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { vm.selectTab(item.tab) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = stringResource(item.labelRes)
                                    )
                                },
                                label = { Text(stringResource(item.labelRes)) },
                                modifier = Modifier.testTag(item.testTag)
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    when (uiState.currentTab) {
                        AppTab.DASHBOARD -> DashboardScreen(
                            uiState = uiState,
                            onOpenArchiveClick = { openRpfLauncher.launch(arrayOf("*/*")) },
                            onCreateEmptyClick = { createEmptyLauncher.launch("new_archive.rpf") },
                            onOpenRecent = { rec -> vm.openArchiveUri(Uri.parse(rec.uriString), persistPermission = false) },
                            onRemoveRecent = vm::removeRecentArchive,
                            onResumeActive = { vm.selectTab(AppTab.BROWSER) },
                            onDismissError = vm::dismissErrorBanner
                        )

                        AppTab.BROWSER -> BrowserScreen(
                            uiState = uiState,
                            onOpenArchiveClick = { openRpfLauncher.launch(arrayOf("*/*")) },
                            onNavigateFolder = vm::navigateToFolder,
                            onNavigateUp = vm::navigateUpFolder,
                            onPopNestedArchive = { vm.popNestedArchive() },
                            onSearchChange = vm::updateSearchQuery,
                            onSortChange = vm::updateSort,
                            onToggleSelect = vm::toggleSelection,
                            onSelectAll = vm::selectAllDisplayed,
                            onClearSelection = vm::clearSelection,
                            onExtractSingle = { entry ->
                                vm.prepareSingleExtraction(entry)
                                extractSingleLauncher.launch(entry.name)
                            },
                            onExtractSelected = {
                                if (vm.prepareBatchExtractionForSelected()) {
                                    extractTreeLauncher.launch(null)
                                }
                            },
                            onExtractFolder = {
                                if (vm.prepareBatchExtractionForCurrentFolder()) {
                                    extractTreeLauncher.launch(null)
                                }
                            },
                            onExtractAll = {
                                if (vm.prepareBatchExtractionForAll()) {
                                    extractTreeLauncher.launch(null)
                                }
                            },
                            onPreviewText = vm::openTextPreview,
                            onOpenHex = { entry -> vm.openHexViewer(entry, 0L) },
                            onShowDetails = vm::openEntryDetails,
                            onOpenNestedRpf = vm::openNestedRpf,
                            onReplaceEntry = { targetPath ->
                                vm.prepareReplaceFile(targetPath)
                                replaceFileLauncher.launch(arrayOf("*/*"))
                            },
                            onImportFile = {
                                vm.prepareImportFile(compress = true)
                                importFileLauncher.launch(arrayOf("*/*"))
                            },
                            onNewFolder = vm::openNewFolderDialog,
                            onRenameEntry = vm::openRenameDialog,
                            onDeleteEntry = vm::openDeleteConfirm,
                            onRebuildSave = {
                                val baseName = uiState.activeArchive?.archiveName ?: "archive.rpf"
                                rebuildSaveLauncher.launch("rebuilt_$baseName")
                            },
                            onDiscardEdits = vm::discardPendingEdits
                        )

                        AppTab.INFO -> ArchiveInfoScreen(
                            uiState = uiState,
                            onRunValidation = vm::runDeepValidation
                        )

                        AppTab.LOGS -> LogsScreen(
                            uiState = uiState,
                            onFilterChange = vm::setLogFilter,
                            onClearLogs = vm::clearLogs,
                            onExportLogs = { exportLogsLauncher.launch("rpf_editor_log.txt") }
                        )

                        AppTab.SETTINGS -> SettingsScreen(
                            preferences = uiState.preferences,
                            onThemeModeChange = vm::setThemeMode,
                            onAutoBackupChange = vm::setAutoBackup,
                            onValidateBeforeSaveChange = vm::setValidateBeforeSave,
                            onPreserveCompressionChange = vm::setPreserveCompression
                        )
                    }
                }
            }
        }
    }

    // Viewer & editing modal dialogs
    ViewerModalHost(
        modalState = uiState.viewerModal,
        onDismiss = vm::dismissViewerModal,
        onHexPageChange = { entry, offset -> vm.openHexViewer(entry, offset) },
        onConfirmRename = vm::stageRename,
        onConfirmNewFolder = vm::stageCreateFolder,
        onConfirmDelete = vm::stageDelete
    )

    // Progress & cancellation modal
    uiState.progress?.let { prog ->
        ProgressModalDialog(
            progress = prog,
            onCancel = vm::cancelActiveOperation
        )
    }
}
