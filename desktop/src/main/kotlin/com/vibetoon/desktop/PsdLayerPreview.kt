package com.vibetoon.desktop

import com.vibetoon.nativebridge.LayerInfo
import com.vibetoon.nativebridge.PsdNative
import java.nio.ByteBuffer

/** Isolated, fitted layer preview; not PSD document composition or export. All calls use the render worker. */
internal fun loadPsdLayer(host: Long, path: String, requestedIndex: Int?, state: DesktopLayerState, closeTracker: PsdCloseTracker = PsdCloseTracker()) {
    withPsdDocument({ PsdNative.nativeOpen(path) }, { PsdNative.nativeClose(it) }, closeTracker) { doc ->
        val document = PsdNative.nativeGetDocumentInfo(doc)
        check(document.size == 4 && document[0] > 0 && document[1] > 0) { "Invalid PSD canvas metadata" }
        System.err.println("PSD canvas metadata: ${document[0]}x${document[1]}, bits=${document[2]}, mode=${document[3]}; isolated preview only")
        val records = (0 until PsdNative.nativeGetLayerCount(doc)).map { PsdNative.nativeGetLayerInfo(doc, it) }
        check(state.open(path, records)) { "Invalid PSD layer list: ${state.error}" }
        val index = requestedIndex ?: records.indexOfFirst(::isPreviewable).takeIf { it >= 0 }
            ?: error("PSD contains no supported non-empty pixel layer within the $MAX_PREVIEW_BYTES_LABEL preview limit")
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
    require(isPreviewable(info)) { "Selected PSD record is not a supported non-empty pixel layer within the $MAX_PREVIEW_BYTES_LABEL preview limit" }
    val size = info.width.toLong() * info.height.toLong() * 4
    require(size in 1..(MAX_PREVIEW_PIXELS * 4)) { "Preview layer exceeds $MAX_PREVIEW_BYTES_LABEL" }
    val stride = Math.multiplyExact(info.width, 4)
    val pixels = ByteBuffer.allocateDirect(size.toInt())
    check(PsdNative.nativeDecodeLayer(doc, index, pixels, stride) == stride)
    // One isolated preview texture slot; physical PSD IDs remain in DesktopLayerState.
    beforeUpload()
    NativeSmoke.showLayer(host, 0, info.width, info.height, pixels, stride)
    check(state.selectPhysicalIndex(index)) { "Invalid PSD record index: $index" }
}

/**
 * Largest PSD canvas side composited in the live view. The scene canvas is a logical, fit-to-view
 * coordinate space (each layer texture is still bounded by MAX_PREVIEW_PIXELS and GL_MAX_TEXTURE_SIZE),
 * so canvases above 4096 px must not fall back to the selected-layer-only view.
 */
internal const val MAX_COMPOSITE_CANVAS_SIDE = 16384

/**
 * Композит возможен, пока холст влезает в текстуры D3D11 (16384 px по стороне) и его
 * аккумуляторы не съедают всю видеопамять: 40 Mpx ≈ 160 МБ на пару буферов.
 * 4800x7000 (33.6 Mpx) — типичный «большой арт» — проходит.
 */
internal const val MAX_COMPOSITE_CANVAS_PIXELS = 40_000_000L

internal fun canCompositePsdCanvas(width: Int, height: Int): Boolean =
    width in 1..MAX_COMPOSITE_CANVAS_SIDE && height in 1..MAX_COMPOSITE_CANVAS_SIDE &&
        width.toLong() * height.toLong() <= MAX_COMPOSITE_CANVAS_PIXELS

/** Returns supported layer indices after the required initial layer, with visible artwork first. */
internal fun prioritizedPsdLayerIndices(
    records: List<LayerInfo>,
    initialIndex: Int,
    isEffectivelyVisible: (Int) -> Boolean,
): List<Int> {
    require(initialIndex in records.indices) { "Invalid initial layer index: $initialIndex" }
    return records.indices.asSequence()
        .filter { it != initialIndex && isPreviewable(records[it]) }
        .sortedWith(compareByDescending<Int>(isEffectivelyVisible).thenBy { it })
        .toList()
}

/** Feature bit 16 of nativeGetLayerFeatures: the folder forwards its blend/clipping to children. */
internal const val LAYER_FEATURE_PASS_THROUGH = 16

/** Multi-layer working session loader for interactive desktop editing.
 * Decodes PSD layers within the working memory budget and composites the whole canvas
 * (see [canCompositePsdCanvas]); layers that do not fit the budget are decoded on demand when selected. */
internal fun loadPsdEditableSession(
    path: String,
    requestedIndex: Int?,
    state: DesktopLayerState,
    closeTracker: PsdCloseTracker = PsdCloseTracker(),
): EditableSessionModel {
    val openStartedAt = System.nanoTime()
    VtLog.i("psd", "разбор файла: $path")
    return withPsdDocument({ PsdNative.nativeOpen(path) }, { PsdNative.nativeClose(it) }, closeTracker) { doc ->
        val document = PsdNative.nativeGetDocumentInfo(doc)
        check(document.size == 4 && document[0] > 0 && document[1] > 0) { "Invalid PSD canvas metadata" }
        val canvasW = document[0]
        val canvasH = document[1]
        System.err.println("PSD canvas metadata: ${canvasW}x${canvasH}, bits=${document[2]}, mode=${document[3]}")
        VtLog.i("psd", "PSD открыт нативно за ${(System.nanoTime() - openStartedAt) / 1_000_000} ms: " +
            "холст ${canvasW}x${canvasH}, bits=${document[2]}, mode=${document[3]}")
        val layerCount = PsdNative.nativeGetLayerCount(doc)
        VtLog.i("psd", "записей в файле: $layerCount")
        val records = (0 until layerCount).map { PsdNative.nativeGetLayerInfo(doc, it) }
        val passThroughIds = records.indices
            .filter { (PsdNative.nativeGetLayerFeatures(doc, it) and LAYER_FEATURE_PASS_THROUGH) != 0 }
            .mapTo(LinkedHashSet()) { records[it].id }
        check(state.open(path, records)) { "Invalid PSD layer list: ${state.error}" }
        // Composite every PSD the renderer can address: the scene canvas is logical (fit-to-view) and layer
        // textures stay bounded by MAX_PREVIEW_PIXELS each plus the working budget, so a large canvas must not
        // fall back to the selected-layer-only view (which showed PSDs as scattered pieces).
        val canComposite = canCompositePsdCanvas(canvasW, canvasH)
        val model = EditableSessionModel(
            documentId = path,
            canvasWidth = canvasW,
            canvasHeight = canvasH,
            compositeCanvas = canComposite,
            initialLayers = records.map { EditableSessionModel.LayerEntry(it, visible = it.isVisible, previewable = isPreviewable(it)) },
            passThroughLayers = passThroughIds,
        )
        // Prefer a visible supported layer for the initial selection; hidden large layers must not displace
        // visible artwork from the bounded working-set budget.
        val initialIndex = requestedIndex ?: records.indices.firstOrNull { index ->
            isPreviewable(records[index]) && model.isEffectivelyVisible(records[index].id)
        } ?: records.indices.firstOrNull { isPreviewable(records[it]) }
            ?: error("PSD contains no supported non-empty pixel layer within the $MAX_PREVIEW_BYTES_LABEL preview limit")
        val initialInfo = records.getOrNull(initialIndex) ?: error("Invalid PSD record index: $initialIndex")
        require(isPreviewable(initialInfo)) { "Selected PSD record is not a supported non-empty pixel layer within the $MAX_PREVIEW_BYTES_LABEL preview limit" }
        // Always decode the requested/initial selected layer first (guaranteed VT/Native: decode layer log for capture-preview.ps1).
        decodePsdLayerIntoSession(doc, initialIndex, initialInfo, model, required = true)
        if (canComposite) {
            for (index in prioritizedPsdLayerIndices(records, initialIndex) { layerIndex ->
                model.isEffectivelyVisible(records[layerIndex].id)
            }) {
                val info = records[index]
                if (!isPreviewable(info)) continue
                val byteLen = info.width.toLong() * info.height * 4L
                // Decode visible art before hidden records; skip rather than stop when a layer cannot fit.
                // Слой занимает один буфер: base и cel первого кадра делят один массив, поэтому
                // множитель 2 здесь отбрасывал бы слои, которые на самом деле помещаются.
                if (model.workingBytesUsed() + byteLen > model.workingPixelBudget) {
                    VtLog.w("psd", "слой ${index} «${info.name}» не помещается в бюджет: нужно " +
                        "${byteLen / (1024 * 1024)} МиБ, занято ${model.workingBytesUsed() / (1024 * 1024)} " +
                        "из ${model.workingPixelBudget / (1024 * 1024)} МиБ")
                    continue
                }
                decodePsdLayerIntoSession(doc, index, info, model, required = false)
            }
        }
        check(model.selectLayerIndex(initialIndex)) { "Failed to select initial PSD layer $initialIndex" }
        check(state.selectPhysicalIndex(initialIndex)) { "Invalid PSD record index: $initialIndex" }
        VtLog.i("psd", "сессия готова: decoded=${model.layers.count { model.hasLayerPixelsAnywhere(it.info.id) }}/${records.size}, " +
            "composite=$canComposite, память=${model.workingBytesUsed() / (1024 * 1024)} MiB " +
            "из бюджета ${model.workingPixelBudget / (1024 * 1024)} MiB")
        // Отдельная строка про пиксели слоёв: если часть слоёв осталась пустой, здесь видно,
        // сколько их, что именно не влезло и где предел. Раньше такие слои выглядели как «не загрузились».
        VtLog.i("psd", "пиксели слоёв: ${model.pixelLoadSummary()}")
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
        require(isPreviewable(info)) { "Selected PSD record is not a supported non-empty pixel layer within the $MAX_PREVIEW_BYTES_LABEL preview limit" }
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
    if (model.workingBytesUsed() + size > model.workingPixelBudget) {
        if (required) error("Working pixel budget exceeded while loading layer ${info.name}")
        VtLog.w("psd", "слой «${info.name}» пропущен: нужно ${size / (1024 * 1024)} МиБ, " +
            "свободно ${(model.workingPixelBudget - model.workingBytesUsed()) / (1024 * 1024)} МиБ")
        return
    }
    val stride = Math.multiplyExact(info.width, 4)
    val direct = ByteBuffer.allocateDirect(size.toInt())
    val decodeStartedAt = System.nanoTime()
    val decoded = PsdNative.nativeDecodeLayer(doc, physicalIndex, direct, stride)
    if (decoded != stride) {
        VtLog.e("psd", "декодирование слоя $physicalIndex (${info.name}) вернуло $decoded вместо $stride")
    }
    VtLog.i("psd", "слой $physicalIndex «${info.name}» ${info.width}x${info.height} декодирован за " +
        "${(System.nanoTime() - decodeStartedAt) / 1_000_000} ms")
    check(decoded == stride)
    val rgba = ByteArray(size.toInt())
    direct.position(0)
    direct.get(rgba)
    val stored = model.putInitialLayerPixels(info.id, rgba)
    if (required) check(stored) { "Working pixel budget exceeded for layer ${info.name}" }
}
