// VibeToon — студийный интерфейс на Dear ImGui: меню, инструменты, холст,
// слои, свойства и таймлайн с калькой.
#pragma once

#include <string>
#include <vector>

#include "gfx/CanvasRenderer.hpp"
#include "gfx/Texture.hpp"
#include "model/Document.hpp"
#include "model/Painter.hpp"
#include "model/Project.hpp"
#include "imgui.h"

namespace vibetoon::ui {

enum class Tool { Brush, Eraser, Eyedropper, Fill, Pan };

class StudioUI {
public:
    bool initialize(gfx::CanvasRenderer* renderer, std::string* error);
    void shutdown();

    void draw();

    // Вызывается приложением, когда окно получило новый размер.
    void onViewportResized(int width, int height);

    ProjectSettings& settings() { return settings_; }
    const std::string& title() const { return title_; }
    bool shouldClose() const { return appShouldClose_; }
    void requestClose() { appShouldClose_ = true; }

private:
    void drawMenuBar();
    void drawToolPanel();
    void drawLayersPanel();
    void drawPropertiesPanel();
    void drawTimelinePanel();
    void drawCanvasWindow();
    void drawStatusBar();
    void drawAboutDialog();

    void buildDefaultLayout(unsigned int dockspaceId);
    void updateComposite();

    void handleCanvasInput(const ImVec2& canvasOrigin, float zoom, bool hovered);
    void toCanvasSpace(const ImVec2& screen, const ImVec2& canvasOrigin, float zoom, float* outX, float* outY) const;

    Document& document() { return document_; }
    Layer* activeLayer();

    void newDocument(int width, int height);
    void setStatus(const std::string& text);

    gfx::CanvasRenderer* renderer_ = nullptr;
    Document document_{1600, 900, 1};
    ProjectSettings settings_;
    CompositeOptions compositeOptions_;

    gfx::CanvasView view_;
    std::vector<uint8_t> composite_;
    bool compositeDirty_ = true;
    bool resetViewRequested_ = false;

    Tool tool_ = Tool::Brush;
    Color color_ = Color::Rgb(220, 226, 232);
    bool paintMask_ = false;

    bool playing_ = false;
    double playbackAccumulator_ = 0.0;
    bool onionSkin_ = false;

    bool showAbout_ = false;
    bool showDemo_ = false;
    bool layoutBuilt_ = false;

    float brushRadius_ = 18.0f;
    float brushHardness_ = 0.6f;
    float brushOpacity_ = 0.85f;
    float fillTolerance_ = 0.12f;

    bool drawing_ = false;
    ImVec2 lastPaintPos_{0.0f, 0.0f};

    std::string status_ = "Готово";
    std::string title_ = "VibeToon";
    std::string assetsDir_;

    int viewportWidth_ = 0;
    int viewportHeight_ = 0;

    gfx::Texture icon_;
    unsigned int iconTexture_ = 0;
    bool appShouldClose_ = false;
};

}  // namespace vibetoon::ui
