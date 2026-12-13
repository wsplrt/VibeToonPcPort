// Политика Present: регрессии раунда 23 (0x887A0001 и «жёлтый» холст).
//
// Проверяем именно те правила, которые используются в VibeToonRendererD3D11.cpp:
//   1. флаги Present всегда 0 (никакого DXGI_PRESENT_ALLOW_TEARING — 0x200);
//   2. неблокирующий кадр = syncInterval 0, ожидание vblank = 1;
//   3. кадр не показывается, пока back buffer не заполнен копией кадра;
//   4. невалидный вызов лечится повтором с vblank; окно интерактивности — 40 мс.
#include "render/d3d11/PresentPolicy.h"

#include <cassert>
#include <cstdint>
#include <cstdio>

int main() {
    using namespace vt::render::present;

    // --- флаги Present ---
    assert(flags() == 0u);
    assert((flags() & 0x200u) == 0u);   // DXGI_PRESENT_ALLOW_TEARING

    // --- syncInterval ---
    assert(syncInterval(true) == 0u);
    assert(syncInterval(false) == 1u);

    // --- серия кадров: окно 40 мс ---
    constexpr long long kWindow = 40000000LL;
    assert(interactivePresent(true, 1, kWindow));
    assert(interactivePresent(true, 0, kWindow));
    assert(interactivePresent(true, kWindow - 1, kWindow));
    assert(!interactivePresent(true, kWindow, kWindow));
    assert(!interactivePresent(true, kWindow * 10, kWindow));
    assert(!interactivePresent(false, 1000, kWindow));   // первого Present ещё не было
    assert(!interactivePresent(true, -1, kWindow));       // часы «назад» — не серия
    // Первый кадр всегда синхронный: Present(1) без предыстории.
    assert(syncInterval(interactivePresent(false, 0, kWindow)) == 1u);

    // --- «жёлтый» холст: без копии кадра Present запрещён ---
    assert(allowsPresent(true));
    assert(!allowsPresent(false));

    // --- 0x887A0001 ---
    assert(isInvalidCall(static_cast<std::int32_t>(0x887A0001u)));
    assert(isInvalidCall(static_cast<std::int32_t>(0x887A0001)));
    assert(!isInvalidCall(static_cast<std::int32_t>(0x887A0004u)));   // UNSUPPORTED
    assert(!isInvalidCall(static_cast<std::int32_t>(0x887A0005u)));   // DEVICE_REMOVED
    assert(!isInvalidCall(0));

    // Полный сценарий из лога: серия кадров → Present(0) отвергнут → повтор с vblank.
    const bool interactiveBurst = interactivePresent(true, 16000000LL, kWindow);
    const unsigned first = syncInterval(interactiveBurst);
    assert(first == 0u);
    // после повтора кадр снова считается «интерактивным» для следующего вызова
    assert(syncInterval(interactivePresent(true, 5000000LL, kWindow)) == 0u);
    // а после паузы > 40 мс — обычный синхронный Present
    assert(syncInterval(interactivePresent(true, 90000000LL, kWindow)) == 1u);

    std::puts("present policy ok");
    return 0;
}
