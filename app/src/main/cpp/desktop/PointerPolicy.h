#pragma once
#include <algorithm>
#include <cstdint>

namespace vt::pointer {
// A pointer may not change from pen to touch (or another type) mid-transaction.
// Only the matching active ID may cancel that transaction.
inline bool cancelOnTypeChange(bool active, uint32_t activeId, uint32_t sampleId, int activeKind, int sampleKind) {
    return active && activeId == sampleId && activeKind != sampleKind;
}
// Windows promotion signature shared by pen and touch generated mouse messages.
inline bool promotedMouse(uintptr_t extra) { return (extra & 0xFFFFFF00u) == 0xFF515700u; }
// Non-pen pointers (mouse/touch) never have calibrated tip pressure and may report 0 on Win32.
inline float pressure(bool present, uint32_t value) { return present ? std::min(value, 1024u) / 1024.f : 1.f; }
inline float effectivePressure(int pointerKind, float rawPressure) {
    if (pointerKind != 0) return rawPressure > 0.f && rawPressure <= 1.f ? rawPressure : 1.f;
    return rawPressure >= 0.f ? std::min(rawPressure, 1.f) : 0.f;
}
inline float tilt(bool present, int value) { return present ? static_cast<float>(std::max(-90, std::min(90, value))) : 0.f; }
inline bool eraser(uint32_t flags) { return (flags & 0x00000006u) != 0; } // PEN_FLAG_INVERTED | PEN_FLAG_ERASER
}
