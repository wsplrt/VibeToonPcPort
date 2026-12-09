#include <windows.h>
#include <cstdio>
#include <string>
#include "psd/PsdLayerReader.h"

#define REQUIRE(x) do { if (!(x)) { std::fprintf(stderr, "FAIL line %d: %s\n", __LINE__, #x); return 1; } } while (0)
int main() {
    wchar_t temp[MAX_PATH]{}; REQUIRE(GetTempPathW(MAX_PATH, temp));
    std::wstring path = std::wstring(temp) + L"vibetoon-header-" + std::to_wstring(GetCurrentProcessId()) + L".psb";
    HANDLE f = CreateFileW(path.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_NEW, 0, nullptr);
    REQUIRE(f != INVALID_HANDLE_VALUE);
    unsigned char header[26] = {'8', 'B', 'P', 'S', 0, 2}; DWORD n = 0;
    REQUIRE(WriteFile(f, header, sizeof(header), &n, nullptr) && n == sizeof(header)); REQUIRE(CloseHandle(f));
    int len = WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, path.c_str(), -1, nullptr, 0, nullptr, nullptr);
    REQUIRE(len > 1); std::string utf8(static_cast<size_t>(len), '\0');
    REQUIRE(WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, path.c_str(), -1, utf8.data(), len, nullptr, nullptr)); utf8.pop_back();
    auto result = vt::readPsdLayers(utf8);
    REQUIRE(result.error.find("PSB not supported") != std::string::npos);
    REQUIRE(DeleteFileW(path.c_str()));
    std::puts("PSB header rejection OK; PSD layer fixture NOT tested"); return 0;
}
