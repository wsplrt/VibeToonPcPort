package com.vibetoon.desktop

import java.awt.AlphaComposite
import java.awt.Graphics2D
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Один прозрачный прокси на render worker. Порядок байт соответствует DXGI B8G8R8A8. */
internal class EditOverlayBuffer {
    private var image: BufferedImage? = null
    private var storage: ByteBuffer? = null
    val width get() = image?.width ?: 0
    val height get() = image?.height ?: 0

    fun render(viewWidth: Int, viewHeight: Int, paint: (Graphics2D) -> Unit): ByteBuffer {
        require(viewWidth > 0 && viewHeight > 0)
        val scale = minOf(1.0, 1024.0 / maxOf(viewWidth, viewHeight))
        val w = (viewWidth * scale).roundToInt().coerceAtLeast(1)
        val h = (viewHeight * scale).roundToInt().coerceAtLeast(1)
        if (width != w || height != h) {
            image = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB_PRE)
            if ((storage?.capacity() ?: 0) < w * h * 4) {
                storage = ByteBuffer.allocateDirect(1024 * 1024 * 4).order(ByteOrder.LITTLE_ENDIAN)
            }
        }
        val target = checkNotNull(image)
        val g = target.createGraphics()
        try {
            g.composite = AlphaComposite.Clear
            g.fillRect(0, 0, w, h)
            g.composite = AlphaComposite.SrcOver
            g.scale(w.toDouble() / viewWidth, h.toDouble() / viewHeight)
            paint(g)
        } finally {
            g.dispose()
        }
        val bytes = checkNotNull(storage)
        bytes.clear().limit(w * h * 4)
        bytes.asIntBuffer().put((target.raster.dataBuffer as DataBufferInt).data)
        return bytes
    }
}
