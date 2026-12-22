package com.vibetoon.desktop

import com.vibetoon.domain.project.SessionTool
import com.vibetoon.nativebridge.LayerInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ToolSessionHistoryTest {
    private fun layer(id: Int) = LayerInfo(id, "layer$id", 0, 0, 1, 1, 1f, true, 0, -1, "norm", false)
    private fun panel(index: Int = 0): LayerPanelState {
        val state = DesktopLayerState(); check(state.open("doc", listOf(layer(1), layer(2)))); check(state.selectPhysicalIndex(index))
        return LayerPanelState.from(state)
    }
    @Test fun toolUndoRedoAndResetsOnSelectionTransitions() {
        val h = ToolSessionHistory(); val a = panel()
        h.sync("doc", a, StrokeTool.BRUSH); h.change(StrokeTool.ERASER)
        assertTrue(h.canUndo); assertEquals(StrokeTool.BRUSH, h.undo()); assertTrue(h.canRedo)
        assertEquals(StrokeTool.ERASER, h.redo())
        h.sync("doc", a.copy(selecting = true), StrokeTool.ERASER)
        assertFalse(h.canUndo); assertNull(h.snapshot()); assertNull(h.undo())
        h.change(StrokeTool.MARKER) // pending edits are ignored
        h.sync("doc", a.copy(error = "invalid selection"), StrokeTool.ERASER)
        assertTrue(h.canUndo); assertEquals(StrokeTool.BRUSH, h.undo()); assertEquals(StrokeTool.ERASER, h.redo())
        h.sync("doc", panel(1), StrokeTool.ERASER); assertFalse(h.canUndo)
        h.change(StrokeTool.BRUSH); h.sync("doc", panel(1).copy(error = "recoverable error"), StrokeTool.BRUSH)
        assertTrue(h.canUndo); assertEquals(StrokeTool.ERASER, h.undo())
        h.sync("doc", panel(1).copy(unavailable = true), StrokeTool.ERASER); assertNull(h.snapshot())
    }
    @Test fun markerToolUndoRedoAndMetadataRestore() {
        val h = ToolSessionHistory(); h.sync("doc", panel(), StrokeTool.BRUSH)
        h.change(StrokeTool.MARKER)
        val saved = checkNotNull(h.snapshot()); assertEquals(SessionTool.MARKER, saved.tool)
        assertEquals(StrokeTool.BRUSH, h.undo()); assertEquals(StrokeTool.MARKER, h.redo())
        assertEquals(StrokeTool.BRUSH, h.undo()); assertEquals(StrokeTool.MARKER, h.restore(saved))
        assertEquals(StrokeTool.BRUSH, h.undo())
    }
    @Test fun pendingSelectionBlocksRestoreAndInvalidationNeverRevivesStaleHistory() {
        val h = ToolSessionHistory(); val original = panel()
        h.sync("doc", original, StrokeTool.BRUSH); h.change(StrokeTool.MARKER)
        val saved = checkNotNull(h.snapshot())
        h.sync("doc", original.copy(selecting = true), StrokeTool.MARKER)
        assertNull(h.restore(saved)); assertNull(h.undo()); assertNull(h.redo())
        h.sync("doc", original.copy(error = "invalid index"), StrokeTool.MARKER)
        assertTrue(h.canUndo); assertEquals(StrokeTool.BRUSH, h.undo())
        h.sync("doc", original.copy(unavailable = true), StrokeTool.BRUSH)
        h.sync("doc", original, StrokeTool.BRUSH)
        assertFalse(h.canUndo); assertNull(h.restore(saved.copy(selectedId = 2)))
        h.change(StrokeTool.ERASER)
        h.sync("doc", panel(1), StrokeTool.ERASER)
        assertFalse(h.canUndo); assertNull(h.restore(saved))
    }

    @Test fun restoreRejectsStaleDocumentLayersOrSelection() {
        val h = ToolSessionHistory(); h.sync("doc", panel(), StrokeTool.BRUSH)
        val saved = checkNotNull(h.snapshot()).copy(tool = SessionTool.ERASER)
        assertNull(h.restore(saved.copy(documentId = "different")))
        assertNull(h.restore(saved.copy(selectedId = 2)))
        assertNull(h.restore(saved.copy(layers = saved.layers.reversed())))
        assertEquals(StrokeTool.ERASER, h.restore(saved)); assertEquals(StrokeTool.BRUSH, h.undo())
        h.sync("other doc", panel(), StrokeTool.BRUSH); assertFalse(h.canUndo)
    }
}
