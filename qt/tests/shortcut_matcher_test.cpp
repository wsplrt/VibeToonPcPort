// Матчер ввода по образцу KisShortcutMatcher (Krita): нажатия/отпускания, автоповтор,
// состояние Ready/Running для долгих действий, потеря фокуса и рассинхрон модификаторов.

#include "ShortcutMap.h"
#include "ShortcutMatcher.h"

#include <QCoreApplication>
#include <QStringList>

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

constexpr int kVkCtrl = 17;
constexpr int kVkZ = 90;
constexpr int kVkB = 66;
constexpr int kVkSpace = 32;

}  // namespace

int main(int argc, char** argv) {
    QCoreApplication app(argc, argv);
    using vt::ShortcutMatcher;
    using vt::StrokeShortcut;

    vt::ShortcutMap map;
    ShortcutMatcher matcher(&map);
    QStringList actions;
    QStringList started;
    QStringList finished;
    matcher.onAction = [&actions](const QString& id) { actions << id; };
    matcher.onStrokeStart = [&started](const QString& id) { started << id; };
    matcher.onStrokeEnd = [&finished](const QString& id) { finished << id; };
    // Панорама холста по Space + ЛКМ — жест, который уже описан в схеме управления.
    matcher.addStrokeShortcut(StrokeShortcut{QStringLiteral("canvas.pan"), kVkSpace, Qt::LeftButton, 10});

    // --- Одиночное действие: одно нажатие — один вызов -----------------------------------
    check(!matcher.keyPressed(kVkCtrl), "Ctrl сам по себе не съедает событие");
    check(matcher.keyPressed(kVkZ), "Ctrl+Z разобран");
    check(actions == QStringList{QStringLiteral("UNDO")}, "Ctrl+Z дал ровно одну отмену");
    check(matcher.keyReleased(kVkZ), "отпускание Z учтено");
    check(matcher.keyReleased(kVkCtrl), "отпускание Ctrl учтено");
    check(matcher.pressedKeys().isEmpty(), "после отпускания клавиш ничего не зажато");

    // --- Автоповтор не повторяет действие -----------------------------------------------
    actions.clear();
    check(matcher.keyPressed(kVkB), "B разобран");
    check(actions == QStringList{QStringLiteral("TOOL_BRUSH")}, "B включил кисть");
    actions.clear();
    check(matcher.keyPressed(kVkB, /*autoRepeat=*/true), "автоповтор B съеден");
    check(actions.isEmpty(), "автоповтор не включает кисть повторно");
    matcher.keyReleased(kVkB);

    // --- Ввод текста: буквы молчат, «всегда доступные» работают --------------------------
    matcher.setTextInputActive(true);
    actions.clear();
    check(!matcher.keyPressed(kVkB), "B в текстовом поле не съедает событие");
    check(actions.isEmpty(), "B в текстовом поле не включает инструмент");
    matcher.keyPressed(kVkCtrl);
    check(matcher.keyPressed(kVkZ), "Ctrl+Z работает и при вводе");
    check(actions == QStringList{QStringLiteral("UNDO")}, "отмена прошла при вводе");
    matcher.keyReleased(kVkZ);
    matcher.keyReleased(kVkCtrl);
    matcher.keyReleased(kVkB);  // буква, зажатая в поле, не должна дожить до проверок жестов
    matcher.setTextInputActive(false);
    check(matcher.pressedKeys().isEmpty(), "после ввода ничего не зажато");

    // --- Долгое действие: Ready → Running → завершение -----------------------------------
    check(matcher.keyPressed(kVkSpace), "Space разобран");
    checkEqual(matcher.readyAction(), QStringLiteral("canvas.pan"), "Space → панорама готова");
    checkEqual(matcher.runningAction(), QString(), "до нажатия кнопки ничего не идёт");
    check(matcher.buttonPressed(Qt::LeftButton), "ЛКМ начала панораму");
    checkEqual(matcher.runningAction(), QStringLiteral("canvas.pan"), "панорама в работе");
    check(started == QStringList{QStringLiteral("canvas.pan")}, "старт панорамы сообщён один раз");
    check(!matcher.buttonPressed(Qt::LeftButton), "повторное нажатие ЛКМ игнорируется");
    check(matcher.buttonReleased(Qt::LeftButton), "отпускание ЛКМ завершило панораму");
    check(finished == QStringList{QStringLiteral("canvas.pan")}, "завершение панорамы сообщено");
    checkEqual(matcher.runningAction(), QString(), "после отпускания панорамы нет");
    checkEqual(matcher.readyAction(), QStringLiteral("canvas.pan"), "Space ещё зажат — снова готово");

    // --- Потеря фокуса завершает долгое действие -----------------------------------------
    matcher.buttonPressed(Qt::LeftButton);
    checkEqual(matcher.runningAction(), QStringLiteral("canvas.pan"), "панорама идёт");
    matcher.lostFocus();
    check(finished.size() == 2, "потеря фокуса завершила панораму");
    checkEqual(matcher.runningAction(), QString(), "после потери фокуса ничего не идёт");
    check(matcher.pressedKeys().isEmpty(), "после потери фокуса клавиши не зажаты");
    checkEqual(matcher.readyAction(), QString(), "после потери фокуса нет готовых действий");

    // --- Рассинхрон модификаторов (потерянное отпускание) --------------------------------
    matcher.keyPressed(kVkCtrl);
    check(!matcher.modifiersInSync(Qt::NoModifier), "зажатый Ctrl виден как рассинхрон");
    check(matcher.modifiersInSync(Qt::ControlModifier), "с ControlModifier состояние совпадает");
    check(matcher.reinitializeFromPolledKeys({}), "опрос клавиш починил состояние");
    check(matcher.pressedKeys().isEmpty(), "после опроса ничего не зажато");
    check(matcher.modifiersInSync(Qt::NoModifier), "после опроса рассинхрона нет");
    check(matcher.reinitializeFromPolledKeys({kVkCtrl}), "опрос добавил реально зажатый Ctrl");
    check(matcher.pressedKeys() == QVector<int>{kVkCtrl}, "Ctrl появился в состоянии");
    matcher.reinitialize();

    // --- Починка только модификаторов (остальные клавиши не трогаем) ---------------------
    matcher.keyPressed(kVkB);                       // «зажата» буква
    matcher.keyPressed(kVkCtrl);                    // и потерявшийся Ctrl
    check(matcher.reinitializeModifiers(Qt::NoModifier), "починка модификаторов сработала");
    check(!matcher.pressedKeys().contains(kVkCtrl), "Ctrl снят по событию");
    check(matcher.pressedKeys().contains(kVkB), "буква осталась зажатой");
    check(matcher.reinitializeModifiers(Qt::ShiftModifier), "Shift добавлен по событию");
    check(matcher.pressedKeys().contains(16), "Shift попал в состояние");
    check(matcher.modifiersInSync(Qt::ShiftModifier), "состояние совпадает с событием");
    matcher.reinitialize();

    // --- Подавление действий (модальное окно/захват комбинации) --------------------------
    matcher.setActionsSuppressed(true);
    actions.clear();
    matcher.keyPressed(kVkCtrl);
    matcher.keyPressed(kVkZ);
    check(actions.isEmpty(), "при подавлении Ctrl+Z не выполняется");
    matcher.keyReleased(kVkZ);
    matcher.keyReleased(kVkCtrl);
    matcher.setActionsSuppressed(false);

    // --- Ввод текста глушит и долгие действия -------------------------------------------
    matcher.setTextInputActive(true);
    matcher.keyPressed(kVkSpace);
    checkEqual(matcher.readyAction(), QString(), "в текстовом поле Space не готовит панораму");
    matcher.setTextInputActive(false);
    matcher.keyReleased(kVkSpace);

    if (g_failures == 0) {
        std::printf("OK: матчер ввода (нажатия, автоповтор, Ready/Running, фокус) пройден\n");
    }
    return g_failures == 0 ? 0 : 1;
}
