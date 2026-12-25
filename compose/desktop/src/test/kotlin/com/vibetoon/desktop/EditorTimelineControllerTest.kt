package com.vibetoon.desktop

import com.vibetoon.nativebridge.LayerInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EditorTimelineControllerTest {
    private fun layer(id: Int) = LayerInfo(id, "layer$id", 0, 0, 8, 8, 1f, true, 0, -1, "norm", false)
    private fun panel(index: Int): LayerPanelState {
        val state = DesktopLayerState(); check(state.open("doc", listOf(layer(4), layer(9))))
        check(state.selectPhysicalIndex(index)); return LayerPanelState.from(state)
    }
    @Test fun layerSelectionBindsCurrentFrameAndNavigationCommitsOnlyAfterUpload() {
        val c = EditorTimelineController(); val first = panel(0); val second = panel(1)
        c.sync("doc", first); assertEquals(listOf(4), c.snapshot()?.frames)
        assertTrue(c.apply(EditorTimelineController.Action.ADD, first) { error("same layer") })
        c.sync("doc", second); assertEquals(listOf(4, 9), c.snapshot()?.frames)
        var requested = -1
        assertTrue(c.apply(EditorTimelineController.Action.PREVIOUS, second) { requested = it; true })
        assertEquals(0, requested); assertTrue(c.busy); assertEquals(1, c.snapshot()?.position)
        c.sync("doc", second.copy(selecting = true)); assertTrue(c.busy)
        c.sync("doc", first); assertFalse(c.busy); assertEquals(0, c.snapshot()?.position)
        assertTrue(c.apply(EditorTimelineController.Action.NEXT, first) { requested = it; true })
        c.sync("doc", first.copy(error = "decode failed"))
        assertFalse(c.busy); assertEquals(0, c.snapshot()?.position)
        assertEquals(listOf(4, 9), c.snapshot()?.frames)
    }
    @Test fun undoRedoAndDeleteUseSameTransactionalSwitch() {
        val c = EditorTimelineController(); val first = panel(0); val second = panel(1)
        c.sync("doc", first); assertTrue(c.apply(EditorTimelineController.Action.DUPLICATE, first) { true })
        c.sync("doc", second); assertTrue(c.canUndo)
        assertTrue(c.apply(EditorTimelineController.Action.UNDO, second) { assertEquals(0, it); true })
        assertTrue(c.busy); c.sync("doc", first)
        assertEquals(listOf(4, 4), c.snapshot()?.frames); assertTrue(c.canRedo)
        assertTrue(c.apply(EditorTimelineController.Action.REDO, first) { assertEquals(1, it); true })
        c.sync("doc", second); assertEquals(listOf(4, 9), c.snapshot()?.frames)
        assertTrue(c.apply(EditorTimelineController.Action.DELETE, second) { assertEquals(0, it); true })
        c.sync("doc", first); assertEquals(listOf(4), c.snapshot()?.frames)
    }
    @Test fun unavailableOrChangedIdentityInvalidatesAndLimitsAreRespected() {
        val c = EditorTimelineController(); val first = panel(0); c.sync("doc", first)
        repeat(299) { assertTrue(c.apply(EditorTimelineController.Action.ADD, first) { error("same layer") }) }
        assertFalse(c.apply(EditorTimelineController.Action.ADD, first) { true })
        assertEquals(300, c.snapshot()?.frames?.size)
        c.sync("doc", first.copy(unavailable = true)); assertNull(c.snapshot())
        c.sync("other doc", first); assertEquals(listOf(4), c.snapshot()?.frames)
    }
    @Test fun seededMixedSelectionAndHistoryKeepsFrameAndPreviewAligned() {
        val random = kotlin.random.Random(72811)
        val c = EditorTimelineController(); var panel = panel(0); c.sync("doc", panel)
        val choices = EditorTimelineController.Action.entries
        repeat(5000) {
            if (random.nextInt(5) == 0) {
                panel = panel(random.nextInt(2)); c.sync("doc", panel)
            } else {
                val before = c.snapshot()!!
                val action = choices[random.nextInt(choices.size)]
                var requested: Int? = null
                val result = c.apply(action, panel, random.nextInt(before.frames.size)) { requested = it; true }
                if (c.busy) {
                    assertTrue(result); assertEquals(before, c.snapshot())
                    c.sync("doc", panel.copy(selecting = true))
                    if (random.nextInt(4) == 0) {
                        c.sync("doc", panel.copy(error = "decode failed"))
                        assertEquals(before, c.snapshot())
                    } else {
                        panel = panel(checkNotNull(requested)); c.sync("doc", panel)
                    }
                }
            }
            assertFalse(c.busy)
            val state = c.snapshot()!!
            assertTrue(state.frames.size in 1..300)
            assertEquals(selectedLayerRecord(panel)!!.layer.id, state.frames[state.position])
        }
    }
    @Test fun directSeekRejectsInvalidIndexAndCommitsAfterUpload() {
        val c = EditorTimelineController(); val first = panel(0); val second = panel(1)
        c.sync("doc", first); repeat(2) { assertTrue(c.apply(EditorTimelineController.Action.ADD, first) { true }) }
        c.sync("doc", second)
        assertFalse(c.apply(EditorTimelineController.Action.SEEK, second, -1) { true })
        assertFalse(c.apply(EditorTimelineController.Action.SEEK, second, 3) { true })
        assertTrue(c.apply(EditorTimelineController.Action.SEEK, second, 0) { assertEquals(0, it); true })
        assertTrue(c.busy); assertEquals(2, c.snapshot()?.position)
        c.sync("doc", first); assertEquals(0, c.snapshot()?.position); assertFalse(c.busy)
        assertTrue(c.apply(EditorTimelineController.Action.SEEK, first, 1) { error("same exposure must not reload") })
        assertEquals(1, c.snapshot()?.position)
    }
    @Test fun refusedOrReentrantSelectionDoesNotStrandDraft() {
        val c = EditorTimelineController(); val first = panel(0); val second = panel(1)
        c.sync("doc", first); assertTrue(c.apply(EditorTimelineController.Action.ADD, first) { true })
        c.sync("doc", second)
        assertFalse(c.apply(EditorTimelineController.Action.PREVIOUS, second) { false })
        assertFalse(c.busy); assertEquals(1, c.snapshot()?.position)
        assertTrue(c.apply(EditorTimelineController.Action.PREVIOUS, second) {
            c.sync("doc", second.copy(selecting = true)); true
        })
        assertTrue(c.busy); c.sync("doc", first)
        assertFalse(c.busy); assertEquals(0, c.snapshot()?.position)
    }
}
