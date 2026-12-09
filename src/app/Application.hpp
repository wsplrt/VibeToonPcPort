// VibeToon — окно GLFW + контекст OpenGL 3.3 + Dear ImGui + цикл рендера.
#pragma once

#include <string>

#include "gfx/CanvasRenderer.hpp"
#include "ui/StudioUI.hpp"

struct GLFWwindow;

namespace vibetoon::app {

class Application {
public:
    Application() = default;
    ~Application();

    int run(int argc, char** argv);

private:
    bool initialize(std::string* error);
    void shutdown();
    void applyWindowIcon();
    void frame();

    GLFWwindow* window_ = nullptr;
    gfx::CanvasRenderer renderer_;
    ui::StudioUI studio_;
    std::string statusMessage_;
    bool imguiReady_ = false;
    bool glfwReady_ = false;
    bool glLoaded_ = false;
};

}  // namespace vibetoon::app
