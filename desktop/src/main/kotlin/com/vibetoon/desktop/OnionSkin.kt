package com.vibetoon.desktop

import java.awt.image.BufferedImage
import kotlin.math.roundToInt

/**
 * Onion-skin compositing helpers. The previous/next frame is rendered by the working session on the
 * render worker, tinted here and alpha-blended over the live frame by RendererPreview.paintPreview.
 * No layer data is modified: onion references are display-only.
 */
internal const val ONION_PREV_TINT = 0xE0563C // warm red for the previous frame
internal const val ONION_NEXT_TINT = 0x3E8ED8 // steel blue for the next frame
internal const val ONION_ALPHA = 0.38f

// Two onion images are cached at a time, so the source canvas stays small enough for a few MiB.
internal const val ONION_MAX_PIXELS = 4L * 1024 * 1024

/**
 * Returns an ARGB copy of [src] where every visible pixel is repainted with [tintRgb] and its alpha
 * scaled by [alpha]. Fully transparent pixels stay transparent, and an empty source yields an empty
 * image so callers can skip drawing it. Pixels are written non-premultiplied; [BufferedImage.setRGB]
 * premultiplies them for the ARGB_PRE buffer.
 */
internal fun tintOnionFrame(src: BufferedImage, tintRgb: Int, alpha: Float): BufferedImage {
    val strength = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else 0f
    val width = src.width
    val height = src.height
    val out = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE)
    if (width <= 0 || height <= 0) return out
    val source = src.getRGB(0, 0, width, height, null, 0, width)
    val target = IntArray(source.size)
    val red = (tintRgb ushr 16) and 0xFF
    val green = (tintRgb ushr 8) and 0xFF
    val blue = tintRgb and 0xFF
    for (index in source.indices) {
        val sourceAlpha = (source[index] ushr 24) and 0xFF
        if (sourceAlpha == 0) continue
        val outAlpha = (sourceAlpha * strength).roundToInt().coerceIn(0, 255)
        if (outAlpha == 0) continue
        target[index] = (outAlpha shl 24) or (red shl 16) or (green shl 8) or blue
    }
    out.setRGB(0, 0, width, height, target, 0, width)
    return out
}

/** True when the canvas is small enough to keep two extra frame images around for onion skin. */
internal fun onionFrameFits(width: Int, height: Int): Boolean =
    width in 1..4096 && height in 1..4096 && width.toLong() * height.toLong() <= ONION_MAX_PIXELS
