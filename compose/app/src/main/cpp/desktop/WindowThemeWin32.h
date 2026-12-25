#pragma once

// Win32-часть подложки окна: кисть класса окна и тёмные атрибуты DWM.
// Политика (цвета, порядок каналов) — в `desktop/WindowThemePolicy.h`, чтобы её можно было
// тестировать без Win32. Здесь — только применение к HWND.
#include <windows.h>

#include "desktop/WindowThemePolicy.h"

namespace vt::windowtheme {

/**
 * Кисть подложки холста.
 *
 * `DefWindowProc` берёт кисть из класса окна (`hbrBackground`), а у AWT-окон это
 * `COLOR_WINDOW`, то есть белый: при растягивании окна правый/нижний край мигал белым на
 * долю секунды — до кадра нового размера. Кисть создаётся один раз и живёт до выхода из
 * процесса: освобождать кисть, всё ещё висящую на классе окна, нельзя.
 */
inline HBRUSH canvasEraseBrush() {
    static HBRUSH brush = CreateSolidBrush(RGB((kCanvasEraseRgb >> 16) & 0xFF,
                                               (kCanvasEraseRgb >> 8) & 0xFF,
                                               kCanvasEraseRgb & 0xFF));
    return brush;
}

/** `DwmSetWindowAttribute` без линковки с dwmapi.lib: библиотека есть на любой Windows 10+. */
using DwmSetWindowAttributeFn = HRESULT(WINAPI*)(HWND, DWORD, LPCVOID, DWORD);
inline DwmSetWindowAttributeFn dwmSetWindowAttribute() {
    static DwmSetWindowAttributeFn fn = [] {
        HMODULE module = LoadLibraryW(L"dwmapi.dll");
        if (!module) return static_cast<DwmSetWindowAttributeFn>(nullptr);
        return reinterpret_cast<DwmSetWindowAttributeFn>(GetProcAddress(module, "DwmSetWindowAttribute"));
    }();
    return fn;
}

// Идентификаторы DWM-атрибутов заданы числами: часть из них появилась позже SDK, которым
// собирается проект, и макросов может не быть.
constexpr DWORD kDwmUseImmersiveDarkMode = 20;   // Win10 2004+ (19 — на старых сборках)
constexpr DWORD kDwmUseImmersiveDarkModeLegacy = 19;
constexpr DWORD kDwmBorderColor = 34;            // Win11 22000+
constexpr DWORD kDwmCaptionColor = 35;
constexpr DWORD kDwmTextColor = 36;
constexpr DWORD kDwmSystemBackdropType = 38;     // 1 = DWMSBT_NONE (без Mica/белой подложки)

/**
 * Тёмное оформление окна: кисть на класс окна + атрибуты DWM для окна и его рамки.
 *
 * Вызывается с HWND холста (поток окна при установке перехватчика и поток рендера при
 * привязке swap chain). Кисть ставится на класс окна холста: он у AWT один на все canvas'ы
 * процесса, но других heavyweight-canvas'ов в приложении нет, а цвет совпадает с полем
 * вокруг холста.
 */
inline void applyWindowTheme(HWND hwnd) {
    if (!hwnd || !IsWindow(hwnd)) return;
    if (fillOnErase()) {
        HBRUSH brush = canvasEraseBrush();
        if (brush) SetClassLongPtrW(hwnd, GCLP_HBRBACKGROUND, reinterpret_cast<LONG_PTR>(brush));
    }
    if (!darkDwmAttributes()) return;
    DwmSetWindowAttributeFn set = dwmSetWindowAttribute();
    if (!set) return;
    const COLORREF border = static_cast<COLORREF>(colorRef(kBorderRgb));
    const COLORREF text = static_cast<COLORREF>(colorRef(0xDCDCDC));
    const BOOL dark = TRUE;
    int backdrop = 1;   // DWMSBT_NONE: окно рисует себя само, Mica-подложка не просвечивает
    // Красим и холст, и верхнеуровневое окно: во время ресайза DWM компонует всю рамку.
    HWND targets[2] = {hwnd, GetAncestor(hwnd, GA_ROOT)};
    for (HWND target : targets) {
        if (!target || !IsWindow(target)) continue;
        set(target, kDwmUseImmersiveDarkMode, &dark, sizeof(dark));
        set(target, kDwmUseImmersiveDarkModeLegacy, &dark, sizeof(dark));
        set(target, kDwmBorderColor, &border, sizeof(border));
        set(target, kDwmCaptionColor, &border, sizeof(border));
        set(target, kDwmTextColor, &text, sizeof(text));
        set(target, kDwmSystemBackdropType, &backdrop, sizeof(backdrop));
    }
}

/** Залить клиентскую область холста подложкой: ответ на `WM_ERASEBKGND`. */
inline bool fillClientArea(HWND hwnd, HDC dc) {
    if (!fillOnErase() || !hwnd || !dc) return false;
    RECT client{};
    if (!GetClientRect(hwnd, &client)) return false;
    FillRect(dc, &client, canvasEraseBrush());
    return true;
}

}  // namespace vt::windowtheme
