#include "gfx/Texture.hpp"

#include <utility>

#include "gfx/GLCore.hpp"

#define STB_IMAGE_IMPLEMENTATION
#define STBI_ONLY_PNG
#define STBI_ONLY_JPEG
#include "stb/stb_image.h"

namespace vibetoon::gfx {

Texture::~Texture() { destroy(); }

Texture::Texture(Texture&& other) noexcept : id_(other.id_), width_(other.width_), height_(other.height_) {
    other.id_ = 0;
    other.width_ = 0;
    other.height_ = 0;
}

Texture& Texture::operator=(Texture&& other) noexcept {
    if (this != &other) {
        destroy();
        id_ = other.id_;
        width_ = other.width_;
        height_ = other.height_;
        other.id_ = 0;
        other.width_ = 0;
        other.height_ = 0;
    }
    return *this;
}

void Texture::destroy() {
    if (id_ != 0) {
        gl::fn().DeleteTextures(1, &id_);
        id_ = 0;
    }
    width_ = 0;
    height_ = 0;
}

bool Texture::create(int width, int height, const std::vector<uint8_t>& rgba) {
    if (width <= 0 || height <= 0) return false;
    if (id_ == 0) {
        gl::fn().GenTextures(1, &id_);
        if (id_ == 0) return false;
    }
    width_ = width;
    height_ = height;

    gl::fn().BindTexture(gl::TEXTURE_2D, id_);
    gl::fn().PixelStorei(gl::UNPACK_ALIGNMENT, 1);
    gl::fn().TexParameteri(gl::TEXTURE_2D, gl::TEXTURE_MIN_FILTER, gl::LINEAR);
    gl::fn().TexParameteri(gl::TEXTURE_2D, gl::TEXTURE_MAG_FILTER, gl::LINEAR);
    gl::fn().TexParameteri(gl::TEXTURE_2D, gl::TEXTURE_WRAP_S, gl::CLAMP_TO_EDGE);
    gl::fn().TexParameteri(gl::TEXTURE_2D, gl::TEXTURE_WRAP_T, gl::CLAMP_TO_EDGE);
    gl::fn().TexImage2D(gl::TEXTURE_2D, 0, static_cast<gl::GLint>(gl::RGBA8), width, height, 0, gl::RGBA,
                        gl::UNSIGNED_BYTE, rgba.empty() ? nullptr : rgba.data());
    gl::fn().BindTexture(gl::TEXTURE_2D, 0);
    return true;
}

bool Texture::update(const std::vector<uint8_t>& rgba, int width, int height) {
    if (id_ == 0 || width != width_ || height != height_) return create(width, height, rgba);
    if (rgba.empty()) return true;

    gl::fn().BindTexture(gl::TEXTURE_2D, id_);
    gl::fn().PixelStorei(gl::UNPACK_ALIGNMENT, 1);
    gl::fn().TexSubImage2D(gl::TEXTURE_2D, 0, 0, 0, width, height, gl::RGBA, gl::UNSIGNED_BYTE, rgba.data());
    gl::fn().BindTexture(gl::TEXTURE_2D, 0);
    return true;
}

bool decodeImage(const std::string& path, int* width, int* height, std::vector<uint8_t>* rgba,
                 std::string* error) {
    int w = 0;
    int h = 0;
    int channels = 0;
    stbi_uc* data = stbi_load(path.c_str(), &w, &h, &channels, 4);
    if (!data) {
        if (error) {
            const char* reason = stbi_failure_reason();
            *error = "не удалось прочитать изображение " + path + ": " + (reason ? reason : "неизвестная ошибка");
        }
        return false;
    }
    if (width) *width = w;
    if (height) *height = h;
    if (rgba) rgba->assign(data, data + static_cast<size_t>(w) * h * 4);
    stbi_image_free(data);
    return true;
}

bool Texture::loadFromFile(const std::string& path, std::string* error) {
    int w = 0;
    int h = 0;
    std::vector<uint8_t> pixels;
    if (!decodeImage(path, &w, &h, &pixels, error)) return false;
    return create(w, h, pixels);
}

}  // namespace vibetoon::gfx
