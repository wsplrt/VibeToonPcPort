// 0.4.0: сколько загрузок текстур GL-поток применяет за один кадр.
// Без GL и глобального состояния - нативный тест в CI (UploadBudgetPolicyTest.cpp), в том числе 32-битный.
//
// Было: не больше 16 МБ за кадр. Рисунок 2048x2048 - ровно 16 МБ, поэтому при двух и более покадровых слоях
// рисунки одного кадра анимации ложились в текстуры на разных кадрах GL: на экране мелькала смесь нового и
// старого рисунка (заметно на коротких кадрах 1-3 при 24 FPS). Во время Play бюджет больше: все рисунки кадра
// загружаются за один vsync; вне Play (массовое восстановление текстур, импорт) - прежний предел против фризов.
#pragma once
#include <cstddef>

namespace vt {
namespace uploadbudget {

constexpr size_t kMiB = 1024u * 1024u;
// Обычный предел за кадр GL.
constexpr size_t kIdleBytesPerFrame = 16u * kMiB;
// Во время Play: до четырёх рисунков 2048x2048 (или двух 4096x2048) за один кадр.
constexpr size_t kPlaybackBytesPerFrame = 64u * kMiB;

inline size_t bytesPerFrame(bool playback) { return playback ? kPlaybackBytesPerFrame : kIdleBytesPerFrame; }

// Брать ли следующую загрузку в этом кадре: уже загружено [uploadedBytes]. Первая загрузка кадра берётся всегда
// (даже больше предела - иначе крупная текстура не загрузилась бы никогда).
inline bool mayTakeMore(size_t uploadedBytes, bool playback) { return uploadedBytes < bytesPerFrame(playback); }

// Альфа-канал для hit-test посчитан заранее (на потоке загрузчика) и подходит по размеру - GL-поток его просто
// забирает, без прохода по всем пикселям на потоке отрисовки.
inline bool alphaReady(size_t alphaBytes, int width, int height) {
    return width > 0 && height > 0 && alphaBytes == static_cast<size_t>(width) * static_cast<size_t>(height);
}

}  // namespace uploadbudget
}  // namespace vt
