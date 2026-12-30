#pragma once

#include <cstdint>
#include <memory>
#include <string>
#include <thread>
#include <unordered_map>
#include <utility>
#include <vector>

#include "desktop/DesktopStrokeSampler.h"
#include "render/SmudgePolicy.h"
#include "render/StrokeHistoryPolicy.h"
#include "render/d3d11/VibeToonRendererD3D11.h"

class DesktopRenderHost;

// Реестр живых хостов: JNI-слой проверяет handle перед вызовом, чтобы устаревший
// (уже удалённый) указатель давал Java-исключение, а не access violation в нативном коде.
void registerRenderHost(const DesktopRenderHost* host);
void unregisterRenderHost(const DesktopRenderHost* host);
bool isLiveRenderHost(const DesktopRenderHost* host);

// Хост предпросмотра на Direct3D 11: владеет устройством и всеми текстурами слоёв.
// Все методы, кроме конструктора/деструктора, вызываются с одного и того же рабочего
// потока вьюпорта (тот, что создал хост), как и раньше с EGL-контекстом.
class DesktopRenderHost {
public:
    DesktopRenderHost();
    ~DesktopRenderHost();

    DesktopRenderHost(const DesktopRenderHost&) = delete;
    DesktopRenderHost& operator=(const DesktopRenderHost&) = delete;

    bool initialize(int width, int height, std::string& error, bool triangle = false);
    bool resize(int width, int height, std::string& error);
    bool render(std::vector<unsigned char>& pixels, bool& needsMore, std::string& error);
    // Кадр без копирования: пиксели остаются во внутреннем буфере, их отдаёт frameData().
    bool renderFrame(bool& needsMore, std::string& error);
    // ---- презентация в окно (DXGI flip model) ----------------------------
    // Пока окно подключено, кадр уходит прямо в swap chain: Map(READ) и копия
    // всего вьюпорта в CPU на двиге мыши не выполняются. Пиксели читаются
    // обратно только по явному запросу (экспорт, пипетка, снимок Undo).
    bool attachPresentSurface(void* hwnd, std::string& error);
    void detachPresentSurface();
    bool presentsToWindow() const;
    bool setEditOverlay(const uint8_t* bgra, int width, int height, bool present, std::string& error);
    void setCursorRing(bool visible, float x, float y, float radius, float width);
    /**
     * Пере-презентует последний готовый кадр с новым положением кольца курсора, не
     * пересчитывая сцену: движение пера по холсту не должно стоить полного кадра.
     */
    bool presentCursorRing(std::string& error);
    /**
     * Перетаскивание/ресайз окна: отдать уже нарисованный кадр заново, растянув его на
     * клиентскую область. Ни ResizeBuffers, ни пересчёта сцены, ни копий — только Present.
     */
    bool presentInteractiveFrame(std::string& error);
    bool renderTriangle(std::vector<unsigned char>& pixels, float angle, std::string& error);
    bool showLayer(int layerId, int width, int height, const unsigned char* rgba, size_t stride, std::string& error);
    bool uploadLayer(int layerId, int width, int height, const unsigned char* rgba, size_t stride, std::string& error);
    bool configureScene(int canvasWidth, int canvasHeight, const int* ops, const float* params, int itemCount,
                        int activeLayerId, int activeWidth, int activeHeight, std::string& error);
    bool dropLayers(const int* ids, int count, std::string& error);
    bool clearAllLayers(std::string& error);
    bool readLayerPixels(int layerId, std::vector<uint8_t>& out, int& w, int& h, std::string& error);
    bool setPaintStyle(float r, float g, float b, float opacity, bool alphaLock, std::string& error);
    // Жёсткость края оттиска 0..1: приходит из пресета кисти (.vtbrush / конструктор кистей).
    bool setBrushHardness(float hardness, std::string& error);
    /**
     * Отклик на нажим пера (окно настроек): кривая gamma и две чувствительности.
     * gamma=1, size=0, alpha=1 — прежнее поведение.
     */
    bool setPressureResponse(float gamma, float sizeInfluence, float alphaInfluence, std::string& error);
    float pressureShaped(float pressure) const;
    float pressureOpacityFactor(float shaped) const;
    float pressureRadiusFactor(float shaped) const;
    bool setCameraView(float zoom, float panX, float panY, float rotDeg, bool flipX, bool flipY, std::string& error);
    bool setCanvasBackground(float r, float g, float b, float a, std::string& error);

    /**
     * Однострочная статистика последнего кадра для лога: сколько слоёв реально собрано и
     * сколько отсечено, была ли пересборка полной или по области, сколько было кальки,
     * штампов и readback'ов. Без неё «1,9 кадр/с» невозможно разложить на причину.
     */
    std::string frameStats() const;
    int sampleScreenPixel(int x, int y, std::string& error);
    // Координаты приходят в пикселях слоя; путь WM_POINTER и синтетические события общий.
    bool penEvent(int phase, int pointerId, int pointerType, int tool, float x, float y, float pressure,
                  float tiltX, float tiltY, float radius, std::string& error);
    // Продолжение активного штриха пачкой сэмплов (x, y, давление): один JNI-вызов и один
    // instanced draw call на всю пачку. Состояние DOWN/UP остаётся у penEvent.
    bool penMoveBatch(const float* xyp, int count, std::string& error);
    int replaceLayerChecked(int id, int width, int height, const unsigned char* rgba, std::string& error);
    int64_t textureGeneration() const { return generation_; }
    int64_t layerGeneration(int layerId) const;
    std::vector<uint8_t> takeStrokePatch();
    /**
     * Доводит отложенный снимок области штриха (Undo-патч).
     *
     * Вызывается рабочим потоком между кадрами: пока GPU копирует прямоугольник,
     * `Map` с DO_NOT_WAIT отдаёт «ещё рисуется», и воркер возвращается к кадру.
     * Пока снимок не готов, `strokePatchPending()` == true, и штрих считается
     * незавершённым — Undo не теряется, а откладывается.
     */
    bool pollStrokePatch(std::string& error);
    bool strokePatchPending() const { return patchPending_; }
    /** Пиксели слоя, прочитанные во время активного штриха: критерий приёмки — ноль. */
    uint64_t strokeReadbacks() const;
    uint64_t historySnapshots() const;
    /**
     * Сколько клеток сетки забора смоука изменил композит живых оттисков текущего штриха.
     *
     * Критерий приёмки «живой носитель работает»: на повторном проходе внутри одного штриха
     * счётчик обязан расти, иначе забор снова читает только предштриховую копию слоя
     * (и перенос «не видит» собственной работы кисти). Растёт без единого чтения слоя с GPU.
     */
    uint64_t smudgeLiveCells() const { return smudgeLiveCells_; }
    /** Оттисков в живом журнале текущего штриха (диагностика; кольцо ограничено). */
    int smudgeLiveStamps() const { return liveStamps_.size(); }
    /**
     * Штрихи, оставленные на холсте без шага Undo (патч больше бюджета истории).
     *
     * Счётчик существует, чтобы «Ctrl+Z не отменил этот длинный штрих» было видно в
     * статистике кадра, а не выглядело потерей истории.
     */
    uint64_t historySkipped() const { return historySkipped_; }
    /** Чтения слоя целиком с GPU (промахи CPU-копии): критерий — не растут на штрихе. */
    uint64_t layerReadbacks() const;
    /** Длительность фонового прогрева шейдеров/состояний (us); 0 — прогрев не выполнялся. */
    uint64_t warmupMicros() const { return warmupMicros_; }
    /** Сколько микросекунд заняла подготовка «before» в последнем нажатии пера. */
    uint64_t lastStrokePrepMicros() const { return lastStrokePrepMicros_; }
    /**
     * Заранее снимает CPU-копию слоя («before» для Undo и пигмент смоука).
     *
     * Вызывается на рабочем потоке в спокойный момент (конец штриха, переключение слоя),
     * чтобы нажатие пера не платило за чтение слоя с GPU: раньше `ensureMirror` мог
     * выполниться прямо в `penEvent(DOWN)` и дать микролаг в начале мазка.
     *
     * @return true, если копия готова (или уже была)
     */
    bool prefetchStrokeMirror(int layerId, std::string& error);
    /**
     * Барьер штриха (Krita: `KisImageBarrierLock` / `KisStrokeStrategy::cancelStroke`).
     *
     * Любое изменение слоя вне штриха — замена буфера (деформация), undo/redo патча —
     * сначала фиксирует активный штрих: его пиксели остаются на слое, патч уходит в историю,
     * `strokeActive_` снимается. Без барьера незакрытый штрих (потерянное событие отпускания
     * пера, штрих, не доехавший до `phase == 2`) держит блокировку и любой Ctrl+Z получает
     * «Stale texture generation or active stroke».
     *
     * @return true, если барьера больше нет (штриха не было или он зафиксирован)
     */
    bool flushStrokeBarrier(std::string& error);
    /** Вызовы нативного хоста не с рабочего потока (их не должно быть вовсе). */
    uint64_t wrongThreadCalls() const { return wrongThreadCalls_; }
    /** Смоук: сила, длина переноса, spacing и влияние давления. */
    bool setSmudgeParams(float strength, float lengthPx, float spacingPx, float pressureInfluence,
                         std::string& error);
    bool restoreStrokePatch(int64_t generation, int x, int y, int w, int h, const unsigned char* rgba, size_t size,
                            std::string& error);
    bool restoreLayerStrokePatch(int layerId, int64_t generation, int x, int y, int w, int h,
                                 const unsigned char* rgba, size_t size, std::string& error);
    // Проверка шейдерного конвейера: компиляция HLSL и живое устройство.
    bool copyShaderVerified(std::string& error);
    bool onOwnerThread() const;
    bool injectContextLossForSmoke(std::string& error);

    // Калька соседних кадров: слот 0 — предыдущий, 1 — следующий. Тинт и прозрачность
    // применяются в пиксельном шейдере, отдельные кадры в памяти CPU не нужны.
    bool uploadOnionFrame(int slot, int width, int height, const unsigned char* rgba, size_t stride, float tintR,
                          float tintG, float tintB, float alpha, std::string& error);
    void clearOnionFrames();

    // Прямая выдача кадра: указатель на переиспользуемый буфер пикселей (RGBA, сверху вниз).
    const unsigned char* frameData() const;
    size_t frameBytes() const;
    uint64_t frameCounter() const { return frameCounter_; }
    // Подпись содержимого кадра (FNV-1a): «кадр не изменился» без копирования пикселей.
    uint64_t frameHash() const { return frameHash_; }
    bool redrewLastFrame() const { return redrewLastFrame_; }

    int width() const { return width_; }
    int height() const { return height_; }
    int maxTextureSize() const { return maxTextureSize_; }
    const std::string& adapterName() const { return adapterName_; }
    bool usingWarp() const { return warp_; }

private:
    bool lostFailure(std::string& error);
    /**
     * Начало штриха: НИ ОДНОГО чтения слоя с GPU.
     *
     * Раньше здесь стоял полный `readLayer()` (staging 134 МБ + блокирующий Map) — из-за
     * него FPS падал со 166 до 0.2 на каждом касании пера. Теперь «before» берётся из
     * CPU-копии слоя (кэш тайлов), а снимок нужного прямоугольника — уже после штриха.
     */
    bool captureStrokeBefore(std::string& error);
    bool commitStrokePatch(int phase, std::string& error);
    /** Готовит патч из before-пикселей кэша и after-пикселей снимка. */
    bool buildStrokePatchFromSnapshot(const std::vector<uint8_t>& after, const std::string& error);
    /** Возвращает слой к состоянию до штриха по CPU-копии (отмена/откат по бюджету). */
    bool restoreMirrorRect(int layerId, const vt::core::Rect& rect, std::string& error);

    // ---- CPU-копия слоя (кэш тайлов) -------------------------------------
    struct LayerMirror {
        int width = 0;
        int height = 0;
        std::vector<uint8_t> pixels;
        uint64_t stamp = 0;
    };
    void discardMirror(int layerId);
    void storeMirror(int layerId, int width, int height, const unsigned char* rgba, size_t stride);
    bool ensureMirror(int layerId, std::string& error);
    void updateMirrorRect(int layerId, int x, int y, int w, int h, const unsigned char* rgba);
    LayerMirror* mirrorFor(int layerId);
    void evictMirrors(size_t incomingBytes);
    /** Инициализация носителя пигмента под кистью (смоук) и подмешивание по пути. */
    void smudgePickup(float x, float y, float radius);

    // ---- смоук ------------------------------------------------------------
    vt::smudge::Params smudgeParams_{};
    vt::smudge::PigmentCarrier smudgeCarrier_{};
    /**
     * Журнал оттисков текущего штриха: «живой» слой для забора пигмента.
     *
     * CPU-копия слоя — это состояние до штриха, поэтому повторный проход смоука по уже
     * размазанному месту раньше видел старый цвет. Чтение слоя с GPU в горячем пути
     * запрещено (readback=0), поэтому штрих ведёт журнал своих оттисков, а забор
     * компонирует их поверх копии на CPU.
     */
    vt::smudge::StampLog liveStamps_{};
    uint64_t smudgeLiveCells_ = 0;
    bool smudgeStarted_ = false;
    float smudgeLastPickupX_ = 0.0f;
    float smudgeLastPickupY_ = 0.0f;
    float smudgeLastDabX_ = 0.0f;
    float smudgeLastDabY_ = 0.0f;
    vt::smudge::Pigment smudgeGrid_[vt::smudge::kGrid * vt::smudge::kGrid]{};
    bool blitRect(int layerId, int x, int y, int w, int h, const unsigned char* rgba, std::string& error);
    /** accumulate=false для одиночного оттиска (тап): ему нужна полная альфа, а не 1/k. */
    bool appendStrokeDab(float cx, float cy, float radius, float opacity, std::string& error,
                         bool accumulate = true);
    bool flushStrokeDabs(std::string& error);

    /** Записывает оттиск в журнал «живого» носителя (без чтения слоя с GPU). */
    void recordLiveStamp(const vt::d3d11::RendererD3D11::DabInstance& dab, vt::smudge::StampKind kind);
    bool strokeSampleDabs(const vt::desktopstroke::Sample& sample, float radius, std::string& error);

    std::unique_ptr<vt::d3d11::RendererD3D11> renderer_;
    std::thread::id owner_;
    int width_ = 0;
    int height_ = 0;
    int maxTextureSize_ = 0;
    bool initialized_ = false;
    bool contextLost_ = false;
    bool triangleHost_ = false;
    bool frameValid_ = false;
    bool redrewLastFrame_ = false;
    std::string adapterName_;        // имя адаптера D3D11 для диагностики
    bool warp_ = false;              // устройство создано на WARP (нет GPU)
    bool copyShaderReady_ = false;   // HLSL мазка считается «прогретым» после первого оттиска
    uint64_t frameCounter_ = 0;
    uint64_t frameHash_ = 0;
    uint64_t lastFrameMicros_ = 0;
    // Двойной буфер кадра: пока EDT рисует один, воркер заполняет второй.
    std::vector<uint8_t> frameBuffers_[2];
    int frontBuffer_ = 0;
    int64_t generation_ = 0;

    bool strokeActive_ = false;
    int strokePointer_ = -1, strokeType_ = -1, strokeTool_ = -1;
    int strokeLayer_ = -1;
    int strokeWidth_ = 0, strokeHeight_ = 0;
    float paintR_ = 0.9f, paintG_ = 0.2f, paintB_ = 0.2f, paintOpacity_ = 1.0f;
    // Жёсткость края: 0.6 — прежнее поведение кисти, ластик по-прежнему берёт не меньше 0.9.
    float brushHardness_ = 0.6f;
    bool paintAlphaLock_ = false;
    vt::desktopstroke::Sample previousStrokeSample_{};
    // Тап (DOWN без MOVE) дорисовывается полной альфой на UP.
    float strokeStartX_ = 0.0f;
    float strokeStartY_ = 0.0f;
    float strokeStartRadius_ = 1.0f;
    float strokeStartOpacity_ = 1.0f;
    float pressureGamma_ = 1.0f;
    float pressureSize_ = 0.0f;
    float pressureAlpha_ = 1.0f;
    bool strokeMoved_ = false;
    // Переиспользуемые буферы штриха: ни одна пачка не аллоцирует память на шаг указателя.
    std::vector<vt::d3d11::RendererD3D11::DabInstance> strokeDabs_;
    std::vector<float> strokeSegmentDabs_;
    float strokeRadius_ = 12.0f;
    float strokeTiltX_ = 0.0f;
    float strokeTiltY_ = 0.0f;
    // Патч штриха: before берётся из CPU-копии, after — из отложенного снимка GPU.
    std::vector<uint8_t> pendingPatch_;
    std::vector<uint8_t> patchBefore_;
    /**
     * Слой, для которого нужно заранее снять CPU-копию после кадра (-1 — не нужно).
     *
     * Чтение слоя с GPU не должно попадать ни в нажатие пера, ни в кадр: снимаем копию
     * в конце ближайшей задачи рендера, когда картинка уже презентована.
     */
    int pendingMirrorPrefetch_ = -1;
    vt::core::Rect patchRect_{};
    int patchLayer_ = -1;
    int patchWidth_ = 0;
    int patchHeight_ = 0;
    bool patchPending_ = false;
    int patchPolls_ = 0;
    uint64_t wrongThreadCalls_ = 0;
    // CPU-копии слоёв: источник «before» и пигмента смоука. Бюджет ограничен, LRU.
    std::unordered_map<int, LayerMirror> mirrors_;
    size_t mirrorBytes_ = 0;
    uint64_t mirrorTick_ = 0;
    uint64_t mirrorFallbacks_ = 0;
    uint64_t historySkipped_ = 0;
    /** Длительность фонового прогрева шейдеров/состояний при создании хоста (us). */
    uint64_t warmupMicros_ = 0;
    /** Время подготовки штриха (CPU-копия + выделение буферов патча) в микросекундах. */
    uint64_t lastStrokePrepMicros_ = 0;

    vt::d3d11::OnionLayer onionSlots_[vt::core::kMaxOnionSlots]{};

    int previewLayer_ = 0;
    int previewWidth_ = 0, previewHeight_ = 0;
    bool hasPreviewLayer_ = false;

    std::unordered_map<int, int64_t> layerGenerations_;
    std::unordered_map<int, std::pair<int, int>> layerDimensions_;
};
