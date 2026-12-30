// VibeToon — нативное ядро рендера холста на Direct3D 11.
//
// Всё состояние холста живёт в видеопамяти: слои (RGBA8 premultiplied), их маски
// (R8), накопитель композиции и кадр вьюпорта. CPU забирает пиксели только когда
// холст реально изменился (dirty-флаг), и делает это через одну переиспользуемую
// staging-текстуру — без аллокаций на кадр и без лишних GPU→CPU копий.
#pragma once

#if defined(_WIN32)

#include <cstdint>
#include <memory>
#include <string>
#include <unordered_map>
#include <vector>

#include <dxgi1_3.h>   // IDXGISwapChain1/2: презентация кадра в окно

#include "render/core/ComposeCore.h"
#include "render/d3d11/D3D11Common.h"

namespace vt::d3d11 {

// Один элемент сцены: слой холста или маркер группы (begin/end).
struct SceneItem {
    // kLayer рисует слой, kBeginGroup/kEndGroup открывают и закрывают группу.
    vt::core::SceneOp op = vt::core::SceneOp::Layer;
    int flags = 0;   // флаги группы/слоя: vt::core::maskpolicy::*
    int layerId = -1;
    vt::core::Blend blend = vt::core::Blend::Normal;
    float opacity = 1.0f;
    bool visible = true;
    bool useMask = false;
    bool invertMask = false;
    // Клиппинг: слой виден только там, где непустая альфа у основания (слоя ниже).
    // -1 — слой не клиппирован; иначе id основания и его непрозрачность.
    int clipLayerId = -1;
    float clipOpacity = 1.0f;
    // Место слоя на холсте в пикселях холста: текстура слоя растягивается на этот прямоугольник.
    float x = 0.0f;
    float y = 0.0f;
    float width = 0.0f;
    float height = 0.0f;
};

struct OnionLayer {
    bool active = false;
    float tint[3] = {1.0f, 1.0f, 1.0f};
    float alpha = 0.0f;
};

class RendererD3D11 {
public:
    // Создаёт устройство: сначала аппаратное, затем WARP (headless CI без GPU).
    static bool create(std::unique_ptr<RendererD3D11>& out, std::string& error, bool allowWarp = true);
    ~RendererD3D11();

    RendererD3D11(const RendererD3D11&) = delete;
    RendererD3D11& operator=(const RendererD3D11&) = delete;

    /**
     * Фоновый прогрев шейдеров, состояний и тяжёлых GPU-ресурсов сразу после создания
     * устройства.
     *
     * D3D11 создаёт pipeline state (PSO) лениво — на первом draw каждого шейдера и
     * состояния смешивания. Без прогрева этот первый draw приходится на открытие
     * документа и на первый оттиск мазка: в журнале это «ступор» в начале штриха.
     * Здесь все ветки (композит слоя, оттиск кисти, калька, финальный проход) один раз
     * прогоняются на 8x8 холсте, а staging-текстуры и цели кадра создаются заранее.
     */
    bool warmup(std::string& error);
    bool warmedUp() const { return warmedUp_; }
    uint64_t warmupMicros() const { return warmupMicros_; }
    bool valid() const { return device_ != nullptr; }
    bool usingWarp() const { return warp_; }
    const std::string& adapterName() const { return adapterName_; }

    // ---- геометрия ------------------------------------------------------
    bool resize(int width, int height, std::string& error);
    void setCanvas(int width, int height);
    // Камера не влияет на композит холста: панорамирование, зум и поворот перерисовывают
    // только финальный проход. Раньше здесь стоял markFrame(), и каждое движение камеры
    // пересобирало все слои — на холсте 4800x7000 это давало ~2 кадра/с.
    void setCamera(const vt::core::CameraState& camera) { camera_ = camera; dirty_.markPresent(); }
    void setBackground(float r, float g, float b, float a);
    int width() const { return viewportWidth_; }
    int height() const { return viewportHeight_; }
    int canvasWidth() const { return canvasWidth_; }
    int canvasHeight() const { return canvasHeight_; }
    const vt::core::CameraState& camera() const { return camera_; }
    const vt::core::DirtyTracker& dirty() const { return dirty_; }

    // ---- слои ------------------------------------------------------------
    // RGBA8 premultiplied, построчно top-down. Повторная загрузка того же размера
    // переиспользует текстуру (без пересоздания и без переаллокаций).
    bool uploadLayer(int layerId, int width, int height, const uint8_t* rgba, size_t stride, std::string& error);
    bool uploadMask(int layerId, int width, int height, const uint8_t* alpha, size_t stride, std::string& error);
    bool layerSize(int layerId, int* width, int* height) const;
    // Полное чтение слоя — только для явных операций (сохранение, экспорт, пипетка).
    // На 4800x7000 это staging 134 МБ и блокирующий Map, поэтому в штрихе его нет.
    bool readLayer(int layerId, std::vector<uint8_t>& out, int& width, int& height, std::string& error);

    // ---- снимок прямоугольника слоя без блокировки (Undo-патч штриха) ----
    // beginLayerSnapshot() копирует ТОЛЬКО прямоугольник штриха в переиспользуемую
    // staging-текстуру и не ждёт GPU. Пиксели забирает pollLayerSnapshot(), когда
    // копирование завершилось: Map(D3D11_MAP_FLAG_DO_NOT_WAIT) вместо блокирующего Map.
    bool beginLayerSnapshot(int layerId, int x, int y, int w, int h, std::string& error);
    enum class SnapshotState { Idle, Pending, Ready, Failed };
    SnapshotState pollLayerSnapshot(std::vector<uint8_t>& out, int& width, int& height, std::string& error);
    SnapshotState snapshotState() const;
    // Явное чтение прямоугольника (пипетка по слою, отладочные снимки): ждёт GPU,
    // поэтому в горячем пути рисования не используется.
    bool readLayerRegion(int layerId, int x, int y, int w, int h, std::vector<uint8_t>& out, std::string& error);
    // Запись прямоугольника в слой без чтения (Undo/Redo): UpdateSubresource с боксом.
    bool uploadLayerRegion(int layerId, int x, int y, int w, int h, const unsigned char* rgba, size_t stride,
                           std::string& error);
    // Хост сообщает, идёт ли штрих: счётчик [strokeReadbacks] обязан остаться нулевым.
    void setStrokeActiveForStats(bool active) { strokeActiveForStats_ = active; }
    void dropLayer(int layerId);
    // Сбрасывает накопленный прямоугольник изменений слоя (начало нового штриха).
    void clearLayerDirty(int layerId) { dirty_.takeLayer(layerId); }
    void clearLayers();
    size_t layerCount() const { return layers_.size(); }
    uint64_t textureGeneration() const { return textureGeneration_; }

    // ---- сцена ------------------------------------------------------------
    void setScene(std::vector<SceneItem> items) {
        scene_ = std::move(items);
        dirty_.markFrame();
    }

    // ---- калька ------------------------------------------------------------
    // Каждый кадр кальки — готовый композит (RGBA8 premultiplied) в отдельной текстуре.
    bool uploadOnion(int slot, int width, int height, const uint8_t* rgba, size_t stride, std::string& error);
    void setOnionParams(const OnionLayer& previous, const OnionLayer& next);   // слоты 0 и 1
    // Параметры одного слота кальки: 0..4 — кадры до, 5..9 — после текущего.
    void setOnionSlot(int slot, const OnionLayer& params);
    void clearOnion();
    static constexpr int onionSlotCount() { return vt::core::kMaxOnionSlots; }

    // ---- кисть ------------------------------------------------------------
    // Рисует «оттиск» в текстуру активного слоя через RTV: цвет premultiplied,
    // мягкий край по smoothstep, ластик — умножение альфы на (1 - покрытие).
    // alphaLock держит альфу слоя: цвет меняется, но прозрачность не растёт.
    bool paintDab(int layerId, float cx, float cy, float radius, float hardness, float r, float g, float b, float a,
                  bool erase, bool alphaLock, std::string& error);
    // Тот же оттиск, но эллипс: verticalScale < 1 даёт «долото» (маркер-резец),
    // у которого горизонтальная полуось — radius, вертикальная — radius*verticalScale.
    bool paintDabShaped(int layerId, float cx, float cy, float radius, float verticalScale, float hardness, float r,
                        float g, float b, float a, bool erase, bool alphaLock, std::string& error);
    // Пакет оттисков одним instanced draw call: длинный мазок стоит один draw call и одно
    // переключение состояния вместо одного на каждый штамп. Порядок оттисков сохраняется,
    // поэтому результат совпадает с последовательностью одиночных paintDabShaped.
    struct DabInstance {
        float center[2] = {0.0f, 0.0f};
        float radius = 1.0f;
        float alpha = 1.0f;
        float color[3] = {0.0f, 0.0f, 0.0f};
        float hardness = 0.6f;
        float verticalScale = 1.0f;
        /**
         * 1/k, где k — сколько оттисков перекрывают одну точку мазка (k ≈ 2r/шаг).
         * Оттиски рисуются с обычным over-смешиванием, поэтому без поправки
         * полупрозрачный мазок распадался на «бусины»; здесь альфа оттиска
         * пересчитывается так, чтобы сумма k слоёв давала исходную непрозрачность.
         */
        float accumulation = 1.0f;
        float reserved[2] = {0.0f, 0.0f};
    };
    bool paintDabBatch(int layerId, const DabInstance* dabs, int count, bool erase, bool alphaLock,
                       std::string& error);

    // ---- рендер и выдача кадра -------------------------------------------
    // Возвращает true, если кадр был перерисован (иначе пиксели прежние).
    // Пиксели пишутся в переданный буфер: одна копия из staging, без аллокаций на кадр.
    bool render(bool force, std::vector<uint8_t>& frame, std::string& error);
    bool render(bool force, std::string& error);   // во внутренний буфер (тесты)
    // ---- окно (DXGI flip model) ------------------------------------------
    // Кадр уходит прямо в swap chain окна: CPU не читает пиксели на каждый кадр, а
    // чтение (readback) включается только для экспорта, пипетки и снимков Undo.
    bool attachSwapChain(void* hwnd, std::string& error);
    void detachSwapChain();
    bool presentsToWindow() const { return swapChain_ != nullptr; }
    // Кольцо курсора кисти рисуется в back buffer после копии кадра: AWT-оверлей
    // в режиме окна не используется, поэтому кольцо не попадает в кадр пипетки.
    void setCursorRing(bool visible, float x, float y, float radius, float width) {
        ring_.visible = visible;
        ring_.x = x;
        ring_.y = y;
        ring_.radius = radius;
        ring_.width = width;
    }
    bool setReadbackEnabled(bool enabled) {
        const bool changed = readbackEnabled_ != enabled;
        readbackEnabled_ = enabled;
        return changed;
    }
    bool readbackEnabled() const { return readbackEnabled_; }
    // Копия кадра в back buffer + кольцо + Present. Без чтения пикселей в CPU.
    bool presentFrame(std::string& error);
    bool setEditOverlay(const uint8_t* bgra, int width, int height, std::string& error);
    /**
     * Быстрая презентация последнего отправленного кадра без копирования и без ResizeBuffers:
     * DXGI сам растягивает back buffer на клиентскую область окна. По этой причине перетаскивание
     * и ресайз окна идут без единой аллокации на пиксель и без чтения пикселей в CPU — нужна
     * только повторная презентация, чтобы картинка не «замерзала», пока Windows крутит свой
     * модальный цикл WM_ENTERSIZEMOVE.
     */
    bool presentStretchedFrame(std::string& error);
    // Копия уже нарисованного кадра в CPU (пипетка, экспорт, снимок Undo): без перерисовки.
    bool readbackFrame(std::string& error) { return readback(pixels_, error); }

    // Диагностический кадр без сцены (проверка устройства и выдачи пикселей).
    bool renderDiagnostic(float angleSeconds, std::vector<uint8_t>& frame, std::string& error);
    const std::vector<uint8_t>& pixels() const { return pixels_; }
    // Подпись содержимого последнего кадра: сравнение без копирования пикселей.
    uint64_t contentHash() const { return contentHash_; }
    int pixelAt(int x, int y) const;  // ARGB, 0 если вне кадра
    bool needsRedraw() const { return dirty_.frameDirty(); }

    // Диагностика для smoke-теста и логов.
    struct Stats {
        int compositedLayers = 0;
        int skippedLayers = 0;
        int onionLayers = 0;
        int groupBuffers = 0;   // группы, нарисованные в собственный буфер
        int flatGroups = 0;     // группы, нарисованные плоско (без буфера)
        uint64_t redraws = 0;
        // Frame readbacks and layer snapshots are separate GPU->CPU synchronization paths.
        uint64_t readbacks = 0;
        uint64_t layerReadbacks = 0;
        // Снимки прямоугольника штриха (Undo-патч) и явные чтения прямоугольника.
        uint64_t historySnapshots = 0;
        uint64_t snapshotPolls = 0;
        uint64_t regionReadbacks = 0;
        // Чтения, сделанные во время активного штриха: критерий приёмки — ноль.
        uint64_t strokeReadbacks = 0;
        uint64_t regionUploads = 0;
        uint64_t skippedDabs = 0;
        uint64_t presents = 0;
        uint64_t swapChainRecreates = 0;
        uint64_t dabBatches = 0;
        uint64_t dabInstances = 0;
        uint64_t onionComposites = 0;
        // Кадры, где калька перестроена БЕЗ пересборки слоёв: менялась только накладка
        // (новый соседний кадр/тинт), значит достаточно перерисовать кальку и финальный
        // проход. Раньше это шло через полную пересборку холста.
        uint64_t onionOverlayFrames = 0;
        // Сколько раз перерисовывалась сама накладка кальки (sprint 27, `калька-обновл=`).
        // Критерий приёмки: при выключенной кальке счётчик остаётся нулевым — проходов нет.
        uint64_t onionOverlayUpdates = 0;
        // Полные пересборки холста при активной кальке. Критерий приёмки: при локальном
        // мазке с включённой калькой счётчик не растёт.
        uint64_t onionFullRepaints = 0;
        /** Сколько раз выполнялся прогрев шейдеров/состояний (для smoke и журнала). */
        uint64_t warmups = 0;
        // Инкрементальная пересборка холста: сколько кадров было полными, сколько — по области.
        uint64_t fullRedraws = 0;
        uint64_t partialRedraws = 0;
        /**
         * Почему полный кадр случился: счётчики складываются в [fullRedraws].
         *
         * Разложить «полных=» на причины — единственный способ отличить ожидаемое
         * (смена размера/структуры сцены, новый холст) от лишнего (локальный мазок или
         * Undo вдруг пересобрали холст целиком). Эти же counters проверяет smoke.
         */
        uint64_t fullRedrawForced = 0;      // render(force): кадра не было вовсе
        uint64_t fullRedrawNewCanvas = 0;   // холст только что создан/сменил размер
        uint64_t fullRedrawFrame = 0;       // markFrame(): сцена, калька, размер окна, контекст
        uint64_t fullRedrawRegion = 0;      // грязная область сама накрыла весь холст
        // Кадры, где изменилась только камера/фон: слои не пересобирались, готовый
        // композит просто выведен заново. По этому счётчику видно, что панорамирование
        // и зум не трогают композит (и почему FPS на большом холсте не падает).
        uint64_t presentOnlyFrames = 0;
        int lastRegionArea = 0;        // пиксели пересобранной области последнего кадра
        bool lastRedrawPartial = false;
        bool lastPresentOnly = false;
    };
    const Stats& stats() const { return stats_; }
    uint64_t layerTextureCountForDiagnostics() const;
    uint64_t layerTextureBytesForDiagnostics() const;
    bool classifyDeviceLoss(std::string& error) const;
    void resetStats() { stats_ = Stats{}; }

    const std::string& lastShaderLog() const { return shaderLog_; }

private:
    RendererD3D11() = default;

    struct LayerRes {
        ComPtr<ID3D11Texture2D> texture;
        ComPtr<ID3D11ShaderResourceView> srv;
        ComPtr<ID3D11RenderTargetView> rtv;
        ComPtr<ID3D11Texture2D> mask;
        ComPtr<ID3D11ShaderResourceView> maskSrv;
        int width = 0;
        int height = 0;
        bool hasMask = false;
        int maskWidth = 0;
        int maskHeight = 0;
    };

    struct OnionRes {
        ComPtr<ID3D11Texture2D> texture;
        ComPtr<ID3D11ShaderResourceView> srv;
        int width = 0;
        int height = 0;
        bool ready = false;
        // Прямоугольник непрозрачного содержимого: калька рисуется только по нему,
        // а не по всему холсту (x, y, x1, y1 в пикселях текстуры).
        int content[4] = {0, 0, 0, 0};
        OnionLayer params;
    };

    bool createDevice(bool allowWarp, std::string& error);
    bool createSampler(std::string& error);
    bool createBlendStates(std::string& error);
    bool createShaders(std::string& error);
    bool createQuad(std::string& error);
    bool ensureCanvasTargets(std::string& error);
    bool ensureOnionCanvas(std::string& error);
    /**
     * Перестраивает накладку кальки (onionCanvas_), если она помечена грязной.
     *
     * Вынесено из ветки пересборки слоёв: калька живёт в собственной текстуре, поэтому её
     * обновление не требует композита слоёв — достаточно перерисовать накладку и финальный
     * проход. Возвращает true, если что-то перерисовано.
     */
    bool rebuildOnionOverlay(std::string& error, bool& rebuilt);
    /** Дожидается завершения команд прогрева: PSO создаются драйвером именно на Flush. */
    void flushGpuForWarmup();
    /** Есть ли активный слот кальки (для счётчика полных пересборок при включённой кальке). */
    bool hasActiveOnion() const {
        for (const OnionRes& slot : onion_) {
            if (slot.ready && slot.params.active && slot.params.alpha > 0.0f) return true;
        }
        return false;
    }
    bool ensureFrameTarget(std::string& error);
    bool ensureStaging(std::string& error);
    bool ensureScratch(int width, int height, std::string& error);
    bool ensureSnapshotStaging(int width, int height, std::string& error);
    bool ensureDabInstances(size_t bytes, std::string& error);
    // Создание swap chain для HWND (общая часть attach и восстановления после сбоя resize).
    bool createSwapChainForWindow(void* hwnd, std::string& error);
    bool presentFrameInternal(std::string& error, int depth);
    // Освобождает всё, что держит back buffer: ResizeBuffers иначе отдаёт E_ACCESSDENIED.
    void releaseBackBufferRefs();

    bool layerFor(int layerId, LayerRes** out);

    // Область холста, которую надо пересобрать из-за изменённых слоёв: прямоугольники
    // DirtyTracker живут в координатах слоя, поэтому они переносятся в координаты холста
    // по элементу сцены (смещение и растяжение). Слои вне сцены на кадр не влияют.
    // Прямоугольник холста, который надо пересобрать: правки слоёв ТЕКУЩЕГО кадра,
    // переведённые из координат слоя в координаты холста через SceneItem. История правок
    // слоя (layerRect) для этого не годится — она копится до takeLayer и включает прошлые
    // кадры, из-за чего область раздувалась до всего холста.
    vt::core::Rect sceneDirtyRegion();

    // Аккумулятор композиции: единственная полная картинка (texture) и её
    // scratch-копия. Проход копирует в scratch только свой прямоугольник и читает
    // базу оттуда, поэтому RTV и SRV не совпадают, а заполнение не растёт:
    // цена прохода — прямоугольник элемента, а не холст.
    // rect — место буферов на холсте (весь холст или bbox группы).
    struct Accumulator {
        ID3D11Texture2D* texture = nullptr;
        ID3D11RenderTargetView* rtv = nullptr;
        ID3D11ShaderResourceView* srv = nullptr;
        ID3D11Texture2D* scratch = nullptr;
        ID3D11ShaderResourceView* scratchSrv = nullptr;
        vt::core::Rect rect;
    };

    // Пара текстур одного уровня группы (bbox): пинг-понг внутри группы.
    struct GroupSurface {
        ComPtr<ID3D11Texture2D> texture[2];
        ComPtr<ID3D11ShaderResourceView> srv[2];
        ComPtr<ID3D11RenderTargetView> rtv[2];
        int width = 0;
        int height = 0;
        bool ready = false;
        size_t bytes = 0;
    };

    // Готовая маска группы (kMaskSrc) в ожидании группы под маской.
    struct PendingMask {
        ComPtr<ID3D11ShaderResourceView> srv;
        float rect[4] = {0.0f, 0.0f, 1.0f, 1.0f};
        bool valid = false;
        GroupSurface surface;   // владение буфером маски, пока она не израсходована
    };

    // Один проход композиции: текстура на прямоугольник холста с режимом, маской и клипом.
    struct CompositeDraw {
        ID3D11ShaderResourceView* texture = nullptr;
        float quad[4] = {0.0f, 0.0f, 1.0f, 1.0f};   // x, y, w, h на холсте
        float texSize[2] = {1.0f, 1.0f};
        float opacity = 1.0f;
        vt::core::Blend blend = vt::core::Blend::Normal;
        bool useLayerMask = false;
        bool invertLayerMask = false;
        ID3D11ShaderResourceView* layerMask = nullptr;
        ID3D11ShaderResourceView* clip = nullptr;   // альфа-маска (основание клипа или маска группы)
        float clipRect[4] = {0.0f, 0.0f, 1.0f, 1.0f};
        float clipOpacity = 1.0f;
        bool clipInvert = false;
    };

    bool ensureGroupSurface(size_t depth, int width, int height, std::string& error);
    bool drawComposite(const Accumulator& acc, const CompositeDraw& draw, std::string& error);
    bool drawLayer(const Accumulator& acc, const LayerRes& layer, const SceneItem& item, ID3D11ShaderResourceView* clip,
                   const SceneItem* clipItem, std::string& error);
    // Рисует элементы [index..] до конца или до EndGroup (его не потребляет).
    bool compositeRange(size_t& index, Accumulator& acc, size_t depth, std::vector<PendingMask>& masks,
                        std::string& error);
    bool readback(std::vector<uint8_t>& out, std::string& error);
    bool drawCursorRing(ID3D11RenderTargetView* target, std::string& error);

    ComPtr<ID3D11Device> device_;
    ComPtr<ID3D11DeviceContext> context_;
    // D3D11.1: ClearView нужен для очистки только затронутой области холста.
    ComPtr<ID3D11DeviceContext1> context1_;
    D3D_FEATURE_LEVEL featureLevel_ = D3D_FEATURE_LEVEL_11_0;
    bool warp_ = false;
    std::string adapterName_;

    ComPtr<ID3D11VertexShader> quadVs_;
    // Вершинный буфер не нужен: вершины строятся в VS по SV_VertexID.
    ComPtr<ID3D11PixelShader> compositePs_;
    ComPtr<ID3D11PixelShader> presentPs_;
    void drawEditOverlay(ID3D11RenderTargetView* target);
    ComPtr<ID3D11PixelShader> editPs_;
    ComPtr<ID3D11Texture2D> editTexture_;
    ComPtr<ID3D11ShaderResourceView> editSrv_;
    bool editVisible_ = false;
    int editWidth_ = 0, editHeight_ = 0;
    ComPtr<ID3D11PixelShader> onionPs_;
    ComPtr<ID3D11PixelShader> dabPs_;
    ComPtr<ID3D11PixelShader> trianglePs_;
    ComPtr<ID3D11PixelShader> dabAlphaLockPs_;
    ComPtr<ID3D11InputLayout> dabLayout_;
    ComPtr<ID3D11VertexShader> dabVs_;
    ComPtr<ID3D11PixelShader> dabBatchPs_;
    ComPtr<ID3D11PixelShader> dabBatchLockPs_;
    ComPtr<ID3D11Buffer> dabInstances_;
    size_t dabInstanceBytes_ = 0;
    ComPtr<ID3D11Buffer> dabBatchCb_;
    ComPtr<ID3D11Buffer> compositeCb_;
    ComPtr<ID3D11Buffer> presentCb_;
    ComPtr<ID3D11Buffer> dabCb_;
    ComPtr<ID3D11SamplerState> sampler_;
    ComPtr<ID3D11BlendState> opaqueBlend_;
    ComPtr<ID3D11BlendState> alphaBlend_;
    // Кольцо-прицел курсора: инверсия цвета под контуром (INV_DEST_COLOR/INV_SRC_COLOR).
    ComPtr<ID3D11BlendState> ringInvertBlend_;
    ComPtr<ID3D11BlendState> eraseBlend_;

    ComPtr<ID3D11Texture2D> canvasA_;
    ComPtr<ID3D11RenderTargetView> canvasARtv_;
    ComPtr<ID3D11ShaderResourceView> canvasASrv_;
    ComPtr<ID3D11Texture2D> canvasB_;
    ComPtr<ID3D11RenderTargetView> canvasBRtv_;
    ComPtr<ID3D11ShaderResourceView> canvasBSrv_;
    bool canvasReady_ = false;
    // Калька живёт в отдельной текстуре и накладывается в финальном проходе ПОД холст.
    // Раньше она подмешивалась в аккумулятор, поэтому при любой повторной пересборке
    // области альфа копилась и «старый» мазок становился непрозрачным.
    ComPtr<ID3D11Texture2D> onionCanvas_;
    ComPtr<ID3D11RenderTargetView> onionCanvasRtv_;
    ComPtr<ID3D11ShaderResourceView> onionCanvasSrv_;
    bool onionCanvasReady_ = false;
    bool warmedUp_ = false;
    uint64_t warmupMicros_ = 0;
    bool onionCanvasHasContent_ = false;
    bool onionCanvasDirty_ = true;
    // Аккумуляторы холста держат композит прошлого кадра: вне области перерисовки
    // пиксели не трогаются, поэтому мазок не пересобирает весь стек слоёв.
    bool canvasValid_ = false;
    // Готовый композит холста в canvasA_ (не зависит от камеры и фона).
    bool compositeReady_ = false;
    vt::core::Rect compositeClip_{};        // область пересборки на текущий кадр
    bool compositeClipActive_ = false;

    ComPtr<ID3D11Texture2D> frame_;
    ComPtr<ID3D11RenderTargetView> frameRtv_;
    ComPtr<ID3D11ShaderResourceView> frameSrv_;
    ComPtr<ID3D11Texture2D> staging_;
    bool frameReady_ = false;
    bool stagingReady_ = false;
    // Переиспользуемая staging-текстура снимка прямоугольника: одна на рендерер,
    // пересоздаётся только при смене размера прямоугольника (не на каждый штрих).
    ComPtr<ID3D11Texture2D> snapshotStaging_;
    int snapshotWidth_ = 0;
    int snapshotHeight_ = 0;
    int snapshotLayer_ = -1;
    vt::core::Rect snapshotRect_{};
    bool snapshotPending_ = false;
    bool strokeActiveForStats_ = false;
    ComPtr<ID3D11Texture2D> scratch_;
    ComPtr<ID3D11ShaderResourceView> scratchSrv_;
    int scratchWidth_ = 0;
    int scratchHeight_ = 0;
    bool scratchReady_ = false;

    std::unordered_map<int, LayerRes> layers_;
    std::vector<SceneItem> scene_;
    std::vector<GroupSurface> groupSurfaces_;        // по глубине вложенности групп
    std::vector<vt::core::GroupBounds> groupBounds_;  // bbox групп на текущий кадр
    size_t groupBytesInUse_ = 0;                      // занятый бюджет буферов групп
    OnionRes onion_[vt::core::kMaxOnionSlots];
    vt::core::DirtyTracker dirty_;
    vt::core::CameraState camera_;
    float background_[4] = {0.09f, 0.10f, 0.12f, 1.0f};

    int viewportWidth_ = 0;
    int viewportHeight_ = 0;
    int canvasWidth_ = 0;
    int canvasHeight_ = 0;

    std::vector<uint8_t> pixels_;
    uint64_t contentHash_ = 0;

    // Окно: swap chain в формате кадра, чтобы кадр копировался CopyResource без конвертации.
    struct CursorRing {
        bool visible = false;
        float x = 0.0f;
        float y = 0.0f;
        float radius = 0.0f;
        float width = 1.0f;
    } ring_;
    ComPtr<IDXGISwapChain1> swapChain_;
    // Флаги, с которыми создана цепочка (сейчас 0 — без DXGI_SWAP_CHAIN_FLAG_ALLOW_TEARING,
    // см. createSwapChainForWindow в .cpp). Каждый ResizeBuffers обязан получать те же
    // флаги: иначе DXGI молча меняет набор, и Present с флагом tearing становится
    // невалидным вызовом 0x887A0001 — это и был баг раунда 23.
    UINT swapChainFlags_ = 0;
    // Время последнего Present в наносекундах (steady_clock): по нему отличаем «серию
    // кадров при рисовании» от одиночной перерисовки, которой нужен ровный vsync.
    long long lastPresentNs_ = 0;
    void* swapHwnd_ = nullptr;
    int backWidth_ = 0;
    int backHeight_ = 0;
    bool readbackEnabled_ = true;
    ComPtr<ID3D11PixelShader> ringPs_;
    uint64_t textureGeneration_ = 0;
    std::string shaderLog_;
    Stats stats_;
};

}  // namespace vt::d3d11

#endif  // _WIN32
