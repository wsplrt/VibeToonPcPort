package com.vibetoon.desktop

import java.awt.Point
import java.awt.Transparency
import java.awt.color.ColorSpace
import java.awt.image.BufferedImage
import java.awt.image.ComponentColorModel
import java.awt.image.DataBuffer
import java.awt.image.PixelInterleavedSampleModel
import java.awt.image.Raster
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Кадр вьюпорта прямо из нативного буфера: RGBA8 premultiplied, сверху вниз.
 *
 * Содержимое не копируется: BufferedImage читает байты из прямого ByteBuffer, который
 * отдаёт Direct3D 11-хост. Хост держит два буфера кадра по кругу, поэтому кадр,
 * который сейчас рисует EDT, не перезаписывается следующим рендером.
 */
internal class DirectFrameBuffer(private val buffer: ByteBuffer, size: Int) : DataBuffer(DataBuffer.TYPE_BYTE, size) {
    init {
        buffer.order(ByteOrder.nativeOrder())
    }

    override fun getElem(i: Int): Int = buffer.get(i).toInt() and 0xFF
    override fun setElem(i: Int, value: Int) { buffer.put(i, value.toByte()) }
    override fun getElem(bank: Int, i: Int): Int = getElem(i)
    override fun setElem(bank: Int, i: Int, value: Int) = setElem(i, value)
}

internal val SRGB_COLOR_SPACE: ColorSpace = ColorSpace.getInstance(ColorSpace.CS_sRGB)

/** Premultiplied RGBA-кадр без лишней копии в int[]: данные остаются в native-памяти. */
internal fun directFrameImage(buffer: ByteBuffer, width: Int, height: Int): BufferedImage {
    require(width > 0 && height > 0) { "Invalid frame size" }
    val stride = width * 4
    require(buffer.isDirect && buffer.capacity() >= stride * height) { "Frame buffer is too small" }
    val sampleModel = PixelInterleavedSampleModel(DataBuffer.TYPE_BYTE, width, height, 4, stride, intArrayOf(0, 1, 2, 3))
    val raster = Raster.createWritableRaster(sampleModel, DirectFrameBuffer(buffer, stride * height), Point(0, 0))
    val colorModel = ComponentColorModel(
        SRGB_COLOR_SPACE, intArrayOf(0, 1, 2, 3), true, true, Transparency.TRANSLUCENT, DataBuffer.TYPE_BYTE,
    )
    return BufferedImage(colorModel, raster, false, null)
}

/**
 * Кадр для отрисовки. По умолчанию — без копирования; если среда не умеет рисовать
 * изображение поверх прямого буфера, откатываемся на одну явную копию и не ломаем вьюпорт.
 */
internal fun frameImage(buffer: ByteBuffer, width: Int, height: Int): BufferedImage =
    try {
        directFrameImage(buffer, width, height)
    } catch (failure: Throwable) {
        System.err.println("Direct frame fallback: ${failure.javaClass.simpleName}: ${failure.message}")
        copyFrameImage(buffer, width, height)
    }

private fun copyFrameImage(buffer: ByteBuffer, width: Int, height: Int): BufferedImage {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE)
    val pixels = (image.raster.dataBuffer as java.awt.image.DataBufferInt).data
    val row = ByteArray(width * 4)
    val stride = width * 4
    for (y in 0 until height) {
        buffer.position(y * stride)
        buffer.get(row, 0, stride)
        val base = y * width
        for (x in 0 until width) {
            val i = x * 4
            val r = row[i].toInt() and 0xFF
            val g = row[i + 1].toInt() and 0xFF
            val b = row[i + 2].toInt() and 0xFF
            val a = row[i + 3].toInt() and 0xFF
            pixels[base + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
    return image
}

/** Диагностический (треугольник) кадр приходит как ARGB-массив: переводим его в изображение. */
internal fun argbFrameImage(data: IntArray, width: Int, height: Int): BufferedImage {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    val pixels = (image.raster.dataBuffer as java.awt.image.DataBufferInt).data
    System.arraycopy(data, 0, pixels, 0, pixels.size)
    return image
}

/** Прямой RGBA8-буфер из изображения: нужен для кальки и редких полных загрузок. */
internal fun rgbaBytes(image: BufferedImage, premultiplied: Boolean = true): ByteBuffer {
    val width = image.width
    val height = image.height
    val out = ByteBuffer.allocateDirect(width * height * 4)
    val row = IntArray(width)
    for (y in 0 until height) {
        image.getRGB(0, y, width, 1, row, 0, width)
        for (x in 0 until width) {
            val pixel = row[x]
            val alpha = (pixel ushr 24) and 0xFF
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            if (premultiplied && alpha != 255) {
                out.put(((r * alpha + 127) / 255).toByte())
                out.put(((g * alpha + 127) / 255).toByte())
                out.put(((b * alpha + 127) / 255).toByte())
            } else {
                out.put(r.toByte())
                out.put(g.toByte())
                out.put(b.toByte())
            }
            out.put(alpha.toByte())
        }
    }
    out.flip()
    return out
}
