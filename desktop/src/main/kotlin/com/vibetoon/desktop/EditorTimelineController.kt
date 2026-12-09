package com.vibetoon.desktop

import com.vibetoon.domain.project.LayerFrameTimeline
import com.vibetoon.nativebridge.LayerInfo

/** EDT-owned coordinator. Frame references describe original isolated PSD layers,
 * not GPU pixels. A draft is committed only after the asynchronous layer upload
 * has completed successfully. Never drive it from the render worker. */
internal class EditorTimelineController {
    enum class Action { PREVIOUS, NEXT, SEEK, ADD, DUPLICATE, DELETE, UNDO, REDO }
    private data class Pending(val model: LayerFrameTimeline, val target: Int)
    private var document: String? = null
    private var records: List<LayerInfo> = emptyList()
    private var timeline: LayerFrameTimeline? = null
    private var pending: Pending? = null

    fun clear() { document = null; records = emptyList(); timeline = null; pending = null }
    val busy get() = pending != null
    val canUndo get() = !busy && timeline?.canUndo == true
    val canRedo get() = !busy && timeline?.canRedo == true
    fun snapshot(): LayerFrameTimeline.Snapshot? = timeline?.snapshot()

    /** Called for committed and pending layer-panel updates, in EDT order. */
    fun sync(path: String?, panel: LayerPanelState) {
        if (path.isNullOrBlank() || panel.unavailable || !panel.loaded || !selectionConsistent(panel)) { clear(); return }
        val selected = selectedLayerRecord(panel)?.layer?.takeIf(::isPreviewable) ?: run { clear(); return }
        if (panel.layers.size > LayerFrameTimeline.MAX_LAYERS || panel.layers.map { it.id }.toSet().size != panel.layers.size) { clear(); return }
        if (document != path || records != panel.layers || timeline == null) {
            if (panel.selecting) { clear(); return }
            document = path; records = panel.layers.toList(); pending = null
            timeline = LayerFrameTimeline(records.map { it.id }, selected.id)
            return
        }
        if (panel.selecting) return
        val inFlight = pending
        if (inFlight != null) {
            pending = null
            if (panel.error == null && selected.id == inFlight.target) timeline = inFlight.model
            // Failure must not publish a frame whose image was never loaded.
            return
        }
        // A successful direct layer-panel selection assigns its layer to the current frame.
        if (panel.error == null && timeline?.snapshot()?.frames?.get(timeline!!.snapshot().position) != selected.id)
            timeline?.expose(selected.id)
    }

    /**
     * Select is the existing async preview route. Caller blocks while a stroke,
     * selection, metadata operation or export is active. Blank exposures cannot
     * yet be previewed and are rejected rather than displayed as a different layer.
     */
    fun apply(action: Action, panel: LayerPanelState, position: Int? = null, select: (Int) -> Boolean): Boolean {
        if (busy || panel.selecting || panel.unavailable || panel.error != null) return false
        val current = timeline ?: return false
        val selected = selectedLayerRecord(panel)?.layer ?: return false
        val draft = current.fork()
        val changed = when (action) {
            Action.PREVIOUS -> draft.step(-1)
            Action.NEXT -> draft.step(1)
            Action.SEEK -> if (position != null && position in draft.snapshot().frames.indices) draft.seek(position) else false
            // A new frame initially references the active layer, not a fabricated blank image.
            Action.ADD, Action.DUPLICATE -> draft.insertAfter(true)
            Action.DELETE -> draft.deleteCurrent()
            Action.UNDO -> draft.undo()
            Action.REDO -> draft.redo()
        }
        if (!changed) return false
        val state = draft.snapshot()
        val target = state.frames[state.position] ?: return false
        val index = panel.layers.indexOfFirst { it.id == target && isPreviewable(it) }
        if (index < 0) return false
        if (selected.id == target) timeline = draft
        else {
            pending = Pending(draft, target)
            if (!select(index)) { pending = null; return false }
        }
        return true
    }
}
