#include "app/Application.hpp"

#include <cstdio>
#include <filesystem>
#include <vector>

#include "GLFW/glfw3.h"
#include "gfx/GLCore.hpp"
#include "gfx/Texture.hpp"
#include "imgui.h"
#include "imgui_impl_glfw.h"
#include "imgui_impl_opengl3.h"
#include "model/Project.hpp"
#include "ui/VibeToonTheme.hpp"

namespace vibetoon::app {
namespace {

void glfwErrorCallback(int code, const char* description) {
    std::fprintf(stderr, "[VibeToon] GLFW error %d: %s\n", code, description ? description : "?");
}

}  // namespace

Application::~Application() { shutdown(); }

void Application::applyWindowIcon() {
    if (!window_) return;

    const std::filesystem::path iconPath = paths::assetsDir() / "vibetoon-icon-256.png";
    int width = 0;
    int height = 0;
    std::vector<uint8_t> rgba;
    std::string error;
    if (!gfx::decodeImage(iconPath.string(), &width, &height, &rgba, &error)) {
        std::fprintf(stderr, "[VibeToon] иконка окна не загружена: %s\n", error.c_str());
        return;
    }
    GLFWimage image;
    image.width = width;
    image.height = height;
    image.pixels = rgba.data();
    glfwSetWindowIcon(window_, 1, &image);
}

bool Application::initialize(std::string* error) {
    glfwSetErrorCallback(glfwErrorCallback);
    if (!glfwInit()) {
        if (error) *error = "не удалось инициализировать GLFW";
        return false;
    }
    glfwReady_ = true;

    glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
    glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
    glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
    glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);
    glfwWindowHint(GLFW_SAMPLES, 4);
#if defined(__APPLE__)
    glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);
#endif

    window_ = glfwCreateWindow(1600, 950, "VibeToon", nullptr, nullptr);
    if (!window_) {
        if (error) *error = "не удалось создать окно VibeToon (нужен OpenGL 3.3)";
        return false;
    }

    glfwMakeContextCurrent(window_);
    glfwSwapInterval(1);

    if (!gl::load(reinterpret_cast<void* (*)(const char*)>(glfwGetProcAddress))) {
        if (error) *error = "не удалось загрузить функции OpenGL 3.3 (устаревший драйвер?)";
        return false;
    }
    glLoaded_ = true;

    IMGUI_CHECKVERSION();
    ImGui::CreateContext();
    ImGuiIO& io = ImGui::GetIO();
    io.ConfigFlags |= ImGuiConfigFlags_DockingEnable;
    io.ConfigFlags |= ImGuiConfigFlags_NavEnableKeyboard;
    io.IniFilename = nullptr;  // раскладка студии строится кодом
    io.LogFilename = nullptr;

    ui::theme::apply();

    if (!ImGui_ImplGlfw_InitForOpenGL(window_, true)) {
        if (error) *error = "не удалось инициализировать бэкенд Dear ImGui для GLFW";
        return false;
    }
    if (!ImGui_ImplOpenGL3_Init("#version 330 core")) {
        if (error) *error = "не удалось инициализировать бэкенд Dear ImGui для OpenGL3";
        return false;
    }
    imguiReady_ = true;

    applyWindowIcon();

    if (!renderer_.initialize(error)) return false;

    int framebufferWidth = 0;
    int framebufferHeight = 0;
    glfwGetFramebufferSize(window_, &framebufferWidth, &framebufferHeight);
    renderer_.resize(framebufferWidth, framebufferHeight);

    if (!studio_.initialize(&renderer_, error)) {
        // Отсутствие иконки — не повод не запускаться.
        std::fprintf(stderr, "[VibeToon] предупреждение: %s\n", error && !error->empty() ? error->c_str() : "?");
        if (error) error->clear();
    }
    studio_.onViewportResized(framebufferWidth, framebufferHeight);
    return true;
}

void Application::frame() {
    ImGui_ImplOpenGL3_NewFrame();
    ImGui_ImplGlfw_NewFrame();
    ImGui::NewFrame();

    studio_.draw();

    ImGui::Render();
    int framebufferWidth = 0;
    int framebufferHeight = 0;
    glfwGetFramebufferSize(window_, &framebufferWidth, &framebufferHeight);
    gl::fn().BindFramebuffer(gl::FRAMEBUFFER, 0);
    gl::fn().Viewport(0, 0, framebufferWidth, framebufferHeight);
    const ImVec4 background = ui::theme::windowBackground();
    gl::fn().ClearColor(background.x, background.y, background.z, 1.0f);
    gl::fn().Clear(gl::COLOR_BUFFER_BIT);
    ImGui_ImplOpenGL3_RenderDrawData(ImGui::GetDrawData());
    glfwSwapBuffers(window_);
}

int Application::run(int argc, char** argv) {
    (void)argc;
    paths::setExecutablePath(argv[0]);

    std::string error;
    if (!initialize(&error)) {
        std::fprintf(stderr, "[VibeToon] запуск невозможен: %s\n", error.c_str());
        shutdown();
        return 1;
    }

    while (!glfwWindowShouldClose(window_) && !studio_.shouldClose()) {
        glfwPollEvents();
        // Свёрнутое окно: не жжём CPU.
        if (glfwGetWindowAttrib(window_, GLFW_ICONIFIED) != 0) {
            glfwWaitEventsTimeout(0.1);
            continue;
        }
        int framebufferWidth = 0;
        int framebufferHeight = 0;
        glfwGetFramebufferSize(window_, &framebufferWidth, &framebufferHeight);
        if (framebufferWidth > 0 && framebufferHeight > 0) {
            studio_.onViewportResized(framebufferWidth, framebufferHeight);
        }
        frame();
    }

    shutdown();
    return 0;
}

void Application::shutdown() {
    studio_.shutdown();
    renderer_.shutdown();

    if (imguiReady_) {
        ImGui_ImplOpenGL3_Shutdown();
        ImGui_ImplGlfw_Shutdown();
        ImGui::DestroyContext();
        imguiReady_ = false;
    }
    if (window_) {
        glfwDestroyWindow(window_);
        window_ = nullptr;
    }
    if (glfwReady_) {
        glfwTerminate();
        glfwReady_ = false;
    }
    (void)glLoaded_;
}

}  // namespace vibetoon::app
