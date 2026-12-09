// VibeToon — GL-текстура RGBA8 и загрузка PNG (stb_image).
#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace vibetoon::gfx {

class Texture {
public:
    Texture() = default;
    ~Texture();
    Texture(const Texture&) = delete;
    Texture& operator=(const Texture&) = delete;
    Texture(Texture&& other) noexcept;
    Texture& operator=(Texture&& other) noexcept;

    bool create(int width, int height, const std::vector<uint8_t>& rgba);
    bool update(const std::vector<uint8_t>& rgba, int width, int height);
    void destroy();

    // Загружает PNG-файл в текстуру. При ошибке возвращает false и пишет причину.
    bool loadFromFile(const std::string& path, std::string* error);

    unsigned int id() const { return id_; }
    int width() const { return width_; }
    int height() const { return height_; }
    bool valid() const { return id_ != 0; }

private:
    unsigned int id_ = 0;
    int width_ = 0;
    int height_ = 0;
};

// Декодирует PNG в RGBA8. Используется и для иконки окна (glfwSetWindowIcon).
bool decodeImage(const std::string& path, int* width, int* height, std::vector<uint8_t>* rgba,
                 std::string* error);

}  // namespace vibetoon::gfx
