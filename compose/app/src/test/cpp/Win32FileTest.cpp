#include <windows.h>
#include <winioctl.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>
#include "Psd/Psd.h"
#include "Psd/PsdAllocator.h"
#include "psd/Win32File.h"

#define REQUIRE(x) do { if (!(x)) { std::fprintf(stderr, "FAIL %s:%d: %s (Windows error %lu)\n", __FILE__, __LINE__, #x, GetLastError()); return 1; } } while (0)
class DummyAllocator : public psd::Allocator {
    void* DoAllocate(size_t, size_t) override { return nullptr; }
    void DoFree(void*) override {}
};
int main() {
    wchar_t temp[MAX_PATH]{}; REQUIRE(GetTempPathW(MAX_PATH, temp));
    const std::wstring path = std::wstring(temp) + L"vibetoon-\u0422\u0435\u0441\u0442-\U0001f3a8-" + std::to_wstring(GetCurrentProcessId()) + L".psd";
    HANDLE f = CreateFileW(path.c_str(), GENERIC_READ | GENERIC_WRITE, 0, nullptr, CREATE_NEW, FILE_ATTRIBUTE_TEMPORARY, nullptr);
    REQUIRE(f != INVALID_HANDLE_VALUE);
    DWORD returned = 0;
    REQUIRE(DeviceIoControl(f, FSCTL_SET_SPARSE, nullptr, 0, nullptr, 0, &returned, nullptr));
    const unsigned char header[] = {'8','B','P','S',0,1};
    DWORD written = 0; REQUIRE(WriteFile(f, header, sizeof(header), &written, nullptr) && written == sizeof(header));
    const uint64_t pos = (uint64_t{1} << 31) + 4097;
    LARGE_INTEGER offset{}; offset.QuadPart = static_cast<LONGLONG>(pos);
    REQUIRE(SetFilePointerEx(f, offset, nullptr, FILE_BEGIN));
    const unsigned char tail[] = {0x12, 0x34, 0xab, 0xcd};
    REQUIRE(WriteFile(f, tail, sizeof(tail), &written, nullptr) && written == sizeof(tail));
    REQUIRE(CloseHandle(f));
    int n = WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, path.c_str(), -1, nullptr, 0, nullptr, nullptr);
    REQUIRE(n > 1); std::vector<char> utf8(static_cast<size_t>(n));
    REQUIRE(WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, path.c_str(), -1, utf8.data(), n, nullptr, nullptr));
    DummyAllocator allocator;
    {
        vt::Win32File file(&allocator, std::string(utf8.data()));
        REQUIRE(file.OpenRead(L"")); REQUIRE(file.GetSize() == pos + sizeof(tail));
        unsigned char out[sizeof(tail)]{};
        auto op = file.Read(out, sizeof(out), pos); REQUIRE(op && file.WaitForRead(op));
        REQUIRE(std::memcmp(out, tail, sizeof(tail)) == 0);
        auto h = file.Read(out, sizeof(out), 0); REQUIRE(h && file.WaitForRead(h));
        REQUIRE(out[0] == '8' && out[1] == 'B' && out[2] == 'P' && out[3] == 'S');
        auto shortOp = file.Read(out, sizeof(out), pos + 2); REQUIRE(shortOp && !file.WaitForRead(shortOp));
        REQUIRE(out[0] == 0xab && out[1] == 0xcd && out[2] == 0 && out[3] == 0 && !file.ok());
        REQUIRE(file.Close());
    }
    REQUIRE(DeleteFileW(path.c_str()));
    vt::Win32File invalid(&allocator, std::string("\xc0\x80", 2)); REQUIRE(!invalid.OpenRead(L""));
    std::puts("Win32File Unicode / sparse >2 GiB / EOF / close OK; parser not tested");
    return 0;
}
