package com.example.rpf.validation

import com.example.rpf.compression.RpfCompressionEngine
import com.example.rpf.encryption.RpfEncryptionDetector
import com.example.rpf.model.RpfArchive
import com.example.rpf.model.RpfConstants
import com.example.rpf.model.RpfEntry
import com.example.rpf.model.ValidationIssue
import com.example.rpf.model.ValidationResult
import com.example.rpf.model.ValidationSeverity
import com.example.rpf.reader.RpfDataSource

/**
 * Validates structural integrity of parsed RPF7 archives: header sanity, bounds checks,
 * overlapping data ranges, duplicate sibling names, directory bounds, and optional DEFLATE integrity.
 */
object RpfValidator {

    fun validate(
        archive: RpfArchive,
        source: RpfDataSource,
        deepCheckCompression: Boolean = false,
        checkCancelled: () -> Unit = {}
    ): ValidationResult {
        val startMs = System.currentTimeMillis()
        val issues = mutableListOf<ValidationIssue>()
        var checkedDataBytes = 0L

        // 1. Header checks
        val header = archive.header
        if (header.magic != RpfConstants.RPF7_MAGIC_LE) {
            issues.add(
                ValidationIssue(
                    ValidationSeverity.Error,
                    "HDR_MAGIC",
                    "Header magic does not match little-endian RPF7 (0x52504637)."
                )
            )
        }
        val enc = RpfEncryptionDetector.detect(header)
        if (!enc.canParseToc) {
            issues.add(
                ValidationIssue(
                    ValidationSeverity.Error,
                    "HDR_ENCRYPTION",
                    enc.reason
                )
            )
        }

        if (header.namesOffset + header.namesLength > source.size) {
            issues.add(
                ValidationIssue(
                    ValidationSeverity.Error,
                    "HDR_NAMES_BOUNDS",
                    "Names table exceeds actual file size (${header.namesOffset + header.namesLength} > ${source.size})."
                )
            )
        }

        // 2. Duplicate sibling names check & directory range checks
        for ((parentPath, children) in archive.childrenByPath) {
            val seen = HashSet<String>()
            for (child in children) {
                val key = child.name.lowercase()
                if (!seen.add(key)) {
                    issues.add(
                        ValidationIssue(
                            ValidationSeverity.Warning,
                            "DUP_NAME",
                            "Duplicate entry name '${child.name}' inside folder '${parentPath.ifEmpty { "/" }}'.",
                            entryPath = child.fullPath
                        )
                    )
                }
            }
        }

        val dataRanges = ArrayList<DataRange>(archive.entries.size)
        val headerDataFloor = header.headerBlockEndOffset

        for (entry in archive.entries) {
            checkCancelled()
            when (entry) {
                is RpfEntry.DirectoryEntry -> {
                    if (entry.entriesCount < 0) {
                        issues.add(
                            ValidationIssue(
                                ValidationSeverity.Error,
                                "DIR_NEG_COUNT",
                                "Directory has negative entry count (${entry.entriesCount}).",
                                entryPath = entry.fullPath
                            )
                        )
                    } else if (entry.entriesCount > 0) {
                        val endIdx = entry.entriesIndex.toLong() + entry.entriesCount.toLong()
                        if (entry.entriesIndex < 0 || endIdx > archive.entries.size.toLong()) {
                            issues.add(
                                ValidationIssue(
                                    ValidationSeverity.Error,
                                    "DIR_RANGE_OOB",
                                    "Directory child index range [${entry.entriesIndex}..$endIdx) exceeds entry count (${archive.entries.size}).",
                                    entryPath = entry.fullPath
                                )
                            )
                        }
                    }
                    if (entry.parentPath == "__orphan__") {
                        issues.add(
                            ValidationIssue(
                                ValidationSeverity.Warning,
                                "ORPHAN_ENTRY",
                                "Directory entry at index ${entry.index} is not referenced by any parent folder.",
                                entryPath = entry.fullPath
                            )
                        )
                    }
                }

                is RpfEntry.BinaryFileEntry -> {
                    val start = entry.dataByteOffset
                    val len = entry.effectiveOnDiskSize
                    checkedDataBytes += len

                    if (entry.parentPath == "__orphan__") {
                        issues.add(
                            ValidationIssue(
                                ValidationSeverity.Warning,
                                "ORPHAN_ENTRY",
                                "Binary entry at index ${entry.index} is not referenced by any parent folder.",
                                entryPath = entry.fullPath
                            )
                        )
                    }
                    if (entry.isEntryEncrypted) {
                        issues.add(
                            ValidationIssue(
                                ValidationSeverity.Warning,
                                "ENTRY_ENCRYPTED",
                                "Entry is flagged encrypted (encryptionType=${entry.encryptionType}). Extraction will keep raw bytes.",
                                entryPath = entry.fullPath
                            )
                        )
                    }
                    if (len > 0L) {
                        if (start < headerDataFloor) {
                            issues.add(
                                ValidationIssue(
                                    ValidationSeverity.Error,
                                    "DATA_OVERLAPS_HEADER",
                                    "Data offset ($start) overlaps TOC/names header region (ends at $headerDataFloor).",
                                    entryPath = entry.fullPath
                                )
                            )
                        }
                        if (start < 0L || start > source.size - len) {
                            issues.add(
                                ValidationIssue(
                                    ValidationSeverity.Error,
                                    "DATA_OUT_OF_BOUNDS",
                                    "Data range [$start..${start + len}) exceeds archive size (${source.size}).",
                                    entryPath = entry.fullPath
                                )
                            )
                        } else {
                            dataRanges.add(DataRange(start, start + len, entry.fullPath))
                            if (deepCheckCompression && entry.isCompressed && !entry.isEntryEncrypted) {
                                // Only run in-memory deep check for reasonably bounded entries (<= 16 MiB compressed)
                                if (len <= 16L * 1024L * 1024L && entry.uncompressedSize <= 64L * 1024L * 1024L) {
                                    runCatching {
                                        val raw = source.readBytes(start, len.toInt())
                                        val out = RpfCompressionEngine.decompressStream(
                                            raw,
                                            maxOutputBytes = maxOf(entry.uncompressedSize + 1024L, 64L * 1024L),
                                            expectedOutputBytes = entry.uncompressedSize
                                        )
                                        if (entry.uncompressedSize > 0L && out.size.toLong() != entry.uncompressedSize) {
                                            issues.add(
                                                ValidationIssue(
                                                    ValidationSeverity.Warning,
                                                    "SIZE_MISMATCH",
                                                    "Decompressed size (${out.size}) differs from header uncompressedSize (${entry.uncompressedSize}).",
                                                    entryPath = entry.fullPath
                                                )
                                            )
                                        }
                                    }.onFailure { err ->
                                        issues.add(
                                            ValidationIssue(
                                                ValidationSeverity.Error,
                                                "DECOMPRESS_FAIL",
                                                "Compressed stream failed integrity check: ${err.message}",
                                                entryPath = entry.fullPath
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                is RpfEntry.ResourceFileEntry -> {
                    val start = entry.dataByteOffset
                    val len = entry.storedSize
                    checkedDataBytes += len
                    if (len > 0L) {
                        if (start < headerDataFloor) {
                            issues.add(
                                ValidationIssue(
                                    ValidationSeverity.Error,
                                    "RES_OVERLAPS_HEADER",
                                    "Resource offset ($start) overlaps TOC/names header region ($headerDataFloor).",
                                    entryPath = entry.fullPath
                                )
                            )
                        }
                        if (start < 0L || start > source.size - len) {
                            issues.add(
                                ValidationIssue(
                                    ValidationSeverity.Error,
                                    "RES_OUT_OF_BOUNDS",
                                    "Resource data range [$start..${start + len}) exceeds archive size (${source.size}).",
                                    entryPath = entry.fullPath
                                )
                            )
                        } else {
                            dataRanges.add(DataRange(start, start + len, entry.fullPath))
                        }
                    }
                    if (entry.estimatedUncompressedSize == 0L && len > 16L) {
                        issues.add(
                            ValidationIssue(
                                ValidationSeverity.Warning,
                                "RES_ZERO_PAGES",
                                "Resource flags compute 0 bytes allocated page memory.",
                                entryPath = entry.fullPath
                            )
                        )
                    }
                }
            }
        }

        // 3. Overlapping data block check (O(n log n))
        dataRanges.sortBy { it.start }
        for (i in 1 until dataRanges.size) {
            val prev = dataRanges[i - 1]
            val curr = dataRanges[i]
            if (curr.start < prev.end) {
                issues.add(
                    ValidationIssue(
                        ValidationSeverity.Warning,
                        "DATA_OVERLAP",
                        "Data range overlaps between '${prev.path}' [${prev.start}..${prev.end}) and '${curr.path}' [${curr.start}..${curr.end}).",
                        entryPath = curr.path
                    )
                )
            }
        }

        if (issues.isEmpty()) {
            issues.add(
                ValidationIssue(
                    ValidationSeverity.Info,
                    "ALL_OK",
                    "All ${archive.entries.size} entries passed structural, offset, and name-table validation."
                )
            )
        }

        return ValidationResult(
            issues = issues,
            checkedEntries = archive.entries.size,
            checkedDataBytes = checkedDataBytes,
            durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        )
    }

    private data class DataRange(val start: Long, val end: Long, val path: String)
}
