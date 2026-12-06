package com.vibetoon.desktop

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Deterministic bounded model comparison; this does not exercise a GL texture. */
class StrokePatchHistoryPropertyTest {
    private data class Entry(val before: Int, val after: Int)

    @Test fun seededEditsUndoRedoEvictionAndResetMatchReference() {
        val random = Random(617983)
        val history = StrokePatchHistory(64, 8)
        val target = StrokePatchHistory.Target("doc with spaces", 4, 987, 1, 1)
        history.reset(target)
        val entries = mutableListOf<Entry>()
        var cursor = 0
        var pixel = 0
        fun patch(v: Int) = StrokePatchHistory.Patch(0, 0, 1, 1, ByteArray(4) { v.toByte() })
        repeat(10_000) { step ->
            when (random.nextInt(10)) {
                in 0..4 -> {
                    val next = random.nextInt(256)
                    assertTrue(history.record(target, patch(pixel), patch(next)))
                    while (entries.size > cursor) entries.removeAt(entries.lastIndex)
                    if (entries.size == 8) { entries.removeAt(0); cursor-- }
                    entries.add(Entry(pixel, next)); cursor++; pixel = next
                }
                in 5..6 -> {
                    val expected = cursor > 0
                    assertEquals(expected, history.move(target, false) { pixel = it.rgba[0].toInt() and 255; true })
                    if (expected) { cursor--; assertEquals(entries[cursor].before, pixel) }
                }
                7 -> {
                    val expected = cursor < entries.size
                    assertEquals(expected, history.move(target, true) { pixel = it.rgba[0].toInt() and 255; true })
                    if (expected) { assertEquals(entries[cursor].after, pixel); cursor++ }
                }
                8 -> { history.reset(target); entries.clear(); cursor = 0 }
                else -> assertFalse(history.move(target.copy(generation = target.generation + 1), false) { error("stale restore") })
            }
            assertEquals(cursor > 0, history.canUndo, "undo at $step")
            assertEquals(cursor < entries.size, history.canRedo, "redo at $step")
            assertEquals(entries.size * 8, history.retainedBytes, "budget at $step")
        }
    }
}
