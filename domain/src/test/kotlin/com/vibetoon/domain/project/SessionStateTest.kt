package com.vibetoon.domain.project

import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SessionStateTest {
    private fun state() = SessionState("документ", listOf(SessionLayer(7, "слой 🎨"), SessionLayer(2, "two")), 7, SessionTool.BRUSH)
    @Test fun codecRoundTripAndStrictValidation() {
        val source = state(); val bytes = SessionStateCodec.encode(source)
        assertEquals(source, SessionStateCodec.decode(bytes))
        for (n in 0 until bytes.size) assertFailsWith<IOException> { SessionStateCodec.decode(bytes.copyOf(n)) }
        assertFailsWith<IOException> { SessionStateCodec.decode(bytes + 0) }
        assertFailsWith<IOException> { SessionStateCodec.decode(ByteArray(SessionStateCodec.MAX_BYTES + 1)) }
        val version = bytes.copyOf(); version[7] = 99
        assertFailsWith<IOException> { SessionStateCodec.decode(version) }
        assertFails { SessionStateCodec.encode(source.copy(selectedId = 999)) }
        assertFails { SessionStateCodec.encode(source.copy(layers = listOf(SessionLayer(1, "x"), SessionLayer(1, "y")))) }
        assertFails { SessionStateCodec.encode(source.copy(documentId = " ")) }
        assertFails { SessionStateCodec.encode(source.copy(documentId = "x".repeat(1025))) }
        assertFails { SessionStateCodec.encode(source.copy(documentId = "\uD800")) }
    }
    @Test fun diskRoundTripDoesNotOverwriteOrApplyCorruption() {
        val root = Files.createTempDirectory("session test with spaces ")
        try {
            val path = root.resolve("session with spaces.vts")
            val s = state(); SessionStateFile.saveNew(path, s)
            assertEquals(s, SessionStateFile.load(path))
            val before = Files.readAllBytes(path)
            assertFailsWith<IOException> { SessionStateFile.saveNew(path, s.copy(selectedId = null)) }
            assertContentEquals(before, Files.readAllBytes(path))
            Files.write(path, byteArrayOf(1, 2, 3))
            assertFailsWith<IOException> { SessionStateFile.load(path) }
            assertFails { SessionStateFile.saveNew(root.resolve("invalid"), s.copy(selectedId = 99)) }
            assertFalse(Files.exists(root.resolve("invalid")))
        } finally { Files.walk(root).use { it.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) } }
    }
    @Test fun historyIsBoundedAndBranchesWithoutTouchingSource() {
        val layers = mutableListOf(SessionLayer(1, "one"), SessionLayer(2, "two"))
        val a = SessionState("doc", layers, 1, SessionTool.BRUSH)
        val history = SessionHistory(a, 4096, 2)
        layers.clear()
        assertEquals(2, history.state().layers.size)
        val b = history.state().copy(selectedId = 2)
        val c = b.copy(tool = SessionTool.ERASER)
        assertFalse(history.undo()); assertFalse(history.redo())
        assertTrue(history.change(b)); assertTrue(history.change(c)); assertFalse(history.change(c))
        assertTrue(history.undo()); assertEquals(b, history.state()); assertTrue(history.redo()); assertEquals(c, history.state())
        assertTrue(history.undo()); assertTrue(history.change(b.copy(selectedId = null)))
        assertFalse(history.canRedo)
        assertTrue(history.undo()); assertTrue(history.undo()); assertFalse(history.undo())
        assertFails { history.change(a.copy(documentId = "another")) }
        history.clearHistory(); assertFalse(history.canUndo); assertFalse(history.canRedo)
        assertEquals(SessionStateCodec.encode(history.state()).size, history.retainedBytes)
    }
    @Test fun markerRoundTripsWithoutChangingOldToolCodes() {
        val base = SessionState("x", emptyList(), null, SessionTool.BRUSH)
        for ((tool, code) in listOf(SessionTool.BRUSH to 0, SessionTool.ERASER to 1, SessionTool.MARKER to 2)) {
            val bytes = SessionStateCodec.encode(base.copy(tool = tool))
            assertEquals(code, bytes.last().toInt())
            assertEquals(tool, SessionStateCodec.decode(bytes).tool)
        }
    }
    @Test fun historyBudgetEvictsAndRejectsAtomically() {
        val a = SessionState("doc", emptyList(), null, SessionTool.BRUSH)
        val b = a.copy(tool = SessionTool.ERASER)
        val budget = SessionStateCodec.encode(a).size
        assertFails { SessionHistory(a, 64 * 1024 * 1024 + 1, 10) }
        assertFails { SessionHistory(a, budget, 0) }
        val h = SessionHistory(a, budget, 10)
        assertTrue(h.change(b)); assertEquals(b, h.state()); assertFalse(h.canUndo)
        val large = b.copy(layers = listOf(SessionLayer(2, "long name")))
        assertFails { h.change(large) }; assertEquals(b, h.state()); assertEquals(budget, h.retainedBytes)
    }
    @Test fun ioRejectsSymlinkAndNonRegularWhenSupported() {
        val root = Files.createTempDirectory("session links ")
        try {
            val target = root.resolve("target"); SessionStateFile.saveNew(target, state())
            val link = root.resolve("link")
            val created = try { Files.createSymbolicLink(link, target); true }
                catch (_: UnsupportedOperationException) { false }
                catch (_: IOException) { false }
                catch (_: SecurityException) { false }
            if (created) {
                assertFailsWith<IOException> { SessionStateFile.load(link) }
                assertFailsWith<IOException> { SessionStateFile.saveNew(link, state()) }
                assertEquals(state(), SessionStateFile.load(target))
            }
            assertFailsWith<IOException> { SessionStateFile.load(root) }
        } finally { Files.walk(root).use { it.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) } }
    }
    @Test fun malformedFlagsAndInvalidUtf8AreRejected() {
        val empty = SessionState("x", emptyList(), null, SessionTool.BRUSH)
        val bytes = SessionStateCodec.encode(empty)
        val flag = bytes.copyOf(); flag[17] = 2
        assertFailsWith<IOException> { SessionStateCodec.decode(flag) }
        val tool = bytes.copyOf(); tool[18] = 3
        assertFailsWith<IOException> { SessionStateCodec.decode(tool) }
        val utf = bytes.copyOf(); utf[12] = 0xff.toByte()
        assertFailsWith<IOException> { SessionStateCodec.decode(utf) }
    }
    @Test fun atomicNewFileRoundTripsAndRefusesExistingTarget() {
        val root = Files.createTempDirectory("session atomic spaces ")
        try {
            val target = root.resolve("metadata.vtpc")
            SessionStateFile.saveAtomicNew(target, state())
            val before = Files.readAllBytes(target)
            assertEquals(state(), SessionStateFile.load(target))
            assertFailsWith<IOException> { SessionStateFile.saveAtomicNew(target, state().copy(selectedId = null)) }
            assertContentEquals(before, Files.readAllBytes(target))
            assertEquals(listOf("metadata.vtpc"), Files.list(root).use { it.map { p -> p.fileName.toString() }.toList() })
        } finally { Files.walk(root).use { it.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) } }
    }
}
