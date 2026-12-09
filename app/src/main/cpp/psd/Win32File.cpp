#include "psd/Win32File.h"
#ifdef _WIN32
#include <algorithm>
#include <cstring>
#include <limits>
#include <utility>
#include <vector>
#include "common/Log.h"

namespace vt {
Win32File::Win32File(psd::Allocator* allocator, std::string utf8Path)
    : psd::File(allocator), path_(std::move(utf8Path)) {}
Win32File::~Win32File() { DoClose(); }
bool Win32File::DoOpenRead(const wchar_t*) {
    if (file_ != INVALID_HANDLE_VALUE || path_.empty() || path_.find('\0') != std::string::npos ||
        path_.size() > static_cast<size_t>(std::numeric_limits<int>::max())) return false;
    const int len = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, path_.data(), static_cast<int>(path_.size()), nullptr, 0);
    if (!len) return false;
    std::wstring wide(static_cast<size_t>(len), L'\0');
    if (!MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, path_.data(), static_cast<int>(path_.size()), wide.data(), len)) return false;
    file_ = CreateFileW(wide.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING,
                        FILE_ATTRIBUTE_NORMAL | FILE_FLAG_OVERLAPPED, nullptr);
    if (file_ == INVALID_HANDLE_VALUE) { LOGE("CreateFileW failed: %lu", GetLastError()); return false; }
    LARGE_INTEGER size{};
    if (!GetFileSizeEx(file_, &size) || size.QuadPart < 0) { DoClose(); return false; }
    size_ = static_cast<uint64_t>(size.QuadPart); ok_ = true;
    return true;
}
bool Win32File::DoClose() {
    if (file_ == INVALID_HANDLE_VALUE) return true;
    const HANDLE h = file_; file_ = INVALID_HANDLE_VALUE; size_ = 0;
    return CloseHandle(h) != 0;
}
psd::File::ReadOperation Win32File::DoRead(void* buffer, uint32_t count, uint64_t position) {
    auto* dst = static_cast<unsigned char*>(buffer);
    uint32_t done = 0;
    while (done < count && file_ != INVALID_HANDLE_VALUE && position <= UINT64_MAX - done) {
        const uint64_t offset = position + done;
        OVERLAPPED ov{}; ov.Offset = static_cast<DWORD>(offset); ov.OffsetHigh = static_cast<DWORD>(offset >> 32);
        ov.hEvent = CreateEventW(nullptr, TRUE, FALSE, nullptr);
        if (!ov.hEvent) break;
        DWORD bytes = 0;
        BOOL success = ReadFile(file_, dst + done, count - done, &bytes, &ov);
        if (!success && GetLastError() == ERROR_IO_PENDING) success = GetOverlappedResult(file_, &ov, &bytes, TRUE);
        CloseHandle(ov.hEvent);
        if (!success || bytes == 0) break;
        done += bytes;
    }
    if (done != count) {
        std::memset(dst + done, 0, count - done);
        ok_ = false;
        LOGE("Win32File short read: wanted=%u got=%u pos=%llu", count, done, static_cast<unsigned long long>(position));
    }
    // Reads complete before return; this non-null marker has no resources to free.
    return this;
}
bool Win32File::DoWaitForRead(ReadOperation& operation) { operation = nullptr; return ok_.load(); }
}
#endif
