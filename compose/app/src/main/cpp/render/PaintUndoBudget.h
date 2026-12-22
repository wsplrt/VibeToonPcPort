#pragma once
#include <cstddef>
#include <limits>

namespace vt {
// Result is the size of one RGBA rectangle; record additionally has a 16-byte header
// and two such rectangles. No multiplication is performed until it is known safe.
inline bool paintUndoBudget(int w, int h, size_t maxRecordBytes, size_t& rgbaBytes) {
    rgbaBytes = 0;
    if (w <= 0 || h <= 0 || maxRecordBytes < 16) return false;
    const size_t halfBudget = (maxRecordBytes - 16) / 2;
    const size_t width = static_cast<size_t>(w), height = static_cast<size_t>(h);
    if (width > halfBudget / 4 || height > (halfBudget / 4) / width) return false;
    rgbaBytes = width * height * 4;
    return true;
}
}
