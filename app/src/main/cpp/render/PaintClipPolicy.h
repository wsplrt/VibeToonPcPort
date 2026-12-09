#pragma once
#include <algorithm>
#include <cstdint>

// 0.4.4: выделение как маска рисования. Кисть, ластик и градиент запекаются в слой через покрытие выделения
// (0..255, мягкий край лассо/овала): за выделением пиксели не меняются. Правила без GL - для теста.
namespace vt::paintclip {

struct Clip {
    uint64_t key = 0;          // 0 - маски нет; другой ключ - другое выделение (текстура грузится заново)
    int layer = -1, w = 0, h = 0;
    int bx0 = 0, by0 = 0, bx1 = 0, by1 = 0;   // охват выделения в пикселях слоя, x1/y1 не включены
};

// Охват должен лежать внутри слоя и быть непустым.
inline bool validBounds(int w, int h, int bx0, int by0, int bx1, int by1) {
    return w > 0 && h > 0 && bx0 >= 0 && by0 >= 0 && bx1 <= w && by1 <= h && bx1 > bx0 && by1 > by0;
}

// Маска действует только на тот слой (и тот размер текстуры), для которого посчитано выделение.
inline bool applies(const Clip& c, int layer, int w, int h) {
    return c.key != 0 && c.layer == layer && c.w == w && c.h == h && validBounds(c.w, c.h, c.bx0, c.by0, c.bx1, c.by1);
}

// Текстура маски грузится, только когда выделение сменилось или текстуры ещё нет (смена контекста).
inline bool needsUpload(uint64_t loadedKey, bool haveTexture, uint64_t wantKey) {
    return wantKey != 0 && (!haveTexture || loadedKey != wantKey);
}

// Прямоугольник штриха обрезается охватом выделения: меньше запекания и меньше пикселей в Undo.
// false - штрих целиком за выделением (запекать нечего).
inline bool clampRect(const Clip& c, int& x0, int& y0, int& x1, int& y1) {
    x0 = std::max(x0, c.bx0); y0 = std::max(y0, c.by0);
    x1 = std::min(x1, c.bx1); y1 = std::min(y1, c.by1);
    return x1 > x0 && y1 > y0;
}

// Байты маски одного слоя (R8): переполнение размера на 32-битных устройствах запрещено.
inline bool maskBytes(int w, int h, size_t& out) {
    if (w <= 0 || h <= 0) return false;
    const uint64_t n = static_cast<uint64_t>(w) * static_cast<uint64_t>(h);
    if (n > static_cast<uint64_t>(SIZE_MAX) || n > (1ull << 30)) return false;
    out = static_cast<size_t>(n);
    return true;
}

}  // namespace vt::paintclip
