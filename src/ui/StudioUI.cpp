#include "ui/StudioUI.hpp"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <filesystem>

#include "imgui.h"
#include "imgui_internal.h"
#include "model/Project.hpp"
#include "ui/VibeToonTheme.hpp"

namespace vibetoon::ui {
namespace {

constexpr const char* kAppName = "VibeToon";
constexpr const char* kAuthors = "Владимир Мещеряков (wsplrt), Квас (Kvas)";

const char* blendLabel(int mode) { return blendName(mode); }

ImVec4 toVec4(Color color) {
    return ImVec4(toFloat01(color.r), toFloat01(color.g), toFloat01(color.b), toFloat01(color.a));
}

Color toColor(const ImVec4& value) {
    return Color{toByte(value.x), toByte(value.y), toByte(value.z), toByte(value.w)};
}

bool toolButton(const char* label, bool active, const ImVec2& size = ImVec2(0, 0)) {
    if (active) {
        ImGui::PushStyleColor(ImGuiCol_Button, vibetoon::ui::theme::Color("#4C7FB0"));
        ImGui::PushStyleColor(ImGuiCol_ButtonHovered, vibetoon::ui::theme::Color("#5E93C6"));
        ImGui::PushStyleColor(ImGuiCol_ButtonActive, vibetoon::ui::theme::Color("#3E6A94"));
    }
    const bool pressed = ImGui::Button(label, size);
    if (active) ImGui::PopStyleColor(3);
    return pressed;
}

}  // namespace

// ------------------------------------------------------------------ инициализация
bool StudioUI::initialize(gfx::CanvasRenderer* renderer, std::string* error) {
    renderer_ = renderer;
    assetsDir_ = paths::assetsDir().string();

    paths::loadSettings(settings_);
    brushRadius_ = settings_.brushRadius;
    brushHardness_ = settings_.brushHardness;
    brushOpacity_ = settings_.brushOpacity;
    onionSkin_ = settings_.onionSkin;

    document_ = Document(settings_.canvasWidth, settings_.canvasHeight, 1);
    compositeOptions_.onionSkin = onionSkin_;
    compositeOptions_.onionPrev = settings_.onionPrev;
    compositeOptions_.onionNext = settings_.onionNext;
    compositeOptions_.onionOpacity = settings_.onionOpacity;

    // Иконка 256 px — для диалога «О программе» и как значок окна в UI.
    const std::filesystem::path iconPath = std::filesystem::path(assetsDir_) / "vibetoon-icon-256.png";
    std::string iconError;
    if (icon_.loadFromFile(iconPath.string(), &iconError)) {
        iconTexture_ = icon_.id();
    } else if (error) {
        *error = iconError;
    }

    compositeDirty_ = true;
    setStatus("VibeToon готов");
    return true;
}

void StudioUI::shutdown() { paths::saveSettings(settings_); }

Layer* StudioUI::activeLayer() { return document_.activeLayer(); }

void StudioUI::setStatus(const std::string& text) { status_ = text; }

void StudioUI::newDocument(int width, int height) {
    document_ = Document(width, height, 1);
    view_ = gfx::CanvasView{};
    compositeDirty_ = true;
    setStatus("Новый документ " + std::to_string(width) + "x" + std::to_string(height));
}

void StudioUI::onViewportResized(int width, int height) {
    viewportWidth_ = width;
    viewportHeight_ = height;
    if (renderer_) renderer_->resize(width, height);
}

// ------------------------------------------------------------------- композитинг
void StudioUI::updateComposite() {
    if (!compositeDirty_) return;
    compositeOptions_.onionSkin = onionSkin_;
    compositeOptions_.onionPrev = settings_.onionPrev;
    compositeOptions_.onionNext = settings_.onionNext;
    compositeOptions_.onionOpacity = settings_.onionOpacity;

    document_.composite(composite_, compositeOptions_);
    if (renderer_) renderer_->uploadComposite(composite_, document_.width(), document_.height());
    compositeDirty_ = false;
}

// ------------------------------------------------------------------------ меню
void StudioUI::drawMenuBar() {
    if (!ImGui::BeginMenuBar()) return;

    if (ImGui::BeginMenu("Файл")) {
        if (ImGui::MenuItem("Новый 1600x900")) newDocument(1600, 900);
        if (ImGui::MenuItem("Новый 1920x1080")) newDocument(1920, 1080);
        if (ImGui::MenuItem("Новый 1024x1024")) newDocument(1024, 1024);
        ImGui::Separator();
        if (ImGui::MenuItem("Очистить активный слой")) {
            document_.clearActiveLayer(Color{0, 0, 0, 0});
            compositeDirty_ = true;
        }
        ImGui::Separator();
        if (ImGui::MenuItem("Выход", "Alt+F4")) {
            // Окно закроет приложение по флагу главного цикла.
            appShouldClose_ = true;
        }
        ImGui::EndMenu();
    }

    if (ImGui::BeginMenu("Правка")) {
        Document& doc = document_;
        if (ImGui::MenuItem("Отменить последнее действие (сброс слоя)", "Ctrl+Z")) {
            if (Layer* layer = doc.activeLayer()) {
                layer->Fill(Color{0, 0, 0, 0});
                compositeDirty_ = true;
                setStatus("Слой очищен");
            }
        }
        ImGui::EndMenu();
    }

    if (ImGui::BeginMenu("Вид")) {
        if (ImGui::MenuItem("Вписать холст", "0")) resetViewRequested_ = true;
        if (ImGui::MenuItem("Масштаб 100%", "1")) {
            view_.zoom = 1.0f;
            view_.panX = 0.0f;
            view_.panY = 0.0f;
        }
        ImGui::Separator();
        ImGui::MenuItem("Демо Dear ImGui", nullptr, &showDemo_);
        ImGui::EndMenu();
    }

    if (ImGui::BeginMenu("Анимация")) {
        if (ImGui::MenuItem("Добавить кадр", "N")) {
            document_.addFrame();
            compositeDirty_ = true;
        }
        if (ImGui::MenuItem("Дублировать кадр")) {
            document_.duplicateFrame(document_.activeFrameIndex());
            compositeDirty_ = true;
        }
        ImGui::Separator();
        ImGui::MenuItem("Воспроизведение", "Пробел", &playing_);
        ImGui::MenuItem("Onion Skin (калька)", nullptr, &onionSkin_);
        ImGui::EndMenu();
    }

    if (ImGui::BeginMenu("Справка")) {
        if (ImGui::MenuItem("О программе VibeToon")) showAbout_ = true;
        ImGui::EndMenu();
    }

    ImGui::EndMenuBar();
}

// ------------------------------------------------------------------ инструменты
void StudioUI::drawToolPanel() {
    ImGui::Begin("Инструменты");
    ImGui::TextDisabled("КИСТИ И РЕЖИМЫ");
    ImGui::Spacing();

    const ImVec2 buttonSize(-1, 30);
    if (toolButton("Кисть", tool_ == Tool::Brush, buttonSize)) tool_ = Tool::Brush;
    if (toolButton("Ластик", tool_ == Tool::Eraser, buttonSize)) tool_ = Tool::Eraser;
    if (toolButton("Пипетка", tool_ == Tool::Eyedropper, buttonSize)) tool_ = Tool::Eyedropper;
    if (toolButton("Заливка", tool_ == Tool::Fill, buttonSize)) tool_ = Tool::Fill;
    if (toolButton("Перемещение / Зум", tool_ == Tool::Pan, buttonSize)) tool_ = Tool::Pan;

    ImGui::Spacing();
    ImGui::SeparatorText("Кисть");
    ImGui::SliderFloat("Размер", &brushRadius_, 1.0f, 200.0f, "%.0f px");
    ImGui::SliderFloat("Жёсткость", &brushHardness_, 0.0f, 1.0f, "%.2f");
    ImGui::SliderFloat("Непрозрачность", &brushOpacity_, 0.02f, 1.0f, "%.2f");

    ImGui::Spacing();
    ImGui::SeparatorText("Цвет");
    ImVec4 picked = toVec4(color_);
    if (ImGui::ColorPicker4("##color", &picked.x, ImGuiColorEditFlags_AlphaBar | ImGuiColorEditFlags_NoSidePreview)) {
        color_ = toColor(picked);
    }
    ImGui::Checkbox("Рисовать в маску слоя", &paintMask_);
    if (paintMask_ && !(activeLayer() && activeLayer()->hasMask)) {
        ImGui::TextColored(theme::Color("#C89B4A"), "У слоя нет маски — добавь её в панели слоёв");
    }

    ImGui::Spacing();
    ImGui::SeparatorText("Заливка");
    ImGui::SliderFloat("Допуск", &fillTolerance_, 0.0f, 1.0f, "%.2f");

    ImGui::Spacing();
    ImGui::SeparatorText("Вид");
    ImGui::SliderFloat("Зум", &view_.zoom, 0.05f, 8.0f, "%.2fx");
    if (ImGui::Button("Вписать холст", ImVec2(-1, 0))) resetViewRequested_ = true;

    ImGui::End();
}

// ----------------------------------------------------------------------- слои
void StudioUI::drawLayersPanel() {
    ImGui::Begin("Слои и свойства");
    Document& doc = document_;

    if (ImGui::Button("+ Слой")) {
        doc.addLayer("Слой " + std::to_string(doc.layers().size() + 1));
        compositeDirty_ = true;
    }
    ImGui::SameLine();
    if (ImGui::Button("Дублировать")) {
        doc.duplicateLayer(doc.activeLayerIndex());
        compositeDirty_ = true;
    }
    ImGui::SameLine();
    if (ImGui::Button("Удалить")) {
        doc.removeLayer(doc.activeLayerIndex());
        compositeDirty_ = true;
    }

    ImGui::Separator();

    // Список слоёв сверху вниз (верхний слой — сверху списка).
    auto& layers = doc.layers();
    if (ImGui::BeginChild("##layerlist", ImVec2(0, 190), ImGuiChildFlags_Borders)) {
        for (int i = static_cast<int>(layers.size()) - 1; i >= 0; --i) {
            Layer& layer = layers[static_cast<size_t>(i)];
            ImGui::PushID(i);

            bool visible = layer.visible;
            if (ImGui::Checkbox("##visible", &visible)) {
                layer.visible = visible;
                compositeDirty_ = true;
            }
            ImGui::SameLine();

            std::string label = layer.name;
            if (layer.hasMask) label += layer.maskEnabled ? "  [маска]" : "  [маска выкл.]";
            if (ImGui::Selectable(label.c_str(), doc.activeLayerIndex() == i)) {
                doc.setActiveLayer(i);
            }
            ImGui::PopID();
        }
        ImGui::EndChild();
    }

    Layer* layer = activeLayer();
    if (!layer) {
        ImGui::End();
        return;
    }

    ImGui::Spacing();
    ImGui::SeparatorText("Активный слой");

    char nameBuffer[128];
    std::snprintf(nameBuffer, sizeof(nameBuffer), "%s", layer->name.c_str());
    if (ImGui::InputText("Имя", nameBuffer, sizeof(nameBuffer))) layer->name = nameBuffer;

    if (ImGui::SliderFloat("Непрозрачность", &layer->opacity, 0.0f, 1.0f, "%.2f")) compositeDirty_ = true;

    int blend = layer->blend;
    if (ImGui::BeginCombo("Режим наложения", blendLabel(blend))) {
        for (int mode = 0; mode < BM_Count; ++mode) {
            if (mode > 0 && blendGroupStart(mode)) ImGui::Separator();
            const bool selected = mode == blend;
            if (ImGui::Selectable(blendLabel(mode), selected)) {
                layer->blend = mode;
                compositeDirty_ = true;
            }
            if (selected) ImGui::SetItemDefaultFocus();
        }
        ImGui::EndCombo();
    }

    if (layer->hasMask) {
        if (ImGui::Checkbox("Маска включена", &layer->maskEnabled)) compositeDirty_ = true;
        ImGui::SameLine();
        if (ImGui::SmallButton("Удалить маску")) {
            layer->RemoveMask();
            compositeDirty_ = true;
        }
    } else {
        if (ImGui::Button("Добавить маску (вся видима)")) {
            layer->AddMask(true);
            compositeDirty_ = true;
        }
        ImGui::SameLine();
        if (ImGui::Button("Маска-скрывашка")) {
            layer->AddMask(false);
            compositeDirty_ = true;
        }
    }

    ImGui::Spacing();
    ImGui::SeparatorText("Холст");
    ImGui::Text("Размер: %dx%d", doc.width(), doc.height());
    ImGui::Text("Кадров: %d", static_cast<int>(doc.frames().size()));
    ImGui::Text("Слоёв в кадре: %d", static_cast<int>(layers.size()));

    ImGui::End();
}

void StudioUI::drawPropertiesPanel() {
    // Свойства живут в той же панели, что и слои, но вынесены в отдельное окно
    // для тех, кто предпочитает разложить доки иначе.
    ImGui::Begin("Свойства");
    ImGui::TextDisabled("ДОКУМЕНТ");
    ImGui::Text("Холст: %d x %d px", document_.width(), document_.height());
    ImGui::Text("Кадр: %d / %d", document_.activeFrameIndex() + 1,
                static_cast<int>(document_.frames().size()));
    ImGui::Text("Слой: %s", activeLayer() ? activeLayer()->name.c_str() : "—");
    ImGui::Separator();
    ImGui::TextDisabled("ВВОД");
    ImGui::BulletText("ЛКМ — рисовать");
    ImGui::BulletText("ПКМ / Alt — пипетка");
    ImGui::BulletText("СКМ или пробел — панорама");
    ImGui::BulletText("Колесо — зум к курсору");
    ImGui::BulletText("0 — вписать, 1 — 100%%");
    ImGui::End();
}

// -------------------------------------------------------------------- таймлайн
void StudioUI::drawTimelinePanel() {
    ImGui::Begin("Таймлайн");
    Document& doc = document_;

    if (ImGui::Button("+ Кадр")) {
        doc.addFrame();
        compositeDirty_ = true;
    }
    ImGui::SameLine();
    if (ImGui::Button("Дублировать")) {
        doc.duplicateFrame(doc.activeFrameIndex());
        compositeDirty_ = true;
    }
    ImGui::SameLine();
    if (ImGui::Button("Удалить")) {
        doc.removeFrame(doc.activeFrameIndex());
        compositeDirty_ = true;
    }

    ImGui::SameLine();
    ImGui::Spacing();
    ImGui::SameLine();
    if (ImGui::Button(playing_ ? "Stop" : "Play")) playing_ = !playing_;
    ImGui::SameLine();
    ImGui::SetNextItemWidth(90);
    ImGui::DragFloat("FPS", &settings_.fps, 0.2f, 1.0f, 60.0f, "%.0f");

    ImGui::SameLine();
    ImGui::Checkbox("Onion Skin (Калька)", &onionSkin_);
    if (onionSkin_) {
        ImGui::SameLine();
        ImGui::SetNextItemWidth(70);
        ImGui::DragInt("до", &settings_.onionPrev, 0.1f, 0, 5);
        ImGui::SameLine();
        ImGui::SetNextItemWidth(70);
        ImGui::DragInt("после", &settings_.onionNext, 0.1f, 0, 5);
        ImGui::SameLine();
        ImGui::SetNextItemWidth(90);
        ImGui::DragFloat("плотность", &settings_.onionOpacity, 0.01f, 0.05f, 1.0f, "%.2f");
    }

    ImGui::Separator();

    if (ImGui::BeginChild("##frames", ImVec2(0, 0), ImGuiChildFlags_Borders, ImGuiWindowFlags_HorizontalScrollbar)) {
        for (int i = 0; i < static_cast<int>(doc.frames().size()); ++i) {
            ImGui::PushID(i);
            const bool active = doc.activeFrameIndex() == i;
            const std::string label = "Кадр " + std::to_string(i + 1);
            if (toolButton(label.c_str(), active, ImVec2(88, 34))) {
                doc.setActiveFrame(i);
                compositeDirty_ = true;
            }
            if (i + 1 < static_cast<int>(doc.frames().size())) ImGui::SameLine();
            ImGui::PopID();
        }
    }
    ImGui::EndChild();

    ImGui::End();
}

// ----------------------------------------------------------------------- холст
void StudioUI::toCanvasSpace(const ImVec2& screen, const ImVec2& canvasOrigin, float zoom, float* outX,
                             float* outY) const {
    *outX = (screen.x - canvasOrigin.x) / zoom;
    *outY = (screen.y - canvasOrigin.y) / zoom;
}

void StudioUI::handleCanvasInput(const ImVec2& canvasOrigin, float zoom, bool hovered) {
    ImGuiIO& io = ImGui::GetIO();
    const ImVec2 mouse = io.MousePos;

    if (hovered && io.MouseWheel != 0.0f && !io.KeyCtrl) {
        const float oldZoom = zoom;
        const float newZoom = std::clamp(oldZoom * std::pow(1.15f, io.MouseWheel), 0.05f, 12.0f);
        // Зум к курсору: точка под курсором остаётся на месте.
        const ImVec2 center(canvasOrigin.x + document_.width() * oldZoom * 0.5f,
                            canvasOrigin.y + document_.height() * oldZoom * 0.5f);
        const float ratio = newZoom / oldZoom;
        view_.panX = (mouse.x - center.x) * (ratio - 1.0f) + view_.panX * ratio;
        view_.panY = (mouse.y - center.y) * (ratio - 1.0f) + view_.panY * ratio;
        view_.zoom = newZoom;
    }

    if (hovered && ImGui::IsMouseDown(ImGuiMouseButton_Middle)) {
        const ImVec2 delta = io.MouseDelta;
        view_.panX += delta.x;
        view_.panY += delta.y;
    }

    if (!hovered) {
        if (!ImGui::IsMouseDown(ImGuiMouseButton_Left)) drawing_ = false;
        return;
    }

    float x = 0.0f;
    float y = 0.0f;
    toCanvasSpace(mouse, canvasOrigin, zoom, &x, &y);
    const int px = static_cast<int>(std::floor(x));
    const int py = static_cast<int>(std::floor(y));
    const bool inside = px >= 0 && py >= 0 && px < document_.width() && py < document_.height();

    // Пипетка: ПКМ либо Alt + ЛКМ в любом инструменте.
    if (io.MouseClicked[ImGuiMouseButton_Right] || (io.KeyAlt && io.MouseClicked[ImGuiMouseButton_Left])) {
        if (inside) {
            color_ = pickColor(document_, px, py);
            setStatus("Цвет взят из холста");
            tool_ = Tool::Eyedropper;
        }
        return;
    }

    if (tool_ == Tool::Pan) {
        if (ImGui::IsMouseDown(ImGuiMouseButton_Left)) {
            view_.panX += io.MouseDelta.x;
            view_.panY += io.MouseDelta.y;
        }
        return;
    }

    if (tool_ == Tool::Fill) {
        if (inside && io.MouseClicked[ImGuiMouseButton_Left]) {
            if (Layer* layer = activeLayer()) {
                floodFill(*layer, px, py, color_, fillTolerance_, paintMask_);
                compositeDirty_ = true;
                setStatus("Заливка");
            }
        }
        return;
    }

    if (tool_ == Tool::Eyedropper) return;

    // Кисть и ластик.
    Layer* layer = activeLayer();
    if (!layer) return;

    BrushSettings brush;
    brush.radius = brushRadius_;
    brush.hardness = brushHardness_;
    brush.opacity = brushOpacity_;
    brush.color = color_;
    brush.erase = tool_ == Tool::Eraser;
    brush.paintMask = paintMask_;

    if (io.MouseClicked[ImGuiMouseButton_Left] && inside) {
        drawing_ = true;
        lastPaintPos_ = ImVec2(x, y);
        paintDab(*layer, x, y, brush);
        compositeDirty_ = true;
    } else if (drawing_ && ImGui::IsMouseDown(ImGuiMouseButton_Left)) {
        paintStroke(*layer, lastPaintPos_.x, lastPaintPos_.y, x, y, brush);
        lastPaintPos_ = ImVec2(x, y);
        compositeDirty_ = true;
    }

    if (!ImGui::IsMouseDown(ImGuiMouseButton_Left)) drawing_ = false;
}

void StudioUI::drawCanvasWindow() {
    ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(0, 0));
    ImGui::Begin("Холст", nullptr, ImGuiWindowFlags_NoScrollbar | ImGuiWindowFlags_NoScrollWithMouse);

    const ImVec2 available = ImGui::GetContentRegionAvail();
    if (available.x > 1.0f && available.y > 1.0f) {
        const ImVec2 origin = ImGui::GetCursorScreenPos();
        if (renderer_) {
            renderer_->resize(static_cast<int>(available.x), static_cast<int>(available.y));
            renderer_->render(view_, toColor(theme::Color("#14171B")));
        }

        updateComposite();

        if (ImGui::InvisibleButton("##canvas", available,
                                   ImGuiButtonFlags_MouseButtonLeft | ImGuiButtonFlags_MouseButtonRight |
                                       ImGuiButtonFlags_MouseButtonMiddle)) {
            // клики обрабатываются ниже, кнопка нужна только для hover/active
        }
        const bool hovered = ImGui::IsItemHovered();
        ImGui::SetCursorScreenPos(origin);

        if (renderer_ && renderer_->ready()) {
            ImGui::Image(static_cast<ImTextureID>(static_cast<intptr_t>(renderer_->texture())), available);
        }

        // Геометрия холста на экране — та же формула, что и в шейдере.
        const gfx::ViewportRect rect = gfx::CanvasRenderer::canvasRect(
            view_, document_.width(), document_.height(), available.x, available.y);
        const ImVec2 canvasOrigin(origin.x + rect.x, origin.y + rect.y);

        ImDrawList* drawList = ImGui::GetWindowDrawList();
        // Рамка кадра.
        drawList->AddRect(ImVec2(canvasOrigin.x - 1, canvasOrigin.y - 1),
                          ImVec2(canvasOrigin.x + rect.width + 1, canvasOrigin.y + rect.height + 1),
                          theme::palette().borderStrong, 0.0f, 0, 1.5f);

        // Сетка по крупным клеткам, если зум достаточно большой.
        if (view_.zoom > 0.35f) {
            const float step = 64.0f * view_.zoom;
            for (float x = canvasOrigin.x + step; x < canvasOrigin.x + rect.width; x += step) {
                drawList->AddLine(ImVec2(x, canvasOrigin.y), ImVec2(x, canvasOrigin.y + rect.height),
                                  ImGui::GetColorU32(ImVec4(1, 1, 1, 0.045f)));
            }
            for (float y = canvasOrigin.y + step; y < canvasOrigin.y + rect.height; y += step) {
                drawList->AddLine(ImVec2(canvasOrigin.x, y), ImVec2(canvasOrigin.x + rect.width, y),
                                  ImGui::GetColorU32(ImVec4(1, 1, 1, 0.045f)));
            }
        }

        // Курсор кисти.
        if (hovered && (tool_ == Tool::Brush || tool_ == Tool::Eraser)) {
            const float radius = brushRadius_ * view_.zoom;
            drawList->AddCircle(ImGui::GetIO().MousePos, radius, theme::palette().accentHover, 0, 1.2f);
            drawList->AddCircleFilled(ImGui::GetIO().MousePos, 1.6f, theme::palette().accentHover);
        }

        // Калька: подпись о том, что она включена.
        if (onionSkin_) {
            drawList->AddText(ImVec2(origin.x + 10, origin.y + 8), theme::palette().onionPrev,
                              "Onion Skin: предыдущий/следующий кадр");
        }

        handleCanvasInput(canvasOrigin, view_.zoom, hovered);

        if (resetViewRequested_) {
            const float fitX = available.x / std::max(1, document_.width());
            const float fitY = available.y / std::max(1, document_.height());
            view_.zoom = std::clamp(std::min(fitX, fitY) * 0.94f, 0.05f, 12.0f);
            view_.panX = 0.0f;
            view_.panY = 0.0f;
            resetViewRequested_ = false;
        }
    }

    ImGui::End();
    ImGui::PopStyleVar();
}

void StudioUI::drawStatusBar() {
    ImGui::Begin("Строка состояния", nullptr,
                 ImGuiWindowFlags_NoScrollbar | ImGuiWindowFlags_NoScrollWithMouse | ImGuiWindowFlags_NoTitleBar);
    ImGui::Text("%s", status_.c_str());
    ImGui::SameLine();
    ImGui::TextDisabled("|  %dx%d  |  кадр %d/%d  |  слой %s  |  зум %.0f%%", document_.width(), document_.height(),
                        document_.activeFrameIndex() + 1, static_cast<int>(document_.frames().size()),
                        activeLayer() ? activeLayer()->name.c_str() : "—", view_.zoom * 100.0f);
    ImGui::End();
}

// ---------------------------------------------------------------- «О программе»
void StudioUI::drawAboutDialog() {
    if (showAbout_) {
        ImGui::OpenPopup("О программе VibeToon");
        showAbout_ = false;
    }

    ImGui::SetNextWindowSize(ImVec2(520, 0), ImGuiCond_Appearing);
    if (ImGui::BeginPopupModal("О программе VibeToon", nullptr, ImGuiWindowFlags_AlwaysAutoResize)) {
        if (iconTexture_ != 0) {
            const float width = 128.0f;
            const float height = width * 0.625f;
            ImGui::SetCursorPosX((ImGui::GetWindowWidth() - width) * 0.5f);
            ImGui::Image(static_cast<ImTextureID>(static_cast<intptr_t>(iconTexture_)), ImVec2(width, height));
        }
        ImGui::Spacing();
        const char* title = "VibeToon 1.0";
        ImGui::SetCursorPosX((ImGui::GetWindowWidth() - ImGui::CalcTextSize(title).x) * 0.5f);
        ImGui::Text("%s", title);
        const char* subtitle = "2D Animation & Raster Studio";
        ImGui::SetCursorPosX((ImGui::GetWindowWidth() - ImGui::CalcTextSize(subtitle).x) * 0.5f);
        ImGui::TextDisabled("%s", subtitle);

        ImGui::Spacing();
        ImGui::SeparatorText("Авторы");
        ImGui::TextWrapped("%s", kAuthors);

        ImGui::Spacing();
        ImGui::SeparatorText("Открытые библиотеки");
        ImGui::BulletText("Chimera — ядро слоёв и режимы наложения (MIT, Cursed Entertainment)");
        ImGui::BulletText("Dear ImGui — интерфейс (MIT, Omar Cornut)");
        ImGui::BulletText("GLFW — окно и ввод (zlib/libpng)");
        ImGui::BulletText("stb_image — декодирование изображений (MIT / общественное достояние)");

        ImGui::Spacing();
        ImGui::SeparatorText("Лицензия");
        ImGui::TextWrapped("VibeToon Joint License 1.0. Полный текст — LICENSE, уведомления — "
                           "THIRD_PARTY_NOTICES.md.");

        ImGui::Spacing();
        const float buttonWidth = 140.0f;
        ImGui::SetCursorPosX((ImGui::GetWindowWidth() - buttonWidth) * 0.5f);
        if (ImGui::Button("Закрыть", ImVec2(buttonWidth, 0))) ImGui::CloseCurrentPopup();
        ImGui::EndPopup();
    }
}

// ------------------------------------------------------------- раскладка студии
void StudioUI::buildDefaultLayout(unsigned int dockspaceId) {
    ImGui::DockBuilderRemoveNode(dockspaceId);
    ImGui::DockBuilderAddNode(dockspaceId, ImGuiDockNodeFlags_DockSpace);
    ImGui::DockBuilderSetNodeSize(dockspaceId, ImGui::GetMainViewport()->Size);

    ImGuiID center = dockspaceId;
    const ImGuiID left = ImGui::DockBuilderSplitNode(center, ImGuiDir_Left, 0.17f, nullptr, &center);
    const ImGuiID right = ImGui::DockBuilderSplitNode(center, ImGuiDir_Right, 0.24f, nullptr, &center);
    const ImGuiID bottom = ImGui::DockBuilderSplitNode(center, ImGuiDir_Down, 0.26f, nullptr, &center);

    ImGui::DockBuilderDockWindow("Инструменты", left);
    ImGui::DockBuilderDockWindow("Холст", center);
    ImGui::DockBuilderDockWindow("Слои и свойства", right);
    ImGui::DockBuilderDockWindow("Свойства", right);
    ImGui::DockBuilderDockWindow("Таймлайн", bottom);
    ImGui::DockBuilderDockWindow("Строка состояния", bottom);
    ImGui::DockBuilderFinish(dockspaceId);
    layoutBuilt_ = true;
}

// ------------------------------------------------------------------ главный кадр
void StudioUI::draw() {
    ImGuiViewport* viewport = ImGui::GetMainViewport();
    ImGui::SetNextWindowPos(viewport->WorkPos);
    ImGui::SetNextWindowSize(viewport->WorkSize);
    ImGui::SetNextWindowViewport(viewport->ID);

    ImGuiWindowFlags flags = ImGuiWindowFlags_MenuBar | ImGuiWindowFlags_NoDocking | ImGuiWindowFlags_NoTitleBar |
                             ImGuiWindowFlags_NoCollapse | ImGuiWindowFlags_NoResize | ImGuiWindowFlags_NoMove |
                             ImGuiWindowFlags_NoBringToFrontOnFocus | ImGuiWindowFlags_NoNavFocus;

    ImGui::PushStyleVar(ImGuiStyleVar_WindowRounding, 0.0f);
    ImGui::PushStyleVar(ImGuiStyleVar_WindowBorderSize, 0.0f);
    ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(0, 0));
    ImGui::Begin("##vibetoon-root", nullptr, flags);
    ImGui::PopStyleVar(3);

    drawMenuBar();

    const ImGuiID dockspaceId = ImGui::GetID("VibeToonDockSpace");
    if (!layoutBuilt_) buildDefaultLayout(dockspaceId);
    ImGui::DockSpace(dockspaceId, ImVec2(0, 0), ImGuiDockNodeFlags_None);

    // Горячие клавиши.
    ImGuiIO& io = ImGui::GetIO();
    if (!io.WantTextInput) {
        if (ImGui::IsKeyPressed(ImGuiKey_0, false)) resetViewRequested_ = true;
        if (ImGui::IsKeyPressed(ImGuiKey_1, false)) {
            view_.zoom = 1.0f;
            view_.panX = 0.0f;
            view_.panY = 0.0f;
        }
        if (ImGui::IsKeyPressed(ImGuiKey_B, false)) tool_ = Tool::Brush;
        if (ImGui::IsKeyPressed(ImGuiKey_E, false)) tool_ = Tool::Eraser;
        if (ImGui::IsKeyPressed(ImGuiKey_G, false)) tool_ = Tool::Fill;
        if (ImGui::IsKeyPressed(ImGuiKey_I, false)) tool_ = Tool::Eyedropper;
        if (ImGui::IsKeyPressed(ImGuiKey_H, false)) tool_ = Tool::Pan;
        if (ImGui::IsKeyPressed(ImGuiKey_Space, false)) playing_ = !playing_;
        if (ImGui::IsKeyPressed(ImGuiKey_N, false)) {
            document_.addFrame();
            compositeDirty_ = true;
        }
        if (ImGui::IsKeyPressed(ImGuiKey_LeftArrow, true)) {
            document_.setActiveFrame(document_.activeFrameIndex() - 1);
            compositeDirty_ = true;
        }
        if (ImGui::IsKeyPressed(ImGuiKey_RightArrow, true)) {
            document_.setActiveFrame(document_.activeFrameIndex() + 1);
            compositeDirty_ = true;
        }
    }

    ImGui::End();

    drawToolPanel();
    drawCanvasWindow();
    drawLayersPanel();
    drawPropertiesPanel();
    drawTimelinePanel();
    drawStatusBar();
    drawAboutDialog();

    if (showDemo_) ImGui::ShowDemoWindow(&showDemo_);

    // Воспроизведение таймлайна.
    if (playing_) {
        playbackAccumulator_ += static_cast<double>(io.DeltaTime);
        const double frameTime = 1.0 / std::max(1.0f, settings_.fps);
        if (playbackAccumulator_ >= frameTime) {
            playbackAccumulator_ = 0.0;
            const int next = (document_.activeFrameIndex() + 1) % static_cast<int>(document_.frames().size());
            document_.setActiveFrame(next);
            compositeDirty_ = true;
        }
    }
}

}  // namespace vibetoon::ui
