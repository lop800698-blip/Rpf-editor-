package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.FormatUtils
import com.example.rpf.editor.VirtualNode
import com.example.rpf.model.RpfEntry
import com.example.ui.viewmodel.MainUiState
import com.example.ui.viewmodel.SortField

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BrowserScreen(
    uiState: MainUiState,
    onOpenArchiveClick: () -> Unit,
    onNavigateFolder: (String) -> Unit,
    onNavigateUp: () -> Boolean,
    onPopNestedArchive: () -> Unit,
    onSearchChange: (String) -> Unit,
    onSortChange: (SortField) -> Unit,
    onToggleSelect: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onExtractSingle: (RpfEntry) -> Unit,
    onExtractSelected: () -> Unit,
    onExtractFolder: () -> Unit,
    onExtractAll: () -> Unit,
    onPreviewText: (RpfEntry) -> Unit,
    onOpenHex: (RpfEntry) -> Unit,
    onShowDetails: (VirtualNode) -> Unit,
    onOpenNestedRpf: (RpfEntry.BinaryFileEntry) -> Unit,
    onReplaceEntry: (String) -> Unit,
    onImportFile: () -> Unit,
    onNewFolder: () -> Unit,
    onRenameEntry: (VirtualNode) -> Unit,
    onDeleteEntry: (VirtualNode) -> Unit,
    onRebuildSave: () -> Unit,
    onDiscardEdits: () -> Unit
) {
    val archive = uiState.activeArchive
    val isEditable = archive?.header?.encryptionType?.isEditable == true
    var showFabMenu by remember { mutableStateOf(false) }
    var showBatchMenu by remember { mutableStateOf(false) }

    BackHandler(enabled = uiState.currentPath.isNotEmpty() || uiState.archiveStackDepth > 1 || uiState.selectedPaths.isNotEmpty()) {
        if (uiState.selectedPaths.isNotEmpty()) {
            onClearSelection()
        } else {
            onNavigateUp()
        }
    }

    if (archive == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.FolderOpen,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(56.dp)
                )
                Text(
                    text = stringResource(R.string.browser_no_archive_title),
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = stringResource(R.string.browser_no_archive_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = onOpenArchiveClick,
                    modifier = Modifier.testTag("browser_empty_open_button")
                ) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.action_open_archive))
                }
            }
        }
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Nested archive banner
            AnimatedVisibility(visible = uiState.archiveStackDepth > 1) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onPopNestedArchive) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.action_back_parent_archive),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                        Text(
                            text = "Nested: ${archive.archiveName}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Read-only encryption banner
            if (!isEditable) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.browser_read_only_banner, archive.header.encryptionType.displayName),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            // Pending changes rebuild bar
            AnimatedVisibility(visible = uiState.pendingEditCount > 0) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.browser_pending_changes, uiState.pendingEditCount),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(onClick = onDiscardEdits) {
                            Text("Discard", maxLines = 1)
                        }
                        Button(
                            onClick = onRebuildSave,
                            modifier = Modifier.testTag("rebuild_save_button")
                        ) {
                            Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Rebuild", maxLines = 1)
                        }
                    }
                }
            }

            // Search bar & batch actions row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = uiState.searchQuery,
                    onValueChange = onSearchChange,
                    placeholder = { Text(stringResource(R.string.browser_search_hint), maxLines = 1) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (uiState.searchQuery.isNotEmpty()) {
                            IconButton(onClick = { onSearchChange("") }) {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.cd_clear_search))
                            }
                        }
                    },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("search_input")
                )
                Box {
                    IconButton(
                        onClick = { showBatchMenu = true },
                        modifier = Modifier.testTag("browser_batch_menu_button")
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = stringResource(R.string.action_extract))
                    }
                    DropdownMenu(
                        expanded = showBatchMenu,
                        onDismissRequest = { showBatchMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_extract_folder)) },
                            onClick = { showBatchMenu = false; onExtractFolder() }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_extract_all)) },
                            onClick = { showBatchMenu = false; onExtractAll() }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_select_all)) },
                            onClick = { showBatchMenu = false; onSelectAll() }
                        )
                    }
                }
            }

            // Breadcrumb bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FilterChip(
                    selected = uiState.currentPath.isEmpty(),
                    onClick = { onNavigateFolder("") },
                    label = { Text(archive.archiveName, maxLines = 1) }
                )
                val segments = uiState.currentPath.split('/').filter { it.isNotEmpty() }
                var built = ""
                for ((idx, seg) in segments.withIndex()) {
                    built = if (built.isEmpty()) seg else "$built/$seg"
                    val target = built
                    Text("/", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FilterChip(
                        selected = idx == segments.lastIndex,
                        onClick = { onNavigateFolder(target) },
                        label = { Text(seg, maxLines = 1) }
                    )
                }
            }

            // Sort chips & Selection bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (field in SortField.entries) {
                    val selected = uiState.sortField == field
                    FilterChip(
                        selected = selected,
                        onClick = { onSortChange(field) },
                        leadingIcon = if (selected) {
                            { Icon(Icons.Filled.SwapVert, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null,
                        label = {
                            val arrow = if (selected) if (uiState.sortAscending) " ↑" else " ↓" else ""
                            Text("${field.label}$arrow")
                        }
                    )
                }
            }

            // Multi-select action bar
            AnimatedVisibility(visible = uiState.selectedPaths.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${uiState.selectedPaths.size} selected",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = onSelectAll) {
                            Icon(Icons.Filled.SelectAll, contentDescription = stringResource(R.string.action_select_all))
                        }
                        Button(onClick = onExtractSelected) {
                            Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Extract")
                        }
                        IconButton(onClick = onClearSelection) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_clear_selection))
                        }
                    }
                }
            }

            // File list
            if (uiState.displayedNodes.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (uiState.searchQuery.isNotEmpty()) "No matching entries found." else stringResource(R.string.browser_empty_folder),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(uiState.displayedNodes, key = { it.fullPath }) { node ->
                        EntryRowCard(
                            node = node,
                            isSelected = node.fullPath in uiState.selectedPaths,
                            isEditable = isEditable,
                            onClick = {
                                if (uiState.selectedPaths.isNotEmpty()) {
                                    onToggleSelect(node.fullPath)
                                } else {
                                    when (node) {
                                        is VirtualNode.Folder -> onNavigateFolder(node.fullPath)
                                        is VirtualNode.ExistingBinary -> {
                                            if (node.originalEntry.isNestedRpf) {
                                                onOpenNestedRpf(node.originalEntry)
                                            } else if (FormatUtils.isLikelyTextFile(node.name)) {
                                                onPreviewText(node.originalEntry)
                                            } else {
                                                onOpenHex(node.originalEntry)
                                            }
                                        }
                                        is VirtualNode.ExistingResource -> onOpenHex(node.originalEntry)
                                        is VirtualNode.NewFile -> onShowDetails(node)
                                    }
                                }
                            },
                            onLongClick = { onToggleSelect(node.fullPath) },
                            onExtractSingle = onExtractSingle,
                            onPreviewText = onPreviewText,
                            onOpenHex = onOpenHex,
                            onShowDetails = onShowDetails,
                            onOpenNestedRpf = onOpenNestedRpf,
                            onReplaceEntry = onReplaceEntry,
                            onRenameEntry = onRenameEntry,
                            onDeleteEntry = onDeleteEntry
                        )
                    }
                }
            }
        }

        // FAB for adding files / folders when archive is editable
        if (isEditable) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp)
            ) {
                FloatingActionButton(
                    onClick = { showFabMenu = true },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.testTag("browser_add_fab")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "Add entry")
                }
                DropdownMenu(
                    expanded = showFabMenu,
                    onDismissRequest = { showFabMenu = false }
                ) {
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Outlined.UploadFile, contentDescription = null) },
                        text = { Text(stringResource(R.string.action_import_file)) },
                        onClick = { showFabMenu = false; onImportFile() }
                    )
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Filled.CreateNewFolder, contentDescription = null) },
                        text = { Text(stringResource(R.string.action_new_folder)) },
                        onClick = { showFabMenu = false; onNewFolder() }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryRowCard(
    node: VirtualNode,
    isSelected: Boolean,
    isEditable: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onExtractSingle: (RpfEntry) -> Unit,
    onPreviewText: (RpfEntry) -> Unit,
    onOpenHex: (RpfEntry) -> Unit,
    onShowDetails: (VirtualNode) -> Unit,
    onOpenNestedRpf: (RpfEntry.BinaryFileEntry) -> Unit,
    onReplaceEntry: (String) -> Unit,
    onRenameEntry: (VirtualNode) -> Unit,
    onDeleteEntry: (VirtualNode) -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    val (icon, iconTint, subtitle, badge) = when (node) {
        is VirtualNode.Folder -> Quad(
            Icons.Filled.Folder,
            MaterialTheme.colorScheme.primary,
            "${node.children.size} item(s)",
            if (node.isNew) "NEW" else if (node.isModified) "MOD" else "DIR"
        )
        is VirtualNode.ExistingBinary -> {
            val e = node.originalEntry
            val meta = buildString {
                append(FormatUtils.formatBytes(node.replacement?.sizeBytes() ?: e.uncompressedSize))
                if (e.isCompressed) append(" • DEFLATE")
                if (e.isEntryEncrypted) append(" • ENC")
            }
            Quad(
                if (e.isNestedRpf) Icons.Filled.Archive else Icons.Filled.Description,
                if (e.isNestedRpf) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                meta,
                if (node.isModified) "MOD" else if (e.isNestedRpf) "RPF7" else "BIN"
            )
        }
        is VirtualNode.ExistingResource -> {
            val e = node.originalEntry
            Quad(
                Icons.Filled.Memory,
                MaterialTheme.colorScheme.tertiary,
                "${FormatUtils.formatBytes(node.replacement?.sizeBytes() ?: e.storedSize)} • RSC7 v${e.resourceVersion}",
                if (node.isModified) "MOD" else "RSC7"
            )
        }
        is VirtualNode.NewFile -> Quad(
            Icons.Filled.Description,
            MaterialTheme.colorScheme.primary,
            "${FormatUtils.formatBytes(node.payload.sizeBytes())} • Staged",
            "NEW"
        )
    }

    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceContainer
        ),
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .testTag("entry_card_${node.name}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (isSelected) Icons.Filled.CheckCircle else icon,
                contentDescription = null,
                tint = if (isSelected) MaterialTheme.colorScheme.primary else iconTint,
                modifier = Modifier.size(26.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = node.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Surface(
                color = when (badge) {
                    "MOD", "NEW" -> MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                    "RPF7" -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.18f)
                    "RSC7" -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.18f)
                    else -> MaterialTheme.colorScheme.surfaceVariant
                },
                shape = RoundedCornerShape(6.dp)
            ) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    color = when (badge) {
                        "MOD", "NEW" -> MaterialTheme.colorScheme.primary
                        "RPF7" -> MaterialTheme.colorScheme.secondary
                        "RSC7" -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.cd_more_options))
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        leadingIcon = { Icon(Icons.Outlined.Info, contentDescription = null) },
                        text = { Text(stringResource(R.string.action_file_info)) },
                        onClick = { menuExpanded = false; onShowDetails(node) }
                    )
                    if (node is VirtualNode.ExistingBinary) {
                        if (node.originalEntry.isNestedRpf) {
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Filled.Archive, contentDescription = null) },
                                text = { Text(stringResource(R.string.action_open_nested)) },
                                onClick = { menuExpanded = false; onOpenNestedRpf(node.originalEntry) }
                            )
                        }
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Outlined.Download, contentDescription = null) },
                            text = { Text(stringResource(R.string.action_extract)) },
                            onClick = { menuExpanded = false; onExtractSingle(node.originalEntry) }
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Filled.Description, contentDescription = null) },
                            text = { Text(stringResource(R.string.action_preview_text)) },
                            onClick = { menuExpanded = false; onPreviewText(node.originalEntry) }
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Outlined.DataObject, contentDescription = null) },
                            text = { Text(stringResource(R.string.action_hex_viewer)) },
                            onClick = { menuExpanded = false; onOpenHex(node.originalEntry) }
                        )
                    }
                    if (node is VirtualNode.ExistingResource) {
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Outlined.Download, contentDescription = null) },
                            text = { Text(stringResource(R.string.action_extract)) },
                            onClick = { menuExpanded = false; onExtractSingle(node.originalEntry) }
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Outlined.DataObject, contentDescription = null) },
                            text = { Text(stringResource(R.string.action_hex_viewer)) },
                            onClick = { menuExpanded = false; onOpenHex(node.originalEntry) }
                        )
                    }
                    if (isEditable) {
                        if (node !is VirtualNode.Folder) {
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = null) },
                                text = { Text(stringResource(R.string.action_replace)) },
                                onClick = { menuExpanded = false; onReplaceEntry(node.fullPath) }
                            )
                        }
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Outlined.DriveFileRenameOutline, contentDescription = null) },
                            text = { Text(stringResource(R.string.action_rename)) },
                            onClick = { menuExpanded = false; onRenameEntry(node) }
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                            text = { Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error) },
                            onClick = { menuExpanded = false; onDeleteEntry(node) }
                        )
                    }
                }
            }
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
