#include "gfx/CanvasRenderer.hpp"

#include <algorithm>
#include <vector>

namespace vibetoon::gfx {
namespace {

const char* kVertexShader = R"(#version 330 core
layout(location = 0) in vec2 aPos;      // -1..1
uniform vec2 uViewport;                 // размер вьюпорта в пикселях
out vec2 vPixel;
void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
    vPixel = vec2((aPos.x * 0.5 + 0.5) * uViewport.x, (1.0 - (aPos.y * 0.5 + 0.5)) * uViewport.y);
}
)";

const char* kFragmentShader = R"(#version 330 core
in vec2 vPixel;
out vec4 FragColor;

uniform sampler2D uTex;
uniform vec2 uCanvasPos;    // левый верхний угол холста на экране, px
uniform vec2 uCanvasSize;   // размер холста на экране, px
uniform vec4 uBackground;   // графитовый фон вокруг холста

const float CHECKER = 12.0;
const vec3 CHECKER_A = vec3(0.141, 0.161, 0.184);
const vec3 CHECKER_B = vec3(0.169, 0.192, 0.216);

void main() {
    vec3 color = uBackground.rgb;
    bool inside = vPixel.x >= uCanvasPos.x && vPixel.y >= uCanvasPos.y &&
                  vPixel.x < uCanvasPos.x + uCanvasSize.x && vPixel.y < uCanvasPos.y + uCanvasSize.y;

    if (!inside) {
        FragColor = vec4(color, 1.0);
        return;
    }

    vec2 local = (vPixel - uCanvasPos) / max(uCanvasSize, vec2(1.0));
    vec2 cell = floor((vPixel - uCanvasPos) / CHECKER);
    float parity = mod(cell.x + cell.y, 2.0);
    vec3 checker = mix(CHECKER_A, CHECKER_B, parity);

    vec2 uv = vec2(local.x, 1.0 - local.y);
    vec4 texel = texture(uTex, uv);
    FragColor = vec4(mix(checker, texel.rgb, texel.a), 1.0);
}
)";

}  // namespace

unsigned int CanvasRenderer::compileShader(gl::GLenum type, const char* source, std::string* error) {
    unsigned int shader = gl::fn().CreateShader(type);
    if (shader == 0) {
        if (error) *error = "glCreateShader вернул 0";
        return 0;
    }
    gl::fn().ShaderSource(shader, 1, &source, nullptr);
    gl::fn().CompileShader(shader);

    gl::GLint status = 0;
    gl::fn().GetShaderiv(shader, gl::COMPILE_STATUS, &status);
    if (status == 0) {
        gl::GLint length = 0;
        gl::fn().GetShaderiv(shader, gl::INFO_LOG_LENGTH, &length);
        std::vector<char> log(static_cast<size_t>(std::max(1, length)), '\0');
        gl::fn().GetShaderInfoLog(shader, length, nullptr, log.data());
        if (error) *error = std::string("ошибка компиляции шейдера: ") + log.data();
        gl::fn().DeleteShader(shader);
        return 0;
    }
    return shader;
}

bool CanvasRenderer::buildProgram(std::string* error) {
    unsigned int vertex = compileShader(gl::VERTEX_SHADER, kVertexShader, error);
    if (vertex == 0) return false;
    unsigned int fragment = compileShader(gl::FRAGMENT_SHADER, kFragmentShader, error);
    if (fragment == 0) {
        gl::fn().DeleteShader(vertex);
        return false;
    }

    program_ = gl::fn().CreateProgram();
    gl::fn().AttachShader(program_, vertex);
    gl::fn().AttachShader(program_, fragment);
    gl::fn().LinkProgram(program_);
    gl::fn().DeleteShader(vertex);
    gl::fn().DeleteShader(fragment);

    gl::GLint status = 0;
    gl::fn().GetProgramiv(program_, gl::LINK_STATUS, &status);
    if (status == 0) {
        gl::GLint length = 0;
        gl::fn().GetProgramiv(program_, gl::INFO_LOG_LENGTH, &length);
        std::vector<char> log(static_cast<size_t>(std::max(1, length)), '\0');
        gl::fn().GetProgramInfoLog(program_, length, nullptr, log.data());
        if (error) *error = std::string("ошибка линковки шейдерной программы: ") + log.data();
        gl::fn().DeleteProgram(program_);
        program_ = 0;
        return false;
    }

    uniformTexture_ = gl::fn().GetUniformLocation(program_, "uTex");
    uniformViewport_ = gl::fn().GetUniformLocation(program_, "uViewport");
    uniformCanvasPos_ = gl::fn().GetUniformLocation(program_, "uCanvasPos");
    uniformCanvasSize_ = gl::fn().GetUniformLocation(program_, "uCanvasSize");
    uniformBackground_ = gl::fn().GetUniformLocation(program_, "uBackground");

    const float quad[] = {-1.0f, -1.0f, 1.0f, -1.0f, 1.0f, 1.0f,
                          -1.0f, -1.0f, 1.0f, 1.0f,  -1.0f, 1.0f};

    gl::fn().GenVertexArrays(1, &vao_);
    gl::fn().GenBuffers(1, &vbo_);
    gl::fn().BindVertexArray(vao_);
    gl::fn().BindBuffer(gl::ARRAY_BUFFER, vbo_);
    gl::fn().BufferData(gl::ARRAY_BUFFER, sizeof(quad), quad, gl::STATIC_DRAW);
    gl::fn().EnableVertexAttribArray(0);
    gl::fn().VertexAttribPointer(0, 2, gl::FLOAT, gl::FALSE, 2 * sizeof(float), nullptr);
    gl::fn().BindVertexArray(0);
    return true;
}

bool CanvasRenderer::initialize(std::string* error) {
    if (!buildProgram(error)) return false;

    gl::fn().GenTextures(1, &colorTexture_);
    if (colorTexture_ == 0) {
        if (error) *error = "не удалось создать текстуру холста";
        return false;
    }
    gl::fn().BindTexture(gl::TEXTURE_2D, colorTexture_);
    gl::fn().TexParameteri(gl::TEXTURE_2D, gl::TEXTURE_MIN_FILTER, gl::LINEAR);
    gl::fn().TexParameteri(gl::TEXTURE_2D, gl::TEXTURE_MAG_FILTER, gl::LINEAR);
    gl::fn().TexParameteri(gl::TEXTURE_2D, gl::TEXTURE_WRAP_S, gl::CLAMP_TO_EDGE);
    gl::fn().TexParameteri(gl::TEXTURE_2D, gl::TEXTURE_WRAP_T, gl::CLAMP_TO_EDGE);

    gl::fn().GenFramebuffers(1, &framebuffer_);
    if (framebuffer_ == 0) {
        if (error) *error = "не удалось создать FBO холста";
        return false;
    }
    rebuildFramebuffer();
    return true;
}

bool CanvasRenderer::rebuildFramebuffer() {
    if (framebuffer_ == 0) return false;
    const int width = std::max(1, framebufferWidth_);
    const int height = std::max(1, framebufferHeight_);

    gl::fn().BindTexture(gl::TEXTURE_2D, colorTexture_);
    gl::fn().TexImage2D(gl::TEXTURE_2D, 0, static_cast<gl::GLint>(gl::RGBA8), width, height, 0, gl::RGBA,
                        gl::UNSIGNED_BYTE, nullptr);

    gl::fn().BindFramebuffer(gl::FRAMEBUFFER, framebuffer_);
    gl::fn().FramebufferTexture2D(gl::FRAMEBUFFER, gl::COLOR_ATTACHMENT0, gl::TEXTURE_2D, colorTexture_, 0);
    const gl::GLenum status = gl::fn().CheckFramebufferStatus(gl::FRAMEBUFFER);
    gl::fn().BindFramebuffer(gl::FRAMEBUFFER, 0);
    return status == gl::FRAMEBUFFER_COMPLETE;
}

void CanvasRenderer::resize(int width, int height) {
    width = std::max(1, width);
    height = std::max(1, height);
    if (width == framebufferWidth_ && height == framebufferHeight_) return;
    framebufferWidth_ = width;
    framebufferHeight_ = height;
    rebuildFramebuffer();
}

void CanvasRenderer::uploadComposite(const std::vector<uint8_t>& rgba, int width, int height) {
    if (colorTexture_ == 0 || width <= 0 || height <= 0) return;
    // Кадр живёт в собственной текстуре: FBO пересоздаётся под размер вьюпорта
    // и не должен зависеть от размера документа.
    if (!canvasTexture_.valid() || canvasTexture_.width() != width || canvasTexture_.height() != height) {
        canvasTexture_.create(width, height, rgba);
    } else {
        canvasTexture_.update(rgba, width, height);
    }
    canvasTextureId_ = canvasTexture_.id();
    canvasWidth_ = width;
    canvasHeight_ = height;
}

ViewportRect CanvasRenderer::canvasRect(const CanvasView& view, int canvasWidth, int canvasHeight,
                                        float viewportWidth, float viewportHeight) {
    const float zoom = std::max(0.02f, view.zoom);
    const float width = static_cast<float>(canvasWidth) * zoom;
    const float height = static_cast<float>(canvasHeight) * zoom;
    ViewportRect rect;
    rect.width = width;
    rect.height = height;
    rect.x = (viewportWidth - width) * 0.5f + view.panX;
    rect.y = (viewportHeight - height) * 0.5f + view.panY;
    return rect;
}

void CanvasRenderer::render(const CanvasView& view, const Color& background) {
    if (!ready()) return;

    gl::fn().BindFramebuffer(gl::FRAMEBUFFER, framebuffer_);
    gl::fn().Viewport(0, 0, framebufferWidth_, framebufferHeight_);
    gl::fn().Disable(gl::DEPTH_TEST);
    gl::fn().Disable(gl::SCISSOR_TEST);
    gl::fn().ClearColor(toFloat01(background.r), toFloat01(background.g), toFloat01(background.b), 1.0f);
    gl::fn().Clear(gl::COLOR_BUFFER_BIT);

    const ViewportRect rect = canvasRect(view, canvasWidth_, canvasHeight_, static_cast<float>(framebufferWidth_),
                                         static_cast<float>(framebufferHeight_));

    gl::fn().UseProgram(program_);
    gl::fn().Uniform2f(uniformViewport_, static_cast<float>(framebufferWidth_), static_cast<float>(framebufferHeight_));
    gl::fn().Uniform2f(uniformCanvasPos_, rect.x, rect.y);
    gl::fn().Uniform2f(uniformCanvasSize_, rect.width, rect.height);
    gl::fn().Uniform4f(uniformBackground_, toFloat01(background.r), toFloat01(background.g),
                       toFloat01(background.b), toFloat01(background.a));
    gl::fn().Uniform1i(uniformTexture_, 0);

    gl::fn().ActiveTexture(gl::TEXTURE0);
    gl::fn().BindTexture(gl::TEXTURE_2D, canvasTextureId_ != 0 ? canvasTextureId_ : colorTexture_);
    gl::fn().BindVertexArray(vao_);
    gl::fn().DrawArrays(gl::TRIANGLES, 0, 6);
    gl::fn().BindVertexArray(0);
    gl::fn().BindTexture(gl::TEXTURE_2D, 0);
    gl::fn().UseProgram(0);
    gl::fn().BindFramebuffer(gl::FRAMEBUFFER, 0);
}

void CanvasRenderer::shutdown() {
    if (framebuffer_) gl::fn().DeleteFramebuffers(1, &framebuffer_);
    if (colorTexture_) gl::fn().DeleteTextures(1, &colorTexture_);
    if (vbo_) gl::fn().DeleteBuffers(1, &vbo_);
    if (vao_) gl::fn().DeleteVertexArrays(1, &vao_);
    if (program_) gl::fn().DeleteProgram(program_);
    framebuffer_ = colorTexture_ = vbo_ = vao_ = program_ = 0;
    canvasTextureId_ = 0;
    canvasTexture_.destroy();
}

}  // namespace vibetoon::gfx
