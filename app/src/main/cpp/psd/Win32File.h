#pragma once
#ifdef _WIN32
#include <windows.h>
#include <atomic>
#include <string>
#include "Psd/Psd.h"
#include "Psd/PsdFile.h"

namespace vt {
// Read-only PSD SDK adapter. Path is standard UTF-8 (not JNI modified UTF-8).
class Win32File final : public psd::File {
public:
    Win32File(psd::Allocator* allocator, std::string utf8Path);
    ~Win32File() override;
    bool ok() const { return ok_.load(); }
private:
    bool DoOpenRead(const wchar_t*) override;
    bool DoOpenWrite(const wchar_t*) override { return false; }
    bool DoClose() override;
    ReadOperation DoRead(void* buffer, uint32_t count, uint64_t position) override;
    bool DoWaitForRead(ReadOperation& operation) override;
    WriteOperation DoWrite(const void*, uint32_t, uint64_t) override { return nullptr; }
    bool DoWaitForWrite(WriteOperation&) override { return false; }
    uint64_t DoGetSize() const override { return size_; }
    std::string path_;
    HANDLE file_ = INVALID_HANDLE_VALUE;
    uint64_t size_ = 0;
    std::atomic<bool> ok_{true};
};
}
#endif
