// VibeToon — портируемое ядро композиции холста.
// Здесь нет ни одного вызова GPU: только отображение кодов смешивания студии на
// индексы шейдеров, учёт грязных прямоугольников слоёв и планирование кальки.
// Этот файл собирается и тестируется на любой платформе (в т.ч. в Linux-CI),
// а Direct3D 11-рендерер использует его как единственный источник правды.
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace vt::core {

// ---------------------------------------------------------------- коды студии
// Совпадают с Renderer::Blend (render/Renderer.h) и StudioLayersDock.
enum class Blend : int {
    Normal = 0,
    Multiply = 1,
    Screen = 2,
    Overlay = 3,
    Pass = 4,
    SoftLight = 5,
    Add = 6,
    Darken = 7,
    Lighten = 8,
    ColorDodge = 9,
    ColorBurn = 10,
};

// Код из сцены -> режим. Неизвестный код считается Normal (как в GL-пути).
Blend blendFromStudioCode(int code);
// Индекс функции смешивания в HLSL (совпадает с порядком в шейдере композиции).
int blendShaderIndex(Blend blend);
const char* blendName(Blend blend);

// -------------------------------------------------------------- грязные зоны
struct Rect {
    int x0 = 0, y0 = 0, x1 = 0, y1 = 0;  // x1/y1 — исключающие границы

    bool empty() const { return x1 <= x0 || y1 <= y0; }
    int width() const { return empty() ? 0 : x1 - x0; }
    int height() const { return empty() ? 0 : y1 - y0; }
};

Rect unite(const Rect& a, const Rect& b);
Rect intersect(const Rect& a, const Rect& b);
Rect clipToCanvas(const Rect& r, int width, int height);
Rect fullCanvas(int width, int height);
// Прямоугольник по центру мазка (для частичной выгрузки в текстуру слоя).
Rect dabBounds(float cx, float cy, float radius);

// Учёт изменений: слой грязный, если хотя бы один пиксель изменился.
class DirtyTracker {
public:
    void markLayer(int layerId, const Rect& dirty);
    void markLayerFull(int layerId, int width, int height);
    void markFrame();
    // Камера и фон меняют только финальный вывод: композит холста от них не зависит,
    // поэтому панорамирование/зум/поворот не должны пересобирать слои.
    void markPresent();
    void clear();
    // С последнего собранного кадра менялось только то, что влияет на вывод (камера, фон):
    // готовый композит холста валиден и пересобирать слои не нужно.
    bool presentOnlyDirty() const { return presentDirty_ && presentOnly_; }

    bool layerDirty(int layerId) const;
    Rect layerRect(int layerId) const;
    // Забирает накопленный прямоугольник и снимает флаг у слоя.
    Rect takeLayer(int layerId);

    bool frameDirty() const { return frameDirty_; }
    // Нужен только финальный проход (камера/фон): готовый композит холста остаётся валидным.
    bool presentDirty() const { return presentDirty_; }
    // Полная пересборка кадра: изменилась структура сцены, фон, камера или калька.
    bool frameFull() const { return frameFull_; }
    // Объединение прямоугольников изменённых слоёв В КООРДИНАТАХ СЛОЯ (смещение слоя на
    // холсте знает только рендерер). Область холста для пересборки считает
    // RendererD3D11::sceneDirtyRegion() — см. markLayer.
    Rect frameRegion() const { return frameRegion_; }
    // Слой менялся ПОСЛЕ последнего собранного кадра. Флаг слоя (layerDirty) живёт до
    // takeLayer — он нужен Undo-патчу штриха, поэтому для пересборки кадра используется
    // отдельная отметка времени, снимаемая clearFrame().
    bool layerDirtySinceFrame(int layerId) const;
    // Прямоугольник слоя, накопленный ТОЛЬКО за текущий (ещё не собранный) кадр.
    // layerRect() хранит историю до takeLayer — она включает прошлые кадры и потому
    // для области пересборки не годится.
    Rect layerRectSinceFrame(int layerId) const;
    void clearFrame() {
        frameDirty_ = false;
        frameFull_ = false;
        presentDirty_ = false;
        // До следующей отметки ничего не менялось: если придёт только камера, композит переживёт кадр.
        presentOnly_ = true;
        frameRegion_ = Rect{};
        frameEpoch_ = epoch_;
    }

    // Поколение содержимого: растёт при любом изменении, используется как
    // признак «кадр надо пересобрать» без сравнения пикселей.
    uint64_t epoch() const { return epoch_; }

private:
    std::unordered_map<int, Rect> layers_;
    std::unordered_map<int, uint64_t> layerEpoch_;
    std::unordered_map<int, Rect> layerSinceFrame_;
    bool frameDirty_ = true;
    bool frameFull_ = true;
    bool presentDirty_ = true;
    bool presentOnly_ = false;
    Rect frameRegion_{};
    uint64_t epoch_ = 1;
    uint64_t frameEpoch_ = 0;   // поколение последнего собранного кадра
};

// ------------------------------------------------------------------ группы
// Поток сцены — снизу вверх, как в setScene: kLayer рисует слой, kBeginGroup /
// kEndGroup открывают и закрывают группу (папку). Флаги — те же, что у старого
// нативного API (Renderer::Op).
enum class SceneOp : int {
    Layer = 0,
    BeginGroup = 1,
    EndGroup = 2,
};

namespace maskpolicy {
// Маска по слою: группа kMaskSrc рисует маску в свой буфер и не накладывается,
// следующая группа kMasked умножается на её альфу; kMaskInvert инвертирует маску.
constexpr int kMaskSrc = 4;
constexpr int kMasked = 8;
constexpr int kMaskInvert = 16;

// Нужен ли группе собственный буфер: маске и группе под маской — всегда,
// остальным — при прозрачности или необычном режиме наложения.
constexpr bool isolated(int flags, bool normalOrPass, float opacity) {
    return (flags & (kMaskSrc | kMasked)) != 0 || !normalOrPass || opacity < 0.999f;
}
// Маска сама на родителя не накладывается — она ждёт группу под маской.
constexpr bool composites(int flags) { return (flags & kMaskSrc) == 0; }
constexpr bool inverted(int flags) { return (flags & kMasked) != 0 && (flags & kMaskInvert) != 0; }
// Видимость пикселя: альфа маски или 1 - альфа при инверсии.
constexpr float coverage(int flags, float maskAlpha) { return inverted(flags) ? 1.0f - maskAlpha : maskAlpha; }
}  // namespace maskpolicy

// Границы группы для её буфера: объединение прямоугольников слоёв между
// begin/end, обрезанное холстом. Пустая группа невалидна.
struct GroupBounds {
    int beginIndex = -1;   // индекс begin-маркера в потоке сцены
    Rect rect;             // область холста
    bool valid = false;
};

// Для каждого begin-маркера считает bbox его потомков (rects — прямоугольники
// слоёв на холсте в том же порядке потока). Сбалансированный поток обязателен:
// незакрытые группы остаются невалидными, «лишние» end игнорируются.
std::vector<GroupBounds> groupBounds(const std::vector<SceneOp>& ops, const std::vector<Rect>& layerRects,
                                     int canvasWidth, int canvasHeight);

// Максимальная глубина вложенности групп (0 — групп нет).
int maxGroupDepth(const std::vector<SceneOp>& ops);

// ------------------------------------------------------- клиппинг слоёв
// Слой с клиппингом виден только там, где у ближайшего нижнего слоя без
// клиппинга есть непрозрачные пиксели (альфа основания). Непрерывная группа
// клиппированных слоёв использует одно основание; слой с клиппингом, под
// которым нет основания, не рисуется вовсе.
struct ClipRef {
    bool clipped = false;
    int baseIndex = -1;   // индекс основания в списке сцены (снизу вверх); -1 — нет основания
};

// Решение по каждому элементу сцены; порядок — снизу вверх, как в setScene.
std::vector<ClipRef> resolveClips(const std::vector<bool>& clipped);

// ---------------------------------------------------------------- калька
// Расширенная калька: до/после текущего кадра с затуханием по удалённости.
// Слоты рендерера: 0..kMaxOnionDistance-1 — кадры «до», дальше — «после».
constexpr int kMaxOnionDistance = 5;
constexpr int kMaxOnionSlots = kMaxOnionDistance * 2;

struct OnionSlot {
    int slot = 0;      // индекс слота в рендерере
    int offset = 0;    // смещение в кадрах: -1 — предыдущий, +2 — через два
    float alpha = 0.0f;
};

// Прозрачность кальки на расстоянии distance (1..kMaxOnionDistance): базовое
// значение, убывающее на falloff на каждый следующий кадр. Ноль — слот не нужен.
float onionSlotAlpha(float baseAlpha, int distance, float falloff);
// Раскладка слотов: сначала «до» от ближнего к дальнему, затем «после».
// before/after обрезаются до 0..kMaxOnionDistance, baseAlpha — до 0..1.
std::vector<OnionSlot> onionSlots(int before, int after, float baseAlpha, float falloff);

struct OnionParams {
    bool enabled = false;
    int previousCount = 1;
    int nextCount = 1;
    float opacity = 0.35f;
};

struct OnionPlan {
    int previousFrame = -1;  // -1 — кадра нет
    int nextFrame = -1;
    float previousAlpha = 0.0f;
    float nextAlpha = 0.0f;
};

// Что показать под активным кадром. Вне диапазона [0, frameCount) — -1.
OnionPlan planOnion(const OnionParams& params, int activeFrame, int frameCount);

// ------------------------------------------------------------- камера холста
struct CameraState {
    float zoom = 1.0f;
    float panX = 0.0f;
    float panY = 0.0f;
    float rotationDeg = 0.0f;
    bool flipX = false;
    bool flipY = false;
};

struct CanvasRect {
    float x = 0.0f, y = 0.0f, width = 0.0f, height = 0.0f;
    bool contains(float px, float py) const {
        return px >= x && py >= y && px < x + width && py < y + height;
    }
};

// Прямоугольник холста на экране: экран = центр + (p - центр) * zoom + pan.
CanvasRect canvasOnScreen(const CameraState& camera, int canvasWidth, int canvasHeight, int viewportWidth,
                          int viewportHeight);

// Экранная точка -> пиксель холста; false, если точка вне холста.
bool screenToCanvas(const CameraState& camera, int canvasWidth, int canvasHeight, int viewportWidth,
                    int viewportHeight, float screenX, float screenY, float* canvasX, float* canvasY);

// Зум колесом к курсору: возвращает новую камеру, точка под курсором остаётся на месте.
CameraState zoomAtCursor(const CameraState& camera, float wheelSteps, float cursorX, float cursorY,
                         int viewportWidth, int viewportHeight, float minZoom = 0.05f, float maxZoom = 16.0f);

// Вписать холст во вьюпорт с полем.
CameraState fitCanvas(int canvasWidth, int canvasHeight, int viewportWidth, int viewportHeight, float margin);

// ------------------------------------------------------- готовый кадр (RGBA)
// Пиксель из буфера кадра (RGBA8, сверху вниз) как ARGB; 0 вне кадра.
int argbAt(const std::vector<uint8_t>& rgba, int width, int height, int x, int y);
// FNV-1a по содержимому кадра: подпись «кадр не изменился» без сравнения массивов.
uint64_t contentHash(const uint8_t* data, size_t size);

// ------------------------------------------------------------------- OKLab
// Задел под шейдерные градиенты в OKLab/OKLCh: перевод используется и в
// HLSL-шейдере (та же матрица), и в тестах, чтобы значения не разъезжались.
struct OkLab {
    float l = 0.0f, a = 0.0f, b = 0.0f;
};
struct OkLCh {
    float l = 0.0f, c = 0.0f, h = 0.0f;  // h в радианах
};

OkLab linearSrgbToOklab(float r, float g, float b);
OkLCh oklabToOklch(const OkLab& lab);
OkLab oklchToOklab(const OkLCh& lch);

}  // namespace vt::core
