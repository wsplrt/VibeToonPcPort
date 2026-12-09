#pragma once
// Спринт 65: проверка пакетов Kotlin -> C++ (JNI) и прямоугольников пикселей. Чистые правила - нативный тест в CI.
//
// Раньше при несогласованной длине массива JNI-функции сцены (setWarps/setPerspectives/setTurbulence/setScene)
// просто выходили, и рендерер оставлял ПРЕЖНИЕ деформации - «залипшая» перспектива/Warp от прошлого кадра. Теперь
// применяется самый длинный целиком помещающийся префикс (остальное сбрасывается), как у сеток (MeshPackPolicy).
// В setEffects отрицательный счётчик уменьшал требуемую длину данных и позволял читать за концом массива.
#include <cmath>
#include <cstdint>

namespace vt::pack {

// Сколько первых записей по [stride] значений целиком помещается в массив длины [len] (n - заявлено записей).
constexpr int fixedPrefix(long long n, long long len, int stride) {
    if (n <= 0 || len <= 0 || stride <= 0) return 0;
    const long long fit = len / stride;
    return static_cast<int>(n < fit ? n : fit);
}

// Эффекты: counts[i] эффектов по 10 float на слой. Отрицательный счётчик - ноль эффектов (данные не потребляет).
// Возвращает число первых слоёв, чьи эффекты целиком помещаются в [len].
inline int effectPrefix(const int* counts, int n, long long len, int stride = 10) {
    if (!counts || n <= 0) return 0;
    long long used = 0;
    for (int i = 0; i < n; ++i) {
        const long long c = counts[i] > 0 ? counts[i] : 0;
        if (used + c * stride > len) return i;
        used += c * stride;
    }
    return n;
}

// Запись пакета годится только из конечных чисел: NaN в матрице перспективы или в смещениях Warp рисует мусор.
inline bool allFinite(const float* v, int n) {
    if (!v || n < 0) return false;
    for (int i = 0; i < n; ++i) if (!std::isfinite(v[i])) return false;
    return true;
}

// Прямоугольник пикселей (Undo/Redo, конец штриха) целиком внутри текстуры. Сложение - в 64 битах: x + w не
// переполняется и не проходит проверку отрицательным числом.
constexpr bool rectInside(long long x, long long y, long long w, long long h, long long texW, long long texH) {
    return x >= 0 && y >= 0 && w > 0 && h > 0 && texW > 0 && texH > 0 && x + w <= texW && y + h <= texH;
}

// Сколько байт RGBA нужно для w x h (-1 - неверный размер или больше 4096 x 4096 x 4).
constexpr long long rgbaBytes(long long w, long long h) {
    return (w <= 0 || h <= 0 || w > 16384 || h > 16384 || w * h > 4096LL * 4096LL) ? -1 : w * h * 4;
}

}  // namespace vt::pack
