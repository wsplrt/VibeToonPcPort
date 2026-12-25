// Смоук (Smudge): перенос пигмента без единого чтения слоя с GPU.
//
// Проверяем ровно те свойства инструмента, которые заявлены в отчёте:
//   1. параметры санитизируются (NaN/inf/огромные значения не ломают штрих);
//   2. забор пигмента идёт из CPU-копии слоя и совпадает с цветом под кистью;
//   3. осевший оттиск окрашен пигментом холста, а не цветом кисти (это перенос);
//   4. пигмент «тащится» вдоль траектории: в чистых областях остаётся цвет старта;
//   5. длина переноса ограничена lengthPx, сила и давление масштабируют альфу;
//   6. dirty rect оттиска корректен и не выходит за холст при обрезке.
#include "render/SmudgePolicy.h"

#include <cassert>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <vector>

namespace {

bool near(float a, float b, float eps = 1e-3f) { return std::fabs(a - b) <= eps; }

// Слой 128x64: слева красная полоса, справа прозрачно (alpha = 0) — «чистый» холст.
std::vector<uint8_t> makeLayer(int width, int height) {
    std::vector<uint8_t> rgba(static_cast<size_t>(width) * height * 4, 0);
    for (int y = 0; y < height; ++y) {
        for (int x = 0; x < width; ++x) {
            uint8_t* texel = rgba.data() + (static_cast<size_t>(y) * width + x) * 4;
            if (x < 32) {
                texel[0] = 255;   // premultiplied red
                texel[1] = 0;
                texel[2] = 0;
                texel[3] = 255;
            }
        }
    }
    return rgba;
}

}  // namespace

int main() {
    using namespace vt::smudge;

    // --- 1. Санитизация параметров ---
    {
        Params bad;
        bad.strength = std::nanf("");
        bad.lengthPx = -100.0f;
        bad.spacingPx = 1e9f;
        bad.pressureInfluence = 5.0f;
        bad.pickupWeight = -1.0f;
        bad.depletionPerPx = 42.0f;
        const Params clean = bad.sanitized();
        assert(clean.strength >= 0.0f && clean.strength <= 1.0f);
        assert(clean.lengthPx >= 1.0f && clean.lengthPx <= 4096.0f);
        assert(clean.spacingPx >= 0.0f && clean.spacingPx <= 128.0f);
        assert(clean.pressureInfluence >= 0.0f && clean.pressureInfluence <= 1.0f);
        assert(clean.pickupWeight >= 0.0f && clean.pickupWeight <= 1.0f);
        assert(clean.depletionPerPx >= 0.0f && clean.depletionPerPx <= 0.5f);
        // Параметры по умолчанию проходят санитизацию без изменений.
        const Params defaults{};
        const Params same = defaults.sanitized();
        assert(near(defaults.strength, same.strength));
        assert(near(defaults.lengthPx, same.lengthPx));
    }

    constexpr int kWidth = 128;
    constexpr int kHeight = 64;
    const std::vector<uint8_t> layer = makeLayer(kWidth, kHeight);

    // --- 2. Забор пигмента из CPU-копии ---
    {
        Pigment grid[kGrid * kGrid];
        assert(pickUp(nullptr, kWidth, kHeight, 10.0f, 10.0f, 4.0f, grid) == false);
        assert(pickUp(layer.data(), 0, kHeight, 10.0f, 10.0f, 4.0f, grid) == false);
        assert(pickUp(layer.data(), kWidth, kHeight, 10.0f, 10.0f, 4.0f, grid));
        for (const Pigment& pigment : grid) {
            assert(near(pigment.r, 1.0f));
            assert(near(pigment.g, 0.0f));
            assert(near(pigment.b, 0.0f));
            assert(near(pigment.a, 1.0f));
        }
        // Пустая область: забор не врёт про непрозрачность.
        assert(pickUp(layer.data(), kWidth, kHeight, 100.0f, 32.0f, 4.0f, grid));
        for (const Pigment& pigment : grid) assert(near(pigment.a, 0.0f));

        // Забор за границей холста клампится, а не падает.
        assert(pickUp(layer.data(), kWidth, kHeight, -50.0f, -50.0f, 8.0f, grid));
    }

    // --- 3. Оттиск окрашен пигментом холста, а не кистью ---
    {
        const Params params{};
        PigmentCarrier carrier;
        Pigment grid[kGrid * kGrid];
        assert(pickUp(layer.data(), kWidth, kHeight, 12.0f, 32.0f, 8.0f, grid));
        carrier.set(grid);
        assert(near(carrier.load(), 1.0f));
        const Dab dab = deposit(carrier, params, 12.0f, 32.0f, 12.0f, 32.0f, 8.0f, 1.0f);
        assert(dab.visible);
        assert(near(dab.r, 1.0f, 0.02f));
        assert(near(dab.g, 0.0f, 0.02f));
        assert(near(dab.b, 0.0f, 0.02f));
        assert(dab.alpha > 0.0f);
        // Первый оттиск не «полностью заливает»: сила инструмента меньше единицы.
        assert(dab.alpha <= params.strength + 1e-4f);
        // Пустой носитель не рисует прозрачными оттисками.
        PigmentCarrier empty;
        Pigment blank[kGrid * kGrid]{};
        empty.set(blank);
        const Dab invisible = deposit(empty, params, 12.0f, 32.0f, 12.0f, 32.0f, 8.0f, 1.0f);
        assert(!invisible.visible);
    }

    // --- 4. Перенос вдоль траектории ---
    {
        Params params{};
        params.lengthPx = 200.0f;      // длинный перенос, чтобы увидеть сам эффект
        params.depletionPerPx = 0.0f;  // истощение отключено: проверяем именно перенос
        params.pickupWeight = 0.05f;
        PigmentCarrier carrier;
        Pigment grid[kGrid * kGrid];
        assert(pickUp(layer.data(), kWidth, kHeight, 12.0f, 32.0f, 8.0f, grid));
        carrier.set(grid);
        // Кисть уходит вправо, в прозрачную область. На каждом радиусе пути подмешиваем
        // свежий пигмент из CPU-копии (как это делает хост).
        float x = 12.0f;
        const float y = 32.0f;
        const float radius = 8.0f;
        Dab last{};
        for (int i = 0; i < 12; ++i) {
            const float prevX = x;
            x += radius;
            Pigment fresh[kGrid * kGrid];
            assert(pickUp(layer.data(), kWidth, kHeight, x, y, radius, fresh));
            carrier.merge(fresh, params.pickupWeight);
            last = deposit(carrier, params, x, y, prevX, y, radius, 1.0f);
            assert(last.visible);
        }
        // Прошли 96 px по прозрачной области: оттиск всё ещё красный — пигмент тащится.
        assert(last.r > last.g + 0.4f);
        assert(last.r > last.b + 0.4f);
        // Альфа переноса убывает по длине, но не исчезает раньше lengthPx.
        const float alphaAt96 = last.alpha;
        assert(alphaAt96 > 0.0f && alphaAt96 < params.strength);
    }

    // --- 5. Длина переноса, сила и давление ---
    {
        Params params{};
        params.lengthPx = 40.0f;
        params.strength = 0.8f;
        params.pressureInfluence = 0.5f;
        params.spacingPx = 0.0f;
        // Затухание по длине: 1 в начале, 0 на lengthPx и далее.
        assert(near(lengthFade(params, 0.0f), 1.0f));
        assert(near(lengthFade(params, 20.0f), 0.5f));
        assert(near(lengthFade(params, 40.0f), 0.0f));
        assert(near(lengthFade(params, 400.0f), 0.0f));
        // Давление влияет линейно на альфу.
        const float full = dabAlpha(params, 1.0f, 0.0f);
        const float half = dabAlpha(params, 0.5f, 0.0f);
        assert(near(full, 0.8f));
        assert(near(half, 0.6f));   // 0.8 * (1 - 0.5 * 0.5)
        assert(half < full);
        // Пройденный путь срезает альфу до нуля.
        assert(near(dabAlpha(params, 1.0f, 40.0f), 0.0f));

        // Сила масштабирует осевший пигмент.
        Pigment grid[kGrid * kGrid];
        assert(pickUp(layer.data(), kWidth, kHeight, 12.0f, 32.0f, 8.0f, grid));
        Params weak = params;
        weak.strength = 0.2f;
        PigmentCarrier a;
        a.set(grid);
        PigmentCarrier b;
        b.set(grid);
        const Dab weakDab = deposit(a, weak, 12.0f, 32.0f, 12.0f, 32.0f, 8.0f, 1.0f);
        const Dab strongDab = deposit(b, params, 12.0f, 32.0f, 12.0f, 32.0f, 8.0f, 1.0f);
        assert(strongDab.visible && weakDab.visible);
        assert(weakDab.alpha < strongDab.alpha);
    }

    // --- 6. Dirty rect и истощение носителя ---
    {
        const Dab dab = [] {
            PigmentCarrier carrier;
            Pigment grid[kGrid * kGrid];
            const std::vector<uint8_t> solid(16 * 16 * 4, 255);
            assert(pickUp(solid.data(), 16, 16, 8.0f, 8.0f, 0.0f + 4.0f, grid));
            carrier.set(grid);
            const Dab d = deposit(carrier, Params{}, 100.0f, 50.0f, 99.0f, 50.0f, 6.0f, 1.0f);
            assert(d.visible);
            return d;
        }();
        const vt::core::Rect rect = dabRect(dab);
        assert(!rect.empty());
        // Радиус оттиска + 1 px сглаженного края в каждую сторону.
        // Радиус 6 + 1 px запаса = 7: прямоугольник не меньше 14 px в каждую сторону.
        assert(rect.x0 <= int(std::floor(100.0f - 7.0f)));
        assert(rect.x1 >= int(std::ceil(100.0f + 7.0f)));
        assert(rect.width() >= 14);
        assert(rect.height() >= 14);
        const vt::core::Rect clipped = vt::core::clipToCanvas(rect, 110, 64);
        assert(!clipped.empty());
        assert(clipped.x1 <= 110 && clipped.y1 <= 64);
        // Полностью за пределами слоя — пусто (рендерер такой оттиск не рисует).
        assert(vt::core::clipToCanvas(rect, 64, 64).empty());

        // Истощение: после долгого пути носитель пуст и оттиски гаснут, но не «врут» цветом.
        Params params{};
        params.lengthPx = 4096.0f;     // чтобы затухание по длине не мешало
        params.depletionPerPx = 0.02f;
        PigmentCarrier carrier;
        Pigment grid[kGrid * kGrid];
        assert(pickUp(layer.data(), kWidth, kHeight, 12.0f, 32.0f, 4.0f, grid));
        carrier.set(grid);
        assert(carrier.load() > 0.0f);
        float x = 12.0f;
        int visible = 0;
        for (int i = 0; i < 200; ++i) {
            const float previous = x;
            x += 2.0f;
            if (deposit(carrier, params, x, 32.0f, previous, 32.0f, 2.0f, 1.0f).visible) ++visible;
        }
        assert(carrier.load() < 0.05f);
        assert(carrier.travelled() > 390.0f);
        assert(visible > 0);
        assert(visible < 200);   // истощение реально гасит оттиски
    }

    // --- 7. Заряд следует за забором: старт на пустом месте, набор пигмента по пути ---
    {
        Params params{};
        params.pickupWeight = 0.5f;   // крупный шаг подмешивания, чтобы эффект был виден
        PigmentCarrier carrier;
        Pigment grid[kGrid * kGrid];
        assert(pickUp(layer.data(), kWidth, kHeight, 100.0f, 32.0f, 6.0f, grid));
        carrier.set(grid);
        // Старт на прозрачном: рисовать нечем — это честное «здесь нечего размазывать».
        assert(carrier.load() < 0.01f);
        assert(!deposit(carrier, params, 100.0f, 32.0f, 100.0f, 32.0f, 6.0f, 1.0f).visible);
        // Кисть въезжает в краску и набирает пигмент: заряд растёт вместе с сеткой.
        assert(pickUp(layer.data(), kWidth, kHeight, 28.0f, 32.0f, 6.0f, grid));
        carrier.merge(grid, params.pickupWeight);
        assert(carrier.load() > 0.2f);
        const Dab dab = deposit(carrier, params, 28.0f, 32.0f, 34.0f, 32.0f, 6.0f, 1.0f);
        assert(dab.visible);
        assert(dab.r > dab.g + 0.4f);
    }

    // --- 8. Живой носитель: повторный проход внутри одного штриха ---
    //
    // Сценарий из отчёта: смоук красит, потом ведёт второй проход по тому же месту.
    // Предштриховая копия слоя второй проход «не видит» — поэтому штрих ведёт журнал
    // своих оттисков, и забор композит их поверх копии на CPU (readback остаётся нулевым).
    {
        Params params{};
        params.strength = 1.0f;
        params.lengthPx = 4096.0f;
        params.depletionPerPx = 0.0f;
        StampLog log;
        assert(log.empty());
        assert(log.size() == 0);

        // Первый проход: красный оттиск на прозрачном месте (x >= 32 в слое пусто).
        Stamp first;
        first.x = 60.0f;
        first.y = 32.0f;
        first.radiusX = 30.0f;   // забор (radius 9) целиком внутри ядра оттиска
        first.radiusY = 30.0f;
        first.alpha = 1.0f;
        first.accumulation = 1.0f;
        first.r = 1.0f;
        first.g = 0.0f;
        first.b = 0.0f;
        first.hardness = 0.5f;
        assert(log.push(first));
        assert(log.size() == 1);

        // Живой забор видит свой же оттиск, хотя копия слоя ещё прозрачна.
        Pigment live[kGrid * kGrid];
        assert(pickUpLive(layer.data(), kWidth, kHeight, 60.0f, 32.0f, 9.0f, log, live));
        float sumAlpha = 0.0f;
        float sumRed = 0.0f;
        for (int i = 0; i < kGrid * kGrid; ++i) {
            sumAlpha += live[i].a;
            sumRed += live[i].r;
        }
        assert(sumAlpha > 10.0f);          // пигмент появился
        assert(sumRed > 10.0f);            // и он красный (перенос, а не цвет кисти)

        // Без журнала тот же забор пуст — это и был баг «повторный проход ничего не тянет».
        Pigment cold[kGrid * kGrid];
        assert(pickUp(layer.data(), kWidth, kHeight, 60.0f, 32.0f, 9.0f, cold));
        float coldAlpha = 0.0f;
        for (int i = 0; i < kGrid * kGrid; ++i) coldAlpha += cold[i].a;
        assert(coldAlpha < 0.01f);

        // Забор из живого буфера даёт носитель, способный рисовать.
        PigmentCarrier carrier;
        carrier.set(live);
        assert(carrier.load() > 0.5f);
        const Dab dab = deposit(carrier, params, 60.0f, 32.0f, 60.0f, 32.0f, 9.0f, 1.0f);
        assert(dab.visible);
        assert(dab.r > 0.9f && dab.g < 0.1f);
    }

    // --- 9. Геометрия живого оттиска совпадает с шейдером оттиска ---
    {
        Stamp stamp;
        stamp.x = 32.0f;
        stamp.y = 32.0f;
        stamp.radiusX = 16.0f;
        stamp.radiusY = 8.0f;   // маркер: вторая полуось уже первой
        stamp.alpha = 0.5f;
        stamp.hardness = 0.5f;
        // В центре — полное покрытие, альфа без компенсации = альфа оттиска.
        assert(near(dabCoverage(stamp, 32.0f, 32.0f), 1.0f, 1e-4f));
        assert(near(stampAlphaAt(stamp, 32.0f, 32.0f), 0.5f, 1e-4f));
        // Внутри жёсткого ядра — тоже 1, на границе эллипса — 0.
        assert(near(dabCoverage(stamp, 32.0f + 8.0f, 32.0f), 1.0f, 1e-4f));
        assert(near(dabCoverage(stamp, 32.0f + 16.0f, 32.0f), 0.0f, 1e-4f));
        // Эллипс: по вертикали край ближе.
        assert(near(dabCoverage(stamp, 32.0f, 32.0f + 8.0f), 0.0f, 1e-4f));
        // Мягкий край монотонно убывает от ядра к границе.
        const float edge = dabCoverage(stamp, 32.0f + 13.0f, 32.0f);
        assert(edge > 0.0f && edge < 0.5f);
        // Поправка на перекрытие: k=4 даёт на оттиск альфу ≈ 1 - (1-a)^(1/4).
        Stamp accum = stamp;
        accum.accumulation = 0.25f;
        const float perDab = stampAlphaAt(accum, 32.0f, 32.0f);
        const float fourDabs = 1.0f - std::pow(1.0f - perDab, 4.0f);
        assert(near(fourDabs, 0.5f, 1e-3f));
    }

    // --- 10. Ластик в журнале убирает пигмент, а не красит ---
    {
        StampLog log;
        Stamp paint;
        paint.x = 40.0f;
        paint.y = 32.0f;
        paint.radiusX = 12.0f;
        paint.radiusY = 12.0f;
        paint.alpha = 1.0f;
        paint.r = 0.0f;
        paint.g = 0.0f;
        paint.b = 1.0f;
        paint.hardness = 0.9f;
        assert(log.push(paint));
        Stamp erase;
        erase.x = 40.0f;
        erase.y = 32.0f;
        erase.radiusX = 12.0f;
        erase.radiusY = 12.0f;
        erase.alpha = 1.0f;
        erase.hardness = 0.9f;
        erase.kind = StampKind::Erase;
        assert(log.push(erase));
        const Pigment out = compositeLive(Pigment{}, log, 40.0f, 32.0f);
        assert(out.a < 1e-3f);
        // Оттиски с нулевой альфой в журнал не попадают (иначе кольцо вытесняло бы живые).
        Stamp invisible = paint;
        invisible.alpha = 0.0f;
        assert(!log.push(invisible));
        assert(log.size() == 2);
    }

    // --- 11. Кольцевой журнал ограничен и не аллоцирует ---
    {
        StampLog log;
        Stamp stamp;
        stamp.radiusX = 4.0f;
        stamp.radiusY = 4.0f;
        stamp.alpha = 0.4f;
        for (int i = 0; i < StampLog::kCapacity + 40; ++i) {
            stamp.x = float(i);
            assert(log.push(stamp));
        }
        assert(log.size() == StampLog::kCapacity);
        assert(log.dropped() == 40);
        // Живыми остаются самые свежие оттиски: их x — последние kCapacity.
        assert(near(log.at(0).x, 40.0f, 1e-3f));
        assert(near(log.at(log.size() - 1).x, float(StampLog::kCapacity + 39), 1e-3f));
        log.clear();
        assert(log.empty());
        assert(log.dropped() == 0);
    }

    std::printf("SmudgePolicy: перенос, длина, давление, dirty rect, кэш без readback и живой носитель OK\n");
    return 0;
}
