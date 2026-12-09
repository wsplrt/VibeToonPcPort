#pragma once

#include <EGL/egl.h>
#include <memory>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>
#include "render/Renderer.h"
#include "desktop/DesktopStrokeSampler.h"

// S1 preview only: EGL and Renderer are owned by one calling thread.
class DesktopGlHost {
public:
    DesktopGlHost();
    ~DesktopGlHost();
    bool initialize(int width, int height, std::string& error, bool triangle = false);
    bool resize(int width, int height, std::string& error);
    bool render(std::vector<unsigned char>& pixels, bool& needsMore, std::string& error);
    bool renderTriangle(std::vector<unsigned char>& pixels, float angle, std::string& error);
    bool showLayer(int layerId, int width, int height, const unsigned char* rgba, size_t stride, std::string& error);
    // Multi-layer host operations: upload without clearing other layers, update scene composition,
    // select active paint target, and read back working layer RGBA8 pixels.
    bool uploadLayer(int layerId, int width, int height, const unsigned char* rgba, size_t stride, std::string& error);
    bool configureScene(int canvasWidth, int canvasHeight, const int* ops, const float* params, int itemCount,
                        int activeLayerId, int activeWidth, int activeHeight, std::string& error);
    bool dropLayers(const int* ids, int count, std::string& error);
    bool clearAllLayers(std::string& error);
    bool readLayerPixels(int layerId, std::vector<uint8_t>& out, int& w, int& h, std::string& error);
    bool setPaintStyle(float r, float g, float b, float opacity, bool alphaLock, std::string& error);
    bool setCameraView(float zoom, float panX, float panY, float rotDeg, bool flipX, bool flipY, std::string& error);
    bool setCanvasBackground(float r, float g, float b, float a, std::string& error);
    int sampleScreenPixel(int x, int y, std::string& error);
    // Coordinates are already layer pixels; WM_POINTER and synthetic input share this validated path.
    bool penEvent(int phase, int pointerId, int pointerType, int tool, float x, float y, float pressure,
                  float tiltX, float tiltY, float radius, std::string& error);
    // Test the checked replacement path without bypassing its paint guard.
    int replaceLayerChecked(int id, int width, int height, const unsigned char* rgba, std::string& error);
    int64_t textureGeneration() const { return generation_; }
    int64_t layerGeneration(int layerId) const;
    std::vector<uint8_t> takeStrokePatch();
    bool restoreStrokePatch(int64_t generation, int x, int y, int w, int h, const unsigned char* rgba, size_t size, std::string& error);
    bool restoreLayerStrokePatch(int layerId, int64_t generation, int x, int y, int w, int h, const unsigned char* rgba, size_t size, std::string& error);
    bool copyShaderVerified(std::string& error);
    bool onOwnerThread() const;
    bool injectContextLossForSmoke(std::string& error);
    int width() const { return width_; }
    int height() const { return height_; }
    int maxTextureSize() const { return maxTextureSize_; }
private:
    bool makeCurrent(std::string& error);
    bool eglFailure(const char* operation, std::string& error);
    bool lostFailure(std::string& error);
    bool readPixels(std::vector<unsigned char>& pixels, std::string& error);
    bool initTriangle(std::string& error);
    void cleanup();
    EGLDisplay display_ = EGL_NO_DISPLAY;
    EGLContext context_ = EGL_NO_CONTEXT;
    EGLSurface surface_ = EGL_NO_SURFACE;
    EGLConfig config_ = nullptr;
    int width_ = 0, height_ = 0, maxTextureSize_ = 0;
    bool rendererInitialized_ = false;
    bool contextLost_ = false;
    bool displayRetained_ = false;
    bool strokeActive_ = false;
    int strokePointer_ = -1, strokeType_ = -1, strokeTool_ = -1, previewLayer_ = 0;
    int previewWidth_ = 0, previewHeight_ = 0;
    float paintR_ = 0.9f, paintG_ = 0.2f, paintB_ = 0.2f, paintOpacity_ = 1.f;
    bool paintAlphaLock_ = false;
    vt::desktopstroke::Sample previousStrokeSample_{};
    bool hasPreviewLayer_ = false;
    int64_t generation_ = 0;
    std::unordered_map<int, int64_t> layerGenerations_;
    std::unordered_map<int, std::pair<int, int>> layerDimensions_;
    std::vector<uint8_t> pendingPatch_;
    unsigned int triangleProgram_ = 0, triangleVao_ = 0;
    std::unique_ptr<vt::Renderer> renderer_;
    std::thread::id owner_;
};
