package com.vibetoon.desktop

import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/**
 * PNG-мост для QR-кодов пресетов: экспорт картинки в файл и чтение обратно.
 *
 * Нужен для шаринга через мессенджеры и для импорта «сфотографированного» кода: на вход
 * достаточно любого изображения с тёмным кодом на светлом фоне — [QrImage.sample] сам
 * найдёт границы и шаг модуля.
 */
internal object QrPng {
    /** null — успех, иначе текст ошибки (картинка не пресет, поэтому отдельный тип). */
    fun write(bitmap: QrBitmap, path: Path): String? = try {
        val image = BufferedImage(bitmap.width, bitmap.height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) image.setRGB(x, y, bitmap.argb[y * bitmap.width + x])
        }
        path.parent?.let { Files.createDirectories(it) }
        if (!ImageIO.write(image, "png", path.toFile())) "PNG не записан: формат не поддержан" else null
    } catch (e: Throwable) {
        "не удалось записать QR в PNG: ${e.message ?: e::class.simpleName}"
    }

    fun read(path: Path): QrBitmap? = try {
        val image = ImageIO.read(path.toFile()) ?: return null
        val width = image.width
        val height = image.height
        val argb = IntArray(width * height)
        // getRGB пачкой: построчный вызов на больших картинках заметно медленнее.
        image.getRGB(0, 0, width, height, argb, 0, width)
        QrBitmap(width, height, argb)
    } catch (_: Throwable) {
        null
    }

    /** Читает QR с PNG-файла и сразу возвращает пресет. */
    fun readPreset(path: Path): BrushPresetResult {
        val bitmap = read(path) ?: return BrushPresetResult.Error("не удалось открыть картинку: ${path.fileName}")
        return BrushPresetCodec.decodeQr(bitmap)
    }

    fun writePresetQr(preset: BrushPreset, path: Path): String? {
        val matrix = when (val encoded = BrushPresetCodec.encodeQr(preset)) {
            is QrEncodeResult.Ok -> encoded.matrix
            is QrEncodeResult.Error -> return encoded.message
        }
        return write(matrix.toBitmap(scale = 8, quietZone = 4), path)
    }
}
