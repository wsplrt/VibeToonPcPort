package com.vibetoon.domain.project

/**
 * S3 MVP slice: synchronous, single-owner state transitions only.
 * Does not own PSD handles or perform I/O, persistence, rendering or UI dispatch.
 * The caller supplies an already loaded list and serializes all calls.
 */
class LayerSelectionController {
    enum class Error { INVALID_PROJECT, DUPLICATE_LAYERS, NO_OPEN_PROJECT, UNKNOWN_LAYER }

    var selection: ProjectSelection = ProjectSelection.Closed
        private set
    var error: Error? = null
        private set

    /** Invalid input leaves the previous selection intact. */
    fun open(projectId: String, layers: List<LayerSummary>): Boolean {
        if (projectId.isBlank()) return reject(Error.INVALID_PROJECT)
        if (hasDuplicateIds(layers)) return reject(Error.DUPLICATE_LAYERS)
        selection = ProjectSelection.Open.create(projectId, layers)
        error = null
        return true
    }

    /** A null id explicitly clears the selection. */
    fun select(id: Int?): Boolean {
        val current = selection as? ProjectSelection.Open ?: return reject(Error.NO_OPEN_PROJECT)
        if (id != null && current.layers.none { it.id == id }) return reject(Error.UNKNOWN_LAYER)
        selection = current.select(id)
        error = null
        return true
    }

    /** Retains the selected id when it still exists; validation failures keep the old snapshot. */
    fun updateLayers(layers: List<LayerSummary>): Boolean {
        val current = selection as? ProjectSelection.Open ?: return reject(Error.NO_OPEN_PROJECT)
        if (hasDuplicateIds(layers)) return reject(Error.DUPLICATE_LAYERS)
        selection = current.updateLayers(layers)
        error = null
        return true
    }

    fun close() {
        selection = ProjectSelection.Closed
        error = null
    }

    fun clearError() { error = null }

    private fun reject(reason: Error): Boolean { error = reason; return false }
    private fun hasDuplicateIds(layers: List<LayerSummary>): Boolean = layers.map { it.id }.toSet().size != layers.size
}
