// 0.3.0: расширенные параметры кисти (свои кисти): разбор упакованного массива из Kotlin (BrushGpu.pack), режимы
// смешивания штриха со слоем, проверка текстур кончика/узора и выбор вытесняемой текстуры кэша. Чистые правила без GL -
// проверяются нативным тестом в CI (BrushExtPolicyTest), Paint.cpp только переводит их в вызовы GL.
#pragma once

#include <cmath>
#include <cstdint>
#include <vector>

namespace vt {
namespace brushext {

// Порядок полей - как в BrushGpu.kt (менять только вместе).
enum Field : int {
    kTipStrength = 0,    // 0 - кончика нет (круг/квадрат как раньше)
    kShapeSmoothing,     // 0 - жёсткий порог маски кончика, 1 - плавная маска
    kType,               // 0 - моно, 1 - акварель, 2 - двойная
    kBlend,              // 0 - обычный, 1 - сложение, 2 - экран, 3 - позади
    kPatMode,            // 0 - узора нет, 1 - на холсте, 2 - в штампе
    kPatStrength,
    kPatLower,
    kPatScale,
    kPatAngle,           // радианы
    kPatOffX,
    kPatOffY,
    kPatSmoothing,
    kHsv,                // 1 - у штампов есть разброс цвета (HSV в шейдере)
    kCount = 16
};

constexpr int kMaxSide = 256;   // как BrushTextures.MAX_SIDE
constexpr int kMinSide = 4;
constexpr int kCacheMax = 24;   // текстур кончиков/узоров в GPU (по 64 КБ максимум)

struct Ext {
    float tipStrength = 0.f;
    float shapeSmoothing = 1.f;
    int type = 0;
    int blend = 0;
    int patMode = 0;
    float patStrength = 1.f, patLower = 0.f, patScale = 1.f, patAngle = 0.f, patOffX = 0.f, patOffY = 0.f, patSmoothing = 1.f;
    int hsv = 0;
};

inline float clampf(float v, float lo, float hi, float def) {
    if (!std::isfinite(v)) return def;
    return v < lo ? lo : (v > hi ? hi : v);
}
inline int clampi(float v, int lo, int hi) {
    if (!std::isfinite(v)) return lo;
    const int i = static_cast<int>(std::lround(v));
    return i < lo ? lo : (i > hi ? hi : i);
}

// Массив короче kCount или null - значения по умолчанию (кисть как в 0.2). NaN/выход за пределы - в допустимое.
inline Ext unpack(const float* v, int n) {
    Ext e;
    if (!v || n < kCount) return e;
    e.tipStrength = clampf(v[kTipStrength], 0.f, 1.f, 0.f);
    e.shapeSmoothing = clampf(v[kShapeSmoothing], 0.f, 1.f, 1.f);
    e.type = clampi(v[kType], 0, 2);
    e.blend = clampi(v[kBlend], 0, 3);
    e.patMode = clampi(v[kPatMode], 0, 2);
    e.patStrength = clampf(v[kPatStrength], 0.f, 1.f, 1.f);
    e.patLower = clampf(v[kPatLower], 0.f, 1.f, 0.f);
    e.patScale = clampf(v[kPatScale], 0.1f, 10.f, 1.f);
    e.patAngle = clampf(v[kPatAngle], -6.2832f, 6.2832f, 0.f);
    e.patOffX = clampf(v[kPatOffX], -4096.f, 4096.f, 0.f);
    e.patOffY = clampf(v[kPatOffY], -4096.f, 4096.f, 0.f);
    e.patSmoothing = clampf(v[kPatSmoothing], 0.f, 1.f, 1.f);
    e.hsv = clampi(v[kHsv], 0, 1);
    return e;
}

// Текстура маски из Kotlin: стороны в пределах и байт хватает (w * h, по байту на пиксель).
inline bool validTexture(int w, int h, long long len) {
    return w >= kMinSide && h >= kMinSide && w <= kMaxSide && h <= kMaxSide && len >= static_cast<long long>(w) * h;
}

// Множители смешивания запекания штриха (premultiplied): out = src * S + dst * D, отдельно для цвета и альфы.
enum Factor : int { kZero, kOne, kSrcAlpha, kOneMinusSrcAlpha, kDstAlpha, kOneMinusDstAlpha, kOneMinusSrcColor };
struct BlendFn { Factor srcRgb, dstRgb, srcA, dstA; };

// erase - ластик, alphaLock - замок прозрачности: у них свои правила, режим кисти не применяется.
inline BlendFn bakeBlend(int blend, bool erase, bool alphaLock) {
    if (alphaLock) return erase ? BlendFn{kZero, kOne, kZero, kOne} : BlendFn{kDstAlpha, kOneMinusSrcAlpha, kZero, kOne};
    if (erase) return BlendFn{kZero, kOneMinusSrcAlpha, kZero, kOneMinusSrcAlpha};
    switch (blend) {
        case 1: return BlendFn{kOne, kOne, kOne, kOneMinusSrcAlpha};                      // сложение: цвет светлеет, альфа как «поверх»
        case 2: return BlendFn{kOne, kOneMinusSrcColor, kOne, kOneMinusSrcAlpha};         // экран: s + d - s*d
        case 3: return BlendFn{kOneMinusDstAlpha, kOne, kOneMinusDstAlpha, kOne};         // позади: краска только под прозрачным
        default: return BlendFn{kOne, kOneMinusSrcAlpha, kOne, kOneMinusSrcAlpha};        // обычный «поверх»
    }
}

// Модель смешивания на CPU (тест): src/dst - premultiplied RGBA 0..1, результат обрезается до 1, как в RGBA8.
inline float factorValue(Factor f, const float* s, const float* d, int ch) {
    switch (f) {
        case kZero: return 0.f;
        case kOne: return 1.f;
        case kSrcAlpha: return s[3];
        case kOneMinusSrcAlpha: return 1.f - s[3];
        case kDstAlpha: return d[3];
        case kOneMinusDstAlpha: return 1.f - d[3];
        case kOneMinusSrcColor: return 1.f - s[ch];
    }
    return 0.f;
}
inline void blendModel(const BlendFn& fn, const float* s, const float* d, float* out) {
    for (int c = 0; c < 4; ++c) {
        const Factor sf = c < 3 ? fn.srcRgb : fn.srcA;
        const Factor df = c < 3 ? fn.dstRgb : fn.dstA;
        const float v = s[c] * factorValue(sf, s, d, c) + d[c] * factorValue(df, s, d, c);
        out[c] = v > 1.f ? 1.f : (v < 0.f ? 0.f : v);
    }
}

// Кэш текстур: какую запись вытеснить при переполнении - давно не использованную и не занятую текущим штрихом.
// -1 - вытеснять нечего (кэш не полон или всё занято).
struct CacheEntry { uint64_t key; uint64_t lastUse; };
inline int pickEvict(const std::vector<CacheEntry>& entries, uint64_t busyA, uint64_t busyB, int maxEntries = kCacheMax) {
    if (static_cast<int>(entries.size()) < maxEntries) return -1;
    int best = -1;
    for (int i = 0; i < static_cast<int>(entries.size()); ++i) {
        const auto& e = entries[i];
        if ((busyA && e.key == busyA) || (busyB && e.key == busyB)) continue;
        if (best < 0 || e.lastUse < entries[best].lastUse) best = i;
    }
    return best;
}

}  // namespace brushext
}  // namespace vt
