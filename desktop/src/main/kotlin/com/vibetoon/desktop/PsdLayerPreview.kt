package com.vibetoon.desktop

import com.vibetoon.nativebridge.LayerInfo
import com.vibetoon.nativebridge.PsdNative
import java.nio.ByteBuffer

/** Isolated, fitted layer preview; not PSD document composition or export. All calls use the GL worker. */
internal fun loadPsdLayer(host: Long, path: String, requestedIndex: Int?, state: DesktopLayerState, closeTracker: PsdCloseTracker = PsdCloseTracker()) {
    withPsdDocument({ PsdNative.nativeOpen(path) }, { PsdNative.nativeClose(it) }, closeTracker) { doc ->
        val document = PsdNative.nativeGetDocumentInfo(doc)
        check(document.size == 4 && document[0] > 0 && document[1] > 0) { "Invalid PSD canvas metadata" }
        System.err.println("PSD canvas metadata: ${document[0]}x${document[1]}, bits=${document[2]}, mode=${document[3]}; isolated preview only")
        val records = (0 until PsdNative.nativeGetLayerCount(doc)).map { PsdNative.nativeGetLayerInfo(doc, it) }
        check(state.open(path, records)) { "Invalid PSD layer list: ${state.error}" }
        val index = requestedIndex ?: records.indexOfFirst(::isPreviewable).takeIf { it >= 0 }
            ?: error("PSD contains no supported non-empty pixel layer within the 64 MiB preview limit")
        uploadLayer(host, doc, index, state)
    }
}

internal fun selectPsdLayer(host: Long, path: String, index: Int, state: DesktopLayerState,
                            closeTracker: PsdCloseTracker = PsdCloseTracker(), beforeUpload: () -> Unit = {}) {
    guardSelectionUpload { markUploadAttempt ->
        withPsdDocument({ PsdNative.nativeOpen(path) }, { PsdNative.nativeClose(it) }, closeTracker) { doc ->
            // Compare the full physical metadata list. This is not a pixel/file identity check.
            val count = PsdNative.nativeGetLayerCount(doc)
            require(index in 0 until count && count == state.layers.size) { "PSD layer list changed; reopen the preview" }
            require(matchesPhysicalLayerSnapshot(state.layers, count) { PsdNative.nativeGetLayerInfo(doc, it) }) {
                "PSD layer metadata changed; reopen the preview"
            }
            uploadLayer(host, doc, index, state) { beforeUpload(); markUploadAttempt() }
        }
    }
}

private fun uploadLayer(host: Long, doc: Long, index: Int, state: DesktopLayerState, beforeUpload: () -> Unit = {}) {
    val info = state.layers.getOrNull(index) ?: error("Invalid PSD record index: $index")
    val features = PsdNative.nativeGetLayerFeatures(doc, index)
    if (features != 0) System.err.println("PSD layer $index SDK-observed feature flags=$features; isolated preview ignores these features")
    require(isPreviewable(info)) { "Selected PSD record is not a supported non-empty pixel layer within the 64 MiB preview limit" }
    val size = info.width.toLong() * info.height.toLong() * 4
    require(size in 1..(MAX_PREVIEW_PIXELS * 4)) { "Preview layer exceeds 64 MiB" }
    val stride = Math.multiplyExact(info.width, 4)
    val pixels = ByteBuffer.allocateDirect(size.toInt())
    check(PsdNative.nativeDecodeLayer(doc, index, pixels, stride) == stride)
    // One isolated preview texture slot; physical PSD IDs remain in DesktopLayerState.
    beforeUpload()
    NativeSmoke.showLayer(host, 0, info.width, info.height, pixels, stride)
    check(state.selectPhysicalIndex(index)) { "Invalid PSD record index: $index" }
}

/** Multi-layer working session loader for interactive desktop editing.
 * Decodes PSD layers within the working memory budget if the canvas fits <= 4096x4096 (<=16M px),
 * or falls back to per-layer on-demand decoding while preserving strokes across layer switches. */
/** Feature bit 16 of nativeGetLayerFeatures: the folder forwards its blend/clipping to children. */
internal const val LAYER_FEATURE_PASS_THROUGH = 16

internal fun loadPsdEditableSession(
    path: String,
    requestedIndex: Int?,
    state: DesktopLayerState,
    closeTracker: PsdCloseTracker = PsdCloseTracker(),
): EditableSessionModel {
    return withPsdDocument({ PsdNative.nativeOpen(path) }, { PsdNative.nativeClose(it) }, closeTracker) { doc ->
        val document = PsdNative.nativeGetDocumentInfo(doc)
        check(document.size == 4 && document[0] > 0 && document[1] > 0) { "Invalid PSD canvas metadata" }
        val canvasW = document[0]
        val canvasH = document[1]
        System.err.println("PSD canvas metadata: ${canvasW}x${canvasH}, bits=${document[2]}, mode=${document[3]}")
        val records = (0 until PsdNative.nativeGetLayerCount(doc)).map { PsdNative.nativeGetLayerInfo(doc, it) }
        val passThroughIds = records.indices
            .filter { (PsdNative.nativeGetLayerFeatures(doc, it) and LAYER_FEATURE_PASS_THROUGH) != 0 }
            .mapTo(LinkedHashSet()) { records[it].id }
        check(state.open(path, records)) { "Invalid PSD layer list: ${state.error}" }
        val initialIndex = requestedIndex ?: records.indexOfFirst(::isPreviewable).takeIf { it >= 0 }
            ?: error("PSD contains no supported non-empty pixel layer within the 64 MiB preview limit")
        val initialInfo = records.getOrNull(initialIndex) ?: error("Invalid PSD record index: $initialIndex")
        require(isPreviewable(initialInfo)) { "Selected PSD record is not a supported non-empty pixel layer within the 64 MiB preview limit" }
        val canComposite = canvasW in 1..4096 && canvasH in 1..4096 && canvasW.toLong() * canvasH <= MAX_PREVIEW_PIXELS
        val model = EditableSessionModel(
            documentId = path,
            canvasWidth = canvasW,
            canvasHeight = canvasH,
            compositeCanvas = canComposite,
            initialLayers = records.map { EditableSessionModel.LayerEntry(it, visible = it.isVisible, previewable = isPreviewable(it)) },
            passThroughLayers = passThroughIds,
        )
        // Always decode the requested/initial selected layer first (guaranteed VT/Native: decode layer log for capture-preview.ps1).
        decodePsdLayerIntoSession(doc, initialIndex, initialInfo, model, required = true)
        if (canComposite) {
            for ((index, info) in records.withIndex()) {
                if (index == initialIndex || !isPreviewable(info)) continue
                val byteLen = info.width.toLong() * info.height * 4L
                if (model.workingBytesUsed() + byteLen * 2L > EditableSessionModel.MAX_WORKING_PIXEL_BYTES) break
                decodePsdLayerIntoSession(doc, index, info, model, required = false)
            }
        }
        check(model.selectLayerIndex(initialIndex)) { "Failed to select initial PSD layer $initialIndex" }
        check(state.selectPhysicalIndex(initialIndex)) { "Invalid PSD record index: $initialIndex" }
        model
    }
}

/** Ensures a PSD layer is decoded into the working session (if not already present) after validating original PSD metadata. */
internal fun ensurePsdLayerDecodedInSession(
    path: String,
    layerId: Int,
    originalBaseline: List<LayerInfo>,
    model: EditableSessionModel,
    closeTracker: PsdCloseTracker = PsdCloseTracker(),
) {
    if (model.hasLayerPixelsAnywhere(layerId)) return
    withPsdDocument({ PsdNative.nativeOpen(path) }, { PsdNative.nativeClose(it) }, closeTracker) { doc ->
        val count = PsdNative.nativeGetLayerCount(doc)
        require(count == originalBaseline.size && matchesPhysicalLayerSnapshot(originalBaseline, count) { PsdNative.nativeGetLayerInfo(doc, it) }) {
            "PSD layer metadata changed; reopen the preview"
        }
        val physicalIndex = originalBaseline.indexOfFirst { it.id == layerId }
        require(physicalIndex in 0 until count) { "Invalid PSD record for layer $layerId" }
        val info = originalBaseline[physicalIndex]
        require(isPreviewable(info)) { "Selected PSD record is not a supported non-empty pixel layer within the 64 MiB preview limit" }
        decodePsdLayerIntoSession(doc, physicalIndex, info, model, required = true)
    }
}

private fun decodePsdLayerIntoSession(
    doc: Long,
    physicalIndex: Int,
    info: LayerInfo,
    model: EditableSessionModel,
    required: Boolean,
) {
    val features = PsdNative.nativeGetLayerFeatures(doc, physicalIndex)
    if (features != 0) System.err.println("PSD layer $physicalIndex SDK-observed feature flags=$features")
    val size = info.width.toLong() * info.height.toLong() * 4L
    if (size !in 1..(MAX_PREVIEW_PIXELS * 4)) {
        if (required) error("Preview layer exceeds 64 MiB")
        return
    }
    if (model.workingBytesUsed() + size * 2L > EditableSessionModel.MAX_WORKING_PIXEL_BYTES) {
        if (required) error("Working pixel budget exceeded while loading layer ${info.name}")
        return
    }
    val stride = Math.multiplyExact(info.width, 4)
    val direct = ByteBuffer.allocateDirect(size.toInt())
    check(PsdNative.nativeDecodeLayer(doc, physicalIndex, direct, stride) == stride)
    val rgba = ByteArray(size.toInt())
    direct.position(0)
    direct.get(rgba)
    val stored = model.putInitialLayerPixels(info.id, rgba)
    if (required) check(stored) { "Working pixel budget exceeded for layer ${info.name}" }
}
