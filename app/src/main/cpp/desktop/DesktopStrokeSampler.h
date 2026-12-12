#pragma once

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <vector>

// Desktop-only bounded segment sampling, with coordinates in layer pixels.
// This helper owns no GL state; rejected input leaves the caller's output empty.
namespace vt::desktopstroke {
// radius — абсолютный радиус оттиска в пикселях слоя. Его присылает движок штриха:
// на входе и выходе мазка Taper уже сузил радиус. Ноль означает «взять радиус отрезка».
struct Sample { float x, y, pressure; float radius = 0.0f; };
constexpr int kStride = 9;
constexpr std::size_t kMaxDabs = 32768;

/**
 * Доля диаметра оттиска между центрами соседних оттисков — аналог `spacing` пресета кисти
 * в Krita (`KisPaintopUtils::effectiveSpacing` берёт `max(dabWidth, dabHeight) * spacing`).
 *
 * Раньше здесь было жёстко 12% **радиуса** (≈6% диаметра) — при этом шейдер делил альфу
 * оттиска на «ожидаемое» число перекрытий. Числа расходились с реальной плотностью, и
 * полупрозрачный мазок выглядел цепочкой бледных «точечек». Теперь шаг считается одной
 * функцией [dabSpacing], а движок оттисков компенсирует перекрытие по той же формуле.
 */
constexpr float kDefaultSpacingFactor = 0.10f;

/**
 * Шаг между оттисками в пикселях слоя.
 *
 * @param radius радиус оттиска (половина диаметра), как его присылает движок штриха.
 * @param factor доля диаметра; ограничивается разумными пределами (2%..50%).
 *
 * Гарантия непрерывности: шаг никогда не больше радиуса оттиска — зазора между соседними
 * оттисками нет. Для очень тонких кистей (радиус меньше 0.5 px) действует нижняя граница
 * 0.5 px: иначе на одном пикселе приходилось бы до сотни оттисков, а разница на экране
 * всё равно не видна.
 */
inline float dabSpacing(float radius, float factor = kDefaultSpacingFactor) {
    constexpr float kMinStep = 0.5f;
    if (!std::isfinite(radius) || radius <= 0.0f) return kMinStep;
    const float clamped = std::isfinite(factor) ? std::clamp(factor, 0.02f, 0.5f) : kDefaultSpacingFactor;
    const float byDiameter = 2.0f * radius * clamped;
    return std::clamp(byDiameter, kMinStep, std::max(kMinStep, radius));
}

// Experimental marker only: tilt increases the deposited opacity modestly.
// Inputs are degrees in [-90,90], validated by the caller. An upright pen
// and all mouse/touch events retain the original pressure response.
// Mouse (pointerType == 1) and touch (pointerType == 2) fall back from 0 pressure to 1.0f.
inline float effectiveStrokePressure(int pointerType, float rawPressure) {
    if (!std::isfinite(rawPressure)) return 0.f;
    if (pointerType != 0) return rawPressure > 0.f ? std::min(1.f, rawPressure) : 1.f;
    return std::max(0.f, std::min(1.f, rawPressure));
}

inline float markerOpacity(float pressure, float tiltX, float tiltY) {
    const float tilt = std::min(1.f, std::hypot(tiltX, tiltY) / 90.f);
    return std::min(1.f, pressure * (1.f + 0.25f * tilt));
}

// Clip first, so a pointer moving far outside the layer cannot cause an
// unbounded allocation. Up to radius+2 outside is relevant for the dab edge.
inline bool segment(const Sample& from, const Sample& to, float radius, int width, int height,
                    std::vector<float>& out) {
    out.clear();
    if (width <= 0 || height <= 0 || !std::isfinite(radius) || radius <= 0 || radius > 2048 ||
        !std::isfinite(from.x) || !std::isfinite(from.y) || !std::isfinite(to.x) || !std::isfinite(to.y) ||
        !std::isfinite(from.pressure) || !std::isfinite(to.pressure) || from.pressure < 0 || from.pressure > 1 ||
        !std::isfinite(from.radius) || !std::isfinite(to.radius) || from.radius < 0 || to.radius < 0 ||
        from.radius > 2048 || to.radius > 2048 ||
        to.pressure < 0 || to.pressure > 1 || std::abs(from.x) > 1000000 || std::abs(from.y) > 1000000 ||
        std::abs(to.x) > 1000000 || std::abs(to.y) > 1000000) return false;
    // Радиус берётся из сэмпла (Taper), иначе — общий радиус отрезка.
    const float fromRadius = from.radius > 0.f ? from.radius : radius;
    const float toRadius = to.radius > 0.f ? to.radius : radius;
    const float widest = std::max(fromRadius, toRadius);
    const double dx = double(to.x) - from.x, dy = double(to.y) - from.y;
    const double margin = double(widest) + 2;
    double enter = 0, exit = 1;
    auto clip = [&](double p, double q) {
        if (p == 0) return q >= 0;
        const double r = q / p;
        if (p < 0) { if (r > exit) return false; enter = std::max(enter, r); }
        else { if (r < enter) return false; exit = std::min(exit, r); }
        return true;
    };
    if (!clip(-dx, double(from.x) + margin) || !clip(dx, double(width) + margin - from.x) ||
        !clip(-dy, double(from.y) + margin) || !clip(dy, double(height) + margin - from.y)) return true;
    const double length = std::hypot(dx, dy);
    // A stationary pressure update may add opacity, while an identical UP
    // must not add a duplicate dab. The initial DOWN is sent separately.
    if (length == 0 && from.pressure == to.pressure) return true;
    // Шаг оттисков — из общего правила [dabSpacing] (доля диаметра, не больше радиуса).
    // Раньше это были «12% радиуса» отдельной константой: шаг не совпадал с тем, что
    // считал движок оттисков при компенсации перекрытия, и мазок получался бледным.
    const double spacing = double(dabSpacing(widest));
    const double count = std::ceil(length * (exit - enter) / spacing);
    // Includes a clipped entry dab, and avoids narrowing before validation.
    if (!std::isfinite(count) || count > double(kMaxDabs - 1)) return false;
    const std::size_t steps = std::max<std::size_t>(1, static_cast<std::size_t>(count));
    const bool includeEnter = enter > 0;
    const std::size_t start = includeEnter ? 0 : 1;
    const std::size_t n = steps + 1 - start;
    out.reserve(n * kStride);
    for (std::size_t i = start; i <= steps; ++i) {
        const double t = enter + (exit - enter) * (double(i) / steps);
        // Taper: радиус оттиска линейно переходит между сэмплами и никогда не уходит в ноль,
        // иначе на входе/выходе мазка появлялся бы разрыв.
        out.insert(out.end(), {float(from.x + dx * t), float(from.y + dy * t),
            std::max(0.35f, float(fromRadius + (toRadius - fromRadius) * t)),
            float(from.pressure + (to.pressure - from.pressure) * t), 0, 0, 0, 0, 0});
    }
    return true;
}
} // namespace vt::desktopstroke
