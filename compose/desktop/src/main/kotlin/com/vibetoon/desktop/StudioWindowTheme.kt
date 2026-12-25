package com.vibetoon.desktop

import java.awt.Color

/**
 * Подложка окна и холста: то, что видно в момент ресайза, пока новый край ещё не нарисован.
 *
 * Windows при растягивании окна сначала увеличивает клиентскую область и только потом
 * приложение рисует новый кадр. Зазор закрашивает `WM_ERASEBKGND`: у AWT-компонентов —
 * фоном компонента, у края окна — кистью класса окна, а она у AWT `COLOR_WINDOW`, то есть
 * **белая**. Отсюда белая полоса у правого/нижнего края, которая «мигает» на долю секунды.
 *
 * Лечится не подавлением ресайза, а тем, что каждый участок закрашивается своим цветом
 * темы, поэтому шва не видно вовсе:
 *  * холст — [CANVAS_ERASE_ARGB]: ровно тот цвет, которым рендерер заливает поле вокруг
 *    холста (`kOutsideColor` в `VibeToonRendererD3D11.cpp`);
 *  * хром окна (шапка, доки, статус) — [WINDOW_ERASE_ARGB], то есть `StudioPalette.Window`;
 *  * рамка DWM — [BORDER_ARGB] того же цвета, что хром.
 */
internal object StudioWindowTheme {
    /**
     * ARGB подложки холста — #171A1F.
     *
     * Совпадает с `vt::windowtheme::kCanvasEraseRgb` и с `kOutsideColor`
     * (`{0.09, 0.10, 0.12}` в UNORM-таргете): край холста при ресайзе не отличается от кадра.
     */
    const val CANVAS_ERASE_ARGB: Long = 0xFF171A1FL

    /** ARGB подложки окна — `StudioPalette.Window` (#282828), как фон корня Compose. */
    const val WINDOW_ERASE_ARGB: Long = 0xFF282828L

    /** Цвет рамки, который рисует DWM (`DWMWA_BORDER_COLOR`) — как у хрома окна. */
    const val BORDER_ARGB: Long = WINDOW_ERASE_ARGB

    /** AWT-цвет подложки холста: `Canvas.background` и первая заливка в `paint`. */
    fun awtCanvasErase(): Color = Color((CANVAS_ERASE_ARGB and 0xFFFFFFL).toInt())

    /** AWT-цвет подложки окна: `Window.background` (его и красит AWT при ресайзе). */
    fun awtWindowErase(): Color = Color((WINDOW_ERASE_ARGB and 0xFFFFFFL).toInt())

    /**
     * COLORREF для Win32 (`0x00BBGGRR`, не ARGB).
     *
     * DWM и `SetClassLongPtr(GCLP_HBRBACKGROUND)` ждут именно этот порядок каналов: если
     * передать ARGB, серый край окна станет синим или красным.
     */
    fun colorRef(argb: Long): Long {
        val r = (argb shr 16) and 0xFFL
        val g = (argb shr 8) and 0xFFL
        val b = argb and 0xFFL
        return (b shl 16) or (g shl 8) or r
    }

    /** Непрозрачность: подложка обязана быть плотной, иначе сквозь неё видно белый дефолт окна. */
    fun isOpaque(argb: Long): Boolean = ((argb shr 24) and 0xFFL) == 0xFFL

    /**
     * Тёмный ли цвет: яркость ниже [maxLuma].
     *
     * Порог нужен, чтобы «белая полоса» не вернулась незаметно: если кто-то поменяет
     * константу на светлую, тест это поймает.
     */
    fun isDark(argb: Long, maxLuma: Int = 0x50): Boolean {
        val r = (argb shr 16) and 0xFFL
        val g = (argb shr 8) and 0xFFL
        val b = argb and 0xFFL
        // Обычная luma (Rec. 601) целыми числами — без плавающей точки, без аллокаций.
        val luma = (r * 299 + g * 587 + b * 114) / 1000
        return luma < maxLuma
    }
}
