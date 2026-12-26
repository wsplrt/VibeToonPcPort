#pragma once

#include <cstddef>
#include <string>
#include <vector>

/**
 * Политика системных диалогов (sprint 27).
 *
 * Идея та же, что у `PointerPolicy.h`/`ViewportPolicy.h`: правила, которые легко проверить
 * без Windows и без GUI, вынесены из COM-кода в отдельный заголовок. COM-слой
 * (`FileDialogWin32.cpp`) только вызывает правила и `IFileOpenDialog`/`IFileSaveDialog`, а
 * JNI-обёртка возвращает результат в Kotlin.
 *
 * **Главный инвариант безопасности.** Любой сбой (нет COM, `CoInitializeEx` вернул
 * `RPC_E_CHANGED_MODE`, `Show` не сработал, путь пуст) даёт `FileDialogOutcome::Failed`, и
 * Kotlin обязан в этом случае показать привычный диалог Swing. Приложение не падает и не
 * «молчит» — пользователь всегда получает окно выбора файла.
 */
namespace vt::desktop {

/// Какой диалог нужен: «Открыть», «Сохранить как» или выбор папки.
enum class FileDialogKind { Open, Save, Folder };

/// Итог попытки показать нативный диалог.
enum class FileDialogOutcome {
    Chosen,     ///< пользователь выбрал путь — `path` заполнен
    Cancelled,  ///< пользователь нажал «Отмена»: фолбэк не нужен, это осознанный отказ
    Failed,     ///< COM/JNI/инициализация не сработали — обязателен фолбэк на Swing
};

/// Фильтр в «сыром» виде: подпись и список шаблонов (`*.png`, `*.gif`).
struct RawFilter {
    std::wstring label;
    std::vector<std::wstring> patterns;
};

/// Готовый фильтр для `IFileDialog::SetFileTypes` (шаблоны склеены через `;`).
struct ComFilter {
    std::wstring label;
    std::wstring spec;
};

/// Пределы заданы, чтобы массив COMDLG_FILTERSPEC не разрастался из UI-ошибки.
constexpr std::size_t kMaxDialogFilters = 12;
constexpr std::size_t kMaxFilterPatterns = 8;
constexpr std::size_t kMaxExtensionChars = 16;

/// Расширение без точки и пробелов, в нижнем регистре: `" .PNG "` -> `"png"`.
std::wstring normalizeExtension(const std::wstring& extension);

/// Допустимое расширение: 1..[kMaxExtensionChars] символов `a-z0-9`, цифры разрешены (mp4).
bool isValidExtension(const std::wstring& extension);

/// Шаблоны фильтра: оставляем только `*.ext`, склеиваем через `;`. Пусто — фильтр не нужен.
std::wstring joinPatterns(const std::vector<std::wstring>& patterns);

/// Готовые фильтры для COM. false — нечего показывать (ошибка ввода, а не сбой диалога).
bool buildFilters(const std::vector<RawFilter>& raw, std::vector<ComFilter>& out);

/**
 * Дописывает расширение к имени файла, если его нет: `report` + `png` -> `report.png`,
 * `report.PNG` остаётся как есть (регистр пользователя не переписываем).
 */
std::wstring ensureExtension(const std::wstring& name, const std::wstring& extension);

/// COM отдаёт индекс фильтра с единицы; в UI-модели он с нуля. -1 — индекс невалиден.
int comFilterIndexToZeroBased(unsigned int comIndex, std::size_t filterCount);

/**
 * Единая классификация результата COM-вызова.
 *
 * `Chosen` с пустым путём — это не выбор, а сбой: иначе Kotlin получил бы пустую строку и
 * открыл бы «ничего». Поэтому пустой путь превращается в `Failed` и уходит в фолбэк.
 */
FileDialogOutcome classifyResult(bool comSucceeded, bool userCancelled, const std::wstring& path);

/// Нужен ли фолбэк на Swing: только для `Failed` (отмена — законный результат).
bool requiresSwingFallback(FileDialogOutcome outcome);

}  // namespace vt::desktop
