#include "desktop/DesktopRenderHost.h"

#include "render/core/ComposeCore.h"
#include "desktop/ViewportPolicy.h"
#include <chrono>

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
constexpr int kMaxPatchBytes = 16 * 1024 * 1024 + 16;

std::atomic<int64_t> nextGeneration{1};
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
    initialized_ = true;
    std::fprintf(stderr, "DesktopRenderHost: D3D11=%s warp=%d\n", adapterName_.c_str(), warp_ ? 1 : 0);
    return true;
}

bool DesktopRenderHost::resize(int width, int height, std::string& error) {
    if (!onOwnerThread()) {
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
    char buffer[512];
    std::snprintf(buffer, sizeof(buffer),
                  "слоёв=%d отсечено=%d калька=%d групп=%d/плоско=%d регион=%d%s полных=%llu по области=%llu "
                  "только-вывод=%llu%s readback=%llu layer-readback=%llu present=%llu ресурсы-слоёв=%llu/%llu KiB frame=%llu us",
                  stats.compositedLayers, stats.skippedLayers, stats.onionLayers, stats.groupBuffers,
                  stats.flatGroups, stats.lastRegionArea, stats.lastRedrawPartial ? "(частично)" : "(полностью)",
                  static_cast<unsigned long long>(stats.fullRedraws),
                  static_cast<unsigned long long>(stats.partialRedraws),
                  static_cast<unsigned long long>(stats.presentOnlyFrames),
                  stats.lastPresentOnly ? "(камера)" : "",
                  static_cast<unsigned long long>(stats.readbacks),
                  static_cast<unsigned long long>(stats.layerReadbacks),
                  static_cast<unsigned long long>(stats.presents),
                  static_cast<unsigned long long>(renderer_->layerTextureCountForDiagnostics()),
                  static_cast<unsigned long long>(layerBytes / 1024),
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

void DesktopRenderHost::setCursorRing(bool visible, float x, float y, float radius, float width) {
    if (renderer_) renderer_->setCursorRing(visible, x, y, radius, width);
}

bool DesktopRenderHost::presentCursorRing(std::string& error) {
    if (!onOwnerThread()) {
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
        // -3: замена запрещена во время штриха (контракт прежнего рендерера).
        error = "Cannot replace layer during stroke";
        return -3;
    }
    const bool ok = renderer_->uploadLayer(id, width, height, rgba, static_cast<size_t>(width) * 4, error);
    if (ok) {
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

bool DesktopRenderHost::captureStrokeBefore(std::string& error) {
    strokeBefore_.clear();
    if (strokeLayer_ < 0) return true;
    renderer_->clearLayerDirty(strokeLayer_);   // прямоугольник патча считается заново
    std::vector<uint8_t> pixels;
    int w = 0, h = 0;
    if (!renderer_->readLayer(strokeLayer_, pixels, w, h, error)) return false;
    strokeBefore_ = std::move(pixels);
    strokeWidth_ = w;
    strokeHeight_ = h;
    return true;
}

bool DesktopRenderHost::penEvent(int phase, int pointerId, int pointerType, int tool, float x, float y,
                                 float pressure, float tiltX, float tiltY, float radius, std::string& error) {
    if (!onOwnerThread()) {
        error = "render host called from wrong thread";
        return false;
    }
    if (!initialized_ || !renderer_) {
        error = "renderer is not initialized";
        return false;
    }
    if (contextLost_) return lostFailure(error);
    if (phase < 0 || phase > 3 || pointerId < 0 || pointerType < 0 || pointerType > 2 || tool < 0 || tool > 2 ||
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
        pendingPatch_.clear();
        strokeActive_ = true;
        strokePointer_ = pointerId;
        strokeType_ = pointerType;
        strokeTool_ = tool;
        strokeLayer_ = previewLayer_;
        strokeWidth_ = previewWidth_;
        strokeHeight_ = previewHeight_;
        if (!captureStrokeBefore(error)) {
            strokeActive_ = false;
            return false;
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
        if (phase == 3 && !strokeBefore_.empty()) {
            // Отмена штриха: возвращаем слой к состоянию до нажатия.
            if (!renderer_->uploadLayer(strokeLayer_, strokeWidth_, strokeHeight_, strokeBefore_.data(),
                                        static_cast<size_t>(strokeWidth_) * 4, error)) {
                strokeActive_ = false;
                return false;
            }
        }
        const bool committed = commitStrokePatch(phase, error);
        strokeActive_ = false;
        strokePointer_ = strokeType_ = strokeTool_ = -1;
        strokeLayer_ = -1;
        strokeBefore_.clear();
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
    strokeDabs_.push_back(dab);
    return strokeDabs_.size() >= kMaxDabsPerBatch ? flushStrokeDabs(error) : true;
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
    const uint64_t payload = uint64_t(w) * uint64_t(h) * 8;
    if (payload + 16 > uint64_t(kMaxPatchBytes) || strokeBefore_.empty()) {
        // Патч не влезает в бюджет истории: штрих откатываем целиком, как и раньше.
        if (!strokeBefore_.empty()) {
            std::string rollbackError;
            if (!renderer_->uploadLayer(strokeLayer_, strokeWidth_, strokeHeight_, strokeBefore_.data(),
                                        static_cast<size_t>(strokeWidth_) * 4, rollbackError)) {
                error = rollbackError.empty() ? "Oversize stroke rollback failed" : rollbackError;
                return false;
            }
        }
        pendingPatch_.clear();
        return true;
    }

    std::vector<uint8_t> after;
    int aw = 0, ah = 0;
    if (!renderer_->readLayer(strokeLayer_, after, aw, ah, error)) return false;
    if (aw != strokeWidth_ || ah != strokeHeight_) return true;

    const size_t rowBytes = static_cast<size_t>(w) * 4;
    pendingPatch_.assign(static_cast<size_t>(16) + rowBytes * static_cast<size_t>(h) * 2, 0);
    writeLittleEndianInt(pendingPatch_.data(), rect.x0);
    writeLittleEndianInt(pendingPatch_.data() + 4, rect.y0);
    writeLittleEndianInt(pendingPatch_.data() + 8, w);
    writeLittleEndianInt(pendingPatch_.data() + 12, h);

    uint8_t* beforeOut = pendingPatch_.data() + 16;
    uint8_t* afterOut = beforeOut + rowBytes * static_cast<size_t>(h);
    for (int y = 0; y < h; ++y) {
        const size_t srcRow = (static_cast<size_t>(rect.y0 + y) * static_cast<size_t>(strokeWidth_) +
                               static_cast<size_t>(rect.x0)) * 4;
        std::memcpy(beforeOut + static_cast<size_t>(y) * rowBytes, strokeBefore_.data() + srcRow, rowBytes);
        std::memcpy(afterOut + static_cast<size_t>(y) * rowBytes, after.data() + srcRow, rowBytes);
    }
    return true;
}

std::vector<uint8_t> DesktopRenderHost::takeStrokePatch() {
    if (!onOwnerThread() || contextLost_ || strokeActive_) return {};
    std::vector<uint8_t> result;
    result.swap(pendingPatch_);
    return result;
}

bool DesktopRenderHost::blitRect(int layerId, int x, int y, int w, int h, const unsigned char* rgba,
                                 std::string& error) {
    std::vector<uint8_t> pixels;
    int width = 0, height = 0;
    if (!renderer_->readLayer(layerId, pixels, width, height, error)) return false;
    // int64: x/y приходят из JVM и могут быть Integer.MAX_VALUE, где int переполняется.
    const int64_t right = int64_t(x) + int64_t(w);
    const int64_t bottom = int64_t(y) + int64_t(h);
    if (x < 0 || y < 0 || w <= 0 || h <= 0 || right > int64_t(width) || bottom > int64_t(height)) {
        error = "Invalid stroke patch";
        return false;
    }
    for (int row = 0; row < h; ++row) {
        std::memcpy(pixels.data() + (static_cast<size_t>(y + row) * static_cast<size_t>(width) +
                                     static_cast<size_t>(x)) * 4,
                    rgba + static_cast<size_t>(row) * static_cast<size_t>(w) * 4,
                    static_cast<size_t>(w) * 4);
    }
    return renderer_->uploadLayer(layerId, width, height, pixels.data(), static_cast<size_t>(width) * 4, error);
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
