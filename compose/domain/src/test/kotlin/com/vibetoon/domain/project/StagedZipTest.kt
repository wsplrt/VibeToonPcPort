package com.vibetoon.domain.project

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StagedZipTest {
    private data class Item(val name: String, val data: ByteArray = byteArrayOf(), val mode: Int = 0)
    private fun archive(path: Path, vararg items: Item) {
        ZipArchiveOutputStream(Files.newOutputStream(path)).use { z ->
            for (item in items) {
                val e = ZipArchiveEntry(item.name)
                if (item.mode != 0) e.unixMode = item.mode
                z.putArchiveEntry(e); z.write(item.data); z.closeArchiveEntry()
            }
        }
    }
    private fun temp(test: (Path, Path) -> Unit) {
        val root = Files.createTempDirectory("vt-staged-test-")
        val staging = Files.createDirectory(root.resolve("staging"))
        try { test(root, staging) } finally {
            Files.walk(root).use { s -> s.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
        }
    }
    private fun isEmpty(dir: Path) = Files.list(dir).use { !it.findAny().isPresent }
    private fun trySymlink(link: Path, target: Path, label: String): Boolean {
        try {
            Files.createSymbolicLink(link, target)
            return true
        } catch (_: UnsupportedOperationException) {
            println("ZIP_SYMLINK_$label: creation failed or unsupported")
        } catch (_: IOException) {
            println("ZIP_SYMLINK_$label: creation failed or unsupported")
        } catch (_: SecurityException) {
            println("ZIP_SYMLINK_$label: creation failed or unsupported")
        }
        return false
    }
    private fun rejected(root: Path, staging: Path, vararg items: Item, limits: StagedZip.Limits = StagedZip.Limits()) {
        val zip = root.resolve("bad.zip")
        archive(zip, *items)
        assertFails { StagedZip.extract(zip, staging, limits) }
        assertTrue(isEmpty(staging), "partial staging was not removed")
    }

    @Test fun successfulUnicodeAndClose() = temp { root, staging ->
        val zip = root.resolve("ok.zip")
        archive(zip, Item("Слой 🎨/project.json", "hello".toByteArray()), Item("other/", mode = 0x41ED))
        val stage = StagedZip.extract(zip, staging)
        val path = stage.root
        assertEquals("hello", Files.readString(path.resolve("Слой 🎨/project.json")))
        assertTrue(Files.isDirectory(path.resolve("other")))
        stage.close(); assertFalse(Files.exists(path)); stage.close()
        assertTrue(isEmpty(staging))
    }
    @Test fun invalidPathsAndSpecialEntriesCleanup() = temp { root, staging ->
        for (name in listOf("../outside", "/absolute", "C:\\escape", "\\\\server\\x", "a/../b", "NUL.txt")) {
            rejected(root, staging, Item("valid", byteArrayOf(1)), Item(name, byteArrayOf(2)))
        }
        rejected(root, staging, Item("link", "outside".toByteArray(), 0xA1FF)) // Unix symlink
        rejected(root, staging, Item("pipe", mode = 0x11A4)) // Unix FIFO
        assertFalse(Files.exists(root.resolve("outside")))
    }
    @Test fun boundedEntriesAndExpandedBytesCleanup() = temp { root, staging ->
        rejected(root, staging, Item("a", byteArrayOf(1)), Item("b", byteArrayOf(2)), limits = StagedZip.Limits(entries = 1))
        rejected(root, staging, Item("big", ByteArray(17)), limits = StagedZip.Limits(bytes = 16))
        val zip = root.resolve("ok.zip"); archive(zip, Item("a", ByteArray(16)))
        StagedZip.extract(zip, staging, StagedZip.Limits(bytes = 16)).use { assertEquals(16L, Files.size(it.root.resolve("a"))) }
    }
    @Test fun rejectsExcessiveCompressionAndKeepsLimitConfigurable() = temp { root, staging ->
        val zip = root.resolve("ratio with spaces.zip")
        archive(zip, Item("zeroes.bin", ByteArray(64 * 1024)))
        assertFails { StagedZip.extract(zip, staging, StagedZip.Limits(compressionRatio = 2)) }
        assertTrue(isEmpty(staging))
        StagedZip.extract(zip, staging, StagedZip.Limits(compressionRatio = 2000)).use {
            assertEquals(64L * 1024, Files.size(it.root.resolve("zeroes.bin")))
        }
        assertTrue(isEmpty(staging))
    }
    @Test fun declaredSizesAreRejectedBeforePathCreation() = temp { root, staging ->
        val zip = root.resolve("declared size.zip")
        archive(zip, Item("../invalid", ByteArray(17)))
        val failure = assertFailsWith<IOException> { StagedZip.extract(zip, staging, StagedZip.Limits(bytes = 16)) }
        assertEquals("ZIP expanded size limit exceeded", failure.message)
        assertTrue(isEmpty(staging))
        archive(zip, Item("../invalid", ByteArray(64 * 1024)))
        val ratio = assertFailsWith<IOException> { StagedZip.extract(zip, staging, StagedZip.Limits(compressionRatio = 2)) }
        assertEquals("ZIP compression ratio limit exceeded", ratio.message)
        assertTrue(isEmpty(staging))
    }
    @Test fun stagingParentSymlinkIsRejectedWhereSupported() = temp { root, staging ->
        val link = root.resolve("parent-link")
        if (!trySymlink(link, staging, "PARENT")) return@temp
        val zip = root.resolve("ok.zip"); archive(zip, Item("ok", byteArrayOf(1)))
        assertFailsWith<IOException> { StagedZip.extract(zip, link) }
        assertTrue(isEmpty(staging))
        println("ZIP_SYMLINK_PARENT: assertions executed")
    }
    @Test fun noFollowCreateNewDoesNotOverwriteSymlinkTargetWhereSupported() = temp { root, _ ->
        val target = root.resolve("target"); Files.writeString(target, "untouched")
        val link = root.resolve("link")
        if (!trySymlink(link, target, "PROVIDER")) return@temp
        // Provider contract check only; CREATE_NEW itself also rejects an existing link.
        assertFailsWith<IOException> {
            Files.newOutputStream(link, java.nio.file.StandardOpenOption.CREATE_NEW,
                java.nio.file.StandardOpenOption.WRITE, java.nio.file.LinkOption.NOFOLLOW_LINKS).use { it.write(1) }
        }
        assertEquals("untouched", Files.readString(target))
        println("ZIP_SYMLINK_PROVIDER: assertions executed")
    }
    @Test fun compressionRatioComparisonDoesNotOverflow() {
        assertFalse(StagedZip.exceedsCompressionRatio(0, 0, 1))
        assertTrue(StagedZip.exceedsCompressionRatio(1, 0, 1))
        assertFalse(StagedZip.exceedsCompressionRatio(200, 1, 200))
        assertTrue(StagedZip.exceedsCompressionRatio(201, 1, 200))
        assertFalse(StagedZip.exceedsCompressionRatio(Long.MAX_VALUE, Long.MAX_VALUE, 200))
        assertTrue(StagedZip.exceedsCompressionRatio(Long.MAX_VALUE, 1, 200))
        assertFails { StagedZip.Limits(compressionRatio = 0) }
    }
    @Test fun emptyEntriesAndZeroBudgetHaveExactBoundaries() = temp { root, staging ->
        val zip = root.resolve("empty entries.zip")
        archive(zip, Item("a"), Item("b"))
        StagedZip.extract(zip, staging, StagedZip.Limits(entries = 2, bytes = 0, compressionRatio = 1)).use {
            assertEquals(0L, Files.size(it.root.resolve("a")))
            assertEquals(0L, Files.size(it.root.resolve("b")))
        }
        assertTrue(isEmpty(staging))
        assertFailsWith<IOException> { StagedZip.extract(zip, staging, StagedZip.Limits(entries = 1, bytes = 0)) }
        assertTrue(isEmpty(staging))
        archive(zip, Item("a", byteArrayOf(1)))
        assertFailsWith<IOException> { StagedZip.extract(zip, staging, StagedZip.Limits(bytes = 0)) }
        assertTrue(isEmpty(staging))
    }
    @Test fun mismatchedCentralDirectoryCrcRemovesStaging() = temp { root, staging ->
        val zip = root.resolve("corrupted crc.zip")
        archive(zip, Item("valid", "payload".toByteArray()))
        val data = Files.readAllBytes(zip)
        val signature = byteArrayOf(0x50, 0x4b, 0x01, 0x02)
        val at = (0..data.size - signature.size).first { pos -> signature.indices.all { data[pos + it] == signature[it] } }
        // CRC32 in the central directory is at offset 16. Payload and local header are unchanged.
        data[at + 16] = (data[at + 16].toInt() xor 1).toByte()
        Files.write(zip, data)
        val error = assertFailsWith<IOException> { StagedZip.extract(zip, staging) }
        assertEquals("ZIP size or CRC mismatch", error.message)
        assertTrue(isEmpty(staging))
    }
    @Test fun pathDepthAndImplicitPrefixMetadataLimits() = temp { root, staging ->
        val zip = root.resolve("bounded names.zip")
        // Retained ASCII keys: original/folded "a" = 2, "a/b" = 6.
        archive(zip, Item("a/b"), Item("a/", mode = 0x41ED))
        StagedZip.extract(zip, staging, StagedZip.Limits(depth = 2, pathKeyChars = 8)).use {
            assertTrue(Files.exists(it.root.resolve("a/b")))
        }
        assertTrue(isEmpty(staging))
        val tooDeep = assertFailsWith<IOException> { StagedZip.extract(zip, staging, StagedZip.Limits(depth = 1)) }
        assertEquals("ZIP path depth limit exceeded", tooDeep.message); assertTrue(isEmpty(staging))
        val tooLarge = assertFailsWith<IOException> { StagedZip.extract(zip, staging, StagedZip.Limits(pathKeyChars = 7)) }
        assertEquals("ZIP path metadata limit exceeded", tooLarge.message); assertTrue(isEmpty(staging))
        assertFails { StagedZip.Limits(depth = 0) }; assertFails { StagedZip.Limits(pathKeyChars = -1) }
        archive(zip, Item("é")) // NFC case-folded key is separately counted.
        StagedZip.extract(zip, staging, StagedZip.Limits(pathKeyChars = 2)).use { assertTrue(Files.exists(it.root.resolve("é"))) }
        assertFailsWith<IOException> { StagedZip.extract(zip, staging, StagedZip.Limits(pathKeyChars = 1)) }
        assertTrue(isEmpty(staging))
    }
    @Test fun collisionsAndCorruptArchivesCleanup() = temp { root, staging ->
        rejected(root, staging, Item("a.txt"), Item("A.txt"))
        rejected(root, staging, Item("é.txt"), Item("e\u0301.txt"))
        rejected(root, staging, Item("a"), Item("a/b"))
        rejected(root, staging, Item("a/b"), Item("A/c"))
        val corrupt = root.resolve("corrupt.zip"); Files.write(corrupt, byteArrayOf(1,2,3))
        assertFails { StagedZip.extract(corrupt, staging) }; assertTrue(isEmpty(staging))
    }
}
