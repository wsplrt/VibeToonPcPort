#include "desktop/FileDialogPolicy.h"

#include <algorithm>
#include <cwctype>

namespace vt::desktop {
namespace {

bool isExtensionChar(wchar_t c) {
    return (c >= L'a' && c <= L'z') || (c >= L'0' && c <= L'9');
}

wchar_t lowerAscii(wchar_t c) {
    if (c >= L'A' && c <= L'Z') return static_cast<wchar_t>(c - L'A' + L'a');
    return c;
}

bool isSpace(wchar_t c) {
    return c == L' ' || c == L'\t' || c == L'\r' || c == L'\n';
}

std::wstring trim(const std::wstring& text) {
    std::size_t begin = 0;
    std::size_t end = text.size();
    while (begin < end && isSpace(text[begin])) ++begin;
    while (end > begin && isSpace(text[end - 1])) --end;
    return text.substr(begin, end - begin);
}

bool endsWithIgnoreCase(const std::wstring& text, const std::wstring& suffix) {
    if (suffix.size() > text.size()) return false;
    const std::size_t offset = text.size() - suffix.size();
    for (std::size_t i = 0; i < suffix.size(); ++i) {
        if (lowerAscii(text[offset + i]) != lowerAscii(suffix[i])) return false;
    }
    return true;
}

/// Шаблон вида `*.png`: звёздочка, точка и непустое расширение без разделителей.
bool isUsablePattern(const std::wstring& pattern) {
    if (pattern.size() < 4) return false;
    if (pattern[0] != L'*' || pattern[1] != L'.') return false;
    if (!isValidExtension(pattern.substr(2))) return false;
    // Разделители и кавычки внутри шаблона ломают COMDLG_FILTERSPEC.
    for (wchar_t c : pattern) {
        if (c == L';' || c == L'|' || c == L'"' || c == L'\\' || c == L'/') return false;
    }
    return true;
}

}  // namespace

std::wstring normalizeExtension(const std::wstring& extension) {
    std::wstring text = trim(extension);
    if (!text.empty() && text.front() == L'.') text.erase(text.begin());
    for (wchar_t& c : text) c = lowerAscii(c);
    return text;
}

bool isValidExtension(const std::wstring& extension) {
    const std::wstring text = normalizeExtension(extension);
    if (text.empty() || text.size() > kMaxExtensionChars) return false;
    return std::all_of(text.begin(), text.end(), isExtensionChar);
}

std::wstring joinPatterns(const std::vector<std::wstring>& patterns) {
    std::wstring spec;
    std::vector<std::wstring> used;
    for (const std::wstring& pattern : patterns) {
        if (used.size() >= kMaxFilterPatterns) break;
        const std::wstring text = trim(pattern);
        if (!isUsablePattern(text)) continue;
        const std::wstring normalized = L"*." + normalizeExtension(text.substr(2));
        // `*.PNG` и `*.png` — один и тот же шаблон для системного диалога.
        if (std::find(used.begin(), used.end(), normalized) != used.end()) continue;
        used.push_back(normalized);
        if (!spec.empty()) spec.push_back(L';');
        spec.append(normalized);
    }
    return spec;
}

bool buildFilters(const std::vector<RawFilter>& raw, std::vector<ComFilter>& out) {
    out.clear();
    for (const RawFilter& filter : raw) {
        if (out.size() >= kMaxDialogFilters) break;
        const std::wstring spec = joinPatterns(filter.patterns);
        if (spec.empty()) continue;
        ComFilter built;
        built.label = trim(filter.label);
        if (built.label.empty()) built.label = spec;  // подпись обязательна: пустая выглядит как баг
        built.spec = spec;
        out.push_back(std::move(built));
    }
    return !out.empty();
}

std::wstring ensureExtension(const std::wstring& name, const std::wstring& extension) {
    if (name.empty()) return name;
    const std::wstring ext = normalizeExtension(extension);
    if (ext.empty()) return name;
    if (endsWithIgnoreCase(name, L"." + ext)) return name;
    std::wstring base = name;
    // Хвостовая точка — не расширение: «report.» + png даёт «report.png», а не «report..png».
    while (!base.empty() && base.back() == L'.') base.pop_back();
    if (base.empty()) return name;
    return base + L"." + ext;
}

int comFilterIndexToZeroBased(unsigned int comIndex, std::size_t filterCount) {
    if (comIndex == 0) return -1;
    if (comIndex > filterCount) return -1;
    return static_cast<int>(comIndex - 1);
}

FileDialogOutcome classifyResult(bool comSucceeded, bool userCancelled, const std::wstring& path) {
    if (!comSucceeded) return FileDialogOutcome::Failed;
    if (userCancelled) return FileDialogOutcome::Cancelled;
    if (trim(path).empty()) return FileDialogOutcome::Failed;
    return FileDialogOutcome::Chosen;
}

bool requiresSwingFallback(FileDialogOutcome outcome) {
    return outcome == FileDialogOutcome::Failed;
}

}  // namespace vt::desktop
