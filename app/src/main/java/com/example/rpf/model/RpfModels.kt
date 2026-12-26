package com.example.rpf.model

/**
 * Core binary constants for Rockstar Package File version 7 (RPF7).
 */
object RpfConstants {
    /** Little-endian u32 value representing bytes 37 46 50 52 ("7FPR" raw, "RPF7" LE u32). */
    const val RPF7_MAGIC_LE: Int = 0x52504637

    /** Big-endian RPF7 magic found on PS3/Xbox 360 consoles (bytes 52 50 46 37). */
    const val RPF7_MAGIC_BE: Int = 0x37465052

    /** Other known RAGE archive magic numbers for diagnostics. */
    const val RPF0_MAGIC_LE: Int = 0x52504630
    const val RPF2_MAGIC_LE: Int = 0x52504632
    const val RPF3_MAGIC_LE: Int = 0x52504633
    const val RPF4_MAGIC_LE: Int = 0x52504634
    const val RPF6_MAGIC_LE: Int = 0x52504636
    const val RPF8_MAGIC_LE: Int = 0x52504638

    /** RAGE resource container magic ("RSC7" in LE u32 = bytes 52 53 43 37). */
    const val RSC7_MAGIC_LE: Int = 0x37435352

    /** Header size in bytes. */
    const val HEADER_SIZE_BYTES: Int = 16

    /** Size of each entry in the table of contents (TOC). */
    const val ENTRY_SIZE_BYTES: Int = 16

    /** Standard RPF7 data sector alignment in bytes. */
    const val BLOCK_SIZE_BYTES: Int = 512

    /** Directory entry identifier stored at offset +0x04..0x07 inside a 16-byte TOC entry. */
    const val DIRECTORY_ENTRY_IDENT: Int = 0x7FFFFF00

    /** Mask for high bit on entry offset+0x04..0x07 distinguishing RSC7 resource entries. */
    const val RESOURCE_ENTRY_FLAG: Int = 0x80000000.toInt()

    /** Encryption magic values (LE u32 at header offset 0x0C). */
    const val ENCRYPTION_NONE: Int = 0x00000000
    const val ENCRYPTION_OPEN: Int = 0x4E45504F // bytes "OPEN"
    const val ENCRYPTION_AES: Int = 0x0FFFFFF9
    const val ENCRYPTION_NG: Int = 0x0FEFFFFF

    /** Safety ceiling to guard against corrupt/malicious archives exhausting heap memory. */
    const val MAX_ENTRY_COUNT: Int = 500_000
    const val MAX_NAMES_TABLE_BYTES: Int = 64 * 1024 * 1024 // 64 MiB
    const val MAX_UNCOMPRESSED_PREVIEW_BYTES: Int = 512 * 1024 // 512 KiB
}

enum class RpfEncryptionType(
    val rawId: Int,
    val displayName: String,
    val isReadable: Boolean,
    val isEditable: Boolean,
    val description: String
) {
    NONE(
        rawId = RpfConstants.ENCRYPTION_NONE,
        displayName = "None (Unencrypted)",
        isReadable = true,
        isEditable = true,
        description = "Unencrypted RPF7 archive. Full inspection, extraction, editing, and rebuilding supported."
    ),
    OPEN(
        rawId = RpfConstants.ENCRYPTION_OPEN,
        displayName = "OPEN (Mod-Ready)",
        isReadable = true,
        isEditable = true,
        description = "Standard unencrypted OPEN header used by community mods and Android ports. Full editing supported."
    ),
    AES(
        rawId = RpfConstants.ENCRYPTION_AES,
        displayName = "AES-256 Encrypted",
        isReadable = false,
        isEditable = false,
        description = "AES-encrypted retail archive. External decryption keys are not bundled; extraction and editing are disabled to avoid corruption."
    ),
    NG(
        rawId = RpfConstants.ENCRYPTION_NG,
        displayName = "Rockstar NG Cipher",
        isReadable = false,
        isEditable = false,
        description = "Next-Gen proprietary block cipher. Cannot be decrypted or safely rebuilt without game-specific NG key tables."
    ),
    UNKNOWN(
        rawId = -1,
        displayName = "Unknown / Custom",
        isReadable = false,
        isEditable = false,
        description = "Unrecognized encryption identifier. Treated as unsupported read-only to preserve archive integrity."
    );

    companion object {
        fun fromHeaderValue(raw: Int): RpfEncryptionType = when (raw) {
            RpfConstants.ENCRYPTION_NONE -> NONE
            RpfConstants.ENCRYPTION_OPEN -> OPEN
            RpfConstants.ENCRYPTION_AES -> AES
            RpfConstants.ENCRYPTION_NG -> NG
            else -> UNKNOWN
        }
    }
}

enum class RpfCompressionType(val displayName: String) {
    NONE("Uncompressed"),
    DEFLATE_RAW("Raw DEFLATE (RFC 1951)"),
    ZLIB("ZLIB (RFC 1950)"),
    UNKNOWN("Unknown / Encrypted")
}

data class RpfHeader(
    val magic: Int,
    val entryCount: Int,
    val namesLength: Int,
    val rawEncryption: Int,
    val encryptionType: RpfEncryptionType,
    val isLittleEndian: Boolean = true
) {
    val tocOffset: Long get() = RpfConstants.HEADER_SIZE_BYTES.toLong()
    val tocSizeBytes: Long get() = entryCount.toLong() * RpfConstants.ENTRY_SIZE_BYTES.toLong()
    val namesOffset: Long get() = tocOffset + tocSizeBytes
    val headerBlockEndOffset: Long
        get() {
            val rawEnd = namesOffset + namesLength.toLong()
            val rem = rawEnd % RpfConstants.BLOCK_SIZE_BYTES
            return if (rem == 0L) rawEnd else rawEnd + (RpfConstants.BLOCK_SIZE_BYTES - rem)
        }
}

sealed class RpfEntry {
    abstract val index: Int
    abstract val nameOffset: Int
    abstract val name: String
    abstract val parentPath: String
    abstract val fullPath: String

    data class DirectoryEntry(
        override val index: Int,
        override val nameOffset: Int,
        override val name: String,
        override val parentPath: String,
        override val fullPath: String,
        val entriesIndex: Int,
        val entriesCount: Int
    ) : RpfEntry()

    data class BinaryFileEntry(
        override val index: Int,
        override val nameOffset: Int,
        override val name: String,
        override val parentPath: String,
        override val fullPath: String,
        /** Compressed/stored size on disk in bytes (0 means stored uncompressed using uncompressedSize). */
        val storedSize: Long,
        /** Actual uncompressed payload length in bytes. */
        val uncompressedSize: Long,
        /** Sector index (multiply by 512 for physical byte offset). */
        val offsetSector: Int,
        /** Per-entry encryption type (0 = unencrypted, 1 = encrypted). */
        val encryptionType: Int
    ) : RpfEntry() {
        val dataByteOffset: Long get() = offsetSector.toLong() * RpfConstants.BLOCK_SIZE_BYTES.toLong()
        val isCompressed: Boolean get() = storedSize > 0L
        val effectiveOnDiskSize: Long get() = if (storedSize > 0L) storedSize else uncompressedSize
        val isEntryEncrypted: Boolean get() = encryptionType != 0
        val compressionType: RpfCompressionType
            get() = when {
                isEntryEncrypted -> RpfCompressionType.UNKNOWN
                isCompressed -> RpfCompressionType.DEFLATE_RAW
                else -> RpfCompressionType.NONE
            }
        val isNestedRpf: Boolean get() = name.endsWith(".rpf", ignoreCase = true)
    }

    data class ResourceFileEntry(
        override val index: Int,
        override val nameOffset: Int,
        override val name: String,
        override val parentPath: String,
        override val fullPath: String,
        val storedSize: Long,
        val offsetSector: Int,
        val systemFlags: Int,
        val graphicsFlags: Int,
        val systemSize: Long,
        val graphicsSize: Long,
        val resourceVersion: Int
    ) : RpfEntry() {
        val dataByteOffset: Long get() = offsetSector.toLong() * RpfConstants.BLOCK_SIZE_BYTES.toLong()
        val estimatedUncompressedSize: Long get() = systemSize + graphicsSize
    }
}

data class RpfArchive(
    val archiveName: String,
    val sourceUriString: String,
    val fileSizeBytes: Long,
    val header: RpfHeader,
    val entries: List<RpfEntry>,
    val rootDirectory: RpfEntry.DirectoryEntry?,
    val childrenByPath: Map<String, List<RpfEntry>>,
    val entryByPath: Map<String, RpfEntry>,
    val isNested: Boolean = false,
    val parentArchiveName: String? = null
) {
    val fileCount: Int
        get() = entries.count { it is RpfEntry.BinaryFileEntry || it is RpfEntry.ResourceFileEntry }

    val directoryCount: Int
        get() = entries.count { it is RpfEntry.DirectoryEntry }

    val resourceCount: Int
        get() = entries.count { it is RpfEntry.ResourceFileEntry }

    val binaryCount: Int
        get() = entries.count { it is RpfEntry.BinaryFileEntry }

    val compressedCount: Int
        get() = entries.count { it is RpfEntry.BinaryFileEntry && it.isCompressed }

    val nestedRpfCount: Int
        get() = entries.count { it is RpfEntry.BinaryFileEntry && it.isNestedRpf }

    val encryptedEntryCount: Int
        get() = entries.count { it is RpfEntry.BinaryFileEntry && it.isEntryEncrypted }
}

sealed class ValidationSeverity {
    data object Info : ValidationSeverity()
    data object Warning : ValidationSeverity()
    data object Error : ValidationSeverity()
}

data class ValidationIssue(
    val severity: ValidationSeverity,
    val code: String,
    val message: String,
    val entryPath: String? = null
)

data class ValidationResult(
    val issues: List<ValidationIssue>,
    val checkedEntries: Int,
    val checkedDataBytes: Long,
    val durationMs: Long
) {
    val errorCount: Int get() = issues.count { it.severity is ValidationSeverity.Error }
    val warningCount: Int get() = issues.count { it.severity is ValidationSeverity.Warning }
    val isValid: Boolean get() = errorCount == 0
}

enum class PortProfile(val displayName: String) {
    ANDROID_PORT_2_5("GTA V Android Native Port 2.5 (Detected Layout)"),
    ANDROID_PORT_3_0("GTA V Android Native Port 3.0 (Detected Layout)"),
    ANDROID_PORT_GENERIC("GTA V Android Native Port (Compatible RPF7)"),
    RETAIL_PC_OR_MOD("Standard PC / Mod RPF7 Variant"),
    UNSUPPORTED_FORMAT("Unsupported Archive Variant")
}

data class CompatibilityReport(
    val detectedFormat: String,
    val portProfile: PortProfile,
    val encryptionSummary: String,
    val isReadable: Boolean,
    val isExtractable: Boolean,
    val isEditable: Boolean,
    val supportedOperations: List<String>,
    val unsupportedFeatures: List<String>,
    val warnings: List<String>,
    val validationStatus: String
)

data class RpfOperationProgress(
    val title: String,
    val currentItem: String,
    val completedItems: Int,
    val totalItems: Int,
    val completedBytes: Long,
    val totalBytes: Long,
    val isIndeterminate: Boolean = false
) {
    val fraction: Float
        get() = when {
            isIndeterminate -> 0f
            totalBytes > 0L -> (completedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            totalItems > 0 -> (completedItems.toFloat() / totalItems.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
}

sealed class RpfException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidHeader(message: String) : RpfException(message)
    class UnsupportedEncryption(val encryptionType: RpfEncryptionType, val rawValue: Int) :
        RpfException("Unsupported encryption (${encryptionType.displayName}, 0x${rawValue.toUInt().toString(16).uppercase()}): ${encryptionType.description}")
    class BoundsViolation(message: String) : RpfException(message)
    class DecompressionError(message: String, cause: Throwable? = null) : RpfException(message, cause)
    class EditConflict(message: String) : RpfException(message)
    class ValidationFailed(val result: ValidationResult) :
        RpfException("Validation failed with ${result.errorCount} error(s).")
}
