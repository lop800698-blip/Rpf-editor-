package com.example.rpf.parser

import com.example.rpf.compression.RpfCompressionEngine
import com.example.rpf.encryption.RpfEncryptionDetector
import com.example.rpf.logging.RpfLogger
import com.example.rpf.model.RpfArchive
import com.example.rpf.model.RpfConstants
import com.example.rpf.model.RpfEncryptionType
import com.example.rpf.model.RpfEntry
import com.example.rpf.model.RpfException
import com.example.rpf.model.RpfHeader
import com.example.rpf.reader.RpfDataSource
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Pure Kotlin, UI-independent binary parser for GTA V RPF7 archives.
 * Strictly validates header magic, encryption flags, TOC bounds, name offsets, and directory tree integrity.
 */
object Rpf7Parser {
    private const val TAG = "Rpf7Parser"

    /**
     * Reads and validates only the 16-byte RPF header.
     */
    fun parseHeader(source: RpfDataSource): RpfHeader {
        if (source.size < RpfConstants.HEADER_SIZE_BYTES) {
            throw RpfException.InvalidHeader(
                "File is too small (${source.size} bytes). Valid RPF7 archives require at least 16 bytes."
            )
        }
        val raw = source.readBytes(0L, RpfConstants.HEADER_SIZE_BYTES)
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val magic = bb.int
        val entryCount = bb.int
        val namesLength = bb.int
        val rawEncryption = bb.int

        if (magic == RpfConstants.RPF7_MAGIC_BE) {
            return RpfHeader(
                magic = magic,
                entryCount = Integer.reverseBytes(entryCount),
                namesLength = Integer.reverseBytes(namesLength),
                rawEncryption = Integer.reverseBytes(rawEncryption),
                encryptionType = RpfEncryptionType.fromHeaderValue(Integer.reverseBytes(rawEncryption)),
                isLittleEndian = false
            )
        }

        if (magic != RpfConstants.RPF7_MAGIC_LE) {
            val detected = describeUnsupportedMagic(magic)
            throw RpfException.InvalidHeader(
                "Invalid RPF7 magic (0x${magic.toUInt().toString(16).uppercase().padStart(8, '0')}). $detected"
            )
        }

        val encType = RpfEncryptionType.fromHeaderValue(rawEncryption)
        return RpfHeader(
            magic = magic,
            entryCount = entryCount,
            namesLength = namesLength,
            rawEncryption = rawEncryption,
            encryptionType = encType,
            isLittleEndian = true
        )
    }

    /**
     * Parses a complete RPF7 archive table of contents and directory hierarchy using streaming positional reads.
     * Refuses to guess encryption ciphers when an archive uses AES, NG, or unknown encryption.
     */
    fun parseArchive(
        source: RpfDataSource,
        archiveName: String,
        sourceUriString: String,
        isNested: Boolean = false,
        parentArchiveName: String? = null
    ): RpfArchive {
        RpfLogger.info(TAG, "Opening archive: $archiveName (${source.size} bytes)")
        val header = parseHeader(source)

        val encryptionAssessment = RpfEncryptionDetector.detect(header)
        if (!encryptionAssessment.canParseToc) {
            RpfLogger.warn(TAG, "Unsupported encryption/endianness in $archiveName", encryptionAssessment.reason)
            throw RpfException.UnsupportedEncryption(header.encryptionType, header.rawEncryption)
        }

        // Validate entryCount and namesLength before allocating any buffers
        if (header.entryCount < 0 || header.entryCount > RpfConstants.MAX_ENTRY_COUNT) {
            throw RpfException.InvalidHeader(
                "Invalid entry count (${header.entryCount}). Expected 0..${RpfConstants.MAX_ENTRY_COUNT}."
            )
        }
        if (header.namesLength < 0 || header.namesLength > RpfConstants.MAX_NAMES_TABLE_BYTES) {
            throw RpfException.InvalidHeader(
                "Invalid names table length (${header.namesLength} bytes)."
            )
        }

        val tocBytesLen = header.tocSizeBytes
        val namesEnd = header.namesOffset + header.namesLength.toLong()
        if (namesEnd > source.size) {
            throw RpfException.BoundsViolation(
                "Truncated archive: header requires $namesEnd bytes for TOC & names table, but file size is ${source.size} bytes."
            )
        }

        if (header.entryCount == 0) {
            RpfLogger.warn(TAG, "Archive $archiveName contains 0 entries (empty RPF7).")
            return RpfArchive(
                archiveName = archiveName,
                sourceUriString = sourceUriString,
                fileSizeBytes = source.size,
                header = header,
                entries = emptyList(),
                rootDirectory = null,
                childrenByPath = emptyMap(),
                entryByPath = emptyMap(),
                isNested = isNested,
                parentArchiveName = parentArchiveName
            )
        }

        val namesTable = source.readBytes(header.namesOffset, header.namesLength)
        val tocBytes = source.readBytes(header.tocOffset, tocBytesLen.toInt())
        val tocBuf = ByteBuffer.wrap(tocBytes).order(ByteOrder.LITTLE_ENDIAN)

        // Pass 1: Decode raw entries
        val rawEntries = ArrayList<RawEntry>(header.entryCount)
        for (i in 0 until header.entryCount) {
            val base = i * RpfConstants.ENTRY_SIZE_BYTES
            val y = tocBuf.getInt(base)
            val x = tocBuf.getInt(base + 4)

            if (x == RpfConstants.DIRECTORY_ENTRY_IDENT) {
                val nameOffset = y
                val entriesIndex = tocBuf.getInt(base + 8)
                val entriesCount = tocBuf.getInt(base + 12)
                val name = readNullTerminatedName(namesTable, nameOffset, i)
                rawEntries.add(
                    RawEntry.Dir(
                        index = i,
                        nameOffset = nameOffset,
                        name = name,
                        entriesIndex = entriesIndex,
                        entriesCount = entriesCount
                    )
                )
            } else if ((x and RpfConstants.RESOURCE_ENTRY_FLAG) == 0) {
                val combined = tocBuf.getLong(base)
                val nameOffset = (combined and 0xFFFFL).toInt()
                val storedSize = (combined ushr 16) and 0xFFFFFFL
                val offsetSector = ((combined ushr 40) and 0xFFFFFFL).toInt()
                val uncompressedSize = tocBuf.getInt(base + 8).toLong() and 0xFFFFFFFFL
                val entryEncryption = tocBuf.getInt(base + 12)
                val name = readNullTerminatedName(namesTable, nameOffset, i)
                rawEntries.add(
                    RawEntry.Binary(
                        index = i,
                        nameOffset = nameOffset,
                        name = name,
                        storedSize = storedSize,
                        uncompressedSize = uncompressedSize,
                        offsetSector = offsetSector,
                        encryptionType = entryEncryption
                    )
                )
            } else {
                val nameOffset = y and 0xFFFF
                var storedSize = ((y ushr 16) and 0xFFFF).toLong() or ((x and 0xFF).toLong() shl 16)
                val offsetSector = (x ushr 8) and 0x7FFFFF
                val systemFlags = tocBuf.getInt(base + 8)
                val graphicsFlags = tocBuf.getInt(base + 12)

                // Extended >16MB RSC7 size fallback stored inside the 16-byte resource header
                if (storedSize == 0xFFFFFFL) {
                    val dataPos = offsetSector.toLong() * RpfConstants.BLOCK_SIZE_BYTES.toLong()
                    if (dataPos >= 0L && dataPos + 16L <= source.size) {
                        val rscHdr = source.readBytes(dataPos, 16)
                        storedSize = (rscHdr[7].toLong() and 0xFFL) or
                            ((rscHdr[14].toLong() and 0xFFL) shl 8) or
                            ((rscHdr[5].toLong() and 0xFFL) shl 16)
                    }
                }

                val name = readNullTerminatedName(namesTable, nameOffset, i)
                rawEntries.add(
                    RawEntry.Resource(
                        index = i,
                        nameOffset = nameOffset,
                        name = name,
                        storedSize = storedSize,
                        offsetSector = offsetSector,
                        systemFlags = systemFlags,
                        graphicsFlags = graphicsFlags
                    )
                )
            }
        }

        // Pass 2: Build directory tree with cycle detection & strict range checks
        val firstRaw = rawEntries[0]
        if (firstRaw !is RawEntry.Dir) {
            throw RpfException.InvalidHeader(
                "Root entry (index 0) must be a directory entry (0x7FFFFF00), found ${firstRaw.javaClass.simpleName}."
            )
        }

        val resolvedEntries = arrayOfNulls<RpfEntry>(rawEntries.size)
        val childrenByPath = LinkedHashMap<String, MutableList<RpfEntry>>()
        val entryByPath = LinkedHashMap<String, RpfEntry>()
        val visitedDirs = BooleanArray(rawEntries.size)

        fun buildDirectory(rawDir: RawEntry.Dir, parentPath: String, fullPath: String) {
            if (visitedDirs[rawDir.index]) {
                throw RpfException.InvalidHeader(
                    "Directory cycle detected at entry index ${rawDir.index} ('$fullPath')."
                )
            }
            visitedDirs[rawDir.index] = true

            val dirEntry = RpfEntry.DirectoryEntry(
                index = rawDir.index,
                nameOffset = rawDir.nameOffset,
                name = rawDir.name,
                parentPath = parentPath,
                fullPath = fullPath,
                entriesIndex = rawDir.entriesIndex,
                entriesCount = rawDir.entriesCount
            )
            resolvedEntries[rawDir.index] = dirEntry
            entryByPath[fullPath] = dirEntry
            val childList = childrenByPath.getOrPut(fullPath) { ArrayList(rawDir.entriesCount.coerceAtLeast(0)) }

            if (rawDir.entriesCount < 0) {
                throw RpfException.InvalidHeader(
                    "Directory '$fullPath' has negative entriesCount (${rawDir.entriesCount})."
                )
            }
            if (rawDir.entriesCount > 0) {
                val start = rawDir.entriesIndex.toLong()
                val end = start + rawDir.entriesCount.toLong()
                if (start < 0L || end > rawEntries.size.toLong()) {
                    throw RpfException.BoundsViolation(
                        "Directory '$fullPath' child range [$start..$end) exceeds entryCount (${rawEntries.size})."
                    )
                }
                for (childIdx in rawDir.entriesIndex until (rawDir.entriesIndex + rawDir.entriesCount)) {
                    val childRaw = rawEntries[childIdx]
                    val safeName = childRaw.name.ifEmpty { "entry_$childIdx" }
                    val childFullPath = if (fullPath.isEmpty()) safeName else "$fullPath/$safeName"
                    when (childRaw) {
                        is RawEntry.Dir -> {
                            buildDirectory(childRaw, fullPath, childFullPath)
                            resolvedEntries[childIdx]?.let { childList.add(it) }
                        }
                        is RawEntry.Binary -> {
                            val binEntry = RpfEntry.BinaryFileEntry(
                                index = childRaw.index,
                                nameOffset = childRaw.nameOffset,
                                name = safeName,
                                parentPath = fullPath,
                                fullPath = childFullPath,
                                storedSize = childRaw.storedSize,
                                uncompressedSize = childRaw.uncompressedSize,
                                offsetSector = childRaw.offsetSector,
                                encryptionType = childRaw.encryptionType
                            )
                            resolvedEntries[childIdx] = binEntry
                            entryByPath[childFullPath] = binEntry
                            childList.add(binEntry)
                        }
                        is RawEntry.Resource -> {
                            val sysSize = RpfCompressionEngine.getResourceSizeFromFlags(childRaw.systemFlags)
                            val gfxSize = RpfCompressionEngine.getResourceSizeFromFlags(childRaw.graphicsFlags)
                            val resVersion = RpfCompressionEngine.getResourceVersionFromFlags(
                                childRaw.systemFlags,
                                childRaw.graphicsFlags
                            )
                            val resEntry = RpfEntry.ResourceFileEntry(
                                index = childRaw.index,
                                nameOffset = childRaw.nameOffset,
                                name = safeName,
                                parentPath = fullPath,
                                fullPath = childFullPath,
                                storedSize = childRaw.storedSize,
                                offsetSector = childRaw.offsetSector,
                                systemFlags = childRaw.systemFlags,
                                graphicsFlags = childRaw.graphicsFlags,
                                systemSize = sysSize,
                                graphicsSize = gfxSize,
                                resourceVersion = resVersion
                            )
                            resolvedEntries[childIdx] = resEntry
                            entryByPath[childFullPath] = resEntry
                            childList.add(resEntry)
                        }
                    }
                }
            }
        }

        buildDirectory(firstRaw, parentPath = "", fullPath = "")

        val finalEntries = ArrayList<RpfEntry>(rawEntries.size)
        for (i in rawEntries.indices) {
            val e = resolvedEntries[i]
            if (e != null) {
                finalEntries.add(e)
            } else {
                // Keep orphan entries visible rather than silently dropping data
                val raw = rawEntries[i]
                val orphanName = raw.name.ifEmpty { "orphan_$i" }
                val orphanPath = "__orphan__/$orphanName"
                val orphanEntry = when (raw) {
                    is RawEntry.Dir -> RpfEntry.DirectoryEntry(i, raw.nameOffset, orphanName, "__orphan__", orphanPath, raw.entriesIndex, raw.entriesCount)
                    is RawEntry.Binary -> RpfEntry.BinaryFileEntry(i, raw.nameOffset, orphanName, "__orphan__", orphanPath, raw.storedSize, raw.uncompressedSize, raw.offsetSector, raw.encryptionType)
                    is RawEntry.Resource -> RpfEntry.ResourceFileEntry(
                        i, raw.nameOffset, orphanName, "__orphan__", orphanPath, raw.storedSize, raw.offsetSector,
                        raw.systemFlags, raw.graphicsFlags,
                        RpfCompressionEngine.getResourceSizeFromFlags(raw.systemFlags),
                        RpfCompressionEngine.getResourceSizeFromFlags(raw.graphicsFlags),
                        RpfCompressionEngine.getResourceVersionFromFlags(raw.systemFlags, raw.graphicsFlags)
                    )
                }
                finalEntries.add(orphanEntry)
                RpfLogger.warn(TAG, "Unreferenced orphan entry detected at index $i: $orphanName")
            }
        }

        val rootDir = resolvedEntries[0] as? RpfEntry.DirectoryEntry
        RpfLogger.info(
            TAG,
            "Parsed $archiveName: ${finalEntries.size} entries (${header.encryptionType.displayName})"
        )

        return RpfArchive(
            archiveName = archiveName,
            sourceUriString = sourceUriString,
            fileSizeBytes = source.size,
            header = header,
            entries = finalEntries,
            rootDirectory = rootDir,
            childrenByPath = childrenByPath,
            entryByPath = entryByPath,
            isNested = isNested,
            parentArchiveName = parentArchiveName
        )
    }

    private fun readNullTerminatedName(namesTable: ByteArray, offset: Int, entryIndex: Int): String {
        if (offset < 0 || offset >= namesTable.size) {
            throw RpfException.BoundsViolation(
                "Entry $entryIndex nameOffset ($offset) is outside names table (${namesTable.size} bytes)."
            )
        }
        var end = offset
        while (end < namesTable.size && namesTable[end].toInt() != 0) {
            end++
        }
        return String(namesTable, offset, end - offset, StandardCharsets.UTF_8)
    }

    private fun describeUnsupportedMagic(magic: Int): String = when (magic) {
        RpfConstants.RPF0_MAGIC_LE -> "Detected RPF0 archive (not supported; RPF7 required)."
        RpfConstants.RPF2_MAGIC_LE -> "Detected RPF2 archive (GTA IV format; RPF7 required)."
        RpfConstants.RPF3_MAGIC_LE -> "Detected RPF3 archive (not supported; RPF7 required)."
        RpfConstants.RPF4_MAGIC_LE -> "Detected RPF4 archive (not supported; RPF7 required)."
        RpfConstants.RPF6_MAGIC_LE -> "Detected RPF6 archive (RDR format; RPF7 required)."
        RpfConstants.RPF8_MAGIC_LE -> "Detected RPF8 archive (RDR2 format; RPF7 required)."
        else -> "File does not appear to be a GTA V RPF7 archive."
    }

    private sealed class RawEntry {
        abstract val index: Int
        abstract val nameOffset: Int
        abstract val name: String

        data class Dir(
            override val index: Int,
            override val nameOffset: Int,
            override val name: String,
            val entriesIndex: Int,
            val entriesCount: Int
        ) : RawEntry()

        data class Binary(
            override val index: Int,
            override val nameOffset: Int,
            override val name: String,
            val storedSize: Long,
            val uncompressedSize: Long,
            val offsetSector: Int,
            val encryptionType: Int
        ) : RawEntry()

        data class Resource(
            override val index: Int,
            override val nameOffset: Int,
            override val name: String,
            val storedSize: Long,
            val offsetSector: Int,
            val systemFlags: Int,
            val graphicsFlags: Int
        ) : RawEntry()
    }
}
