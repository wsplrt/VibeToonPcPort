package com.vibetoon.nativebridge

import java.nio.ByteBuffer

/** A bounded slice of top-down, premultiplied RGBA8. JNI copies synchronously. */
class DirectRgba private constructor(val pixels: ByteBuffer, val width: Int, val height: Int, val stride: Int) {
    companion object {
        fun fromRemaining(buffer: ByteBuffer, width: Int, height: Int, stride: Int): DirectRgba {
            require(buffer.isDirect) { "RGBA must use a direct buffer" }
            require(width > 0 && height > 0 && stride > 0) { "Invalid dimensions" }
            val row = width.toLong() * 4
            val needed = (height.toLong() - 1) * stride.toLong() + row
            require(row <= stride.toLong() && needed <= buffer.remaining().toLong()) { "Insufficient stride or remaining bytes" }
            // Native code addresses offset zero and capacity; slicing enforces position and limit.
            return DirectRgba(buffer.slice(), width, height, stride)
        }
    }
    fun upload(layerId: Int) = RenderNative.uploadBitmap(layerId, pixels, width, height, stride)
    fun uploadIfCurrent(layerId: Int, ticket: Long) = RenderNative.uploadBitmapIfCurrent(layerId, pixels, width, height, stride, ticket)
    fun uploadShadow(layerId: Int) = RenderNative.uploadShadowBitmap(layerId, pixels, width, height, stride)
}
