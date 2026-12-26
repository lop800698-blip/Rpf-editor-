package com.example.rpf.rebuilder

import com.example.rpf.compression.RpfCompressionEngine
import com.example.rpf.editor.RpfEditorSession
import com.example.rpf.editor.StagedPayload
import com.example.rpf.editor.VirtualNode
import com.example.rpf.logging.RpfLogger
import com.example.rpf.model.RpfConstants
import com.example.rpf.model.RpfEncryptionType
import com.example.rpf.model.RpfException
import com.example.rpf.model.RpfOperationProgress
import com.example.rpf.parser.Rpf7Parser
import com.example.rpf.reader.FileChannelDataSource
import com.example.rpf.reader.RpfDataSource
import com.example.rpf.validation.RpfValidator
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Safe, streaming, sector-aligned RPF7 archive rebuilder.
 * - Preserves unmodified file bytes verbatim (including existing DEFLATE/RSC7 payloads)
 * - Recalculates all TOC offsets, sizes, and directory index ranges
 * - Rebuilds a deduplicated null-terminated UTF-8 names table
 * - Writes to a temporary file and validates structurally before finalizing
 */
object Rpf7Rebuilder {
    private const val TAG = "Rpf7Rebuilder"
    private const val COPY_BUFFER_SIZE = 32 * 1024

    /**
     * Rebuilds a valid RPF7 archive from [originalSource] + staged edits in [session] into [outputFile].
     * Returns the written file length in bytes.
     */
    fun rebuild(
        originalSource: RpfDataSource,
        session: RpfEditorSession,
        outputFile: File,
        preserveCompression: Boolean = true,
        validateAfterRebuild: Boolean = true,
        checkCancelled: () -> Unit = {},
        onProgress: (RpfOperationProgress) -> Unit = {}
    ): Long {
        val header = session.baseArchive.header
        if (!header.encryptionType.isEditable) {
            throw RpfException.UnsupportedEncryption(header.encryptionType, header.rawEncryption)
        }

        val virtualRoot = session.buildVirtualTree()
        val tempFile = File(outputFile.parentFile ?: outputFile.absoluteFile.parentFile, "${outputFile.name}.tmp")
        if (tempFile.exists()) tempFile.delete()

        RpfLogger.info(TAG, "Starting rebuild -> ${outputFile.name} (${session.pendingCount} staged edit(s))")

        try {
            // 1. Flatten tree in BFS order so every directory's children are contiguous in the TOC
            val flatEntries = ArrayList<FlatEntry>()
            val queue = ArrayDeque<VirtualNode.Folder>()
            val nameOffsets = LinkedHashMap<String, Int>()
            val namesStream = ByteArrayOutputStream()

            fun internName(name: String): Int {
                return nameOffsets.getOrPut(name) {
                    val offset = namesStream.size()
                    namesStream.write(name.toByteArray(StandardCharsets.UTF_8))
                    namesStream.write(0)
                    offset
                }
            }

            // Guarantee offset 0 is always "" (empty root directory name)
            internName("")

            // Index 0 = root directory
            val rootFlat = FlatEntry.Dir(
                index = 0,
                nameOffset = internName(""),
                node = virtualRoot,
                firstChildIndex = 0,
                childCount = 0
            )
            flatEntries.add(rootFlat)
            queue.add(virtualRoot)

            while (queue.isNotEmpty()) {
                checkCancelled()
                val parentFolder = queue.removeFirst()
                val parentFlatIndex = flatEntries.indexOfFirst { it is FlatEntry.Dir && it.node === parentFolder }
                val sortedChildren = parentFolder.children.sortedWith(
                    compareBy<VirtualNode> { it !is VirtualNode.Folder }.thenBy { it.name.lowercase() }
                )
                val firstIdx = flatEntries.size
                for (child in sortedChildren) {
                    val idx = flatEntries.size
                    val nameOff = internName(child.name)
                    when (child) {
                        is VirtualNode.Folder -> {
                            flatEntries.add(FlatEntry.Dir(idx, nameOff, child, 0, 0))
                            queue.add(child)
                        }
                        is VirtualNode.ExistingBinary -> {
                            flatEntries.add(FlatEntry.Binary(idx, nameOff, child))
                        }
                        is VirtualNode.ExistingResource -> {
                            flatEntries.add(FlatEntry.Resource(idx, nameOff, child))
                        }
                        is VirtualNode.NewFile -> {
                            flatEntries.add(FlatEntry.AddedFile(idx, nameOff, child))
                        }
                    }
                }
                val parentFlat = flatEntries[parentFlatIndex] as FlatEntry.Dir
                parentFlat.firstChildIndex = if (sortedChildren.isEmpty()) 0 else firstIdx
                parentFlat.childCount = sortedChildren.size
            }

            val entryCount = flatEntries.size
            val namesBytes = namesStream.toByteArray()
            val namesLength = namesBytes.size
            val tocOffset = RpfConstants.HEADER_SIZE_BYTES.toLong()
            val tocSize = entryCount.toLong() * RpfConstants.ENTRY_SIZE_BYTES.toLong()
            val headerEndRaw = tocOffset + tocSize + namesLength.toLong()
            val dataStart = alignUp512(headerEndRaw)

            val fileEntriesCount = flatEntries.count { it !is FlatEntry.Dir }
            var completedFiles = 0

            RandomAccessFile(tempFile, "rw").use { raf ->
                // Reserve space for header + TOC + names + padding up to 512-byte boundary
                raf.setLength(dataStart)
                raf.seek(dataStart)

                // 2. Write file payloads sequentially aligned to 512-byte sectors
                val tocBuffer = ByteBuffer.allocate(tocSize.toInt()).order(ByteOrder.LITTLE_ENDIAN)

                for (entry in flatEntries) {
                    checkCancelled()
                    val basePos = entry.index * RpfConstants.ENTRY_SIZE_BYTES
                    when (entry) {
                        is FlatEntry.Dir -> {
                            tocBuffer.putInt(basePos, entry.nameOffset)
                            tocBuffer.putInt(basePos + 4, RpfConstants.DIRECTORY_ENTRY_IDENT)
                            tocBuffer.putInt(basePos + 8, entry.firstChildIndex)
                            tocBuffer.putInt(basePos + 12, entry.childCount)
                        }

                        is FlatEntry.Binary -> {
                            val currentPos = raf.filePointer
                            val sectorLong = currentPos / RpfConstants.BLOCK_SIZE_BYTES
                            if (sectorLong > 0xFFFFFFL) {
                                throw RpfException.BoundsViolation(
                                    "Archive exceeds RPF7 24-bit sector offset limit (~8 GiB) at '${entry.node.fullPath}'."
                                )
                            }
                            val sector = sectorLong.toInt()
                            val replacement = entry.node.replacement
                            val storedSize: Long
                            val uncompressedSize: Long
                            val entryEnc: Int

                            if (replacement == null) {
                                // Preserve unmodified raw payload bytes verbatim
                                val orig = entry.node.originalEntry
                                val rawLen = orig.effectiveOnDiskSize
                                onProgress(
                                    RpfOperationProgress(
                                        title = "Rebuilding RPF7",
                                        currentItem = "Preserving ${entry.node.name}",
                                        completedItems = completedFiles,
                                        totalItems = fileEntriesCount,
                                        completedBytes = raf.filePointer,
                                        totalBytes = 0L,
                                        isIndeterminate = true
                                    )
                                )
                                copyRawToRaf(originalSource, orig.dataByteOffset, rawLen, raf, checkCancelled)
                                storedSize = orig.storedSize
                                uncompressedSize = orig.uncompressedSize
                                entryEnc = orig.encryptionType
                            } else {
                                onProgress(
                                    RpfOperationProgress(
                                        title = "Rebuilding RPF7",
                                        currentItem = "Replacing ${entry.node.name}",
                                        completedItems = completedFiles,
                                        totalItems = fileEntriesCount,
                                        completedBytes = raf.filePointer,
                                        totalBytes = 0L,
                                        isIndeterminate = true
                                    )
                                )
                                val wantCompress = if (preserveCompression) {
                                    entry.node.originalEntry.isCompressed && !entry.node.originalEntry.isEntryEncrypted
                                } else {
                                    replacement.shouldCompress
                                }
                                val writtenInfo = writeStagedPayload(replacement, wantCompress, raf, checkCancelled)
                                storedSize = writtenInfo.storedSize
                                uncompressedSize = writtenInfo.uncompressedSize
                                entryEnc = 0
                            }

                            if (storedSize > 0xFFFFFFL) {
                                throw RpfException.BoundsViolation(
                                    "Compressed payload for '${entry.node.fullPath}' exceeds 16 MiB RPF7 24-bit field. Store uncompressed instead."
                                )
                            }

                            val packed = (entry.nameOffset.toLong() and 0xFFFFL) or
                                ((storedSize and 0xFFFFFFL) shl 16) or
                                ((sector.toLong() and 0xFFFFFFL) shl 40)
                            tocBuffer.putLong(basePos, packed)
                            tocBuffer.putInt(basePos + 8, uncompressedSize.toInt())
                            tocBuffer.putInt(basePos + 12, entryEnc)

                            padTo512(raf)
                            completedFiles++
                        }

                        is FlatEntry.Resource -> {
                            val currentPos = raf.filePointer
                            val sectorLong = currentPos / RpfConstants.BLOCK_SIZE_BYTES
                            if (sectorLong > 0x7FFFFFL) {
                                throw RpfException.BoundsViolation(
                                    "Archive exceeds RPF7 resource 23-bit sector offset limit (~4 GiB) at '${entry.node.fullPath}'."
                                )
                            }
                            val sector = sectorLong.toInt()
                            val orig = entry.node.originalEntry
                            val replacement = entry.node.replacement
                            var sysFlags = orig.systemFlags
                            var gfxFlags = orig.graphicsFlags
                            val storedSize: Long

                            onProgress(
                                RpfOperationProgress(
                                    title = "Rebuilding RPF7",
                                    currentItem = entry.node.name,
                                    completedItems = completedFiles,
                                    totalItems = fileEntriesCount,
                                    completedBytes = raf.filePointer,
                                    totalBytes = 0L,
                                    isIndeterminate = true
                                )
                            )

                            if (replacement == null) {
                                copyRawToRaf(originalSource, orig.dataByteOffset, orig.storedSize, raf, checkCancelled)
                                storedSize = orig.storedSize
                            } else {
                                // Validate standalone RSC7 header if replacing a resource entry
                                val bytesLen = replacement.sizeBytes()
                                replacement.openStream().use { input ->
                                    if (bytesLen >= 16L) {
                                        val hdrBytes = ByteArray(16)
                                        val read = input.read(hdrBytes)
                                        val bb = ByteBuffer.wrap(hdrBytes).order(ByteOrder.LITTLE_ENDIAN)
                                        if (read == 16 && bb.int == RpfConstants.RSC7_MAGIC_LE) {
                                            bb.int // version
                                            sysFlags = bb.int
                                            gfxFlags = bb.int
                                        }
                                        raf.write(hdrBytes, 0, read.coerceAtLeast(0))
                                    }
                                    val buf = ByteArray(COPY_BUFFER_SIZE)
                                    while (true) {
                                        checkCancelled()
                                        val r = input.read(buf)
                                        if (r <= 0) break
                                        raf.write(buf, 0, r)
                                    }
                                }
                                storedSize = raf.filePointer - currentPos
                            }

                            val y = (entry.nameOffset and 0xFFFF) or (((storedSize and 0xFFFFL).toInt()) shl 16)
                            val x = RpfConstants.RESOURCE_ENTRY_FLAG or
                                ((sector and 0x7FFFFF) shl 8) or
                                (((storedSize ushr 16) and 0xFFL).toInt())
                            tocBuffer.putInt(basePos, y)
                            tocBuffer.putInt(basePos + 4, x)
                            tocBuffer.putInt(basePos + 8, sysFlags)
                            tocBuffer.putInt(basePos + 12, gfxFlags)

                            padTo512(raf)
                            completedFiles++
                        }

                        is FlatEntry.AddedFile -> {
                            val currentPos = raf.filePointer
                            val sectorLong = currentPos / RpfConstants.BLOCK_SIZE_BYTES
                            if (sectorLong > 0xFFFFFFL) {
                                throw RpfException.BoundsViolation(
                                    "Archive exceeds RPF7 24-bit sector offset limit (~8 GiB) at '${entry.node.fullPath}'."
                                )
                            }
                            val sector = sectorLong.toInt()
                            onProgress(
                                RpfOperationProgress(
                                    title = "Rebuilding RPF7",
                                    currentItem = "Adding ${entry.node.name}",
                                    completedItems = completedFiles,
                                    totalItems = fileEntriesCount,
                                    completedBytes = raf.filePointer,
                                    totalBytes = 0L,
                                    isIndeterminate = true
                                )
                            )
                            val writtenInfo = writeStagedPayload(
                                entry.node.payload,
                                entry.node.payload.shouldCompress,
                                raf,
                                checkCancelled
                            )
                            if (writtenInfo.storedSize > 0xFFFFFFL) {
                                throw RpfException.BoundsViolation(
                                    "Compressed payload for '${entry.node.fullPath}' exceeds 16 MiB RPF7 limit."
                                )
                            }
                            val packed = (entry.nameOffset.toLong() and 0xFFFFL) or
                                ((writtenInfo.storedSize and 0xFFFFFFL) shl 16) or
                                ((sector.toLong() and 0xFFFFFFL) shl 40)
                            tocBuffer.putLong(basePos, packed)
                            tocBuffer.putInt(basePos + 8, writtenInfo.uncompressedSize.toInt())
                            tocBuffer.putInt(basePos + 12, 0)

                            padTo512(raf)
                            completedFiles++
                        }
                    }
                }

                // 3. Write header + TOC + names table
                val hdrBuf = ByteBuffer.allocate(RpfConstants.HEADER_SIZE_BYTES)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(RpfConstants.RPF7_MAGIC_LE)
                    .putInt(entryCount)
                    .putInt(namesLength)
                    .putInt(header.rawEncryption)
                    .array()

                raf.seek(0L)
                raf.write(hdrBuf)
                raf.write(tocBuffer.array())
                raf.write(namesBytes)
            }

            // 4. Optional full structural re-parse & integrity validation before committing
            if (validateAfterRebuild) {
                onProgress(
                    RpfOperationProgress(
                        title = "Validating Rebuilt Archive",
                        currentItem = outputFile.name,
                        completedItems = fileEntriesCount,
                        totalItems = fileEntriesCount,
                        completedBytes = tempFile.length(),
                        totalBytes = tempFile.length()
                    )
                )
                FileChannelDataSource(tempFile).use { verifySource ->
                    val parsed = Rpf7Parser.parseArchive(
                        source = verifySource,
                        archiveName = outputFile.name,
                        sourceUriString = outputFile.toURI().toString()
                    )
                    val validation = RpfValidator.validate(parsed, verifySource, deepCheckCompression = true, checkCancelled = checkCancelled)
                    if (!validation.isValid) {
                        tempFile.delete()
                        throw RpfException.ValidationFailed(validation)
                    }
                }
            }

            if (outputFile.exists()) outputFile.delete()
            if (!tempFile.renameTo(outputFile)) {
                tempFile.copyTo(outputFile, overwrite = true)
                tempFile.delete()
            }

            val finalSize = outputFile.length()
            RpfLogger.info(TAG, "Rebuild succeeded: ${outputFile.name} ($finalSize bytes, $entryCount entries)")
            return finalSize
        } catch (t: Throwable) {
            runCatching { tempFile.delete() }
            RpfLogger.error(TAG, "Rebuild failed/cancelled for ${outputFile.name}", t)
            throw t
        }
    }

    /**
     * Generates a valid minimal empty RPF7 archive (root directory only, sector-aligned).
     */
    fun createEmptyArchive(
        outputFile: File,
        encryptionType: RpfEncryptionType = RpfEncryptionType.OPEN
    ): Long {
        val header = ByteBuffer.allocate(RpfConstants.HEADER_SIZE_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(RpfConstants.RPF7_MAGIC_LE)
            .putInt(1) // root dir entry
            .putInt(1) // single "\0" root name
            .putInt(encryptionType.rawId)
            .array()

        val rootEntry = ByteBuffer.allocate(RpfConstants.ENTRY_SIZE_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0) // nameOffset = 0 ("")
            .putInt(RpfConstants.DIRECTORY_ENTRY_IDENT)
            .putInt(0) // entriesIndex
            .putInt(0) // entriesCount
            .array()

        val names = byteArrayOf(0)
        val totalHeader = alignUp512((header.size + rootEntry.size + names.size).toLong())
        RandomAccessFile(outputFile, "rw").use { raf ->
            raf.setLength(totalHeader)
            raf.seek(0L)
            raf.write(header)
            raf.write(rootEntry)
            raf.write(names)
        }
        RpfLogger.info(TAG, "Created empty RPF7 archive: ${outputFile.name} ($totalHeader bytes)")
        return totalHeader
    }

    private fun writeStagedPayload(
        payload: StagedPayload,
        compress: Boolean,
        raf: RandomAccessFile,
        checkCancelled: () -> Unit
    ): WrittenInfo {
        val uncompressedSize = payload.sizeBytes()
        if (!compress || uncompressedSize == 0L) {
            payload.openStream().use { input ->
                val buf = ByteArray(COPY_BUFFER_SIZE)
                while (true) {
                    checkCancelled()
                    val r = input.read(buf)
                    if (r <= 0) break
                    raf.write(buf, 0, r)
                }
            }
            return WrittenInfo(storedSize = 0L, uncompressedSize = uncompressedSize)
        }

        val startPos = raf.filePointer
        val os = object : java.io.OutputStream() {
            override fun write(b: Int) {
                raf.write(b)
            }
            override fun write(b: ByteArray, off: Int, len: Int) {
                raf.write(b, off, len)
            }
        }
        val compressedSize = payload.openStream().use { input ->
            RpfCompressionEngine.compressDeflateRawStream(input, os, checkCancelled = checkCancelled)
        }
        // Only keep compressed representation if it is strictly smaller and fits in 24-bit storedSize
        if (compressedSize >= uncompressedSize || compressedSize > 0xFFFFFFL) {
            raf.seek(startPos)
            payload.openStream().use { input ->
                val buf = ByteArray(COPY_BUFFER_SIZE)
                while (true) {
                    checkCancelled()
                    val r = input.read(buf)
                    if (r <= 0) break
                    raf.write(buf, 0, r)
                }
            }
            raf.setLength(raf.filePointer)
            return WrittenInfo(storedSize = 0L, uncompressedSize = uncompressedSize)
        }
        return WrittenInfo(storedSize = compressedSize, uncompressedSize = uncompressedSize)
    }

    private fun copyRawToRaf(
        source: RpfDataSource,
        offset: Long,
        length: Long,
        raf: RandomAccessFile,
        checkCancelled: () -> Unit
    ) {
        val buf = ByteArray(COPY_BUFFER_SIZE)
        var pos = offset
        var remaining = length
        while (remaining > 0L) {
            checkCancelled()
            val chunk = minOf(buf.size.toLong(), remaining).toInt()
            source.readExact(pos, buf, 0, chunk)
            raf.write(buf, 0, chunk)
            pos += chunk
            remaining -= chunk
        }
    }

    private fun alignUp512(value: Long): Long {
        val rem = value % RpfConstants.BLOCK_SIZE_BYTES
        return if (rem == 0L) value else value + (RpfConstants.BLOCK_SIZE_BYTES - rem)
    }

    private fun padTo512(raf: RandomAccessFile) {
        val cur = raf.filePointer
        val aligned = alignUp512(cur)
        val pad = (aligned - cur).toInt()
        if (pad > 0) {
            raf.write(ByteArray(pad))
        }
    }

    private data class WrittenInfo(val storedSize: Long, val uncompressedSize: Long)

    private sealed class FlatEntry {
        abstract val index: Int
        abstract val nameOffset: Int

        class Dir(
            override val index: Int,
            override val nameOffset: Int,
            val node: VirtualNode.Folder,
            var firstChildIndex: Int,
            var childCount: Int
        ) : FlatEntry()

        class Binary(
            override val index: Int,
            override val nameOffset: Int,
            val node: VirtualNode.ExistingBinary
        ) : FlatEntry()

        class Resource(
            override val index: Int,
            override val nameOffset: Int,
            val node: VirtualNode.ExistingResource
        ) : FlatEntry()

        class AddedFile(
            override val index: Int,
            override val nameOffset: Int,
            val node: VirtualNode.NewFile
        ) : FlatEntry()
    }
}
