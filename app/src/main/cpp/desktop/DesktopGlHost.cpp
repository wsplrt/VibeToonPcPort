#include "desktop/DesktopGlHost.h"
#include <EGL/eglext.h>
#include <EGL/eglext_angle.h>
#include <GLES3/gl3.h>
#include <cstdio>
#include <cmath>
#include "render/GlUtil.h"
#include <sstream>
#include <mutex>
#include <atomic>
#include <limits>
#include <exception>
#include <utility>
#include <unordered_map>

namespace {
std::mutex displayMutex;
std::atomic<int64_t> nextGeneration{1};
int64_t freshGeneration() {
    const auto value = nextGeneration.fetch_add(1);
    if (value <= 0 || value == std::numeric_limits<int64_t>::max()) std::terminate();
    return value;
}
std::unordered_map<EGLDisplay, unsigned> displayUsers;
bool retainDisplay(EGLDisplay display) {
    std::lock_guard<std::mutex> guard(displayMutex);
    auto it = displayUsers.find(display);
    if (it != displayUsers.end()) { ++it->second; return true; }
    if (!eglInitialize(display, nullptr, nullptr)) return false;
    displayUsers.emplace(display, 1); return true;
}
void releaseDisplay(EGLDisplay display) {
    std::lock_guard<std::mutex> guard(displayMutex);
    auto it = displayUsers.find(display);
    if (it != displayUsers.end() && --it->second == 0) { displayUsers.erase(it); eglTerminate(display); }
}
constexpr int kMaxPreviewSize = 4096;
bool validSize(int w, int h) { return w > 0 && h > 0 && w <= kMaxPreviewSize && h <= kMaxPreviewSize; }
std::string eglError(const char* what) {
    std::ostringstream out; out << what << " (EGL error 0x" << std::hex << eglGetError() << ")"; return out.str();
}
}
DesktopGlHost::DesktopGlHost() : owner_(std::this_thread::get_id()) {}
DesktopGlHost::~DesktopGlHost() { cleanup(); }
bool DesktopGlHost::onOwnerThread() const { return owner_ == std::this_thread::get_id(); }

bool DesktopGlHost::initialize(int width, int height, std::string& error, bool triangle) {
    if (!validSize(width, height)) { error = "invalid preview size (1..4096)"; return false; }
    auto getPlatformDisplay = reinterpret_cast<PFNEGLGETPLATFORMDISPLAYEXTPROC>(eglGetProcAddress("eglGetPlatformDisplayEXT"));
    if (!getPlatformDisplay) { error = "eglGetPlatformDisplayEXT unavailable"; return false; }
    const EGLint attrs[] = {EGL_PLATFORM_ANGLE_TYPE_ANGLE, EGL_PLATFORM_ANGLE_TYPE_D3D11_ANGLE, EGL_NONE};
    display_ = getPlatformDisplay(EGL_PLATFORM_ANGLE_ANGLE, EGL_DEFAULT_DISPLAY, attrs);
    if (display_ == EGL_NO_DISPLAY || !retainDisplay(display_)) { error = eglError("eglInitialize D3D11"); return false; }
    displayRetained_ = true;
    if (!eglBindAPI(EGL_OPENGL_ES_API)) { error = eglError("eglBindAPI"); return false; }
    const EGLint configAttrs[] = {EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE};
    EGLint count = 0;
    if (!eglChooseConfig(display_, configAttrs, &config_, 1, &count) || count != 1) { error = eglError("eglChooseConfig ES3 pbuffer"); return false; }
    const EGLint contextAttrs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    context_ = eglCreateContext(display_, config_, EGL_NO_CONTEXT, contextAttrs);
    if (context_ == EGL_NO_CONTEXT) { error = eglError("eglCreateContext ES3"); return false; }
    if (!resize(width, height, error)) return false;
    if (triangle) return initTriangle(error);
    renderer_ = std::make_unique<vt::Renderer>();
    renderer_->setHostScopedUploads();
    maxTextureSize_ = renderer_->initGL();
    if (maxTextureSize_ <= 0) { error = "Renderer::initGL failed or GL_MAX_TEXTURE_SIZE <= 0"; return false; }
    rendererInitialized_ = true;
    renderer_->setViewport(width_, height_);
    // Fixed document size; viewport follows physical pixels. Fit leaves visible margins.
    renderer_->setCanvas(1024, 768);
    renderer_->setBackground(0.93f, 0.93f, 0.93f, 1.0f);
    std::fprintf(stderr, "DesktopGlHost: EGL=%s GL=%s renderer=%s maxTexture=%d\n",
        eglQueryString(display_, EGL_VERSION), glGetString(GL_VERSION), glGetString(GL_RENDERER), maxTextureSize_);
    return true;
}

bool DesktopGlHost::lostFailure(std::string& error) {
    contextLost_ = true;
    error = "EGL_CONTEXT_LOST: recreate host and reload source; unsaved preview edits are lost";
    return false;
}
bool DesktopGlHost::eglFailure(const char* operation, std::string& error) {
    const EGLint code = eglGetError();
    if (code == EGL_CONTEXT_LOST || code == EGL_BAD_CONTEXT || code == EGL_BAD_SURFACE) return lostFailure(error);
    std::ostringstream out; out << operation << " (EGL error 0x" << std::hex << code << ")"; error = out.str();
    return false;
}
bool DesktopGlHost::injectContextLossForSmoke(std::string& error) {
    if (!onOwnerThread()) { error = "GL host called from wrong thread"; return false; }
    contextLost_ = true; return true;
}
bool DesktopGlHost::makeCurrent(std::string& error) {
    if (!onOwnerThread()) { error = "GL host called from wrong thread"; return false; }
    if (contextLost_) return lostFailure(error);
    if (display_ == EGL_NO_DISPLAY || context_ == EGL_NO_CONTEXT || surface_ == EGL_NO_SURFACE) return lostFailure(error);
    if (!eglMakeCurrent(display_, surface_, surface_, context_)) return eglFailure("eglMakeCurrent", error);
    return true;
}

bool DesktopGlHost::resize(int width, int height, std::string& error) {
    if (!onOwnerThread()) { error = "GL host called from wrong thread"; return false; }
    if (!validSize(width, height)) { error = "invalid preview size (1..4096)"; return false; }
    if (contextLost_) return lostFailure(error);
    if (width == width_ && height == height_ && surface_ != EGL_NO_SURFACE) return makeCurrent(error);
    const EGLint attrs[] = {EGL_WIDTH, width, EGL_HEIGHT, height, EGL_NONE};
    EGLSurface next = eglCreatePbufferSurface(display_, config_, attrs);
    if (next == EGL_NO_SURFACE) return eglFailure("eglCreatePbufferSurface", error);
    if (!eglMakeCurrent(display_, next, next, context_)) { eglFailure("eglMakeCurrent resized surface", error); eglDestroySurface(display_, next); return false; }
    if (surface_ != EGL_NO_SURFACE) eglDestroySurface(display_, surface_);
    surface_ = next; width_ = width; height_ = height;
    if (rendererInitialized_) renderer_->setViewport(width_, height_);
    return true;
}

bool DesktopGlHost::showLayer(int layerId, int width, int height, const unsigned char* rgba, size_t stride, std::string& error) {
    if (!uploadLayer(layerId, width, height, rgba, stride, error)) return false;
    const int ops[] = {0, layerId, 0, 0};
    const float params[] = {float(width), 0.f, 0.f, float(height), 0.f, 0.f, 1.f, 0.f};
    renderer_->setCanvas(width, height);
    renderer_->setScene(ops, params, 1);
    previewLayer_ = layerId; previewWidth_ = width; previewHeight_ = height; hasPreviewLayer_ = true;
    generation_ = layerGenerations_[layerId];
    return true;
}

bool DesktopGlHost::uploadLayer(int layerId, int width, int height, const unsigned char* rgba, size_t stride, std::string& error) {
    if (!rendererInitialized_) { error = "Renderer is not initialized"; return false; }
    if (!makeCurrent(error)) return false;
    if (strokeActive_) { error = "Cannot replace layer during stroke"; return false; }
    if (layerId < 0) { error = "Invalid layer id"; return false; }
    pendingPatch_.clear();
    const auto lossBefore = vt::observedGlContextLosses();
    if (!renderer_->uploadHostLayer(layerId, width, height, rgba, stride)) {
        if (vt::observedGlContextLosses() != lossBefore) return lostFailure(error);
        error = "Host layer upload failed (size, budget or GL error)"; return false;
    }
    const int64_t gen = freshGeneration();
    layerGenerations_[layerId] = gen;
    layerDimensions_[layerId] = {width, height};
    if (hasPreviewLayer_ && previewLayer_ == layerId) {
        generation_ = gen;
        previewWidth_ = width;
        previewHeight_ = height;
    }
    return true;
}

bool DesktopGlHost::configureScene(int canvasWidth, int canvasHeight, const int* ops, const float* params, int itemCount,
                                   int activeLayerId, int activeWidth, int activeHeight, std::string& error) {
    if (!rendererInitialized_) { error = "Renderer is not initialized"; return false; }
    if (!makeCurrent(error)) return false;
    if (strokeActive_) { error = "Cannot configure scene during stroke"; return false; }
    // A scene's canvas is a logical coordinate space fitted to the viewport, not a texture.
    // GL_MAX_TEXTURE_SIZE is still enforced by the renderer on actual layer uploads.
    if (canvasWidth <= 0 || canvasHeight <= 0) {
        error = "Invalid canvas dimensions"; return false;
    }
    if (itemCount < 0 || itemCount > 1024 || (itemCount > 0 && (!ops || !params))) {
        error = "Invalid scene arrays"; return false;
    }
    for (int i = 0; i < itemCount; ++i) {
        for (int k = 0; k < 8; ++k) {
            if (!std::isfinite(params[i * 8 + k])) { error = "Non-finite scene transform"; return false; }
        }
    }
    pendingPatch_.clear();
    if (activeLayerId >= 0) {
        const auto genIt = layerGenerations_.find(activeLayerId);
        const auto dimIt = layerDimensions_.find(activeLayerId);
        if (genIt == layerGenerations_.end() || dimIt == layerDimensions_.end() ||
            dimIt->second.first != activeWidth || dimIt->second.second != activeHeight ||
            activeWidth <= 0 || activeHeight <= 0) {
            error = "Active paint layer is not uploaded with matching dimensions"; return false;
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
    renderer_->setCanvas(canvasWidth, canvasHeight);
    const int emptyOps[4] = {0, 0, 0, 0};
    const float emptyParams[8] = {0.f};
    renderer_->setScene(itemCount > 0 ? ops : emptyOps, itemCount > 0 ? params : emptyParams, itemCount);
    return true;
}

bool DesktopGlHost::dropLayers(const int* ids, int count, std::string& error) {
    if (!rendererInitialized_ || !makeCurrent(error)) return false;
    if (strokeActive_) { error = "Cannot drop layers during stroke"; return false; }
    if (count < 0 || (count > 0 && !ids)) { error = "Invalid layer ID list"; return false; }
    if (count > 0) renderer_->dropTextures(ids, count);
    for (int i = 0; i < count; ++i) {
        layerGenerations_.erase(ids[i]);
        layerDimensions_.erase(ids[i]);
        if (hasPreviewLayer_ && previewLayer_ == ids[i]) {
            hasPreviewLayer_ = false; previewWidth_ = previewHeight_ = 0; generation_ = 0;
        }
    }
    pendingPatch_.clear();
    return true;
}

bool DesktopGlHost::clearAllLayers(std::string& error) {
    if (!rendererInitialized_ || !makeCurrent(error)) return false;
    if (strokeActive_) { error = "Cannot clear layers during stroke"; return false; }
    renderer_->clearTextures();
    const int emptyOps[4] = {0, 0, 0, 0};
    const float emptyParams[8] = {0.f};
    renderer_->setScene(emptyOps, emptyParams, 0);
    layerGenerations_.clear();
    layerDimensions_.clear();
    hasPreviewLayer_ = false; previewLayer_ = 0; previewWidth_ = previewHeight_ = 0;
    generation_ = 0; pendingPatch_.clear();
    return true;
}

bool DesktopGlHost::readLayerPixels(int layerId, std::vector<uint8_t>& out, int& w, int& h, std::string& error) {
    if (!rendererInitialized_ || !makeCurrent(error)) return false;
    if (strokeActive_) { error = "Cannot read layer pixels during stroke"; return false; }
    const auto lossBefore = vt::observedGlContextLosses();
    if (!renderer_->readLayerPixels(layerId, out, w, h)) {
        if (vt::observedGlContextLosses() != lossBefore) return lostFailure(error);
        error = "Layer pixel readback failed"; return false;
    }
    return true;
}

bool DesktopGlHost::setPaintStyle(float r, float g, float b, float opacity, bool alphaLock, std::string& error) {
    if (!rendererInitialized_) { error = "Renderer is not initialized"; return false; }
    if (!makeCurrent(error)) return false;
    if (!std::isfinite(r) || !std::isfinite(g) || !std::isfinite(b) || !std::isfinite(opacity)) {
        error = "Non-finite paint style"; return false;
    }
    paintR_ = std::max(0.f, std::min(1.f, r));
    paintG_ = std::max(0.f, std::min(1.f, g));
    paintB_ = std::max(0.f, std::min(1.f, b));
    paintOpacity_ = std::max(0.01f, std::min(1.f, opacity));
    paintAlphaLock_ = alphaLock;
    return true;
}

bool DesktopGlHost::setCameraView(float zoom, float panX, float panY, float rotDeg, bool flipX, bool flipY, std::string& error) {
    if (!rendererInitialized_) { error = "Renderer is not initialized"; return false; }
    if (!makeCurrent(error)) return false;
    if (strokeActive_) { error = "Cannot update camera during stroke"; return false; }
    if (!std::isfinite(zoom) || zoom <= 0.02f || zoom > 64.f ||
        !std::isfinite(panX) || !std::isfinite(panY) || !std::isfinite(rotDeg) ||
        std::abs(panX) > 1000000.f || std::abs(panY) > 1000000.f) {
        error = "Invalid camera parameters"; return false;
    }
    renderer_->setCamera(zoom, panX, panY, rotDeg, flipX, flipY);
    return true;
}

bool DesktopGlHost::setCanvasBackground(float r, float g, float b, float a, std::string& error) {
    if (!rendererInitialized_) { error = "Renderer is not initialized"; return false; }
    if (!makeCurrent(error)) return false;
    if (!std::isfinite(r) || !std::isfinite(g) || !std::isfinite(b) || !std::isfinite(a)) {
        error = "Invalid background color"; return false;
    }
    renderer_->setBackground(
        std::max(0.f, std::min(1.f, r)),
        std::max(0.f, std::min(1.f, g)),
        std::max(0.f, std::min(1.f, b)),
        std::max(0.f, std::min(1.f, a)));
    return true;
}

int DesktopGlHost::sampleScreenPixel(int x, int y, std::string& error) {
    if (!rendererInitialized_) { error = "Renderer is not initialized"; return 0; }
    if (!makeCurrent(error)) return 0;
    return renderer_->readPixel(x, y);
}

int DesktopGlHost::replaceLayerChecked(int id, int width, int height, const unsigned char* rgba, std::string& error) {
    if (!rendererInitialized_ || !makeCurrent(error)) return -99;
    const int result = renderer_->replaceTextureChecked(id, width, height, width, height, rgba);
    if (!strokeActive_ && result == 0) {
        const int64_t gen = freshGeneration();
        layerGenerations_[id] = gen;
        layerDimensions_[id] = {width, height};
        if (hasPreviewLayer_ && id == previewLayer_) {
            generation_ = gen; pendingPatch_.clear();
            previewWidth_ = width; previewHeight_ = height;
        }
    } else if (!strokeActive_ && hasPreviewLayer_ && id == previewLayer_) {
        generation_ = freshGeneration(); layerGenerations_[id] = generation_; pendingPatch_.clear();
    }
    return result;
}

int64_t DesktopGlHost::layerGeneration(int layerId) const {
    if (!onOwnerThread() || contextLost_) return 0;
    const auto it = layerGenerations_.find(layerId);
    return it == layerGenerations_.end() ? 0 : it->second;
}

bool DesktopGlHost::copyShaderVerified(std::string& error) {
    if (!rendererInitialized_ || !makeCurrent(error)) return false;
    return renderer_->desktopPaintUsesCopyShader();
}

bool DesktopGlHost::penEvent(int phase, int pointerId, int pointerType, int tool, float x, float y, float pressure,
                             float tiltX, float tiltY, float radius, std::string& error) {
    if (!rendererInitialized_ || !makeCurrent(error)) return false;
    if (phase < 0 || phase > 3 || pointerId < 0 || pointerType < 0 || pointerType > 2 || tool < 0 || tool > 2 ||
        !std::isfinite(x) || !std::isfinite(y) || std::abs(x) > 1000000.f || std::abs(y) > 1000000.f ||
        !std::isfinite(pressure) || pressure < 0.f || pressure > 1.f ||
        !std::isfinite(tiltX) || !std::isfinite(tiltY) || std::abs(tiltX) > 90.f || std::abs(tiltY) > 90.f ||
        !std::isfinite(radius) || radius <= 0.f || radius > 2048.f) { error = "Invalid pen event"; return false; }
    if (!hasPreviewLayer_) { error = "No preview layer"; return false; }
    if (phase == 0 ? strokeActive_ : (!strokeActive_ || pointerId != strokePointer_ || pointerType != strokeType_ || tool != strokeTool_)) {
        error = "Invalid pointer sequence"; return false;
    }
    // Detect both directly visible errors and errors consumed by Renderer::checkGl.
    const auto lossBefore = vt::observedGlContextLosses();
    if (!vt::checkGl("desktop before pen event")) {
        if (vt::observedGlContextLosses() != lossBefore) return lostFailure(error);
        error = "Pre-existing GL error"; return false;
    }
    const auto before = vt::observedGlErrors();
    if (phase == 0) {
        pendingPatch_.clear();
        vt::Renderer::BrushPreset preset;
        // Axis-aligned chisel; pen tilt modestly changes opacity, not orientation.
        if (tool == 2) { preset.shape = 1; preset.roundness = 0.4f; }
        const int mode = tool == 1 ? 2 : 0;
        const bool alphaLock = tool == 1 ? false : paintAlphaLock_;
        if (!renderer_->paintBegin(previewLayer_, mode, paintOpacity_, alphaLock, paintR_, paintG_, paintB_, preset, nullptr)) {
            if (vt::observedGlContextLosses() != lossBefore) return lostFailure(error);
            error = "paintBegin failed"; return false;
        }
        strokeActive_ = true; strokePointer_ = pointerId; strokeType_ = pointerType; strokeTool_ = tool;
    }
    const float effectivePressure = vt::desktopstroke::effectiveStrokePressure(pointerType, pressure);
    const float opacity = tool == 2 && pointerType == 0
        ? vt::desktopstroke::markerOpacity(effectivePressure, tiltX, tiltY) : effectivePressure;
    const vt::desktopstroke::Sample sample{x, y, opacity};
    if (phase == 0) {
        previousStrokeSample_ = sample;
        const float dabs[] = {x, y, radius, opacity, 0.f, 0.f, 0.f, 0.f, 0.f};
        renderer_->paintDabs(dabs, 1);
    } else if (phase == 1 || phase == 2) {
        std::vector<float> dabs;
        if (!vt::desktopstroke::segment(previousStrokeSample_, sample, radius, previewWidth_, previewHeight_, dabs)) {
            error = "Stroke segment exceeds bounded sampling policy"; return false;
        }
        previousStrokeSample_ = sample;
        if (!dabs.empty()) renderer_->paintDabs(dabs.data(), static_cast<int>(dabs.size() / vt::desktopstroke::kStride));
    }
    if (phase == 2 || phase == 3) {
        std::vector<uint8_t> undo;
        bool changed = false;
        try { changed = renderer_->paintEnd(phase == 2, undo, 16u * 1024u * 1024u + 16u); }
        catch (...) {
            strokeActive_ = false; strokePointer_ = strokeType_ = strokeTool_ = -1;
            const int64_t inv = freshGeneration();
            generation_ = inv; layerGenerations_[previewLayer_] = inv; pendingPatch_.clear();
            if (vt::observedGlContextLosses() != lossBefore) return lostFailure(error);
            throw;
        }
        strokeActive_ = false; strokePointer_ = strokeType_ = strokeTool_ = -1;
        // Empty strokes may legitimately produce no changes (e.g. pressure zero/outside).
        if (phase == 2 && changed && undo.size() < 16) { error = "Invalid undo result"; return false; }
        if (phase == 2 && changed) pendingPatch_ = std::move(undo);
    }
    const bool clean = vt::checkGl("desktop pen event") && vt::observedGlErrors() == before;
    if (!clean) {
        if (vt::observedGlContextLosses() != lossBefore) return lostFailure(error);
        if (strokeActive_) { std::vector<uint8_t> unused; renderer_->paintEnd(false, unused); }
        strokeActive_ = false; strokePointer_ = strokeType_ = strokeTool_ = -1;
        const int64_t inv = freshGeneration();
        generation_ = inv; layerGenerations_[previewLayer_] = inv; pendingPatch_.clear();
        error = "GL error during pen event"; return false;
    }
    return true;
}

std::vector<uint8_t> DesktopGlHost::takeStrokePatch() {
    if (!onOwnerThread() || contextLost_ || strokeActive_) return {};
    std::vector<uint8_t> result; result.swap(pendingPatch_);
    return result;
}

bool DesktopGlHost::restoreStrokePatch(int64_t generation, int x, int y, int w, int h, const unsigned char* rgba, size_t size, std::string& error) {
    if (!hasPreviewLayer_) { error = "Stale texture generation or active stroke"; return false; }
    return restoreLayerStrokePatch(previewLayer_, generation, x, y, w, h, rgba, size, error);
}

bool DesktopGlHost::restoreLayerStrokePatch(int layerId, int64_t generation, int x, int y, int w, int h, const unsigned char* rgba, size_t size, std::string& error) {
    if (!rendererInitialized_ || !makeCurrent(error)) return false;
    const auto genIt = layerGenerations_.find(layerId);
    if (strokeActive_ || generation == 0 || genIt == layerGenerations_.end() || genIt->second != generation) {
        error = "Stale texture generation or active stroke"; return false;
    }
    if (x < 0 || y < 0 || w <= 0 || h <= 0 || !rgba || (size % 4 != 0 || uint64_t(w) * uint64_t(h) != size / 4) || size > 8u * 1024u * 1024u) {
        error = "Invalid stroke patch"; return false;
    }
    const auto lossBefore = vt::observedGlContextLosses();
    if (!renderer_->paintRestore(layerId, x, y, w, h, rgba)) {
        const int64_t inv = freshGeneration();
        genIt->second = inv;
        if (hasPreviewLayer_ && previewLayer_ == layerId) generation_ = inv;
        pendingPatch_.clear();
        if (vt::observedGlContextLosses() != lossBefore) return lostFailure(error);
        error = "Stroke restore failed; history invalidated"; return false;
    }
    return true;
}

bool DesktopGlHost::render(std::vector<unsigned char>& pixels, bool& needsMore, std::string& error) {
    if (!rendererInitialized_ || !makeCurrent(error)) return false;
    for (int i = 0; i < 16; ++i) {
        const GLenum e = glGetError(); if (e == GL_NO_ERROR) break;
        if (e == 0x0507) return lostFailure(error);
    }
    const auto lossBefore = vt::observedGlContextLosses();
    needsMore = renderer_->drawFrame(); // false means no queued uploads, not an error.
    if (vt::observedGlContextLosses() != lossBefore) return lostFailure(error);
    return readPixels(pixels, error);
}

bool DesktopGlHost::readPixels(std::vector<unsigned char>& pixels, std::string& error) {
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    glPixelStorei(GL_PACK_ALIGNMENT, 4);
    pixels.resize(static_cast<size_t>(width_) * static_cast<size_t>(height_) * 4);
    glReadPixels(0, 0, width_, height_, GL_RGBA, GL_UNSIGNED_BYTE, pixels.data());
    GLenum status = glGetError();
    if (status == 0x0507) return lostFailure(error);
    if (status != GL_NO_ERROR) { std::ostringstream out; out << "editor readback GL error 0x" << std::hex << status; error = out.str(); return false; }
    return true;
}

bool DesktopGlHost::initTriangle(std::string& error) {
    const char* vs = "#version 300 es\nconst vec2 p[3]=vec2[3](vec2(0.,.8),vec2(-.8,-.8),vec2(.8,-.8)); uniform float angle; void main(){float c=cos(angle),s=sin(angle); vec2 v=p[gl_VertexID]; gl_Position=vec4(c*v.x-s*v.y,s*v.x+c*v.y,0.,1.);}";
    const char* fs = "#version 300 es\nprecision mediump float; out vec4 color; void main(){color=vec4(.2,.7,.9,1.);}";
    auto compile = [&](GLenum type, const char* source) -> GLuint {
        GLuint shader = glCreateShader(type); glShaderSource(shader, 1, &source, nullptr); glCompileShader(shader);
        GLint ok = 0; glGetShaderiv(shader, GL_COMPILE_STATUS, &ok);
        if (!ok) { char log[2048] = {}; glGetShaderInfoLog(shader, sizeof(log), nullptr, log); error = log; glDeleteShader(shader); return 0; }
        return shader;
    };
    GLuint vert = compile(GL_VERTEX_SHADER, vs); if (!vert) return false;
    GLuint frag = compile(GL_FRAGMENT_SHADER, fs); if (!frag) { glDeleteShader(vert); return false; }
    triangleProgram_ = glCreateProgram(); glAttachShader(triangleProgram_, vert); glAttachShader(triangleProgram_, frag);
    glLinkProgram(triangleProgram_); glDeleteShader(vert); glDeleteShader(frag);
    GLint linked = 0; glGetProgramiv(triangleProgram_, GL_LINK_STATUS, &linked);
    if (!linked) { char log[2048] = {}; glGetProgramInfoLog(triangleProgram_, sizeof(log), nullptr, log); error = log; return false; }
    glGenVertexArrays(1, &triangleVao_);
    std::fprintf(stderr, "Triangle host GL_RENDERER=%s\n", glGetString(GL_RENDERER));
    return glGetError() == GL_NO_ERROR ? true : (error = "triangle init GL error", false);
}
bool DesktopGlHost::renderTriangle(std::vector<unsigned char>& pixels, float angle, std::string& error) {
    if (!triangleProgram_) { error = "not a triangle host"; return false; }
    if (!makeCurrent(error)) return false;
    glBindFramebuffer(GL_FRAMEBUFFER, 0); glViewport(0, 0, width_, height_);
    glDisable(GL_BLEND); glClearColor(.08f, .08f, .1f, 1.f); glClear(GL_COLOR_BUFFER_BIT);
    glUseProgram(triangleProgram_); glUniform1f(glGetUniformLocation(triangleProgram_, "angle"), angle);
    glBindVertexArray(triangleVao_); glDrawArrays(GL_TRIANGLES, 0, 3);
    return readPixels(pixels, error);
}

void DesktopGlHost::cleanup() {
    if (!onOwnerThread()) { std::fprintf(stderr, "DesktopGlHost: cleanup on wrong thread\n"); return; }
    if (display_ != EGL_NO_DISPLAY) {
        bool current = !contextLost_ && context_ != EGL_NO_CONTEXT && surface_ != EGL_NO_SURFACE &&
            eglMakeCurrent(display_, surface_, surface_, context_) == EGL_TRUE;
        // release also cleans partially initialized Renderer objects when a context exists.
        if (current && triangleVao_) glDeleteVertexArrays(1, &triangleVao_);
        if (current && triangleProgram_) glDeleteProgram(triangleProgram_);
        if (renderer_ && current) renderer_->release();
        renderer_.reset();
        eglMakeCurrent(display_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (surface_ != EGL_NO_SURFACE) eglDestroySurface(display_, surface_);
        if (context_ != EGL_NO_CONTEXT) eglDestroyContext(display_, context_);
        if (displayRetained_) { releaseDisplay(display_); displayRetained_ = false; }
    }
    surface_ = EGL_NO_SURFACE; context_ = EGL_NO_CONTEXT; display_ = EGL_NO_DISPLAY;
}
