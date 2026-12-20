// Паритет горячих клавиш Qt-оболочки с Compose-версией.
//
// Тест намеренно без QtTest: нужен только QtCore, поэтому он собирается и запускается
// в CI вместе с каркасом окна. Каждая проверка — утверждение из `ShortcutSystemTest`
// (Kotlin) либо правило маршрутизации, на котором тот тест держится.

#include "ShortcutMap.h"

#include <QCoreApplication>
#include <QDir>
#include <QFile>
#include <QTemporaryDir>
#include <QtGlobal>

#include <cstdio>

namespace {

int g_failures = 0;

void check(bool ok, const char* what) {
    if (!ok) {
        std::printf("FAIL: %s\n", what);
        ++g_failures;
    }
}

void checkEqual(const QString& actual, const QString& expected, const char* what) {
    if (actual != expected) {
        std::printf("FAIL: %s (получено «%s», ожидалось «%s»)\n", what, qUtf8Printable(actual),
                    qUtf8Printable(expected));
        ++g_failures;
    }
}

vt::KeyChord chordOf(int vk, bool ctrl = false, bool shift = false, bool alt = false) {
    vt::KeyChord chord;
    chord.key = vk;
    chord.ctrl = ctrl;
    chord.shift = shift;
    chord.alt = alt;
    return chord;
}

}  // namespace

int main(int argc, char** argv) {
    QCoreApplication app(argc, argv);
    using vt::KeyChord;
    using vt::ShortcutMap;

    // --- Коды клавиш: раскладка не должна влиять на привязку -----------------------------
    check(vt::qtKeyToVk(Qt::Key_Z) == 90, "Qt::Key_Z → AWT 90");
    check(vt::qtKeyToVk(Qt::Key_Space) == 32, "Qt::Key_Space → AWT 32");
    check(vt::qtKeyToVk(Qt::Key_Escape) == 27, "Qt::Key_Escape → AWT 27");
    check(vt::qtKeyToVk(Qt::Key_F1) == 112, "Qt::Key_F1 → AWT 112");
    check(vt::qtKeyToVk(Qt::Key_Left) == 37, "Qt::Key_Left → AWT 37");
    check(vt::qtKeyToVk(Qt::Key_Plus) == 61, "Shift+= приходит как Key_Plus → базовая клавиша");
    check(vt::vkToQtKey(112) == Qt::Key_F1, "AWT 112 → Qt::Key_F1");

    // --- Токен профиля ------------------------------------------------------------------
    const auto parsed = KeyChord::parse(QStringLiteral("ctrl+shift+90"));
    check(parsed.has_value(), "токен ctrl+shift+90 разбирается");
    if (parsed.has_value()) {
        checkEqual(parsed->token(), QStringLiteral("ctrl+shift+90"), "токен стабилен");
        check(parsed->display().startsWith(QStringLiteral("Ctrl+Shift+")), "человеческий вид");
    }
    check(!KeyChord::parse(QStringLiteral("ctrl+")).has_value(), "обрывок ctrl+ не токен");

    ShortcutMap map;

    // --- Умолчания ----------------------------------------------------------------------
    checkEqual(map.actionFor(chordOf(90, true), false, false, true), QStringLiteral("UNDO"), "Ctrl+Z → отмена");
    checkEqual(map.actionFor(chordOf(90, true, true), false, false, true), QStringLiteral("REDO"), "Ctrl+Shift+Z → повтор");
    checkEqual(map.actionFor(chordOf(89, true), false, false, true), QStringLiteral("REDO"), "Ctrl+Y → повтор");
    checkEqual(map.actionFor(chordOf(90), false, false, true), QStringLiteral("TOOL_ZOOM"), "Z без Ctrl → лупа");
    checkEqual(map.actionFor(chordOf(66), false, false, true), QStringLiteral("TOOL_BRUSH"), "B → кисть");
    checkEqual(map.actionFor(chordOf(71), false, false, true), QStringLiteral("TOOL_BUCKET"), "G → bucket fill");
    checkEqual(map.actionFor(chordOf(77), false, false, true), QStringLiteral("TOOL_MARQUEE"), "M → marquee selection");
    checkEqual(map.actionFor(chordOf(76), false, false, true), QStringLiteral("TOOL_LASSO"), "L → lasso selection");
    checkEqual(map.actionFor(chordOf(65, true), false, false, true), QStringLiteral("SELECT_ALL"), "Ctrl+A → select all");
    checkEqual(map.actionFor(chordOf(68, true), false, false, true), QStringLiteral("DESELECT"), "Ctrl+D → deselect");
    checkEqual(map.actionFor(chordOf(46), false, false, true), QStringLiteral("CLEAR_SELECTION_PIXELS"), "Delete → clear selected pixels");
    checkEqual(map.actionFor(chordOf(8, false, false, true), false, false, true), QStringLiteral("FILL_SELECTION"), "Alt+Backspace → fill selection");
    checkEqual(map.actionFor(chordOf(71), true, false, true), QString(), "G at text focus remains text input");
    checkEqual(map.actionFor(chordOf(77), true, false, true), QString(), "M at text focus remains text input");
    checkEqual(map.actionFor(chordOf(76), true, false, true), QString(), "L at text focus remains text input");
    checkEqual(map.actionFor(chordOf(65, true), true, false, true), QString(), "Ctrl+A at text focus remains text input");
    checkEqual(map.actionFor(chordOf(68, true), true, false, true), QString(), "Ctrl+D at text focus remains text input");
    checkEqual(map.actionFor(chordOf(46), true, false, true), QString(), "Delete at text focus remains text input");
    checkEqual(map.actionFor(chordOf(8, false, false, true), true, false, true), QString(),
               "Alt+Backspace at text focus remains text input");
    checkEqual(map.actionFor(chordOf(69), false, false, true), QString(), "bare E reserved for momentary eraser");
    checkEqual(map.actionFor(chordOf(69, true), false, false, true), QStringLiteral("TOOL_ERASER"), "Ctrl+E → persistent eraser");
    checkEqual(map.actionFor(chordOf(73), false, false, true), QStringLiteral("TOOL_EYEDROPPER"), "I → eyedropper");
    checkEqual(map.actionFor(chordOf(219), false, false, true), QStringLiteral("BRUSH_SMALLER"), "[ → smaller brush");
    checkEqual(map.actionFor(chordOf(221), false, false, true), QStringLiteral("BRUSH_LARGER"), "] → larger brush");
    checkEqual(map.actionFor(chordOf(69), true, false, true), QString(), "E at text focus remains text input");
    checkEqual(map.actionFor(chordOf(32), false, false, true), QStringLiteral("PLAY_TOGGLE"), "Space → воспроизведение");
    checkEqual(map.actionFor(chordOf(112), false, false, true), QStringLiteral("HELP"), "F1 → справка");
    check(map.shadowed().isEmpty(), "у значений по умолчанию нет перекрытий");

    // --- Контексты: ввод текста и попап --------------------------------------------------
    checkEqual(map.actionFor(chordOf(90, true), true, false, true), QStringLiteral("UNDO"), "Ctrl+Z работает при вводе");
    checkEqual(map.actionFor(chordOf(66), true, false, true), QString(), "B при вводе не срабатывает");
    checkEqual(map.actionFor(chordOf(27), true, false, true), QString(), "Esc при вводе не срабатывает");
    checkEqual(map.actionFor(chordOf(90, true), false, true, true), QStringLiteral("UNDO"), "Ctrl+Z работает в попапе");
    checkEqual(map.actionFor(chordOf(66), false, true, true), QString(), "B в попапе не срабатывает");
    checkEqual(map.actionFor(chordOf(32), false, false, false), QString(), "Space без таймлайна молчит");

    // --- Переназначение: отбор и возврат -------------------------------------------------
    check(map.assign(QStringLiteral("TOOL_ERASER"), {chordOf(32)}), "переназначение забирает клавишу");
    checkEqual(map.actionFor(chordOf(32), false, false, true), QStringLiteral("TOOL_ERASER"), "Space теперь ластик");
    check(map.chords(QStringLiteral("PLAY_TOGGLE")).isEmpty(), "у воспроизведения не осталось клавиши");
    map.reset(QStringLiteral("TOOL_ERASER"));
    checkEqual(map.actionFor(chordOf(32), false, false, true), QStringLiteral("PLAY_TOGGLE"), "сброс вернул Space");
    checkEqual(map.actionFor(chordOf(90, true), false, false, true), QStringLiteral("UNDO"), "сброс вернул Ctrl+Z");

    // --- Профиль ------------------------------------------------------------------------
    QTemporaryDir dir;
    check(dir.isValid(), "временный каталог создан");
    const QString profile = dir.path() + QStringLiteral("/shortcuts.json");
    ShortcutMap custom;
    custom.assign(QStringLiteral("HELP"), {chordOf(113)});  // F2
    check(custom.save(profile), "профиль сохраняется");
    check(!QFile::exists(profile + QStringLiteral(".tmp")), "временного файла не осталось");
    ShortcutMap restored;
    check(restored.load(profile) == 1, "профиль читается обратно");
    checkEqual(restored.actionFor(chordOf(113), false, false, true), QStringLiteral("HELP"), "F2 ведёт в справку");
    check(restored.load(dir.path() + QStringLiteral("/missing.json")) == 0,
          "отсутствующий профиль ничего не ломает");
    ShortcutMap broken;
    check(broken.loadJson(QStringLiteral("не json")) == 0, "мусор не применяется");
    checkEqual(broken.actionFor(chordOf(90, true), false, false, true), QStringLiteral("UNDO"),
               "после мусорного профиля умолчания целы");
    check(broken.summary().contains(QStringLiteral("действий")), "сводка профиля непустая");

    if (g_failures == 0) {
        std::printf("OK: короткие тесты реестра горячих клавиш пройдены (%d действий)\n",
                    static_cast<int>(map.actions().size()));
    }
    return g_failures == 0 ? 0 : 1;
}
