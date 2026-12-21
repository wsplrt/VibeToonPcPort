package com.vibetoon.desktop.export

import com.vibetoon.nativebridge.PsdNative
import com.vibetoon.nativebridge.LayerInfo
import com.vibetoon.desktop.withPsdDocument
import com.vibetoon.desktop.PsdCloseTracker
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.file.Path

/** Desktop-only adapter; permits testing document lifetime without JNI or real PSD files. */
internal interface IsolatedPsdReader {
    fun open(path: String): Long
    fun count(handle: Long): Int
    fun info(handle: Long, index: Int): LayerInfo
    fun decode(handle: Long, index: Int, pixels: ByteBuffer, stride: Int): Int
    fun close(handle: Long)
}

internal object JniIsolatedPsdReader : IsolatedPsdReader {
    override fun open(path: String) = PsdNative.nativeOpen(path)
    override fun count(handle: Long) = PsdNative.nativeGetLayerCount(handle)
    override fun info(handle: Long, index: Int) = PsdNative.nativeGetLayerInfo(handle, index)
    override fun decode(handle: Long, index: Int, pixels: ByteBuffer, stride: Int) = PsdNative.nativeDecodeLayer(handle, index, pixels, stride)
    override fun close(handle: Long) = PsdNative.nativeClose(handle)
}

/** Fallback when a primary exception has JVM suppression disabled. */
internal class PsdExportCleanupException(primary: Exception, cleanup: Throwable) :
    IllegalStateException(primary.message ?: primary.javaClass.simpleName, primary) {
    init { addSuppressed(cleanup) }
}

/** Decodes the original physical pixel layer, not preview strokes or PSD compositing. */
internal fun isolatedPsdFrame(path: Path, index: Int, reader: IsolatedPsdReader = JniIsolatedPsdReader): BufferedImage {
    require(index >= -1) { "Invalid layer index" }
    val tracker = PsdCloseTracker()
    try {
        return withPsdDocument({ reader.open(path.toAbsolutePath().toString()) }, { reader.close(it) }, tracker) { doc ->
            val count = reader.count(doc)
            val selected = if (index == -1) (0 until count).firstOrNull {
                val info = reader.info(doc, it)
                info.kindCode == 0 && info.width > 0 && info.height > 0
            } ?: error("No pixel layer") else index
            require(selected < count) { "Layer index out of range" }
            val info = reader.info(doc, selected)
            require(info.kindCode == 0 && info.width in 1..4096 && info.height in 1..4096 && info.width.toLong() * info.height <= 16_000_000L) { "Layer is not a supported non-empty pixel layer" }
            val stride = Math.multiplyExact(info.width, 4)
            val pixels = ByteBuffer.allocateDirect(Math.multiplyExact(stride, info.height))
            check(reader.decode(doc, selected, pixels, stride) == stride) { "PSD decode failed" }
            val image = BufferedImage(info.width, info.height, BufferedImage.TYPE_INT_ARGB_PRE)
            for (y in 0 until info.height) for (x in 0 until info.width) {
                val at = y * stride + x * 4
                val r = pixels.get(at).toInt() and 255; val g = pixels.get(at + 1).toInt() and 255
                val b = pixels.get(at + 2).toInt() and 255; val a = pixels.get(at + 3).toInt() and 255
                // setRGB takes straight alpha, regardless of BufferedImage storage.
                fun unpremultiply(c: Int): Int = if (a == 0) 0 else ((c * 255 + a / 2) / a).coerceAtMost(255)
                image.setRGB(x, y, (a shl 24) or (unpremultiply(r) shl 16) or (unpremultiply(g) shl 8) or unpremultiply(b))
            }
            image
        }
    } catch (e: Throwable) {
        val cleanup = tracker.failure
        // Exceptions may disable suppression. Preserve both errors without pretending the close succeeded.
        if (e is Exception && cleanup != null && cleanup !== e && e.suppressed.none { it === cleanup }) {
            throw PsdExportCleanupException(e, cleanup)
        }
        throw e
    }
}
