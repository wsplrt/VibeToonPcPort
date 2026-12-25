#pragma once

#include <cstdint>

/**
 * Подложка окна: чем закрашивать область, которая только что открылась при ресайзе.
 *
 * Windows увеличивает клиентскую область раньше, чем приложение успевает нарисовать новый
 * кадр. Этот зазор закрашивает `WM_ERASEBKGND` кистью класса окна; у AWT по умолчанию это
 * `COLOR_WINDOW`, то есть белый — отсюда белая полоса у правого/нижнего края, которая
 * «мигает» на долю секунды. Политика без зависимостей от Win32: её проверяет
 * `WindowThemePolicyTest`, а `WinPointer.cpp` применяет к HWND холста и к рамке DWM.
 *
 * Цветов два, чтобы шва не было видно вообще:
 *  * холст — ровно тот цвет, которым рендерер заливает поле вокруг холста (`kOutsideColor`);
 *  * окно и рамка DWM — фон хрома (`StudioPalette.Window`).
 */
namespace vt::windowtheme {

/** Подложка холста — #171A1F (`kOutsideColor` = {0.09, 0.10, 0.12} в UNORM-таргете). */
constexpr uint32_t kCanvasEraseRgb = 0x171A1F;

/** Подложка окна — #282828, тот же цвет, что `StudioPalette.Window` в Kotlin. */
constexpr uint32_t kWindowEraseRgb = 0x282828;

/** Цвет рамки DWM: как у хрома окна, иначе DWM подсветит край светлым. */
constexpr uint32_t kBorderRgb = kWindowEraseRgb;

/** COLORREF = `0x00BBGGRR`: порядок каналов обратный RGB, и это самая частая ошибка. */
constexpr uint32_t colorRef(uint32_t rgb) {
    return ((rgb & 0xFFu) << 16) | (rgb & 0xFF00u) | ((rgb >> 16) & 0xFFu);
}

/**
 * Закрашивать ли клиентскую область самим в `WM_ERASEBKGND`.
 *
 * Всегда: сообщение приходит именно тогда, когда часть окна только что открылась, а кадр
 * нового размера ещё не презентован. Возвращаем `true`, чтобы нативный код не полагался на
 * DefWindowProc с системной (белой) кистью.
 */
constexpr bool fillOnErase() { return true; }

/**
 * Тёмные атрибуты DWM (immersive dark mode, цвет рамки/заголовка, отключение Mica).
 *
 * Без них DWM на Windows 11 подсвечивает рамку светлым на время ресайза, даже если всё
 * содержимое окна тёмное.
 */
constexpr bool darkDwmAttributes() { return true; }

/** Достаточно ли цвет тёмный, чтобы «белая полоса» не вернулась. */
constexpr bool isDark(uint32_t rgb, uint32_t maxLuma = 0x50) {
    const uint32_t r = (rgb >> 16) & 0xFFu;
    const uint32_t g = (rgb >> 8) & 0xFFu;
    const uint32_t b = rgb & 0xFFu;
    return (r * 299u + g * 587u + b * 114u) / 1000u < maxLuma;
}

}  // namespace vt::windowtheme
