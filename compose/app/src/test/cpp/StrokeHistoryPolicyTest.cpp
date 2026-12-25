// Политика снимка области штриха для Undo/Redo.
//
// Проверяем правила, которые заменили полный `readLayer()` на каждом касании пера:
//   1. пустой/нулевой прямоугольник не порождает патч;
//   2. прямоугольник обрезается по границам слоя;
//   3. бюджет истории ограничивает патч, но перебор НЕ откатывает штрих
//      (длинная линия по большой области раньше исчезала целиком);
//   4. отложенный снимок конечен: опросы прекращаются по лимиту;
//   5. размер патча считается как before + after + заголовок.
#include "render/StrokeHistoryPolicy.h"

#include <cassert>
#include <cstdint>
#include <cstdio>

int main() {
    using namespace vt::history;
    using vt::core::Rect;

    // --- 1. Пустой прямоугольник ---
    {
        const SnapshotPlan plan = planStrokeSnapshot(Rect{}, 100, 100, kDefaultPatchBudgetBytes);
        assert(!plan.valid);
        assert(!plan.exceedsBudget);
        assert(plan.bytes == 0);
        // Слой без размера — тоже ничего не планируем.
        assert(!planStrokeSnapshot(Rect{0, 0, 10, 10}, 0, 100, kDefaultPatchBudgetBytes).valid);
        assert(!planStrokeSnapshot(Rect{0, 0, 10, 10}, 100, 0, kDefaultPatchBudgetBytes).valid);
    }

    // --- 2. Обрезка по слою ---
    {
        const SnapshotPlan plan = planStrokeSnapshot(Rect{-20, -20, 50, 50}, 100, 100,
                                                     kDefaultPatchBudgetBytes);
        assert(plan.valid);
        assert(plan.rect.x0 == 0 && plan.rect.y0 == 0);
        assert(plan.rect.x1 == 50 && plan.rect.y1 == 50);

        const SnapshotPlan outside = planStrokeSnapshot(Rect{200, 200, 300, 300}, 100, 100,
                                                        kDefaultPatchBudgetBytes);
        assert(!outside.valid);
        assert(!outside.exceedsBudget);   // за пределами слоя — нечего сохранять
    }

    // --- 3. Бюджет: перебор не стирает штрих ---
    {
        // 64x64 = 16 КБ пикселей: патч 16 + 2 * 16384 = 32800 байт.
        const SnapshotPlan plan = planStrokeSnapshot(Rect{0, 0, 64, 64}, 100, 100,
                                                     kDefaultPatchBudgetBytes);
        assert(plan.valid);
        assert(plan.bytes == 16ull + 64ull * 64ull * 8ull);
        // Тот же прямоугольник с маленьким бюджетом: шага Undo нет, но и признака
        // «стереть штрих» тоже нет — откат из политики убран намеренно.
        const SnapshotPlan tight = planStrokeSnapshot(Rect{0, 0, 64, 64}, 100, 100, 1024);
        assert(!tight.valid);
        assert(tight.exceedsBudget);
        assert(tight.rect.width() == 64 && tight.rect.height() == 64);  // область известна
        // Длинный штрих по всему холсту 4800x7000 — тот самый случай «линия исчезла».
        const SnapshotPlan diagonal = planStrokeSnapshot(Rect{0, 0, 4800, 7000}, 4800, 7000,
                                                         kDefaultPatchBudgetBytes);
        assert(!diagonal.valid);
        assert(diagonal.exceedsBudget);
        assert(diagonal.bytes > kDefaultPatchBudgetBytes);
        // Нулевой бюджет означает «история запрещена», а не «сотри рисунок».
        assert(planStrokeSnapshot(Rect{0, 0, 4, 4}, 100, 100, 0).exceedsBudget);
        // Ровно в бюджет — помещается.
        const uint64_t exact = 16ull + 16ull * 16ull * 8ull;
        assert(planStrokeSnapshot(Rect{0, 0, 16, 16}, 100, 100, exact).valid);
        assert(planStrokeSnapshot(Rect{0, 0, 16, 16}, 100, 100, exact - 1).exceedsBudget);
    }

    // --- 4. Отложенный снимок ---
    {
        // Пока снимок не готов, штрих считается незавершённым, но ожидание конечно.
        assert(!snapshotStillPending(false, 0, kMaxSnapshotPolls));
        assert(snapshotStillPending(true, 0, kMaxSnapshotPolls));
        assert(snapshotStillPending(true, kMaxSnapshotPolls - 1, kMaxSnapshotPolls));
        assert(!snapshotStillPending(true, kMaxSnapshotPolls, kMaxSnapshotPolls));
        assert(!snapshotStillPending(true, kMaxSnapshotPolls + 50, kMaxSnapshotPolls));
        // Отрицательный счётчик опросов не ломает ожидание.
        assert(snapshotStillPending(true, -5, kMaxSnapshotPolls));
        // Нулевой лимит трактуется как значение по умолчанию, а не как «вечно ждать».
        assert(snapshotStillPending(true, 0, 0));
        assert(!snapshotStillPending(true, kMaxSnapshotPolls, 0));
    }

    // --- 5. CPU-копия слоя обновляется только по валидному патчу ---
    {
        assert(mirrorUpdateRequired(true));
        assert(!mirrorUpdateRequired(false));
    }

    std::printf("StrokeHistoryPolicy: снимок по dirty rect, бюджет без отката штриха, ожидание OK\n");
    return 0;
}
