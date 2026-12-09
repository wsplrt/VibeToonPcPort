package com.vibetoon.domain.project

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.text.Normalizer
import java.util.Locale

/** Bounded staging only, not a project importer or a publication operation. */
object StagedZip {
    data class Limits(val entries: Int = 50_000, val bytes: Long = 4L * 1024 * 1024 * 1024,
                      val compressionRatio: Int = 200, val depth: Int = 64,
                      val pathKeyChars: Long = 4L * 1024 * 1024) {
        init { require(entries > 0 && bytes >= 0 && compressionRatio > 0 && depth in 1..1024 && pathKeyChars >= 0) }
    }

    /** Compare without overflow; zero-length payloads are allowed even with zero compressed bytes. */
    internal fun exceedsCompressionRatio(expanded: Long, compressed: Long, ratio: Int): Boolean {
        require(expanded >= 0 && compressed >= 0 && ratio > 0)
        if (expanded == 0L) return false
        if (compressed == 0L) return true
        return (expanded - 1) / compressed >= ratio.toLong()
    }

    /** Caller owns and must close the resulting staging directory. */
    class Stage internal constructor(val root: Path) : AutoCloseable {
        override fun close() { deleteTree(root) }
    }

    /**
     * Parent must be a private, trusted directory that cannot be modified by another actor
     * during extraction or cleanup. NIO checks below cannot eliminate Windows reparse-point
     * races; this is not safe for a staging parent writable by an adversary.
     */
    fun extract(archive: Path, parent: Path, limits: Limits = Limits()): Stage {
        checkDirectory(parent)
        val root = Files.createTempDirectory(parent, "vibetoon-import-")
        try {
            checkDirectory(root)
            val seen = HashMap<String, EntryName>()
            var entries = 0
            var bytes = 0L
            var pathKeyChars = 0L
            ZipFile.builder().setPath(archive).get().use { zip ->
                val all = zip.entries
                while (all.hasMoreElements()) {
                    val entry = all.nextElement()
                    if (++entries > limits.entries) throw IOException("ZIP entry limit exceeded")
                    validateType(entry)
                    if (!zip.canReadEntryData(entry)) throw IOException("Unsupported or encrypted ZIP entry")
                    val directory = entry.isDirectory
                    if (!directory) {
                        if (entry.size < 0 || entry.compressedSize < 0) throw IOException("ZIP entry sizes unavailable")
                        if (entry.size > limits.bytes - bytes) throw IOException("ZIP expanded size limit exceeded")
                        if (exceedsCompressionRatio(entry.size, entry.compressedSize, limits.compressionRatio))
                            throw IOException("ZIP compression ratio limit exceeded")
                    }
                    val path = DesktopArchivePath.normalize(entry.name, directory) ?: throw IOException("Invalid ZIP path")
                    val parts = path.split('/')
                    if (parts.size > limits.depth) throw IOException("ZIP path depth limit exceeded")
                    pathKeyChars = register(parts, directory, seen, pathKeyChars, limits.pathKeyChars)
                    var current = root
                    for (part in parts.dropLast(1)) {
                        current = current.resolve(part)
                        if (!Files.exists(current, NOFOLLOW_LINKS)) Files.createDirectory(current)
                        checkDirectory(current)
                    }
                    val target = current.resolve(parts.last())
                    if (directory) {
                        if (!Files.exists(target, NOFOLLOW_LINKS)) Files.createDirectory(target)
                        checkDirectory(target)
                    } else {
                        zip.getInputStream(entry).use { input ->
                            Files.newOutputStream(target, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { output ->
                                val crc = java.util.zip.CRC32()
                                var entryBytes = 0L
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Interrupted")
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    if (n == 0) throw IOException("ZIP decoder made no progress")
                                    if (n.toLong() > limits.bytes - bytes) throw IOException("ZIP expanded size limit exceeded")
                                    bytes += n
                                    entryBytes += n
                                    if (exceedsCompressionRatio(entryBytes, entry.compressedSize, limits.compressionRatio))
                                        throw IOException("ZIP compression ratio limit exceeded")
                                    crc.update(buffer, 0, n)
                                    output.write(buffer, 0, n)
                                }
                                if (entry.size >= 0 && entryBytes != entry.size || entry.crc >= 0 && crc.value != entry.crc)
                                    throw IOException("ZIP size or CRC mismatch")
                            }
                        }
                    }
                }
            }
            return Stage(root)
        } catch (e: Throwable) {
            try { deleteTree(root) } catch (cleanup: Throwable) { if (cleanup !== e) e.addSuppressed(cleanup) }
            throw e
        }
    }

    private data class EntryName(val original: String, val directory: Boolean, var explicit: Boolean)
    private fun key(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).uppercase(Locale.ROOT)
    // Bound retained original + folded prefix characters, including implicit directories.
    // This is not an upper bound on ZIP library metadata, object overhead or total RSS.
    private fun register(parts: List<String>, directory: Boolean, seen: MutableMap<String, EntryName>,
                         used: Long, limit: Long): Long {
        var retained = used
        for (i in parts.indices) {
            val prefix = parts.take(i + 1).joinToString("/")
            val dir = i != parts.lastIndex || directory
            val explicit = i == parts.lastIndex
            val k = key(prefix)
            val old = seen[k]
            if (old == null) {
                val cost = prefix.length.toLong() + k.length.toLong()
                if (cost > limit - retained) throw IOException("ZIP path metadata limit exceeded")
                retained += cost
                seen[k] = EntryName(prefix, dir, explicit)
            } else {
                if (old.original != prefix || old.directory != dir || (old.explicit && explicit)) throw IOException("ZIP path collision")
                if (explicit) old.explicit = true
            }
        }
        return retained
    }

    private fun validateType(entry: ZipArchiveEntry) {
        // Reject symlinks and all known Unix special types. Zero type means unspecified.
        val mode = entry.unixMode and 0xF000
        val expected = if (entry.isDirectory) 0x4000 else 0x8000
        if (entry.isUnixSymlink || (mode != 0 && mode != expected) || (entry.externalAttributes and 0x400L) != 0L)
            throw IOException("Unsupported link, reparse point or special entry")
    }

    private fun checkDirectory(path: Path) {
        val a = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!a.isDirectory || a.isSymbolicLink || a.isOther) throw IOException("Unsafe staging directory")
    }

    private fun deleteTree(root: Path) {
        if (!Files.exists(root, NOFOLLOW_LINKS)) return
        Files.walkFileTree(root, object : java.nio.file.SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): java.nio.file.FileVisitResult {
                Files.delete(file); return java.nio.file.FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, exc: IOException?): java.nio.file.FileVisitResult {
                if (exc != null) throw exc
                Files.delete(dir); return java.nio.file.FileVisitResult.CONTINUE
            }
        })
    }
}
