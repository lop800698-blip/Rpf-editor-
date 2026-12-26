package com.example.rpf.extraction

import com.example.rpf.compression.RpfCompressionEngine
import com.example.rpf.logging.RpfLogger
import com.example.rpf.model.RpfConstants
import com.example.rpf.model.RpfEntry
import com.example.rpf.model.RpfException
import com.example.rpf.model.RpfOperationProgress
import com.example.rpf.reader.RpfDataSource
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Streaming extraction engine with path traversal sanitization, bounded RAM buffers,
 * progress reporting, cancellation support, and safe text/hex slicing.
 */
object RpfExtractor {
    private const val TAG = "RpfExtractor"
    private const val COPY_BUFFER_SIZE = 32 * 1024

    /**
     * Sanitizes archive entry names/paths to prevent Zip-Slip / path traversal outside target directories.
     */
    fun sanitizeRelativePath(rawPath: String): String {
        val segments = rawPath.replace('\\', '/')
            .split('/')
            .filter { it.isNotBlank() && it != "." && it != ".." }
            .map { seg -> seg.replace(Regex("[^a-zA-Z0-9._()\\- ]"), "_") }
        if (segments.isEmpty()) return "unnamed_entry"
        return segments.joinToString("/")
    }

    /**
     * Extracts a single file entry directly to [output].
     * For compressed binary entries, transparently decompresses raw DEFLATE (with ZLIB fallback).
     * For RSC7 resource entries, writes the standalone 16-byte RSC7 header if missing followed by payload.
     */
    fun extractEntryToStream(
        source: RpfDataSource,
        entry: RpfEntry,
        output: OutputStream,
        checkCancelled: () -> Unit = {},
        onBytesWritten: (Long) -> Unit = {}
    ): Long {
        checkCancelled()
        return when (entry) {
            is RpfEntry.DirectoryEntry -> throw RpfException.EditConflict("Cannot stream a directory entry as a file.")
            is RpfEntry.BinaryFileEntry -> {
                val start = entry.dataByteOffset
                val rawLen = entry.effectiveOnDiskSize
                if (rawLen == 0L) return 0L
                if (start < 0L || start > source.size - rawLen) {
                    throw RpfException.BoundsViolation(
                        "Entry '${entry.fullPath}' data [$start..${start + rawLen}) exceeds archive size (${source.size})."
                    )
                }

                if (!entry.isCompressed || entry.isEntryEncrypted) {
                    // Raw streaming copy (supports multi-GB files with constant 32 KiB RAM)
                    return copyRange(source, start, rawLen, output, checkCancelled, onBytesWritten)
                }

                // Compressed binary entry: probe first 2 bytes to select ZLIB vs raw DEFLATE
                val probe = source.readBytes(start, minOf(2L, rawLen).toInt())
                val looksZlib = RpfCompressionEngine.looksLikeZlibHeader(probe)
                val maxOut = maxOf(entry.uncompressedSize + 65_536L, rawLen * 20L, 64L * 1024L * 1024L)
                val sliceStream = source.openSliceStream(start, rawLen)
                val written = try {
                    RpfCompressionEngine.decompressToStream(
                        compressedInput = sliceStream,
                        output = output,
                        maxOutputBytes = maxOut,
                        nowrap = !looksZlib,
                        checkCancelled = checkCancelled
                    )
                } catch (e: RpfException.DecompressionError) {
                    // Fallback attempt if heuristic guessed wrong wrapper
                    RpfLogger.warn(TAG, "Retrying alternate compression wrapper for ${entry.fullPath}")
                    val retryStream = source.openSliceStream(start, rawLen)
                    RpfCompressionEngine.decompressToStream(
                        compressedInput = retryStream,
                        output = output,
                        maxOutputBytes = maxOut,
                        nowrap = looksZlib,
                        checkCancelled = checkCancelled
                    )
                }
                onBytesWritten(written)
                written
            }

            is RpfEntry.ResourceFileEntry -> {
                val start = entry.dataByteOffset
                val len = entry.storedSize
                if (len < 0L || start < 0L || start > source.size - len) {
                    throw RpfException.BoundsViolation(
                        "Resource '${entry.fullPath}' data [$start..${start + len}) exceeds archive size (${source.size})."
                    )
                }
                var total = 0L
                val hasStandaloneHeader = if (len >= 4L) {
                    val magicBytes = source.readBytes(start, 4)
                    val m = ByteBuffer.wrap(magicBytes).order(ByteOrder.LITTLE_ENDIAN).int
                    m == RpfConstants.RSC7_MAGIC_LE
                } else false

                if (!hasStandaloneHeader) {
                    val hdr = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(RpfConstants.RSC7_MAGIC_LE)
                        .putInt(entry.resourceVersion)
                        .putInt(entry.systemFlags)
                        .putInt(entry.graphicsFlags)
                        .array()
                    output.write(hdr)
                    total += hdr.size
                    onBytesWritten(hdr.size.toLong())
                }
                if (len > 0L) {
                    total += copyRange(source, start, len, output, checkCancelled, onBytesWritten)
                }
                total
            }
        }
    }

    /**
     * Reads an entry completely into memory (only for small files or unit tests, capped at [maxBytes]).
     */
    fun extractEntryToBytes(
        source: RpfDataSource,
        entry: RpfEntry,
        maxBytes: Long = 32L * 1024L * 1024L
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        extractEntryToStream(source, entry, baos)
        if (baos.size().toLong() > maxBytes) {
            throw RpfException.BoundsViolation("Entry exceeds in-memory extraction cap ($maxBytes bytes).")
        }
        return baos.toByteArray()
    }

    /**
     * Safely previews text content (truncated to [maxBytes]) without blowing RAM on huge files.
     */
    fun previewText(
        source: RpfDataSource,
        entry: RpfEntry,
        maxBytes: Int = RpfConstants.MAX_UNCOMPRESSED_PREVIEW_BYTES
    ): Pair<String, Boolean> {
        return when (entry) {
            is RpfEntry.BinaryFileEntry -> {
                if (entry.isEntryEncrypted) {
                    return Pair("Entry is flagged encrypted; cannot safely decode as text.", false)
                }
                if (!entry.isCompressed) {
                    val toRead = minOf(entry.effectiveOnDiskSize, maxBytes.toLong()).toInt()
                    val bytes = source.readBytes(entry.dataByteOffset, toRead)
                    val truncated = entry.effectiveOnDiskSize > maxBytes.toLong()
                    Pair(String(bytes, StandardCharsets.UTF_8), truncated)
                } else {
                    if (entry.uncompressedSize > 16L * 1024L * 1024L) {
                        return Pair(
                            "Compressed file decompresses to ${entry.uncompressedSize} bytes (> 16 MiB). Extract it to inspect the full text.",
                            true
                        )
                    }
                    val raw = source.readBytes(entry.dataByteOffset, entry.effectiveOnDiskSize.toInt())
                    val decompressed = RpfCompressionEngine.decompressStream(
                        raw,
                        maxOutputBytes = 16L * 1024L * 1024L,
                        expectedOutputBytes = entry.uncompressedSize
                    )
                    val truncated = decompressed.size > maxBytes
                    val slice = if (truncated) decompressed.copyOf(maxBytes) else decompressed
                    Pair(String(slice, StandardCharsets.UTF_8), truncated)
                }
            }
            is RpfEntry.ResourceFileEntry -> {
                Pair("RSC7 binary resource (v${entry.resourceVersion}). Use Hex Viewer to inspect raw bytes.", false)
            }
            is RpfEntry.DirectoryEntry -> Pair("Directory entry has no file content.", false)
        }
    }

    /**
     * Reads a bounded slice of raw on-disk archive bytes for the streaming hex viewer.
     */
    fun readHexSlice(
        source: RpfDataSource,
        entry: RpfEntry,
        relativeOffset: Long,
        length: Int
    ): Pair<ByteArray, Long> {
        val (baseOffset, totalSize) = when (entry) {
            is RpfEntry.BinaryFileEntry -> entry.dataByteOffset to entry.effectiveOnDiskSize
            is RpfEntry.ResourceFileEntry -> entry.dataByteOffset to entry.storedSize
            is RpfEntry.DirectoryEntry -> return Pair(ByteArray(0), 0L)
        }
        if (relativeOffset < 0L || relativeOffset >= totalSize) {
            return Pair(ByteArray(0), totalSize)
        }
        val safeLen = minOf(length.toLong(), totalSize - relativeOffset).toInt()
        val data = source.readBytes(baseOffset + relativeOffset, safeLen)
        return Pair(data, totalSize)
    }

    /**
     * Extracts multiple entries via a callback factory that creates an [OutputStream] for each sanitized relative path.
     */
    fun extractBatch(
        source: RpfDataSource,
        entries: List<RpfEntry>,
        createOutputStream: (relativePath: String) -> OutputStream,
        checkCancelled: () -> Unit = {},
        onProgress: (RpfOperationProgress) -> Unit = {}
    ): Int {
        val fileEntries = entries.filter { it !is RpfEntry.DirectoryEntry }
        val totalBytes = fileEntries.sumOf {
            when (it) {
                is RpfEntry.BinaryFileEntry -> it.uncompressedSize.coerceAtLeast(it.effectiveOnDiskSize)
                is RpfEntry.ResourceFileEntry -> it.storedSize + 16L
                is RpfEntry.DirectoryEntry -> 0L
            }
        }
        var completedBytes = 0L
        var extractedCount = 0

        for ((idx, entry) in fileEntries.withIndex()) {
            checkCancelled()
            val safePath = sanitizeRelativePath(entry.fullPath)
            onProgress(
                RpfOperationProgress(
                    title = "Extracting Files",
                    currentItem = safePath,
                    completedItems = idx,
                    totalItems = fileEntries.size,
                    completedBytes = completedBytes,
                    totalBytes = totalBytes
                )
            )
            createOutputStream(safePath).use { os ->
                extractEntryToStream(
                    source = source,
                    entry = entry,
                    output = os,
                    checkCancelled = checkCancelled,
                    onBytesWritten = { delta ->
                        completedBytes += delta
                    }
                )
            }
            extractedCount++
        }
        onProgress(
            RpfOperationProgress(
                title = "Extraction Complete",
                currentItem = "$extractedCount file(s) extracted",
                completedItems = fileEntries.size,
                totalItems = fileEntries.size,
                completedBytes = totalBytes,
                totalBytes = totalBytes
            )
        )
        RpfLogger.info(TAG, "Extracted $extractedCount file(s) successfully.")
        return extractedCount
    }

    private fun copyRange(
        source: RpfDataSource,
        startOffset: Long,
        length: Long,
        output: OutputStream,
        checkCancelled: () -> Unit,
        onBytesWritten: (Long) -> Unit
    ): Long {
        val buf = ByteArray(COPY_BUFFER_SIZE)
        var pos = startOffset
        var remaining = length
        var written = 0L
        while (remaining > 0L) {
            checkCancelled()
            val chunk = minOf(buf.size.toLong(), remaining).toInt()
            source.readExact(pos, buf, 0, chunk)
            output.write(buf, 0, chunk)
            pos += chunk
            remaining -= chunk
            written += chunk
            onBytesWritten(chunk.toLong())
        }
        return written
    }
}
