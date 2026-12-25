package com.vibetoon.desktop

import androidx.compose.ui.graphics.toArgb
import com.vibetoon.desktop.theme.StudioPalette
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Спринт 21, п.1: при растягивании окна не должно быть белой полосы по краю.
 *
 * Подложку закрашивают три участника: AWT-компонент холста, окно и нативный `WM_ERASEBKGND`.
 * Тест фиксирует, что цвета тёмные, плотные и совпадают с палитрой (шва не видно), а порядок
 * каналов COLORREF не перепутан (иначе серая полоса стала бы цветной).
 */
class WindowThemeTest {
    @Test fun canvasEraseMatchesRendererOutsideColor() {
        // #171A1F = kOutsideColor рендерера {0.09, 0.10, 0.12} и kCanvasEraseRgb в нативном коде.
        assertEquals(0xFF171A1FL, StudioWindowTheme.CANVAS_ERASE_ARGB)
        val awt = StudioWindowTheme.awtCanvasErase()
        assertEquals(0x17, awt.red)
        assertEquals(0x1A, awt.green)
        assertEquals(0x1F, awt.blue)
        assertEquals(255, awt.alpha)
    }

    @Test fun windowEraseMatchesChromePalette() {
        // #282828 = StudioPalette.Window: подложка окна не отличается от фона хрома.
        assertEquals(0xFF282828L, StudioWindowTheme.WINDOW_ERASE_ARGB)
        assertEquals(StudioWindowTheme.WINDOW_ERASE_ARGB, StudioPalette.Window.toArgb().toLong() and 0xFFFFFFFFL)
        assertEquals(StudioWindowTheme.WINDOW_ERASE_ARGB, StudioWindowTheme.BORDER_ARGB)
        val awt = StudioWindowTheme.awtWindowErase()
        assertEquals(0x28, awt.red)
        assertEquals(0x28, awt.green)
        assertEquals(0x28, awt.blue)
    }

    @Test fun eraseColorsAreOpaqueAndDark() {
        assertTrue(StudioWindowTheme.isOpaque(StudioWindowTheme.CANVAS_ERASE_ARGB))
        assertTrue(StudioWindowTheme.isOpaque(StudioWindowTheme.WINDOW_ERASE_ARGB))
        assertTrue(StudioWindowTheme.isDark(StudioWindowTheme.CANVAS_ERASE_ARGB))
        assertTrue(StudioWindowTheme.isDark(StudioWindowTheme.WINDOW_ERASE_ARGB))
        assertTrue(StudioWindowTheme.isDark(StudioWindowTheme.BORDER_ARGB))
        // Белый и средний серый — ровно то, что раньше мигало; политика их отвергает.
        assertFalse(StudioWindowTheme.isDark(0xFFFFFFFFL))
        assertFalse(StudioWindowTheme.isDark(0xFF808080L))
    }

    @Test fun colorRefUsesBgrOrder() {
        // COLORREF = 0x00BBGGRR: у DWM порядок каналов обратный RGB.
        assertEquals(0x00302010L, StudioWindowTheme.colorRef(0xFF102030L))
        assertEquals(0x00CC6633L, StudioWindowTheme.colorRef(0xFF3366CCL))
        // Для серого оттенка каналы совпадают — край окна не окрашивается.
        // COLORREF не содержит альфы: сравниваем младшие 24 бита.
        assertEquals(
            StudioWindowTheme.WINDOW_ERASE_ARGB and 0xFFFFFFL,
            StudioWindowTheme.colorRef(StudioWindowTheme.WINDOW_ERASE_ARGB),
        )
        // Прозрачность в COLORREF не входит.
        assertEquals(0L, StudioWindowTheme.colorRef(0xFF3366CCL) shr 24)
    }
}
