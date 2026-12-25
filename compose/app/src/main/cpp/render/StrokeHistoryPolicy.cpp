// VibeToon — реализация политики снимка области штриха (см. StrokeHistoryPolicy.h).
#include "render/StrokeHistoryPolicy.h"

#include <algorithm>

namespace vt::history {

SnapshotPlan planStrokeSnapshot(const vt::core::Rect& dirty, int layerWidth, int layerHeight,
                                uint64_t budgetBytes) {
    SnapshotPlan plan;
    if (layerWidth <= 0 || layerHeight <= 0) return plan;
    const vt::core::Rect rect = vt::core::clipToCanvas(dirty, layerWidth, layerHeight);
    if (rect.empty()) return plan;
    const uint64_t pixels = static_cast<uint64_t>(rect.width()) * static_cast<uint64_t>(rect.height());
    // Патч хранит before и after целиком: RGBA8 x 2 + заголовок.
    const uint64_t bytes = kPatchHeaderBytes + pixels * 8ull;
    plan.rect = rect;
    plan.bytes = bytes;
    if (budgetBytes == 0 || bytes > budgetBytes) {
        // Не влезает в бюджет: пиксели штриха НЕ откатываются (раньше откат стирал длинную
        // линию по большой области целиком) — просто не пишем шаг Undo.
        plan.exceedsBudget = true;
        plan.valid = false;
        return plan;
    }
    plan.valid = true;
    return plan;
}

bool snapshotStillPending(bool pending, int polls, int maxPolls) {
    if (!pending) return false;
    if (polls < 0) polls = 0;
    const int limit = maxPolls > 0 ? maxPolls : kMaxSnapshotPolls;
    return polls < limit;
}

}  // namespace vt::history
