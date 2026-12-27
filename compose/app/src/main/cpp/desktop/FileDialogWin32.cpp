#include "desktop/FileDialogWin32.h"

#include <utility>

#ifdef _WIN32
#include <windows.h>
#include <objbase.h>
#include <shobjidl.h>
#endif

namespace vt::desktop {
namespace {

#ifdef _WIN32

/// RAII для COM-указателей: диалог освобождается на любом пути выхода, включая ранний.
template <typename T>
class ComRef {
public:
    ComRef() = default;
    ComRef(const ComRef&) = delete;
    ComRef& operator=(const ComRef&) = delete;
    ~ComRef() {
        if (pointer_ != nullptr) pointer_->Release();
    }

    T** address() { return &pointer_; }
    T* get() const { return pointer_; }
    T* operator->() const { return pointer_; }
    explicit operator bool() const { return pointer_ != nullptr; }

private:
    T* pointer_ = nullptr;
};

/**
 * Инициализация COM на время одного вызова.
 *
 * EDT у нас уже в STA (AWT), но полагаться на это нельзя: если поток уже инициализирован в
 * MTA (`RPC_E_CHANGED_MODE`), современный диалог показывать небезопасно — возвращаем сбой и
 * уходим в Swing-фолбэк. `S_FALSE` означает «уже инициализирован в нужном режиме»: тогда мы
 * не владеем ссылкой и не вызываем `CoUninitialize`.
 */
class ApartmentScope {
public:
    ApartmentScope() {
        result_ = ::CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE);
        owns_ = SUCCEEDED(result_) && result_ != S_FALSE;
    }
    ApartmentScope(const ApartmentScope&) = delete;
    ApartmentScope& operator=(const ApartmentScope&) = delete;
    ~ApartmentScope() {
        if (owns_) ::CoUninitialize();
    }

    bool usable() const { return result_ == S_OK || result_ == S_FALSE; }
    HRESULT result() const { return result_; }

private:
    HRESULT result_ = E_FAIL;
    bool owns_ = false;
};

HRESULT configureFilters(IFileDialog* dialog, const std::vector<ComFilter>& filters) {
    if (filters.empty()) return S_OK;
    std::vector<COMDLG_FILTERSPEC> specs;
    specs.reserve(filters.size());
    for (const ComFilter& filter : filters) {
        COMDLG_FILTERSPEC spec;
        spec.pszName = filter.label.c_str();
        spec.pszSpec = filter.spec.c_str();
        specs.push_back(spec);
    }
    const HRESULT hr = dialog->SetFileTypes(static_cast<UINT>(specs.size()), specs.data());
    if (SUCCEEDED(hr)) dialog->SetFileTypeIndex(1);
    return hr;
}

#endif  // _WIN32

}  // namespace

FileDialogResponse showNativeFileDialog(const FileDialogRequest& request) {
    FileDialogResponse response;

#ifndef _WIN32
    response.outcome = FileDialogOutcome::Failed;
    response.log = "системные COM-диалоги доступны только на Windows";
    return response;
#else
    ApartmentScope apartment;
    if (!apartment.usable()) {
        response.outcome = FileDialogOutcome::Failed;
        response.log = "COM не инициализировался (апартамент MTA) — фолбэк на Swing";
        return response;
    }

    std::vector<ComFilter> filters;
    const bool hasFilters = buildFilters(request.filters, filters);

    ComRef<IFileDialog> dialog;
    const CLSID classId = request.kind == FileDialogKind::Save ? CLSID_FileSaveDialog : CLSID_FileOpenDialog;
    HRESULT hr = ::CoCreateInstance(classId, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(dialog.address()));
    if (FAILED(hr) || !dialog) {
        response.outcome = FileDialogOutcome::Failed;
        response.log = "CoCreateInstance(IFileDialog) не удался — фолбэк на Swing";
        return response;
    }

    FILEOPENDIALOGOPTIONS options = 0;
    hr = dialog->GetOptions(&options);
    if (FAILED(hr)) {
        response.outcome = FileDialogOutcome::Failed;
        response.log = "IFileDialog::GetOptions не удался — фолбэк на Swing";
        return response;
    }
    // Только файловая система (без «виртуальных» элементов), путь обязан существовать,
    // рабочая папка процесса не меняется. Папки выбираются отдельным режимом.
    options |= FOS_FORCEFILESYSTEM | FOS_PATHMUSTEXIST | FOS_NOCHANGEDIR;
    if (request.kind == FileDialogKind::Folder) options |= FOS_PICKFOLDERS;
    if (request.kind == FileDialogKind::Save) options |= FOS_OVERWRITEPROMPT | FOS_STRICTFILETYPES;
    hr = dialog->SetOptions(options);
    if (FAILED(hr)) {
        response.outcome = FileDialogOutcome::Failed;
        response.log = "IFileDialog::SetOptions не удался — фолбэк на Swing";
        return response;
    }

    if (!request.title.empty()) dialog->SetTitle(request.title.c_str());
    const std::wstring extension = normalizeExtension(request.defaultExtension);
    if (!extension.empty()) dialog->SetDefaultExtension(extension.c_str());
    if (!request.suggestedName.empty()) dialog->SetFileName(request.suggestedName.c_str());
    if (hasFilters && FAILED(configureFilters(dialog.get(), filters))) {
        // Фильтры не встали — не повод показывать «все файлы» молча: уходим в фолбэк,
        // где фильтр выставит Swing-диалог.
        response.outcome = FileDialogOutcome::Failed;
        response.log = "IFileDialog::SetFileTypes не удался — фолбэк на Swing";
        return response;
    }

    hr = dialog->Show(::GetForegroundWindow());
    if (hr == HRESULT_FROM_WIN32(ERROR_CANCELLED)) {
        response.outcome = FileDialogOutcome::Cancelled;
        response.log = "пользователь отменил системный диалог";
        return response;
    }
    if (FAILED(hr)) {
        response.outcome = FileDialogOutcome::Failed;
        response.log = "IFileDialog::Show не удался — фолбэк на Swing";
        return response;
    }

    ComRef<IShellItem> item;
    hr = dialog->GetResult(item.address());
    if (FAILED(hr) || !item) {
        response.outcome = FileDialogOutcome::Failed;
        response.log = "IFileDialog::GetResult не удался — фолбэк на Swing";
        return response;
    }

    PWSTR rawPath = nullptr;
    hr = item->GetDisplayName(SIGDN_FILESYSPATH, &rawPath);
    std::wstring chosen;
    if (SUCCEEDED(hr) && rawPath != nullptr) chosen.assign(rawPath);
    if (rawPath != nullptr) ::CoTaskMemFree(rawPath);

    UINT comIndex = 0;
    if (dialog->GetFileTypeIndex(&comIndex) != S_OK) comIndex = 0;
    response.filterIndex = comFilterIndexToZeroBased(comIndex, filters.size());

    if (request.kind == FileDialogKind::Save) chosen = ensureExtension(chosen, extension);
    response.outcome = classifyResult(SUCCEEDED(hr), /*userCancelled=*/false, chosen);
    if (response.outcome == FileDialogOutcome::Chosen) {
        response.path = std::move(chosen);
        response.log = "выбран путь системным диалогом";
    } else {
        response.log = "системный диалог вернул пустой путь — фолбэк на Swing";
    }
    return response;
#endif
}

}  // namespace vt::desktop
