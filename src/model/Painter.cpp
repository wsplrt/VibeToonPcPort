#include "model/Painter.hpp"

#include <algorithm>
#include <array>
#include <cmath>
#include <deque>

namespace vibetoon {
namespace {

float smoothstep01(float edge0, float edge1, float x) {
    if (edge1 <= edge0) return x < edge0 ? 0.0f : 1.0f;
    const float t = std::clamp((x - edge0) / (edge1 - edge0), 0.0f, 1.0f);
    return t * t * (3.0f - 2.0f * t);
}

// Покрытие оттиска в точке (dx, dy) от центра.
float dabCoverage(float distance, float radius, float hardness) {
    if (radius <= 0.0f) return 0.0f;
    const float inner = radius * std::clamp(hardness, 0.0f, 0.98f);
    if (distance <= inner) return 1.0f;
    if (distance >= radius) return 0.0f;
    return 1.0f - smoothstep01(inner, radius, distance);
}

void blendOverStraight(uint8_t* dst, Color src, float alpha) {
    const float sa = std::clamp(alpha, 0.0f, 1.0f);
    if (sa <= 0.0f) return;
    const float da = toFloat01(dst[3]);
    const float outA = sa + da * (1.0f - sa);
    if (outA <= 0.0f) return;
    const float sr = toFloat01(src.r), sg = toFloat01(src.g), sb = toFloat01(src.b);
    const float dr = toFloat01(dst[0]), dg = toFloat01(dst[1]), db = toFloat01(dst[2]);
    dst[0] = toByte((sr * sa + dr * da * (1.0f - sa)) / outA);
    dst[1] = toByte((sg * sa + dg * da * (1.0f - sa)) / outA);
    dst[2] = toByte((sb * sa + db * da * (1.0f - sa)) / outA);
    dst[3] = toByte(outA);
}

}  // namespace

bool paintDab(Layer& layer, float cx, float cy, const BrushSettings& settings) {
    const float radius = std::max(0.5f, settings.radius);
    const int x0 = static_cast<int>(std::floor(cx - radius));
    const int x1 = static_cast<int>(std::ceil(cx + radius));
    const int y0 = static_cast<int>(std::floor(cy - radius));
    const int y1 = static_cast<int>(std::ceil(cy + radius));

    const bool toMask = settings.paintMask && layer.hasMask;
    if (toMask && layer.mask.empty()) return false;

    for (int y = y0; y <= y1; ++y) {
        for (int x = x0; x <= x1; ++x) {
            if (!layer.InBounds(x, y)) continue;
            const float dx = static_cast<float>(x) + 0.5f - cx;
            const float dy = static_cast<float>(y) + 0.5f - cy;
            const float coverage = dabCoverage(std::sqrt(dx * dx + dy * dy), radius, settings.hardness);
            if (coverage <= 0.0f) continue;
            const float alpha = coverage * std::clamp(settings.opacity, 0.0f, 1.0f);

            if (toMask) {
                const size_t mi = static_cast<size_t>(y) * layer.width + x;
                if (settings.erase) {
                    const float value = toFloat01(layer.mask[mi]) * (1.0f - alpha);
                    layer.mask[mi] = toByte(value);
                } else {
                    layer.mask[mi] = toByte(1.0f);
                }
                continue;
            }

            const int i = layer.Index(x, y);
            if (settings.erase) {
                const float value = toFloat01(layer.pixels[i + 3]) * (1.0f - alpha);
                layer.pixels[i + 3] = toByte(value);
            } else {
                blendOverStraight(&layer.pixels[i], settings.color, alpha);
            }
        }
    }
    return true;
}

void paintStroke(Layer& layer, float x0, float y0, float x1, float y1, const BrushSettings& settings) {
    const float dx = x1 - x0;
    const float dy = y1 - y0;
    const float distance = std::sqrt(dx * dx + dy * dy);
    const float spacing = std::max(0.75f, settings.radius * 0.22f);
    const int steps = std::max(1, static_cast<int>(distance / spacing));
    for (int i = 0; i <= steps; ++i) {
        const float t = steps == 0 ? 1.0f : static_cast<float>(i) / static_cast<float>(steps);
        paintDab(layer, x0 + dx * t, y0 + dy * t, settings);
    }
}

void floodFill(Layer& layer, int x, int y, Color color, float tolerance, bool paintMask) {
    if (!layer.InBounds(x, y)) return;
    const bool toMask = paintMask && layer.hasMask;
    const std::vector<uint8_t>& source = toMask ? layer.mask : layer.pixels;
    if (source.empty()) return;

    const int width = layer.width;
    const int height = layer.height;
    const int stride = toMask ? 1 : 4;

    auto sample = [&](int px, int py) -> std::array<float, 4> {
        const size_t base = static_cast<size_t>(py) * width * stride + static_cast<size_t>(px) * stride;
        if (toMask) {
            const float v = toFloat01(source[base]);
            return {v, v, v, 1.0f};
        }
        return {toFloat01(source[base + 0]), toFloat01(source[base + 1]), toFloat01(source[base + 2]),
                toFloat01(source[base + 3])};
    };

    const auto target = sample(x, y);
    const float limit = std::clamp(tolerance, 0.0f, 1.0f);

    auto matches = [&](int px, int py) {
        const auto value = sample(px, py);
        const float dr = value[0] - target[0];
        const float dg = value[1] - target[1];
        const float db = value[2] - target[2];
        const float da = value[3] - target[3];
        return std::sqrt(dr * dr + dg * dg + db * db + da * da) <= limit * 1.8f;
    };

    std::vector<uint8_t> visited(static_cast<size_t>(width) * height, 0);
    std::deque<std::pair<int, int>> queue;
    queue.emplace_back(x, y);
    visited[static_cast<size_t>(y) * width + x] = 1;

    while (!queue.empty()) {
        const auto [px, py] = queue.front();
        queue.pop_front();

        if (toMask) {
            layer.mask[static_cast<size_t>(py) * width + px] = 255;
        } else {
            layer.SetPixel(px, py, color);
        }

        const int nx[4] = {px - 1, px + 1, px, px};
        const int ny[4] = {py, py, py - 1, py + 1};
        for (int i = 0; i < 4; ++i) {
            if (nx[i] < 0 || ny[i] < 0 || nx[i] >= width || ny[i] >= height) continue;
            const size_t vi = static_cast<size_t>(ny[i]) * width + nx[i];
            if (visited[vi]) continue;
            if (!matches(nx[i], ny[i])) continue;
            visited[vi] = 1;
            queue.emplace_back(nx[i], ny[i]);
        }
    }
}

Color pickColor(const Document& document, int x, int y) {
    if (x < 0 || y < 0 || x >= document.width() || y >= document.height()) return Color{0, 0, 0, 0};
    CompositeOptions options;
    std::vector<uint8_t> buffer;
    document.composite(buffer, options);
    const size_t index = (static_cast<size_t>(y) * document.width() + x) * 4;
    if (index + 3 >= buffer.size()) return Color{0, 0, 0, 0};
    return Color{buffer[index], buffer[index + 1], buffer[index + 2], buffer[index + 3]};
}

}  // namespace vibetoon
