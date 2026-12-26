package com.vibetoon.desktop

import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Иконки студии — один набор ассетов на всё приложение.
 *
 * Раньше левая панель рисовала синтетические векторные глифы, а колесо-пирог — настоящие
 * tabler-svg. Тест фиксирует, что источник теперь один: у каждого инструмента есть реальный
 * ассет в classpath, пути уникальны, а вписывание в квадрат центрирует иконку (это и был
 * визуальный дефект «иконка съехала в угол»).
 */
internal class StudioIconTest {

    @Test
    fun everyToolMapsToARealAsset() {
        val paths = StudioTool.entries.map { StudioIcons.assetFor(it) }
        assertEquals(paths.size, paths.toSet().size, "у каждого инструмента свой ассет")
        for (tool in StudioTool.entries) {
            val path = StudioIcons.assetFor(tool)
            assertTrue(path.startsWith("assets/tabler/"), "$tool: ассет должен быть из набора tabler")
            assertTrue(path.endsWith(".svg"), "$tool: ожидается svg-ассет, а не растровая заглушка")
            assertTrue(StudioIcons.assetExists(path), "$tool: ассет $path отсутствует в ресурсах")
        }
    }

    @Test
    fun paintingToolsShareThePieMenuAssets() {
        // Левая панель и колесо-пирог обязаны показывать один и тот же файл для одного инструмента.
        assertEquals(PieAction.BRUSH.icon, StudioIcons.assetFor(StudioTool.BRUSH))
        assertEquals(PieAction.MARKER.icon, StudioIcons.assetFor(StudioTool.MARKER))
        assertEquals(PieAction.ERASER.icon, StudioIcons.assetFor(StudioTool.ERASER))
        assertEquals(PieAction.EYEDROPPER.icon, StudioIcons.assetFor(StudioTool.EYEDROPPER))
    }

    @Test
    fun everyPieActionAssetExists() {
        for (action in PieAction.entries) {
            assertTrue(StudioIcons.assetExists(action.icon), "${action.name}: ${action.icon} отсутствует")
        }
    }

    @Test
    fun normalizeCentersTheGlyphInsideTheSquare() {
        // Ассет с содержимым в левом верхнем углу и полями — как tabler 24x24.
        val source = BufferedImage(24, 24, BufferedImage.TYPE_INT_ARGB)
        for (y in 2 until 10) {
            for (x in 2 until 10) source.setRGB(x, y, 0xFF000000.toInt())
        }
        val out = StudioIcons.normalize(source, 32)
        assertEquals(32, out.width)
        assertEquals(32, out.height)
        var minX = out.width
        var maxX = -1
        var minY = out.height
        var maxY = -1
        for (y in 0 until out.height) {
            for (x in 0 until out.width) {
                if (((out.getRGB(x, y) ushr 24) and 0xFF) <= 8) continue
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        assertTrue(maxX >= minX && maxY >= minY, "иконка не должна быть пустой")
        val centerX = (minX + maxX) / 2
        val centerY = (minY + maxY) / 2
        assertTrue(kotlin.math.abs(centerX - 15) <= 1, "иконка должна быть центрирована по X (было $centerX)")
        assertTrue(kotlin.math.abs(centerY - 15) <= 1, "иконка должна быть центрирована по Y (было $centerY)")
        // Вписывание: содержимое занимает почти весь квадрат, но не выходит за него.
        assertTrue(maxX - minX + 1 >= 24, "иконка должна быть крупной (масштаб вписывания)")
        assertTrue(maxX < out.width && maxY < out.height)
    }

    @Test
    fun normalizeOfAnEmptyImageStaysTransparent() {
        val empty = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB)
        val out = StudioIcons.normalize(empty, 20)
        assertEquals(20, out.width)
        for (y in 0 until out.height) {
            for (x in 0 until out.width) {
                assertEquals(0, (out.getRGB(x, y) ushr 24) and 0xFF, "пустой ассет не должен давать мусор")
            }
        }
    }

    /**
     * Приёмка sprint22: в левой панели иконка стоит чуть ниже центра слота.
     *
     * Проверка держит три инварианта сразу: сдвиг действительно есть (глиф ниже центра),
     * горизонтальное центрирование от него не страдает, а нижний край не обрезается.
     */
    @Test
    fun panelGlyphSitsSlightlyBelowTheCentreWithoutClipping() {
        val source = BufferedImage(24, 24, BufferedImage.TYPE_INT_ARGB)
        for (y in 4 until 20) {
            for (x in 4 until 20) source.setRGB(x, y, 0xFF000000.toInt())
        }
        val size = 32
        val drop = StudioIcons.toolGlyphOffsetPx(size)
        assertTrue(drop >= 1, "сдвиг должен быть виден (было $drop px)")
        assertTrue(StudioIcons.toolGlyphOffsetPx(40) >= StudioIcons.toolGlyphOffsetPx(20),
            "сдвиг растёт вместе со слотом, а не живёт константой в px")
        val out = StudioIcons.normalize(source, size, drop)
        var minX = out.width
        var maxX = -1
        var minY = out.height
        var maxY = -1
        for (y in 0 until out.height) {
            for (x in 0 until out.width) {
                if (((out.getRGB(x, y) ushr 24) and 0xFF) <= 8) continue
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        assertTrue(maxX >= minX && maxY >= minY, "глиф не должен пропасть")
        // Горизонталь — ровно по центру, независимо от сдвига.
        assertTrue(kotlin.math.abs((minX + maxX) / 2 - (size - 1) / 2) <= 1,
            "по горизонтали иконка остаётся в центре (было ${(minX + maxX) / 2})")
        // Вертикаль — ниже центра, но внутри квадрата: нижний край не обрезан.
        assertTrue((minY + maxY) / 2 > (size - 1) / 2, "иконка должна быть ниже центра (было ${(minY + maxY) / 2})")
        assertTrue(maxY < out.height, "нижний край не должен обрезаться (было $maxY)")
    }

    @Test
    fun glyphOffsetIsBoundedAndKeepsTheCachedVariantsApart() {
        assertEquals(0, StudioIcons.toolGlyphOffsetPx(0), "нулевой слот не даёт сдвига")
        for (size in listOf(8, 12, 16, 20, 24, 32, 40, 64)) {
            val drop = StudioIcons.toolGlyphOffsetPx(size)
            assertTrue(drop >= 0 && drop <= size / 4, "сдвиг $drop px вне границ для $size px")
        }
        // Кэш различает варианты: сдвинутая иконка панели не подменяет центрированную иконку колеса.
        StudioIcons.clearCaches()
        val panel = StudioIcons.icon("assets/tabler/brush.svg", 24, 0xE0E0E0, StudioIcons.toolGlyphOffsetPx(24))
        val wheel = StudioIcons.icon("assets/tabler/brush.svg", 24, 0xE0E0E0)
        if (panel != null && wheel != null) {
            assertTrue(panel !== wheel, "вариант со сдвигом и вариант колеса — разные записи кэша")
        }
    }

    @Test
    fun missingAssetIsReportedWithoutThrowing() {
        assertNull(StudioIcons.bitmap("assets/tabler/definitely-missing.svg", 20, 0xFFE0E0E0.toInt()))
        assertTrue(!StudioIcons.assetExists("assets/tabler/definitely-missing.svg"))
    }

    @Test
    fun rasterizedIconIsTintedByTheRequestedColour() {
        // Растеризация идёт через Skia: если в этом окружении она недоступна, проверка
        // пропускается — но там, где доступна, цвет обязан быть ровно тем, что задала тема.
        StudioIcons.clearCaches()
        val rgb = 0xE0E0E0
        val icon = StudioIcons.icon("assets/tabler/brush.svg", 20, rgb)
        if (icon == null) return
        var opaque = 0
        for (y in 0 until icon.height) {
            for (x in 0 until icon.width) {
                val argb = icon.getRGB(x, y)
                val alpha = (argb ushr 24) and 0xFF
                if (alpha <= 8) continue
                ++opaque
                assertEquals(rgb, argb and 0xFFFFFF, "пиксель иконки должен быть перекрашен в цвет панели")
            }
        }
        assertTrue(opaque > 40, "иконка не должна быть пустой (непрозрачных пикселей: $opaque)")
        // Второй запрос того же размера/цвета отдаёт ту же самую картинку из кэша.
        assertTrue(StudioIcons.icon("assets/tabler/brush.svg", 20, rgb) === icon, "иконка кэшируется")
    }
}
