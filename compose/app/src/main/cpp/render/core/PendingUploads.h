// Отложенные загрузки слоёв: очередь CPU-сторона без GPU.
//
// Раньше глобальный GL-рендерер держал очередь upload-ов и «съедал» их при
// следующей отрисовке. Теперь очередь принадлежит ядру (потокобезопасно), а
// текстуры D3D11 обновляет хост: запись слоя снимает ожидающую загрузку.
#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace vt::pending {

struct PendingImage {
    std::vector<uint8_t> pixels;
    int width = 0;
    int height = 0;
    int stride = 0;
    uint64_t ticket = 0;
};

// Кладёт RGBA8 (top-down) в очередь. Возвращает тикет поколения загрузки.
uint64_t upload(int layerId, const uint8_t* pixels, int width, int height, int stride);
// Кладёт, только если слой не перезагружали с момента textureUploadTicket().
bool uploadIfCurrent(int layerId, const uint8_t* pixels, int width, int height, int stride, uint64_t expectedTicket);
// Есть ли ожидающая загрузка для слоя.
bool hasPending(int layerId);
// Поколение загрузки слоя (0 — слой ещё не загружали через эту очередь).
uint64_t ticket(int layerId);
// Забирает ожидающую загрузку; false — очереди для слоя нет.
bool take(int layerId, PendingImage& out);
// Суммарный объём пикселей в очереди.
uint64_t totalBytes();
void clear();

}  // namespace vt::pending
