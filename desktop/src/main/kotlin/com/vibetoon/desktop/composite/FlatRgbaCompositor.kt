package com.vibetoon.desktop.composite

/**
 * Experimental in-memory primitive for caller-supplied flat, normal-blend layers.
 * This is NOT a PSD compositor: PSD masks, groups, clipping, blend modes and
 * document metadata are not represented. Do not use it as a PSD preview/export.
 * Inputs are caller-owned and must not be mutated during this synchronous call.
 */
internal object FlatRgbaCompositor {
    private const val MAX_SIDE = 4096
    private const val MAX_PIXELS = 16_000_000L
    private const val MAX_TOTAL_BYTES = 128L * 1024 * 1024
    private const val MAX_LAYERS = 1024

    /** Top-down premultiplied RGBA8, tightly packed. List order is bottom to top. */
    data class Layer(val x: Int, val y: Int, val width: Int, val height: Int,
                     val opacity: Int, val visible: Boolean, val rgba: ByteArray)

    fun compose(width: Int, height: Int, layers: List<Layer>): ByteArray {
        fun bytes(w: Int, h: Int): Long {
            require(w in 1..MAX_SIDE && h in 1..MAX_SIDE && w.toLong() * h <= MAX_PIXELS) { "Invalid dimensions" }
            return w.toLong() * h * 4
        }
        val canvasBytes = bytes(width, height)
        require(layers.size <= MAX_LAYERS) { "Too many layers" }
        var total = canvasBytes
        for (layer in layers) {
            val size = bytes(layer.width, layer.height)
            require(layer.opacity in 0..255 && layer.rgba.size.toLong() == size) { "Invalid layer data" }
            require(size <= MAX_TOTAL_BYTES - total) { "Composite memory budget exceeded" }
            total += size
        }
        val out = ByteArray(canvasBytes.toInt())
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
                    require(color <= a) { "RGBA must be premultiplied" }
                    out[dst + channel] = (mul(color, layer.opacity) + mul(out[dst + channel].toInt() and 255, inv)).coerceAtMost(255).toByte()
                }
                out[dst + 3] = (sa + mul(out[dst + 3].toInt() and 255, inv)).coerceAtMost(255).toByte()
            }
        }
        return out
    }
}
