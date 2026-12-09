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

    // Кисть по слою 2 (синий мазок), затем читаем слой обратно.
    check(renderer->paintDab(2, 16.0f, 12.0f, 6.0f, 0.7f, 0.0f, 0.0f, 1.0f, 1.0f, false, false, error), "paint dab");
    std::vector<uint8_t> layer;
    int lw = 0, lh = 0;
    check(renderer->readLayer(2, layer, lw, lh, error), "read layer 2");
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

    if (failures != 0) {
        std::fprintf(stderr, "%d check(s) failed\n", failures);
        return 1;
    }
    std::printf("D3D11 renderer smoke passed\n");
    return 0;
}
