package com.vibetoon.domain.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** In-memory references only; these tests do not render, play back or persist frames. */
class LayerFrameTimelineTest {
    @Test fun navigationInsertionDeletionAndExposure() {
        val t = LayerFrameTimeline(listOf(42, 7), 42)
        assertEquals(listOf(42), t.snapshot().frames)
        assertFalse(t.step(-1)); assertFalse(t.step(1)); assertFalse(t.deleteCurrent())
        assertTrue(t.insertAfter(true)); assertEquals(listOf(42, 42), t.snapshot().frames)
        assertEquals(1, t.snapshot().position)
        assertTrue(t.expose(7)); assertTrue(t.insertAfter(false))
        assertEquals(listOf(42, 7, null), t.snapshot().frames)
        assertTrue(t.step(-1)); assertEquals(1, t.snapshot().position)
        assertTrue(t.deleteCurrent()); assertEquals(listOf(42, null), t.snapshot().frames)
        assertEquals(1, t.snapshot().position)
        assertTrue(t.undo()); assertEquals(listOf(42, 7, null), t.snapshot().frames)
        assertEquals(1, t.snapshot().position)
        assertTrue(t.redo()); assertEquals(listOf(42, null), t.snapshot().frames)
    }

    @Test fun undoRedoBranchAndSeekDoNotPretendToEdit() {
        val t = LayerFrameTimeline(listOf(1, 2), 1)
        assertFalse(t.expose(1)); assertFalse(t.canUndo)
        assertTrue(t.insertAfter(true)); assertTrue(t.expose(2))
        assertTrue(t.undo()); assertEquals(listOf(1, 1), t.snapshot().frames)
        assertTrue(t.seek(0)); assertTrue(t.canRedo)
        assertTrue(t.redo()); assertEquals(listOf(1, 2), t.snapshot().frames)
        assertEquals(1, t.snapshot().position)
        assertTrue(t.undo()); assertEquals(0, t.snapshot().position)
        assertTrue(t.expose(null)); assertFalse(t.canRedo)
        assertEquals(listOf(null, 1), t.snapshot().frames)
    }

    @Test fun limitsValidationAndSnapshotsAreImmutable() {
        assertFailsWith<IllegalArgumentException> { LayerFrameTimeline(listOf(1, 1)) }
        assertFailsWith<IllegalArgumentException> { LayerFrameTimeline((0..128).toList()) }
        assertFailsWith<IllegalArgumentException> { LayerFrameTimeline(listOf(1), 2) }
        val ids = mutableListOf(1, 2)
        val t = LayerFrameTimeline(ids, 1); ids.clear()
        val before = t.snapshot()
        assertFailsWith<UnsupportedOperationException> { (before.frames as MutableList)[0] = 2 }
        assertFailsWith<IllegalArgumentException> { t.expose(3) }
        assertFailsWith<IllegalArgumentException> { t.seek(Int.MAX_VALUE) }
        assertFailsWith<IllegalArgumentException> { t.step(Int.MIN_VALUE) }
        assertEquals(before, t.snapshot())
        repeat(LayerFrameTimeline.MAX_FRAMES - 1) { assertTrue(t.insertAfter(false)) }
        assertFalse(t.insertAfter(false)); assertEquals(300, t.snapshot().frames.size)
        assertEquals(listOf(1), before.frames)
        var undone = 0
        while (t.undo()) undone++
        assertEquals(LayerFrameTimeline.MAX_UNDO, undone)
        assertEquals(300 - LayerFrameTimeline.MAX_UNDO, t.snapshot().frames.size)
        var redone = 0
        while (t.redo()) redone++
        assertEquals(LayerFrameTimeline.MAX_UNDO, redone)
        assertEquals(300, t.snapshot().frames.size)
    }

    @Test fun initialExposureComesFromCommittedLayerSelectionOnly() {
        val selection = ProjectSelection.Open.create("doc", listOf(LayerSummary(42, "A"), LayerSummary(7, "B"))).select(7)
        val t = LayerFrameTimeline.fromSelection(selection)
        assertEquals(listOf(7), t.snapshot().frames)
        selection.select(42) // A later selection is not silently applied to existing frames.
        assertEquals(listOf(7), t.snapshot().frames)
        assertTrue(t.expose(42)); assertTrue(t.undo()); assertEquals(listOf(7), t.snapshot().frames)
        assertEquals(listOf(null), LayerFrameTimeline.fromSelection(selection.select(null)).snapshot().frames)
    }

    @Test fun seededNavigationAndHistoryMatchReferenceModel() {
        val t = LayerFrameTimeline(listOf(1, 2), 1)
        data class Ref(val frames: List<Int?>, val at: Int)
        var ref = Ref(listOf(1), 0)
        val undo = mutableListOf<Ref>(); val redo = mutableListOf<Ref>()
        val random = kotlin.random.Random(20261207)
        fun edit(next: Ref) { undo.add(ref); if (undo.size > 128) undo.removeAt(0); redo.clear(); ref = next }
        repeat(20_000) {
            when (random.nextInt(6)) {
                0 -> { val n = random.nextInt(ref.frames.size); assertEquals(n != ref.at, t.seek(n)); ref = ref.copy(at = n) }
                1 -> {
                    val layer: Int? = listOf(null, 1, 2)[random.nextInt(3)]
                    val changed = ref.frames[ref.at] != layer
                    assertEquals(changed, t.expose(layer))
                    if (changed) { val f = ref.frames.toMutableList(); f[ref.at] = layer; edit(Ref(f, ref.at)) }
                }
                2 -> {
                    val copy = random.nextBoolean(); val allowed = ref.frames.size < 300
                    assertEquals(allowed, t.insertAfter(copy))
                    if (allowed) { val f = ref.frames.toMutableList(); f.add(ref.at + 1, if (copy) f[ref.at] else null); edit(Ref(f, ref.at + 1)) }
                }
                3 -> {
                    val allowed = ref.frames.size > 1; assertEquals(allowed, t.deleteCurrent())
                    if (allowed) { val f = ref.frames.toMutableList(); f.removeAt(ref.at); edit(Ref(f, ref.at.coerceAtMost(f.lastIndex))) }
                }
                4 -> {
                    val allowed = undo.isNotEmpty(); assertEquals(allowed, t.undo())
                    if (allowed) { redo.add(ref); ref = undo.removeAt(undo.lastIndex) }
                }
                else -> {
                    val allowed = redo.isNotEmpty(); assertEquals(allowed, t.redo())
                    if (allowed) { undo.add(ref); ref = redo.removeAt(redo.lastIndex) }
                }
            }
            assertEquals(ref.frames, t.snapshot().frames); assertEquals(ref.at, t.snapshot().position)
            assertEquals(undo.isNotEmpty(), t.canUndo); assertEquals(redo.isNotEmpty(), t.canRedo)
        }
    }

    @Test fun draftDoesNotChangeOriginalOrItsRedoChain() {
        val t = LayerFrameTimeline(listOf(1, 2), 1)
        assertTrue(t.insertAfter(true)); assertTrue(t.expose(2)); assertTrue(t.undo())
        val before = t.snapshot(); val draft = t.fork()
        assertTrue(draft.redo()); assertEquals(listOf(1, 2), draft.snapshot().frames)
        assertEquals(before, t.snapshot()); assertTrue(t.canRedo)
        assertTrue(draft.expose(null)); assertFalse(draft.canRedo); assertTrue(t.canRedo)
    }

    @Test fun blankDocumentAndInvalidChangesPreserveRedo() {
        val t = LayerFrameTimeline(emptyList())
        assertEquals(listOf(null), t.snapshot().frames)
        assertTrue(t.insertAfter(false)); assertTrue(t.undo()); assertTrue(t.canRedo)
        assertFailsWith<IllegalArgumentException> { t.expose(1) }
        assertFalse(t.deleteCurrent()); assertFalse(t.expose(null)); assertTrue(t.canRedo)
        assertTrue(t.redo()); assertEquals(listOf(null, null), t.snapshot().frames)
    }
}
