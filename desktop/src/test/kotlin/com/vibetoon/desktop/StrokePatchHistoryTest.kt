package com.vibetoon.desktop

import kotlin.test.*

class StrokePatchHistoryTest {
    private val t = StrokePatchHistory.Target("doc", 1, 7, 2, 2)
    private fun p(value: Int) = StrokePatchHistory.Patch(0, 0, 1, 1, ByteArray(4) { value.toByte() })
    @Test fun undoRedoCopiesPixelsAndInvalidatesRedo() {
        val h = StrokePatchHistory(16, 2); h.reset(t)
        val before = p(1); val after = p(2); assertTrue(h.record(t, before, after)); before.rgba[0] = 9
        assertTrue(h.move(t, false) { assertEquals(1, it.rgba[0].toInt()); it.rgba[0] = 8; true })
        assertTrue(h.move(t, true) { assertEquals(2, it.rgba[0].toInt()); true })
        assertTrue(h.move(t, false) { true }); assertTrue(h.record(t, p(3), p(4))); assertFalse(h.canRedo)
    }
    @Test fun budgetEvictionAndUnrecordedChangesClearChain() {
        val h = StrokePatchHistory(8, 4); h.reset(t)
        assertTrue(h.record(t, p(1), p(2))); assertTrue(h.record(t, p(2), p(3)))
        assertEquals(8, h.retainedBytes); assertTrue(h.move(t, false) { assertEquals(2, it.rgba[0].toInt()); true }); assertFalse(h.canUndo)
        assertFalse(h.record(t, StrokePatchHistory.Patch(0, 0, 2, 2, ByteArray(16)), StrokePatchHistory.Patch(0, 0, 2, 2, ByteArray(16))))
        assertEquals(0, h.retainedBytes); assertFalse(h.canRedo)
    }
    @Test fun targetGenerationAndRestoreFailureNeverAdvance() {
        val h = StrokePatchHistory(); h.reset(t); assertTrue(h.record(t, p(1), p(2)))
        assertFalse(h.move(t.copy(generation = 8), false) { fail("wrong target") }); assertTrue(h.canUndo)
        assertFalse(h.move(t, false) { false }); assertFalse(h.canUndo); assertEquals(0, h.retainedBytes)
        h.reset(t.copy(layer = 2)); assertFalse(h.record(t, p(1), p(2))); assertFalse(h.canUndo)
    }
    @Test fun exactDefaultByteBudgetAndOneRowOver() {
        val h = StrokePatchHistory(); val target = t.copy(width = 2049, height = 1024); h.reset(target)
        val exact = StrokePatchHistory.Patch(0, 0, 2048, 1024, ByteArray(2048 * 1024 * 4))
        assertTrue(h.record(target, exact, exact)); assertEquals(16 * 1024 * 1024, h.retainedBytes)
        val over = StrokePatchHistory.Patch(0, 0, 2049, 1024, ByteArray(2049 * 1024 * 4))
        assertFalse(h.record(target, over, over)); assertEquals(0, h.retainedBytes); assertFalse(h.canUndo)
    }
    @Test fun defaultEntryLimitEvictsOldestAndResetRejectsStaleGeneration() {
        val h = StrokePatchHistory(); h.reset(t)
        repeat(129) { assertTrue(h.record(t, p(it), p(it + 1))) }
        assertEquals(128 * 8, h.retainedBytes)
        repeat(128) { assertTrue(h.move(t, false) { true }) }
        assertFalse(h.canUndo); assertTrue(h.canRedo)
        h.reset(t.copy(generation = t.generation + 1))
        assertFalse(h.move(t, true) { fail("stale generation must not restore") })
        assertFalse(h.canRedo); assertEquals(0, h.retainedBytes)
        assertTrue(h.record(t.copy(generation = t.generation + 1), p(1), p(2)))
    }
    @Test fun invalidRectAndRestoreExceptionDiscardHistory() {
        val h = StrokePatchHistory(); h.reset(t); assertTrue(h.record(t, p(1), p(2)))
        assertFailsWith<IllegalStateException> { h.move(t, false) { error("failed") } }; assertFalse(h.canUndo)
        assertTrue(h.record(t, p(1), p(2)))
        assertFailsWith<AssertionError> { h.move(t, false) { throw AssertionError("restore failed") } }; assertFalse(h.canUndo)
        assertTrue(h.record(t, p(1), p(2)))
        assertFalse(h.record(t, p(1).copy(x = Int.MAX_VALUE), p(2))); assertFalse(h.canUndo)
        val huge = t.copy(width = Int.MAX_VALUE, height = Int.MAX_VALUE); h.reset(huge)
        val malformed = StrokePatchHistory.Patch(0, 0, 1 shl 30, 1 shl 30, ByteArray(0))
        assertFalse(h.record(huge, malformed, malformed))
    }
}
