package com.vibetoon.desktop.export

import com.vibetoon.desktop.PsdCloseTracker
import com.vibetoon.desktop.composite.FlatRgbaCompositor
import com.vibetoon.desktop.withPsdDocument
import com.vibetoon.nativebridge.LayerInfo
import com.vibetoon.nativebridge.PsdNative
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.nio.ByteBuffer
import java.nio.file.Path
import kotlin.math.roundToInt

/** Explicit approximate flat mode only. SDK metadata does not enumerate all PSD effects. */
internal interface FlatPsdReader {
    fun open(path: String): Long
    fun document(handle: Long): IntArray
    fun count(handle: Long): Int
    fun info(handle: Long, index: Int): LayerInfo
    fun features(handle: Long, index: Int): Int
    fun decode(handle: Long, index: Int, pixels: ByteBuffer, stride: Int): Int
    fun close(handle: Long)
}
private object JniFlatPsdReader : FlatPsdReader {
    override fun open(path: String) = PsdNative.nativeOpen(path)
    override fun document(handle: Long) = PsdNative.nativeGetDocumentInfo(handle)
    override fun count(handle: Long) = PsdNative.nativeGetLayerCount(handle)
    override fun info(handle: Long, index: Int) = PsdNative.nativeGetLayerInfo(handle, index)
    override fun features(handle: Long, index: Int) = PsdNative.nativeGetLayerFeatures(handle, index)
    override fun decode(handle: Long, index: Int, pixels: ByteBuffer, stride: Int) = PsdNative.nativeDecodeLayer(handle, index, pixels, stride)
    override fun close(handle: Long) = PsdNative.nativeClose(handle)
}

/** Overflow-safe logical estimate, not a process-wide memory limit. */
internal fun checkFlatCopyBudget(canvasBytes: Long, layerBytes: Long, largestLayerBytes: Long) {
    require(canvasBytes >= 0 && layerBytes >= 0 && largestLayerBytes in 0..layerBytes) { "Invalid flat PSD pixel sizes" }
    var remaining = 64L * 1024 * 1024
    fun consume(bytes: Long) {
        require(bytes <= remaining) { "Flat PSD pixel-copy budget exceeded" }
        remaining -= bytes
    }
    consume(layerBytes)
    repeat(2) { consume(canvasBytes) }
    repeat(3) { consume(largestLayerBytes) }
}

/**
 * Reject observed unsupported features before decoding. Bounds a conservative estimate of
 * explicit pixel copies, NOT PSD SDK allocations, JVM overhead, encoders or process RSS.
 * Caller explicitly accepts that unsupported PSD effects may not be reported by the SDK.
 */
internal fun flatPsdFrame(path: Path, reader: FlatPsdReader = JniFlatPsdReader): BufferedImage {
    val tracker = PsdCloseTracker()
    try {
        return withPsdDocument({ reader.open(path.toAbsolutePath().toString()) }, { reader.close(it) }, tracker) { doc ->
            val meta = reader.document(doc)
            require(meta.size == 4 && meta[2] == 8 && meta[3] == 3) { "Flat PSD mode requires RGB/8 metadata" }
            val width = meta[0]; val height = meta[1]
            require(width in 1..2048 && height in 1..2048) { "Flat PSD canvas exceeds limit" }
            val canvasBytes = width.toLong() * height * 4
            val count = reader.count(doc)
            require(count in 1..128) { "Flat PSD layer count exceeds limit or is empty" }
            val records = ArrayList<LayerInfo>(count)
            var sum = 0L; var maxLayer = 0L
            val budget = FlatRgbaCompositor.Budget(width, height)
            for (index in 0 until count) {
                val l = reader.info(doc, index); val flags = reader.features(doc, index)
                require(l.kindCode == 0 && l.parentId == -1 && !l.isClipped && l.blendMode == "norm" && flags == 0) {
                    "Flat PSD mode rejects groups, clipping, non-normal blend or SDK-observed mask/smart object"
                }
                require(l.opacity.isFinite() && l.opacity in 0f..1f && l.width in 1..2048 && l.height in 1..2048) { "Invalid flat PSD layer metadata" }
                if (l.isVisible) {
                    val size = l.width.toLong() * l.height * 4
                    budget.addLayer(l.width, l.height, size, (l.opacity * 255).roundToInt())
                    sum += size; maxLayer = maxOf(maxLayer, size)
                }
                records.add(l)
            }
            checkFlatCopyBudget(canvasBytes, sum, maxLayer)
            val layers = ArrayList<FlatRgbaCompositor.Layer>()
            val direct = if (maxLayer > 0) ByteBuffer.allocateDirect(maxLayer.toInt()) else null
            for ((index, l) in records.withIndex()) {
                if (!l.isVisible) continue
                val size = l.width * l.height * 4
                val buf = checkNotNull(direct); buf.clear(); buf.limit(size)
                val stride = l.width * 4
                check(reader.decode(doc, index, buf, stride) == stride) { "PSD layer decode failed" }
                val rgba = ByteArray(size); buf.position(0); buf.get(rgba)
                layers.add(FlatRgbaCompositor.Layer(l.x, l.y, l.width, l.height, (l.opacity * 255).roundToInt(), true, rgba))
            }
            // Reader records are passed in physical order; this mode assumes bottom-to-top.
            val rgba = FlatRgbaCompositor.compose(width, height, layers)
            val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE)
            val pixels = (image.raster.dataBuffer as DataBufferInt).data
            for (i in pixels.indices) {
                val at = i * 4
                pixels[i] = ((rgba[at + 3].toInt() and 255) shl 24) or ((rgba[at].toInt() and 255) shl 16) or
                    ((rgba[at + 1].toInt() and 255) shl 8) or (rgba[at + 2].toInt() and 255)
            }
            image
        }
    } catch (e: Throwable) {
        val cleanup = tracker.failure
        if (e is Exception && cleanup != null && cleanup !== e && e.suppressed.none { it === cleanup })
            throw PsdExportCleanupException(e, cleanup)
        throw e
    }
}
