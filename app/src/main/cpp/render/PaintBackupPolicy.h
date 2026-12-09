// 0.5.1: копия слоя «до штриха» (backup) и её проверка. Чистые функции без GL: проверяются нативным тестом в CI.
//
// Штрих запекается так: прямоугольник слоя возвращается из копии «до», поверх ложится буфер штриха. Если копия «до»
// не совпадает с содержимым слоя (копирование при начале штриха не выполнилось - ошибка драйвера на blit, новая цель
// с мусором видеопамяти, текстуру слоя подменили посреди штриха), каждое запекание вписывает в слой чужие пиксели:
// по ходу кисти появляются белые/прозрачные «ступеньки» размером с пакет штампов (белые квадраты из отзыва 0.5.0).
//
// Правила:
//  - новые цели штриха очищаются в прозрачный сразу при создании (мусор драйвера не попадает в слой никогда);
//  - копия слоя в «до» и обратно делается шейдером (texelFetch 1:1) - на всех драйверах одинаково; blit - только запасной путь;
//  - ошибка GL при начале штриха отменяет штрих целиком (раньше штрих оставался открытым и запекался из пустой копии);
//  - текстура слоя, подменённая посреди штриха (другой id или размер), штрих не получает: он отменяется без записи.
#pragma once

namespace vt {
namespace paintbackup {

// Штрих можно продолжать: у слоя та же текстура (id) и тот же размер, что при начале штриха.
inline bool targetValid(unsigned beginTex, unsigned curTex, int beginW, int beginH, int curW, int curH) {
    return beginTex != 0 && curTex == beginTex && beginW > 0 && beginH > 0 && curW == beginW && curH == beginH;
}

// Итог начала штриха: копия «до» сделана без ошибок GL - штрих открыт; иначе закрыт (не запекается).
inline bool beginSucceeded(bool copied, bool glOk) { return copied && glOk; }

// Прямоугольник копии внутри цели w x h (x, y, cw, ch на выходе); false - пусто.
inline bool clampRect(int w, int h, int& x, int& y, int& cw, int& ch) {
    if (w <= 0 || h <= 0 || cw <= 0 || ch <= 0) return false;
    long long x0 = x, y0 = y, x1 = static_cast<long long>(x) + cw, y1 = static_cast<long long>(y) + ch;
    if (x0 < 0) x0 = 0;
    if (y0 < 0) y0 = 0;
    if (x1 > w) x1 = w;
    if (y1 > h) y1 = h;
    if (x1 <= x0 || y1 <= y0) return false;
    x = static_cast<int>(x0); y = static_cast<int>(y0);
    cw = static_cast<int>(x1 - x0); ch = static_cast<int>(y1 - y0);
    return true;
}

// Новая цель штриха (другой размер слоя) - очищается целиком до первого использования.
inline bool clearOnCreate(bool created) { return created; }

// Способ копии слой <-> «до штриха». Проверяется на первых штрихах каждого GL-контекста: несколько пикселей слоя и копии
// читаются и сравниваются. Шейдер не совпал - пробуем blit; не совпал и он - штрих не открывается (слой не портится).
enum CopyMode : int { kCopyUnknown = 0, kCopyShader = 1, kCopyBlit = 2, kCopyBroken = 3 };

// Сколько первых штрихов контекста проверяются (дальше способ известен и проверка не тормозит начало штриха).
constexpr int kCopyChecks = 3;

inline bool needsCheck(int checksDone) { return checksDone < kCopyChecks; }

// Каким способом копировать сейчас.
inline bool useShader(int mode) { return mode == kCopyUnknown || mode == kCopyShader; }

// Итог проверки: [mode] - способ, которым копировали; [matched] - пиксели копии совпали со слоем.
inline int afterCheck(int mode, bool matched) {
    if (matched) return mode == kCopyUnknown ? kCopyShader : mode;
    if (mode == kCopyUnknown || mode == kCopyShader) return kCopyBlit;
    return kCopyBroken;
}

// Точки проверки в цели w x h: центр, четверти и угол (i = 0..kSamplePoints-1).
constexpr int kSamplePoints = 5;
inline void samplePoint(int i, int w, int h, int& x, int& y) {
    switch (i) {
        case 0: x = w / 2; y = h / 2; break;
        case 1: x = w / 4; y = h / 4; break;
        case 2: x = (3 * w) / 4; y = h / 4; break;
        case 3: x = w / 4; y = (3 * h) / 4; break;
        default: x = (3 * w) / 4; y = (3 * h) / 4; break;
    }
    if (x >= w) x = w - 1;
    if (y >= h) y = h - 1;
    if (x < 0) x = 0;
    if (y < 0) y = 0;
}

}  // namespace paintbackup
}  // namespace vt
