package com.example.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.example.rpf.logging.RpfLogger
import com.example.rpf.reader.FileChannelDataSource
import com.example.rpf.reader.RpfDataSource
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

/**
 * Storage Access Framework (SAF) helper requiring ZERO broad storage permissions.
 * - Opens seekable ParcelFileDescriptor directly via FileChannel when supported
 * - Falls back to streaming copy into app-private workspace cache only for non-seekable streams
 * - Creates safe `.bak` backups inside app-private backups directory before rebuilding
 * - Creates nested folder hierarchies in SAF tree URIs for batch extraction
 */
object SafFileHelper {
    private const val TAG = "SafFileHelper"
    private const val STREAM_BUF = 64 * 1024

    fun takePersistableReadPermission(context: Context, uri: Uri) {
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
        }
    }

    fun queryDisplayName(context: Context, uri: Uri): String {
        if (uri.scheme == "file") {
            return uri.lastPathSegment ?: "archive.rpf"
        }
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "archive.rpf"
    }

    fun queryFileSize(context: Context, uri: Uri): Long {
        if (uri.scheme == "file") {
            return File(uri.path ?: return 0L).length()
        }
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0 && !cursor.isNull(idx)) cursor.getLong(idx) else -1L
                } else -1L
            }
        }.getOrNull()?.takeIf { it >= 0L } ?: -1L
    }

    /**
     * Opens an [RpfDataSource] for a SAF or file URI.
     * Attempts zero-copy seekable access first (critical for multi-GB archives!).
     */
    fun openDataSource(context: Context, uri: Uri): Pair<RpfDataSource, File?> {
        if (uri.scheme == "file") {
            val file = File(uri.path ?: throw IllegalArgumentException("Invalid file URI"))
            return FileChannelDataSource(file) to null
        }

        // Try direct seekable ParcelFileDescriptor
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (pfd != null) {
            val seekableCheck = runCatching {
                val fis = java.io.FileInputStream(pfd.fileDescriptor)
                val ch: FileChannel = fis.channel
                val sz = ch.size()
                if (sz > 0L) {
                    return PfdDataSource(pfd, fis, ch) to null
                }
                fis.close()
                pfd.close()
            }
            if (seekableCheck.isFailure) {
                runCatching { pfd.close() }
            }
        }

        // Non-seekable cloud/provider stream fallback: copy to app-private cache in 64 KiB chunks
        RpfLogger.info(TAG, "Stream is non-seekable; buffering to workspace cache for random access.")
        val cacheDir = File(context.cacheDir, "rpf_workspace").apply { mkdirs() }
        val localCopy = File(cacheDir, "source_${System.currentTimeMillis()}.rpf")
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Cannot open input stream for URI: $uri")
        input.use { ins ->
            FileOutputStream(localCopy).use { outs ->
                val buf = ByteArray(STREAM_BUF)
                while (true) {
                    val r = ins.read(buf)
                    if (r <= 0) break
                    outs.write(buf, 0, r)
                }
            }
        }
        return FileChannelDataSource(localCopy) to localCopy
    }

    /**
     * Copies a SAF URI into a temporary staged file inside app cache for non-destructive rebuilds.
     */
    fun stageImportUriToTempFile(context: Context, uri: Uri, displayName: String): File {
        val dir = File(context.cacheDir, "rpf_staged").apply { mkdirs() }
        val safeName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val dest = File(dir, "staged_${System.currentTimeMillis()}_$safeName")
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Unable to read selected file.")
        input.use { ins ->
            FileOutputStream(dest).use { outs ->
                val buf = ByteArray(STREAM_BUF)
                while (true) {
                    val r = ins.read(buf)
                    if (r <= 0) break
                    outs.write(buf, 0, r)
                }
            }
        }
        return dest
    }

    /**
     * Creates a timestamped backup copy in app-private `files/backups/`.
     * Never overwrites the original archive.
     */
    fun createSafetyBackup(context: Context, source: RpfDataSource, archiveName: String): File {
        val backupDir = File(context.filesDir, "backups").apply { mkdirs() }
        val safeName = archiveName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val backupFile = File(backupDir, "${safeName}.${System.currentTimeMillis()}.bak")
        FileOutputStream(backupFile).use { outs ->
            val buf = ByteArray(STREAM_BUF)
            var pos = 0L
            var rem = source.size
            while (rem > 0L) {
                val chunk = minOf(buf.size.toLong(), rem).toInt()
                source.readExact(pos, buf, 0, chunk)
                outs.write(buf, 0, chunk)
                pos += chunk
                rem -= chunk
            }
        }
        RpfLogger.info(TAG, "Safety backup created: ${backupFile.name} (${backupFile.length()} bytes)")
        return backupFile
    }

    /**
     * Streams a local file to a user-chosen SAF destination document URI.
     */
    fun copyFileToUri(context: Context, sourceFile: File, destUri: Uri) {
        val out = context.contentResolver.openOutputStream(destUri, "wt")
            ?: throw IllegalStateException("Unable to open destination file for writing.")
        out.use { os ->
            sourceFile.inputStream().use { ins ->
                val buf = ByteArray(STREAM_BUF)
                while (true) {
                    val r = ins.read(buf)
                    if (r <= 0) break
                    os.write(buf, 0, r)
                }
            }
        }
    }

    /**
     * Creates (or reuses) nested directories inside a SAF tree URI and opens an [OutputStream]
     * for [relativePath]. Strictly avoids broad storage permissions.
     */
    fun openTreeChildOutputStream(
        context: Context,
        treeUri: Uri,
        relativePath: String,
        mimeType: String = "application/octet-stream"
    ): OutputStream {
        val resolver = context.contentResolver
        val parts = relativePath.split('/').filter { it.isNotBlank() }
        require(parts.isNotEmpty()) { "Relative path must not be empty." }

        var currentDocUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri)
        )

        // Create/reuse intermediate subdirectories
        for (i in 0 until parts.size - 1) {
            val folderName = parts[i]
            currentDocUri = findOrCreateChildDocument(
                context = context,
                treeUri = treeUri,
                parentDocUri = currentDocUri,
                displayName = folderName,
                mimeType = DocumentsContract.Document.MIME_TYPE_DIR
            )
        }

        val fileName = parts.last()
        val fileDocUri = findOrCreateChildDocument(
            context = context,
            treeUri = treeUri,
            parentDocUri = currentDocUri,
            displayName = fileName,
            mimeType = mimeType
        )
        return resolver.openOutputStream(fileDocUri, "wt")
            ?: throw IllegalStateException("Could not open SAF output stream for $relativePath")
    }

    private fun findOrCreateChildDocument(
        context: Context,
        treeUri: Uri,
        parentDocUri: Uri,
        displayName: String,
        mimeType: String
    ): Uri {
        val resolver = context.contentResolver
        val parentDocId = DocumentsContract.getDocumentId(parentDocUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ),
            null,
            null,
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                val name = cursor.getString(1)
                val mime = cursor.getString(2)
                if (name == displayName) {
                    if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR && mime == mimeType) {
                        return DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                    } else if (mimeType != DocumentsContract.Document.MIME_TYPE_DIR && mime != DocumentsContract.Document.MIME_TYPE_DIR) {
                        return DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                    }
                }
            }
        }
        return DocumentsContract.createDocument(resolver, parentDocUri, mimeType, displayName)
            ?: throw IllegalStateException("Failed to create SAF document '$displayName'")
    }

    private class PfdDataSource(
        private val pfd: android.os.ParcelFileDescriptor,
        private val fis: java.io.FileInputStream,
        private val channel: FileChannel
    ) : RpfDataSource {
        override val size: Long
            get() = channel.size()

        override fun readExact(offset: Long, buffer: ByteArray, destOffset: Int, length: Int) {
            val fileSize = size
            if (offset < 0L || length < 0 || destOffset < 0 || destOffset + length > buffer.size) {
                throw com.example.rpf.model.RpfException.BoundsViolation("Invalid read arguments.")
            }
            if (offset > fileSize - length.toLong()) {
                throw com.example.rpf.model.RpfException.BoundsViolation(
                    "Read past EOF: offset=$offset, length=$length, fileSize=$fileSize"
                )
            }
            val bb = java.nio.ByteBuffer.wrap(buffer, destOffset, length)
            var pos = offset
            while (bb.hasRemaining()) {
                val r = channel.read(bb, pos)
                if (r <= 0) {
                    throw com.example.rpf.model.RpfException.BoundsViolation("Unexpected EOF at $pos")
                }
                pos += r
            }
        }

        override fun close() {
            runCatching { channel.close() }
            runCatching { fis.close() }
            runCatching { pfd.close() }
        }
    }
}

object FormatUtils {
    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "Unknown"
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(java.util.Locale.US, "%.1f KiB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(java.util.Locale.US, "%.2f MiB", mb)
        val gb = mb / 1024.0
        return String.format(java.util.Locale.US, "%.2f GiB", gb)
    }

    fun formatHex(value: Long, width: Int = 8): String =
        "0x" + value.toULong().toString(16).uppercase().padStart(width, '0')

    fun buildHexDumpLines(bytes: ByteArray, baseOffset: Long, bytesPerLine: Int = 8): List<HexRow> {
        val rows = ArrayList<HexRow>((bytes.size + bytesPerLine - 1) / bytesPerLine)
        var i = 0
        while (i < bytes.size) {
            val end = minOf(i + bytesPerLine, bytes.size)
            val hexSb = StringBuilder()
            val asciiSb = StringBuilder()
            for (j in i until i + bytesPerLine) {
                if (j < end) {
                    val v = bytes[j].toInt() and 0xFF
                    hexSb.append(v.toString(16).uppercase().padStart(2, '0')).append(' ')
                    asciiSb.append(if (v in 32..126) v.toChar() else '.')
                } else {
                    hexSb.append("   ")
                    asciiSb.append(' ')
                }
            }
            rows.add(
                HexRow(
                    offset = (baseOffset + i).toULong().toString(16).uppercase().padStart(8, '0'),
                    hex = hexSb.toString().trimEnd(),
                    ascii = asciiSb.toString()
                )
            )
            i += bytesPerLine
        }
        return rows
    }

    data class HexRow(val offset: String, val hex: String, val ascii: String)

    fun isLikelyTextFile(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in setOf(
            "xml", "meta", "txt", "cfg", "ini", "json", "csv", "dat", "ymt", "pso",
            "lst", "log", "md", "lua", "cs", "js", "py", "ide", "ipl", "sc", "fxc", "bat", "sh"
        )
    }
}
