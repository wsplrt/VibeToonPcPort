// VibeToon — OpenGL-холст: FBO вьюпорта, шахматка прозрачности, отрисовка
// сведённого кадра с зумом и панорамированием.
#pragma once

#include <cstdint>
#include <string>
#include <vector>

#include "gfx/GLCore.hpp"
#include "gfx/Texture.hpp"
#include "model/Document.hpp"

namespace vibetoon::gfx {

struct CanvasView {
    float zoom = 1.0f;
    float panX = 0.0f;  // смещение в пикселях вьюпорта
    float panY = 0.0f;
};

struct ViewportRect {
    float x = 0.0f;
    float y = 0.0f;
    float width = 0.0f;
    float height = 0.0f;  // в пикселях фреймбуфера
};

class CanvasRenderer {
public:
    bool initialize(std::string* error);
    void shutdown();

    void resize(int width, int height);
    void uploadComposite(const std::vector<uint8_t>& rgba, int width, int height);
    void render(const CanvasView& view, const Color& background);

    unsigned int texture() const { return colorTexture_; }
    int framebufferWidth() const { return framebufferWidth_; }
    int framebufferHeight() const { return framebufferHeight_; }
    bool ready() const { return program_ != 0 && framebuffer_ != 0; }

    // Геометрия холста на экране при текущем вью: пригодится UI для сетки и рамки.
    static ViewportRect canvasRect(const CanvasView& view, int canvasWidth, int canvasHeight, float viewportWidth,
                                   float viewportHeight);

private:
    bool rebuildFramebuffer();
    bool buildProgram(std::string* error);
    unsigned int compileShader(gl::GLenum type, const char* source, std::string* error);

    unsigned int framebuffer_ = 0;
    unsigned int colorTexture_ = 0;
    unsigned int program_ = 0;
    unsigned int vao_ = 0;
    unsigned int vbo_ = 0;
    int framebufferWidth_ = 0;
    int framebufferHeight_ = 0;
    unsigned int canvasTextureId_ = 0;
    int canvasWidth_ = 0;
    int canvasHeight_ = 0;
    Texture canvasTexture_;  // сведённый кадр (отдельно от текстуры FBO)

    int uniformTexture_ = -1;
    int uniformViewport_ = -1;
    int uniformCanvasPos_ = -1;
    int uniformCanvasSize_ = -1;
    int uniformBackground_ = -1;
};

}  // namespace vibetoon::gfx
