#include "desktop/ConsoleEncoding.h"
#include "desktop/DesktopRenderHost.h"

#include "render/core/ComposeCore.h"
#include "desktop/ViewportPolicy.h"
#include <chrono>
#ifdef _WIN32
#include <windows.h>
#endif

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <limits>
#include <mutex>
#include <unordered_set>

namespace {
// Оттиски одного instanced draw call: длинный мазок не превращается в тысячи draw call.
constexpr size_t kMaxDabsPerBatch = 8192;
constexpr int kMaxBatchSamples = 4096;

// Флаги сцены те же, что у прежнего GL-рендерера (render/Renderer.h, render/MaskPolicy.h).
// kFlagClipped/kFlagMaskSrc/Masked/MaskInvert = 1/4/8/16; на маркере группы живут
// маски (vt::core::maskpolicy), на слое — клиппинг и собственная маска слоя.
constexpr int kFlagClipped = 1;
constexpr int kFlagMasked = 8;
constexpr int kFlagMaskInvert = 16;
constexpr int kMaxLayerSide = 16384;   // предел текстуры D3D11 FL11_0

std::atomic<int64_t> nextGeneration{1};

// Микросекунды монотонных часов: по ним измеряется подготовка штриха (снятие CPU-копии,
// выделение буферов патча) — то, что раньше происходило прямо на нажатие пера.
uint64_t strokePrepNow() {
    using clock = std::chrono::steady_clock;
    return static_cast<uint64_t>(
        std::chrono::duration_cast<std::chrono::microseconds>(clock::now().time_since_epoch()).count());
}
int64_t freshGeneration() {
    const auto value = nextGeneration.fetch_add(1);
    if (value <= 0 || value == std::numeric_limits<int64_t>::max()) std::abort();
    return value;
}

// Предел **слоя**, а не превью-окна: D3D11 FL11_0 даёт текстуры до 16384 px. Раньше здесь
// стоял 4096, и слой PSD высотой 4527 px не загружался вовсе — документ 4800x7000 не
// открывался с ошибкой «Host layer upload failed».
bool validLayerSize(int w, int h) {
    return w > 0 && h > 0 && w <= kMaxLayerSide && h <= kMaxLayerSide;
}

// Размер самого окна предпросмотра (вейпорт/свапчейн) по-прежнему ограничен разумными 8K.
bool validPreviewSize(int w, int h) {
    return w > 0 && h > 0 && w <= 8192 && h <= 8192;
}

void writeLittleEndianInt(uint8_t* out, int value) {
    out[0] = static_cast<uint8_t>(value & 0xFF);
    out[1] = static_cast<uint8_t>((value >> 8) & 0xFF);
    out[2] = static_cast<uint8_t>((value >> 16) & 0xFF);
    out[3] = static_cast<uint8_t>((value >> 24) & 0xFF);
}

}  // namespace

DesktopRenderHost::DesktopRenderHost() : owner_(std::this_thread::get_id()) { registerRenderHost(this); }
namespace {
std::mutex g_hostMutex;
std::unordered_set<const DesktopRenderHost*> g_liveHosts;
}  // namespace

void registerRenderHost(const DesktopRenderHost* host) {
    if (!host) return;
    const std::lock_guard<std::mutex> lock(g_hostMutex);
    g_liveHosts.insert(host);
}

void unregisterRenderHost(const DesktopRenderHost* host) {
    if (!host) return;
    const std::lock_guard<std::mutex> lock(g_hostMutex);
    g_liveHosts.erase(host);
}

bool isLiveRenderHost(const DesktopRenderHost* host) {
    if (!host) return false;
    const std::lock_guard<std::mutex> lock(g_hostMutex);
    return g_liveHosts.find(host) != g_liveHosts.end();
}

DesktopRenderHost::~DesktopRenderHost() {
    unregisterRenderHost(this);
    renderer_.reset();
}
bool DesktopRenderHost::onOwnerThread() const { return owner_ == std::this_thread::get_id(); }

bool DesktopRenderHost::lostFailure(std::string& error) {
    contextLost_ = true;
    error = "D3D11_DEVICE_LOST: recreate host and reload source; unsaved preview edits are lost";
    return false;
}


bool DesktopRenderHost::initialize(int width, int height, std::string& error, bool triangle) {
    vt::desktop::ensureUtf8ConsoleOutput();
    if (!validPreviewSize(width, height)) {
        error = "invalid preview size (1..8192)";
        return false;
    }
    std::unique_ptr<vt::d3d11::RendererD3D11> renderer;
    if (!vt::d3d11::RendererD3D11::create(renderer, error)) return false;
    renderer_ = std::move(renderer);
    adapterName_ = renderer_->adapterName();
    warp_ = renderer_->usingWarp();
    maxTextureSize_ = std::min(kMaxLayerSide, 16384);
    triangleHost_ = triangle;
    if (!resize(width, height, error)) return false;
    renderer_->setCanvas(1024, 768);
    renderer_->setBackground(0.93f, 0.93f, 0.93f, 1.0f);
    // Буферы Undo-патча выделяются один раз под бюджет истории: раньше первый штрих
    // каждого размера области переводил `patchBefore_.resize()` в новую аллокацию на
    // завершении мазка.
    patchBefore_.reserve(static_cast<size_t>(vt::history::kDefaultPatchBudgetBytes));
    pendingPatch_.reserve(static_cast<size_t>(vt::history::kDefaultPatchBudgetBytes));
    initialized_ = true;
    std::fprintf(stderr, "DesktopRenderHost: D3D11=%s warp=%d\n", adapterName_.c_str(), warp_ ? 1 : 0);
    // Прогрев шейдеров/состояний/ресурсов сразу после создания устройства: иначе первый
    // draw (шрифт композита, оттиск кисти, калька) компилируется драйвером на открытии
    // документа и на первом мазке — это и был «ступор».
    if (!triangle) {
        std::string warmupError;
        const uint64_t warmStart = strokePrepNow();
        if (!renderer_->warmup(warmupError)) {
            std::fprintf(stderr, "[warmup] прогрев не выполнен: %s\n", warmupError.c_str());
        } else {
            warmupMicros_ = strokePrepNow() - warmStart;
            std::fprintf(stderr, "[warmup] GPU-прогрев хоста: %llu us (warp=%d)\n",
                         static_cast<unsigned long long>(warmupMicros_), warp_ ? 1 : 0);
        }
    }
    return true;
}

bool DesktopRenderHost::resize(int width, int height, std::string& error) {
    if (!onOwnerThread()) {
        ++wrongThreadCalls_;
        error = "render host called from wrong thread";
        return false;
    }
    // Нулевой/отрицательный размер — это свёрнутое или ещё не показанное окно (WM_SIZE с 0x0):
    // это не ошибка, ресурсы D3D просто не трогаем, иначе холст падал на ResizeBuffers(0,0).
    const auto viewportAction = vt::desktop::viewportAction(width, height);
    if (viewportAction == vt::desktop::ViewportAction::IgnoreMinimized) {
        std::fprintf(stderr, "[resize] minimized/empty viewport %dx%d ignored\n", width, height);
        return true;
    }
    if (viewportAction == vt::desktop::ViewportAction::Reject || !validPreviewSize(width, height)) {
        error = "invalid preview size (1..8192)";
        return false;
    }
    if (contextLost_) return lostFailure(error);
    if (!renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (width == width_ && height == height_) return true;
    if (!renderer_->resize(width, height, error)) {
        renderer_->classifyDeviceLoss(error);
        return false;
    }
    width_ = width;
    height_ = height;
    frameValid_ = false;
    // Буферы кадра держим в актуальном размере даже в режиме окна, когда пиксели в CPU
    // не читаются: frameData() отдаёт их для геометрии мыши. Пустой буфер раньше
    // приводил к исключению «empty frame buffer» и откату с present-пути.
    const size_t bytes = static_cast<size_t>(width) * static_cast<size_t>(height) * 4u;
    for (auto& buffer : frameBuffers_) buffer.assign(bytes, 0);
    return true;
}

bool DesktopRenderHost::showLayer(int layerId, int width, int height, const unsigned char* rgba, size_t stride,
                                  std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    // Одиночный слой становится и холстом, и сценой: диагностический путь «показать картинку».
    renderer_->setCanvas(width, height);
    if (!uploadLayer(layerId, width, height, rgba, stride, error)) return false;
    vt::d3d11::SceneItem item;
    item.layerId = layerId;
    item.width = static_cast<float>(width);
    item.height = static_cast<float>(height);
    item.opacity = 1.0f;
    std::vector<vt::d3d11::SceneItem> scene;
    scene.push_back(item);
    renderer_->setScene(std::move(scene));
    previewLayer_ = layerId;
    previewWidth_ = width;
    previewHeight_ = height;
    hasPreviewLayer_ = true;
    generation_ = layerGenerations_[layerId];
    return true;
}

bool DesktopRenderHost::uploadLayer(int layerId, int width, int height, const unsigned char* rgba, size_t stride,
                                    std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (contextLost_) return lostFailure(error);
    if (strokeActive_) {
        error = "Cannot replace layer during stroke";
        return false;
    }
    if (layerId < 0) {
        error = "Invalid layer id";
        return false;
    }
    if (!validLayerSize(width, height) || !rgba || stride < static_cast<size_t>(width) * 4) {
        error = "Host layer upload failed (size, budget or buffer)";
        return false;
    }
    pendingPatch_.clear();
    // Глобальную очередь отложенных загрузок хост не трогает: она принадлежит
    // RenderNative-смоуку и проверяется отдельно, слой обновляется только явными
    // пикселями (как и в GL-версии).
    if (!renderer_->uploadLayer(layerId, width, height, rgba, stride, error)) return false;
    // Копия слоя обновляется вместе с текстурой: следующее касание пера возьмёт
    // «before» и пигмент смоука уже из неё, без чтения GPU.
    storeMirror(layerId, width, height, rgba, stride);
    const int64_t gen = freshGeneration();
    layerGenerations_[layerId] = gen;
    layerDimensions_[layerId] = {width, height};
    generation_ = gen;
    if (hasPreviewLayer_ && previewLayer_ == layerId) {
        previewWidth_ = width;
        previewHeight_ = height;
    }
    return true;
}

bool DesktopRenderHost::configureScene(int canvasWidth, int canvasHeight, const int* ops, const float* params,
                                       int itemCount, int activeLayerId, int activeWidth, int activeHeight,
                                       std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (contextLost_) return lostFailure(error);
    if (strokeActive_) {
        error = "Cannot configure scene during stroke";
        return false;
    }
    if (canvasWidth <= 0 || canvasHeight <= 0 || canvasWidth > kMaxLayerSide || canvasHeight > kMaxLayerSide) {
        error = "Invalid canvas dimensions";
        return false;
    }
    if (itemCount < 0 || itemCount > 1024 || (itemCount > 0 && (!ops || !params))) {
        error = "Invalid scene arrays";
        return false;
    }
    for (int i = 0; i < itemCount; ++i) {
        for (int k = 0; k < 8; ++k) {
            if (!std::isfinite(params[i * 8 + k])) {
                error = "Non-finite scene transform";
                return false;
            }
        }
    }
    pendingPatch_.clear();
    if (activeLayerId >= 0) {
        const auto genIt = layerGenerations_.find(activeLayerId);
        const auto dimIt = layerDimensions_.find(activeLayerId);
        if (genIt == layerGenerations_.end() || dimIt == layerDimensions_.end() ||
            dimIt->second.first != activeWidth || dimIt->second.second != activeHeight || activeWidth <= 0 ||
            activeHeight <= 0) {
            error = "Active paint layer is not uploaded with matching dimensions";
            return false;
        }
        previewLayer_ = activeLayerId;
        previewWidth_ = activeWidth;
        previewHeight_ = activeHeight;
        hasPreviewLayer_ = true;
        generation_ = genIt->second;
    } else {
        previewLayer_ = 0;
        previewWidth_ = 0;
        previewHeight_ = 0;
        hasPreviewLayer_ = false;
        generation_ = 0;
    }

    // Сцена: слои снизу вверх и маркеры групп (begin/end). Группа получает свой
    // буфер, если у неё маска, прозрачность < 1 или режим наложения, отличный от
    // Normal/Pass; обычные папки рисуются плоско и не тратят память.
    constexpr int kMaxGroupDepth = 8;   // глубина вложенности: буфер на уровень
    std::vector<vt::core::SceneOp> opStream;
    opStream.reserve(static_cast<size_t>(itemCount));
    int openGroups = 0;
    bool balanced = true;
    for (int i = 0; i < itemCount; ++i) {
        const int op = ops[i * 4];
        vt::core::SceneOp code = vt::core::SceneOp::Layer;
        if (op == 1) {
            code = vt::core::SceneOp::BeginGroup;
            ++openGroups;
        } else if (op == 2) {
            code = vt::core::SceneOp::EndGroup;
            if (openGroups <= 0) {
                balanced = false;
            } else {
                --openGroups;
            }
        } else if (op != 0) {
            balanced = false;   // неизвестный код: сцена плоская
        }
        opStream.push_back(code);
    }
    if (openGroups != 0) balanced = false;
    if (vt::core::maxGroupDepth(opStream) > kMaxGroupDepth) balanced = false;
    // Несбалансированный поток групп не может быть отрисован корректно — падаем
    // в плоскую композицию (изображение целиком, без буферов групп).
    if (!balanced) opStream.assign(opStream.size(), vt::core::SceneOp::Layer);

    std::vector<vt::d3d11::SceneItem> items;
    std::vector<size_t> layerItems;   // индексы слоёв в items (для клиппинга)
    std::vector<bool> clippedFlags;
    items.reserve(opStream.size());
    layerItems.reserve(opStream.size());
    clippedFlags.reserve(opStream.size());
    for (int i = 0; i < itemCount; ++i) {
        const vt::core::SceneOp code = opStream[static_cast<size_t>(i)];
        const int blend = ops[i * 4 + 2];
        const int flags = ops[i * 4 + 3];
        if (code != vt::core::SceneOp::Layer) {
            // Маркер группы: непрозрачность, режим и флаги маски — на нём.
            vt::d3d11::SceneItem marker;
            marker.op = code;
            marker.layerId = -1;
            marker.flags = flags;
            marker.blend = vt::core::blendFromStudioCode(blend);
            marker.opacity = std::clamp(params[i * 8 + 6], 0.0f, 1.0f);
            items.push_back(marker);
            continue;
        }
        const int layerId = ops[i * 4 + 1];
        const float w = params[i * 8];
        const float h = params[i * 8 + 3];
        if (!(w > 0.0f) || !(h > 0.0f)) continue;
        vt::d3d11::SceneItem item;
        item.op = vt::core::SceneOp::Layer;
        item.layerId = layerId;
        item.flags = flags;
        item.blend = vt::core::blendFromStudioCode(blend);
        item.opacity = std::clamp(params[i * 8 + 6], 0.0f, 1.0f);
        item.visible = item.opacity > 0.0f;
        item.useMask = (flags & kFlagMasked) != 0;
        item.invertMask = (flags & kFlagMaskInvert) != 0;
        item.x = params[i * 8 + 4];
        item.y = params[i * 8 + 5];
        item.width = w;
        item.height = h;
        layerItems.push_back(items.size());
        items.push_back(item);
        // Слой-маска (kFlagMaskSrc) рисуется внутри своей группы: он и есть маска.
        clippedFlags.push_back((flags & kFlagClipped) != 0);
    }

    // Клиппинг: -1 — слой без клиппинга, иначе id и непрозрачность основания.
    // Слой с клиппингом без основания не рисуется (как в CPU-композиторе экспорта).
    const std::vector<vt::core::ClipRef> clips = vt::core::resolveClips(clippedFlags);
    for (size_t i = 0; i < layerItems.size() && i < clips.size(); ++i) {
        vt::d3d11::SceneItem& item = items[layerItems[i]];
        if (!clips[i].clipped) continue;
        const int base = clips[i].baseIndex;   // индекс в списке слоёв
        if (base < 0 || static_cast<size_t>(base) >= layerItems.size()) {
            item.visible = false;
            continue;
        }
        // Скрытое или полностью прозрачное основание не рисует и клиппированный слой.
        const vt::d3d11::SceneItem& baseItem = items[layerItems[static_cast<size_t>(base)]];
        if (!baseItem.visible || baseItem.opacity <= 0.0f) {
            item.visible = false;
            continue;
        }
        item.clipLayerId = baseItem.layerId;
        item.clipOpacity = baseItem.opacity;
    }
    renderer_->setCanvas(canvasWidth, canvasHeight);
    renderer_->setScene(std::move(items));
    return true;
}

bool DesktopRenderHost::dropLayers(const int* ids, int count, std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (contextLost_) return lostFailure(error);
    if (strokeActive_) {
        error = "Cannot drop layers during stroke";
        return false;
    }
    if (count < 0 || (count > 0 && !ids)) {
        error = "Invalid layer ID list";
        return false;
    }
    for (int i = 0; i < count; ++i) {
        renderer_->dropLayer(ids[i]);
        discardMirror(ids[i]);
        layerGenerations_.erase(ids[i]);
        layerDimensions_.erase(ids[i]);
        if (hasPreviewLayer_ && previewLayer_ == ids[i]) {
            hasPreviewLayer_ = false;
            previewWidth_ = previewHeight_ = 0;
            generation_ = 0;
        }
    }
    // Сцена больше не ссылается на удалённые слои: пересобирать её будет configureScene.
    renderer_->setScene({});
    pendingPatch_.clear();
    return true;
}

bool DesktopRenderHost::clearAllLayers(std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (contextLost_) return lostFailure(error);
    if (strokeActive_) {
        error = "Cannot clear layers during stroke";
        return false;
    }
    renderer_->clearLayers();
    mirrors_.clear();
    mirrorBytes_ = 0;
    renderer_->clearOnion();
    renderer_->setScene({});
    layerGenerations_.clear();
    layerDimensions_.clear();
    hasPreviewLayer_ = false;
    previewLayer_ = 0;
    previewWidth_ = previewHeight_ = 0;
    generation_ = 0;
    pendingPatch_.clear();
    return true;
}

bool DesktopRenderHost::readLayerPixels(int layerId, std::vector<uint8_t>& out, int& w, int& h, std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (contextLost_) return lostFailure(error);
    if (strokeActive_) {
        error = "Cannot read layer pixels during stroke";
        return false;
    }
    // После upload/replace и готового патча зеркало совпадает с текстурой.
    // Пока after ещё в staging, зеркало содержит before и не годится для правки.
    if (!patchPending_ || patchLayer_ != layerId) {
        if (auto* mirror = mirrorFor(layerId)) {
            w = mirror->width;
            h = mirror->height;
            out = mirror->pixels;
            return true;
        }
    }
    if (!renderer_->readLayer(layerId, out, w, h, error)) return false;
    return true;
}

bool DesktopRenderHost::setPaintStyle(float r, float g, float b, float opacity, bool alphaLock, std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (!std::isfinite(r) || !std::isfinite(g) || !std::isfinite(b) || !std::isfinite(opacity)) {
        error = "Non-finite paint style";
        return false;
    }
    paintR_ = std::clamp(r, 0.0f, 1.0f);
    paintG_ = std::clamp(g, 0.0f, 1.0f);
    paintB_ = std::clamp(b, 0.0f, 1.0f);
    paintOpacity_ = std::clamp(opacity, 0.01f, 1.0f);
    paintAlphaLock_ = alphaLock;
    return true;
}

bool DesktopRenderHost::setCameraView(float zoom, float panX, float panY, float rotDeg, bool flipX, bool flipY,
                                      std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (contextLost_) return lostFailure(error);
    if (strokeActive_) {
        error = "Cannot update camera during stroke";
        return false;
    }
    if (!std::isfinite(zoom) || zoom <= 0.02f || zoom > 64.0f || !std::isfinite(panX) || !std::isfinite(panY) ||
        !std::isfinite(rotDeg) || std::abs(panX) > 1000000.0f || std::abs(panY) > 1000000.0f) {
        error = "Invalid camera parameters";
        return false;
    }
    vt::core::CameraState camera;
    camera.zoom = zoom;
    camera.panX = panX;
    camera.panY = panY;
    camera.rotationDeg = rotDeg;
    camera.flipX = flipX;
    camera.flipY = flipY;
    renderer_->setCamera(camera);
    return true;
}

std::string DesktopRenderHost::frameStats() const {
    if (!renderer_) return "renderer=нет";
    const auto& stats = renderer_->stats();
    const uint64_t layerBytes = renderer_->layerTextureBytesForDiagnostics();
    char buffer[1024];
    std::snprintf(buffer, sizeof(buffer),
                  "слоёв=%d отсечено=%d калька=%d групп=%d/плоско=%d регион=%d%s полных=%llu по области=%llu "
                  "только-вывод=%llu%s readback=%llu layer-readback=%llu history-readback=%llu "
                  "snapshot-poll=%llu штрих-readback=%llu кэш-слоя=%llu промах-кэша=%llu "
                  "чужой-поток=%llu без-Undo=%llu калька-вывод=%llu калька-обновл=%llu калька-полных=%llu "
                  "подготовка=%llu us прогрев=%llu us present=%llu ресурсы-слоёв=%llu/%llu KiB "
                  "живой-забор=%llu живой-оттисков=%d полных-причин=force:%llu/новый:%llu/кадр:%llu/область:%llu "
                  "frame=%llu us",
                  stats.compositedLayers, stats.skippedLayers, stats.onionLayers, stats.groupBuffers,
                  stats.flatGroups, stats.lastRegionArea, stats.lastRedrawPartial ? "(частично)" : "(полностью)",
                  static_cast<unsigned long long>(stats.fullRedraws),
                  static_cast<unsigned long long>(stats.partialRedraws),
                  static_cast<unsigned long long>(stats.presentOnlyFrames),
                  stats.lastPresentOnly ? "(камера)" : "",
                  static_cast<unsigned long long>(stats.readbacks),
                  static_cast<unsigned long long>(stats.layerReadbacks),
                  static_cast<unsigned long long>(stats.historySnapshots),
                  static_cast<unsigned long long>(stats.snapshotPolls),
                  static_cast<unsigned long long>(stats.strokeReadbacks),
                  static_cast<unsigned long long>(mirrors_.size()),
                  static_cast<unsigned long long>(mirrorFallbacks_),
                  static_cast<unsigned long long>(wrongThreadCalls_),
                  static_cast<unsigned long long>(historySkipped_),
                  static_cast<unsigned long long>(stats.onionOverlayFrames),
                  static_cast<unsigned long long>(stats.onionOverlayUpdates),
                  static_cast<unsigned long long>(stats.onionFullRepaints),
                  static_cast<unsigned long long>(lastStrokePrepMicros_),
                  static_cast<unsigned long long>(warmupMicros_),
                  static_cast<unsigned long long>(stats.presents),
                  static_cast<unsigned long long>(renderer_->layerTextureCountForDiagnostics()),
                  static_cast<unsigned long long>(layerBytes / 1024),
                  static_cast<unsigned long long>(smudgeLiveCells_),
                  liveStamps_.size(),
                  static_cast<unsigned long long>(stats.fullRedrawForced),
                  static_cast<unsigned long long>(stats.fullRedrawNewCanvas),
                  static_cast<unsigned long long>(stats.fullRedrawFrame),
                  static_cast<unsigned long long>(stats.fullRedrawRegion),
                  static_cast<unsigned long long>(lastFrameMicros_));
    return std::string(buffer);
}

bool DesktopRenderHost::setCanvasBackground(float r, float g, float b, float a, std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (!std::isfinite(r) || !std::isfinite(g) || !std::isfinite(b) || !std::isfinite(a)) {
        error = "Invalid background color";
        return false;
    }
    renderer_->setBackground(std::clamp(r, 0.0f, 1.0f), std::clamp(g, 0.0f, 1.0f), std::clamp(b, 0.0f, 1.0f),
                             std::clamp(a, 0.0f, 1.0f));
    return true;
}

int DesktopRenderHost::sampleScreenPixel(int x, int y, std::string& error) {
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return 0;
    }
    if (contextLost_) {
        lostFailure(error);
        return 0;
    }
    if (renderer_->presentsToWindow()) {
        // Пипетка — единственный путь, которому нужны пиксели в CPU. Кадр уже нарисован,
        // поэтому читаем его без перерисовки и не включаем readback в горячем пути.
        std::string readbackError;
        if (!renderer_->readbackFrame(readbackError)) {
            // Ноль без ошибки раньше означал «цвет прозрачный» и красил кисть в чёрный.
            error = readbackError.empty() ? "пипетка: кадр недоступен" : readbackError;
            return 0;
        }
        return vt::core::argbAt(renderer_->pixels(), width_, height_, x, y);
    }
    return vt::core::argbAt(frameBuffers_[frontBuffer_], width_, height_, x, y);
}

bool DesktopRenderHost::uploadOnionFrame(int slot, int width, int height, const unsigned char* rgba, size_t stride,
                                         float tintR, float tintG, float tintB, float alpha, std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (contextLost_) return lostFailure(error);
    if (strokeActive_) {
        error = "Cannot update onion frames during stroke";
        return false;
    }
    if (!renderer_->uploadOnion(slot, width, height, rgba, stride, error)) return false;
    vt::d3d11::OnionLayer layer;
    layer.active = true;
    layer.tint[0] = tintR;
    layer.tint[1] = tintG;
    layer.tint[2] = tintB;
    layer.alpha = std::clamp(alpha, 0.0f, 1.0f);
    if (slot >= 0 && slot < vt::core::kMaxOnionSlots) {
        onionSlots_[slot] = layer;
        renderer_->setOnionSlot(slot, onionSlots_[slot]);
    }
    return true;
}

void DesktopRenderHost::clearOnionFrames() {
    if (!onOwnerThread()) return;   // нет буфера ошибок: просто игнорируем чужой поток
    for (vt::d3d11::OnionLayer& slot : onionSlots_) slot = vt::d3d11::OnionLayer{};
    if (renderer_) renderer_->clearOnion();
}

bool DesktopRenderHost::renderFrame(bool& needsMore, std::string& error) {
    if (!onOwnerThread()) {
        ++wrongThreadCalls_;
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (contextLost_) return lostFailure(error);
    needsMore = false;
    const bool presenting = renderer_->presentsToWindow();
    const int back = frontBuffer_ ^ 1;
    bool redrawn = false;
    if (triangleHost_) {
        if (!renderer_->renderDiagnostic(0.0f, frameBuffers_[back], error)) {
            renderer_->classifyDeviceLoss(error);
            return false;
        }
        redrawn = true;
    } else if (presenting) {
        // В режиме окна кадр остаётся на видеокарте: во внутренний буфер пикселей не читаем.
        redrawn = renderer_->render(!frameValid_, error);
        if (!redrawn && !error.empty()) { renderer_->classifyDeviceLoss(error); return false; }
    } else {
        redrawn = renderer_->render(!frameValid_, frameBuffers_[back], error);
        if (!redrawn && !error.empty()) { renderer_->classifyDeviceLoss(error); return false; }
    }
    if (pendingMirrorPrefetch_ >= 0 && !strokeActive_) {
        // Кадр уже готов: снимаем CPU-копию слоя сейчас, а не на следующем нажатии пера.
        const int prefetchLayer = pendingMirrorPrefetch_;
        pendingMirrorPrefetch_ = -1;
        std::string prefetchError;
        prefetchStrokeMirror(prefetchLayer, prefetchError);
    }
    if (presenting) {
        // Даже неизменившийся кадр презентуется: мог сдвинуться курсор кисти, и кольцо
        // рисуется уже в back buffer, не меняя содержимого холста.
        if (!renderer_->presentFrame(error)) { renderer_->classifyDeviceLoss(error); return false; }
        if (redrawn) {
            redrewLastFrame_ = true;
            frameValid_ = true;
            ++frameCounter_;
        }
        return true;
    }
    if (!redrawn) return true;   // кадр не менялся: буферы не трогаем
    redrewLastFrame_ = true;
    frameValid_ = true;
    frontBuffer_ = back;
    frameHash_ = renderer_->contentHash();
    ++frameCounter_;
    return true;
}

bool DesktopRenderHost::attachPresentSurface(void* hwnd, std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (!renderer_->attachSwapChain(hwnd, error)) return false;
    // Пиксели в CPU нужны только по запросу; кадр презентуется напрямую.
    renderer_->setReadbackEnabled(false);
    frameValid_ = false;
    return true;
}

void DesktopRenderHost::detachPresentSurface() {
    if (renderer_) renderer_->detachSwapChain();
    // Возврат на CPU-кадр: пока кадр жил в окне, пиксели в CPU не обновлялись. Без сброса
    // frameValid_ следующий кадр считался бы «не изменившимся» и не перезаписывал буферы —
    // на экран попадал старый (возможно, другого размера) кадр: «мусор вместо холста».
    frameValid_ = false;
    for (auto& buffer : frameBuffers_) std::fill(buffer.begin(), buffer.end(), 0u);
}

bool DesktopRenderHost::presentsToWindow() const {
    return renderer_ && renderer_->presentsToWindow();
}

bool DesktopRenderHost::setEditOverlay(const uint8_t* bgra, int width, int height, bool present,
                                       std::string& error) {
    if (!onOwnerThread() || !initialized_ || !renderer_ || contextLost_) {
        error = "Edit overlay: render host unavailable or wrong thread";
        return false;
    }
    if (!renderer_->setEditOverlay(bgra, width, height, error)) return false;
    // Повторяем только готовый кадр. При возврате скрытого слоя кадр закажет refreshComposite.
    return !present || !frameValid_ || !renderer_->presentsToWindow() || renderer_->presentFrame(error);
}

void DesktopRenderHost::setCursorRing(bool visible, float x, float y, float radius, float width) {
    if (renderer_) renderer_->setCursorRing(visible, x, y, radius, width);
}

bool DesktopRenderHost::presentCursorRing(std::string& error) {
    if (!onOwnerThread()) {
        ++wrongThreadCalls_;
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (contextLost_) return lostFailure(error);
    // Без привязанной поверхности кольцо рисует AWT — здесь делать нечего.
    if (!renderer_->presentsToWindow() || !frameValid_) return true;
    return renderer_->presentFrame(error);
}

bool DesktopRenderHost::presentInteractiveFrame(std::string& error) {
    if (!onOwnerThread()) {
        ++wrongThreadCalls_;
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) return true;
    if (contextLost_) return lostFailure(error);
    if (!renderer_->presentsToWindow()) return true;
    return renderer_->presentStretchedFrame(error);
}

bool DesktopRenderHost::render(std::vector<unsigned char>& pixels, bool& needsMore, std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    const auto started = std::chrono::steady_clock::now();
    if (!renderFrame(needsMore, error)) return false;
    const std::vector<uint8_t>& frame = frameBuffers_[frontBuffer_];
    pixels.assign(frame.begin(), frame.end());
    lastFrameMicros_ = static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::microseconds>(
        std::chrono::steady_clock::now() - started).count());
    return true;
}

bool DesktopRenderHost::renderTriangle(std::vector<unsigned char>& pixels, float angle, std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (contextLost_) return lostFailure(error);
    const int back = frontBuffer_ ^ 1;
    if (!renderer_->renderDiagnostic(angle, frameBuffers_[back], error)) return false;
    redrewLastFrame_ = true;
    frameValid_ = true;
    frontBuffer_ = back;
    frameHash_ = renderer_->contentHash();
    ++frameCounter_;
    const std::vector<uint8_t>& frame = frameBuffers_[frontBuffer_];
    pixels.assign(frame.begin(), frame.end());
    return true;
}

int DesktopRenderHost::replaceLayerChecked(int id, int width, int height, const unsigned char* rgba,
                                           std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return 0;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return -99;
    }
    if (contextLost_) {
        lostFailure(error);
        return -99;
    }
    if (!rgba || width <= 0 || height <= 0 || width > 4096 || height > 4096) {
        error = "Invalid replacement buffer";
        return -99;
    }
    if (strokeActive_) {
        // -3: замена запрещена во время штриха (контракт прежнего рендерера, проверяется
        // смоуком `PenHostSmoke`). Барьер здесь не ставится намеренно: живой штрих нельзя
        // фиксировать под работающим пером. Вызывающая сторона (RendererPreview) сначала
        // закрывает штрих через `flushStrokeBarrier()` и повторяет замену.
        error = "Cannot replace layer during stroke";
        return -3;
    }
    const bool ok = renderer_->uploadLayer(id, width, height, rgba, static_cast<size_t>(width) * 4, error);
    if (ok) {
        // CPU-копия слоя: источник «before» для Undo и пигмента для смоука. Копирование
        // идёт из уже полученного буфера, то есть GPU не читается.
        storeMirror(id, width, height, rgba, static_cast<size_t>(width) * 4);
        const int64_t gen = freshGeneration();
        layerGenerations_[id] = gen;
        layerDimensions_[id] = {width, height};
        if (hasPreviewLayer_ && id == previewLayer_) {
            generation_ = gen;
            previewWidth_ = width;
            previewHeight_ = height;
        }
        pendingPatch_.clear();
        return 0;
    }
    if (hasPreviewLayer_ && id == previewLayer_) {
        generation_ = freshGeneration();
        layerGenerations_[id] = generation_;
        pendingPatch_.clear();
    }
    return -1;
}

int64_t DesktopRenderHost::layerGeneration(int layerId) const {
    if (!onOwnerThread() || contextLost_) return 0;
    const auto it = layerGenerations_.find(layerId);
    return it == layerGenerations_.end() ? 0 : it->second;
}

bool DesktopRenderHost::copyShaderVerified(std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (contextLost_) return lostFailure(error);
    // Как и прежний копирующий шейдер, путь мазка считается проверенным после первого оттиска.
    return copyShaderReady_ && renderer_->valid();
}

bool DesktopRenderHost::injectContextLossForSmoke(std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    contextLost_ = true;
    return true;
}

// ------------------------------------------------- CPU-копия слоя (кэш тайлов)
//
// Копия нужна для двух вещей: «before»-пиксели Undo-патча и пигмент для смоука. Она
// заполняется тем, что и так приходит в нативную часть при загрузке слоя (никакого
// GPU-чтения), и обновляется патчами. Бюджет ограничен, вытеснение — LRU.
constexpr size_t kMirrorBudgetBytes = 320u * 1024u * 1024u;

DesktopRenderHost::LayerMirror* DesktopRenderHost::mirrorFor(int layerId) {
    const auto it = mirrors_.find(layerId);
    if (it == mirrors_.end()) return nullptr;
    it->second.stamp = ++mirrorTick_;
    return &it->second;
}

void DesktopRenderHost::evictMirrors(size_t incomingBytes) {
    if (mirrorBytes_ + incomingBytes <= kMirrorBudgetBytes) return;
    while (!mirrors_.empty() && mirrorBytes_ + incomingBytes > kMirrorBudgetBytes) {
        auto victim = mirrors_.begin();
        for (auto it = mirrors_.begin(); it != mirrors_.end(); ++it) {
            if (it->second.stamp < victim->second.stamp) victim = it;
        }
        mirrorBytes_ -= victim->second.pixels.size();
        mirrors_.erase(victim);
    }
}

void DesktopRenderHost::discardMirror(int layerId) {
    auto it = mirrors_.find(layerId);
    if (it == mirrors_.end()) return;
    mirrorBytes_ -= it->second.pixels.size();
    mirrors_.erase(it);
}

void DesktopRenderHost::storeMirror(int layerId, int width, int height, const unsigned char* rgba,
                                    size_t stride) {
    if (layerId < 0 || width <= 0 || height <= 0 || !rgba) return;
    const size_t rowBytes = static_cast<size_t>(width) * 4;
    if (stride < rowBytes) return;
    const size_t bytes = rowBytes * static_cast<size_t>(height);
    discardMirror(layerId);
    evictMirrors(bytes);
    LayerMirror mirror;
    mirror.width = width;
    mirror.height = height;
    mirror.stamp = ++mirrorTick_;
    mirror.pixels.resize(bytes);
    if (stride == rowBytes) {
        std::memcpy(mirror.pixels.data(), rgba, bytes);
    } else {
        for (int y = 0; y < height; ++y) {
            std::memcpy(mirror.pixels.data() + static_cast<size_t>(y) * rowBytes,
                        rgba + static_cast<size_t>(y) * stride, rowBytes);
        }
    }
    mirrorBytes_ += bytes;
    mirrors_.emplace(layerId, std::move(mirror));
}

bool DesktopRenderHost::ensureMirror(int layerId, std::string& error) {
    if (mirrorFor(layerId) != nullptr) return true;
    // Копии нет — единственный случай, когда нужен полный readLayer: раньше он был
    // обязательным на КАЖДОМ штрихе, теперь случается один раз на слой (кэш). Это не
    // чтение горячего пути рисования, поэтому счётчик [штрих-readback] не растёт;
    // промах виден отдельно, как `промах-кэша=`.
    const bool strokeActive = strokeActive_;
    renderer_->setStrokeActiveForStats(false);
    std::vector<uint8_t> pixels;
    int w = 0, h = 0;
    const bool ok = renderer_->readLayer(layerId, pixels, w, h, error);
    renderer_->setStrokeActiveForStats(strokeActive);
    if (!ok) return false;
    ++mirrorFallbacks_;
    storeMirror(layerId, w, h, pixels.data(), static_cast<size_t>(w) * 4);
    return true;
}

/**
 * Обновляет CPU-копию прямоугольником.
 *
 * `rgba` — **плотный** буфер `w x h` (строка `w * 4`), начало которого соответствует
 * точке (x, y) слоя. Это и есть формат патча и `uploadLayerRegion`, поэтому смещение
 * источника считается от угла прямоугольника, а не от начала буфера.
 */
void DesktopRenderHost::updateMirrorRect(int layerId, int x, int y, int w, int h,
                                         const unsigned char* rgba) {
    LayerMirror* mirror = mirrorFor(layerId);
    if (!mirror || !rgba || w <= 0 || h <= 0) return;
    const int x0 = std::max(0, x);
    const int y0 = std::max(0, y);
    const int x1 = std::min(x + w, mirror->width);
    const int y1 = std::min(y + h, mirror->height);
    if (x1 <= x0 || y1 <= y0) return;
    const size_t srcStride = static_cast<size_t>(w) * 4;
    const size_t rowBytes = static_cast<size_t>(x1 - x0) * 4;
    for (int row = y0; row < y1; ++row) {
        const unsigned char* src = rgba + static_cast<size_t>(row - y) * srcStride +
                                   static_cast<size_t>(x0 - x) * 4;
        std::memcpy(mirror->pixels.data() +
                        (static_cast<size_t>(row) * static_cast<size_t>(mirror->width) +
                         static_cast<size_t>(x0)) * 4,
                    src, rowBytes);
    }
}

bool DesktopRenderHost::restoreMirrorRect(int layerId, const vt::core::Rect& dirty, std::string& error) {
    LayerMirror* mirror = mirrorFor(layerId);
    if (!mirror) {
        // Без копии вернуть слой нечем: раньше здесь был `strokeBefore_`, который как раз
        // и стоил полного чтения слоя на каждом штрихе. Штрих отменяется, слой помечается
        // как изменившийся — история не фиксируется.
        error = "stroke rollback: no CPU mirror for layer";
        return false;
    }
    const vt::core::Rect rect = vt::core::clipToCanvas(dirty, mirror->width, mirror->height);
    if (rect.empty()) return true;
    const size_t rowBytes = static_cast<size_t>(rect.width()) * 4;
    std::vector<uint8_t> region(rowBytes * static_cast<size_t>(rect.height()));
    for (int row = 0; row < rect.height(); ++row) {
        std::memcpy(region.data() + static_cast<size_t>(row) * rowBytes,
                    mirror->pixels.data() +
                        (static_cast<size_t>(rect.y0 + row) * static_cast<size_t>(mirror->width) +
                         static_cast<size_t>(rect.x0)) * 4,
                    rowBytes);
    }
    return renderer_->uploadLayerRegion(layerId, rect.x0, rect.y0, rect.width(), rect.height(), region.data(),
                                        rowBytes, error);
}

void DesktopRenderHost::smudgePickup(float x, float y, float radius) {
    if (strokeLayer_ < 0) return;
    LayerMirror* mirror = mirrorFor(strokeLayer_);
    if (!mirror) return;
    // Забор идёт из CPU-копии слоя **плюс** журнал оттисков текущего штриха: повторный
    // проход по уже размазанному месту обязан видеть собственную работу кисти, но читать
    // слой с GPU для этого нельзя (readback=0 на всём цикле штриха).
    int liveCells = 0;
    if (!vt::smudge::pickUpLive(mirror->pixels.data(), mirror->width, mirror->height, x, y, radius,
                                liveStamps_, smudgeGrid_, &liveCells)) {
        return;
    }
    smudgeLiveCells_ += static_cast<uint64_t>(std::max(0, liveCells));
    if (!smudgeStarted_) {
        // Первый забор: кисть набирает пигмент под собой. Дальше он тащится по траектории.
        smudgeCarrier_.set(smudgeGrid_);
        smudgeStarted_ = true;
    } else {
        smudgeCarrier_.merge(smudgeGrid_, smudgeParams_.sanitized().pickupWeight);
    }
    smudgeLastPickupX_ = x;
    smudgeLastPickupY_ = y;
}

bool DesktopRenderHost::captureStrokeBefore(std::string& error) {
    if (strokeLayer_ < 0) return true;
    renderer_->clearLayerDirty(strokeLayer_);   // прямоугольник патча считается заново
    // Никакого чтения слоя: «before» живёт в CPU-копии, которая обновляется загрузками
    // слоёв и завершёнными патчами. Если копии ещё нет — она снимается один раз.
    if (!ensureMirror(strokeLayer_, error)) return false;
    int width = 0, height = 0;
    if (renderer_->layerSize(strokeLayer_, &width, &height)) {
        strokeWidth_ = width;
        strokeHeight_ = height;
    }
    // Смоук стартует с забора пигмента из-под кисти на первом оттиске.
    smudgeStarted_ = false;
    smudgeCarrier_.reset();
    // Новый штрих — новый журнал оттисков: копия слоя на этот момент актуальна.
    liveStamps_.clear();
    smudgeLiveCells_ = 0;
    return true;
}

bool DesktopRenderHost::penEvent(int phase, int pointerId, int pointerType, int tool, float x, float y,
                                 float pressure, float tiltX, float tiltY, float radius, std::string& error) {
    if (!onOwnerThread()) {
        ++wrongThreadCalls_;
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (contextLost_) return lostFailure(error);
    // Инструменты: 0 — кисть, 1 — ластик, 2 — маркер, 3 — смоук (перенос пигмента).
    if (phase < 0 || phase > 3 || pointerId < 0 || pointerType < 0 || pointerType > 2 || tool < 0 || tool > 3 ||
        !std::isfinite(x) || !std::isfinite(y) || std::abs(x) > 1000000.0f || std::abs(y) > 1000000.0f ||
        !std::isfinite(pressure) || pressure < 0.0f || pressure > 1.0f || !std::isfinite(tiltX) ||
        !std::isfinite(tiltY) || std::abs(tiltX) > 90.0f || std::abs(tiltY) > 90.0f || !std::isfinite(radius) ||
        radius <= 0.0f || radius > 2048.0f) {
        error = "Invalid pen event";
        return false;
    }
    if (!hasPreviewLayer_) {
        error = "No preview layer";
        return false;
    }
    if (phase == 0 ? strokeActive_
                   : (!strokeActive_ || pointerId != strokePointer_ || pointerType != strokeType_ ||
                      tool != strokeTool_)) {
        error = "Invalid pointer sequence";
        return false;
    }

    if (phase == 0) {
        if (patchPending_) {
            // Предыдущий штрих отдал снимок, но пиксели ещё ехали с GPU. Один опрос без
            // ожидания: обычно копия маленького прямоугольника уже готова.
            std::string pollError;
            pollStrokePatch(pollError);
            if (patchPending_) {
                std::fprintf(stderr, "[history] патч предыдущего штриха не готов — шаг Undo пропущен\n");
                discardMirror(patchLayer_);
                patchPending_ = false;
                patchBefore_.clear();
                patchRect_ = vt::core::Rect{};
                patchLayer_ = -1;
            }
        }
        pendingPatch_.clear();
        patchPending_ = false;
        // Пока штрих активен, счетчик [strokeReadbacks] обязан оставаться нулевым:
        // ни одного GPU->CPU чтения в горячем пути рисования.
        renderer_->setStrokeActiveForStats(true);
        smudgeStarted_ = false;
        smudgeLastDabX_ = x;
        smudgeLastDabY_ = y;
        smudgeLastPickupX_ = x;
        smudgeLastPickupY_ = y;
        strokeActive_ = true;
        strokePointer_ = pointerId;
        strokeType_ = pointerType;
        strokeTool_ = tool;
        strokeLayer_ = previewLayer_;
        strokeWidth_ = previewWidth_;
        strokeHeight_ = previewHeight_;
        const uint64_t prepStart = strokePrepNow();
        const bool prepared = captureStrokeBefore(error);
        lastStrokePrepMicros_ = strokePrepNow() - prepStart;
        if (!prepared) {
            strokeActive_ = false;
            return false;
        }
        if (lastStrokePrepMicros_ > 2000ull) {
            std::fprintf(stderr, "[stroke] подготовка штриха заняла %llu us (копия слоя/буферы)\n",
                         static_cast<unsigned long long>(lastStrokePrepMicros_));
        }
    }

    const float effectivePressure = vt::desktopstroke::effectiveStrokePressure(pointerType, pressure);
    // Отклик на нажим: кривая + влияние на размер/непрозрачность (окно Settings).
    const float shaped = pressureShaped(effectivePressure);
    const float opacity = tool == 2 && pointerType == 0
                              ? vt::desktopstroke::markerOpacity(shaped, tiltX, tiltY)
                              : pressureOpacityFactor(shaped);
    const float shapedRadius = std::max(0.35f, radius * pressureRadiusFactor(shaped));
    const vt::desktopstroke::Sample sample{x, y, opacity, shapedRadius};
    // Радиус и наклон запоминаются штрихом: пачка MOVE-сэмплов приходит без них.
    strokeRadius_ = radius;
    strokeTiltX_ = tiltX;
    strokeTiltY_ = tiltY;

    if (phase == 0 || phase == 1 || phase == 2) {
        if (phase == 0) {
            previousStrokeSample_ = vt::desktopstroke::Sample{x, y, opacity, shapedRadius};
            // Первый оттиск тоже с компенсацией перекрытия: иначе в начале мазка
            // оставалась тёмная «клякса» на всю ширину кисти.
            strokeStartX_ = x;
            strokeStartY_ = y;
            strokeStartRadius_ = shapedRadius;
            strokeStartOpacity_ = opacity;
            strokeMoved_ = false;
            if (!appendStrokeDab(x, y, shapedRadius, opacity, error, /*accumulate=*/true) || !flushStrokeDabs(error)) {
                strokeActive_ = false;
                return false;
            }
        } else if (!strokeSampleDabs(sample, shapedRadius, error) || !flushStrokeDabs(error)) {
            strokeActive_ = false;
            return false;
        }
    }
    if (phase == 2 && !strokeMoved_) {
        // Штрих не сдвинулся — это тап. Ему нужна полная альфа одного оттиска,
        // иначе он был бы почти невидим (1/16 от заданной непрозрачности).
        if (!appendStrokeDab(strokeStartX_, strokeStartY_, strokeStartRadius_, strokeStartOpacity_, error,
                             /*accumulate=*/false) ||
            !flushStrokeDabs(error)) {
            strokeActive_ = false;
            return false;
        }
    }

    if (phase == 2 || phase == 3) {
        renderer_->setStrokeActiveForStats(false);
        if (phase == 3) {
            // Отмена штриха: возвращаем ТОЛЬКО грязный прямоугольник по CPU-копии.
            // Раньше здесь был полный `uploadLayer` из `strokeBefore_` (134 МБ), который
            // сам требовал полного чтения слоя в начале каждого штриха.
            const auto dirty = renderer_->dirty().layerRect(strokeLayer_);
            if (!restoreMirrorRect(strokeLayer_, dirty, error)) {
                // Копии нет — штрих не отменяем молча: сообщаем и завершаем как есть.
                std::fprintf(stderr, "[stroke] отмена без CPU-копии: %s\n", error.c_str());
            }
        }
        const bool committed = commitStrokePatch(phase, error);
        strokeActive_ = false;
        strokePointer_ = strokeType_ = strokeTool_ = -1;
        strokeLayer_ = -1;
        smudgeStarted_ = false;
        if (!committed) return false;
    }
    return true;
}

bool DesktopRenderHost::setBrushHardness(float hardness, std::string& error) {
    if (!std::isfinite(hardness)) {
        error = "жёсткость кисти: не число";
        return false;
    }
    brushHardness_ = std::clamp(hardness, 0.0f, 1.0f);
    return true;
}

bool DesktopRenderHost::setSmudgeParams(float strength, float lengthPx, float spacingPx,
                                       float pressureInfluence, std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    if (!std::isfinite(strength) || !std::isfinite(lengthPx) || !std::isfinite(spacingPx) ||
        !std::isfinite(pressureInfluence)) {
        error = "Invalid smudge parameters";
        return false;
    }
    vt::smudge::Params params;
    params.strength = strength;
    params.lengthPx = lengthPx;
    params.spacingPx = spacingPx;
    params.pressureInfluence = pressureInfluence;
    smudgeParams_ = params.sanitized();
    return true;
}

bool DesktopRenderHost::setPressureResponse(float gamma, float sizeInfluence, float alphaInfluence,
                                           std::string& error) {
    if (!std::isfinite(gamma) || !std::isfinite(sizeInfluence) || !std::isfinite(alphaInfluence) ||
        gamma < 0.1f || gamma > 4.0f || sizeInfluence < 0.0f || sizeInfluence > 1.0f ||
        alphaInfluence < 0.0f || alphaInfluence > 1.0f) {
        error = "Invalid pressure response";
        return false;
    }
    pressureGamma_ = gamma;
    pressureSize_ = sizeInfluence;
    pressureAlpha_ = alphaInfluence;
    return true;
}

float DesktopRenderHost::pressureShaped(float pressure) const {
    if (!std::isfinite(pressure)) return 0.0f;
    const float p = std::clamp(pressure, 0.0f, 1.0f);
    if (std::abs(pressureGamma_ - 1.0f) < 1e-4f) return p;
    return std::pow(p, pressureGamma_);
}

float DesktopRenderHost::pressureOpacityFactor(float shaped) const {
    return std::clamp(1.0f - pressureAlpha_ * (1.0f - shaped), 0.0f, 1.0f);
}

float DesktopRenderHost::pressureRadiusFactor(float shaped) const {
    return std::clamp(1.0f - pressureSize_ * (1.0f - shaped), 0.05f, 1.0f);
}

bool DesktopRenderHost::appendStrokeDab(float cx, float cy, float radius, float opacity, std::string& error,
                                       bool accumulate) {
    vt::d3d11::RendererD3D11::DabInstance dab{};
    dab.center[0] = cx;
    dab.center[1] = cy;
    dab.radius = radius;
    if (strokeTool_ == 3) {
        // ---- смоук: перенос пигмента, ни одного чтения слоя с GPU ----
        // Пигмент берётся из CPU-копии слоя (кэш тайлов) и «тащится» за кистью; цвет
        // оттиска — пигмент, а не краска пресета. Забор обновляется раз в радиус пути,
        // чтобы на чистых участках кисть подхватывала новый цвет, а не красила им же.
        const float pickupDx = cx - smudgeLastPickupX_;
        const float pickupDy = cy - smudgeLastPickupY_;
        const float pickupStep = std::hypot(pickupDx, pickupDy);
        if (!smudgeStarted_ || !std::isfinite(pickupStep) ||
            pickupStep >= std::max(1.0f, radius)) {
            smudgePickup(cx, cy, radius);
        }
        const vt::smudge::Dab pigmentDab =
            vt::smudge::deposit(smudgeCarrier_, smudgeParams_, cx, cy, smudgeLastDabX_, smudgeLastDabY_, radius,
                                std::clamp(opacity, 0.0f, 1.0f));
        smudgeLastDabX_ = cx;
        smudgeLastDabY_ = cy;
        if (!pigmentDab.visible) return true;   // пигмент кончился — оттиск не рисуем
        dab.alpha = pigmentDab.alpha;
        dab.color[0] = pigmentDab.r;
        dab.color[1] = pigmentDab.g;
        dab.color[2] = pigmentDab.b;
        dab.hardness = brushHardness_;
        dab.verticalScale = 1.0f;
        // Компенсация перекрытия — та же, что у кисти: без неё перенос распадался бы
        // на «бусины», а смоук должен выглядеть сплошным следом.
        if (accumulate) {
            const float spacing = smudgeParams_.sanitized().spacingPx > 0.0f
                                      ? smudgeParams_.sanitized().spacingPx
                                      : vt::desktopstroke::dabSpacing(radius);
            const float coverage = std::max(1.0f, 2.0f * radius / spacing);
            const float target = std::clamp(dab.alpha, 0.0f, 1.0f);
            dab.accumulation = target > 1e-4f ? (1.0f - std::pow(1.0f - target, 1.0f / coverage)) / target : 0.0f;
        }
        recordLiveStamp(dab, vt::smudge::StampKind::Paint);
        strokeDabs_.push_back(dab);
        return strokeDabs_.size() >= kMaxDabsPerBatch ? flushStrokeDabs(error) : true;
    }
    dab.alpha = std::clamp(opacity * paintOpacity_, 0.0f, 1.0f);
    dab.color[0] = paintR_;
    dab.color[1] = paintG_;
    dab.color[2] = paintB_;
    // Маркер-резец — «долото»: горизонтальная полуось radius, вертикальная 0.35*radius.
    dab.hardness = strokeTool_ == 2 ? std::max(0.9f, brushHardness_) : brushHardness_;
    dab.verticalScale = strokeTool_ == 2 ? 0.35f : 1.0f;
    // Шаг оттисков берётся из общего правила движка штриха (DesktopStrokeSampler::dabSpacing):
    // иначе сэмплер и компенсация перекрытия считали разную плотность.
    //
    // Компенсация перекрытия: точку мазка перекрывают `coverage` оттисков, поэтому альфа
    // каждого оттиска подбирается так, чтобы после многократного наложения по правилу
    // source-over получилась ровно заданная непрозрачность: a = 1 - (1 - A)^(1/n).
    // Раньше стояло линейное `1/overlap` — при малейшем расхождении плотности (или после
    // обрыва/перезапуска штриха) мазок становился полупрозрачным, а при плотной
    // штамповке — наоборот, темнее заданного. Это и были «бледные точечки» в логе.
    if (accumulate) {
        const float spacing = vt::desktopstroke::dabSpacing(radius);
        const float coverage = std::max(1.0f, 2.0f * radius / spacing);
        const float target = std::clamp(opacity * paintOpacity_, 0.0f, 1.0f);
        dab.alpha = target;
        dab.accumulation = target > 1e-4f
                               ? (1.0f - std::pow(1.0f - target, 1.0f / coverage)) / target
                               : 0.0f;
    }
    // Журнал ведётся и для кисти/ластика: инструмент в штрихе не меняется, но забор пигмента
    // должен видеть покрытие слоя штрихом при любой комбинации (ластик → смоук в новой
    // сессии, alpha-lock и т. п.).
    const vt::smudge::StampKind kind = strokeTool_ == 1
                                           ? vt::smudge::StampKind::Erase
                                           : (paintAlphaLock_ ? vt::smudge::StampKind::AlphaLock
                                                              : vt::smudge::StampKind::Paint);
    recordLiveStamp(dab, kind);
    strokeDabs_.push_back(dab);
    return strokeDabs_.size() >= kMaxDabsPerBatch ? flushStrokeDabs(error) : true;
}

/**
 * Оттиск попадает в журнал «живого» носителя ровно в том виде, в каком уйдёт в шейдер:
 * та же геометрия (полуоси, жёсткость), та же альфа и та же поправка на перекрытие.
 * Поэтому композит на CPU совпадает с картинкой на GPU, а чтения слоя не требуется.
 */
void DesktopRenderHost::recordLiveStamp(const vt::d3d11::RendererD3D11::DabInstance& dab,
                                        vt::smudge::StampKind kind) {
    vt::smudge::Stamp stamp;
    stamp.x = dab.center[0];
    stamp.y = dab.center[1];
    stamp.radiusX = dab.radius;
    const float scale = std::isfinite(dab.verticalScale) ? std::clamp(dab.verticalScale, 0.05f, 4.0f) : 1.0f;
    stamp.radiusY = dab.radius * scale;
    stamp.alpha = dab.alpha;
    stamp.accumulation = dab.accumulation;
    stamp.r = dab.color[0];
    stamp.g = dab.color[1];
    stamp.b = dab.color[2];
    stamp.hardness = dab.hardness;
    stamp.kind = kind;
    liveStamps_.push(stamp);
}

bool DesktopRenderHost::flushStrokeDabs(std::string& error) {
    if (strokeDabs_.empty()) return true;
    const bool erase = strokeTool_ == 1;
    const bool alphaLock = !erase && paintAlphaLock_;
    const bool painted = renderer_->paintDabBatch(strokeLayer_, strokeDabs_.data(),
                                                 static_cast<int>(strokeDabs_.size()), erase, alphaLock, error);
    strokeDabs_.clear();
    if (painted) copyShaderReady_ = true;
    return painted;
}

bool DesktopRenderHost::strokeSampleDabs(const vt::desktopstroke::Sample& sample, float radius,
                                        std::string& error) {
    if (!vt::desktopstroke::segment(previousStrokeSample_, sample, radius, strokeWidth_, strokeHeight_,
                                    strokeSegmentDabs_)) {
        error = "Stroke segment exceeds bounded sampling policy";
        return false;
    }
    previousStrokeSample_ = sample;
    if (!strokeSegmentDabs_.empty()) strokeMoved_ = true;
    for (size_t i = 0; i + vt::desktopstroke::kStride <= strokeSegmentDabs_.size();
         i += vt::desktopstroke::kStride) {
        if (!appendStrokeDab(strokeSegmentDabs_[i], strokeSegmentDabs_[i + 1], strokeSegmentDabs_[i + 2],
                             strokeSegmentDabs_[i + 3], error)) {
            return false;
        }
    }
    return true;
}

bool DesktopRenderHost::penMoveBatch(const float* xyp, int count, std::string& error) {
    if (!onOwnerThread()) {
        ++wrongThreadCalls_;
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (contextLost_) return lostFailure(error);
    if (!strokeActive_ || strokeLayer_ < 0) {
        error = "Invalid pointer sequence";
        return false;
    }
    if (xyp == nullptr || count <= 0) return true;
    if (count > kMaxBatchSamples) {
        error = "Stroke batch too large";
        return false;
    }
    // Сэмпл пачки: (x, y, давление, абсолютный радиус). Радиус уже сужен Taper на входе/выходе.
    constexpr int kBatchStride = 4;
    for (int i = 0; i < count; ++i) {
        const float x = xyp[static_cast<size_t>(i) * kBatchStride];
        const float y = xyp[static_cast<size_t>(i) * kBatchStride + 1];
        const float pressure = xyp[static_cast<size_t>(i) * kBatchStride + 2];
        const float sampleRadius = xyp[static_cast<size_t>(i) * kBatchStride + 3];
        if (!std::isfinite(x) || !std::isfinite(y) || !std::isfinite(pressure) || !std::isfinite(sampleRadius) ||
            std::abs(x) > 1000000.0f || std::abs(y) > 1000000.0f || pressure < 0.0f || pressure > 1.0f ||
            sampleRadius <= 0.0f || sampleRadius > 2048.0f) {
            error = "Invalid pen event";
            return false;
        }
        const float effective = vt::desktopstroke::effectiveStrokePressure(strokeType_, pressure);
        const float shaped = pressureShaped(effective);
        const float opacity = strokeTool_ == 2 && strokeType_ == 0
                                  ? vt::desktopstroke::markerOpacity(shaped, strokeTiltX_, strokeTiltY_)
                                  : pressureOpacityFactor(shaped);
        const float shapedRadius = std::max(0.35f, sampleRadius * pressureRadiusFactor(shaped));
        const vt::desktopstroke::Sample sample{x, y, opacity, shapedRadius};
        if (!strokeSampleDabs(sample, strokeRadius_, error)) {
            strokeActive_ = false;
            return false;
        }
    }
    if (!flushStrokeDabs(error)) {
        strokeActive_ = false;
        return false;
    }
    return true;
}

bool DesktopRenderHost::commitStrokePatch(int phase, std::string& error) {
    if (phase != 2 || strokeLayer_ < 0) return true;   // отмена штриха: истории не нужен патч
    const auto rect = renderer_->dirty().layerRect(strokeLayer_);
    if (rect.empty()) return true;
    const int w = rect.width(), h = rect.height();
    const auto plan = vt::history::planStrokeSnapshot(rect, strokeWidth_, strokeHeight_,
                                                      vt::history::kDefaultPatchBudgetBytes);
    if (!plan.valid) {
        // Патч не влезает в бюджет истории. Пиксели штриха НЕ откатываются: раньше здесь
        // стоял restoreMirrorRect(), и длинная линия по большой области (диагональ на
        // 4800x7000 даёт bbox на весь слой = 268 МБ против бюджета 8 МБ) исчезала с
        // холста целиком — «длинные штрихи пропадают». Теперь рисунок остаётся, шаг Undo
        // не пишется, а CPU-копия слоя сбрасывается: она уже не совпадает с видеопамятью,
        // и следующий штрих возьмёт точные «before»-пиксели одноразовым чтением
        // (mirrorFallbacks_, не входит в статистику штриха).
        if (plan.exceedsBudget) {
            discardMirror(strokeLayer_);
            ++historySkipped_;
            // Копия слоя сброшена (она больше не совпадает с видеопамятью) — снимем её
            // заново в конце ближайшей задачи рендера, чтобы следующий штрих не платил за
            // чтение слоя на нажатие пера.
            pendingMirrorPrefetch_ = strokeLayer_;
            std::fprintf(stderr,
                         "[history] штрих оставлен без шага Undo: патч %llu байт больше бюджета "
                         "(область %dx%d)\n",
                         static_cast<unsigned long long>(plan.bytes), w, h);
        }
        pendingPatch_.clear();
        patchPending_ = false;
        return true;
    }

    LayerMirror* mirror = mirrorFor(strokeLayer_);
    if (!mirror) {
        // Копии нет (слой переключили без повторной загрузки) — история не пишется, но
        // рисование продолжается: лучше потерять один шаг Undo, чем кадр.
        ++historySkipped_;
        pendingMirrorPrefetch_ = strokeLayer_;
        pendingPatch_.clear();
        patchPending_ = false;
        return true;
    }

    const vt::core::Rect patchRect = plan.rect;
    const size_t rowBytes = static_cast<size_t>(patchRect.width()) * 4;
    patchBefore_.resize(rowBytes * static_cast<size_t>(patchRect.height()));
    for (int y = 0; y < patchRect.height(); ++y) {
        const size_t srcRow = (static_cast<size_t>(patchRect.y0 + y) * static_cast<size_t>(mirror->width) +
                               static_cast<size_t>(patchRect.x0)) * 4;
        std::memcpy(patchBefore_.data() + static_cast<size_t>(y) * rowBytes, mirror->pixels.data() + srcRow,
                    rowBytes);
    }
    patchRect_ = patchRect;
    patchLayer_ = strokeLayer_;
    patchWidth_ = strokeWidth_;
    patchHeight_ = strokeHeight_;

    // Снимок «after» копируется в staging и НЕ ждёт GPU: пиксели заберёт pollStrokePatch()
    // на следующем такте воркера (Map с DO_NOT_WAIT).
    if (!renderer_->beginLayerSnapshot(strokeLayer_, patchRect.x0, patchRect.y0, patchRect.width(),
                                       patchRect.height(), error)) {
        discardMirror(strokeLayer_);
        pendingPatch_.clear();
        patchPending_ = false;
        return false;
    }
    pendingPatch_.clear();
    patchPending_ = renderer_->snapshotState() == vt::d3d11::RendererD3D11::SnapshotState::Pending;
    patchPolls_ = 0;
    if (!patchPending_) {
        // Снимок не понадобился (пустой прямоугольник): сразу забираем.
        std::vector<uint8_t> after;
        int aw = 0, ah = 0;
        std::string pollError;
        if (renderer_->pollLayerSnapshot(after, aw, ah, pollError) ==
            vt::d3d11::RendererD3D11::SnapshotState::Ready) {
            return buildStrokePatchFromSnapshot(after, pollError);
        }
        return true;
    }
    return true;
}

bool DesktopRenderHost::buildStrokePatchFromSnapshot(const std::vector<uint8_t>& after,
                                                    const std::string&) {
    if (patchLayer_ < 0 || patchRect_.empty()) return true;
    const int w = patchRect_.width();
    const int h = patchRect_.height();
    const size_t rowBytes = static_cast<size_t>(w) * 4;
    if (after.size() < rowBytes * static_cast<size_t>(h)) return true;

    pendingPatch_.assign(static_cast<size_t>(16) + rowBytes * static_cast<size_t>(h) * 2, 0);
    writeLittleEndianInt(pendingPatch_.data(), patchRect_.x0);
    writeLittleEndianInt(pendingPatch_.data() + 4, patchRect_.y0);
    writeLittleEndianInt(pendingPatch_.data() + 8, w);
    writeLittleEndianInt(pendingPatch_.data() + 12, h);
    uint8_t* beforeOut = pendingPatch_.data() + 16;
    uint8_t* afterOut = beforeOut + rowBytes * static_cast<size_t>(h);
    std::memcpy(beforeOut, patchBefore_.data(), rowBytes * static_cast<size_t>(h));
    std::memcpy(afterOut, after.data(), rowBytes * static_cast<size_t>(h));
    // CPU-копия догоняет видеопамять: следующий штрих возьмёт «before» уже отсюда,
    // а смоук — свежий пигмент. Расхождений между копией и слоем не остаётся.
    updateMirrorRect(patchLayer_, patchRect_.x0, patchRect_.y0, w, h, after.data());
    patchBefore_.clear();
    patchRect_ = vt::core::Rect{};
    patchLayer_ = -1;
    return true;
}

bool DesktopRenderHost::pollStrokePatch(std::string&) {
    if (!patchPending_) return true;
    std::vector<uint8_t> after;
    int aw = 0, ah = 0;
    std::string error;
    const auto state = renderer_->pollLayerSnapshot(after, aw, ah, error);
    if (state == vt::d3d11::RendererD3D11::SnapshotState::Pending) {
        if (!vt::history::snapshotStillPending(true, ++patchPolls_, vt::history::kMaxSnapshotPolls)) {
            // Ждать дольше нельзя: ожидание истории не должно останавливать рисование.
            std::fprintf(stderr, "[history] снимок штриха не готов после %d опросов — патч отброшен\n",
                         patchPolls_);
            discardMirror(patchLayer_);
            patchPending_ = false;
            patchBefore_.clear();
            patchRect_ = vt::core::Rect{};
            patchLayer_ = -1;
        }
        return true;
    }
    patchPending_ = false;
    if (state != vt::d3d11::RendererD3D11::SnapshotState::Ready) {
        discardMirror(patchLayer_);
        patchBefore_.clear();
        patchRect_ = vt::core::Rect{};
        patchLayer_ = -1;
        return state == vt::d3d11::RendererD3D11::SnapshotState::Idle;
    }
    return buildStrokePatchFromSnapshot(after, error);
}

uint64_t DesktopRenderHost::strokeReadbacks() const {
    return renderer_ ? renderer_->stats().strokeReadbacks : 0;
}

uint64_t DesktopRenderHost::historySnapshots() const {
    return renderer_ ? renderer_->stats().historySnapshots : 0;
}

uint64_t DesktopRenderHost::layerReadbacks() const {
    return renderer_ ? renderer_->stats().layerReadbacks : 0;
}

bool DesktopRenderHost::flushStrokeBarrier(std::string& error) {
    if (!onOwnerThread()) {
        ++wrongThreadCalls_;
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (contextLost_) return lostFailure(error);
    if (!strokeActive_) return true;   // барьера нет: путь свободен, лог не нужен
    // Фаза 2 — обычная фиксация штриха: пиксели остаются на слое, патч уходит в историю
    // (или, если он больше бюджета, шаг Undo пропускается — пиксели всё равно сохранены).
    renderer_->setStrokeActiveForStats(false);
    std::string patchError;
    const bool committed = commitStrokePatch(2, patchError);
    const int barrierLayer = strokeLayer_;
    strokeActive_ = false;
    strokePointer_ = strokeType_ = strokeTool_ = -1;
    strokeLayer_ = -1;
    smudgeStarted_ = false;
    std::fprintf(stderr, "[stroke] барьер: активный штрих слоя %d зафиксирован (патч=%s%s%s)\n",
                 barrierLayer, committed ? "да" : "нет", patchError.empty() ? "" : ", ",
                 patchError.empty() ? "" : patchError.c_str());
    error.clear();
    return !strokeActive_;
}

bool DesktopRenderHost::prefetchStrokeMirror(int layerId, std::string& error) {
    if (!onOwnerThread() || !renderer_ || contextLost_) return false;
    if (layerId < 0 || strokeActive_) return false;
    if (mirrorFor(layerId) != nullptr) return true;
    // Читаем слой один раз в спокойный момент: нажатие пера больше не платит за это.
    return ensureMirror(layerId, error);
}

std::vector<uint8_t> DesktopRenderHost::takeStrokePatch() {
    if (!onOwnerThread() || contextLost_) return {};
    if (patchPending_) return {};   // пиксели ещё едут с GPU: см. pollStrokePatch()
    std::vector<uint8_t> result;
    result.swap(pendingPatch_);
    return result;
}

bool DesktopRenderHost::blitRect(int layerId, int x, int y, int w, int h, const unsigned char* rgba,
                                 std::string& error) {
    // Undo/Redo патча: пишем ТОЛЬКО прямоугольник (UpdateSubresource с боксом). Раньше
    // здесь читался весь слой с GPU и загружался обратно целиком — на 4800x7000 каждое
    // Ctrl+Z стоило 134 МБ копий в обе стороны.
    int width = 0, height = 0;
    if (!renderer_->layerSize(layerId, &width, &height)) {
        error = "blitRect: слой не загружен";
        return false;
    }
    // int64: x/y приходят из JVM и могут быть Integer.MAX_VALUE, где int переполняется.
    const int64_t right = int64_t(x) + int64_t(w);
    const int64_t bottom = int64_t(y) + int64_t(h);
    if (x < 0 || y < 0 || w <= 0 || h <= 0 || right > int64_t(width) || bottom > int64_t(height)) {
        error = "Invalid stroke patch";
        return false;
    }
    const size_t row = static_cast<size_t>(w) * 4;
    if (!renderer_->uploadLayerRegion(layerId, x, y, w, h, rgba, row, error)) return false;
    updateMirrorRect(layerId, x, y, w, h, rgba);
    return true;
}

bool DesktopRenderHost::restoreStrokePatch(int64_t generation, int x, int y, int w, int h, const unsigned char* rgba,
                                           size_t size, std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    if (!hasPreviewLayer_) {
        error = "Stale texture generation or active stroke";
        return false;
    }
    return restoreLayerStrokePatch(previewLayer_, generation, x, y, w, h, rgba, size, error);
}

bool DesktopRenderHost::restoreLayerStrokePatch(int layerId, int64_t generation, int x, int y, int w, int h,
                                                const unsigned char* rgba, size_t size, std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (contextLost_) return lostFailure(error);
    if (strokeActive_) {
        // Undo/Redo во время незакрытого штриха — не повод бросать исключение в JVM:
        // барьер фиксирует штрих (пиксели и патч остаются в истории), дальше идёт
        // обычная проверка поколения текстуры.
        std::string barrierError;
        flushStrokeBarrier(barrierError);
    }
    const auto genIt = layerGenerations_.find(layerId);
    if (strokeActive_ || generation == 0 || genIt == layerGenerations_.end() || genIt->second != generation) {
        error = "Stale texture generation or active stroke";
        return false;
    }
    if (x < 0 || y < 0 || w <= 0 || h <= 0 || !rgba || (size % 4 != 0 || uint64_t(w) * uint64_t(h) != size / 4) ||
        size > 8u * 1024u * 1024u) {
        error = "Invalid stroke patch";
        return false;
    }
    if (!blitRect(layerId, x, y, w, h, rgba, error)) {
        const int64_t invalidated = freshGeneration();
        genIt->second = invalidated;
        if (hasPreviewLayer_ && previewLayer_ == layerId) generation_ = invalidated;
        pendingPatch_.clear();
        error = "Stroke restore failed; history invalidated";
        return false;
    }
    return true;
}

const unsigned char* DesktopRenderHost::frameData() const {
    // В режиме окна пиксели в CPU не копируются, но размер кадра должен быть доступен:
    // JVM берёт оттуда только геометрию (координаты мыши, рамку холста).
    if (renderer_ && renderer_->presentsToWindow()) return renderer_->pixels().data();
    const std::vector<uint8_t>& frame = frameBuffers_[frontBuffer_];
    return frame.empty() ? nullptr : frame.data();
}

size_t DesktopRenderHost::frameBytes() const {
    if (renderer_ && renderer_->presentsToWindow()) return renderer_->pixels().size();
    return frameBuffers_[frontBuffer_].size();
}
