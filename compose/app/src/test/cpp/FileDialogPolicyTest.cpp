// Портативный тест политики системных диалогов (sprint 27).
//
// Здесь нет ни Windows, ни COM: проверяются правила, от которых зависит «не сломать UX» —
// фильтры расширений, дописывание расширения, классификация результата и решение о фолбэке.
// Тест собирается и на CI (Windows, CMake), и локально обычным g++/clang++.
#include <cassert>
#include <iostream>
#include <string>
#include <vector>

#include "desktop/FileDialogPolicy.h"

using vt::desktop::ComFilter;
using vt::desktop::FileDialogOutcome;
using vt::desktop::RawFilter;

namespace {

void expect(bool condition, const char* message) {
    if (!condition) {
        std::cerr << "FAIL: " << message << "\n";
        assert(condition);
    }
}

void testExtensionNormalization() {
    expect(vt::desktop::normalizeExtension(L" .PNG ") == L"png", "точка/пробелы/регистр нормализуются");
    expect(vt::desktop::normalizeExtension(L".vtproj") == L"vtproj", "ведущая точка убирается");
    expect(vt::desktop::normalizeExtension(L"") == L"", "пустое расширение остаётся пустым");

    expect(vt::desktop::isValidExtension(L"vtproj"), "vtproj — валидное расширение");
    expect(vt::desktop::isValidExtension(L"mp4"), "mp4 — валидное (цифры разрешены)");
    expect(!vt::desktop::isValidExtension(L""), "пустое — невалидно");
    expect(!vt::desktop::isValidExtension(L"png/jpg"), "разделитель пути — невалидно");
    expect(!vt::desktop::isValidExtension(L"pn g"), "пробел — невалидно");
    expect(!vt::desktop::isValidExtension(L"verylongextension"), "слишком длинное — невалидно");
}

void testFilterBuilding() {
    std::vector<RawFilter> raw = {
        {L"VibeToon project (*.vtproj)", {L"*.vtproj"}},
        {L"Images (*.png)", {L"*.png", L"*.PNG", L"*.gif"}},
        {L"Broken", {L"png", L"*.", L""}},   // мусор: фильтр должен исчезнуть
    };
    std::vector<ComFilter> filters;
    expect(vt::desktop::buildFilters(raw, filters), "валидные фильтры собираются");
    expect(filters.size() == 2, "мусорный фильтр отброшен");
    expect(filters[0].spec == L"*.vtproj", "одиночный шаблон остаётся как есть");
    // Дубликаты шаблонов не размножаются: `*.PNG` — тот же `*.png` для диалога.
    expect(filters[1].spec == L"*.png;*.gif", "шаблоны склеиваются через ';' без дублей");
    expect(filters[1].label == L"Images (*.png)", "подпись сохраняется");

    // Пустая подпись заменяется шаблоном: пустой COMDLG_FILTERSPEC выглядит как баг UI.
    std::vector<ComFilter> unnamed;
    expect(vt::desktop::buildFilters({{L"", {L"*.gif"}}}, unnamed), "фильтр без подписи допустим");
    expect(unnamed.size() == 1 && unnamed[0].label == L"*.gif", "подпись по умолчанию — шаблон");

    std::vector<ComFilter> none;
    expect(!vt::desktop::buildFilters({}, none) && none.empty(), "пустой список фильтров — не ошибка");

    // Пределы: UI не может прислать 100 фильтров и сломать диалог.
    std::vector<RawFilter> many(40, RawFilter{L"F", {L"*.png"}});
    std::vector<ComFilter> limited;
    expect(vt::desktop::buildFilters(many, limited), "много фильтров тоже собирается");
    expect(limited.size() == vt::desktop::kMaxDialogFilters, "количество фильтров ограничено");

    // Разделители внутри шаблона не должны попасть в COMDLG_FILTERSPEC.
    std::vector<ComFilter> injection;
    expect(!vt::desktop::buildFilters({{L"Bad", {L"*.png;*.exe"}}}, injection), "точка с запятой отбрасывается");
}

void testExtensionAppending() {
    expect(vt::desktop::ensureExtension(L"report", L"png") == L"report.png", "расширение дописывается");
    expect(vt::desktop::ensureExtension(L"report.PNG", L"png") == L"report.PNG", "регистр пользователя сохраняется");
    expect(vt::desktop::ensureExtension(L"report.png", L"png") == L"report.png", "второй раз не дописывается");
    expect(vt::desktop::ensureExtension(L"report.", L"png") == L"report.png", "хвостовая точка заменяется");
    expect(vt::desktop::ensureExtension(L"", L"png") == L"", "пустое имя не превращается в «.png»");
    expect(vt::desktop::ensureExtension(L"report", L"") == L"report", "без расширения имя не меняется");
    expect(vt::desktop::ensureExtension(L"a.b.vtproj", L"vtproj") == L"a.b.vtproj", "составное имя сохраняется");
}

void testResultClassificationAndFallback() {
    using vt::desktop::classifyResult;
    expect(classifyResult(true, false, L"C:\\work\\scene.vtproj") == FileDialogOutcome::Chosen,
           "успешный выбор");
    expect(classifyResult(true, true, L"") == FileDialogOutcome::Cancelled, "отмена — не сбой");
    expect(classifyResult(false, false, L"") == FileDialogOutcome::Failed, "сбой COM");
    expect(classifyResult(true, false, L"   ") == FileDialogOutcome::Failed,
           "пустой путь — сбой, иначе приложение «откроет ничего»");

    // Фолбэк нужен ровно для сбоя: отмена — законный результат, второй диалог не показываем.
    expect(vt::desktop::requiresSwingFallback(FileDialogOutcome::Failed), "сбой -> Swing");
    expect(!vt::desktop::requiresSwingFallback(FileDialogOutcome::Cancelled), "отмена -> без фолбэка");
    expect(!vt::desktop::requiresSwingFallback(FileDialogOutcome::Chosen), "выбор -> без фолбэка");

    // Индекс фильтра: COM считает с единицы, UI — с нуля.
    expect(vt::desktop::comFilterIndexToZeroBased(1, 3) == 0, "первый фильтр");
    expect(vt::desktop::comFilterIndexToZeroBased(3, 3) == 2, "последний фильтр");
    expect(vt::desktop::comFilterIndexToZeroBased(0, 3) == -1, "0 — фильтры не заданы");
    expect(vt::desktop::comFilterIndexToZeroBased(4, 3) == -1, "индекс вне диапазона");
}

}  // namespace

int main() {
    testExtensionNormalization();
    testFilterBuilding();
    testExtensionAppending();
    testResultClassificationAndFallback();
    std::cout << "FileDialogPolicyTest: ok\n";
    return 0;
}
