// 0.4.7: качество выборки слоёв-картинок при уменьшении, повороте и наклоне. Чистые правила без GL - проверяются
// нативным тестом в CI (app/src/test/cpp/SamplingPolicyTest.cpp).
//
// Проблема: слой с картинкой (PNG/JPEG), сжатый сильнее по одной оси (рамка «Трансформ» сплющена, повёрнута
// или наклонена), выглядел «мылом»: трилинейная фильтрация выбирает уровень mip по САМОЙ сильной оси сжатия,
// и по второй оси картинка размывается так же сильно (сжатие 8x по высоте - размытие 8x и по ширине).
// Решение:
//   1) анизотропная фильтрация (GL_EXT_texture_filter_anisotropic, есть почти на всех GPU с GLES 3) - уровень
//      выбирается по слабой оси, по сильной берётся до kMaxAnisotropy выборок;
//   2) если расширения нет - то же в шейдере: несколько выборок textureLod вдоль сильной оси (anisoTaps);
//   3) лёгкое смещение mip к более чёткому уровню и в редакторе (-0.25), в экспорте как раньше -0.5.
// Исходная текстура слоя не меняется: трансформация объекта остаётся матрицей до запекания, так что повторные
// трансформации не ухудшают картинку.
#pragma once

#include <cmath>

namespace vt {
namespace sampling {

// Верхний предел анизотропии: 8 даёт чёткость при сжатии до 8:1 по одной оси; 16 почти не заметно лучше, а дороже.
constexpr float kMaxAnisotropy = 8.f;
// Выборок в шейдерном запасном пути (нет расширения): столько же, сколько аппаратный предел.
constexpr int kShaderTaps = 8;

// Аппаратная анизотропия: 1 (выкл), если расширения нет или драйвер даёт <= 1.
constexpr float anisotropyLevel(bool extension, float driverMax) {
    return (!extension || !(driverMax > 1.f)) ? 1.f : (driverMax < kMaxAnisotropy ? driverMax : kMaxAnisotropy);
}

// Шейдерные выборки: при аппаратной анизотропии - 1 (обычный texture()), иначе kShaderTaps.
constexpr int shaderTaps(float hwAnisotropy) { return hwAnisotropy > 1.f ? 1 : kShaderTaps; }

// Смещение mip слоёв: экспорт -0.5 (как раньше), редактор -0.25 (чётче при уменьшении, без заметного мерцания).
constexpr float layerLodBias(bool exportMode) { return exportMode ? -0.5f : -0.25f; }

// Зеркало шейдерного запасного пути (для теста): длины осей следа пикселя в текселях -> число выборок и уровень mip.
inline int tapsFor(float major, float minor, int maxTaps) {
    if (maxTaps <= 1 || !(major > 0.f)) return 1;
    const float m = minor > 1e-6f ? minor : 1e-6f;
    const float n = std::ceil(major / m);
    if (!(n > 1.f)) return 1;
    return n >= static_cast<float>(maxTaps) ? maxTaps : static_cast<int>(n);
}

inline float lodFor(float major, int taps, float bias) {
    if (!(major > 0.f) || taps < 1) return 0.f;
    const float l = std::log2(major / static_cast<float>(taps)) + bias;
    return l > 0.f ? l : 0.f;
}

}  // namespace sampling
}  // namespace vt
