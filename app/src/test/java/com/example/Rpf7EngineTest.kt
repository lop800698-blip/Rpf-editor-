package com.example

import com.example.rpf.compression.RpfCompressionEngine
import com.example.rpf.editor.RpfEditAction
import com.example.rpf.editor.RpfEditorSession
import com.example.rpf.editor.StagedPayload
import com.example.rpf.encryption.RpfEncryptionDetector
import com.example.rpf.extraction.RpfExtractor
import com.example.rpf.model.RpfConstants
import com.example.rpf.model.RpfEncryptionType
import com.example.rpf.model.RpfEntry
import com.example.rpf.model.RpfException
import com.example.rpf.parser.Rpf7Parser
import com.example.rpf.reader.ByteArrayDataSource
import com.example.rpf.reader.FileChannelDataSource
import com.example.rpf.reader.SubRangeDataSource
import com.example.rpf.rebuilder.Rpf7Rebuilder
import com.example.rpf.validation.CompatibilityDetector
import com.example.rpf.validation.RpfValidator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Exhaustive unit test suite validating GTA V RPF7 binary parsing, compression,
 * encryption detection, validation, streaming extraction, nested archives,
 * and full round-trip editing/rebuilding.
 */
class Rpf7EngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun emptyArchive_createParseAndValidate() {
        val file = tempFolder.newFile("empty.rpf")
        Rpf7Rebuilder.createEmptyArchive(file, RpfEncryptionType.OPEN)

        FileChannelDataSource(file).use { src ->
            val archive = Rpf7Parser.parseArchive(src, file.name, file.toURI().toString())
            assertEquals(1, archive.entries.size)
            assertEquals(1, archive.directoryCount)
            assertEquals(0, archive.fileCount)
            assertEquals(RpfEncryptionType.OPEN, archive.header.encryptionType)

            val validation = RpfValidator.validate(archive, src, deepCheckCompression = true)
            assertTrue("Empty archive should be valid: ${validation.issues}", validation.isValid)
        }
    }

    @Test
    fun roundTrip_openEditReplaceRenameDeleteAddFolder_rebuildAndVerify() {
        val baseFile = tempFolder.newFile("base.rpf")
        val rebuiltFile = tempFolder.newFile("rebuilt.rpf")
        val originalXml = "<VehicleHandling><fMass value=\"1450.0\"/></VehicleHandling>\n".repeat(12)
            .toByteArray(StandardCharsets.UTF_8)
        val rawBlob = ByteArray(1024) { (it * 7 and 0xFF).toByte() }
        val rscPayload = buildStandaloneRsc7(version = 13, sysFlags = 0xD0000010.toInt(), gfxFlags = 0x00000000, bodySize = 320)

        // Build initial archive via Rpf7Rebuilder from empty seed
        Rpf7Rebuilder.createEmptyArchive(baseFile, RpfEncryptionType.OPEN)
        FileChannelDataSource(baseFile).use { emptySrc ->
            val emptyArchive = Rpf7Parser.parseArchive(emptySrc, "empty.rpf", "file://empty")
            val seedEditor = RpfEditorSession(emptyArchive)
            seedEditor.addAction(RpfEditAction.CreateFolder("", "common"))
            seedEditor.addAction(RpfEditAction.CreateFolder("common", "data"))
            seedEditor.addAction(
                RpfEditAction.AddFile("common/data", "handling.meta", StagedPayload.FromBytes(originalXml, compress = true))
            )
            seedEditor.addAction(
                RpfEditAction.AddFile("common", "raw.bin", StagedPayload.FromBytes(rawBlob, compress = false))
            )
            seedEditor.addAction(
                RpfEditAction.AddFile("", "keep_me.txt", StagedPayload.FromBytes("hello rpf7".toByteArray(), compress = false))
            )
            Rpf7Rebuilder.rebuild(emptySrc, seedEditor, baseFile, preserveCompression = false, validateAfterRebuild = true)
        }

        // Open, parse, extract, verify contents, then stage full edit set
        val replacementXml = "<VehicleHandling><fMass value=\"9999.0\"/><modded/></VehicleHandling>\n".repeat(20)
            .toByteArray(StandardCharsets.UTF_8)

        FileChannelDataSource(baseFile).use { src ->
            val archive = Rpf7Parser.parseArchive(src, baseFile.name, baseFile.toURI().toString())
            assertEquals(RpfEncryptionType.OPEN, archive.header.encryptionType)

            val handlingEntry = archive.entryByPath["common/data/handling.meta"] as RpfEntry.BinaryFileEntry
            assertTrue("Expected handling.meta to be DEFLATE compressed", handlingEntry.isCompressed)
            val extractedXml = RpfExtractor.extractEntryToBytes(src, handlingEntry)
            assertArrayEquals(originalXml, extractedXml)

            val rawEntry = archive.entryByPath["common/raw.bin"] as RpfEntry.BinaryFileEntry
            assertFalse("raw.bin should be uncompressed", rawEntry.isCompressed)
            assertArrayEquals(rawBlob, RpfExtractor.extractEntryToBytes(src, rawEntry))

            // Stage edits: Replace, Rename, Delete, CreateFolder, AddFile
            val editor = RpfEditorSession(archive)
            editor.addAction(RpfEditAction.ReplaceFile("common/data/handling.meta", StagedPayload.FromBytes(replacementXml, compress = true)))
            editor.addAction(RpfEditAction.RenameEntry("keep_me.txt", "renamed.txt"))
            editor.addAction(RpfEditAction.DeleteEntry("common/raw.bin"))
            editor.addAction(RpfEditAction.CreateFolder("common", "android"))
            editor.addAction(RpfEditAction.AddFile("common/android", "port_info.ini", StagedPayload.FromBytes("port=3.0".toByteArray(), compress = false)))
            Rpf7Rebuilder.rebuild(src, editor, rebuiltFile, preserveCompression = true, validateAfterRebuild = true)
        }

        // Reopen rebuilt archive and verify every single mutation & untouched file
        FileChannelDataSource(rebuiltFile).use { src ->
            val rebuilt = Rpf7Parser.parseArchive(src, rebuiltFile.name, rebuiltFile.toURI().toString())
            val validation = RpfValidator.validate(rebuilt, src, deepCheckCompression = true)
            assertTrue("Rebuilt archive must pass validation: ${validation.issues}", validation.isValid)

            assertNotNull(rebuilt.entryByPath["common/data/handling.meta"])
            val replaced = rebuilt.entryByPath["common/data/handling.meta"] as RpfEntry.BinaryFileEntry
            assertArrayEquals(replacementXml, RpfExtractor.extractEntryToBytes(src, replaced))

            assertTrue("Deleted entry must not exist", rebuilt.entryByPath["common/raw.bin"] == null)
            assertTrue("Old name must not exist", rebuilt.entryByPath["keep_me.txt"] == null)

            val renamed = rebuilt.entryByPath["renamed.txt"] as RpfEntry.BinaryFileEntry
            assertEquals("hello rpf7", String(RpfExtractor.extractEntryToBytes(src, renamed), StandardCharsets.UTF_8))

            val portInfo = rebuilt.entryByPath["common/android/port_info.ini"] as RpfEntry.BinaryFileEntry
            assertEquals("port=3.0", String(RpfExtractor.extractEntryToBytes(src, portInfo), StandardCharsets.UTF_8))

            val compat = CompatibilityDetector.analyze(rebuilt, validation)
            assertTrue(compat.isEditable)
            assertTrue(compat.isReadable)
        }

        // Ensure helper RSC7 sanity check works too
        assertTrue(rscPayload.size > 16)
    }

    @Test
    fun nestedRpf_zeroCopySubRangeBrowsing() {
        val innerFile = tempFolder.newFile("inner.rpf")
        val outerFile = tempFolder.newFile("outer.rpf")

        // Create inner RPF containing secret.txt
        Rpf7Rebuilder.createEmptyArchive(innerFile, RpfEncryptionType.NONE)
        FileChannelDataSource(innerFile).use { empty ->
            val a = Rpf7Parser.parseArchive(empty, "inner.rpf", "file://inner")
            val ed = RpfEditorSession(a)
            ed.addAction(RpfEditAction.AddFile("", "secret.txt", StagedPayload.FromBytes("nested-ok!".toByteArray(), compress = false)))
            Rpf7Rebuilder.rebuild(empty, ed, innerFile, preserveCompression = false, validateAfterRebuild = true)
        }

        // Embed inner.rpf uncompressed inside outer.rpf
        Rpf7Rebuilder.createEmptyArchive(outerFile, RpfEncryptionType.OPEN)
        FileChannelDataSource(outerFile).use { empty ->
            val a = Rpf7Parser.parseArchive(empty, "outer.rpf", "file://outer")
            val ed = RpfEditorSession(a)
            ed.addAction(RpfEditAction.AddFile("", "inner.rpf", StagedPayload.FromFile(innerFile, compress = false)))
            Rpf7Rebuilder.rebuild(empty, ed, outerFile, preserveCompression = false, validateAfterRebuild = true)
        }

        // Open outer and browse inner via SubRangeDataSource without copying
        FileChannelDataSource(outerFile).use { outerSrc ->
            val outer = Rpf7Parser.parseArchive(outerSrc, "outer.rpf", "file://outer")
            val nestedEntry = outer.entryByPath["inner.rpf"] as RpfEntry.BinaryFileEntry
            assertTrue(nestedEntry.isNestedRpf)
            assertFalse(nestedEntry.isCompressed)

            SubRangeDataSource(outerSrc, nestedEntry.dataByteOffset, nestedEntry.effectiveOnDiskSize).use { nestedSrc ->
                val inner = Rpf7Parser.parseArchive(nestedSrc, "inner.rpf", "nested", isNested = true, parentArchiveName = "outer.rpf")
                val secret = inner.entryByPath["secret.txt"] as RpfEntry.BinaryFileEntry
                assertEquals("nested-ok!", String(RpfExtractor.extractEntryToBytes(nestedSrc, secret), StandardCharsets.UTF_8))
            }
        }
    }

    @Test
    fun resourceEntry_parseFlagsAndRebuildPreservation() {
        val file = tempFolder.newFile("resource_test.rpf")
        val rebuiltFile = tempFolder.newFile("resource_rebuilt.rpf")
        val sysFlags = 0xD0000010.toInt() // version nibble 0xD, base 0x200 * (1<<4) = 8192 bytes
        val gfxFlags = 0x00000000
        val rscData = buildStandaloneRsc7(version = 0xD0, sysFlags = sysFlags, gfxFlags = gfxFlags, bodySize = 128)
        writeSingleResourceRpf(file, "model.ydr", rscData, sysFlags, gfxFlags)

        FileChannelDataSource(file).use { src ->
            val archive = Rpf7Parser.parseArchive(src, file.name, file.toURI().toString())
            val resEntry = archive.entryByPath["model.ydr"] as RpfEntry.ResourceFileEntry
            assertEquals(1, archive.resourceCount)
            assertEquals(rscData.size.toLong(), resEntry.storedSize)
            assertEquals(0xD0, resEntry.resourceVersion)
            assertTrue("System page size should be > 0", resEntry.systemSize > 0L)

            val extracted = RpfExtractor.extractEntryToBytes(src, resEntry)
            assertArrayEquals(rscData, extracted)

            val editor = RpfEditorSession(archive)
            editor.addAction(RpfEditAction.RenameEntry("model.ydr", "renamed_model.ydr"))
            Rpf7Rebuilder.rebuild(src, editor, rebuiltFile, preserveCompression = true, validateAfterRebuild = true)
        }

        FileChannelDataSource(rebuiltFile).use { src ->
            val archive = Rpf7Parser.parseArchive(src, rebuiltFile.name, rebuiltFile.toURI().toString())
            val renamed = archive.entryByPath["renamed_model.ydr"] as RpfEntry.ResourceFileEntry
            assertArrayEquals(rscData, RpfExtractor.extractEntryToBytes(src, renamed))
        }
    }

    @Test
    fun largeArchive_streamingMultiMegabyteEntry() {
        val file = tempFolder.newFile("large.rpf")
        val payload = ByteArray(4 * 1024 * 1024) { (it * 31 and 0xFF).toByte() } // 4 MiB deterministic payload
        Rpf7Rebuilder.createEmptyArchive(file, RpfEncryptionType.OPEN)
        FileChannelDataSource(file).use { empty ->
            val a = Rpf7Parser.parseArchive(empty, "large.rpf", "file://large")
            val ed = RpfEditorSession(a)
            ed.addAction(RpfEditAction.AddFile("", "big.dat", StagedPayload.FromBytes(payload, compress = false)))
            Rpf7Rebuilder.rebuild(empty, ed, file, preserveCompression = false, validateAfterRebuild = true)
        }

        FileChannelDataSource(file).use { src ->
            val archive = Rpf7Parser.parseArchive(src, "large.rpf", "file://large")
            val entry = archive.entryByPath["big.dat"] as RpfEntry.BinaryFileEntry
            assertEquals(payload.size.toLong(), entry.uncompressedSize)
            val slice = RpfExtractor.readHexSlice(src, entry, 1024L, 128)
            assertEquals(128, slice.first.size)
            assertEquals(payload[1024], slice.first[0])
            val extracted = RpfExtractor.extractEntryToBytes(src, entry)
            assertArrayEquals(payload, extracted)
        }
    }

    @Test(expected = RpfException.InvalidHeader::class)
    fun corruptedHeader_badMagicThrowsInvalidHeader() {
        val bytes = ByteArray(64)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(0x12345678)
        Rpf7Parser.parseArchive(ByteArrayDataSource(bytes), "bad.rpf", "mem")
    }

    @Test(expected = RpfException.InvalidHeader::class)
    fun corruptedHeader_truncatedFileThrowsInvalidHeader() {
        Rpf7Parser.parseArchive(ByteArrayDataSource(byteArrayOf(0x37, 0x46, 0x50)), "tiny.rpf", "mem")
    }

    @Test(expected = RpfException.UnsupportedEncryption::class)
    fun unsupportedEncryption_aesRejectedSafely() {
        val bytes = makeHeaderOnly(entryCount = 0, namesLength = 0, encryption = RpfConstants.ENCRYPTION_AES)
        Rpf7Parser.parseArchive(ByteArrayDataSource(bytes), "aes.rpf", "mem")
    }

    @Test(expected = RpfException.UnsupportedEncryption::class)
    fun unsupportedEncryption_ngRejectedSafely() {
        val bytes = makeHeaderOnly(entryCount = 0, namesLength = 0, encryption = RpfConstants.ENCRYPTION_NG)
        Rpf7Parser.parseArchive(ByteArrayDataSource(bytes), "ng.rpf", "mem")
    }

    @Test(expected = RpfException.UnsupportedEncryption::class)
    fun unsupportedEndianness_bigEndianConsoleRejectedSafely() {
        val bytes = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN)
            .putInt(RpfConstants.RPF7_MAGIC_LE) // BE magic on disk
            .putInt(1)
            .putInt(1)
            .putInt(0)
            .array()
        val hdr = Rpf7Parser.parseHeader(ByteArrayDataSource(bytes))
        assertFalse(hdr.isLittleEndian)
        assertFalse(RpfEncryptionDetector.detect(hdr).canParseToc)
        Rpf7Parser.parseArchive(ByteArrayDataSource(bytes), "ps3.rpf", "mem")
    }

    @Test
    fun validator_detectsInvalidOffsetsOutsideArchive() {
        val buf = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(RpfConstants.RPF7_MAGIC_LE)
        buf.putInt(2) // root dir + 1 bad binary entry
        buf.putInt(8) // "\0bad.bin"
        buf.putInt(RpfConstants.ENCRYPTION_OPEN)

        // Entry 0: root dir (index 1, count 1)
        buf.putInt(0)
        buf.putInt(RpfConstants.DIRECTORY_ENTRY_IDENT)
        buf.putInt(1)
        buf.putInt(1)

        // Entry 1: binary pointing to sector 99 (far past 512-byte file!)
        val packed = (1L and 0xFFFFL) or (0L shl 16) or (99L shl 40)
        buf.putLong(packed)
        buf.putInt(256)
        buf.putInt(0)

        // Names table at 0x10 + 32 = 0x30
        val names = byteArrayOf(0) + "bad.bin".toByteArray(StandardCharsets.UTF_8)
        System.arraycopy(names, 0, buf.array(), 0x30, names.size)

        val src = ByteArrayDataSource(buf.array())
        val archive = Rpf7Parser.parseArchive(src, "oob.rpf", "mem")
        val validation = RpfValidator.validate(archive, src)
        assertFalse(validation.isValid)
        assertTrue(validation.issues.any { it.code == "DATA_OUT_OF_BOUNDS" })
    }

    @Test(expected = RpfException.BoundsViolation::class)
    fun invalidDirectoryEntry_outOfRangeChildIndexThrows() {
        val buf = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(RpfConstants.RPF7_MAGIC_LE)
        buf.putInt(1)
        buf.putInt(1)
        buf.putInt(RpfConstants.ENCRYPTION_NONE)
        buf.putInt(0)
        buf.putInt(RpfConstants.DIRECTORY_ENTRY_IDENT)
        buf.putInt(5) // invalid!
        buf.putInt(3)
        Rpf7Parser.parseArchive(ByteArrayDataSource(buf.array()), "baddir.rpf", "mem")
    }

    @Test(expected = RpfException.DecompressionError::class)
    fun compressionError_corruptDeflateStreamThrows() {
        RpfCompressionEngine.decompressStream(byteArrayOf(0xFF.toByte(), 0x01, 0x02, 0x03), maxOutputBytes = 4096L)
    }

    @Test
    fun extraction_pathTraversalSanitized() {
        val sanitized = RpfExtractor.sanitizeRelativePath("../../etc/../../passwd.xml")
        assertFalse(sanitized.contains(".."))
        assertEquals("etc/passwd.xml", sanitized)
    }

    private fun makeHeaderOnly(entryCount: Int, namesLength: Int, encryption: Int): ByteArray =
        ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(RpfConstants.RPF7_MAGIC_LE)
            .putInt(entryCount)
            .putInt(namesLength)
            .putInt(encryption)
            .array()

    private fun buildStandaloneRsc7(version: Int, sysFlags: Int, gfxFlags: Int, bodySize: Int): ByteArray {
        val out = ByteArray(16 + bodySize)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(RpfConstants.RSC7_MAGIC_LE)
        bb.putInt(version)
        bb.putInt(sysFlags)
        bb.putInt(gfxFlags)
        for (i in 16 until out.size) {
            out[i] = (i * 13 and 0xFF).toByte()
        }
        return out
    }

    private fun writeSingleResourceRpf(
        file: File,
        name: String,
        rscBytes: ByteArray,
        sysFlags: Int,
        gfxFlags: Int
    ) {
        val names = byteArrayOf(0) + name.toByteArray(StandardCharsets.UTF_8) + byteArrayOf(0)
        val header = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(RpfConstants.RPF7_MAGIC_LE)
            .putInt(2)
            .putInt(names.size)
            .putInt(RpfConstants.ENCRYPTION_OPEN)
            .array()

        val rootDir = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0)
            .putInt(RpfConstants.DIRECTORY_ENTRY_IDENT)
            .putInt(1)
            .putInt(1)
            .array()

        val storedSize = rscBytes.size.toLong()
        val sector = 1 // offset 512 bytes
        val y = (1 and 0xFFFF) or (((storedSize and 0xFFFFL).toInt()) shl 16)
        val x = RpfConstants.RESOURCE_ENTRY_FLAG or
            ((sector and 0x7FFFFF) shl 8) or
            (((storedSize ushr 16) and 0xFFL).toInt())
        val resEntry = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(y)
            .putInt(x)
            .putInt(sysFlags)
            .putInt(gfxFlags)
            .array()

        RandomAccessFile(file, "rw").use { raf ->
            raf.setLength(1024L)
            raf.seek(0L)
            raf.write(header)
            raf.write(rootDir)
            raf.write(resEntry)
            raf.write(names)
            raf.seek(512L)
            raf.write(rscBytes)
        }
    }
}
