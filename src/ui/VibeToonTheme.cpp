#include "ui/VibeToonTheme.hpp"

#include <cstdio>
#include <cstring>

namespace vibetoon::ui::theme {
namespace {

Palette g_palette;
bool g_paletteReady = false;

ImVec4 parseHex(const char* hex) {
    if (!hex) return ImVec4(1, 0, 1, 1);
    if (*hex == '#') ++hex;
    unsigned int r = 0, g = 0, b = 0, a = 255;
    const size_t length = std::strlen(hex);
    if (length >= 8) {
        std::sscanf(hex, "%2x%2x%2x%2x", &r, &g, &b, &a);
    } else {
        std::sscanf(hex, "%2x%2x%2x", &r, &g, &b);
    }
    return ImVec4(static_cast<float>(r) / 255.0f, static_cast<float>(g) / 255.0f, static_cast<float>(b) / 255.0f,
                  static_cast<float>(a) / 255.0f);
}

}  // namespace

ImVec4 Color(const char* hex) { return parseHex(hex); }

ImU32 U32(const char* hex) { return ImGui::ColorConvertFloat4ToU32(parseHex(hex)); }

const Palette& palette() {
    if (g_paletteReady) return g_palette;
    // Токены темы: vibetoon-branding/theme-tokens.json
    g_palette.backgroundCanvas = U32("#14171B");
    g_palette.backgroundWindow = U32("#1A1E23");
    g_palette.backgroundPanel = U32("#20252B");
    g_palette.backgroundPanelAlt = U32("#262C33");
    g_palette.backgroundDock = U32("#1E2329");
    g_palette.backgroundInput = U32("#171B20");
    g_palette.border = U32("#333B45");
    g_palette.borderStrong = U32("#3F4956");
    g_palette.accent = U32("#4C7FB0");
    g_palette.accentHover = U32("#5E93C6");
    g_palette.accentActive = U32("#3E6A94");
    g_palette.accentDim = U32("#2C4E6E");
    g_palette.text = U32("#DCE2E8");
    g_palette.textDim = U32("#93A0AE");
    g_palette.textDisabled = U32("#6B7581");
    g_palette.checkerLight = U32("#2A3037");
    g_palette.checkerDark = U32("#232930");
    g_palette.onionPrev = U32("#B45A5A");
    g_palette.onionNext = U32("#5AB47A");
    g_palette.success = U32("#5FA97A");
    g_palette.warning = U32("#C89B4A");
    g_palette.danger = U32("#B45A5A");
    g_paletteReady = true;
    return g_palette;
}

ImVec4 canvasBackground() { return Color("#14171B"); }

ImVec4 windowBackground() { return Color("#1A1E23"); }

void apply() {
    ImGuiStyle& style = ImGui::GetStyle();
    const ImVec4 bgWindow = Color("#1A1E23");
    const ImVec4 bgPanel = Color("#20252B");
    const ImVec4 bgPanelAlt = Color("#262C33");
    const ImVec4 bgDock = Color("#1E2329");
    const ImVec4 bgInput = Color("#171B20");
    const ImVec4 border = Color("#333B45");
    const ImVec4 borderStrong = Color("#3F4956");
    const ImVec4 accent = Color("#4C7FB0");
    const ImVec4 accentHover = Color("#5E93C6");
    const ImVec4 accentActive = Color("#3E6A94");
    const ImVec4 accentDim = Color("#2C4E6E");
    const ImVec4 text = Color("#DCE2E8");
    const ImVec4 textDim = Color("#93A0AE");
    const ImVec4 textDisabled = Color("#6B7581");

    style.WindowRounding = kRounding;
    style.ChildRounding = kRounding;
    style.FrameRounding = kRoundingSmall;
    style.PopupRounding = kRounding;
    style.ScrollbarRounding = kRounding;
    style.GrabRounding = kRoundingSmall;
    style.TabRounding = kRoundingSmall;
    style.WindowBorderSize = kBorderThickness;
    style.ChildBorderSize = kBorderThickness;
    style.FrameBorderSize = 0.0f;
    style.PopupBorderSize = kBorderThickness;
    style.TabBorderSize = 0.0f;
    style.WindowPadding = ImVec2(8, 8);
    style.FramePadding = ImVec2(8, 4);
    style.ItemSpacing = ImVec2(7, 5);
    style.ItemInnerSpacing = ImVec2(6, 4);
    style.ScrollbarSize = 12.0f;
    style.GrabMinSize = 10.0f;
    style.WindowTitleAlign = ImVec2(0.0f, 0.5f);
    style.SeparatorTextBorderSize = 1.0f;
    style.SeparatorTextPadding = ImVec2(16, 4);

    ImVec4* c = style.Colors;
    c[ImGuiCol_Text] = text;
    c[ImGuiCol_TextDisabled] = textDisabled;
    c[ImGuiCol_WindowBg] = bgWindow;
    c[ImGuiCol_ChildBg] = bgPanel;
    c[ImGuiCol_PopupBg] = bgPanelAlt;
    c[ImGuiCol_Border] = border;
    c[ImGuiCol_BorderShadow] = ImVec4(0, 0, 0, 0);
    c[ImGuiCol_FrameBg] = bgInput;
    c[ImGuiCol_FrameBgHovered] = bgPanelAlt;
    c[ImGuiCol_FrameBgActive] = accentDim;
    c[ImGuiCol_TitleBg] = bgPanel;
    c[ImGuiCol_TitleBgActive] = bgPanelAlt;
    c[ImGuiCol_TitleBgCollapsed] = bgDock;
    c[ImGuiCol_MenuBarBg] = bgPanel;
    c[ImGuiCol_ScrollbarBg] = bgDock;
    c[ImGuiCol_ScrollbarGrab] = border;
    c[ImGuiCol_ScrollbarGrabHovered] = borderStrong;
    c[ImGuiCol_ScrollbarGrabActive] = accent;
    c[ImGuiCol_CheckMark] = accentHover;
    c[ImGuiCol_SliderGrab] = accent;
    c[ImGuiCol_SliderGrabActive] = accentHover;
    c[ImGuiCol_Button] = bgPanelAlt;
    c[ImGuiCol_ButtonHovered] = accent;
    c[ImGuiCol_ButtonActive] = accentActive;
    c[ImGuiCol_Header] = accentDim;
    c[ImGuiCol_HeaderHovered] = accent;
    c[ImGuiCol_HeaderActive] = accentActive;
    c[ImGuiCol_Separator] = border;
    c[ImGuiCol_SeparatorHovered] = accent;
    c[ImGuiCol_SeparatorActive] = accentHover;
    c[ImGuiCol_ResizeGrip] = border;
    c[ImGuiCol_ResizeGripHovered] = accent;
    c[ImGuiCol_ResizeGripActive] = accentHover;
    c[ImGuiCol_Tab] = bgPanel;
    c[ImGuiCol_TabHovered] = accent;
    c[ImGuiCol_TabSelected] = bgPanelAlt;
    c[ImGuiCol_TabSelectedOverline] = accent;
    c[ImGuiCol_TabDimmed] = bgDock;
    c[ImGuiCol_TabDimmedSelected] = bgPanel;
    c[ImGuiCol_TabDimmedSelectedOverline] = borderStrong;
    c[ImGuiCol_DockingPreview] = ImVec4(accent.x, accent.y, accent.z, 0.55f);
    c[ImGuiCol_DockingEmptyBg] = bgDock;
    c[ImGuiCol_PlotLines] = accentHover;
    c[ImGuiCol_PlotLinesHovered] = accent;
    c[ImGuiCol_PlotHistogram] = accent;
    c[ImGuiCol_PlotHistogramHovered] = accentHover;
    c[ImGuiCol_TableHeaderBg] = bgPanel;
    c[ImGuiCol_TableBorderStrong] = borderStrong;
    c[ImGuiCol_TableBorderLight] = border;
    c[ImGuiCol_TableRowBg] = ImVec4(0, 0, 0, 0);
    c[ImGuiCol_TableRowBgAlt] = ImVec4(1, 1, 1, 0.02f);
    c[ImGuiCol_TextLink] = accentHover;
    c[ImGuiCol_TextSelectedBg] = ImVec4(accent.x, accent.y, accent.z, 0.45f);
    c[ImGuiCol_DragDropTarget] = accentHover;
    c[ImGuiCol_NavCursor] = accent;
    c[ImGuiCol_NavWindowingHighlight] = accentHover;
    c[ImGuiCol_NavWindowingDimBg] = ImVec4(0, 0, 0, 0.45f);
    c[ImGuiCol_ModalWindowDimBg] = ImVec4(0.02f, 0.02f, 0.03f, 0.62f);

    (void)textDim;
    (void)palette();
}

}  // namespace vibetoon::ui::theme
