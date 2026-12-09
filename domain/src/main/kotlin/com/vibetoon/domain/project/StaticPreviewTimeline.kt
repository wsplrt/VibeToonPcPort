package com.vibetoon.domain.project

/**
 * A read-only marker for the selected layer in the isolated-preview shell.
 * Marker 0 is a UI placeholder, not a PSD animation frame, keyframe or export input.
 * Derived on demand; it owns no pixels, playback, native handles or persistence.
 */
data class StaticPreviewTimelineMarker(val layerId: Int, val layerName: String) {
    val markerIndex: Int get() = 0

    companion object {
        fun from(selection: ProjectSelection): StaticPreviewTimelineMarker? {
            val layer = (selection as? ProjectSelection.Open)?.selectedLayer ?: return null
            return StaticPreviewTimelineMarker(layer.id, layer.name)
        }
    }
}
