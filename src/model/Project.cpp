#include "model/Project.hpp"

#include <cstdlib>
#include <fstream>
#include <map>
#include <sstream>

namespace vibetoon::paths {
namespace {

std::filesystem::path g_executableDir;

std::filesystem::path envPath(const char* name) {
    const char* value = std::getenv(name);
    return value ? std::filesystem::path(value) : std::filesystem::path();
}

std::filesystem::path settingsFile() { return configDir() / "settings.ini"; }

}  // namespace

std::filesystem::path configDir() {
#if defined(_WIN32)
    std::filesystem::path base = envPath("APPDATA");
    if (base.empty()) base = std::filesystem::current_path();
    return base / "VibeToon";
#elif defined(__APPLE__)
    std::filesystem::path home = envPath("HOME");
    return home / "Library" / "Application Support" / "VibeToon";
#else
    std::filesystem::path config = envPath("XDG_CONFIG_HOME");
    if (config.empty()) config = envPath("HOME") / ".config";
    return config / "VibeToon";
#endif
}

std::filesystem::path dataDir() {
#if defined(_WIN32)
    std::filesystem::path base = envPath("LOCALAPPDATA");
    if (base.empty()) base = configDir();
    return base / "VibeToon";
#elif defined(__APPLE__)
    return configDir();
#else
    std::filesystem::path share = envPath("XDG_DATA_HOME");
    if (share.empty()) share = envPath("HOME") / ".local" / "share";
    return share / "VibeToon";
#endif
}

std::filesystem::path assetsDir() {
    if (!g_executableDir.empty()) {
        std::filesystem::path candidate = g_executableDir / VIBETOON_ASSETS_DIR;
        if (std::filesystem::exists(candidate)) return candidate;
    }
    std::filesystem::path relative = std::filesystem::path(VIBETOON_ASSETS_DIR);
    if (std::filesystem::exists(relative)) return std::filesystem::absolute(relative);
    return relative;
}

void setExecutablePath(const char* argv0) {
    if (!argv0) return;
    std::error_code ec;
    std::filesystem::path exe = std::filesystem::absolute(argv0, ec);
    if (ec) return;
    g_executableDir = exe.parent_path();
}

bool loadSettings(ProjectSettings& settings) {
    std::ifstream file(settingsFile());
    if (!file) return false;

    std::map<std::string, std::string> values;
    std::string line;
    while (std::getline(file, line)) {
        const auto pos = line.find('=');
        if (pos == std::string::npos) continue;
        values[line.substr(0, pos)] = line.substr(pos + 1);
    }

    auto readFloat = [&](const char* key, float fallback) {
        auto it = values.find(key);
        if (it == values.end()) return fallback;
        try {
            return std::stof(it->second);
        } catch (...) {
            return fallback;
        }
    };
    auto readInt = [&](const char* key, int fallback) {
        return static_cast<int>(readFloat(key, static_cast<float>(fallback)));
    };
    auto readBool = [&](const char* key, bool fallback) {
        auto it = values.find(key);
        if (it == values.end()) return fallback;
        return it->second == "1" || it->second == "true";
    };

    settings.fps = readFloat("fps", settings.fps);
    settings.onionSkin = readBool("onionSkin", settings.onionSkin);
    settings.onionPrev = readInt("onionPrev", settings.onionPrev);
    settings.onionNext = readInt("onionNext", settings.onionNext);
    settings.onionOpacity = readFloat("onionOpacity", settings.onionOpacity);
    settings.brushRadius = readFloat("brushRadius", settings.brushRadius);
    settings.brushHardness = readFloat("brushHardness", settings.brushHardness);
    settings.brushOpacity = readFloat("brushOpacity", settings.brushOpacity);
    settings.canvasWidth = readInt("canvasWidth", settings.canvasWidth);
    settings.canvasHeight = readInt("canvasHeight", settings.canvasHeight);
    if (auto it = values.find("lastProjectPath"); it != values.end()) settings.lastProjectPath = it->second;
    return true;
}

bool saveSettings(const ProjectSettings& settings) {
    std::error_code ec;
    std::filesystem::create_directories(configDir(), ec);

    std::ostringstream out;
    out << "; VibeToon settings\n";
    out << "fps=" << settings.fps << "\n";
    out << "onionSkin=" << (settings.onionSkin ? 1 : 0) << "\n";
    out << "onionPrev=" << settings.onionPrev << "\n";
    out << "onionNext=" << settings.onionNext << "\n";
    out << "onionOpacity=" << settings.onionOpacity << "\n";
    out << "brushRadius=" << settings.brushRadius << "\n";
    out << "brushHardness=" << settings.brushHardness << "\n";
    out << "brushOpacity=" << settings.brushOpacity << "\n";
    out << "canvasWidth=" << settings.canvasWidth << "\n";
    out << "canvasHeight=" << settings.canvasHeight << "\n";
    out << "lastProjectPath=" << settings.lastProjectPath << "\n";

    std::ofstream file(settingsFile(), std::ios::trunc);
    if (!file) return false;
    file << out.str();
    return true;
}

}  // namespace vibetoon::paths
