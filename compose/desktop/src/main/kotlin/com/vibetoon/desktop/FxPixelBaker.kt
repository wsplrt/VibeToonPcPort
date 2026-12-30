package com.vibetoon.desktop

/**
 * Deterministic CPU executor for the layer FX stack.
 *
 * Input and output are tightly packed premultiplied RGBA8. The same function is intended for
 * preview snapshots and export baking, so it never depends on AWT colour management, the EDT,
 * locale, or floating point rendering differences. Effects are applied in stack order.
 */
internal object FxPixelBaker {
    fun bake(width: Int, height: Int, rgba: ByteArray, stack: List<FxLayerSpec>): ByteArray {
        require(width > 0 && height > 0) { "FX dimensions must be positive" }
        require(rgba.size == width * height * 4) { "FX buffer size does not match dimensions" }
        val active = FxStackPolicy.active(stack)
        var pixels = rgba.copyOf()
        validatePremultiplied(pixels)
        if (active.isEmpty()) return pixels
        for (effect in active) {
            pixels = when (effect.kind) {
                FxKind.GLOW -> glow(width, height, pixels, effect)
                FxKind.BLUR -> blendByOpacity(pixels, boxBlur(width, height, pixels, effect.radiusPx), effect.opacity)
                FxKind.TONE, FxKind.COLOR_OVERLAY -> tone(pixels, effect)
            }
        }
        return pixels
    }

    private fun glow(width: Int, height: Int, source: ByteArray, effect: FxLayerSpec): ByteArray {
        if (effect.radiusPx <= 0f || effect.opacity <= 0f) return source.copyOf()
        val blurred = boxBlur(width, height, source, effect.radiusPx)
        val out = source.copyOf()
        for (i in source.indices step 4) {
            val glowA = mul8(blurred[i + 3].toInt() and 255, (effect.opacity * 255f).roundToInt())
            val inv = 255 - (source[i + 3].toInt() and 255)
            // Glow is placed behind the original pixel, preserving the original edge exactly.
            out[i] = ((source[i].toInt() and 255) + mul8(blurred[i].toInt() and 255, effect.opacity255) * inv / 255).coerceAtMost(255).toByte()
            out[i + 1] = ((source[i + 1].toInt() and 255) + mul8(blurred[i + 1].toInt() and 255, effect.opacity255) * inv / 255).coerceAtMost(255).toByte()
            out[i + 2] = ((source[i + 2].toInt() and 255) + mul8(blurred[i + 2].toInt() and 255, effect.opacity255) * inv / 255).coerceAtMost(255).toByte()
            out[i + 3] = (source[i + 3].toInt() and 255 + mul8(glowA, inv)).coerceAtMost(255).toByte()
        }
        return out
    }

    private fun tone(source: ByteArray, effect: FxLayerSpec): ByteArray {
        val overlayA = ((effect.colorArgb ushr 24) and 255)
        val tr = (effect.colorArgb ushr 16) and 255
        val tg = (effect.colorArgb ushr 8) and 255
        val tb = effect.colorArgb and 255
        val weight = mul8(overlayA, effect.opacity255)
        if (weight == 0) return source.copyOf()
        val out = source.copyOf()
        for (i in source.indices step 4) {
            val srcA = source[i + 3].toInt() and 255
            val a = mul8(weight, srcA)
            val inv = 255 - a
            out[i] = (mul8(tr, a) + mul8(source[i].toInt() and 255, inv)).coerceAtMost(255).toByte()
            out[i + 1] = (mul8(tg, a) + mul8(source[i + 1].toInt() and 255, inv)).coerceAtMost(255).toByte()
            out[i + 2] = (mul8(tb, a) + mul8(source[i + 2].toInt() and 255, inv)).coerceAtMost(255).toByte()
            out[i + 3] = (a + mul8(srcA, inv)).coerceAtMost(255).toByte()
        }
        return out
    }

    private fun blendByOpacity(source: ByteArray, filtered: ByteArray, opacity: Float): ByteArray {
        val weight = (opacity * 255f).roundToInt().coerceIn(0, 255)
        if (weight == 0) return source.copyOf()
        val out = source.copyOf()
        for (i in source.indices step 4) {
            for (c in 0..3) out[i + c] = ((source[i + c].toInt() and 255) +
                ((filtered[i + c].toInt() and 255) - (source[i + c].toInt() and 255)) * weight / 255).coerceIn(0, 255).toByte()
        }
        return out
    }

    private fun boxBlur(width: Int, height: Int, source: ByteArray, radiusPx: Float): ByteArray {
        val radius = radiusPx.roundToInt().coerceIn(0, 128)
        if (radius == 0) return source.copyOf()
        val tmp = ByteArray(source.size)
        val out = ByteArray(source.size)
        val span = radius * 2 + 1
        fun sample(x: Int, y: Int, c: Int): Int = source[(y * width + x) * 4 + c].toInt() and 255
        for (y in 0 until height) for (x in 0 until width) for (c in 0..3) {
            var sum = 0
            for (dx in -radius..radius) sum += sample((x + dx).coerceIn(0, width - 1), y, c)
            tmp[(y * width + x) * 4 + c] = (sum / span).toByte()
        }
        for (y in 0 until height) for (x in 0 until width) for (c in 0..3) {
            var sum = 0
            for (dy in -radius..radius) sum += tmp[((y + dy).coerceIn(0, height - 1) * width + x) * 4 + c].toInt() and 255
            out[(y * width + x) * 4 + c] = (sum / span).toByte()
        }
        return out
    }

    private fun validatePremultiplied(rgba: ByteArray) {
        for (i in rgba.indices step 4) {
            val a = rgba[i + 3].toInt() and 255
            require((rgba[i].toInt() and 255) <= a && (rgba[i + 1].toInt() and 255) <= a &&
                (rgba[i + 2].toInt() and 255) <= a) { "FX buffer must be premultiplied RGBA" }
        }
    }

    private val FxLayerSpec.opacity255: Int get() = (opacity * 255f).roundToInt().coerceIn(0, 255)
    private fun mul8(a: Int, b: Int): Int = (a * b + 127) / 255
    private fun Float.roundToInt(): Int = kotlin.math.round(this).toInt()
}
