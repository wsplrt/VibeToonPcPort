// VibeToon — общие определения Direct3D 11-рендерера (только Windows).
#pragma once

#if !defined(_WIN32)
#error "render/d3d11 собирается только под Windows"
#endif

// До подключения windows.h: иначе min/max превращаются в макросы.
#ifndef NOMINMAX
#define NOMINMAX
#endif
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif

#include <windows.h>

#include <d3d11.h>
#include <d3d11_1.h>   // ID3D11DeviceContext1::ClearView — очистка только области пересборки
#include <d3dcompiler.h>
#include <dxgi.h>
#include <wrl/client.h>

#include <string>

namespace vt::d3d11 {

using Microsoft::WRL::ComPtr;

// HRESULT -> человекочитаемая строка для сообщений об ошибке в JVM/логи.
inline std::string hresultText(HRESULT hr) {
    char* buffer = nullptr;
    const DWORD length = FormatMessageA(
        FORMAT_MESSAGE_ALLOCATE_BUFFER | FORMAT_MESSAGE_FROM_SYSTEM | FORMAT_MESSAGE_IGNORE_INSERTS, nullptr,
        static_cast<DWORD>(hr), MAKELANGID(LANG_ENGLISH, SUBLANG_ENGLISH_US), reinterpret_cast<LPSTR>(&buffer), 0,
        nullptr);
    std::string text = "HRESULT 0x";
    const char* hex = "0123456789ABCDEF";
    char digits[9];
    const auto value = static_cast<unsigned long>(hr);
    for (int i = 0; i < 8; ++i) digits[7 - i] = hex[(value >> (i * 4)) & 0xF];
    digits[8] = '\0';
    text += digits;
    if (length && buffer) {
        std::string message(buffer, length);
        while (!message.empty() && (message.back() == '\n' || message.back() == '\r' || message.back() == ' ')) {
            message.pop_back();
        }
        text += ": " + message;
    }
    if (buffer) LocalFree(buffer);
    return text;
}

}  // namespace vt::d3d11
