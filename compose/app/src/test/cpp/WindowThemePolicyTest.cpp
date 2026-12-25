// Спринт 21, п.1: подложка окна при ресайзе не должна быть светлой.
#include "desktop/WindowThemePolicy.h"

#include <cassert>
#include <cstdio>

int main() {
    using namespace vt::windowtheme;

    // Белая полоса — это COLOR_WINDOW (белый) в WM_ERASEBKGND. Подложка обязана быть тёмной.
    assert(isDark(kCanvasEraseRgb));
    assert(isDark(kWindowEraseRgb));
    assert(isDark(kBorderRgb));
    assert(!isDark(0xFFFFFF));
    assert(!isDark(0x808080));

    // Холст красится тем же цветом, что поле вокруг холста в рендерере (kOutsideColor).
    assert(kCanvasEraseRgb == 0x171A1F);
    // Окно и рамка — фон хрома StudioPalette.Window (#282828), тот же, что в StudioWindowTheme.
    assert(kWindowEraseRgb == 0x282828);
    assert(kBorderRgb == kWindowEraseRgb);

    // COLORREF — 0x00BBGGRR, не RGB: перепутанные каналы дают красную/синюю полосу вместо серой.
    assert(colorRef(0xFF102030) == 0x00302010);
    assert(colorRef(0x003366CC) == 0x00CC6633);
    // Для серого оттенка каналы совпадают: край окна не окрашивается.
    assert(colorRef(kWindowEraseRgb) == kWindowEraseRgb);
    assert(colorRef(kCanvasEraseRgb) == 0x001F1A17);
    // Прозрачность в COLORREF не входит: старший байт всегда нулевой.
    assert((colorRef(0xFF3366CC) >> 24) == 0);

    // Политика ресайза: закрашивать всегда и всегда включать тёмные атрибуты DWM.
    assert(fillOnErase());
    assert(darkDwmAttributes());

    std::printf("Window theme policy OK: canvas=#%06X window=#%06X border COLORREF=0x%06X\n",
                kCanvasEraseRgb, kWindowEraseRgb, colorRef(kBorderRgb));
    return 0;
}
