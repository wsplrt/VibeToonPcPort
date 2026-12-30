package com.vibetoon.desktop.composite

import com.vibetoon.desktop.FxLayerSpec
import com.vibetoon.desktop.FxPixelBaker

/**
 * Experimental in-memory primitive for caller-supplied flat, normal-blend layers.
 * This is NOT a PSD compositor: PSD masks, groups, clipping, blend modes and
 * document metadata are not represented. An explicitly experimental PSD flat-export adapter
 * screens observed metadata but cannot prove the absence of unsupported PSD effects.
 * Inputs and list are caller-owned and must not be mutated during this synchronous call.
 * Every pixel (including hidden or clipped pixels) must be valid premultiplied RGBA.
 * The 128 MiB logical budget counts the output and every supplied layer buffer, even
 * hidden layers and repeated references. It excludes the caller's other allocations,
 * JVM overhead and any downstream image/texture copies; it is not a process memory cap.
 * Rounding is nearest integer for each 8-bit multiplication, not color-managed.
 */
internal object FlatRgbaCompositor {
    private const val MAX_SIDE = 4096
    private const val MAX_PIXELS = 16_000_000L
    private const val MAX_TOTAL_BYTES = 128L * 1024 * 1024
    private const val MAX_LAYERS = 1024

    /** Top-down premultiplied RGBA8, tightly packed. List order is bottom to top. */
    data class Layer(val x: Int, val y: Int, val width: Int, val height: Int,
                     val opacity: Int, val visible: Boolean, val rgba: ByteArray)

    private fun bytes(w: Int, h: Int): Long {
        require(w in 1..MAX_SIDE && h in 1..MAX_SIDE && w.toLong() * h <= MAX_PIXELS) { "Invalid dimensions" }
        return w.toLong() * h * 4
    }

    /** Preflight accounts logical bytes, not actual JVM or pipeline memory usage. */
    internal class Budget(width: Int, height: Int) {
        val canvasBytes: Long = bytes(width, height)
        var totalBytes: Long = canvasBytes
            private set
        private var count = 0

        /** Atomically validate metadata and account one logical buffer, including aliases. */
        fun addLayer(width: Int, height: Int, bufferBytes: Long, opacity: Int): Long {
            require(count < MAX_LAYERS) { "Too many layers" }
            val size = bytes(width, height)
            require(opacity in 0..255 && bufferBytes == size) { "Invalid layer data" }
            require(size <= MAX_TOTAL_BYTES - totalBytes) { "Composite memory budget exceeded" }
            totalBytes += size
            count++
            return size
        }
    }

    fun compose(width: Int, height: Int, layers: List<Layer>): ByteArray {
        val budget = Budget(width, height)
        // Fail before touching any pixel or allocating output, including for aliases and hidden layers.
        require(layers.size <= MAX_LAYERS) { "Too many layers" }
        for (layer in layers) {
            budget.addLayer(layer.width, layer.height, layer.rgba.size.toLong(), layer.opacity)
        }
        // Validate the entire input before output allocation, not just visible pixels.
        // This keeps malformed hidden/off-canvas content from being silently accepted.
        for (layer in layers) {
            val rgba = layer.rgba
            for (i in rgba.indices step 4) {
                val a = rgba[i + 3].toInt() and 255
                require((rgba[i].toInt() and 255) <= a && (rgba[i + 1].toInt() and 255) <= a &&
                    (rgba[i + 2].toInt() and 255) <= a) { "RGBA must be premultiplied" }
            }
        }
        val out = ByteArray(budget.canvasBytes.toInt())
        fun mul(a: Int, b: Int) = (a * b + 127) / 255
        for (layer in layers) {
            if (!layer.visible || layer.opacity == 0) continue
            val x0 = maxOf(0L, layer.x.toLong()); val y0 = maxOf(0L, layer.y.toLong())
            val x1 = minOf(width.toLong(), layer.x.toLong() + layer.width)
            val y1 = minOf(height.toLong(), layer.y.toLong() + layer.height)
            if (x1 <= x0 || y1 <= y0) continue
            for (y in y0 until y1) for (x in x0 until x1) {
                val src = (((y - layer.y) * layer.width + (x - layer.x)) * 4).toInt()
                val dst = ((y * width + x) * 4).toInt()
                val a = layer.rgba[src + 3].toInt() and 255
                val sa = mul(a, layer.opacity)
                val inv = 255 - sa
                for (channel in 0..2) {
                    val color = layer.rgba[src + channel].toInt() and 255
                    out[dst + channel] = (mul(color, layer.opacity) + mul(out[dst + channel].toInt() and 255, inv)).coerceAtMost(255).toByte()
                }
                out[dst + 3] = (sa + mul(out[dst + 3].toInt() and 255, inv)).coerceAtMost(255).toByte()
            }
        }
        return out
    }

    /** Composes the N-layer stack first, then applies the same deterministic FX pass as preview. */
    fun composeWithFx(width: Int, height: Int, layers: List<Layer>, fx: List<FxLayerSpec>): ByteArray =
        FxPixelBaker.bake(width, height, compose(width, height, layers), fx)
}
