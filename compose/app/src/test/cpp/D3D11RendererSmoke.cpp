// Быстрый smoke-тест Direct3D 11-рендерера: устройство, текстуры слоёв, мазок кисти,
// композиция двух слоёв с прозрачностью, аппаратная калька и чтение кадра обратно.
// Запускается на раннере windows-2022 без GPU: устройство создаётся через WARP.
#include <cstdio>
#include <cstdlib>
#include <memory>
#include <string>
#include <vector>

#include "render/core/ComposeCore.h"
#include "render/d3d11/VibeToonRendererD3D11.h"

namespace {
int failures = 0;

void check(bool condition, const char* what) {
    if (condition) return;
    // Дублируем в stdout workflow-командой: в CI аннотация видна без логов раннера.
    std::printf("::error ::FAILED: %s\n", what);
    std::fflush(stdout);
    std::fprintf(stderr, "FAILED: %s\n", what);
    ++failures;
}

bool nearColor(int argb, int r, int g, int b, int tolerance = 4) {
    const int a = (argb >> 24) & 0xFF;
    const int pr = (argb >> 16) & 0xFF;
    const int pg = (argb >> 8) & 0xFF;
    const int pb = argb & 0xFF;
    return a >= 250 && std::abs(pr - r) <= tolerance && std::abs(pg - g) <= tolerance && std::abs(pb - b) <= tolerance;
}

std::vector<uint8_t> solid(int width, int height, uint8_t r, uint8_t g, uint8_t b, uint8_t a) {
    std::vector<uint8_t> pixels(static_cast<size_t>(width) * height * 4);
    for (size_t i = 0; i < pixels.size(); i += 4) {
        // premultiplied
        pixels[i] = static_cast<uint8_t>(r * a / 255);
        pixels[i + 1] = static_cast<uint8_t>(g * a / 255);
        pixels[i + 2] = static_cast<uint8_t>(b * a / 255);
        pixels[i + 3] = a;
    }
    return pixels;
}
}  // namespace

int main() {
    using vt::d3d11::RendererD3D11;
    using vt::d3d11::SceneItem;

    std::unique_ptr<RendererD3D11> renderer;
    std::string error;
    if (!RendererD3D11::create(renderer, error, true)) {
        std::fprintf(stderr, "device creation failed: %s\n", error.c_str());
        return 1;
    }
    std::printf("D3D11 adapter: %s (warp=%d)\n", renderer->adapterName().c_str(), renderer->usingWarp() ? 1 : 0);
    check(renderer->valid(), "device is valid");
    check(!renderer->adapterName().empty(), "adapter name is known");

    const int w = 64, h = 48;
    check(renderer->resize(w, h, error), "resize");
    renderer->setCanvas(w, h);
    check(renderer->canvasWidth() == w && renderer->canvasHeight() == h, "canvas size");
    renderer->setCamera(vt::core::CameraState{});   // зум 1: холст занимает 95% вьюпорта
    renderer->setBackground(1.0f, 1.0f, 1.0f, 1.0f);   // «бумага» холста

    // Слой 1: непрозрачный красный.
    const std::vector<uint8_t> red = solid(w, h, 255, 0, 0, 255);
    check(renderer->uploadLayer(1, w, h, red.data(), static_cast<size_t>(w) * 4, error), "upload layer 1");

    // Слой 2: зелёный, 50% прозрачности (premultiplied).
    const std::vector<uint8_t> green = solid(w, h, 0, 255, 0, 128);
    check(renderer->uploadLayer(2, w, h, green.data(), static_cast<size_t>(w) * 4, error), "upload layer 2");

    std::vector<SceneItem> scene;
    {
        SceneItem lower;
        lower.layerId = 1;
        lower.width = static_cast<float>(w);
        lower.height = static_cast<float>(h);
        scene.push_back(lower);
        SceneItem upper;
        upper.layerId = 2;
        upper.width = static_cast<float>(w);
        upper.height = static_cast<float>(h);
        scene.push_back(upper);
    }
    renderer->setScene(scene);
    check(renderer->render(false, error), std::string("first frame: " + error).c_str());
    check(renderer->stats().compositedLayers == 2, "two layers composited");
    const int center = renderer->pixelAt(w / 2, h / 2);
    std::printf("center 0x%08X\n", static_cast<unsigned>(center));
    // Формула W3C: 50% зелёного поверх красного -> примерно (0.5, 0.5, 0).
    check(nearColor(center, 128, 128, 0, 6), "two-layer normal composite matches preview blend");

    // Кадр не изменился: второй вызов не должен перерисовывать и трогать CPU.
    const uint64_t redrawsBefore = renderer->stats().redraws;
    check(!renderer->render(false, error), "clean frame is not redrawn");
    check(renderer->stats().redraws == redrawsBefore, "no extra redraw when nothing changed");

    // ---- Камера и фон не пересобирают композит холста (плавность на большом холсте) ----
    // Панорамирование, зум, поворот и смена фона меняют только финальный проход: слои,
    // группы и калька остаются в готовом композите. На холсте 4800x7000 с 79 слоями это
    // разница между пересборкой стека и одним полноэкранным треугольником.
    const uint64_t canvasRebuildsBefore = renderer->stats().fullRedraws + renderer->stats().partialRedraws;
    const uint64_t presentOnlyBefore = renderer->stats().presentOnlyFrames;

    vt::core::CameraState panned;
    panned.panX = 8.0f;
    panned.panY = -6.0f;
    panned.rotationDeg = 15.0f;
    renderer->setCamera(panned);
    check(renderer->render(false, error), std::string("camera-only frame: " + error).c_str());
    check(renderer->stats().presentOnlyFrames == presentOnlyBefore + 1, "camera move is present-only");
    check(renderer->stats().compositedLayers == 0, "camera move does not composite layers");
    check(renderer->stats().lastPresentOnly, "camera frame is flagged present-only");
    check(renderer->stats().fullRedraws + renderer->stats().partialRedraws == canvasRebuildsBefore,
          "camera move does not rebuild the canvas");

    vt::core::CameraState zoomed = panned;
    zoomed.zoom = 2.0f;
    renderer->setCamera(zoomed);
    check(renderer->render(false, error), std::string("zoom frame: " + error).c_str());
    check(renderer->stats().presentOnlyFrames == presentOnlyBefore + 2, "wheel zoom is present-only");

    renderer->setBackground(0.9f, 0.9f, 0.9f, 1.0f);
    check(renderer->render(false, error), std::string("background frame: " + error).c_str());
    check(renderer->stats().presentOnlyFrames == presentOnlyBefore + 3, "background change is present-only");
    renderer->setBackground(1.0f, 1.0f, 1.0f, 1.0f);

    // Камера вернулась: композит пережил кадры «только вывод» и не испорчен.
    renderer->setCamera(vt::core::CameraState{});
    check(renderer->render(false, error), std::string("camera reset frame: " + error).c_str());
    check(nearColor(renderer->pixelAt(w / 2, h / 2), 128, 128, 0, 6),
          "composite survives camera-only frames");

    // Правка слоя по-прежнему требует настоящей пересборки стека.
    check(renderer->paintDab(2, 48.0f, 36.0f, 4.0f, 0.8f, 0.0f, 0.0f, 1.0f, 1.0f, false, false, error),
          "paint dab after camera moves");
    check(renderer->render(false, error), std::string("layer frame: " + error).c_str());
    check(!renderer->stats().lastPresentOnly, "layer change is not present-only");
    check(renderer->stats().compositedLayers == 2, "layer change composites the stack");

    // Кисть по слою 2 (синий мазок), затем читаем слой обратно.
    check(renderer->paintDab(2, 16.0f, 12.0f, 6.0f, 0.7f, 0.0f, 0.0f, 1.0f, 1.0f, false, false, error), "paint dab");
    std::vector<uint8_t> layer;
    int lw = 0, lh = 0;
    const uint64_t layerReadbacksBefore = renderer->stats().layerReadbacks;
    check(renderer->readLayer(2, layer, lw, lh, error), "read layer 2");
    check(renderer->stats().layerReadbacks == layerReadbacksBefore + 1,
          "layer snapshot is counted separately from frame readback");
    check(lw == w && lh == h, "layer 2 size");
    const size_t dabIndex = (static_cast<size_t>(12) * w + 16) * 4;
    check(layer[dabIndex + 2] > 200, "brush deposits blue on the active layer");
    const size_t cleanIndex = (static_cast<size_t>(40) * w + 56) * 4;
    check(layer[cleanIndex + 1] > 100 && layer[cleanIndex + 2] == 0, "paint stays inside the dab");

    // Ластик стирает мазок: альфа в центре пятна падает.
    check(renderer->paintDab(2, 16.0f, 12.0f, 6.0f, 0.7f, 0.0f, 0.0f, 0.0f, 1.0f, true, false, error), "erase dab");
    check(renderer->readLayer(2, layer, lw, lh, error), "read layer 2 after erase");
    check(layer[dabIndex + 3] < 40, "eraser lowers alpha");

    // Калька: пустая сцена + кадр кальки; цвет подмешивается под слои.
    renderer->clearLayers();
    renderer->setScene({});
    const std::vector<uint8_t> onionFrame = solid(w, h, 0, 0, 255, 255);
    check(renderer->uploadOnion(0, w, h, onionFrame.data(), static_cast<size_t>(w) * 4, error), "upload onion");
    vt::d3d11::OnionLayer previous;
    previous.active = true;
    previous.alpha = 1.0f;
    previous.tint[0] = 1.0f;
    previous.tint[1] = 1.0f;
    previous.tint[2] = 1.0f;
    renderer->setOnionParams(previous, vt::d3d11::OnionLayer{});
    check(renderer->render(false, error), "onion frame render");
    check(renderer->stats().onionLayers == 1, "onion layer drawn");
    const int onionPixel = renderer->pixelAt(w / 2, h / 2);
    std::printf("onion center 0x%08X\n", static_cast<unsigned>(onionPixel));
    // Тинт обесцвечивает синий кадр: проверяем, что пиксель не остался фоном.
    const int onionSum = ((onionPixel >> 16) & 0xFF) + ((onionPixel >> 8) & 0xFF) + (onionPixel & 0xFF);
    check(onionSum > 120, "onion visible on empty canvas");

    // Вне места холста — рабочее поле вьюпорта, а не бумага и не содержимое слоёв.
    const int outside = renderer->pixelAt(1, 1);
    const int outsideSum = ((outside >> 16) & 0xFF) + ((outside >> 8) & 0xFF) + (outside & 0xFF);
    check(outsideSum < 120, "outside canvas is the viewport background");
    // Внутри холста прозрачные места показывают бумагу.
    const int paper = renderer->pixelAt(w / 2, h / 2);
    check(paper != outside, "canvas paper differs from the viewport background");

    // Расширенная калька: несколько кадров до/после, затухание и проход только по
    // прямоугольнику содержимого (пустые поля холста не шейдерятся).
    renderer->setOnionParams(vt::d3d11::OnionLayer{}, vt::d3d11::OnionLayer{});
    renderer->clearOnion();
    // Базовая линия без кальки: к ней сравниваем пиксели после расширенной кальки.
    check(renderer->render(false, error), "no-onion baseline render");
    const int baselineCenter = renderer->pixelAt(32, 24);
    const int baselineCorner = renderer->pixelAt(6, 6);
    {
        // Кадр с синим квадратом только в 40..52 x 28..40: остальное прозрачно.
        std::vector<uint8_t> patch(static_cast<size_t>(w) * h * 4, 0);
        for (int y = 28; y < 40; ++y) {
            for (int x = 40; x < 52; ++x) {
                const size_t o = (static_cast<size_t>(y) * w + x) * 4;
                patch[o + 2] = 255;
                patch[o + 3] = 255;
            }
        }
        check(renderer->uploadOnion(0, w, h, patch.data(), static_cast<size_t>(w) * 4, error), "upload onion slot 0");
        check(renderer->uploadOnion(1, w, h, patch.data(), static_cast<size_t>(w) * 4, error), "upload onion slot 1");
        const std::vector<vt::core::OnionSlot> slots = vt::core::onionSlots(2, 0, 0.6f, 0.5f);
        check(slots.size() == 2, "onion slots laid out");
        for (const vt::core::OnionSlot& slot : slots) {
            vt::d3d11::OnionLayer layer;
            layer.active = true;
            layer.alpha = slot.alpha;
            layer.tint[0] = 0.88f;   // тёплый красный, как у предыдущих кадров
            layer.tint[1] = 0.34f;
            layer.tint[2] = 0.24f;
            renderer->setOnionSlot(slot.slot, layer);
        }
        check(renderer->render(false, error), "extended onion frame render");
        check(renderer->stats().onionLayers == 2, "both onion slots drawn");
        const int inside = renderer->pixelAt(46, 34);
        const int outsideContent = renderer->pixelAt(56, 44);
        const int outsideCanvas = renderer->pixelAt(6, 6);
        std::printf("onion inside 0x%08X empty-canvas 0x%08X outside-canvas 0x%08X\n",
                    static_cast<unsigned>(inside), static_cast<unsigned>(outsideContent),
                    static_cast<unsigned>(outsideCanvas));
        check(inside != baselineCenter, "onion is drawn where the frame has content");
        check(outsideContent == baselineCenter, "empty canvas inside the frame is left alone");
        check(outsideCanvas == baselineCorner, "onion never leaves the canvas");

        // Ближний кадр ярче дальнего: затухание по удалённости.
        check(slots[0].alpha > slots[1].alpha, "onion alpha falls off with distance");
        for (const vt::core::OnionSlot& slot : slots) renderer->setOnionSlot(slot.slot, vt::d3d11::OnionLayer{});
        renderer->clearOnion();
    }

    // Клиппинг слоя: виден только там, где у основания (слоя ниже) есть альфа.
    renderer->clearOnion();
    renderer->setOnionParams(vt::d3d11::OnionLayer{}, vt::d3d11::OnionLayer{});
    renderer->clearLayers();
    {
        // Основание: непрозрачный чёрный квадрат 8..24, всё остальное прозрачно.
        std::vector<uint8_t> basePixels(static_cast<size_t>(w) * h * 4, 0);
        for (int y = 8; y < 24; ++y) {
            for (int x = 8; x < 24; ++x) {
                basePixels[(static_cast<size_t>(y) * w + x) * 4 + 3] = 255;
            }
        }
        check(renderer->uploadLayer(10, w, h, basePixels.data(), static_cast<size_t>(w) * 4, error),
              "upload clip base");
        const std::vector<uint8_t> redFull = solid(w, h, 255, 0, 0, 255);
        check(renderer->uploadLayer(11, w, h, redFull.data(), static_cast<size_t>(w) * 4, error),
              "upload clipped layer");

        SceneItem base;
        base.layerId = 10;
        base.width = static_cast<float>(w);
        base.height = static_cast<float>(h);
        SceneItem clipped;
        clipped.layerId = 11;
        clipped.width = static_cast<float>(w);
        clipped.height = static_cast<float>(h);
        clipped.clipLayerId = 10;

        renderer->setScene({base, clipped});
        check(renderer->render(false, error), std::string("clip frame: " + error).c_str());
        check(renderer->stats().compositedLayers == 2, "clip base and clipped layer composited");
        const int clippedInside = renderer->pixelAt(16, 16);      // внутри блока основания
        const int clippedOutside = renderer->pixelAt(48, 20);     // внутри холста, вне блока
        std::printf("clip inside 0x%08X outside 0x%08X\n", static_cast<unsigned>(clippedInside),
                    static_cast<unsigned>(clippedOutside));
        check(nearColor(clippedInside, 255, 0, 0, 8), "clipped layer paints inside the base alpha");
        check(nearColor(clippedOutside, 255, 255, 255, 8), "clipped layer is masked out by the base alpha");

        // Непрозрачность основания входит в маску клиппинга.
        clipped.clipOpacity = 0.5f;
        renderer->setScene({base, clipped});
        check(renderer->render(false, error), std::string("clip opacity frame: " + error).c_str());
        const int halfMasked = renderer->pixelAt(16, 16);
        std::printf("clip half 0x%08X\n", static_cast<unsigned>(halfMasked));
        check(nearColor(halfMasked, 128, 0, 0, 10), "clip opacity scales the base alpha mask");

        // Клиппинг без основания не рисуется вовсе — содержимое не «разливается» по холсту.
        clipped.clipLayerId = 999;
        renderer->setScene({base, clipped});
        check(renderer->render(false, error), std::string("clip orphan frame: " + error).c_str());
        check(renderer->stats().skippedLayers >= 1, "clipped layer without base is skipped");
        check(nearColor(renderer->pixelAt(16, 16), 0, 0, 0, 8), "orphan clip leaves the opaque base untouched");
    }

    // Группы: изолированная группа применяет непрозрачность к общему результату,
    // обычная папка рисуется плоско и не тратит буферы.
    renderer->clearLayers();
    {
        const std::vector<uint8_t> redFull = solid(w, h, 255, 0, 0, 255);
        check(renderer->uploadLayer(20, w, h, redFull.data(), static_cast<size_t>(w) * 4, error), "upload group layer 20");
        check(renderer->uploadLayer(21, w, h, redFull.data(), static_cast<size_t>(w) * 4, error), "upload group layer 21");

        SceneItem begin;
        begin.op = vt::core::SceneOp::BeginGroup;
        begin.opacity = 0.5f;
        SceneItem end;
        end.op = vt::core::SceneOp::EndGroup;

        SceneItem left;    // 0..40 по x
        left.layerId = 20;
        left.x = 0.0f;
        left.width = 40.0f;
        left.height = static_cast<float>(h);
        SceneItem right;   // 24..64 по x
        right.layerId = 21;
        right.x = 24.0f;
        right.width = 40.0f;
        right.height = static_cast<float>(h);

        renderer->setScene({begin, left, right, end});
        check(renderer->render(false, error), std::string("group opacity frame: " + error).c_str());
        check(renderer->stats().groupBuffers == 1, "opacity group uses its own buffer");
        check(renderer->stats().flatGroups == 0, "opacity group is not flat");
        const int single = renderer->pixelAt(10, 24);    // только левый слой
        const int overlap = renderer->pixelAt(32, 24);   // оба слоя
        std::printf("group single 0x%08X overlap 0x%08X\n", static_cast<unsigned>(single),
                    static_cast<unsigned>(overlap));
        check(nearColor(single, 255, 128, 128, 8), "group opacity applies to the merged result");
        check(nearColor(overlap, 255, 128, 128, 8), "overlap is not double-dimmed (group is isolated)");

        // Папка без непрозрачности и режима — плоский проход без буфера.
        begin.opacity = 1.0f;
        renderer->setScene({begin, left, right, end});
        check(renderer->render(false, error), std::string("flat group frame: " + error).c_str());
        std::printf("flat groups %d buffers %d\n", renderer->stats().flatGroups,
                    renderer->stats().groupBuffers);
        check(renderer->stats().flatGroups == 1 && renderer->stats().groupBuffers == 0,
              "plain group draws flat without a buffer");
        std::printf("flat pixel 0x%08X\n", static_cast<unsigned>(renderer->pixelAt(32, 24)));
        check(nearColor(renderer->pixelAt(32, 24), 255, 0, 0, 8), "flat group keeps layer colors");
    }

    // Маска группы: группа-маска не накладывается, следующая группа под маской
    // умножается на её альфу (kMaskInvert — на 1 - альфа).
    renderer->clearLayers();
    {
        std::vector<uint8_t> square(static_cast<size_t>(w) * h * 4, 0);
        for (int y = 8; y < 24; ++y) {
            for (int x = 8; x < 24; ++x) {
                const size_t o = (static_cast<size_t>(y) * w + x) * 4;
                square[o] = square[o + 1] = square[o + 2] = square[o + 3] = 255;
            }
        }
        check(renderer->uploadLayer(30, w, h, square.data(), static_cast<size_t>(w) * 4, error), "upload mask layer");
        const std::vector<uint8_t> blueFull = solid(w, h, 0, 0, 255, 255);
        check(renderer->uploadLayer(31, w, h, blueFull.data(), static_cast<size_t>(w) * 4, error), "upload masked layer");

        SceneItem maskBegin;
        maskBegin.op = vt::core::SceneOp::BeginGroup;
        maskBegin.flags = vt::core::maskpolicy::kMaskSrc;
        SceneItem maskedBegin;
        maskedBegin.op = vt::core::SceneOp::BeginGroup;
        maskedBegin.flags = vt::core::maskpolicy::kMasked;
        SceneItem end;
        end.op = vt::core::SceneOp::EndGroup;

        SceneItem maskLayer;
        maskLayer.layerId = 30;
        maskLayer.width = static_cast<float>(w);
        maskLayer.height = static_cast<float>(h);
        SceneItem fill;
        fill.layerId = 31;
        fill.width = static_cast<float>(w);
        fill.height = static_cast<float>(h);

        renderer->setScene({maskBegin, maskLayer, end, maskedBegin, fill, end});
        check(renderer->render(false, error), std::string("mask frame: " + error).c_str());
        check(renderer->stats().groupBuffers == 2, "mask and masked groups both use buffers");
        const int maskedIn = renderer->pixelAt(16, 16);
        const int maskedOut = renderer->pixelAt(48, 40);
        std::printf("mask in 0x%08X out 0x%08X buffers %d\n", static_cast<unsigned>(maskedIn),
                    static_cast<unsigned>(maskedOut), renderer->stats().groupBuffers);
        check(nearColor(maskedIn, 0, 0, 255, 8), "masked group is visible inside the mask alpha");
        check(nearColor(maskedOut, 255, 255, 255, 8), "masked group is cut by the mask alpha");

        // Инверсия маски: содержимое остаётся вне маски.
        maskedBegin.flags = vt::core::maskpolicy::kMasked | vt::core::maskpolicy::kMaskInvert;
        renderer->setScene({maskBegin, maskLayer, end, maskedBegin, fill, end});
        check(renderer->render(false, error), std::string("inverted mask frame: " + error).c_str());
        const int invIn = renderer->pixelAt(16, 16);
        const int invOut = renderer->pixelAt(48, 40);
        std::printf("inverted mask in 0x%08X out 0x%08X\n", static_cast<unsigned>(invIn),
                    static_cast<unsigned>(invOut));
        check(nearColor(invIn, 255, 255, 255, 8), "inverted mask hides the group inside the mask");
        check(nearColor(invOut, 0, 0, 255, 8), "inverted mask keeps the group outside the mask");

        // Маска без группы под маской не накладывается вовсе.
        renderer->setScene({maskBegin, maskLayer, end});
        check(renderer->render(false, error), std::string("orphan mask frame: " + error).c_str());
        std::printf("orphan mask pixel 0x%08X groups %d\n", static_cast<unsigned>(renderer->pixelAt(16, 16)),
                    renderer->stats().groupBuffers);
        check(nearColor(renderer->pixelAt(16, 16), 255, 255, 255, 8), "mask-only group does not composite");
    }

    // Пакетный оттиск: один instanced draw call на пачку штампов даёт ровно тот же
    // результат, что и последовательность одиночных оттисков.
    {
        // Тест самодостаточен: свой слой и свой размер, предыдущие секции его не касаются.
        renderer->clearLayers();
        renderer->setScene({});
        const int cube = 64, cubeHeight = 48;
        check(renderer->resize(cube, cubeHeight, error), "batch: resize");
        renderer->setCanvas(cube, cubeHeight);
        const std::vector<uint8_t> blank(static_cast<size_t>(cube) * cubeHeight * 4, 0);
        check(renderer->uploadLayer(21, cube, cubeHeight, blank.data(), static_cast<size_t>(cube) * 4, error),
              "batch: upload layer");
        std::vector<uint8_t> before;
        int bwidth = 0, bheight = 0;
        check(renderer->readLayer(21, before, bwidth, bheight, error), "batch: read layer before");

        check(renderer->paintDabShaped(21, 16.0f, 12.0f, 6.0f, 1.0f, 0.7f, 0.0f, 0.0f, 1.0f, 1.0f, false, false,
                                       error), "batch: single dab");
        std::vector<uint8_t> single;
        int sw = 0, sh = 0;
        check(renderer->readLayer(21, single, sw, sh, error), "batch: read single");
        check(renderer->uploadLayer(21, bwidth, bheight, before.data(), static_cast<size_t>(bwidth) * 4, error),
              "batch: restore layer");

        vt::d3d11::RendererD3D11::DabInstance dab{};
        dab.center[0] = 16.0f; dab.center[1] = 12.0f; dab.radius = 6.0f; dab.alpha = 1.0f;
        dab.color[0] = 0.0f; dab.color[1] = 0.0f; dab.color[2] = 1.0f;
        dab.hardness = 0.7f; dab.verticalScale = 1.0f;
        const uint64_t batchesBefore = renderer->stats().dabBatches;
        check(renderer->paintDabBatch(21, &dab, 1, false, false, error), "batch: paint single instance");
        check(renderer->stats().dabBatches == batchesBefore + 1, "batch: one draw call for the batch");
        std::vector<uint8_t> batched;
        int bw2 = 0, bh2 = 0;
        check(renderer->readLayer(21, batched, bw2, bh2, error), "batch: read batched");
        check(single.size() == batched.size(), "batch: same layer size");
        size_t differing = 0;
        int maxDelta = 0;
        for (size_t i = 0; i < single.size(); ++i) {
            if (single[i] != batched[i]) {
                ++differing;
                const int delta = std::abs(static_cast<int>(single[i]) - static_cast<int>(batched[i]));
                if (delta > maxDelta) maxDelta = delta;
            }
        }
        std::printf("batched vs single dab: %zu differing bytes, max delta %d\n", differing, maxDelta);
        // Внутренняя область пятна совпадает точно; на сглаженной кромке растеризатор может
        // сэмплировать на доли пикселя иначе (у одиночного оттиска сдвинутый viewport).
        check(differing * 100 < single.size(), "batched dab matches the single-dab result");
        check(maxDelta <= 32, "batched dab edge difference stays small");
        const size_t singleCenter = (static_cast<size_t>(12) * bwidth + 16) * 4;
        std::printf("single center rgba %u %u %u %u / batched %u %u %u %u\n",
                    single[singleCenter], single[singleCenter + 1], single[singleCenter + 2], single[singleCenter + 3],
                    batched[singleCenter], batched[singleCenter + 1], batched[singleCenter + 2], batched[singleCenter + 3]);
        check(batched[singleCenter + 3] > 200, "batched dab is opaque at the centre");

        // Пачка из трёх оттисков — один draw call и три инстанса.
        check(renderer->uploadLayer(21, bwidth, bheight, before.data(), static_cast<size_t>(bwidth) * 4, error),
              "batch: restore layer for multi");
        vt::d3d11::RendererD3D11::DabInstance many[3] = {dab, dab, dab};
        many[0].center[0] = 10.0f;
        many[1].center[0] = 22.0f;
        many[2].center[0] = 34.0f;
        const uint64_t multiBatches = renderer->stats().dabBatches;
        const uint64_t multiInstances = renderer->stats().dabInstances;
        check(renderer->paintDabBatch(21, many, 3, false, false, error), "batch: three instances");
        check(renderer->stats().dabBatches == multiBatches + 1, "batch: three instances in one draw call");
        check(renderer->stats().dabInstances == multiInstances + 3, "batch: instance counter");
        std::vector<uint8_t> multi;
        int mw = 0, mh = 0;
        check(renderer->readLayer(21, multi, mw, mh, error), "batch: read multi");
        const size_t firstDab = (static_cast<size_t>(12) * cube + 10) * 4;
        const size_t middleDab = (static_cast<size_t>(12) * cube + 22) * 4;
        const size_t thirdDab = (static_cast<size_t>(12) * cube + 34) * 4;
        std::printf("multi alpha: %u %u %u\n", multi[firstDab + 3], multi[middleDab + 3], multi[thirdDab + 3]);
        check(multi[firstDab + 3] > 200, "batch: first instance painted");
        check(multi[middleDab + 3] > 200, "batch: middle instance painted");
        check(multi[thirdDab + 3] > 200, "batch: third instance painted");
    }

    // Кэш композита в аккумуляторах холста: мазок пересобирает только затронутую область,
    // а пиксели вне неё берутся из композита прошлого кадра; смена сцены — полная пересборка.
    {
        renderer->clearLayers();
        renderer->clearOnion();
        renderer->setOnionParams(vt::d3d11::OnionLayer{}, vt::d3d11::OnionLayer{});
        const int cw = 64, ch = 48;
        check(renderer->resize(cw, ch, error), "cache: resize");
        renderer->setCanvas(cw, ch);
        renderer->setCamera(vt::core::CameraState{});       // зум 1: холст ровно в вьюпорте
        renderer->setBackground(0.0f, 0.0f, 0.0f, 1.0f);   // фон не влияет: бумага непрозрачна
        std::vector<uint8_t> white(static_cast<size_t>(cw) * ch * 4, 255);      // непрозрачная бумага
        std::vector<uint8_t> blank(static_cast<size_t>(cw) * ch * 4, 0);        // пустой активный слой
        check(renderer->uploadLayer(31, cw, ch, white.data(), static_cast<size_t>(cw) * 4, error), "cache: paper");
        check(renderer->uploadLayer(32, cw, ch, blank.data(), static_cast<size_t>(cw) * 4, error), "cache: empty layer");

        SceneItem paper;
        paper.layerId = 31;
        paper.width = static_cast<float>(cw);
        paper.height = static_cast<float>(ch);
        SceneItem active;
        active.layerId = 32;
        active.width = static_cast<float>(cw);
        active.height = static_cast<float>(ch);
        renderer->setScene({paper, active});
        // Первый кадр после смены сцены заведомо полный: дальше проверяем именно частичную пересборку.
        check(renderer->render(true, error), std::string("cache: first frame: " + error).c_str());
        check(!renderer->stats().lastRedrawPartial, "cache: first frame is a full redraw");
        check(nearColor(renderer->pixelAt(50, 40), 255, 255, 255, 4), "cache: paper visible");

        check(renderer->paintDab(32, 20.0f, 20.0f, 4.0f, 1.0f, 0.0f, 0.0f, 1.0f, 1.0f, false, false, error),
              "cache: dab on the active layer");
        const uint64_t partialBefore = renderer->stats().partialRedraws;
        check(renderer->render(false, error), std::string("cache: dab frame: " + error).c_str());
        check(renderer->stats().partialRedraws == partialBefore + 1, "cache: dab uses a partial redraw");
        check(renderer->stats().lastRedrawPartial, "cache: dab frame is partial");
        std::printf("cache diag: partial=%d area=%d full=%llu partial_count=%llu\n",
                    renderer->stats().lastRedrawPartial ? 1 : 0, renderer->stats().lastRegionArea,
                    static_cast<unsigned long long>(renderer->stats().fullRedraws),
                    static_cast<unsigned long long>(renderer->stats().partialRedraws));
        check(renderer->stats().lastRegionArea > 0 && renderer->stats().lastRegionArea < cw * ch,
              "cache: partial region is smaller than the canvas");
        check(nearColor(renderer->pixelAt(20, 20), 0, 0, 255, 48), "cache: dab is composited");
        check(nearColor(renderer->pixelAt(52, 42), 255, 255, 255, 4),
              "cache: pixels outside the region keep the previous composite");

        // Смена сцены (скрыли активный слой) — структура изменилась, кадр полный.
        renderer->setScene({paper});
        const uint64_t fullBefore = renderer->stats().fullRedraws;
        check(renderer->render(false, error), std::string("cache: scene change: " + error).c_str());
        check(renderer->stats().fullRedraws == fullBefore + 1, "cache: scene change is a full redraw");
        check(nearColor(renderer->pixelAt(20, 20), 255, 255, 255, 4), "cache: hidden layer leaves the composite");
    }

    // Onion sprites do not change when painting the active cel. Their full-canvas composite
    // must be reused across partial dab redraws instead of clearing/replaying every slot.
    {
        renderer->clearLayers();
        renderer->clearOnion();
        const int cw = 64, ch = 48;
        check(renderer->resize(cw, ch, error), "onion cache: resize");
        renderer->setCanvas(cw, ch);
        const auto paper = solid(cw, ch, 255, 255, 255, 255);
        const std::vector<uint8_t> blank(static_cast<size_t>(cw) * ch * 4, 0);
        check(renderer->uploadLayer(61, cw, ch, paper.data(), static_cast<size_t>(cw) * 4, error), "onion cache: paper");
        check(renderer->uploadLayer(62, cw, ch, blank.data(), static_cast<size_t>(cw) * 4, error), "onion cache: active");
        SceneItem paperItem; paperItem.layerId = 61; paperItem.width = cw; paperItem.height = ch;
        SceneItem activeItem; activeItem.layerId = 62; activeItem.width = cw; activeItem.height = ch;
        renderer->setScene({paperItem, activeItem});
        check(renderer->render(true, error), "onion cache: initial render");
        const auto onionPixels = solid(cw, ch, 0, 0, 255, 255);
        check(renderer->uploadOnion(0, cw, ch, onionPixels.data(), static_cast<size_t>(cw) * 4, error),
              "onion cache: upload");
        vt::d3d11::OnionLayer onion; onion.active = true; onion.alpha = 0.4f;
        onion.tint[0] = 1.0f; onion.tint[1] = 0.2f; onion.tint[2] = 0.2f;
        renderer->setOnionSlot(0, onion);
        check(renderer->render(false, error), "onion cache: composite");
        const uint64_t composites = renderer->stats().onionComposites;
        check(renderer->stats().onionLayers == 1, "onion cache: one slot composited");
        check(renderer->paintDab(62, 20, 20, 4, 0.8f, 0, 0, 1, 1, false, false, error),
              "onion cache: paint active cel");
        check(renderer->render(false, error), "onion cache: render stroke");
        check(renderer->stats().onionComposites == composites,
              "onion cache: stroke reuses cached overlay (no full-canvas clear/replay)");
        renderer->setOnionSlot(0, vt::d3d11::OnionLayer{});
        check(renderer->render(false, error), "onion cache: disable slot");
        check(renderer->stats().onionComposites == composites + 1, "onion cache: slot change rebuilds once");
        check(renderer->stats().onionLayers == 0, "onion cache: disabled slot is cleared from output");
    }

    // Большой холст: стоимость мазка определяется областью правки, а не площадью холста.
    // Холст 2400x1600 в 1250 раз больше смоук-холста 64x48; область пересборки при мазке
    // обязана остаться размером с оттиск, иначе на 4800x7000 плавность рисования недостижима.
    {
        renderer->clearLayers();
        const int cw = 2400, ch = 1600;
        check(renderer->resize(cw, ch, error), std::string("large: resize: " + error).c_str());
        renderer->setCanvas(cw, ch);
        renderer->setCamera(vt::core::CameraState{});
        const std::vector<uint8_t> paper(static_cast<size_t>(cw) * ch * 4, 255);
        const std::vector<uint8_t> blank(static_cast<size_t>(cw) * ch * 4, 0);
        check(renderer->uploadLayer(51, cw, ch, paper.data(), static_cast<size_t>(cw) * 4, error), "large: paper");
        check(renderer->uploadLayer(52, cw, ch, blank.data(), static_cast<size_t>(cw) * 4, error),
              "large: active layer");
        SceneItem paperItem;
        paperItem.layerId = 51;
        paperItem.width = static_cast<float>(cw);
        paperItem.height = static_cast<float>(ch);
        SceneItem activeItem;
        activeItem.layerId = 52;
        activeItem.width = static_cast<float>(cw);
        activeItem.height = static_cast<float>(ch);
        renderer->setScene({paperItem, activeItem});
        check(renderer->render(true, error), std::string("large: first frame: " + error).c_str());
        check(!renderer->stats().lastRedrawPartial, "large: first frame is full");

        check(renderer->paintDab(52, 1200.0f, 800.0f, 8.0f, 0.8f, 0.0f, 0.0f, 1.0f, 1.0f, false, false, error),
              "large: dab in the middle");
        const uint64_t partialBefore = renderer->stats().partialRedraws;
        check(renderer->render(false, error), std::string("large: dab frame: " + error).c_str());
        check(renderer->stats().partialRedraws == partialBefore + 1, "large: dab uses a partial redraw");
        check(renderer->stats().lastRedrawPartial, "large: dab frame is partial");
        // Оттиск radius 8 с запасом: область измеряется сотнями пикселей, а не 3.8 млн холста.
        check(renderer->stats().lastRegionArea > 0 && renderer->stats().lastRegionArea < 4096,
              "large: redraw region stays the size of the dab");
        check(renderer->stats().lastRegionArea < cw * ch / 100, "large: region is orders below the canvas area");
        check(nearColor(renderer->pixelAt(1200, 800), 0, 0, 255, 48), "large: dab is composited");
        check(nearColor(renderer->pixelAt(200, 200), 255, 255, 255, 4), "large: rest of the canvas is untouched");
        renderer->clearOnion();
        check(renderer->resize(64, 48, error), std::string("large: restore viewport: " + error).c_str());
    }

    // Слой со смещением: грязный прямоугольник DirtyTracker живёт в координатах СЛОЯ,
    // поэтому область пересборки обязана переноситься в координаты холста — иначе мазок
    // пересоберёт пустое место, а кадр не изменится (это ловил psdComposeSmoke).
    {
        renderer->clearLayers();
        const int cw = 64, ch = 48;
        renderer->setCanvas(cw, ch);
        renderer->setCamera(vt::core::CameraState{});
        const std::vector<uint8_t> paper(cw * ch * 4, 255);
        const int lw = 24, lh = 18;
        const std::vector<uint8_t> blankLayer(static_cast<size_t>(lw) * lh * 4, 0);
        check(renderer->uploadLayer(41, cw, ch, paper.data(), static_cast<size_t>(cw) * 4, error), "offset: paper");
        check(renderer->uploadLayer(42, lw, lh, blankLayer.data(), static_cast<size_t>(lw) * 4, error),
              "offset: small layer");

        SceneItem paperItem;
        paperItem.layerId = 41;
        paperItem.width = static_cast<float>(cw);
        paperItem.height = static_cast<float>(ch);
        SceneItem offsetLayer;   // не "small": в Windows это макрос (char)
        offsetLayer.layerId = 42;
        offsetLayer.x = 20.0f;
        offsetLayer.y = 14.0f;
        offsetLayer.width = static_cast<float>(lw);
        offsetLayer.height = static_cast<float>(lh);
        renderer->setScene({paperItem, offsetLayer});
        check(renderer->render(true, error), std::string("offset: full frame: " + error).c_str());

        check(renderer->paintDab(42, 12.0f, 9.0f, 4.0f, 1.0f, 0.0f, 0.0f, 1.0f, 1.0f, false, false, error),
              "offset: dab in layer coordinates");
        const uint64_t partialBefore = renderer->stats().partialRedraws;
        check(renderer->render(false, error), std::string("offset: dab frame: " + error).c_str());
        check(renderer->stats().partialRedraws == partialBefore + 1, "offset: dab uses a partial redraw");
        // Центр слоя (12,9) при смещении (20,14) — это пиксель холста (32,23).
        check(nearColor(renderer->pixelAt(32, 23), 0, 0, 255, 48), "offset: dab lands at the layer offset");
        check(nearColor(renderer->pixelAt(56, 44), 255, 255, 255, 4), "offset: outside the layer stays paper");
    }

    if (failures != 0) {
        std::fprintf(stderr, "%d check(s) failed\n", failures);
        return 1;
    }
    std::printf("D3D11 renderer smoke passed\n");
    return 0;
}
