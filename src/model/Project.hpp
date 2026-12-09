// VibeToon — настройки, пути пользовательских данных и ресурсы приложения.
#pragma once

#include <filesystem>
#include <string>

namespace vibetoon {

struct ProjectSettings {
    float fps = 12.0f;
    bool onionSkin = false;
    int onionPrev = 1;
    int onionNext = 1;
    float onionOpacity = 0.35f;
    float brushRadius = 18.0f;
    float brushHardness = 0.6f;
    float brushOpacity = 0.85f;
    int canvasWidth = 1600;
    int canvasHeight = 900;
    std::string lastProjectPath;
};

namespace paths {

// %APPDATA%/VibeToon на Windows, ~/.config/VibeToon на Linux/macOS.
std::filesystem::path configDir();
// %LOCALAPPDATA%/VibeToon (Windows) или ~/.local/share/VibeToon — кеши, автосохранения.
std::filesystem::path dataDir();
// Каталог с ресурсами (иконки) рядом с исполняемым файлом.
std::filesystem::path assetsDir();
void setExecutablePath(const char* argv0);

bool loadSettings(ProjectSettings& settings);
bool saveSettings(const ProjectSettings& settings);

}  // namespace paths
}  // namespace vibetoon
