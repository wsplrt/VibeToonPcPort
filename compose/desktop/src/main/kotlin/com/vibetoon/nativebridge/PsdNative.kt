package com.vibetoon.nativebridge

import com.vibetoon.desktop.NativeSmoke
import java.nio.ByteBuffer

/** Desktop-only prototype; caller must close handles. Buffer is a direct slice, offset 0. */
object PsdNative {
    init { NativeSmoke.load() }
    external fun nativeOpen(path: String): Long
    external fun nativeGetLayerCount(handle: Long): Int
    /** [width, height, bits per channel, color mode]. Values come from PSD metadata. */
    external fun nativeGetDocumentInfo(handle: Long): IntArray
    /** Bits 1=user mask, 2=vector mask, 4=smart object observed by SDK; not exhaustive. */
    external fun nativeGetLayerFeatures(handle: Long, index: Int): Int
    external fun nativeGetLayerInfo(handle: Long, index: Int): LayerInfo
    /** Full-resolution, top-down premultiplied RGBA8; returns stride. */
    external fun nativeDecodeLayer(handle: Long, index: Int, buffer: ByteBuffer, stride: Int): Int
    /** Scaled decode (scale in (0, 1], maxTex >= 1), returns [decodedWidth, decodedHeight] or null on empty/unsupported layer. */
    external fun nativeDecodeLayerScaled(handle: Long, index: Int, scale: Float, maxTex: Int, outRgba: ByteBuffer): IntArray?
    external fun nativeClose(handle: Long)
}
