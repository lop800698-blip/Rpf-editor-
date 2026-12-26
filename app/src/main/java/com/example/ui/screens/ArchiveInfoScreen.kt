package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FactCheck
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.FormatUtils
import com.example.rpf.encryption.RpfEncryptionDetector
import com.example.rpf.model.ValidationSeverity
import com.example.ui.viewmodel.MainUiState

@Composable
fun ArchiveInfoScreen(
    uiState: MainUiState,
    onRunValidation: () -> Unit
) {
    val archive = uiState.activeArchive
    val compat = uiState.compatibilityReport
    val validation = uiState.validationResult

    if (archive == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(48.dp)
                )
                Text(
                    text = "Open an RPF7 archive to inspect its header, compatibility report, and integrity diagnostics.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header card
            item {
                Card(
                    shape = MaterialTheme.shapes.large,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("RPF7 Binary Header", style = MaterialTheme.typography.titleMedium)
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        InfoKvRow("Archive Name", archive.archiveName)
                        InfoKvRow("File Size", FormatUtils.formatBytes(archive.fileSizeBytes))
                        InfoKvRow("Magic", RpfEncryptionDetector.formatHex(archive.header.magic))
                        InfoKvRow("Endianness", if (archive.header.isLittleEndian) "Little-Endian (Android/PC)" else "Big-Endian (Console)")
                        InfoKvRow("Entry Count", archive.header.entryCount.toString())
                        InfoKvRow("Names Table", "${archive.header.namesLength} bytes")
                        InfoKvRow("Encryption", "${archive.header.encryptionType.displayName} (${RpfEncryptionDetector.formatHex(archive.header.rawEncryption)})")
                        InfoKvRow("Data Block Start", FormatUtils.formatHex(archive.header.headerBlockEndOffset))
                        InfoKvRow(
                            "Composition",
                            "${archive.directoryCount} dirs • ${archive.binaryCount} bin • ${archive.resourceCount} rsc • ${archive.nestedRpfCount} nested"
                        )
                    }
                }
            }

            // Compatibility report card
            if (compat != null) {
                item {
                    Card(
                        shape = MaterialTheme.shapes.large,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text("Compatibility Assessment", style = MaterialTheme.typography.titleMedium)
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            InfoKvRow("Detected Format", compat.detectedFormat)
                            InfoKvRow("Port Profile", compat.portProfile.displayName)
                            InfoKvRow("Validation", compat.validationStatus)

                            if (compat.supportedOperations.isNotEmpty()) {
                                Text("Supported Operations", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.tertiary)
                                compat.supportedOperations.forEach { op ->
                                    BulletStatusRow(Icons.Outlined.CheckCircle, op, isPositive = true, isWarning = false)
                                }
                            }
                            if (compat.unsupportedFeatures.isNotEmpty()) {
                                Text("Unsupported Features", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.error)
                                compat.unsupportedFeatures.forEach { op ->
                                    BulletStatusRow(Icons.Outlined.Block, op, isPositive = false, isWarning = false)
                                }
                            }
                            if (compat.warnings.isNotEmpty()) {
                                Text("Compatibility Warnings", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                compat.warnings.forEach { w ->
                                    BulletStatusRow(Icons.Outlined.WarningAmber, w, isPositive = false, isWarning = true)
                                }
                            }
                        }
                    }
                }
            }

            // Run validation button
            item {
                Button(
                    onClick = onRunValidation,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("run_validation_button")
                ) {
                    Icon(Icons.Outlined.FactCheck, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.action_run_validation))
                }
            }

            // Validation issues list
            if (validation != null) {
                item {
                    Text(
                        text = "Integrity Report (${validation.checkedEntries} entries • ${validation.durationMs} ms)",
                        style = MaterialTheme.typography.titleSmall
                    )
                }
                items(validation.issues) { issue ->
                    val (icon, tint) = when (issue.severity) {
                        ValidationSeverity.Info -> Icons.Outlined.CheckCircle to MaterialTheme.colorScheme.tertiary
                        ValidationSeverity.Warning -> Icons.Outlined.WarningAmber to MaterialTheme.colorScheme.primary
                        ValidationSeverity.Error -> Icons.Outlined.ErrorOutline to MaterialTheme.colorScheme.error
                    }
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(issue.code, style = MaterialTheme.typography.labelMedium, color = tint)
                                Text(issue.message, style = MaterialTheme.typography.bodySmall)
                                issue.entryPath?.takeIf { it.isNotEmpty() }?.let { path ->
                                    Text(
                                        text = path,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoKvRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.42f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(0.58f)
        )
    }
}

@Composable
private fun BulletStatusRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    isPositive: Boolean,
    isWarning: Boolean
) {
    val tint = when {
        isPositive -> MaterialTheme.colorScheme.tertiary
        isWarning -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.error
    }
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.padding(top = 1.dp).size(16.dp))
        Text(text, style = MaterialTheme.typography.bodySmall)
    }
}
