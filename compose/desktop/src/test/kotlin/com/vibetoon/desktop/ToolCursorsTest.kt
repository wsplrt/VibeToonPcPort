package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Курсоры всех инструментов (sprint 26).
 *
 * Первопричина: системный курсор всегда скрывался, а видимый прицел рисовал D3D — только для
 * инструментов со штрихом. У пипетки, панорамы и зума не оставалось ничего, и курсор
 * «пропадал». Тест фиксирует, что для каждого инструмента политика выдаёт либо нативный
 * прицел, либо собственную читаемую графику — «невидимых» вариантов нет.
 */
internal class ToolCursorsTest {

    private fun spec(tool: StudioTool, diameter: Float = 24f, zoom: Float = 1f, dpi: Float = 1f) =
        ToolCursorPolicy.specFor(tool, diameter, zoom, dpi)

    @Test
    fun everyToolHasAVisibleCursorOrTheNativeRing() {
        for (tool in StudioTool.entries) {
            val s = spec(tool)
            if (s.hidden) {
                // Нативный прицел — только у инструментов со штрихом: там важен диаметр в пикселях.
                assertTrue(tool.strokeTool != null, "$tool скрыт, но прицела у него нет")
            } else {
                assertTrue(
                    s.sizePx in ToolCursorPolicy.MIN_SIZE_PX..ToolCursorPolicy.MAX_SIZE_PX,
                    "$tool: размер ${s.sizePx} вне диапазона",
                )
                assertTrue(s.glyph != CursorGlyph.NATIVE_RING)
            }
        }
    }

    @Test
    fun paintingToolsKeepTheGpuRingAndOthersGetGraphics() {
        for (tool in listOf(StudioTool.BRUSH, StudioTool.MARKER, StudioTool.ERASER, StudioTool.SMUDGE)) {
            assertTrue(spec(tool).hidden, "$tool должен использовать нативный прицел D3D")
        }
        assertEquals(CursorGlyph.PICKER, spec(StudioTool.EYEDROPPER).glyph)
        assertEquals(CursorGlyph.HAND, spec(StudioTool.HAND).glyph)
        assertEquals(CursorGlyph.MAGNIFIER, spec(StudioTool.ZOOM).glyph)
    }

    @Test
    fun sizeFollowsDpiAndZoom() {
        val base = spec(StudioTool.EYEDROPPER, diameter = 8f, zoom = 1f, dpi = 1f).sizePx
        val hiDpi = spec(StudioTool.EYEDROPPER, diameter = 8f, zoom = 1f, dpi = 2f).sizePx
        assertTrue(hiDpi >= base, "на HiDPI курсор не мельче: $base -> $hiDpi")

        val small = spec(StudioTool.EYEDROPPER, diameter = 10f, zoom = 0.25f, dpi = 1f).sizePx
        val large = spec(StudioTool.EYEDROPPER, diameter = 400f, zoom = 4f, dpi = 1f).sizePx
        assertTrue(large > small, "крупная кисть при большом зуме даёт крупный прицел: $small -> $large")
        assertTrue(large <= ToolCursorPolicy.MAX_SIZE_PX, "но не больше предела: $large")

        // Мусорные входы не ломают курсор.
        val broken = ToolCursorPolicy.specFor(StudioTool.ZOOM, Float.NaN, Float.NaN, Float.NaN)
        assertTrue(broken.sizePx in ToolCursorPolicy.MIN_SIZE_PX..ToolCursorPolicy.MAX_SIZE_PX)
    }

    @Test
    fun hotspotIsInsideTheImage() {
        for (glyph in CursorGlyph.entries) {
            val size = 32
            val hotspot = ToolCursorPolicy.hotspotFor(glyph, size)
            assertTrue(hotspot.x in 0 until size && hotspot.y in 0 until size, "$glyph: $hotspot")
        }
        assertTrue(spec(StudioTool.HAND).hotspot.x == spec(StudioTool.HAND).sizePx / 2)
    }

    @Test
    fun renderedGlyphsAreReadableOnLightAndDarkCanvas() {
        // Контраст строится на двух слоях: тёмная обводка + светлая линия. Проверяем, что в
        // картинке действительно есть и очень тёмные, и очень светлые непрозрачные пиксели.
        for (glyph in listOf(CursorGlyph.PICKER, CursorGlyph.HAND, CursorGlyph.MAGNIFIER, CursorGlyph.CROSSHAIR)) {
            val image = ToolCursorPolicy.render(glyph, 32)
            var hasDark = false
            var hasLight = false
            for (y in 0 until image.height) {
                for (x in 0 until image.width) {
                    val argb = image.getRGB(x, y)
                    if ((argb ushr 24) < 0x80) continue
                    val r = (argb ushr 16) and 0xFF
                    val g = (argb ushr 8) and 0xFF
                    val b = argb and 0xFF
                    if (r < 60 && g < 60 && b < 60) hasDark = true
                    if (r > 200 && g > 200 && b > 200) hasLight = true
                }
            }
            assertTrue(hasDark, "$glyph: нет тёмного контура — потеряется на светлом холсте")
            assertTrue(hasLight, "$glyph: нет светлой линии — потеряется на тёмном холсте")
        }
    }

    @Test
    fun cursorObjectsAreCachedPerGlyphAndSize() {
        // Кэш — единственное, что удерживает смену инструмента вдали от горячего пути штриха.
        val first = ToolCursors.cursorFor(spec(StudioTool.HAND))
        val second = ToolCursors.cursorFor(spec(StudioTool.HAND))
        assertTrue(first === second, "одинаковый курсор должен браться из кэша")
        assertTrue(spec(StudioTool.BRUSH).hidden, "кисти остаются со скрытым системным курсором")
        assertNotEquals(CursorGlyph.HAND, spec(StudioTool.EYEDROPPER).glyph)
    }
}
