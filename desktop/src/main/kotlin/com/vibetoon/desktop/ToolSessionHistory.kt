package com.vibetoon.desktop

import com.vibetoon.domain.project.SessionHistory
import com.vibetoon.domain.project.SessionLayer
import com.vibetoon.domain.project.SessionState
import com.vibetoon.domain.project.SessionTool

/** EDT-owned history for the selected tool only, never strokes or layer selection. */
internal class ToolSessionHistory {
    private var history: SessionHistory? = null
    val canUndo: Boolean get() = history?.canUndo == true
    val canRedo: Boolean get() = history?.canRedo == true
    fun clear() { history = null }
    private fun toSessionTool(tool: StrokeTool) = when (tool) { StrokeTool.BRUSH -> SessionTool.BRUSH; StrokeTool.ERASER -> SessionTool.ERASER; StrokeTool.MARKER -> SessionTool.MARKER }
    private fun toStrokeTool(tool: SessionTool) = when (tool) { SessionTool.BRUSH -> StrokeTool.BRUSH; SessionTool.ERASER -> StrokeTool.ERASER; SessionTool.MARKER -> StrokeTool.MARKER }

    /** Any pending selection, error, document/layer change or invalid snapshot resets history. */
    fun sync(document: String?, panel: LayerPanelState, tool: StrokeTool) {
        val selected = inputPreviewLayer(panel)
        if (document.isNullOrBlank() || selected == null || panel.error != null || !selectionConsistent(panel)) { clear(); return }
        try {
            val next = SessionState(document, panel.layers.map { SessionLayer(it.id, it.name) }, selected.id, toSessionTool(tool))
            val current = history?.state()
            if (current == null || current.documentId != next.documentId || current.layers != next.layers ||
                current.selectedId != next.selectedId || current.tool != next.tool) history = SessionHistory(next)
        } catch (_: Exception) { clear() }
    }
    fun change(tool: StrokeTool) {
        try { history?.let { it.change(it.state().copy(tool = toSessionTool(tool))) } }
        catch (_: Exception) { clear() }
    }
    fun undo(): StrokeTool? = move { it.undo() }
    fun redo(): StrokeTool? = move { it.redo() }
    private inline fun move(action: (SessionHistory) -> Boolean): StrokeTool? {
        val h = history ?: return null
        return try { if (action(h)) toStrokeTool(h.state().tool) else null } catch (_: Exception) { clear(); null }
    }
    fun snapshot(): SessionState? = try { history?.state() } catch (_: Exception) { clear(); null }

    /** Only restore the tool when document, complete ID/name list and selection still match. */
    fun restore(saved: SessionState): StrokeTool? {
        val h = history ?: return null
        return try {
            val current = h.state()
            if (saved.documentId != current.documentId || saved.layers != current.layers || saved.selectedId != current.selectedId) return null
            h.change(saved)
            toStrokeTool(saved.tool)
        } catch (_: Exception) { clear(); null }
    }
}
