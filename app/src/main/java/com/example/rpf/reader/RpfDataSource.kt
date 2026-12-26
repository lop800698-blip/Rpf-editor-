package com.example.rpf.reader

import com.example.rpf.model.RpfException
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Random-access binary reader abstraction so RPF parsing, inspection, extraction,
 * and rebuilding never load entire multi-GB archives into RAM.
 */
interface RpfDataSource : Closeable {
    val size: Long

    /**
     * Reads exactly [length] bytes at [offset] into [buffer] starting at [destOffset].
     * Throws [RpfException.BoundsViolation] if the requested range exceeds [size].
     */
    fun readExact(offset: Long, buffer: ByteArray, destOffset: Int = 0, length: Int = buffer.size - destOffset)

    fun readBytes(offset: Long, length: Int): ByteArray {
        if (length < 0) throw RpfException.BoundsViolation("Negative read length: $length")
        if (length == 0) return ByteArray(0)
        val buffer = ByteArray(length)
        readExact(offset, buffer, 0, length)
        return buffer
    }

    /**
     * Streams up to [length] bytes starting at [offset] as an [InputStream] without buffering all bytes in RAM.
     */
    fun openSliceStream(offset: Long, length: Long): InputStream {
        if (offset < 0L || length < 0L || offset > size - length) {
            throw RpfException.BoundsViolation("Slice out of bounds: offset=$offset, length=$length, size=$size")
        }
        return SliceInputStream(this, offset, length)
    }

    private class SliceInputStream(
        private val source: RpfDataSource,
        startOffset: Long,
        private val totalLength: Long
    ) : InputStream() {
        private var currentOffset = startOffset
        private var remaining = totalLength
        private val single = ByteArray(1)

        override fun read(): Int {
            if (remaining <= 0L) return -1
            source.readExact(currentOffset, single, 0, 1)
            currentOffset += 1
            remaining -= 1
            return single[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (remaining <= 0L) return -1
            val toRead = minOf(len.toLong(), remaining).toInt()
            source.readExact(currentOffset, b, off, toRead)
            currentOffset += toRead
            remaining -= toRead
            return toRead
        }
    }
}

/**
 * Thread-safe seekable reader backed by a [FileChannel].
 * Uses positional reads (`channel.read(ByteBuffer, position)`) so concurrent reads don't corrupt offsets.
 */
class FileChannelDataSource(
    private val raf: RandomAccessFile,
    private val closeBacking: Boolean = true
) : RpfDataSource {

    constructor(file: File) : this(RandomAccessFile(file, "r"), closeBacking = true)

    private val channel: FileChannel = raf.channel

    override val size: Long
        get() = channel.size()

    override fun readExact(offset: Long, buffer: ByteArray, destOffset: Int, length: Int) {
        val fileSize = size
        if (offset < 0L || length < 0 || destOffset < 0 || destOffset + length > buffer.size) {
            throw RpfException.BoundsViolation("Invalid read arguments: offset=$offset, length=$length")
        }
        if (offset > fileSize - length.toLong()) {
            throw RpfException.BoundsViolation(
                "Read past EOF: offset=$offset, length=$length, fileSize=$fileSize"
            )
        }
        val byteBuffer = ByteBuffer.wrap(buffer, destOffset, length)
        var position = offset
        while (byteBuffer.hasRemaining()) {
            val read = channel.read(byteBuffer, position)
            if (read <= 0) {
                throw RpfException.BoundsViolation(
                    "Unexpected EOF while reading at offset=$position (fileSize=$fileSize)"
                )
            }
            position += read
        }
    }

    override fun close() {
        if (closeBacking) {
            runCatching { channel.close() }
            runCatching { raf.close() }
        }
    }
}

/**
 * In-memory reader for small nested buffers and deterministic unit tests.
 */
class ByteArrayDataSource(private val data: ByteArray) : RpfDataSource {
    override val size: Long get() = data.size.toLong()

    override fun readExact(offset: Long, buffer: ByteArray, destOffset: Int, length: Int) {
        if (offset < 0L || length < 0 || destOffset < 0 || destOffset + length > buffer.size) {
            throw RpfException.BoundsViolation("Invalid read arguments: offset=$offset, length=$length")
        }
        if (offset > size - length.toLong()) {
            throw RpfException.BoundsViolation(
                "Read past buffer end: offset=$offset, length=$length, size=$size"
            )
        }
        System.arraycopy(data, offset.toInt(), buffer, destOffset, length)
    }

    override fun close() = Unit
}

/**
 * Zero-copy sub-range view for browsing uncompressed nested `.rpf` archives directly inside a parent archive.
 */
class SubRangeDataSource(
    private val parent: RpfDataSource,
    private val baseOffset: Long,
    override val size: Long,
    private val ownsParent: Boolean = false
) : RpfDataSource {
    init {
        if (baseOffset < 0L || size < 0L || baseOffset > parent.size - size) {
            throw RpfException.BoundsViolation(
                "Sub-range out of bounds: base=$baseOffset, size=$size, parentSize=${parent.size}"
            )
        }
    }

    override fun readExact(offset: Long, buffer: ByteArray, destOffset: Int, length: Int) {
        if (offset < 0L || length < 0 || destOffset < 0 || destOffset + length > buffer.size) {
            throw RpfException.BoundsViolation("Invalid read arguments: offset=$offset, length=$length")
        }
        if (offset > size - length.toLong()) {
            throw RpfException.BoundsViolation(
                "Nested read past EOF: offset=$offset, length=$length, nestedSize=$size"
            )
        }
        parent.readExact(baseOffset + offset, buffer, destOffset, length)
    }

    override fun close() {
        if (ownsParent) {
            parent.close()
        }
    }
}
