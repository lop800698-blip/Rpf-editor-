package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AppPreferencesRepository
import com.example.data.FormatUtils
import com.example.data.RecentArchiveRecord
import com.example.data.SafFileHelper
import com.example.data.ThemeMode
import com.example.data.UserPreferences
import com.example.rpf.editor.RpfEditAction
import com.example.rpf.editor.RpfEditorSession
import com.example.rpf.editor.StagedPayload
import com.example.rpf.editor.VirtualNode
import com.example.rpf.extraction.RpfExtractor
import com.example.rpf.logging.LogEntry
import com.example.rpf.logging.LogLevel
import com.example.rpf.logging.RpfLogger
import com.example.rpf.model.CompatibilityReport
import com.example.rpf.model.RpfArchive
import com.example.rpf.model.RpfEncryptionType
import com.example.rpf.model.RpfEntry
import com.example.rpf.model.RpfException
import com.example.rpf.model.RpfOperationProgress
import com.example.rpf.model.ValidationResult
import com.example.rpf.parser.Rpf7Parser
import com.example.rpf.reader.FileChannelDataSource
import com.example.rpf.reader.RpfDataSource
import com.example.rpf.reader.SubRangeDataSource
import com.example.rpf.rebuilder.Rpf7Rebuilder
import com.example.rpf.validation.CompatibilityDetector
import com.example.rpf.validation.RpfValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.coroutineContext

enum class AppTab {
    DASHBOARD,
    BROWSER,
    INFO,
    LOGS,
    SETTINGS
}

enum class SortField(val label: String) {
    NAME("Name"),
    SIZE("Size"),
    TYPE("Type")
}

sealed class ViewerModalState {
    data object None : ViewerModalState()
    data class TextPreview(
        val title: String,
        val path: String,
        val content: String,
        val truncated: Boolean
    ) : ViewerModalState()

    data class HexViewer(
        val title: String,
        val path: String,
        val entry: RpfEntry,
        val offset: Long,
        val totalSize: Long,
        val rows: List<FormatUtils.HexRow>
    ) : ViewerModalState()

    data class EntryDetails(val node: VirtualNode) : ViewerModalState()
    data class RenameDialog(val node: VirtualNode) : ViewerModalState()
    data class NewFolderDialog(val parentPath: String) : ViewerModalState()
    data class DeleteConfirmDialog(val node: VirtualNode) : ViewerModalState()
}

data class ActiveArchiveSession(
    val archive: RpfArchive,
    val dataSource: RpfDataSource,
    val tempBackingFile: File?,
    val editor: RpfEditorSession,
    val validation: ValidationResult?,
    val compatibility: CompatibilityReport,
    val currentPath: String = ""
)

data class MainUiState(
    val currentTab: AppTab = AppTab.DASHBOARD,
    val preferences: UserPreferences = UserPreferences(),
    val activeArchive: RpfArchive? = null,
    val archiveStackDepth: Int = 0,
    val currentPath: String = "",
    val displayedNodes: List<VirtualNode> = emptyList(),
    val searchQuery: String = "",
    val sortField: SortField = SortField.NAME,
    val sortAscending: Boolean = true,
    val selectedPaths: Set<String> = emptySet(),
    val pendingEditCount: Int = 0,
    val validationResult: ValidationResult? = null,
    val compatibilityReport: CompatibilityReport? = null,
    val progress: RpfOperationProgress? = null,
    val viewerModal: ViewerModalState = ViewerModalState.None,
    val snackbarMessage: String? = null,
    val lastErrorBanner: String? = null,
    val logFilter: LogLevel? = null,
    val logs: List<LogEntry> = emptyList()
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val prefsRepo = AppPreferencesRepository(appContext)

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val sessionStack = ArrayDeque<ActiveArchiveSession>()
    private var activeJob: Job? = null

    private val currentSession: ActiveArchiveSession?
        get() = sessionStack.lastOrNull()

    // Pending SAF action targets saved while system document picker is open
    private var pendingExtractEntries: List<RpfEntry> = emptyList()
    private var pendingExtractSingleEntry: RpfEntry? = null
    private var pendingReplaceTargetPath: String? = null
    private var pendingImportParentPath: String = ""
    private var pendingImportCompress: Boolean = true

    init {
        RpfLogger.info("App", "GTA V Universal RPF Editor initialized (RPF7 Engine)")
        viewModelScope.launch {
            prefsRepo.preferencesFlow.collect { prefs ->
                _uiState.update { it.copy(preferences = prefs) }
            }
        }
        viewModelScope.launch {
            RpfLogger.entries.collect { entries ->
                _uiState.update { it.copy(logs = entries) }
            }
        }
    }

    fun selectTab(tab: AppTab) {
        _uiState.update { it.copy(currentTab = tab) }
    }

    fun dismissSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun dismissErrorBanner() {
        _uiState.update { it.copy(lastErrorBanner = null) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { prefsRepo.setThemeMode(mode) }
    }

    fun setAutoBackup(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setAutoBackup(enabled) }
    }

    fun setValidateBeforeSave(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setValidateBeforeSave(enabled) }
    }

    fun setPreserveCompression(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.setPreserveCompression(enabled) }
    }

    fun setLogFilter(level: LogLevel?) {
        _uiState.update { it.copy(logFilter = level) }
    }

    fun clearLogs() {
        RpfLogger.clear()
        postSnackbar("Diagnostic logs cleared.")
    }

    fun exportLogsToUri(destUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val text = RpfLogger.exportText()
                appContext.contentResolver.openOutputStream(destUri, "wt")?.use { os ->
                    os.write(text.toByteArray(Charsets.UTF_8))
                } ?: throw IllegalStateException("Cannot open log destination URI.")
            }.onSuccess {
                postSnackbar("Logs exported successfully.")
            }.onFailure { err ->
                RpfLogger.error("Logs", "Failed exporting logs", err)
                postSnackbar("Export failed: ${err.message}")
            }
        }
    }

    fun removeRecentArchive(uriString: String) {
        viewModelScope.launch { prefsRepo.removeRecentArchive(uriString) }
    }

    fun cancelActiveOperation() {
        activeJob?.cancel()
        activeJob = null
        RpfLogger.warn("Operation", "Operation cancelled by user.")
        _uiState.update { it.copy(progress = null, snackbarMessage = "Operation cancelled.") }
    }

    /**
     * Opens an RPF7 archive via SAF URI (or file URI) without loading the entire file into RAM.
     */
    fun openArchiveUri(uri: Uri, persistPermission: Boolean = true) {
        if (persistPermission && uri.scheme == "content") {
            SafFileHelper.takePersistableReadPermission(appContext, uri)
        }
        val displayName = SafFileHelper.queryDisplayName(appContext, uri)
        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    lastErrorBanner = null,
                    progress = RpfOperationProgress(
                        title = "Opening Archive",
                        currentItem = displayName,
                        completedItems = 0,
                        totalItems = 1,
                        completedBytes = 0L,
                        totalBytes = 0L,
                        isIndeterminate = true
                    )
                )
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val (source, tempFile) = SafFileHelper.openDataSource(appContext, uri)
                    try {
                        val archive = Rpf7Parser.parseArchive(
                            source = source,
                            archiveName = displayName,
                            sourceUriString = uri.toString()
                        )
                        val validation = RpfValidator.validate(archive, source, deepCheckCompression = false)
                        val compat = CompatibilityDetector.analyze(archive, validation)
                        ActiveArchiveSession(
                            archive = archive,
                            dataSource = source,
                            tempBackingFile = tempFile,
                            editor = RpfEditorSession(archive),
                            validation = validation,
                            compatibility = compat,
                            currentPath = ""
                        )
                    } catch (t: Throwable) {
                        runCatching { source.close() }
                        tempFile?.delete()
                        throw t
                    }
                }
            }
            _uiState.update { it.copy(progress = null) }
            result.onSuccess { session ->
                closeAllSessions()
                sessionStack.addLast(session)
                prefsRepo.recordRecentArchive(
                    RecentArchiveRecord(
                        uriString = uri.toString(),
                        displayName = session.archive.archiveName,
                        sizeBytes = session.archive.fileSizeBytes,
                        entryCount = session.archive.entries.size,
                        encryptionLabel = session.archive.header.encryptionType.displayName,
                        lastOpenedMs = System.currentTimeMillis()
                    )
                )
                refreshBrowserState(switchToBrowser = true)
                postSnackbar("Opened ${session.archive.archiveName} (${session.archive.entries.size} entries).")
            }.onFailure { err ->
                if (err is CancellationException) return@onFailure
                val msg = err.message ?: "Failed to open archive."
                RpfLogger.error("OpenArchive", "Failed opening $displayName", err)
                _uiState.update { it.copy(lastErrorBanner = msg, snackbarMessage = msg) }
            }
        }
    }

    /**
     * Creates a valid minimal empty RPF7 archive via SAF CreateDocument URI and opens it immediately.
     */
    fun createEmptyArchiveAtUri(destUri: Uri, encryptionType: RpfEncryptionType = RpfEncryptionType.OPEN) {
        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            val name = SafFileHelper.queryDisplayName(appContext, destUri).ifBlank { "empty.rpf" }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val temp = File(appContext.cacheDir, "rpf_workspace/new_${System.currentTimeMillis()}.rpf")
                    temp.parentFile?.mkdirs()
                    Rpf7Rebuilder.createEmptyArchive(temp, encryptionType)
                    SafFileHelper.copyFileToUri(appContext, temp, destUri)
                    temp.delete()
                }
            }
            result.onSuccess {
                postSnackbar("Created empty RPF7 archive: $name")
                openArchiveUri(destUri, persistPermission = true)
            }.onFailure { err ->
                RpfLogger.error("CreateEmpty", "Failed creating empty RPF7", err)
                _uiState.update { it.copy(lastErrorBanner = err.message, snackbarMessage = err.message) }
            }
        }
    }

    /**
     * Opens a nested `.rpf` file directly inside the active archive stack.
     */
    fun openNestedRpf(entry: RpfEntry.BinaryFileEntry) {
        val parentSession = currentSession ?: return
        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    progress = RpfOperationProgress(
                        title = "Opening Nested RPF",
                        currentItem = entry.name,
                        completedItems = 0,
                        totalItems = 1,
                        completedBytes = 0L,
                        totalBytes = 0L,
                        isIndeterminate = true
                    )
                )
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val nestedSource: RpfDataSource
                    val nestedTempFile: File?
                    if (!entry.isCompressed && !entry.isEntryEncrypted) {
                        nestedSource = SubRangeDataSource(
                            parent = parentSession.dataSource,
                            baseOffset = entry.dataByteOffset,
                            size = entry.effectiveOnDiskSize,
                            ownsParent = false
                        )
                        nestedTempFile = null
                    } else {
                        val cacheDir = File(appContext.cacheDir, "rpf_nested").apply { mkdirs() }
                        val temp = File(cacheDir, "nested_${System.currentTimeMillis()}_${entry.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")}")
                        FileOutputStream(temp).use { os ->
                            RpfExtractor.extractEntryToStream(parentSession.dataSource, entry, os)
                        }
                        nestedSource = FileChannelDataSource(temp)
                        nestedTempFile = temp
                    }
                    try {
                        val nestedArchive = Rpf7Parser.parseArchive(
                            source = nestedSource,
                            archiveName = entry.name,
                            sourceUriString = "${parentSession.archive.sourceUriString}#${entry.fullPath}",
                            isNested = true,
                            parentArchiveName = parentSession.archive.archiveName
                        )
                        val validation = RpfValidator.validate(nestedArchive, nestedSource, deepCheckCompression = false)
                        val compat = CompatibilityDetector.analyze(nestedArchive, validation)
                        ActiveArchiveSession(
                            archive = nestedArchive,
                            dataSource = nestedSource,
                            tempBackingFile = nestedTempFile,
                            editor = RpfEditorSession(nestedArchive),
                            validation = validation,
                            compatibility = compat,
                            currentPath = ""
                        )
                    } catch (t: Throwable) {
                        runCatching { nestedSource.close() }
                        nestedTempFile?.delete()
                        throw t
                    }
                }
            }
            _uiState.update { it.copy(progress = null) }
            result.onSuccess { nested ->
                sessionStack.addLast(nested)
                refreshBrowserState(switchToBrowser = true)
                postSnackbar("Entered nested archive: ${nested.archive.archiveName}")
            }.onFailure { err ->
                RpfLogger.error("NestedRpf", "Failed opening nested RPF ${entry.name}", err)
                _uiState.update { it.copy(lastErrorBanner = err.message, snackbarMessage = err.message) }
            }
        }
    }

    fun popNestedArchive(): Boolean {
        if (sessionStack.size <= 1) return false
        val popped = sessionStack.removeLast()
        runCatching { popped.dataSource.close() }
        popped.tempBackingFile?.delete()
        refreshBrowserState(switchToBrowser = false)
        postSnackbar("Returned to ${currentSession?.archive?.archiveName ?: "parent"}")
        return true
    }

    fun navigateToFolder(path: String) {
        val session = currentSession ?: return
        val idx = sessionStack.lastIndex
        sessionStack.removeLast()
        sessionStack.addLast(session.copy(currentPath = path))
        _uiState.update { it.copy(selectedPaths = emptySet()) }
        refreshBrowserState(switchToBrowser = false)
    }

    fun navigateUpFolder(): Boolean {
        val session = currentSession ?: return false
        if (session.currentPath.isEmpty()) {
            return popNestedArchive()
        }
        val parent = session.currentPath.substringBeforeLast('/', "")
        navigateToFolder(parent)
        return true
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        refreshBrowserState(switchToBrowser = false)
    }

    fun updateSort(field: SortField) {
        _uiState.update { state ->
            val ascending = if (state.sortField == field) !state.sortAscending else true
            state.copy(sortField = field, sortAscending = ascending)
        }
        refreshBrowserState(switchToBrowser = false)
    }

    fun toggleSelection(fullPath: String) {
        _uiState.update { state ->
            val next = if (fullPath in state.selectedPaths) {
                state.selectedPaths - fullPath
            } else {
                state.selectedPaths + fullPath
            }
            state.copy(selectedPaths = next)
        }
    }

    fun selectAllDisplayed() {
        _uiState.update { state ->
            state.copy(selectedPaths = state.displayedNodes.map { it.fullPath }.toSet())
        }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selectedPaths = emptySet()) }
    }

    // ---- Viewers & Info Modals ----

    fun dismissViewerModal() {
        _uiState.update { it.copy(viewerModal = ViewerModalState.None) }
    }

    fun openEntryDetails(node: VirtualNode) {
        _uiState.update { it.copy(viewerModal = ViewerModalState.EntryDetails(node)) }
    }

    fun openRenameDialog(node: VirtualNode) {
        _uiState.update { it.copy(viewerModal = ViewerModalState.RenameDialog(node)) }
    }

    fun openNewFolderDialog() {
        val session = currentSession ?: return
        _uiState.update { it.copy(viewerModal = ViewerModalState.NewFolderDialog(session.currentPath)) }
    }

    fun openDeleteConfirm(node: VirtualNode) {
        _uiState.update { it.copy(viewerModal = ViewerModalState.DeleteConfirmDialog(node)) }
    }

    fun openTextPreview(entry: RpfEntry) {
        val session = currentSession ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                RpfExtractor.previewText(session.dataSource, entry)
            }.onSuccess { (content, truncated) ->
                _uiState.update {
                    it.copy(
                        viewerModal = ViewerModalState.TextPreview(
                            title = entry.name,
                            path = entry.fullPath,
                            content = content,
                            truncated = truncated
                        )
                    )
                }
            }.onFailure { err ->
                RpfLogger.error("TextPreview", "Failed previewing ${entry.name}", err)
                postSnackbar("Text preview failed: ${err.message}")
            }
        }
    }

    fun openHexViewer(entry: RpfEntry, offset: Long = 0L) {
        val session = currentSession ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val alignedOffset = offset.coerceAtLeast(0L)
                val (slice, total) = RpfExtractor.readHexSlice(
                    source = session.dataSource,
                    entry = entry,
                    relativeOffset = alignedOffset,
                    length = 4096
                )
                val rows = FormatUtils.buildHexDumpLines(slice, alignedOffset, bytesPerLine = 8)
                Triple(alignedOffset, total, rows)
            }.onSuccess { (off, total, rows) ->
                _uiState.update {
                    it.copy(
                        viewerModal = ViewerModalState.HexViewer(
                            title = entry.name,
                            path = entry.fullPath,
                            entry = entry,
                            offset = off,
                            totalSize = total,
                            rows = rows
                        )
                    )
                }
            }.onFailure { err ->
                RpfLogger.error("HexViewer", "Failed reading hex slice for ${entry.name}", err)
                postSnackbar("Hex read failed: ${err.message}")
            }
        }
    }

    // ---- Validation ----

    fun runDeepValidation() {
        val session = currentSession ?: return
        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    progress = RpfOperationProgress(
                        title = "Validating Archive Integrity",
                        currentItem = "Checking offsets, headers & DEFLATE streams…",
                        completedItems = 0,
                        totalItems = session.archive.entries.size,
                        completedBytes = 0L,
                        totalBytes = 0L,
                        isIndeterminate = true
                    )
                )
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val v = RpfValidator.validate(
                        archive = session.archive,
                        source = session.dataSource,
                        deepCheckCompression = true,
                        checkCancelled = {
                            if (activeJob?.isCancelled == true) throw CancellationException()
                        }
                    )
                    val c = CompatibilityDetector.analyze(session.archive, v)
                    v to c
                }
            }
            _uiState.update { it.copy(progress = null) }
            result.onSuccess { (validation, compat) ->
                val updated = session.copy(validation = validation, compatibility = compat)
                sessionStack.removeLast()
                sessionStack.addLast(updated)
                refreshBrowserState(switchToBrowser = false)
                postSnackbar(
                    if (validation.isValid) "Validation passed (${validation.warningCount} warning(s))."
                    else "Validation found ${validation.errorCount} error(s)."
                )
            }.onFailure { err ->
                if (err is CancellationException) return@onFailure
                RpfLogger.error("Validation", "Validation failed", err)
                postSnackbar("Validation error: ${err.message}")
            }
        }
    }

    // ---- Extraction ----

    fun prepareSingleExtraction(entry: RpfEntry) {
        pendingExtractSingleEntry = entry
    }

    fun executeSingleExtractionToUri(destUri: Uri) {
        val session = currentSession ?: return
        val entry = pendingExtractSingleEntry ?: return
        pendingExtractSingleEntry = null

        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    progress = RpfOperationProgress(
                        title = "Extracting File",
                        currentItem = entry.name,
                        completedItems = 0,
                        totalItems = 1,
                        completedBytes = 0L,
                        totalBytes = 0L,
                        isIndeterminate = true
                    )
                )
            }
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val os = appContext.contentResolver.openOutputStream(destUri, "wt")
                        ?: throw IllegalStateException("Cannot open destination URI.")
                    os.use { out ->
                        RpfExtractor.extractEntryToStream(
                            source = session.dataSource,
                            entry = entry,
                            output = out,
                            checkCancelled = {
                                if (activeJob?.isCancelled == true) throw CancellationException()
                            }
                        )
                    }
                }
            }
            _uiState.update { it.copy(progress = null) }
            res.onSuccess { written ->
                RpfLogger.info("Extract", "Extracted ${entry.fullPath} (${FormatUtils.formatBytes(written)})")
                postSnackbar("Extracted ${entry.name} (${FormatUtils.formatBytes(written)}).")
            }.onFailure { err ->
                if (err is CancellationException) return@onFailure
                RpfLogger.error("Extract", "Failed extracting ${entry.fullPath}", err)
                _uiState.update { it.copy(lastErrorBanner = err.message, snackbarMessage = "Extract failed: ${err.message}") }
            }
        }
    }

    fun prepareBatchExtractionForSelected(): Boolean {
        val session = currentSession ?: return false
        val paths = _uiState.value.selectedPaths
        val collected = mutableListOf<RpfEntry>()
        for (p in paths) {
            val e = session.archive.entryByPath[p] ?: continue
            collectEntriesRecursive(session.archive, e, collected)
        }
        if (collected.isEmpty()) {
            postSnackbar("Select existing archive entries to extract.")
            return false
        }
        pendingExtractEntries = collected.distinctBy { it.fullPath }
        return true
    }

    fun prepareBatchExtractionForCurrentFolder(): Boolean {
        val session = currentSession ?: return false
        val children = session.archive.childrenByPath[session.currentPath].orEmpty()
        val collected = mutableListOf<RpfEntry>()
        for (c in children) collectEntriesRecursive(session.archive, c, collected)
        if (collected.isEmpty()) {
            postSnackbar("Current folder contains no original files to extract.")
            return false
        }
        pendingExtractEntries = collected
        return true
    }

    fun prepareBatchExtractionForAll(): Boolean {
        val session = currentSession ?: return false
        val allFiles = session.archive.entries.filter { it !is RpfEntry.DirectoryEntry }
        if (allFiles.isEmpty()) {
            postSnackbar("Archive has no files to extract.")
            return false
        }
        pendingExtractEntries = allFiles
        return true
    }

    fun executeBatchExtractionToTree(treeUri: Uri) {
        val session = currentSession ?: return
        val targets = pendingExtractEntries
        pendingExtractEntries = emptyList()
        if (targets.isEmpty()) return

        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    RpfExtractor.extractBatch(
                        source = session.dataSource,
                        entries = targets,
                        createOutputStream = { relPath ->
                            SafFileHelper.openTreeChildOutputStream(appContext, treeUri, relPath)
                        },
                        checkCancelled = {
                            if (activeJob?.isCancelled == true) throw CancellationException()
                        },
                        onProgress = { prog ->
                            _uiState.update { it.copy(progress = prog) }
                        }
                    )
                }
            }
            _uiState.update { it.copy(progress = null, selectedPaths = emptySet()) }
            res.onSuccess { count ->
                postSnackbar("Extracted $count file(s) to selected folder.")
            }.onFailure { err ->
                if (err is CancellationException) return@onFailure
                RpfLogger.error("BatchExtract", "Batch extraction failed", err)
                _uiState.update { it.copy(lastErrorBanner = err.message, snackbarMessage = "Batch extract failed: ${err.message}") }
            }
        }
    }

    // ---- Non-Destructive Editing & Rebuilding ----

    fun stageCreateFolder(folderName: String) {
        val session = currentSession ?: return
        runCatching {
            session.editor.addAction(
                RpfEditAction.CreateFolder(parentPath = session.currentPath, folderName = folderName)
            )
        }.onSuccess {
            RpfLogger.info("Editor", "Staged new folder: $folderName")
            dismissViewerModal()
            refreshBrowserState(switchToBrowser = false)
            postSnackbar("Staged folder '$folderName'. Rebuild to save.")
        }.onFailure { err ->
            postSnackbar(err.message ?: "Could not create folder.")
        }
    }

    fun stageRename(node: VirtualNode, newName: String) {
        val session = currentSession ?: return
        runCatching {
            session.editor.addAction(RpfEditAction.RenameEntry(node.fullPath, newName))
        }.onSuccess {
            RpfLogger.info("Editor", "Staged rename: ${node.name} -> $newName")
            dismissViewerModal()
            refreshBrowserState(switchToBrowser = false)
            postSnackbar("Staged rename to '$newName'.")
        }.onFailure { err ->
            postSnackbar(err.message ?: "Rename failed.")
        }
    }

    fun stageDelete(node: VirtualNode) {
        val session = currentSession ?: return
        runCatching {
            session.editor.addAction(RpfEditAction.DeleteEntry(node.fullPath))
        }.onSuccess {
            RpfLogger.info("Editor", "Staged delete: ${node.fullPath}")
            dismissViewerModal()
            _uiState.update { it.copy(selectedPaths = it.selectedPaths - node.fullPath) }
            refreshBrowserState(switchToBrowser = false)
            postSnackbar("Staged delete for '${node.name}'.")
        }.onFailure { err ->
            postSnackbar(err.message ?: "Delete failed.")
        }
    }

    fun prepareReplaceFile(targetPath: String) {
        pendingReplaceTargetPath = targetPath
    }

    fun executeReplaceFromUri(uri: Uri) {
        val session = currentSession ?: return
        val targetPath = pendingReplaceTargetPath ?: return
        pendingReplaceTargetPath = null
        val displayName = SafFileHelper.queryDisplayName(appContext, uri)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val stagedFile = SafFileHelper.stageImportUriToTempFile(appContext, uri, displayName)
                val preserve = _uiState.value.preferences.preserveCompression
                val orig = session.archive.entryByPath[targetPath]
                val compress = if (preserve && orig is RpfEntry.BinaryFileEntry) orig.isCompressed else true
                session.editor.addAction(
                    RpfEditAction.ReplaceFile(
                        targetPath = targetPath,
                        payload = StagedPayload.FromFile(stagedFile, compress = compress)
                    )
                )
            }.onSuccess {
                RpfLogger.info("Editor", "Staged replacement for $targetPath from $displayName")
                refreshBrowserState(switchToBrowser = false)
                postSnackbar("Staged replacement from '$displayName'.")
            }.onFailure { err ->
                RpfLogger.error("Editor", "Failed staging replacement", err)
                postSnackbar("Replace failed: ${err.message}")
            }
        }
    }

    fun prepareImportFile(compress: Boolean = true) {
        val session = currentSession ?: return
        pendingImportParentPath = session.currentPath
        pendingImportCompress = compress
    }

    fun executeImportFromUri(uri: Uri) {
        val session = currentSession ?: return
        val displayName = SafFileHelper.queryDisplayName(appContext, uri)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val stagedFile = SafFileHelper.stageImportUriToTempFile(appContext, uri, displayName)
                session.editor.addAction(
                    RpfEditAction.AddFile(
                        parentPath = pendingImportParentPath,
                        fileName = displayName,
                        payload = StagedPayload.FromFile(stagedFile, compress = pendingImportCompress)
                    )
                )
            }.onSuccess {
                RpfLogger.info("Editor", "Staged import: $displayName into '${pendingImportParentPath.ifEmpty { "/" }}'")
                refreshBrowserState(switchToBrowser = false)
                postSnackbar("Staged '$displayName'. Rebuild to save.")
            }.onFailure { err ->
                RpfLogger.error("Editor", "Failed staging import", err)
                postSnackbar("Import failed: ${err.message}")
            }
        }
    }

    fun discardPendingEdits() {
        val session = currentSession ?: return
        session.editor.clear()
        refreshBrowserState(switchToBrowser = false)
        postSnackbar("Discarded pending changes.")
    }

    /**
     * Safely rebuilds the edited RPF7 archive to a NEW user-chosen SAF URI (never overwrites original).
     * Creates a `.bak` backup first if enabled, validates the rebuilt archive before finalizing.
     */
    fun rebuildAndSaveToUri(destUri: Uri) {
        val session = currentSession ?: return
        val prefs = _uiState.value.preferences
        val destName = SafFileHelper.queryDisplayName(appContext, destUri).ifBlank { "rebuilt_${session.archive.archiveName}" }

        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    progress = RpfOperationProgress(
                        title = "Preparing Safe Rebuild",
                        currentItem = session.archive.archiveName,
                        completedItems = 0,
                        totalItems = 1,
                        completedBytes = 0L,
                        totalBytes = 0L,
                        isIndeterminate = true
                    )
                )
            }
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    // 1. Optional backup of original archive in app-private storage
                    if (prefs.autoBackupBeforeSave) {
                        _uiState.update {
                            it.copy(
                                progress = RpfOperationProgress(
                                    title = "Creating Safety Backup",
                                    currentItem = "${session.archive.archiveName}.bak",
                                    completedItems = 0,
                                    totalItems = 1,
                                    completedBytes = 0L,
                                    totalBytes = 0L,
                                    isIndeterminate = true
                                )
                            )
                        }
                        SafFileHelper.createSafetyBackup(appContext, session.dataSource, session.archive.archiveName)
                    }

                    // 2. Rebuild into local temp file first
                    val outDir = File(appContext.cacheDir, "rpf_rebuild").apply { mkdirs() }
                    val localRebuilt = File(outDir, "rebuilt_${System.currentTimeMillis()}.rpf")
                    val writtenBytes = Rpf7Rebuilder.rebuild(
                        originalSource = session.dataSource,
                        session = session.editor,
                        outputFile = localRebuilt,
                        preserveCompression = prefs.preserveCompression,
                        validateAfterRebuild = prefs.validateBeforeSave,
                        checkCancelled = {
                            if (activeJob?.isCancelled == true) throw CancellationException()
                        },
                        onProgress = { prog ->
                            _uiState.update { it.copy(progress = prog) }
                        }
                    )

                    // 3. Stream verified file out to user-chosen SAF destination
                    SafFileHelper.copyFileToUri(appContext, localRebuilt, destUri)
                    localRebuilt.delete()
                    writtenBytes
                }
            }
            _uiState.update { it.copy(progress = null) }
            res.onSuccess { written ->
                session.editor.clear()
                refreshBrowserState(switchToBrowser = false)
                postSnackbar("Rebuilt & saved $destName (${FormatUtils.formatBytes(written)}). Original untouched.")
            }.onFailure { err ->
                if (err is CancellationException) return@onFailure
                RpfLogger.error("Rebuild", "Rebuild failed for $destName", err)
                _uiState.update { it.copy(lastErrorBanner = err.message, snackbarMessage = "Rebuild failed: ${err.message}") }
            }
        }
    }

    private fun refreshBrowserState(switchToBrowser: Boolean) {
        val session = currentSession
        if (session == null) {
            _uiState.update {
                it.copy(
                    activeArchive = null,
                    archiveStackDepth = 0,
                    currentPath = "",
                    displayedNodes = emptyList(),
                    pendingEditCount = 0,
                    validationResult = null,
                    compatibilityReport = null
                )
            }
            return
        }

        val query = _uiState.value.searchQuery.trim()
        val sortField = _uiState.value.sortField
        val ascending = _uiState.value.sortAscending

        val rawNodes: List<VirtualNode> = if (query.isEmpty()) {
            session.editor.listEffectiveChildren(session.currentPath)
        } else {
            val all = mutableListOf<VirtualNode>()
            flattenVirtual(session.editor.buildVirtualTree(), all)
            all.filter { it.name.contains(query, ignoreCase = true) || it.fullPath.contains(query, ignoreCase = true) }
        }

        val comparator = Comparator<VirtualNode> { a, b ->
            // Folders always stay grouped at top for clear file-manager usability
            val aIsDir = a is VirtualNode.Folder
            val bIsDir = b is VirtualNode.Folder
            if (aIsDir != bIsDir) return@Comparator if (aIsDir) -1 else 1
            val cmp = when (sortField) {
                SortField.NAME -> a.name.lowercase().compareTo(b.name.lowercase())
                SortField.SIZE -> nodeSize(a).compareTo(nodeSize(b))
                SortField.TYPE -> nodeTypeOrder(a).compareTo(nodeTypeOrder(b))
            }
            if (ascending) cmp else -cmp
        }

        val sorted = rawNodes.sortedWith(comparator)
        _uiState.update {
            it.copy(
                currentTab = if (switchToBrowser) AppTab.BROWSER else it.currentTab,
                activeArchive = session.archive,
                archiveStackDepth = sessionStack.size,
                currentPath = session.currentPath,
                displayedNodes = sorted,
                pendingEditCount = session.editor.pendingCount,
                validationResult = session.validation,
                compatibilityReport = session.compatibility
            )
        }
    }

    private fun flattenVirtual(folder: VirtualNode.Folder, out: MutableList<VirtualNode>) {
        for (child in folder.children) {
            out.add(child)
            if (child is VirtualNode.Folder) {
                flattenVirtual(child, out)
            }
        }
    }

    private fun collectEntriesRecursive(archive: RpfArchive, entry: RpfEntry, out: MutableList<RpfEntry>) {
        when (entry) {
            is RpfEntry.DirectoryEntry -> {
                for (c in archive.childrenByPath[entry.fullPath].orEmpty()) {
                    collectEntriesRecursive(archive, c, out)
                }
            }
            else -> out.add(entry)
        }
    }

    private fun nodeSize(node: VirtualNode): Long = when (node) {
        is VirtualNode.Folder -> node.children.size.toLong()
        is VirtualNode.ExistingBinary -> node.replacement?.sizeBytes() ?: node.originalEntry.uncompressedSize
        is VirtualNode.ExistingResource -> node.replacement?.sizeBytes() ?: node.originalEntry.storedSize
        is VirtualNode.NewFile -> node.payload.sizeBytes()
    }

    private fun nodeTypeOrder(node: VirtualNode): String = when (node) {
        is VirtualNode.Folder -> "0_dir"
        is VirtualNode.NewFile -> "1_new_" + node.name.substringAfterLast('.', "")
        is VirtualNode.ExistingBinary -> if (node.originalEntry.isNestedRpf) "2_rpf" else "3_bin_" + node.name.substringAfterLast('.', "")
        is VirtualNode.ExistingResource -> "4_rsc_" + node.name.substringAfterLast('.', "")
    }

    private fun postSnackbar(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    private fun closeAllSessions() {
        while (sessionStack.isNotEmpty()) {
            val s = sessionStack.removeLast()
            runCatching { s.dataSource.close() }
            s.tempBackingFile?.delete()
        }
    }

    override fun onCleared() {
        super.onCleared()
        activeJob?.cancel()
        closeAllSessions()
    }
}
