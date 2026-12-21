#include "render/core/ComposeCore.h"

#include <algorithm>
#include <cmath>

namespace vt::core {
namespace {
constexpr float kPi = 3.14159265358979323846f;
}

// ------------------------------------------------------------------- blend
Blend blendFromStudioCode(int code) {
    switch (code) {
        case 1: return Blend::Multiply;
        case 2: return Blend::Screen;
        case 3: return Blend::Overlay;
        case 4: return Blend::Pass;
        case 5: return Blend::SoftLight;
        case 6: return Blend::Add;
        case 7: return Blend::Darken;
        case 8: return Blend::Lighten;
        case 9: return Blend::ColorDodge;
        case 10: return Blend::ColorBurn;
        case 0:
        default: return Blend::Normal;
    }
}

int blendShaderIndex(Blend blend) {
    // Порядок обязан совпадать с ветками switch в HLSL-шейдере композиции.
    switch (blend) {
        case Blend::Normal: return 0;
        case Blend::Multiply: return 1;
        case Blend::Screen: return 2;
        case Blend::Overlay: return 3;
        case Blend::Pass: return 0;
        case Blend::SoftLight: return 4;
        case Blend::Add: return 5;
        case Blend::Darken: return 6;
        case Blend::Lighten: return 7;
        case Blend::ColorDodge: return 8;
        case Blend::ColorBurn: return 9;
    }
    return 0;
}

const char* blendName(Blend blend) {
    switch (blend) {
        case Blend::Normal: return "Normal";
        case Blend::Multiply: return "Multiply";
        case Blend::Screen: return "Screen";
        case Blend::Overlay: return "Overlay";
        case Blend::Pass: return "PassThrough";
        case Blend::SoftLight: return "SoftLight";
        case Blend::Add: return "Add";
        case Blend::Darken: return "Darken";
        case Blend::Lighten: return "Lighten";
        case Blend::ColorDodge: return "ColorDodge";
        case Blend::ColorBurn: return "ColorBurn";
    }
    return "Normal";
}

// -------------------------------------------------------------------- rect
Rect unite(const Rect& a, const Rect& b) {
    if (a.empty()) return b;
    if (b.empty()) return a;
    Rect out;
    out.x0 = std::min(a.x0, b.x0);
    out.y0 = std::min(a.y0, b.y0);
    out.x1 = std::max(a.x1, b.x1);
    out.y1 = std::max(a.y1, b.y1);
    return out;
}

Rect intersect(const Rect& a, const Rect& b) {
    Rect out;
    out.x0 = std::max(a.x0, b.x0);
    out.y0 = std::max(a.y0, b.y0);
    out.x1 = std::min(a.x1, b.x1);
    out.y1 = std::min(a.y1, b.y1);
    if (out.empty()) return Rect{};
    return out;
}

Rect clipToCanvas(const Rect& r, int width, int height) {
    Rect out;
    out.x0 = std::clamp(r.x0, 0, width);
    out.y0 = std::clamp(r.y0, 0, height);
    out.x1 = std::clamp(r.x1, 0, width);
    out.y1 = std::clamp(r.y1, 0, height);
    if (out.empty()) return Rect{};
    return out;
}

Rect fullCanvas(int width, int height) {
    Rect out;
    out.x1 = std::max(0, width);
    out.y1 = std::max(0, height);
    return out;
}

Rect dabBounds(float cx, float cy, float radius) {
    const float r = std::max(0.0f, radius);
    Rect out;
    out.x0 = static_cast<int>(std::floor(cx - r));
    out.y0 = static_cast<int>(std::floor(cy - r));
    out.x1 = static_cast<int>(std::ceil(cx + r)) + 1;
    out.y1 = static_cast<int>(std::ceil(cy + r)) + 1;
    return out;
}

// ------------------------------------------------------------- DirtyTracker
void DirtyTracker::markLayer(int layerId, const Rect& dirty) {
    if (dirty.empty()) return;
    auto it = layers_.find(layerId);
    layers_[layerId] = (it == layers_.end()) ? dirty : unite(it->second, dirty);
    auto ep = layerEpoch_.find(layerId);
    const bool freshInFrame = ep == layerEpoch_.end() || ep->second <= frameEpoch_;
    auto sf = layerSinceFrame_.find(layerId);
    if (freshInFrame || sf == layerSinceFrame_.end()) {
        layerSinceFrame_[layerId] = dirty;   // первая правка слоя в этом кадре
    } else {
        sf->second = unite(sf->second, dirty);
    }
    layerEpoch_[layerId] = ++epoch_;
    frameRegion_ = frameDirty_ && !frameFull_ ? unite(frameRegion_, dirty) : dirty;
    frameDirty_ = true;
    // Содержимое холста изменилось: готовый композит больше не годится как есть.
    presentOnly_ = false;
}

void DirtyTracker::markLayerFull(int layerId, int width, int height) {
    markLayer(layerId, fullCanvas(width, height));
}

void DirtyTracker::markPresent() {
    // Поколение не растёт: содержимое холста не менялось, устарел только кадр вьюпорта.
    presentDirty_ = true;
    frameDirty_ = true;
}

void DirtyTracker::markFrame() {
    ++epoch_;
    frameDirty_ = true;
    frameFull_ = true;
    presentDirty_ = true;
    presentOnly_ = false;
}

void DirtyTracker::clear() {
    layers_.clear();
    layerEpoch_.clear();
    layerSinceFrame_.clear();
    frameDirty_ = false;
    frameFull_ = true;
    presentDirty_ = true;
    presentOnly_ = false;   // «полный пересбор» — не повод считать композит валидным
    frameRegion_ = Rect{};
    ++epoch_;
    frameEpoch_ = epoch_;
}

bool DirtyTracker::layerDirtySinceFrame(int layerId) const {
    auto it = layerEpoch_.find(layerId);
    return it != layerEpoch_.end() && it->second > frameEpoch_;
}

Rect DirtyTracker::layerRectSinceFrame(int layerId) const {
    if (!layerDirtySinceFrame(layerId)) return Rect{};
    auto it = layerSinceFrame_.find(layerId);
    return it == layerSinceFrame_.end() ? Rect{} : it->second;
}

bool DirtyTracker::layerDirty(int layerId) const { return layers_.find(layerId) != layers_.end(); }

Rect DirtyTracker::layerRect(int layerId) const {
    auto it = layers_.find(layerId);
    return it == layers_.end() ? Rect{} : it->second;
}

Rect DirtyTracker::takeLayer(int layerId) {
    auto it = layers_.find(layerId);
    if (it == layers_.end()) return Rect{};
    const Rect rect = it->second;
    layers_.erase(it);
    return rect;
}

// --------------------------------------------------------------- группы
std::vector<GroupBounds> groupBounds(const std::vector<SceneOp>& ops, const std::vector<Rect>& layerRects,
                                     int canvasWidth, int canvasHeight) {
    std::vector<GroupBounds> bounds(ops.size());
    std::vector<size_t> stack;
    auto addToOpen = [&](const Rect& r) {
        if (r.empty()) return;
        for (size_t index : stack) {
            Rect& acc = bounds[index].rect;
            acc = acc.empty() ? r : unite(acc, r);
        }
    };
    for (size_t i = 0; i < ops.size(); ++i) {
        if (ops[i] == SceneOp::BeginGroup) {
            stack.push_back(i);
            bounds[i].beginIndex = static_cast<int>(i);
        } else if (ops[i] == SceneOp::EndGroup) {
            if (stack.empty()) continue;   // лишний end: игнорируем
            const size_t begin = stack.back();
            stack.pop_back();
            Rect& rect = bounds[begin].rect;
            rect = clipToCanvas(rect, canvasWidth, canvasHeight);
            bounds[begin].valid = !rect.empty();
            if (!stack.empty()) addToOpen(rect);
        } else {
            addToOpen(i < layerRects.size() ? layerRects[i] : Rect{});
        }
    }
    return bounds;
}

int maxGroupDepth(const std::vector<SceneOp>& ops) {
    int depth = 0;
    int maxDepth = 0;
    for (const SceneOp op : ops) {
        if (op == SceneOp::BeginGroup) {
            ++depth;
            if (depth > maxDepth) maxDepth = depth;
        } else if (op == SceneOp::EndGroup && depth > 0) {
            --depth;
        }
    }
    return maxDepth;
}

// ------------------------------------------------------------- клиппинг
std::vector<ClipRef> resolveClips(const std::vector<bool>& clipped) {
    std::vector<ClipRef> refs(clipped.size());
    int base = -1;
    for (size_t i = 0; i < clipped.size(); ++i) {
        refs[i].clipped = clipped[i];
        if (!clipped[i]) {
            base = static_cast<int>(i);
            refs[i].baseIndex = -1;
            continue;
        }
        refs[i].baseIndex = base;
    }
    return refs;
}

// ------------------------------------------------------------------- onion
float onionSlotAlpha(float baseAlpha, int distance, float falloff) {
    if (distance < 1 || distance > kMaxOnionDistance) return 0.0f;
    if (!(baseAlpha > 0.0f)) return 0.0f;
    const float base = std::min(baseAlpha, 1.0f);
    const float decay = std::clamp(falloff, 0.0f, 1.0f);
    float alpha = base;
    for (int step = 1; step < distance; ++step) alpha *= (1.0f - decay);
    // Значения ниже одного шага квантования 8-битной альфы не рисуются.
    return alpha >= 1.0f / 255.0f ? alpha : 0.0f;
}

std::vector<OnionSlot> onionSlots(int before, int after, float baseAlpha, float falloff) {
    const int back = std::clamp(before, 0, kMaxOnionDistance);
    const int forward = std::clamp(after, 0, kMaxOnionDistance);
    std::vector<OnionSlot> slots;
    slots.reserve(static_cast<size_t>(back + forward));
    for (int distance = 1; distance <= back; ++distance) {
        const float alpha = onionSlotAlpha(baseAlpha, distance, falloff);
        if (alpha <= 0.0f) continue;
        slots.push_back(OnionSlot{distance - 1, -distance, alpha});
    }
    for (int distance = 1; distance <= forward; ++distance) {
        const float alpha = onionSlotAlpha(baseAlpha, distance, falloff);
        if (alpha <= 0.0f) continue;
        slots.push_back(OnionSlot{kMaxOnionDistance + distance - 1, distance, alpha});
    }
    return slots;
}

OnionPlan planOnion(const OnionParams& params, int activeFrame, int frameCount) {
    OnionPlan plan;
    if (!params.enabled || frameCount <= 0) return plan;

    const int previous = activeFrame - std::max(1, params.previousCount);
    const int next = activeFrame + std::max(1, params.nextCount);
    if (previous >= 0 && previous < frameCount) {
        plan.previousFrame = previous;
        plan.previousAlpha = std::clamp(params.opacity, 0.0f, 1.0f) * 0.6f;
    }
    if (next >= 0 && next < frameCount && next != activeFrame) {
        plan.nextFrame = next;
        plan.nextAlpha = std::clamp(params.opacity, 0.0f, 1.0f) * 0.6f;
    }
    return plan;
}

// ------------------------------------------------------------------ camera
namespace {
// Холст -> экран: screen = (a0*x + a2*y + a4, a1*x + a3*y + a5).
// Та же последовательность, что у прежнего GL-вида: вписывание с полем 5%,
// затем зум вокруг центра вьюпорта, поворот, отражение и панорама.
struct ViewAffine {
    float a[6] = {1.0f, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f};
};

constexpr float kFitMargin = 0.95f;

ViewAffine viewAffine(const CameraState& camera, int canvasWidth, int canvasHeight, int viewportWidth,
                      int viewportHeight) {
    ViewAffine out;
    if (canvasWidth <= 0 || canvasHeight <= 0 || viewportWidth <= 0 || viewportHeight <= 0) return out;
    const float zoom = std::max(0.01f, camera.zoom);
    const float fit = kFitMargin * std::min(static_cast<float>(viewportWidth) / static_cast<float>(canvasWidth),
                                            static_cast<float>(viewportHeight) / static_cast<float>(canvasHeight));
    const float fx = (static_cast<float>(viewportWidth) - static_cast<float>(canvasWidth) * fit) * 0.5f;
    const float fy = (static_cast<float>(viewportHeight) - static_cast<float>(canvasHeight) * fit) * 0.5f;
    const float cx = static_cast<float>(viewportWidth) * 0.5f;
    const float cy = static_cast<float>(viewportHeight) * 0.5f;
    const float th = camera.rotationDeg * 0.017453292519943295f;
    const float c = std::cos(th), s = std::sin(th);
    const float sx = camera.flipX ? -1.0f : 1.0f;
    const float sy = camera.flipY ? -1.0f : 1.0f;
    const float a00 = c * sx, a01 = -s * sy;
    const float a10 = s * sx, a11 = c * sy;
    const float k = zoom * fit;
    out.a[0] = k * a00;
    out.a[1] = k * a10;
    out.a[2] = k * a01;
    out.a[3] = k * a11;
    const float ex = fx - cx, ey = fy - cy;
    out.a[4] = cx + zoom * (a00 * ex + a01 * ey) + camera.panX;
    out.a[5] = cy + zoom * (a10 * ex + a11 * ey) + camera.panY;
    return out;
}

void applyAffine(const ViewAffine& m, float x, float y, float* outX, float* outY) {
    const float sx = m.a[0] * x + m.a[2] * y + m.a[4];
    const float sy = m.a[1] * x + m.a[3] * y + m.a[5];
    if (outX) *outX = sx;
    if (outY) *outY = sy;
}
}  // namespace

CanvasRect canvasOnScreen(const CameraState& camera, int canvasWidth, int canvasHeight, int viewportWidth,
                          int viewportHeight) {
    CanvasRect rect;
    if (canvasWidth <= 0 || canvasHeight <= 0 || viewportWidth <= 0 || viewportHeight <= 0) return rect;
    const ViewAffine m = viewAffine(camera, canvasWidth, canvasHeight, viewportWidth, viewportHeight);
    // Ширина/высота места холста брать из столбцов матрицы: там уже есть зум, вписывание и поворот.
    rect.width = std::hypot(m.a[0], m.a[1]) * static_cast<float>(canvasWidth);
    rect.height = std::hypot(m.a[2], m.a[3]) * static_cast<float>(canvasHeight);
    float centerX = 0.0f, centerY = 0.0f;
    applyAffine(m, static_cast<float>(canvasWidth) * 0.5f, static_cast<float>(canvasHeight) * 0.5f, &centerX,
                &centerY);
    rect.x = centerX - rect.width * 0.5f;
    rect.y = centerY - rect.height * 0.5f;
    return rect;
}

bool screenToCanvas(const CameraState& camera, int canvasWidth, int canvasHeight, int viewportWidth,
                    int viewportHeight, float screenX, float screenY, float* canvasX, float* canvasY) {
    if (canvasWidth <= 0 || canvasHeight <= 0 || viewportWidth <= 0 || viewportHeight <= 0) return false;
    const ViewAffine m = viewAffine(camera, canvasWidth, canvasHeight, viewportWidth, viewportHeight);
    const float det = m.a[0] * m.a[3] - m.a[2] * m.a[1];
    if (std::fabs(det) < 1e-9f) return false;
    const float dx = screenX - m.a[4];
    const float dy = screenY - m.a[5];
    const float x = (dx * m.a[3] - dy * m.a[2]) / det;
    const float y = (dy * m.a[0] - dx * m.a[1]) / det;
    if (x < 0.0f || y < 0.0f || x >= static_cast<float>(canvasWidth) || y >= static_cast<float>(canvasHeight)) {
        return false;
    }
    if (canvasX) *canvasX = x;
    if (canvasY) *canvasY = y;
    return true;
}

CameraState zoomAtCursor(const CameraState& camera, float wheelSteps, float cursorX, float cursorY /*screen*/,
                         int viewportWidth, int viewportHeight, float minZoom, float maxZoom) {
    CameraState next = camera;
    if (wheelSteps == 0.0f || viewportWidth <= 0 || viewportHeight <= 0) return next;
    // Точка холста под курсором до зума; canvasWidth/Height в матрицу не входят, поэтому
    // для обращения берём большой виртуальный холст и переводим результат в «холст-пиксели»
    // только через относительное смещение от центра.
    constexpr int kProbe = 1000000;
    float canvasX = 0.0f, canvasY = 0.0f;
    const CameraState before = camera;
    if (!screenToCanvas(before, kProbe, kProbe, viewportWidth, viewportHeight, cursorX, cursorY, &canvasX, &canvasY)) {
        // Курсор вне холста: масштабируем только зум, панораму оставляем.
        next.zoom = std::clamp(camera.zoom * std::pow(1.15f, wheelSteps), minZoom, maxZoom);
        return next;
    }
    next.zoom = std::clamp(camera.zoom * std::pow(1.15f, wheelSteps), minZoom, maxZoom);
    // pan' подбираем так, чтобы та же точка холста снова оказалась под курсором.
    CameraState probe = next;
    probe.panX = 0.0f;
    probe.panY = 0.0f;
    const ViewAffine m = viewAffine(probe, kProbe, kProbe, viewportWidth, viewportHeight);
    float targetX = 0.0f, targetY = 0.0f;
    applyAffine(m, canvasX, canvasY, &targetX, &targetY);
    next.panX = cursorX - targetX;
    next.panY = cursorY - targetY;
    return next;
}

CameraState fitCanvas(int canvasWidth, int canvasHeight, int viewportWidth, int viewportHeight, float margin) {
    CameraState camera;
    if (canvasWidth <= 0 || canvasHeight <= 0 || viewportWidth <= 0 || viewportHeight <= 0) return camera;
    const float usableW =
        std::max(1.0f, static_cast<float>(viewportWidth) * (1.0f - 2.0f * std::clamp(margin, 0.0f, 0.45f)));
    const float usableH =
        std::max(1.0f, static_cast<float>(viewportHeight) * (1.0f - 2.0f * std::clamp(margin, 0.0f, 0.45f)));
    camera.zoom = std::min(usableW / static_cast<float>(canvasWidth), usableH / static_cast<float>(canvasHeight));
    camera.panX = 0.0f;
    camera.panY = 0.0f;
    return camera;
}

// ------------------------------------------------------- готовый кадр (RGBA)
int argbAt(const std::vector<uint8_t>& rgba, int width, int height, int x, int y) {
    if (x < 0 || y < 0 || x >= width || y >= height) return 0;
    const size_t index = (static_cast<size_t>(y) * static_cast<size_t>(width) + static_cast<size_t>(x)) * 4;
    if (index + 3 >= rgba.size()) return 0;
    const uint32_t a = rgba[index + 3];
    return static_cast<int>((a << 24) | (rgba[index] << 16) | (rgba[index + 1] << 8) | rgba[index + 2]);
}

uint64_t contentHash(const uint8_t* data, size_t size) {
    if (!data) return 0;
    uint64_t hash = 1469598103934665603ull;   // FNV-1a 64
    for (size_t i = 0; i < size; ++i) {
        hash ^= data[i];
        hash *= 1099511628211ull;
    }
    return hash;
}

// ------------------------------------------------------------------- OKLab
OkLab linearSrgbToOklab(float r, float g, float b) {
    // Матрица Oklab (Björn Ottosson). Та же последовательность в HLSL-шейдере.
    const float l = 0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b;
    const float m = 0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b;
    const float s = 0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b;

    const float l_ = std::cbrt(std::max(0.0f, l));
    const float m_ = std::cbrt(std::max(0.0f, m));
    const float s_ = std::cbrt(std::max(0.0f, s));

    OkLab out;
    out.l = 0.2104542553f * l_ + 0.7936177850f * m_ - 0.0040720468f * s_;
    out.a = 1.9779984951f * l_ - 2.4285922050f * m_ + 0.4505937099f * s_;
    out.b = 0.0259040371f * l_ + 0.7827717662f * m_ - 0.8086757660f * s_;
    return out;
}

OkLCh oklabToOklch(const OkLab& lab) {
    OkLCh out;
    out.l = lab.l;
    out.c = std::sqrt(lab.a * lab.a + lab.b * lab.b);
    out.h = std::atan2(lab.b, lab.a);
    if (out.h < 0.0f) out.h += 2.0f * kPi;
    return out;
}

OkLab oklchToOklab(const OkLCh& lch) {
    OkLab out;
    out.l = lch.l;
    out.a = lch.c * std::cos(lch.h);
    out.b = lch.c * std::sin(lch.h);
    return out;
}

}  // namespace vt::core
