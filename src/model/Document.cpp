#include "model/Document.hpp"

#include <algorithm>
#include <cmath>

namespace vibetoon {

// ---------------------------------------------------------------------- Layer
Layer Layer::Create(const std::string& name, int width, int height) {
    Layer layer;
    layer.name = name;
    layer.Resize(width, height);
    return layer;
}

void Layer::Resize(int newWidth, int newHeight) {
    newWidth = std::max(1, newWidth);
    newHeight = std::max(1, newHeight);
    if (width == newWidth && height == newHeight && !pixels.empty()) return;
    width = newWidth;
    height = newHeight;
    pixels.assign(static_cast<size_t>(width) * height * 4, 0);
    if (hasMask) mask.assign(static_cast<size_t>(width) * height, 255);
}

void Layer::Clear(Color color) {
    Fill(color);
}

void Layer::Fill(Color color) {
    for (size_t i = 0; i + 3 < pixels.size(); i += 4) {
        pixels[i + 0] = color.r;
        pixels[i + 1] = color.g;
        pixels[i + 2] = color.b;
        pixels[i + 3] = color.a;
    }
}

void Layer::AddMask(bool revealAll) {
    hasMask = true;
    maskEnabled = true;
    mask.assign(static_cast<size_t>(width) * height, revealAll ? 255 : 0);
}

void Layer::RemoveMask() {
    hasMask = false;
    maskEnabled = true;
    mask.clear();
}

Color Layer::PixelAt(int x, int y) const {
    if (!InBounds(x, y)) return Color{0, 0, 0, 0};
    const int i = Index(x, y);
    return Color{pixels[i], pixels[i + 1], pixels[i + 2], pixels[i + 3]};
}

void Layer::SetPixel(int x, int y, Color color) {
    if (!InBounds(x, y)) return;
    const int i = Index(x, y);
    pixels[i + 0] = color.r;
    pixels[i + 1] = color.g;
    pixels[i + 2] = color.b;
    pixels[i + 3] = color.a;
}

void Layer::setMaskAt(int x, int y, uint8_t value) {
    if (!hasMask) return;
    if (x < 0 || y < 0 || x >= width || y >= height) return;
    mask[static_cast<size_t>(y) * width + x] = value;
}

// ------------------------------------------------------------------- Document
Document::Document(int width, int height, int frameCount)
    : width_(std::max(1, width)), height_(std::max(1, height)) {
    const int count = std::max(1, frameCount);
    frames_.resize(static_cast<size_t>(count));
    for (auto& frame : frames_) {
        frame.layers.push_back(Layer::Create("Слой 1", width_, height_));
        frame.activeLayer = 0;
    }
}

Frame& Document::activeFrame() { return frames_[static_cast<size_t>(activeFrame_)]; }
const Frame& Document::activeFrame() const { return frames_[static_cast<size_t>(activeFrame_)]; }

void Document::setActiveFrame(int index) {
    if (index < 0 || index >= static_cast<int>(frames_.size())) return;
    activeFrame_ = index;
}

std::vector<Layer>& Document::layers() { return activeFrame().layers; }
const std::vector<Layer>& Document::layers() const { return activeFrame().layers; }

Layer* Document::activeLayer() {
    auto& list = layers();
    if (list.empty()) return nullptr;
    int index = std::clamp(activeFrame().activeLayer, 0, static_cast<int>(list.size()) - 1);
    return &list[static_cast<size_t>(index)];
}

const Layer* Document::activeLayer() const {
    const auto& list = layers();
    if (list.empty()) return nullptr;
    int index = std::clamp(activeFrame().activeLayer, 0, static_cast<int>(list.size()) - 1);
    return &list[static_cast<size_t>(index)];
}

int Document::activeLayerIndex() const {
    const auto& list = layers();
    if (list.empty()) return 0;
    return std::clamp(activeFrame().activeLayer, 0, static_cast<int>(list.size()) - 1);
}

void Document::setActiveLayer(int index) {
    auto& frame = activeFrame();
    if (frame.layers.empty()) return;
    frame.activeLayer = std::clamp(index, 0, static_cast<int>(frame.layers.size()) - 1);
}

int Document::addLayer(const std::string& name) {
    auto& frame = activeFrame();
    Layer layer = Layer::Create(name, width_, height_);
    const int insertAt = frame.layers.empty() ? 0 : frame.activeLayer + 1;
    frame.layers.insert(frame.layers.begin() + insertAt, std::move(layer));
    frame.activeLayer = insertAt;
    return insertAt;
}

void Document::removeLayer(int index) {
    auto& frame = activeFrame();
    if (frame.layers.size() <= 1) return;  // последний слой не удаляем
    if (index < 0 || index >= static_cast<int>(frame.layers.size())) return;
    frame.layers.erase(frame.layers.begin() + index);
    frame.activeLayer = std::clamp(frame.activeLayer, 0, static_cast<int>(frame.layers.size()) - 1);
}

void Document::duplicateLayer(int index) {
    auto& frame = activeFrame();
    if (index < 0 || index >= static_cast<int>(frame.layers.size())) return;
    Layer copy = frame.layers[static_cast<size_t>(index)];
    copy.name += " копия";
    frame.layers.insert(frame.layers.begin() + index + 1, std::move(copy));
    frame.activeLayer = index + 1;
}

void Document::moveLayer(int from, int to) {
    auto& frame = activeFrame();
    const int count = static_cast<int>(frame.layers.size());
    if (from < 0 || from >= count) return;
    to = std::clamp(to, 0, count - 1);
    if (from == to) return;
    Layer layer = std::move(frame.layers[static_cast<size_t>(from)]);
    frame.layers.erase(frame.layers.begin() + from);
    frame.layers.insert(frame.layers.begin() + to, std::move(layer));
    frame.activeLayer = to;
}

int Document::addFrame() {
    const int insertAt = activeFrame_ + 1;
    Frame frame;
    if (!frames_.empty()) {
        frame.layers = frames_[static_cast<size_t>(activeFrame_)].layers;
        frame.activeLayer = frames_[static_cast<size_t>(activeFrame_)].activeLayer;
    } else {
        frame.layers.push_back(Layer::Create("Слой 1", width_, height_));
        frame.activeLayer = 0;
    }
    frames_.insert(frames_.begin() + insertAt, std::move(frame));
    activeFrame_ = insertAt;
    return insertAt;
}

void Document::duplicateFrame(int index) {
    if (index < 0 || index >= static_cast<int>(frames_.size())) return;
    Frame copy = frames_[static_cast<size_t>(index)];
    frames_.insert(frames_.begin() + index + 1, std::move(copy));
    activeFrame_ = index + 1;
}

void Document::removeFrame(int index) {
    if (frames_.size() <= 1) return;
    if (index < 0 || index >= static_cast<int>(frames_.size())) return;
    frames_.erase(frames_.begin() + index);
    activeFrame_ = std::clamp(activeFrame_, 0, static_cast<int>(frames_.size()) - 1);
}

void Document::clearActiveLayer(Color color) {
    if (Layer* layer = activeLayer()) layer->Fill(color);
}

void Document::compositeFrameInto(int frameIndex, std::vector<float>& accumulator) const {
    if (frameIndex < 0 || frameIndex >= static_cast<int>(frames_.size())) return;
    const Frame& frame = frames_[static_cast<size_t>(frameIndex)];

    for (const Layer& layer : frame.layers) {
        if (!layer.visible || layer.opacity <= 0.0f) continue;
        if (layer.width != width_ || layer.height != height_) continue;

        for (int y = 0; y < height_; ++y) {
            for (int x = 0; x < width_; ++x) {
                const size_t index = (static_cast<size_t>(y) * width_ + x) * 4;
                const float maskAlpha = static_cast<float>(layer.maskAt(x, y)) / 255.0f;
                const float alpha = toFloat01(layer.pixels[index + 3]) * layer.opacity * maskAlpha;
                if (alpha <= 0.0f) continue;

                float backdrop[4] = {accumulator[index + 0], accumulator[index + 1],
                                     accumulator[index + 2], accumulator[index + 3]};
                float source[4] = {toFloat01(layer.pixels[index + 0]), toFloat01(layer.pixels[index + 1]),
                                   toFloat01(layer.pixels[index + 2]), alpha};
                compositePixel(layer.blend, backdrop, source, x, y);
                accumulator[index + 0] = backdrop[0];
                accumulator[index + 1] = backdrop[1];
                accumulator[index + 2] = backdrop[2];
                accumulator[index + 3] = backdrop[3];
            }
        }
    }
}

void Document::compositeFrame(int frameIndex, std::vector<uint8_t>& out) const {
    std::vector<float> accumulator(static_cast<size_t>(width_) * height_ * 4, 0.0f);
    compositeFrameInto(frameIndex, accumulator);
    out.assign(static_cast<size_t>(width_) * height_ * 4, 0);
    for (size_t i = 0; i + 3 < accumulator.size(); i += 4) {
        out[i + 0] = toByte(accumulator[i + 0]);
        out[i + 1] = toByte(accumulator[i + 1]);
        out[i + 2] = toByte(accumulator[i + 2]);
        out[i + 3] = toByte(accumulator[i + 3]);
    }
}

void Document::composite(std::vector<uint8_t>& out, const CompositeOptions& options) const {
    std::vector<float> accumulator(static_cast<size_t>(width_) * height_ * 4, 0.0f);

    auto overTinted = [&](int frameIndex, Color tint, float strength) {
        if (frameIndex < 0 || frameIndex >= static_cast<int>(frames_.size())) return;
        std::vector<float> ghost(static_cast<size_t>(width_) * height_ * 4, 0.0f);
        compositeFrameInto(frameIndex, ghost);
        const float tr = toFloat01(tint.r), tg = toFloat01(tint.g), tb = toFloat01(tint.b);
        for (size_t i = 0; i + 3 < ghost.size(); i += 4) {
            const float a = ghost[i + 3] * strength;
            if (a <= 0.0f) continue;
            float backdrop[4] = {accumulator[i + 0], accumulator[i + 1], accumulator[i + 2], accumulator[i + 3]};
            // Калька: тонируем предыдущий/следующий кадр и подмешиваем его под активный.
            const float r = ghost[i + 0] * 0.35f + tr * 0.65f;
            const float g = ghost[i + 1] * 0.35f + tg * 0.65f;
            const float b = ghost[i + 2] * 0.35f + tb * 0.65f;
            float source[4] = {r, g, b, a};
            compositePixel(BM_Normal, backdrop, source, 0, 0);
            accumulator[i + 0] = backdrop[0];
            accumulator[i + 1] = backdrop[1];
            accumulator[i + 2] = backdrop[2];
            accumulator[i + 3] = backdrop[3];
        }
    };

    if (options.onionSkin) {
        overTinted(activeFrame_ - std::max(1, options.onionPrev), options.onionPrevTint,
                   options.onionOpacity * 0.5f);
        overTinted(activeFrame_ + std::max(1, options.onionNext), options.onionNextTint,
                   options.onionOpacity * 0.5f);
    }

    compositeFrameInto(activeFrame_, accumulator);

    out.assign(static_cast<size_t>(width_) * height_ * 4, 0);
    for (size_t i = 0; i + 3 < accumulator.size(); i += 4) {
        out[i + 0] = toByte(accumulator[i + 0]);
        out[i + 1] = toByte(accumulator[i + 1]);
        out[i + 2] = toByte(accumulator[i + 2]);
        out[i + 3] = toByte(accumulator[i + 3]);
    }
}

}  // namespace vibetoon
