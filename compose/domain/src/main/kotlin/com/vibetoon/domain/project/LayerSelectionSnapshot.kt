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

/** Versioned in-memory selection bytes, not a project file or disk persistence. */
object LayerSelectionSnapshot {
    private const val MAGIC = 0x56545331 // VTS1
    private const val VERSION = 1
    private const val MAX_BYTES = 4096
    private const val MAX_STRING_BYTES = 1800

    data class Selected(val id: Int, val name: String)
    data class Snapshot(val projectId: String, val selected: Selected?)

    fun encode(selection: ProjectSelection.Open): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC); out.writeInt(VERSION)
            writeString(out, selection.projectId)
            val selected = selection.selectedLayer
            out.writeByte(if (selected == null) 0 else 1)
            if (selected != null) { out.writeInt(selected.id); writeString(out, selected.name) }
        }
        return bytes.toByteArray().also { require(it.size <= MAX_BYTES) { "Snapshot too large" } }
    }

    /** Returns null for corrupted, oversized or unsupported input; never partially applies it. */
    fun decode(bytes: ByteArray): Snapshot? {
        if (bytes.size > MAX_BYTES) return null
        return try {
            val input = DataInputStream(ByteArrayInputStream(bytes))
            if (input.readInt() != MAGIC || input.readInt() != VERSION) return null
            val projectId = readString(input)
            if (projectId.isBlank()) return null
            val selected = when (input.readUnsignedByte()) {
                0 -> null
                1 -> Selected(input.readInt(), readString(input))
                else -> return null
            }
            if (input.available() != 0) return null
            Snapshot(projectId, selected)
        } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }
    }

    private fun writeString(out: DataOutputStream, value: String) {
        val encoded = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(value))
        require(encoded.remaining() <= MAX_STRING_BYTES) { "Snapshot string too large" }
        val bytes = ByteArray(encoded.remaining()); encoded.get(bytes)
        out.writeInt(bytes.size); out.write(bytes)
    }
    private fun readString(input: DataInputStream): String {
        val length = input.readInt()
        require(length in 0..MAX_STRING_BYTES && length <= input.available()) { "Invalid string length" }
        val bytes = ByteArray(length); input.readFully(bytes)
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    }
}
