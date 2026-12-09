// 0.5.0: пониженное разрешение во время Play («Разрешение при Play»). Чистые правила без GL - проверяются нативным
// тестом в CI (app/src/test/cpp/PlaybackScalePolicyTest.cpp), в том числе 32-битным.
//
// Тяжёлая сцена (группы с режимами наложения, маски, эффекты, большой экран планшета) упиралась в заполнение пикселей
// GPU: каждый промежуточный буфер группы - полный размер экрана. Во время Play сцена рисуется во внутренний буфер
// уменьшенного размера (например, 50% по каждой стороне - вчетверо меньше пикселей), а в конце растягивается на окно
// одним glBlitFramebuffer с линейной фильтрацией - только GPU, без копий в память и без glReadPixels.
// Полное качество гарантируется правилом active(): масштаб действует ТОЛЬКО во время Play кадра редактора. Пауза,
// рисование, экспорт (exportMode) и снимки (screenFbo != 0: формы символов, миниатюры, GIF/PNG) всегда в 100%.
#pragma once

namespace vt {
namespace playscale {

// Ниже четверти стороны картинка становится неразборчивой - такой масштаб не принимается.
constexpr float kMinScale = 0.25f;
// Почти 100% (>= 97%) - то же, что без масштаба: лишний буфер и blit ничего не дают.
constexpr float kFullThreshold = 0.97f;

// Масштаб из Kotlin: NaN, бесконечность и мусор -> 1; ниже предела -> kMinScale; почти 100% -> ровно 1.
inline float sanitize(float s) {
    if (!(s == s) || s > 1e6f || s < -1e6f) return 1.f;   // NaN / бесконечность
    if (s >= kFullThreshold) return 1.f;
    if (s < kMinScale) return kMinScale;
    return s;
}

// Работает ли уменьшение в этом кадре: только Play кадра редактора (не экспорт, не снимок, не штрих).
constexpr bool active(bool playback, float scale, bool exportMode, unsigned screenFbo, bool paintActive) {
    return playback && scale < kFullThreshold && scale >= kMinScale && !exportMode && screenFbo == 0u && !paintActive;
}

// Сторона уменьшенного буфера: не меньше 1 пикселя, округление к ближайшему.
inline int scaled(int px, float s) {
    if (px <= 0) return 1;
    const int v = static_cast<int>(static_cast<float>(px) * s + 0.5f);
    return v < 1 ? 1 : (v > px ? px : v);
}

// Пиксели окна -> пиксели уменьшенного буфера (сдвиг камеры задан в пикселях окна).
constexpr float scaledOffset(float px, float s) { return px * s; }

// Буферы уменьшенного прохода (пул групп, подложка наложения, кэш групп) пересоздаются при смене размера.
constexpr bool needsRealloc(int haveW, int haveH, int w, int h) { return haveW != w || haveH != h; }

}  // namespace playscale
}  // namespace vt
