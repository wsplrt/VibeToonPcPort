package com.vibetoon.domain.project

import java.util.Collections

/**
 * Experimental single-owner, in-memory exposure model, independent of the desktop
 * static preview. Each frame references at most one source layer ID, or is blank.
 * It owns no pixels, renderer, PSD handle, playback, file format or export path.
 * Layer identities are frozen for the life of this model; replace the model when
 * the document or its layer list changes. No reference implies editable pixels.
 */
class LayerFrameTimeline(layerIds: List<Int>, initialLayer: Int? = null) {
    companion object {
        const val MAX_LAYERS = 128
        const val MAX_FRAMES = 300
        const val MAX_UNDO = 128

        /** Seed from one committed selection snapshot; future selection changes do not mutate it. */
        fun fromSelection(selection: ProjectSelection.Open): LayerFrameTimeline =
            LayerFrameTimeline(selection.layers.map { it.id }, selection.selectedLayerId)
    }

    data class Snapshot internal constructor(val frames: List<Int?>, val position: Int)

    private val layers: Set<Int>
    private var frames: List<Int?>
    private var position = 0
    private val undo = ArrayDeque<Snapshot>()
    private val redo = ArrayDeque<Snapshot>()

    init {
        require(layerIds.size <= MAX_LAYERS && layerIds.toSet().size == layerIds.size) { "Invalid timeline layers" }
        layers = layerIds.toSet()
        require(initialLayer == null || initialLayer in layers) { "Unknown timeline layer" }
        frames = immutable(listOf(initialLayer))
    }

    /** Returned list cannot mutate the live model. Navigation itself is not an edit. */
    fun snapshot(): Snapshot = Snapshot(frames, position)

    /** Transactional draft for an asynchronous preview switch; snapshots share only immutable lists. */
    fun fork(): LayerFrameTimeline {
        val copy = LayerFrameTimeline(layers.toList())
        copy.frames = frames; copy.position = position
        copy.undo.addAll(undo); copy.redo.addAll(redo)
        return copy
    }
    val canUndo: Boolean get() = undo.isNotEmpty()
    val canRedo: Boolean get() = redo.isNotEmpty()

    fun seek(index: Int): Boolean {
        require(index in frames.indices) { "Invalid frame index" }
        if (index == position) return false
        position = index
        return true
    }
    fun step(direction: Int): Boolean {
        require(direction == -1 || direction == 1) { "Direction must be -1 or 1" }
        val next = position + direction // position is always in 0..299
        return if (next in frames.indices) seek(next) else false
    }

    /** Set the current frame to a known layer reference, or to blank. */
    fun expose(layer: Int?): Boolean {
        require(layer == null || layer in layers) { "Unknown timeline layer" }
        if (frames[position] == layer) return false
        val next = frames.toMutableList(); next[position] = layer
        edit(next, position)
        return true
    }

    /** Insert a blank or a reference copy after the current frame, selecting it. */
    fun insertAfter(copyExposure: Boolean): Boolean {
        if (frames.size == MAX_FRAMES) return false
        val next = frames.toMutableList()
        next.add(position + 1, if (copyExposure) frames[position] else null)
        edit(next, position + 1)
        return true
    }

    /** Keep at least one frame; deleting selects the nearest surviving frame. */
    fun deleteCurrent(): Boolean {
        if (frames.size == 1) return false
        val next = frames.toMutableList(); next.removeAt(position)
        edit(next, position.coerceAtMost(next.lastIndex))
        return true
    }

    fun undo(): Boolean = move(undo, redo)
    fun redo(): Boolean = move(redo, undo)

    private fun edit(next: List<Int?>, nextPosition: Int) {
        val frozen = immutable(next) // allocate before modifying history
        val previous = snapshot()
        undo.addLast(previous)
        while (undo.size > MAX_UNDO) undo.removeFirst()
        redo.clear()
        frames = frozen; position = nextPosition
    }
    private fun move(from: ArrayDeque<Snapshot>, to: ArrayDeque<Snapshot>): Boolean {
        if (from.isEmpty()) return false
        to.addLast(snapshot())
        val next = from.removeLast()
        frames = next.frames; position = next.position
        return true
    }
    private fun immutable(source: List<Int?>): List<Int?> = Collections.unmodifiableList(ArrayList(source))
}
