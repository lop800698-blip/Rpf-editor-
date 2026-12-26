package com.example.rpf.validation

import com.example.rpf.encryption.RpfEncryptionDetector
import com.example.rpf.model.CompatibilityReport
import com.example.rpf.model.PortProfile
import com.example.rpf.model.RpfArchive
import com.example.rpf.model.RpfEncryptionType
import com.example.rpf.model.ValidationResult

/**
 * Detects archive variant and Android port profile from actual binary header and entry contents
 * rather than relying solely on filename or user assumption.
 */
object CompatibilityDetector {

    fun analyze(archive: RpfArchive, validationResult: ValidationResult?): CompatibilityReport {
        val enc = RpfEncryptionDetector.detect(archive.header)
        val lowerPaths = archive.entries.map { it.fullPath.lowercase() }

        val hasAndroidMarkers = lowerPaths.any {
            it.contains("android") || it.contains("mobile") || it.contains("astc") || it.contains("etc2")
        }
        val hasPort3Markers = lowerPaths.any {
            it.contains("port3") || it.contains("v3.0") || it.contains("vulkan") || it.contains("dlclist_android")
        }
        val hasPort25Markers = lowerPaths.any {
            it.contains("port2") || it.contains("v2.5") || it.contains("gles")
        }
        val hasStandardGtaMarkers = lowerPaths.any {
            it.endsWith(".ytd") || it.endsWith(".ydr") || it.endsWith(".yft") ||
                it.endsWith(".meta") || it.endsWith(".xml") || it.endsWith(".gxt2") || it.endsWith(".rpf")
        }

        val profile = when {
            !enc.canParseToc -> PortProfile.UNSUPPORTED_FORMAT
            hasAndroidMarkers && hasPort3Markers -> PortProfile.ANDROID_PORT_3_0
            hasAndroidMarkers && hasPort25Markers -> PortProfile.ANDROID_PORT_2_5
            hasAndroidMarkers -> PortProfile.ANDROID_PORT_GENERIC
            hasStandardGtaMarkers -> PortProfile.RETAIL_PC_OR_MOD
            else -> PortProfile.ANDROID_PORT_GENERIC
        }

        val supported = mutableListOf<String>()
        val unsupported = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        if (enc.canParseToc) {
            supported.add("RPF7 Header & TOC Inspection")
            supported.add("Directory Tree, Search & Sorting")
            supported.add("Streaming Hex Viewer (4 KiB paged)")
            supported.add("Text Preview (.xml, .meta, .txt, .cfg, .ini, .json)")
            supported.add("Single, Selected, Folder & Full Extraction")
            if (archive.nestedRpfCount > 0) {
                supported.add("Nested Uncompressed RPF7 Browsing")
            }
        }
        if (enc.canRebuildArchive) {
            supported.add("Replace, Import, Rename, Delete & New Folder")
            supported.add("Backup-First Safe Rebuild (512-byte sector aligned)")
            supported.add("Preserve Raw DEFLATE / Uncompressed Payloads")
        }

        if (!enc.canParseToc) {
            unsupported.add("Decryption of ${archive.header.encryptionType.displayName}")
            unsupported.add("Entry extraction & editing (disabled to protect data)")
        }
        if (archive.resourceCount > 0) {
            unsupported.add("In-place RSC7 texture/model recompilation (raw resource bytes are preserved verbatim)")
            warnings.add("Archive contains ${archive.resourceCount} RSC7 resource file(s). Replacing them requires pre-compiled valid RSC7 payloads.")
        }
        if (archive.encryptedEntryCount > 0) {
            unsupported.add("Decryption of ${archive.encryptedEntryCount} individually encrypted binary entry(ies)")
            warnings.add("${archive.encryptedEntryCount} entry(ies) have per-entry encryption flags; raw encrypted bytes are preserved untouched.")
        }
        if (archive.header.encryptionType == RpfEncryptionType.NONE || archive.header.encryptionType == RpfEncryptionType.OPEN) {
            if (!hasAndroidMarkers && hasStandardGtaMarkers) {
                warnings.add("Content layout matches standard unencrypted GTA V RPF7. Compatible with Android Native Ports 2.5/3.0 that load OPEN/unencrypted archives.")
            }
        }
        if (validationResult != null && !validationResult.isValid) {
            warnings.add("Structural validation reported ${validationResult.errorCount} error(s). Review Archive Info before rebuilding.")
        }
        if (archive.entries.isEmpty()) {
            warnings.add("Archive is empty (0 entries). You can import files or create folders and rebuild safely.")
        }

        val validationStatus = when {
            validationResult == null -> "Not Yet Validated"
            validationResult.isValid && validationResult.warningCount == 0 -> "Valid (0 Errors, 0 Warnings)"
            validationResult.isValid -> "Valid with ${validationResult.warningCount} Warning(s)"
            else -> "Invalid (${validationResult.errorCount} Error(s), ${validationResult.warningCount} Warning(s))"
        }

        return CompatibilityReport(
            detectedFormat = if (archive.header.isLittleEndian) "RPF7 (Little-Endian)" else "RPF7 (Big-Endian Console)",
            portProfile = profile,
            encryptionSummary = "${archive.header.encryptionType.displayName} (${enc.rawHex})",
            isReadable = enc.canParseToc,
            isExtractable = enc.canExtractEntries,
            isEditable = enc.canRebuildArchive,
            supportedOperations = supported,
            unsupportedFeatures = unsupported,
            warnings = warnings,
            validationStatus = validationStatus
        )
    }
}
