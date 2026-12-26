package com.example.rpf.compression

import com.example.rpf.model.RpfCompressionType
import com.example.rpf.model.RpfException
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Handles RPF7 DEFLATE (RFC 1951 raw) and ZLIB (RFC 1950) compression detection,
 * bounded streaming decompression, compression, and RSC7 page-flag size calculation.
 */
object RpfCompressionEngine {

    private const val STREAM_BUFFER_SIZE = 16 * 1024

    /**
     * Checks whether the leading bytes match a standard ZLIB header (RFC 1950 CMF/FLG check).
     */
    fun looksLikeZlibHeader(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Boolean {
        if (length < 2) return false
        val cmf = bytes[offset].toInt() and 0xFF
        val flg = bytes[offset + 1].toInt() and 0xFF
        val compressionMethod = cmf and 0x0F
        val cinfo = (cmf ushr 4) and 0x0F
        val fdict = (flg and 0x20) != 0
        if (compressionMethod != 8 || cinfo > 7 || fdict) return false
        return ((cmf shl 8) or flg) % 31 == 0
    }

    /**
     * Detects compression type for a binary entry payload using header probing.
     */
    fun detectStreamType(isFlaggedCompressed: Boolean, sample: ByteArray): RpfCompressionType {
        if (!isFlaggedCompressed) return RpfCompressionType.NONE
        if (looksLikeZlibHeader(sample)) return RpfCompressionType.ZLIB
        return RpfCompressionType.DEFLATE_RAW
    }

    /**
     * Compresses data using raw DEFLATE (RFC 1951), the standard format inside RPF7 binary entries.
     */
    fun compressDeflateRaw(
        input: ByteArray,
        level: Int = Deflater.DEFAULT_COMPRESSION
    ): ByteArray {
        val deflater = Deflater(level, true)
        return try {
            deflater.setInput(input)
            deflater.finish()
            val out = ByteArrayOutputStream(minOf(input.size, 64 * 1024).coerceAtLeast(64))
            val buffer = ByteArray(STREAM_BUFFER_SIZE)
            while (!deflater.finished()) {
                val count = deflater.deflate(buffer)
                if (count > 0) {
                    out.write(buffer, 0, count)
                } else if (deflater.needsInput()) {
                    break
                }
            }
            out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    /**
     * Streaming raw DEFLATE compression from [input] to [output].
     */
    fun compressDeflateRawStream(
        input: InputStream,
        output: OutputStream,
        level: Int = Deflater.DEFAULT_COMPRESSION,
        checkCancelled: () -> Unit = {}
    ): Long {
        val deflater = Deflater(level, true)
        val inBuf = ByteArray(STREAM_BUFFER_SIZE)
        val outBuf = ByteArray(STREAM_BUFFER_SIZE)
        var totalWritten = 0L
        return try {
            while (true) {
                checkCancelled()
                val read = input.read(inBuf)
                if (read == -1) break
                if (read == 0) continue
                deflater.setInput(inBuf, 0, read)
                while (!deflater.needsInput()) {
                    val count = deflater.deflate(outBuf)
                    if (count > 0) {
                        output.write(outBuf, 0, count)
                        totalWritten += count
                    }
                }
            }
            deflater.finish()
            while (!deflater.finished()) {
                checkCancelled()
                val count = deflater.deflate(outBuf)
                if (count > 0) {
                    output.write(outBuf, 0, count)
                    totalWritten += count
                } else {
                    break
                }
            }
            totalWritten
        } finally {
            deflater.end()
        }
    }

    /**
     * Decompresses a compressed RPF7 binary stream with automatic raw-DEFLATE -> ZLIB fallback.
     * Enforces [maxOutputBytes] to protect memory against malformed or bomb streams.
     */
    fun decompressStream(
        input: ByteArray,
        maxOutputBytes: Long,
        expectedOutputBytes: Long? = null
    ): ByteArray {
        val firstAttempt = tryInflate(input, nowrap = true, maxOutputBytes = maxOutputBytes)
        if (firstAttempt.isSuccess) {
            val out = firstAttempt.getOrThrow()
            if (expectedOutputBytes == null || expectedOutputBytes <= 0L || out.size.toLong() == expectedOutputBytes) {
                return out
            }
            // If raw deflate returned a suspiciously wrong size and header looks like ZLIB, try ZLIB.
            if (looksLikeZlibHeader(input)) {
                val zlibAttempt = tryInflate(input, nowrap = false, maxOutputBytes = maxOutputBytes)
                if (zlibAttempt.isSuccess && zlibAttempt.getOrThrow().size.toLong() == expectedOutputBytes) {
                    return zlibAttempt.getOrThrow()
                }
            }
            return out
        }

        // Raw DEFLATE failed; attempt standard ZLIB-wrapped stream if valid header or fallback
        val zlibAttempt = tryInflate(input, nowrap = false, maxOutputBytes = maxOutputBytes)
        if (zlibAttempt.isSuccess) {
            return zlibAttempt.getOrThrow()
        }

        val cause = firstAttempt.exceptionOrNull() ?: zlibAttempt.exceptionOrNull()
        throw RpfException.DecompressionError(
            "Failed to decompress entry as raw DEFLATE or ZLIB: ${cause?.message ?: "invalid stream"}",
            cause
        )
    }

    /**
     * Streaming decompression directly to an [OutputStream] with bounded output length protection.
     */
    fun decompressToStream(
        compressedInput: InputStream,
        output: OutputStream,
        maxOutputBytes: Long,
        nowrap: Boolean = true,
        checkCancelled: () -> Unit = {}
    ): Long {
        val inflater = Inflater(nowrap)
        val inBuf = ByteArray(STREAM_BUFFER_SIZE)
        val outBuf = ByteArray(STREAM_BUFFER_SIZE)
        var totalOut = 0L
        return try {
            while (!inflater.finished()) {
                checkCancelled()
                if (inflater.needsInput()) {
                    val read = compressedInput.read(inBuf)
                    if (read == -1) {
                        if (!inflater.finished()) {
                            throw RpfException.DecompressionError("Unexpected end of compressed stream before DEFLATE terminator.")
                        }
                        break
                    }
                    if (read > 0) {
                        inflater.setInput(inBuf, 0, read)
                    }
                }
                val produced = try {
                    inflater.inflate(outBuf)
                } catch (e: DataFormatException) {
                    throw RpfException.DecompressionError("Corrupt DEFLATE/ZLIB data stream: ${e.message}", e)
                }
                if (produced > 0) {
                    totalOut += produced
                    if (totalOut > maxOutputBytes) {
                        throw RpfException.BoundsViolation(
                            "Decompressed stream exceeded limit ($totalOut > $maxOutputBytes bytes)."
                        )
                    }
                    output.write(outBuf, 0, produced)
                } else if (inflater.needsDictionary()) {
                    throw RpfException.DecompressionError("Compressed stream requires an unsupported preset ZLIB dictionary.")
                }
            }
            totalOut
        } finally {
            inflater.end()
        }
    }

    private fun tryInflate(
        input: ByteArray,
        nowrap: Boolean,
        maxOutputBytes: Long
    ): Result<ByteArray> = runCatching {
        val inflater = Inflater(nowrap)
        try {
            inflater.setInput(input)
            val out = ByteArrayOutputStream(minOf(input.size.coerceAtLeast(64) * 2, 64 * 1024))
            val buffer = ByteArray(STREAM_BUFFER_SIZE)
            var total = 0L
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count > 0) {
                    total += count
                    if (total > maxOutputBytes) {
                        throw RpfException.BoundsViolation(
                            "Decompressed size exceeds safety limit ($maxOutputBytes bytes)."
                        )
                    }
                    out.write(buffer, 0, count)
                } else if (inflater.needsDictionary()) {
                    throw DataFormatException("Unsupported ZLIB preset dictionary")
                } else if (inflater.needsInput()) {
                    if (total == 0L && input.isNotEmpty()) {
                        throw DataFormatException("Stream ended before producing output")
                    }
                    break
                }
            }
            out.toByteArray()
        } finally {
            inflater.end()
        }
    }

    /**
     * Exact CodeWalker/RageLib RSC7 memory allocation size calculation from page flags.
     */
    fun getResourceSizeFromFlags(flags: Int): Long {
        val s0 = ((flags ushr 27) and 0x1) shl 0
        val s1 = ((flags ushr 26) and 0x1) shl 1
        val s2 = ((flags ushr 25) and 0x1) shl 2
        val s3 = ((flags ushr 24) and 0x1) shl 3
        val s4 = ((flags ushr 17) and 0x7F) shl 4
        val s5 = ((flags ushr 11) and 0x3F) shl 5
        val s6 = ((flags ushr 7) and 0xF) shl 6
        val s7 = ((flags ushr 5) and 0x3) shl 7
        val s8 = ((flags ushr 4) and 0x1) shl 8
        val baseSize = 0x200L shl (flags and 0xF)
        return baseSize * (s0 + s1 + s2 + s3 + s4 + s5 + s6 + s7 + s8)
    }

    /**
     * Extracts the 8-bit RSC7 resource format version from system & graphics flags.
     */
    fun getResourceVersionFromFlags(systemFlags: Int, graphicsFlags: Int): Int {
        val sv = (systemFlags ushr 28) and 0xF
        val gv = (graphicsFlags ushr 28) and 0xF
        return (sv shl 4) or gv
    }
}
