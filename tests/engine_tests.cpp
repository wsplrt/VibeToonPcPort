// VibeToon — автотесты ядра без OpenGL: режимы наложения, слои, маски,
// таймлайн, калька, кисти и заливка.
#include <cmath>
#include <cstdio>
#include <string>
#include <vector>

#include "model/Document.hpp"
#include "model/Painter.hpp"

namespace {

int g_failures = 0;
int g_checks = 0;

void expectTrue(bool condition, const std::string& what) {
    ++g_checks;
    if (!condition) {
        ++g_failures;
        std::printf("  ПРОВАЛ: %s\n", what.c_str());
    }
}

void expectNear(float actual, float expected, float epsilon, const std::string& what) {
    ++g_checks;
    if (std::fabs(actual - expected) > epsilon) {
        ++g_failures;
        std::printf("  ПРОВАЛ: %s (ожидали %.4f, получили %.4f)\n", what.c_str(), expected, actual);
    }
}

void testBlendModes() {
    std::printf("режимы наложения\n");
    float backdrop[3] = {0.5f, 0.5f, 0.5f};
    float source[3] = {0.5f, 0.5f, 0.5f};
    float out[3] = {0, 0, 0};

    blendRGB(BM_Multiply, backdrop, source, out);
    expectNear(out[0], 0.25f, 0.001f, "Multiply 0.5 x 0.5 = 0.25");

    blendRGB(BM_Screen, backdrop, source, out);
    expectNear(out[0], 0.75f, 0.001f, "Screen 0.5 над 0.5 = 0.75");

    float black[3] = {0.0f, 0.0f, 0.0f};
    float white[3] = {1.0f, 1.0f, 1.0f};
    blendRGB(BM_Normal, black, source, out);
    expectNear(out[0], 0.5f, 0.001f, "Normal возвращает источник");

    float a[3] = {0.2f, 0.4f, 0.6f};
    blendRGB(BM_Difference, backdrop, a, out);
    expectNear(out[0], 0.3f, 0.001f, "Difference |0.5-0.2| = 0.3");

    expectTrue(std::string(blendName(BM_Multiply)).find("Multiply") != std::string::npos,
               "у режима Multiply есть имя");
}

void testLayerCompositing() {
    std::printf("композитинг слоёв\n");
    vibetoon::Document document(4, 4, 1);
    document.layers().front().Fill(vibetoon::Color::Rgb(255, 0, 0, 255));
    document.addLayer("верхний");
    document.activeLayer()->Fill(vibetoon::Color::Rgb(0, 0, 255, 255));
    document.activeLayer()->opacity = 0.5f;

    std::vector<uint8_t> out;
    vibetoon::CompositeOptions options;
    document.composite(out, options);

    expectTrue(out.size() == 4 * 4 * 4, "буфер композита нужного размера");
    expectTrue(std::abs(static_cast<int>(out[0]) - 128) <= 2, "красный канал смешан 50/50");
    expectTrue(std::abs(static_cast<int>(out[2]) - 128) <= 2, "синий канал смешан 50/50");
    expectTrue(out[3] == 255, "альфа сведённого кадра непрозрачна");

    // Скрытый слой не участвует.
    document.activeLayer()->visible = false;
    document.composite(out, options);
    expectTrue(out[0] == 255 && out[2] == 0, "скрытый слой не влияет на результат");
}

void testMasks() {
    std::printf("маски слоёв\n");
    vibetoon::Document document(2, 2, 1);
    document.layers().front().Fill(vibetoon::Color::Rgb(0, 255, 0, 255));
    vibetoon::Layer& layer = document.layers().front();

    layer.AddMask(false);  // маска скрывает всё
    std::vector<uint8_t> out;
    document.composite(out, vibetoon::CompositeOptions{});
    expectTrue(out[3] == 0, "маска «скрыть всё» убирает слой");

    layer.mask[0] = 255;
    document.composite(out, vibetoon::CompositeOptions{});
    expectTrue(out[3] == 255 && out[0] == 0 && out[1] == 255, "пиксель с белой маской виден");

    layer.maskEnabled = false;
    document.composite(out, vibetoon::CompositeOptions{});
    expectTrue(out[3] == 255, "выключенная маска не действует");

    layer.RemoveMask();
    expectTrue(!layer.hasMask && layer.mask.empty(), "маска удаляется");
}

void testTimelineAndOnion() {
    std::printf("таймлайн и калька\n");
    vibetoon::Document document(3, 3, 1);
    expectTrue(document.frames().size() == 1, "документ начинается с одного кадра");

    document.layers().front().Fill(vibetoon::Color::Rgb(255, 0, 0, 255));
    document.addFrame();
    expectTrue(document.frames().size() == 2, "кадр добавлен");
    expectTrue(document.activeFrameIndex() == 1, "новый кадр активен");
    expectTrue(document.frames()[1].layers.size() == 1, "новый кадр унаследовал слой");

    document.layers().front().Fill(vibetoon::Color::Rgb(0, 0, 255, 255));
    document.duplicateFrame(1);
    expectTrue(document.frames().size() == 3, "кадр дублирован");

    document.setActiveFrame(1);
    // Активный кадр делаем почти пустым, иначе он перекрывает кальку снизу.
    document.layers().front().Fill(vibetoon::Color{0, 0, 0, 0});
    document.layers().front().SetPixel(1, 1, vibetoon::Color::Rgb(0, 0, 255, 255));
    std::vector<uint8_t> plain;
    document.composite(plain, vibetoon::CompositeOptions{});

    vibetoon::CompositeOptions onion;
    onion.onionSkin = true;
    onion.onionPrev = 1;
    onion.onionNext = 1;
    onion.onionOpacity = 0.5f;
    std::vector<uint8_t> withOnion;
    document.composite(withOnion, onion);
    expectTrue(plain != withOnion, "калька меняет итоговое изображение");

    document.setActiveFrame(2);
    document.removeFrame(2);
    expectTrue(document.frames().size() == 2, "кадр удалён");
    document.removeFrame(0);
    document.removeFrame(0);
    expectTrue(document.frames().size() == 1, "последний кадр удалить нельзя");
}

void testLayersManagement() {
    std::printf("управление слоями\n");
    vibetoon::Document document(2, 2, 1);
    const int index = document.addLayer("второй");
    expectTrue(index == 1 && document.layers().size() == 2, "слой добавлен над активным");

    document.duplicateLayer(1);
    expectTrue(document.layers().size() == 3, "слой дублирован");
    expectTrue(document.layers()[2].name.find("копия") != std::string::npos, "у копии помечено имя");

    document.moveLayer(2, 0);
    expectTrue(document.layers()[0].name.find("копия") != std::string::npos, "слой перемещён вниз стека");

    document.removeLayer(0);
    expectTrue(document.layers().size() == 2, "слой удалён");
    document.removeLayer(0);
    document.removeLayer(0);
    expectTrue(document.layers().size() == 1, "последний слой удалить нельзя");
}

void testPainter() {
    std::printf("кисти, ластик и заливка\n");
    vibetoon::Layer layer = vibetoon::Layer::Create("тест", 32, 32);
    vibetoon::BrushSettings brush;
    brush.radius = 6.0f;
    brush.hardness = 1.0f;
    brush.opacity = 1.0f;
    brush.color = vibetoon::Color::Rgb(255, 0, 0, 255);

    vibetoon::paintDab(layer, 16.0f, 16.0f, brush);
    expectTrue(layer.PixelAt(16, 16).a == 255, "центр мазка непрозрачен");
    expectTrue(layer.PixelAt(0, 0).a == 0, "дальний угол не задет");

    brush.erase = true;
    vibetoon::paintDab(layer, 16.0f, 16.0f, brush);
    expectTrue(layer.PixelAt(16, 16).a == 0, "ластик стирает пиксель");

    vibetoon::Layer filled = vibetoon::Layer::Create("заливка", 8, 8);
    vibetoon::floodFill(filled, 0, 0, vibetoon::Color::Rgb(0, 128, 255, 255), 0.1f, false);
    expectTrue(filled.PixelAt(7, 7).b == 255, "заливка доходит до края");

    vibetoon::Layer masked = vibetoon::Layer::Create("маска", 4, 4);
    masked.AddMask(false);
    vibetoon::BrushSettings maskBrush = brush;
    maskBrush.erase = false;
    maskBrush.paintMask = true;
    vibetoon::paintDab(masked, 2.0f, 2.0f, maskBrush);
    expectTrue(masked.maskAt(2, 2) == 255, "кисть рисует в маску");
}

void testStroke() {
    std::printf("мазок между точками\n");
    vibetoon::Layer layer = vibetoon::Layer::Create("штрих", 64, 16);
    vibetoon::BrushSettings brush;
    brush.radius = 2.0f;
    brush.hardness = 1.0f;
    brush.opacity = 1.0f;
    brush.color = vibetoon::Color::Rgb(255, 255, 255, 255);
    vibetoon::paintStroke(layer, 2.0f, 8.0f, 60.0f, 8.0f, brush);

    int painted = 0;
    for (int x = 0; x < 64; ++x) {
        if (layer.PixelAt(x, 8).a > 0) ++painted;
    }
    expectTrue(painted > 40, "мазок заполняет линию без разрывов");
}

}  // namespace

int main() {
    std::printf("VibeToon: тесты ядра\n");
    testBlendModes();
    testLayerCompositing();
    testMasks();
    testTimelineAndOnion();
    testLayersManagement();
    testPainter();
    testStroke();

    std::printf("\nпроверок: %d, провалов: %d\n", g_checks, g_failures);
    return g_failures == 0 ? 0 : 1;
}
