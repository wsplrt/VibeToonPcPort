package com.vibetoon.desktop

import com.vibetoon.nativebridge.LayerInfo
import com.vibetoon.domain.project.StaticPreviewTimelineMarker
import java.util.Collections
import kotlin.math.roundToInt

/**
 * Предел одного слоя для превью — 40 Mpx (160 МиБ RGBA). Раньше было 16 Mpx (64 МиБ), и
 * полноразмерные слои больших PSD (например 4800x7000) навсегда оставались «metadata only»:
 * их нельзя было ни показать в композите, ни рисовать по ним. Общий бюджет сессии всё равно
 * ограничивает, сколько таких слоёв держится в памяти одновременно.
 */
internal const val MAX_PREVIEW_PIXELS: Long = 40L * 1024 * 1024

/** Сколько байт занимает слой из [MAX_PREVIEW_PIXELS] — для человекочитаемых сообщений. */
internal val MAX_PREVIEW_BYTES_LABEL: String
    get() = "${MAX_PREVIEW_PIXELS * 4 / (1024 * 1024)} МиБ"
internal fun isPreviewable(layer: LayerInfo): Boolean = layer.kindCode == 0 && layer.width > 0 && layer.height > 0 &&
    layer.width.toLong() * layer.height.toLong() <= MAX_PREVIEW_PIXELS

/** Navigate physical record order, skipping records that cannot be previewed. Never wraps. */
internal fun adjacentPreviewableIndex(layers: List<LayerInfo>, selectedIndex: Int?, direction: Int): Int? {
    require(direction == -1 || direction == 1)
    if (selectedIndex != null && selectedIndex !in layers.indices) return null
    var index = selectedIndex?.plus(direction) ?: if (direction > 0) 0 else layers.lastIndex
    while (index in layers.indices) {
        if (isPreviewable(layers[index])) return index
        index += direction
    }
    return null
}

/** Metadata guard only; equal metadata does not prove identical pixels or file contents. */
internal fun matchesPhysicalLayerSnapshot(expected: List<LayerInfo>, count: Int, read: (Int) -> LayerInfo): Boolean =
    count == expected.size && (0 until count).all { read(it) == expected[it] }

/** Immutable copy passed from the render worker to the EDT / Compose. No PSD handle or persistence. */
internal data class LayerPanelState(
    val layers: List<LayerInfo> = emptyList(),
    val selectedIndex: Int? = null,
    val error: String? = null,
    val selecting: Boolean = false,
    val loaded: Boolean = false,
    val unavailable: Boolean = false,
    val timelineMarker: StaticPreviewTimelineMarker? = null,
    /**
     * Layer ids the native PSD reader observed as pass-through folders (feature bit 16).
     * Kept beside [layers] because the LayerInfo JNI constructor/descriptor is frozen.
     */
    val passThrough: Set<Int> = emptySet(),
    /**
     * Layer ids the artist locked in this session (item 5). Kept beside [layers] for the same reason as
     * [passThrough]: the LayerInfo JNI layout is frozen, so the lock flag rides in the panel snapshot.
     */
    val locked: Set<Int> = emptySet(),
) {
    companion object {
        fun from(state: DesktopLayerState, error: String? = null, unavailable: Boolean = false) =
            LayerPanelState(Collections.unmodifiableList(ArrayList(state.layers)), state.selectedIndex, error,
                loaded = state.isOpen, unavailable = unavailable, timelineMarker = state.timelineMarker)
    }
}

/** Last-known metadata is retained, but no selection, marker or input is presented as live. */
internal fun failedLayerPanel(state: DesktopLayerState, detail: String): LayerPanelState =
    LayerPanelState.from(state, detail, unavailable = true)

/** All selected-record consumers use the same validated identity and physical index. */
internal data class SelectedLayerRecord(val index: Int, val layer: LayerInfo, val marker: StaticPreviewTimelineMarker)

internal fun selectedLayerRecord(panel: LayerPanelState): SelectedLayerRecord? {
    if (!panel.loaded) return null
    val index = panel.selectedIndex ?: return null
    val layer = panel.layers.getOrNull(index) ?: return null
    val marker = panel.timelineMarker ?: return null
    if (marker.layerId != layer.id || marker.layerName != layer.name) return null
    return SelectedLayerRecord(index, layer, marker)
}

internal fun selectionConsistent(panel: LayerPanelState): Boolean =
    if (panel.selectedIndex == null) panel.timelineMarker == null
    else selectedLayerRecord(panel)?.layer?.let(::isPreviewable) == true

/** Input uses the same committed record as the layer panel, never a pending or unavailable preview. */
internal fun inputPreviewLayer(panel: LayerPanelState): LayerInfo? {
    if (panel.unavailable || panel.selecting) return null
    return selectedLayerRecord(panel)?.layer?.takeIf(::isPreviewable)
}

/** Re-selecting the committed preview is a no-op, so it does not discard GPU-only strokes. */
internal fun alreadySelectedPreviewLayer(panel: LayerPanelState, index: Int): Boolean =
    inputPreviewLayer(panel) != null && selectedLayerRecord(panel)?.index == index

/** Single in-flight request, with no implicit queue or reload of the active preview. */
internal enum class SelectionRequest { IGNORE_UNAVAILABLE, IGNORE_PENDING, NO_OP, START }
internal fun planSelectionRequest(panel: LayerPanelState, index: Int): SelectionRequest = when {
    panel.unavailable || !panel.loaded || panel.layers.isEmpty() -> SelectionRequest.IGNORE_UNAVAILABLE
    panel.selecting -> SelectionRequest.IGNORE_PENDING
    alreadySelectedPreviewLayer(panel, index) -> SelectionRequest.NO_OP
    else -> SelectionRequest.START // Invalid indices and non-previewable records fail on the worker.
}

/** Buttons follow the validated snapshot; while unavailable or loading there is no navigation target. */
internal fun panelNavigationTarget(hasPsd: Boolean, panel: LayerPanelState, direction: Int): Int? {
    require(direction == -1 || direction == 1)
    if (!hasPsd || !panel.loaded || panel.unavailable || panel.selecting || !selectionConsistent(panel)) return null
    return adjacentPreviewableIndex(panel.layers, panel.selectedIndex, direction)
}

internal enum class LayerPanelMessage { NO_PSD, LOADING, EMPTY, NO_PREVIEWABLE, INVALID_SELECTION, UNAVAILABLE, READY }

/** Distinguish empty/error states from loading; an invalid selection never indexes the list. */
internal fun layerPanelMessage(hasPsd: Boolean, panel: LayerPanelState): LayerPanelMessage = when {
    !hasPsd -> LayerPanelMessage.NO_PSD
    panel.unavailable -> LayerPanelMessage.UNAVAILABLE
    !panel.loaded -> LayerPanelMessage.LOADING
    panel.layers.isEmpty() -> LayerPanelMessage.EMPTY
    panel.layers.none(::isPreviewable) -> LayerPanelMessage.NO_PREVIEWABLE
    !selectionConsistent(panel) -> LayerPanelMessage.INVALID_SELECTION
    else -> LayerPanelMessage.READY
}

/** Project only the successfully selected previewable physical record, rejecting stale/inconsistent snapshots. */
internal fun isolatedTimelineCaption(hasPsd: Boolean, panel: LayerPanelState): String {
    if (!hasPsd) return "No PSD selected · no timeline frames"
    if (panel.unavailable) return "Preview unavailable · no timeline frames"
    if (!panel.loaded) return "Loading preview · no timeline frames"
    val selected = selectedLayerRecord(panel)
    if (selected == null || !isPreviewable(selected.layer)) return "No selected preview layer · no timeline frames"
    val label = if (panel.selecting) "Previous preview" else "Isolated preview"
    return "$label: PSD record ${selected.index} · ${selected.layer.name} · static marker ${selected.marker.markerIndex} (not a frame)"
}

/** Labels describe source metadata, not actual composite alpha or preview geometry. */
internal fun selectedLayerMetadata(panel: LayerPanelState): List<String> {
    val selected = selectedLayerRecord(panel) ?: return emptyList()
    val layer = selected.layer
    val prefix = when {
        panel.unavailable -> "Last known PSD record"
        panel.selecting -> "Previous PSD record"
        else -> "PSD record"
    }
    val opacity = if (layer.opacity.isFinite() && layer.opacity in 0f..1f)
        "${(layer.opacity * 100).roundToInt()}%" else "unknown"
    return listOf(
        "$prefix ${selected.index} · ${if (layer.isVisible) "visible" else "hidden"}",
        "PSD bounds: ${layer.x}, ${layer.y} · ${layer.width} × ${layer.height}",
        "Layer opacity: $opacity · blend: ${layer.blendMode}",
        "Transparency channel: ${if (layer.hasAlphaChannel) "present" else "absent"}",
        "Clipped: ${if (layer.isClipped) "yes" else "no"} · parent ID: ${layer.parentId}",
        "Metadata only · not composited",
    )
}

/** Bindings are resource paths, not drawn icons. Tool history is metadata-only, not stroke undo. */
internal object EditorIcons {
    const val BRUSH = "assets/tabler/brush.svg"
    const val ERASER = "assets/tabler/eraser.svg"
    const val SAVE = "assets/tabler/device-floppy.svg"
    const val UNDO = "assets/tabler/arrow-back-up.svg"
    const val REDO = "assets/tabler/arrow-forward-up.svg"
    const val LAYERS = "assets/tabler/stack-2.svg"
    const val VISIBLE = "assets/tabler/eye.svg"
    const val HIDDEN = "assets/tabler/eye-off.svg"
    const val PLAY = "assets/tabler/player-play.svg"
    const val PAUSE = "assets/tabler/player-pause.svg"
}
