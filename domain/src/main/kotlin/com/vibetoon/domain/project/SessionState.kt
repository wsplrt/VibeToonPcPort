package com.vibetoon.domain.project

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE

/** Metadata-only working-session interchange, not a PSD/project document or stroke persistence.
 * Callers must not mutate the layer list during encoding. */
data class SessionLayer(val id: Int, val name: String)
data class SessionState(val documentId: String, val layers: List<SessionLayer>, val selectedId: Int?, val tool: SessionTool)
enum class SessionTool { BRUSH, ERASER, MARKER }

/** Versioned, bounded format. A session never opens its documentId as a path. */
object SessionStateCodec {
    private const val MAGIC = 0x56545332 // VTS2, separate from LayerSelectionSnapshot
    private const val VERSION = 1
    const val MAX_BYTES = 1024 * 1024
    private const val MAX_LAYERS = 512
    private const val MAX_TEXT = 1024

    fun encode(state: SessionState): ByteArray {
        require(state.documentId.isNotBlank() && state.layers.size <= MAX_LAYERS)
        require(state.layers.map { it.id }.toSet().size == state.layers.size)
        require(state.selectedId == null || state.layers.any { it.id == state.selectedId })
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC); out.writeInt(VERSION)
            writeText(out, state.documentId)
            out.writeInt(state.layers.size)
            for (layer in state.layers) { out.writeInt(layer.id); writeText(out, layer.name) }
            out.writeBoolean(state.selectedId != null)
            if (state.selectedId != null) out.writeInt(state.selectedId)
            out.writeByte(when (state.tool) { SessionTool.BRUSH -> 0; SessionTool.ERASER -> 1; SessionTool.MARKER -> 2 })
        }
        return bytes.toByteArray().also { require(it.size <= MAX_BYTES) }
    }

    /** Rejects malformed, truncated, oversized and unknown-version data as an IOException. */
    fun decode(bytes: ByteArray): SessionState {
        if (bytes.size > MAX_BYTES) throw IOException("Session exceeds size limit")
        try {
            val input = DataInputStream(ByteArrayInputStream(bytes))
            if (input.readInt() != MAGIC || input.readInt() != VERSION) throw IOException("Unknown session format")
            val doc = readText(input)
            val count = input.readInt()
            if (count !in 0..MAX_LAYERS) throw IOException("Invalid session layer count")
            val layers = ArrayList<SessionLayer>(count)
            repeat(count) { layers.add(SessionLayer(input.readInt(), readText(input))) }
            val selected = when (input.readUnsignedByte()) { 0 -> null; 1 -> input.readInt(); else -> throw IOException("Invalid selection flag") }
            val tool = when (input.readUnsignedByte()) { 0 -> SessionTool.BRUSH; 1 -> SessionTool.ERASER; 2 -> SessionTool.MARKER; else -> throw IOException("Invalid tool") }
            if (input.available() != 0) throw IOException("Trailing session bytes")
            val state = SessionState(doc, java.util.Collections.unmodifiableList(layers), selected, tool)
            // Reuse semantic validation; no caller-visible partial state.
            require(doc.isNotBlank() && layers.map { it.id }.toSet().size == layers.size)
            require(selected == null || layers.any { it.id == selected })
            return state
        } catch (e: IllegalArgumentException) { throw IOException("Invalid session data", e) }
    }

    private fun writeText(out: DataOutputStream, text: String) {
        val encoded = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text))
        require(encoded.remaining() <= MAX_TEXT)
        out.writeInt(encoded.remaining())
        val data = ByteArray(encoded.remaining()); encoded.get(data); out.write(data)
    }
    private fun readText(input: DataInputStream): String {
        val n = input.readInt()
        if (n !in 0..MAX_TEXT || n > input.available()) throw IOException("Invalid session text length")
        val data = ByteArray(n); input.readFully(data)
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString()
    }
}

/** Explicit I/O API; requires a private trusted parent, not safe against hostile filesystem races. */
object SessionStateFile {
    /** Never intentionally overwrites. A crash can leave a partial file; this is not atomic publication. */
    fun saveNew(path: Path, state: SessionState) {
        val bytes = SessionStateCodec.encode(state) // validation before file creation
        var created = false
        try {
            Files.newOutputStream(path, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { out ->
                created = true
                out.write(bytes)
            }
        } catch (e: Throwable) {
            if (created) try { Files.deleteIfExists(path) } catch (cleanup: Throwable) { if (cleanup !== e) e.addSuppressed(cleanup) }
            throw e
        }
    }
    /**
     * Publish a new file atomically via a hard link to a completed temporary file.
     * Requires a private trusted directory and same-filesystem hard-link support; fails
     * rather than falling back to a partial or overwriting move. Atomic visibility is
     * not crash durability: no file/directory fsync is attempted. A crash may leave a temp.
     */
    fun saveAtomicNew(path: Path, state: SessionState) {
        val bytes = SessionStateCodec.encode(state)
        val target = path.toAbsolutePath().normalize()
        val parent = target.parent ?: throw IOException("Missing session parent")
        val tmp = Files.createTempFile(parent, ".vtpc-", ".tmp")
        var primary: Throwable? = null
        try {
            Files.newOutputStream(tmp, WRITE, NOFOLLOW_LINKS).use { it.write(bytes) }
            // createLink is create-new: it cannot replace an existing target, including a symlink.
            Files.createLink(target, tmp)
        } catch (e: Throwable) { primary = e; throw e }
        finally {
            try { Files.deleteIfExists(tmp) }
            catch (e: Throwable) {
                if (primary == null) throw e
                if (primary !== e) primary.addSuppressed(e)
            }
        }
    }
    fun load(path: Path): SessionState {
        val attrs = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!attrs.isRegularFile || attrs.isSymbolicLink || attrs.size() > SessionStateCodec.MAX_BYTES)
            throw IOException("Unsafe or oversized session file")
        Files.newInputStream(path, NOFOLLOW_LINKS).use { input ->
            val bytes = input.readNBytes(SessionStateCodec.MAX_BYTES + 1)
            return SessionStateCodec.decode(bytes)
        }
    }
}
