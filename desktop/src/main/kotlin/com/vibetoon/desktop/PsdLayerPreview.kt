package com.vibetoon.desktop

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
