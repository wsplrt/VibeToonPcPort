// VibeToon — графитово-синяя тема Dear ImGui.
// Значения совпадают с vibetoon-branding/theme-tokens.json.
#pragma once

#include "imgui.h"

namespace vibetoon::ui {

struct Palette {
    ImU32 backgroundCanvas = 0;
    ImU32 backgroundWindow = 0;
    ImU32 backgroundPanel = 0;
    ImU32 backgroundPanelAlt = 0;
    ImU32 backgroundDock = 0;
    ImU32 backgroundInput = 0;
    ImU32 border = 0;
    ImU32 borderStrong = 0;
    ImU32 accent = 0;
    ImU32 accentHover = 0;
    ImU32 accentActive = 0;
    ImU32 accentDim = 0;
    ImU32 text = 0;
    ImU32 textDim = 0;
    ImU32 textDisabled = 0;
    ImU32 checkerLight = 0;
    ImU32 checkerDark = 0;
    ImU32 onionPrev = 0;
    ImU32 onionNext = 0;
    ImU32 success = 0;
    ImU32 warning = 0;
    ImU32 danger = 0;
};

// Токены в виде ImVec4 — для стиля ImGui и GL-фона холста.
namespace theme {

inline constexpr float kRounding = 5.0f;
inline constexpr float kRoundingSmall = 4.0f;
inline constexpr float kBorderThickness = 1.0f;

ImVec4 Color(const char* hex);
ImU32 U32(const char* hex);

const Palette& palette();

// Применяет палитру, скругления 4–6 px и тонкие границы ко всему стилю ImGui.
void apply();

// Графитовый фон холста в виде ImVec4 (нужен GL-рендереру).
ImVec4 canvasBackground();
ImVec4 windowBackground();

}  // namespace theme
}  // namespace vibetoon::ui
