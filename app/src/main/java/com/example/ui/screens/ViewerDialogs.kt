package com.example.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NavigateBefore
import androidx.compose.material.icons.automirrored.filled.NavigateNext
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.FormatUtils
import com.example.rpf.editor.VirtualNode
import com.example.rpf.encryption.RpfEncryptionDetector
import com.example.rpf.model.RpfEntry
import com.example.rpf.model.RpfOperationProgress
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.viewmodel.ViewerModalState

@Composable
fun ViewerModalHost(
    modalState: ViewerModalState,
    onDismiss: () -> Unit,
    onHexPageChange: (RpfEntry, Long) -> Unit,
    onConfirmRename: (VirtualNode, String) -> Unit,
    onConfirmNewFolder: (String) -> Unit,
    onConfirmDelete: (VirtualNode) -> Unit
) {
    when (modalState) {
        ViewerModalState.None -> Unit

        is ViewerModalState.TextPreview -> {
            Dialog(
                onDismissRequest = onDismiss,
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth(0.95f)
                        .heightIn(max = 620.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(modalState.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(modalState.path, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.cd_close_viewer))
                            }
                        }
                        if (modalState.truncated) {
                            Text(
                                text = "Preview truncated to protect memory. Extract entry for complete file.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                        Column(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState())
                                .horizontalScroll(rememberScrollState())
                        ) {
                            Text(
                                text = modalState.content,
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }

        is ViewerModalState.HexViewer -> {
            val pageSize = 4096L
            var jumpText by remember(modalState.offset) { mutableStateOf(modalState.offset.toString(16).uppercase()) }
            Dialog(
                onDismissRequest = onDismiss,
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth(0.96f)
                        .heightIn(max = 660.dp)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Hex Viewer — ${modalState.title}", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    text = "Range ${FormatUtils.formatHex(modalState.offset)} / ${FormatUtils.formatBytes(modalState.totalSize)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.cd_close_viewer))
                            }
                        }

                        // Jump to hex offset bar
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = jumpText,
                                onValueChange = { jumpText = it.filter { c -> c.isDigit() || c in 'a'..'f' || c in 'A'..'F' } },
                                label = { Text("Hex Offset") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                onClick = {
                                    val target = jumpText.toLongOrNull(16) ?: 0L
                                    val aligned = (target / 8L) * 8L
                                    onHexPageChange(modalState.entry, aligned.coerceIn(0L, (modalState.totalSize - 1L).coerceAtLeast(0L)))
                                }
                            ) {
                                Text("Go")
                            }
                        }

                        HorizontalDivider()

                        LazyColumn(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .padding(vertical = 8.dp)
                                .horizontalScroll(rememberScrollState())
                        ) {
                            items(modalState.rows) { row ->
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.padding(vertical = 1.dp)
                                ) {
                                    Text(
                                        text = row.offset,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = row.hex,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = row.ascii,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                        }

                        HorizontalDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                enabled = modalState.offset > 0L,
                                onClick = { onHexPageChange(modalState.entry, (modalState.offset - pageSize).coerceAtLeast(0L)) }
                            ) {
                                Icon(Icons.AutoMirrored.Filled.NavigateBefore, contentDescription = "Previous page")
                            }
                            Text(
                                text = "4 KiB streaming page",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            IconButton(
                                enabled = modalState.offset + pageSize < modalState.totalSize,
                                onClick = { onHexPageChange(modalState.entry, modalState.offset + pageSize) }
                            ) {
                                Icon(Icons.AutoMirrored.Filled.NavigateNext, contentDescription = "Next page")
                            }
                        }
                    }
                }
            }
        }

        is ViewerModalState.EntryDetails -> {
            val node = modalState.node
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(node.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        DetailLine("Path", node.fullPath.ifEmpty { "/" })
                        when (node) {
                            is VirtualNode.Folder -> {
                                DetailLine("Type", "Directory")
                                DetailLine("Children", node.children.size.toString())
                                node.originalEntry?.let {
                                    DetailLine("TOC Index", it.index.toString())
                                    DetailLine("First Child Index", it.entriesIndex.toString())
                                }
                            }
                            is VirtualNode.ExistingBinary -> {
                                val e = node.originalEntry
                                DetailLine("Type", if (e.isNestedRpf) "Nested RPF7 Binary" else "Binary File")
                                DetailLine("TOC Index", e.index.toString())
                                DetailLine("Data Offset", "${FormatUtils.formatHex(e.dataByteOffset)} (sector ${e.offsetSector})")
                                DetailLine("Stored Size", FormatUtils.formatBytes(e.effectiveOnDiskSize))
                                DetailLine("Uncompressed", FormatUtils.formatBytes(e.uncompressedSize))
                                DetailLine("Compression", e.compressionType.displayName)
                                DetailLine("Entry Encryption", RpfEncryptionDetector.formatHex(e.encryptionType))
                            }
                            is VirtualNode.ExistingResource -> {
                                val e = node.originalEntry
                                DetailLine("Type", "RAGE Resource (RSC7 v${e.resourceVersion})")
                                DetailLine("TOC Index", e.index.toString())
                                DetailLine("Data Offset", "${FormatUtils.formatHex(e.dataByteOffset)} (sector ${e.offsetSector})")
                                DetailLine("Stored Size", FormatUtils.formatBytes(e.storedSize))
                                DetailLine("System Pages", FormatUtils.formatBytes(e.systemSize))
                                DetailLine("Graphics Pages", FormatUtils.formatBytes(e.graphicsSize))
                                DetailLine("System Flags", RpfEncryptionDetector.formatHex(e.systemFlags))
                                DetailLine("Graphics Flags", RpfEncryptionDetector.formatHex(e.graphicsFlags))
                            }
                            is VirtualNode.NewFile -> {
                                DetailLine("Type", "Staged New File")
                                DetailLine("Payload Size", FormatUtils.formatBytes(node.payload.sizeBytes()))
                                DetailLine("Compress on Rebuild", if (node.payload.shouldCompress) "Yes (DEFLATE)" else "No (Raw)")
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
            )
        }

        is ViewerModalState.RenameDialog -> {
            var newName by remember(modalState.node.fullPath) { mutableStateOf(modalState.node.name) }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Rename Entry") },
                text = {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("New name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("rename_input")
                    )
                },
                dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
                confirmButton = {
                    Button(
                        enabled = newName.isNotBlank(),
                        onClick = { onConfirmRename(modalState.node, newName) },
                        modifier = Modifier.testTag("rename_confirm_button")
                    ) { Text(stringResource(R.string.action_confirm)) }
                }
            )
        }

        is ViewerModalState.NewFolderDialog -> {
            var folderName by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Create Folder") },
                text = {
                    OutlinedTextField(
                        value = folderName,
                        onValueChange = { folderName = it },
                        label = { Text("Folder name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("new_folder_input")
                    )
                },
                dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
                confirmButton = {
                    Button(
                        enabled = folderName.isNotBlank(),
                        onClick = { onConfirmNewFolder(folderName) },
                        modifier = Modifier.testTag("new_folder_confirm_button")
                    ) { Text("Create") }
                }
            )
        }

        is ViewerModalState.DeleteConfirmDialog -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Stage Delete") },
                text = {
                    Text("Remove '${modalState.node.name}' from the rebuilt archive? The original archive file will remain untouched.")
                },
                dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
                confirmButton = {
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        onClick = { onConfirmDelete(modalState.node) },
                        modifier = Modifier.testTag("delete_confirm_button")
                    ) { Text(stringResource(R.string.action_delete)) }
                }
            )
        }
    }
}

@Composable
fun ProgressModalDialog(
    progress: RpfOperationProgress,
    onCancel: () -> Unit
) {
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(progress.title, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = progress.currentItem,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (progress.isIndeterminate) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(
                        progress = { progress.fraction },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "${progress.completedItems} / ${progress.totalItems} • ${FormatUtils.formatBytes(progress.completedBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(onClick = onCancel) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(value, style = MaterialTheme.typography.labelSmall)
    }
}
