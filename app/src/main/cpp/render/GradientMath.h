#pragma once
#include <algorithm>
#include <cmath>

namespace vt {
// Validation also used before invoking the GPU shader; A is opaque, B is transparent.
inline bool validGradientGesture(float ax, float ay, float bx, float by) {
    if (!std::isfinite(ax) || !std::isfinite(ay) || !std::isfinite(bx) || !std::isfinite(by)) return false;
    const float dx = bx - ax, dy = by - ay, d2 = dx * dx + dy * dy;
    return std::isfinite(d2) && d2 >= 4.f;
}
// 0.4.5: признак радиального градиента (11-е число геометрии); NaN и 0 - линейный.
inline bool gradientRadial(float flag) { return std::isfinite(flag) && flag > 0.5f; }
// 0.4.5: радиальный градиент - 1 в центре A, 0 на окружности радиуса |AB| и дальше.
inline float radialGradientAlpha(float x, float y, float ax, float ay, float bx, float by) {
    const float r = std::sqrt((bx - ax) * (bx - ax) + (by - ay) * (by - ay));
    if (!(r > 0.f)) return 0.f;
    return 1.f - std::clamp(std::sqrt((x - ax) * (x - ax) + (y - ay) * (y - ay)) / r, 0.f, 1.f);
}
inline float gradientAlpha(float x, float y, float ax, float ay, float bx, float by) {
    const float dx = bx - ax, dy = by - ay;
    return 1.f - std::clamp(((x - ax) * dx + (y - ay) * dy) / (dx * dx + dy * dy), 0.f, 1.f);
}
}
