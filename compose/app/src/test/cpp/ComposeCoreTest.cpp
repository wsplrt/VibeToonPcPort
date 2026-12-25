#include "render/core/ComposeCore.h"
#include "render/core/PendingUploads.h"

#include <cassert>
#include <cmath>
#include <vector>

namespace {
bool near(float a, float b, float eps = 1e-4f) { return std::fabs(a - b) <= eps; }
}

int main() {
    using namespace vt::core;

    // Коды студии -> режимы -> индексы HLSL.
    assert(blendFromStudioCode(0) == Blend::Normal);
    assert(blendFromStudioCode(1) == Blend::Multiply);
    assert(blendFromStudioCode(2) == Blend::Screen);
    assert(blendFromStudioCode(3) == Blend::Overlay);
    assert(blendFromStudioCode(4) == Blend::Pass);
    assert(blendFromStudioCode(5) == Blend::SoftLight);
    assert(blendFromStudioCode(6) == Blend::Add);
    assert(blendFromStudioCode(7) == Blend::Darken);
    assert(blendFromStudioCode(8) == Blend::Lighten);
    assert(blendFromStudioCode(9) == Blend::ColorDodge);
    assert(blendFromStudioCode(10) == Blend::ColorBurn);
    assert(blendFromStudioCode(-5) == Blend::Normal);
    assert(blendFromStudioCode(99) == Blend::Normal);

    // Pass через группу не меняет вид: тот же индекс, что Normal.
    assert(blendShaderIndex(Blend::Normal) == blendShaderIndex(Blend::Pass));
    assert(blendShaderIndex(Blend::Multiply) == 1);
    assert(blendShaderIndex(Blend::ColorBurn) == 9);
    assert(std::string(blendName(Blend::SoftLight)) == "SoftLight");

    // Прямоугольники.
    Rect a{0, 0, 10, 10};
    Rect b{5, 5, 20, 15};
    assert(unite(a, b).x1 == 20 && unite(a, b).y1 == 15);
    assert(intersect(a, b).x0 == 5 && intersect(a, b).y1 == 10);
    assert(intersect(a, Rect{50, 50, 60, 60}).empty());
    assert(unite(Rect{}, b).x1 == 20);
    assert(clipToCanvas(Rect{-10, -10, 100, 100}, 64, 32).x1 == 64);
    assert(clipToCanvas(Rect{-10, -10, 100, 100}, 64, 32).y1 == 32);
    assert(clipToCanvas(Rect{70, 40, 90, 60}, 64, 32).empty());
    assert(fullCanvas(1024, 768).x1 == 1024 && fullCanvas(1024, 768).y1 == 768);
    assert(fullCanvas(0, 0).empty());

    // Группы: bbox считается по потомкам и обрезается холстом.
    {
        const std::vector<SceneOp> ops = {SceneOp::Layer, SceneOp::BeginGroup, SceneOp::Layer, SceneOp::BeginGroup,
                                          SceneOp::Layer, SceneOp::EndGroup, SceneOp::EndGroup, SceneOp::Layer};
        const std::vector<Rect> rects = {Rect{0, 0, 10, 10}, Rect{}, Rect{20, 0, 30, 12}, Rect{}, Rect{-50, -50, 5, 5},
                                         Rect{}, Rect{}, Rect{40, 20, 60, 40}};
        const std::vector<GroupBounds> bounds = groupBounds(ops, rects, 64, 48);
        assert(bounds.size() == ops.size());
        // Внешняя группа: слой 20..30 и вложенная группа (-50..5 обрезана до 0).
        assert(bounds[1].valid && bounds[1].beginIndex == 1);
        assert(bounds[1].rect.x0 == 0 && bounds[1].rect.y0 == 0);
        assert(bounds[1].rect.x1 == 30 && bounds[1].rect.y1 == 12);
        // Вложенная группа: только её собственный слой.
        assert(bounds[3].valid);
        assert(bounds[3].rect.x0 == 0 && bounds[3].rect.y0 == 0);
        assert(bounds[3].rect.x1 == 5 && bounds[3].rect.y1 == 5);
        // Группа без потомков невалидна и не рисуется.
        const std::vector<GroupBounds> empty = groupBounds({SceneOp::BeginGroup, SceneOp::EndGroup}, {}, 64, 48);
        assert(!empty[0].valid);
        // Несбалансированный поток: незакрытая группа невалидна, лишний end игнорируется.
        const std::vector<GroupBounds> broken = groupBounds({SceneOp::BeginGroup, SceneOp::Layer}, {Rect{0, 0, 4, 4}}, 64, 48);
        assert(!broken[0].valid);
        assert(groupBounds({SceneOp::EndGroup}, {}, 64, 48).empty() == false);

        assert(maxGroupDepth({}) == 0);
        assert(maxGroupDepth({SceneOp::Layer}) == 0);
        assert(maxGroupDepth(ops) == 2);
        assert(maxGroupDepth({SceneOp::EndGroup, SceneOp::BeginGroup}) == 1);
    }

    // Маски групп: изоляция, наложение и инверсия.
    {
        assert(maskpolicy::isolated(maskpolicy::kMasked, true, 1.0f));
        assert(maskpolicy::isolated(maskpolicy::kMaskSrc, true, 1.0f));
        assert(!maskpolicy::isolated(0, true, 1.0f));
        assert(maskpolicy::isolated(0, false, 1.0f));          // не Normal/Pass
        assert(maskpolicy::isolated(0, true, 0.5f));           // прозрачность
        assert(!maskpolicy::composites(maskpolicy::kMaskSrc));
        assert(maskpolicy::composites(maskpolicy::kMasked));
        assert(!maskpolicy::inverted(maskpolicy::kMasked));
        assert(maskpolicy::inverted(maskpolicy::kMasked | maskpolicy::kMaskInvert));
        assert(!maskpolicy::inverted(maskpolicy::kMaskInvert));   // инверсия только у группы под маской
        assert(near(maskpolicy::coverage(maskpolicy::kMasked, 0.25f), 0.25f));
        assert(near(maskpolicy::coverage(maskpolicy::kMasked | maskpolicy::kMaskInvert, 0.25f), 0.75f));
    }

    // Клиппинг слоёв: непрерывная группа клиппированных слоёв делит одно основание,
    // а слой с клиппингом без основания не получает базы вовсе.
    {
        const std::vector<ClipRef> refs = resolveClips({false, true, true, false, true});
        assert(refs.size() == 5);
        assert(!refs[0].clipped && refs[0].baseIndex == -1);
        assert(refs[1].clipped && refs[1].baseIndex == 0);
        assert(refs[2].clipped && refs[2].baseIndex == 0);
        assert(!refs[3].clipped && refs[3].baseIndex == -1);
        assert(refs[4].clipped && refs[4].baseIndex == 3);

        const std::vector<ClipRef> orphans = resolveClips({true, true, false, true});
        assert(orphans[0].clipped && orphans[0].baseIndex == -1);   // основание не может быть клиппированным
        assert(orphans[1].clipped && orphans[1].baseIndex == -1);
        assert(!orphans[2].clipped && orphans[2].baseIndex == -1);
        assert(orphans[3].clipped && orphans[3].baseIndex == 2);

        assert(resolveClips({}).empty());
        assert(resolveClips({false}).at(0).baseIndex == -1);
        assert(resolveClips({false, false}).at(1).baseIndex == -1);
    }

    // Оттиск кисти: прямоугольник шире радиуса на пиксель запаса.
    const Rect dab = dabBounds(100.5f, 200.5f, 10.0f);
    assert(dab.x0 == 90 && dab.y0 == 190);
    assert(dab.x1 == 112 && dab.y1 == 212);
    assert(dabBounds(0.0f, 0.0f, 0.0f).empty() == false);

    // Грязные зоны: объединение, снятие флага, поколение.
    DirtyTracker tracker;
    assert(tracker.frameDirty());
    tracker.clear();
    assert(!tracker.frameDirty());
    assert(!tracker.layerDirty(7));
    tracker.markLayer(7, Rect{0, 0, 10, 10});
    tracker.markLayer(7, Rect{20, 20, 30, 30});
    assert(tracker.frameDirty());
    assert(tracker.layerDirty(7));
    assert(tracker.layerRect(7).x0 == 0 && tracker.layerRect(7).x1 == 30);
    const Rect taken = tracker.takeLayer(7);
    assert(taken.x1 == 30);
    assert(!tracker.layerDirty(7));
    assert(tracker.takeLayer(7).empty());
    const uint64_t before = tracker.epoch();
    tracker.markFrame();
    assert(tracker.epoch() > before);
    tracker.clearFrame();
    assert(!tracker.frameDirty());

    // Частичный кадр: markLayer объединяет области в frameRegion, полный кадр сбрасывает его.
    DirtyTracker partial;
    partial.clearFrame();   // clear() намеренно требует полного кадра
    assert(!partial.frameFull() && partial.frameRegion().empty());
    partial.markLayer(4, Rect{8, 8, 24, 20});
    partial.markLayer(5, Rect{30, 2, 40, 12});
    assert(!partial.frameFull());
    assert(partial.frameRegion().x0 == 8 && partial.frameRegion().y0 == 2);
    assert(partial.frameRegion().x1 == 40 && partial.frameRegion().y1 == 20);
    partial.clearFrame();
    assert(partial.frameRegion().empty() && !partial.frameFull());
    // Структурное изменение (порядок слоёв, камера, фон) — всегда полный кадр.
    partial.markFrame();
    assert(partial.frameFull());
    partial.markLayer(4, Rect{1, 1, 2, 2});
    assert(partial.frameFull());
    partial.clearFrame();
    assert(!partial.frameFull() && partial.frameRegion().empty());
    // clear() — сброс слоёв с обязательной полной пересборкой кадра.
    partial.clear();
    assert(partial.frameFull() && partial.frameRegion().empty());

    // «Менялся с прошлого кадра»: флаг слоя (layerDirty) переживает рендер ради Undo-патча,
    // а отметка для пересборки кадра снимается clearFrame().
    DirtyTracker since;
    since.clearFrame();
    assert(!since.layerDirtySinceFrame(9));
    since.markLayer(9, Rect{4, 4, 12, 12});
    assert(since.layerDirtySinceFrame(9) && since.layerDirty(9));
    since.clearFrame();                 // кадр собран
    assert(since.layerDirty(9));        // прямоугольник для патча остался
    assert(!since.layerDirtySinceFrame(9));   // пересобирать кадр заново не нужно
    since.markLayer(9, Rect{20, 20, 24, 24});
    assert(since.layerDirtySinceFrame(9));
    // Прямоугольник кадра не тащит историю: после полного upload и мазка — только мазок.
    const Rect sinceRect = since.layerRectSinceFrame(9);
    assert(sinceRect.x0 == 20 && sinceRect.y0 == 20 && sinceRect.x1 == 24 && sinceRect.y1 == 24);
    assert(since.layerRect(9).x0 == 4);          // история для патча не потеряна
    assert(since.layerRectSinceFrame(10).empty());
    since.markLayer(9, Rect{0, 0, 8, 8});        // вторая правка в том же кадре объединяется
    const Rect mergedSince = since.layerRectSinceFrame(9);
    assert(mergedSince.x0 == 0 && mergedSince.y0 == 0 && mergedSince.x1 == 24 && mergedSince.y1 == 24);
    since.clearFrame();                          // кадр собран — прямоугольник кадра пуст
    assert(since.layerRectSinceFrame(9).empty());
    since.markLayer(9, Rect{30, 30, 33, 33});    // новый кадр начинает накопление заново
    const Rect freshSince = since.layerRectSinceFrame(9);
    assert(freshSince.x0 == 30 && freshSince.x1 == 33);
    since.takeLayer(9);                       // Undo-патч забрал прямоугольник
    assert(!since.layerDirty(9));
    assert(since.layerDirtySinceFrame(9));    // но кадр ещё не пересобран
    since.clearFrame();
    assert(!since.layerDirtySinceFrame(9));

    // Пустая зона не помечает слой: экономия на кадрах без изменений.
    DirtyTracker untouched;
    untouched.markLayer(3, Rect{});
    assert(!untouched.layerDirty(3));

    // Калька.
    OnionParams onion;
    assert(planOnion(onion, 2, 10).previousFrame == -1);   // по умолчанию калька выключена
    onion.enabled = true;
    onion.opacity = 0.5f;
    const OnionPlan plan = planOnion(onion, 3, 10);
    assert(plan.previousFrame == 2 && plan.nextFrame == 4);
    assert(near(plan.previousAlpha, 0.3f) && near(plan.nextAlpha, 0.3f));
    assert(planOnion(onion, 0, 10).previousFrame == -1);
    assert(planOnion(onion, 9, 10).nextFrame == -1);
    assert(planOnion(onion, 0, 0).previousFrame == -1);

    // Расширенная калька: окно 1..5 кадров, затухание по удалённости и слоты.
    assert(near(onionSlotAlpha(0.5f, 1, 0.5f), 0.5f));
    assert(near(onionSlotAlpha(0.5f, 2, 0.5f), 0.25f));
    assert(near(onionSlotAlpha(0.5f, 3, 0.5f), 0.125f));
    assert(near(onionSlotAlpha(0.5f, 1, 0.0f), 0.5f));       // без затухания все кадры равны
    assert(near(onionSlotAlpha(0.5f, 5, 0.0f), 0.5f));
    assert(onionSlotAlpha(0.5f, 0, 0.5f) == 0.0f);            // вне окна слотов нет
    assert(onionSlotAlpha(0.5f, kMaxOnionDistance + 1, 0.5f) == 0.0f);
    assert(onionSlotAlpha(1.5f, 1, 0.5f) == 1.0f);            // базовая альфа клампится
    assert(onionSlotAlpha(0.01f, 5, 0.9f) == 0.0f);           // ниже 1/255 не рисуется
    assert(near(onionSlotAlpha(2.0f / 255.0f, 1, 0.0f), 2.0f / 255.0f));
    // falloff = 1 гасит всё дальше ближнего кадра.
    const std::vector<OnionSlot> sharp = onionSlots(kMaxOnionDistance, kMaxOnionDistance, 0.4f, 1.0f);
    assert(sharp.size() == 2);
    assert(sharp.front().offset == -1 && sharp.back().offset == 1);

    // Раскладка слотов: «до» -> слот d-1 со смещением -d, «после» -*- kMaxOnionDistance + d - 1.
    const std::vector<OnionSlot> wide = onionSlots(3, 2, 0.5f, 0.5f);
    assert(wide.size() == 5);
    assert(wide[0].slot == 0 && wide[0].offset == -1);
    assert(wide[1].slot == 1 && wide[1].offset == -2);
    assert(wide[2].slot == 2 && wide[2].offset == -3);
    assert(wide[3].slot == kMaxOnionDistance && wide[3].offset == 1);
    assert(wide[4].slot == kMaxOnionDistance + 1 && wide[4].offset == 2);
    // Дальние кадры бледнее ближних, а «до» и «после» на одинаковом расстоянии равны.
    assert(wide[0].alpha > wide[1].alpha && wide[1].alpha > wide[2].alpha);
    assert(near(wide[0].alpha, wide[3].alpha));
    // Окно ограничено, отрицательные/огромные значения клампятся.
    assert(onionSlots(kMaxOnionDistance, kMaxOnionDistance, 0.5f, 0.0f).size() ==
           static_cast<size_t>(kMaxOnionSlots));
    assert(onionSlots(-3, -1, 0.5f, 0.5f).empty());
    assert(onionSlots(99, 99, 0.5f, 0.0f).size() == static_cast<size_t>(kMaxOnionSlots));
    // Нулевая базовая альфа — слотов нет вовсе.
    assert(onionSlots(kMaxOnionDistance, kMaxOnionDistance, 0.0f, 0.5f).empty());

    // Камера: вписывание, отображение и зум к курсору.
    const CameraState fit = fitCanvas(1024, 768, 1024, 768, 0.05f);
    assert(fit.zoom > 0.5f && fit.zoom < 1.0f);
    const CanvasRect rect = canvasOnScreen(fit, 1024, 768, 1024, 768);
    // Вписывание занимает 95% вьюпорта, поэтому место холста уже на 5% меньше.
    assert(near(rect.width, 1024.0f * 0.95f * fit.zoom, 0.01f));
    assert(near(rect.x + rect.width * 0.5f, 512.0f));

    float cx = 0.0f, cy = 0.0f;
    assert(screenToCanvas(fit, 1024, 768, 1024, 768, rect.x + 1.0f, rect.y + 1.0f, &cx, &cy));
    assert(cx > 0.0f && cx < 5.0f && cy > 0.0f && cy < 5.0f);
    assert(!screenToCanvas(fit, 1024, 768, 1024, 768, rect.x - 5.0f, rect.y - 5.0f, &cx, &cy));

    CameraState camera;
    camera.zoom = 1.0f;
    const CameraState zoomed = zoomAtCursor(camera, 1.0f, 300.0f, 200.0f, 800, 600);
    assert(zoomed.zoom > camera.zoom);
    // Точка под курсором не должна уезжать: сравниваем холстовые координаты до и после зума.
    float beforeX = 0.0f, beforeY = 0.0f, afterX = 0.0f, afterY = 0.0f;
    assert(screenToCanvas(camera, 800, 600, 800, 600, 300.0f, 200.0f, &beforeX, &beforeY));
    assert(screenToCanvas(zoomed, 800, 600, 800, 600, 300.0f, 200.0f, &afterX, &afterY));
    assert(near(beforeX, afterX, 0.05f) && near(beforeY, afterY, 0.05f));
    // Ограничение зума.
    assert(zoomAtCursor(camera, 100.0f, 0.0f, 0.0f, 800, 600).zoom <= 16.0f);
    assert(zoomAtCursor(camera, -100.0f, 0.0f, 0.0f, 800, 600).zoom >= 0.05f);

    // OKLab/OKLCh: белый -> L=1, чёрный -> L=0, круговой пересчёт сохраняет цвет.
    const OkLab white = linearSrgbToOklab(1.0f, 1.0f, 1.0f);
    assert(near(white.l, 1.0f, 1e-3f));
    assert(near(white.a, 0.0f, 1e-3f) && near(white.b, 0.0f, 1e-3f));
    const OkLab black = linearSrgbToOklab(0.0f, 0.0f, 0.0f);
    assert(near(black.l, 0.0f, 1e-5f));
    const OkLab red = linearSrgbToOklab(1.0f, 0.0f, 0.0f);
    const OkLCh lch = oklabToOklch(red);
    assert(lch.l > 0.5f && lch.c > 0.1f && lch.h >= 0.0f);
    const OkLab back = oklchToOklab(lch);
    assert(near(back.l, red.l) && near(back.a, red.a) && near(back.b, red.b));

    // Очередь отложенных загрузок: тикеты, «съедание» хостом, бюджет.
    vt::pending::clear();
    assert(vt::pending::totalBytes() == 0);
    std::vector<uint8_t> rgba(4 * 4 * 4, 200);
    const uint64_t ticket1 = vt::pending::upload(5, rgba.data(), 4, 4, 16);
    assert(ticket1 > 0);
    assert(vt::pending::hasPending(5));
    assert(vt::pending::ticket(5) == ticket1);
    assert(!vt::pending::hasPending(6));
    assert(vt::pending::totalBytes() == rgba.size());
    // Устаревший тикет не перезаписывает слой, актуальный — да.
    assert(!vt::pending::uploadIfCurrent(5, rgba.data(), 4, 4, 16, ticket1 + 1));
    assert(vt::pending::uploadIfCurrent(5, rgba.data(), 4, 4, 16, ticket1));
    assert(vt::pending::ticket(5) > ticket1);
    vt::pending::PendingImage queued;
    assert(vt::pending::take(5, queued));
    assert(queued.width == 4 && queued.height == 4 && queued.stride == 16);
    assert(queued.pixels.size() == rgba.size() && queued.pixels[0] == 200);
    assert(!vt::pending::hasPending(5));
    assert(!vt::pending::take(5, queued));
    assert(vt::pending::totalBytes() == 0);
    // Некорректный шаг строки отвергается без исключений.
    assert(vt::pending::upload(7, rgba.data(), 4, 4, 8) == 0);
    vt::pending::clear();
    return 0;
}
