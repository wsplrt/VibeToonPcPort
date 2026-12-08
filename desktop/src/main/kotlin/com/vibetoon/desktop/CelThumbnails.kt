package com.vibetoon.desktop

import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Immutable premultiplied RGBA8 thumbnail of one cel.
 *
 * The pixel array is never mutated after construction, so the Compose UI thread can read it while the
 * render worker keeps drawing into the live working buffer. A new instance is produced for every cel
 * revision, so object identity doubles as the Compose cache key for the resulting image bitmap.
 */
internal class CelThumb(
    val width: Int,
    val height: Int,
    val premultipliedRgba: ByteArray,
) {
    init {
        require(width > 0 && height > 0) { "Invalid cel thumbnail size ${width}x$height" }
        require(premultipliedRgba.size == width * height * 4) { "Cel thumbnail buffer does not match its size" }
    }

    /** True when every pixel is fully transparent, so the dock can skip the image and keep the checkerboard. */
    fun isEmpty(): Boolean {
        var index = 3
        while (index < premultipliedRgba.size) {
            if (premultipliedRgba[index].toInt() != 0) return false
            index += 4
        }
        return true
    }

    override fun toString(): String = "CelThumb(${width}x$height)"
}

/** Lazily rasterized cel thumbnails; implemented by the editable session model behind its pixel cache. */
internal fun interface CelThumbnailSource {
    /** Thumbnail of the cel that starts on frame [celStart] for [layerId], or null when there is no cel there. */
    fun thumbnail(layerId: Int, celStart: Int): CelThumb?

    companion object {
        /** Source for snapshots that carry no pixel cache (tests, preview-only sessions). */
        val EMPTY = CelThumbnailSource { _, _ -> null }
    }
}

/**
 * Area-averaging downscale of a premultiplied layer buffer into a timeline cel thumbnail.
 *
 * Averaging premultiplied components keeps soft edges correct, and very large canvases (a 4096² PSD
 * layer) are sampled on a stride so one thumbnail never costs more than about [MAX_SAMPLES] reads.
 */
internal object CelThumbnailRasterizer {
    const val MAX_WIDTH = 48
    const val MAX_HEIGHT = 34

    /** Above this many source pixels the sampler strides over rows and columns to stay cheap. */
    const val MAX_SAMPLES = 200_000

    /**
     * Source pixels read per output pixel. A 48×34 thumbnail is ~1.6k pixels, so the whole rasterization
     * costs tens of thousands of reads instead of scanning a multi-megabyte layer buffer.
     */
    const val SAMPLES_PER_TARGET_PIXEL = 16

    fun rasterize(source: ByteArray, sourceWidth: Int, sourceHeight: Int): CelThumb? {
        if (sourceWidth <= 0 || sourceHeight <= 0) return null
        if (source.size.toLong() < sourceWidth.toLong() * sourceHeight * 4L) return null
        val scale = minOf(MAX_WIDTH.toFloat() / sourceWidth, MAX_HEIGHT.toFloat() / sourceHeight)
        val targetWidth = (sourceWidth * scale).roundToInt().coerceIn(1, minOf(MAX_WIDTH, sourceWidth))
        val targetHeight = (sourceHeight * scale).roundToInt().coerceIn(1, minOf(MAX_HEIGHT, sourceHeight))
        val sourcePixels = sourceWidth.toLong() * sourceHeight
        val budget = minOf(MAX_SAMPLES.toLong(), targetWidth.toLong() * targetHeight * SAMPLES_PER_TARGET_PIXEL)
        val stride = if (sourcePixels > budget) {
            ceil(sqrt(sourcePixels.toDouble() / budget)).toInt().coerceAtLeast(1)
        } else {
            1
        }
        val out = ByteArray(targetWidth * targetHeight * 4)
        for (targetY in 0 until targetHeight) {
            val y0 = (targetY * sourceHeight) / targetHeight
            val y1 = (((targetY + 1) * sourceHeight) / targetHeight).coerceAtLeast(y0 + 1)
            for (targetX in 0 until targetWidth) {
                val x0 = (targetX * sourceWidth) / targetWidth
                val x1 = (((targetX + 1) * sourceWidth) / targetWidth).coerceAtLeast(x0 + 1)
                var sumR = 0
                var sumG = 0
                var sumB = 0
                var sumA = 0
                var samples = 0
                var y = y0
                while (y < y1) {
                    val rowOffset = y * sourceWidth
                    var x = x0
                    while (x < x1) {
                        val offset = (rowOffset + x) * 4
                        sumR += source[offset].toInt() and 0xFF
                        sumG += source[offset + 1].toInt() and 0xFF
                        sumB += source[offset + 2].toInt() and 0xFF
                        sumA += source[offset + 3].toInt() and 0xFF
                        samples++
                        x += stride
                    }
                    y += stride
                }
                if (samples <= 0) continue
                val target = (targetY * targetWidth + targetX) * 4
                out[target] = (sumR / samples).toByte()
                out[target + 1] = (sumG / samples).toByte()
                out[target + 2] = (sumB / samples).toByte()
                out[target + 3] = (sumA / samples).toByte()
            }
        }
        return CelThumb(targetWidth, targetHeight, out)
    }
}
