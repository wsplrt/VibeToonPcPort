// 0.5.1: копия слоя «до штриха» - штрих не открывается без копии и не пишет в подменённую текстуру слоя.
#include "render/PaintBackupPolicy.h"

#include <cassert>
#include <climits>
#include <cstdio>

using namespace vt::paintbackup;

int main() {
    // та же текстура и размер - штрих продолжается
    assert(targetValid(7u, 7u, 1920, 1080, 1920, 1080));
    // текстуру слоя заменили посреди штриха (новый id) - в неё не пишем
    assert(!targetValid(7u, 9u, 1920, 1080, 1920, 1080));
    // слой расширили (другой размер при том же id не бывает, но проверка не полагается на это)
    assert(!targetValid(7u, 7u, 1920, 1080, 2048, 1080));
    assert(!targetValid(7u, 7u, 1920, 1080, 1920, 1200));
    // штрих не открыт / пустые размеры
    assert(!targetValid(0u, 0u, 1920, 1080, 1920, 1080));
    assert(!targetValid(7u, 7u, 0, 1080, 0, 1080));
    assert(!targetValid(7u, 7u, 1920, 0, 1920, 0));

    // начало штриха: без копии «до» или с ошибкой GL штрих закрыт
    assert(beginSucceeded(true, true));
    assert(!beginSucceeded(false, true));
    assert(!beginSucceeded(true, false));
    assert(!beginSucceeded(false, false));

    // прямоугольник копии обрезается целью
    int x = -5, y = -3, w = 20, h = 10;
    assert(clampRect(100, 50, x, y, w, h));
    assert(x == 0 && y == 0 && w == 15 && h == 7);
    x = 90; y = 40; w = 30; h = 30;
    assert(clampRect(100, 50, x, y, w, h));
    assert(x == 90 && y == 40 && w == 10 && h == 10);
    x = 0; y = 0; w = 100; h = 50;
    assert(clampRect(100, 50, x, y, w, h));
    assert(w == 100 && h == 50);
    // целиком за целью / пустой
    x = 100; y = 0; w = 10; h = 10;
    assert(!clampRect(100, 50, x, y, w, h));
    x = 0; y = 0; w = 0; h = 10;
    assert(!clampRect(100, 50, x, y, w, h));
    x = -20; y = 0; w = 10; h = 10;
    assert(!clampRect(100, 50, x, y, w, h));
    x = 0; y = 0; w = 5; h = 5;
    assert(!clampRect(0, 50, x, y, w, h));
    // переполнение x + w в int не ломает обрезку (64-битная математика)
    x = INT_MAX - 2; y = 0; w = INT_MAX; h = 5;
    assert(!clampRect(100, 50, x, y, w, h));
    x = 10; y = 10; w = INT_MAX; h = INT_MAX;
    assert(clampRect(100, 50, x, y, w, h));
    assert(x == 10 && y == 10 && w == 90 && h == 40);

    // новые цели штриха очищаются сразу при создании (мусор видеопамяти не попадает в слой)
    assert(clearOnCreate(true));
    assert(!clearOnCreate(false));

    // способ копии: первые штрихи контекста сверяются со слоем
    assert(useShader(kCopyUnknown));
    assert(useShader(kCopyShader));
    assert(!useShader(kCopyBlit));
    assert(!useShader(kCopyBroken));
    assert(afterCheck(kCopyUnknown, true) == kCopyShader);    // шейдер работает - так и копируем
    assert(afterCheck(kCopyShader, true) == kCopyShader);
    assert(afterCheck(kCopyUnknown, false) == kCopyBlit);     // шейдер дал не те пиксели - пробуем blit
    assert(afterCheck(kCopyShader, false) == kCopyBlit);
    assert(afterCheck(kCopyBlit, true) == kCopyBlit);
    assert(afterCheck(kCopyBlit, false) == kCopyBroken);      // оба способа не копируют - штрих не открывается
    assert(afterCheck(kCopyBroken, false) == kCopyBroken);
    // цепочка не зацикливается: не больше двух переходов до конечного состояния
    {
        int mode = kCopyUnknown, steps = 0;
        while (mode != kCopyBroken && steps < 10) { mode = afterCheck(mode, false); ++steps; }
        assert(mode == kCopyBroken && steps == 2);
    }
    assert(needsCheck(0) && needsCheck(kCopyChecks - 1) && !needsCheck(kCopyChecks));
    // точки проверки - внутри цели при любом размере
    const int sizes[][2] = {{1, 1}, {2, 3}, {1920, 1080}, {4096, 4096}, {7, 1}};
    for (const auto& sz : sizes) {
        for (int i = 0; i < kSamplePoints; ++i) {
            int px = -1, py = -1;
            samplePoint(i, sz[0], sz[1], px, py);
            assert(px >= 0 && px < sz[0] && py >= 0 && py < sz[1]);
        }
    }
    {
        int px = 0, py = 0;
        samplePoint(0, 1920, 1080, px, py);
        assert(px == 960 && py == 540);
    }

    std::puts("PaintBackupPolicyTest OK");
    return 0;
}
