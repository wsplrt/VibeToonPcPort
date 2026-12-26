#pragma once

#include <string>
#include <vector>

#include "desktop/FileDialogPolicy.h"

/**
 * Нативные системные диалоги Windows: `IFileOpenDialog` / `IFileSaveDialog` (sprint 27).
 *
 * Используются вместо legacy `GetOpenFileName`/`JFileChooser`: современное окно с «быстрым
 * доступом», избранным, OneDrive, тёмной темой и корректным масштабированием на HiDPI
 * (диалог сам per-monitor DPI aware — мы не пересчитываем координаты вручную).
 *
 * Функция вызывается с UI-потока (EDT) и **никогда не бросает**: любой сбой возвращается как
 * `FileDialogOutcome::Failed`, а вызывающая сторона обязана показать привычный диалог Swing.
 */
namespace vt::desktop {

/// Параметры запроса к системному диалогу.
struct FileDialogRequest {
    FileDialogKind kind = FileDialogKind::Open;
    std::wstring title;             ///< заголовок окна (пусто — системный)
    std::wstring defaultExtension;  ///< без точки: `vtproj`, `png`, `gif`, `mp4`
    std::wstring suggestedName;     ///< имя по умолчанию для «Сохранить как»
    std::vector<RawFilter> filters; ///< фильтры расширений; пусто — «все файлы»
};

/// Ответ: итог, путь, выбранный фильтр (0-based, -1 если не применимо) и строка для журнала.
struct FileDialogResponse {
    FileDialogOutcome outcome = FileDialogOutcome::Failed;
    std::wstring path;
    int filterIndex = -1;
    std::string log;
};

/// Показывает диалог. Не блокирует ничего, кроме UI-потока, на котором вызвана.
FileDialogResponse showNativeFileDialog(const FileDialogRequest& request);

}  // namespace vt::desktop
