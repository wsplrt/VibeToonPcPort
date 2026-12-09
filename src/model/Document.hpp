// VibeToon — документ: кадры, слои с масками, композитинг.
// Модель отрисовки повторяет архитектуру ядра Chimera (слои с собственной маской,
// прозрачностью и режимом наложения); формулы наложения берутся прямо из
// third_party/chimera/blend.cpp.
#pragma once

#include <cstdint>
#include <string>
#include <vector>

#include "chimera/blend.h"

namespace vibetoon {

struct Color {
    uint8_t r = 0, g = 0, b = 0, a = 255;
    static Color Rgb(uint8_t r, uint8_t g, uint8_t b, uint8_t a = 255) { return Color{r, g, b, a}; }
};

inline float toFloat01(uint8_t v) { return static_cast<float>(v) / 255.0f; }
inline uint8_t toByte(float v) {
    if (v <= 0.0f) return 0;
    if (v >= 1.0f) return 255;
    return static_cast<uint8_t>(v * 255.0f + 0.5f);
}

struct Settings;

struct Layer {
    std::string name = "Слой";
    int width = 0;
    int height = 0;
    std::vector<uint8_t> pixels;  // RGBA8, прямой альфа-канал
    std::vector<uint8_t> mask;    // 1 байт на пиксель, 255 = видно
    bool hasMask = false;
    bool maskEnabled = true;
    bool visible = true;
    float opacity = 1.0f;
    int blend = BM_Normal;

    static Layer Create(const std::string& name, int width, int height);
    void Resize(int width, int height);
    void Clear(Color color);
    void Fill(Color color);

    void AddMask(bool revealAll);
    void RemoveMask();

    inline bool InBounds(int x, int y) const { return x >= 0 && y >= 0 && x < width && y < height; }
    inline int Index(int x, int y) const { return (y * width + x) * 4; }

    Color PixelAt(int x, int y) const;
    void SetPixel(int x, int y, Color color);

    inline uint8_t maskAt(int x, int y) const {
        if (!hasMask || !maskEnabled) return 255;
        if (x < 0 || y < 0 || x >= width || y >= height) return 0;
        return mask.empty() ? 255 : mask[static_cast<size_t>(y) * width + x];
    }
    void setMaskAt(int x, int y, uint8_t value);
};

struct Frame {
    std::vector<Layer> layers;
    int activeLayer = 0;
    bool empty() const { return layers.empty(); }
};

struct CompositeOptions {
    bool onionSkin = false;
    int onionPrev = 1;
    int onionNext = 1;
    float onionOpacity = 0.35f;
    Color onionPrevTint = Color::Rgb(180, 90, 90);
    Color onionNextTint = Color::Rgb(90, 180, 122);
};

class Document {
public:
    explicit Document(int width = 1600, int height = 900, int frameCount = 1);

    int width() const { return width_; }
    int height() const { return height_; }

    std::vector<Frame>& frames() { return frames_; }
    const std::vector<Frame>& frames() const { return frames_; }
    Frame& activeFrame();
    const Frame& activeFrame() const;
    int activeFrameIndex() const { return activeFrame_; }
    void setActiveFrame(int index);

    std::vector<Layer>& layers();
    const std::vector<Layer>& layers() const;
    Layer* activeLayer();
    const Layer* activeLayer() const;
    int activeLayerIndex() const;
    void setActiveLayer(int index);

    int addLayer(const std::string& name = "Слой");
    void removeLayer(int index);
    void duplicateLayer(int index);
    void moveLayer(int from, int to);

    int addFrame();
    void duplicateFrame(int index);
    void removeFrame(int index);

    // Композитинг кадра в RGBA8-буфер размера width() x height().
    void composite(std::vector<uint8_t>& out, const CompositeOptions& options) const;

    // Композитинг произвольного кадра (нужен для кальки и превью).
    void compositeFrame(int frameIndex, std::vector<uint8_t>& out) const;

    void clearActiveLayer(Color color);

private:
    void compositeFrameInto(int frameIndex, std::vector<float>& accumulator) const;

    int width_;
    int height_;
    std::vector<Frame> frames_;
    int activeFrame_ = 0;
};

}  // namespace vibetoon
