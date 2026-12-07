#include "desktop/PointerPolicy.h"
#include <cassert>
int main() {
    using namespace vt::pointer;
    assert(cancelOnTypeChange(true, 7, 7, 0, 2));
    assert(cancelOnTypeChange(true, 7, 7, 0, -1));
    assert(!cancelOnTypeChange(true, 7, 8, 0, -1));
    assert(!cancelOnTypeChange(false, 7, 7, 0, 2));
    assert(!cancelOnTypeChange(true, 7, 7, 0, 0));
    assert(promotedMouse(0xFF515700u)); assert(promotedMouse(0xFF515780u));
    assert(!promotedMouse(0)); assert(!promotedMouse(0xFF515600u));
    assert(pressure(true, 0) == 0.f); assert(pressure(true, UINT32_MAX) == 1.f);
    assert(pressure(true, 512) == .5f); assert(pressure(true, 2048) == 1.f); assert(pressure(false, 0) == 1.f);
    assert(effectivePressure(0, 0.f) == 0.f); assert(effectivePressure(0, .5f) == .5f); assert(effectivePressure(0, 2.f) == 1.f);
    assert(effectivePressure(1, 0.f) == 1.f); assert(effectivePressure(1, .5f) == .5f); assert(effectivePressure(2, 0.f) == 1.f);
    assert(tilt(true, -100) == -90.f); assert(tilt(true, 35) == 35.f); assert(tilt(false, 35) == 0.f);
    assert(eraser(2)); assert(eraser(4)); assert(!eraser(1));
}
