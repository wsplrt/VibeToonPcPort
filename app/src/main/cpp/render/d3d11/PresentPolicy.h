// Правила вывода кадра на экран (Present).
//
// Заголовок вынесен отдельно и не тянет D3D11/DXGI: именно эти правила сломались в
// раунде 23 (HRESULT 0x887A0001, «жёлтый» холст), поэтому они обязаны быть покрыты
// обычным тестом, который запускается в CI без видеокарты.
//
// Коротко о причинах (подробности — в комментариях VibeToonRendererD3D11.cpp):
//   1. `DXGI_PRESENT_ALLOW_TEARING` (0x200) допустим только пока у swap chain стоит
//      `DXGI_SWAP_CHAIN_FLAG_ALLOW_TEARING` (0x400). Каждый `ResizeBuffers(..., 0)`
//      очищает флаги цепочки, после чего такой Present — невалидный вызов 0x887A0001.
//      Поэтому флаги Present всегда 0, а «неблокирующий» кадр даёт syncInterval = 0.
//   2. У FLIP_DISCARD содержимое back buffer'а не определено, пока в него не скопирован
//      кадр: Present без копии показывал неинициализированную текстуру — на экране был
//      сплошной «жёлтый» холст.
#pragma once

#include <cstdint>

namespace vt::render::present {

// Значение DXGI_ERROR_INVALID_CALL (0x887A0001) для проверки без включения dxgi.h.
constexpr std::int32_t kInvalidCall = static_cast<std::int32_t>(0x887A0001u);

// Флаги Present. Tearing намеренно не запрашивается (см. п.1 выше).
constexpr unsigned flags() { return 0u; }

// Интервал Present: 0 — не ждать vblank (серия кадров рисования/кольца), 1 — синхронно.
constexpr unsigned syncInterval(bool interactive) { return interactive ? 0u : 1u; }

// Идёт ли серия кадров: предыдущий Present был и он моложе окна интерактивности.
// Отрицательная дельта (часы «назад») считается не-интерактивной серией.
constexpr bool interactivePresent(bool havePreviousPresent, long long sincePreviousNs,
                                  long long windowNs) {
    return havePreviousPresent && sincePreviousNs >= 0 && sincePreviousNs < windowNs;
}

// Можно ли показывать кадр: только если back buffer заполнен копией кадра (см. п.2).
constexpr bool allowsPresent(bool copiedFrame) { return copiedFrame; }

// Невалидный вызов Present, который лечится повтором с ожиданием vblank.
constexpr bool isInvalidCall(std::int32_t hr) { return hr == kInvalidCall; }

}  // namespace vt::render::present
