// Тест Блока 5: матчер ввода Krita (`KisShortcutMatcher`) и наш мост к нему
// (`vt::InputRouter`).
//
// Что проверяется:
//   1) `KisSingleActionShortcut` (upstream-тип): точное совпадение набора модификаторов,
//      конфликт с `QKeySequence`, приоритет;
//   2) привязки строятся из реестра `vt::ShortcutMap` (общий профиль с Compose-версией) и
//      срабатывают как команды оболочки: `Ctrl+Z` → UNDO, `Z` → TOOL_ZOOM, `B` → TOOL_BRUSH;
//   3) автоповтор клавиши не повторяет действие (поведение Блока 2 сохранено);
//   4) рассинхрон модификаторов (потерянное отпускание на Windows) чинится по событию;
//   5) долгие жесты Idle → Ready → Running: `Space` даёт Ready, `ЛКМ` начинает панораму,
//      отпускание завершает; `ЛКМ` без модификаторов — штрих кистью; потеря фокуса
//      принудительно завершает идущий жест (`KisShortcutMatcher::lostFocusEvent`);
//   6) ввод в текстовом поле глушит буквенные команды, но не `worksInText`-исключения;
//      открытый попап оставляет только глобальные действия;
//   7) `KisShortcutConfiguration` (upstream-тип) сериализуется и читается обратно.
//
// GUI не нужен: матчер работает с `Qt::Key`/`Qt::MouseButton`, а события нашему действию
// передаются как `nullptr` (для `KisAbstractInputAction` это штатный режим одиночного
// действия, а координаты жеста в тесте не проверяются).

#include "CommandAction.h"
#include "InputRouter.h"
#include "ShortcutMap.h"

#include "kis_shortcut_configuration.h"
#include "kis_single_action_shortcut.h"
#include "kis_shortcut_matcher.h"

#include <QCoreApplication>
#include <QKeySequence>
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

void checkText(const QString& actual, const QString& expected, const char* what) {
    if (actual != expected) {
        std::printf("FAIL: %s (получено «%s», ожидалось «%s»)\n", what, qUtf8Printable(actual),
                    qUtf8Printable(expected));
        ++g_failures;
    }
}

void checkInt(int actual, int expected, const char* what) {
    if (actual != expected) {
        std::printf("FAIL: %s (получено %d, ожидалось %d)\n", what, actual, expected);
        ++g_failures;
    }
}

/** Панорама: Space + ЛКМ (приоритет выше рисования, как в профиле ввода Krita). */
vt::InputRouter::StrokeBinding panBinding() {
    vt::InputRouter::StrokeBinding pan;
    pan.id = QStringLiteral("canvas.pan");
    pan.title = QStringLiteral("Панорама холста");
    pan.vk = 32;  // VK_SPACE
    pan.button = Qt::LeftButton;
    pan.priority = 10;
    return pan;
}

/** Рисование: ЛКМ без модификаторов (в Krita — KisToolInvocationAction). */
vt::InputRouter::StrokeBinding paintBinding() {
    vt::InputRouter::StrokeBinding paint;
    paint.id = QStringLiteral("PAINT");
    paint.title = QStringLiteral("Рисование");
    paint.button = Qt::LeftButton;
    paint.priority = 0;
    return paint;
}

}  // namespace

int main(int argc, char** argv) {
    QCoreApplication app(argc, argv);

    // --- 1. KisSingleActionShortcut: точное совпадение модификаторов -----------------------
    {
        vt::CommandAction undo(QStringLiteral("UNDO"), QStringLiteral("Отменить"));
        KisSingleActionShortcut ctrlZ(&undo, 0);
        ctrlZ.setKey({Qt::Key_Control}, Qt::Key_Z);

        check(ctrlZ.match({Qt::Key_Control}, Qt::Key_Z), "Ctrl+Z совпадает с привязкой Ctrl+Z");
        check(!ctrlZ.match({Qt::Key_Control, Qt::Key_Shift}, Qt::Key_Z),
              "лишний Shift не совпадает (набор модификаторов точный)");
        check(!ctrlZ.match({}, Qt::Key_Z), "Z без Ctrl не совпадает");
        check(!ctrlZ.match({Qt::Key_Control}, Qt::Key_Y), "Ctrl+Y не совпадает с Ctrl+Z");
        checkInt(ctrlZ.priority(), 1 * 2 + 1 + undo.priority(), "приоритет = 2*модификаторы + 1");

        // KisSingleActionShortcut::conflictsWith() — проверка перекрытия с QKeySequence,
        // которой Krita отсекает «наши» комбинации от shortcuts инструментов.
        check(ctrlZ.conflictsWith(QKeySequence(QStringLiteral("Ctrl+Z"))), "Ctrl+Z конфликтует с Ctrl+Z");
        check(!ctrlZ.conflictsWith(QKeySequence(QStringLiteral("Ctrl+Y"))), "Ctrl+Z не конфликтует с Ctrl+Y");
        check(!ctrlZ.conflictsWith(QKeySequence()), "пустая последовательность не конфликтует");
    }

    // --- 2. Привязки из реестра: команды оболочки ------------------------------------------
    vt::ShortcutMap map;
    vt::InputRouter router(&map);
    QStringList actions;
    router.onAction = [&actions](const QString& id) { actions << id; };
    // Временной шкалы в оболочке пока нет: иначе Space был бы занят PLAY_TOGGLE, а нам он
    // нужен для жеста панорамы (в профиле это контекст Timeline).
    router.setTimelineActive(false);

    // 25 привязок: 10 глобальных + 7 контекста «холст» + по 2 у «кисть меньше/больше» +
    // 3 у «приблизить» (основной `=`, цифровой `+` и `Shift+=`; коды 521 и 107 — обе
    // цифровые `+` — схлопываются в один `Qt::Key_Plus`) + 1 у «отдалить» (45 и 109 — один
    // `Qt::Key_Minus`). Проверка ловит массовую потерю привязок (например, если перевод
    // AWT→Qt::Key сломается).
    check(router.keyBindingCount() >= 25, "из реестра построено не меньше 25 привязок клавиш");

    check(!router.keyPress(Qt::Key_Control, Qt::ControlModifier), "Ctrl сам по себе не съедает событие");
    check(router.keyPress(Qt::Key_Z, Qt::ControlModifier), "Ctrl+Z разобран матчером");
    checkText(actions.join(QLatin1Char(',')), QStringLiteral("UNDO"), "Ctrl+Z дал ровно одну отмену");
    check(router.keyRelease(Qt::Key_Z, Qt::ControlModifier), "отпускание Z учтено");
    router.keyRelease(Qt::Key_Control, Qt::NoModifier);
    checkInt(router.matcher().debugPressedKeys().size(), 0, "после отпускания клавиш ничего не зажато");

    actions.clear();
    check(router.keyPress(Qt::Key_B, Qt::NoModifier), "B разобран");
    checkText(actions.join(QLatin1Char(',')), QStringLiteral("TOOL_BRUSH"), "B переключает на кисть");
    router.keyRelease(Qt::Key_B, Qt::NoModifier);

    actions.clear();
    check(router.keyPress(Qt::Key_Z, Qt::NoModifier), "Z без модификаторов разобран");
    checkText(actions.join(QLatin1Char(',')), QStringLiteral("TOOL_ZOOM"), "Z без модификаторов — лупа");
    router.keyRelease(Qt::Key_Z, Qt::NoModifier);

    actions.clear();
    check(router.keyPress(Qt::Key_Escape, Qt::NoModifier), "Esc разобран");
    checkText(actions.join(QLatin1Char(',')), QStringLiteral("CANCEL_TOOL"), "Esc — команда CANCEL_TOOL");
    router.keyRelease(Qt::Key_Escape, Qt::NoModifier);

    // Модификаторы входят в комбинацию: Ctrl+B — не «кисть», Ctrl+Shift+Z — повтор.
    actions.clear();
    router.keyPress(Qt::Key_Control, Qt::ControlModifier);
    router.keyPress(Qt::Key_Shift, Qt::ControlModifier | Qt::ShiftModifier);
    check(router.keyPress(Qt::Key_Z, Qt::ControlModifier | Qt::ShiftModifier), "Ctrl+Shift+Z разобран");
    checkText(actions.join(QLatin1Char(',')), QStringLiteral("REDO"), "Ctrl+Shift+Z — повтор");
    router.keyRelease(Qt::Key_Z, Qt::ControlModifier | Qt::ShiftModifier);
    router.keyRelease(Qt::Key_Shift, Qt::ControlModifier);
    router.keyRelease(Qt::Key_Control, Qt::NoModifier);

    actions.clear();
    router.keyPress(Qt::Key_Control, Qt::ControlModifier);
    check(!router.keyPress(Qt::Key_B, Qt::ControlModifier), "Ctrl+B не совпадает с B");
    check(actions.isEmpty(), "Ctrl+B ничего не выполнил");
    router.keyRelease(Qt::Key_B, Qt::ControlModifier);
    router.keyRelease(Qt::Key_Control, Qt::NoModifier);

    // --- 3. Автоповтор не повторяет действие ---------------------------------------------
    actions.clear();
    router.keyPress(Qt::Key_Control, Qt::ControlModifier);
    router.keyPress(Qt::Key_Z, Qt::ControlModifier);
    checkInt(actions.size(), 1, "первое нажатие выполнило действие");
    check(router.keyPress(Qt::Key_Z, Qt::ControlModifier, /*autoRepeat*/ true), "автоповтор поглощён");
    checkInt(actions.size(), 1, "автоповтор не повторил действие (удержание Ctrl+Z)");
    router.keyRelease(Qt::Key_Z, Qt::ControlModifier);
    router.keyRelease(Qt::Key_Control, Qt::NoModifier);

    // --- 4. Рассинхрон модификаторов: потерянное отпускание ------------------------------
    router.keyPress(Qt::Key_Control, Qt::ControlModifier);
    check(router.matcher().debugPressedKeys().contains(Qt::Key_Control), "Ctrl попал в состояние матчера");
    // Windows потерял отпускание Ctrl: следующее событие приходит без модификаторов, и мост
    // чинит состояние ровно как KisInputManager::fixShortcutMatcherModifiersState().
    actions.clear();
    check(router.keyPress(Qt::Key_B, Qt::NoModifier), "B после потерянного Ctrl разобран");
    check(!router.matcher().debugPressedKeys().contains(Qt::Key_Control),
          "зависший Ctrl снят сверкой с событием");
    checkText(actions.join(QLatin1Char(',')), QStringLiteral("TOOL_BRUSH"), "B всё равно дал кисть");
    router.keyRelease(Qt::Key_B, Qt::NoModifier);
    router.matcher().reinitialize();

    // --- 5. Долгие жесты: Idle → Ready → Running ------------------------------------------
    QStringList ready;
    QStringList deactivated;
    QStringList started;
    QStringList finished;
    router.onGestureReady = [&ready](const QString& id) { ready << id; };
    router.onGestureDeactivated = [&deactivated](const QString& id) { deactivated << id; };
    router.onGestureStart = [&started](const QString& id, QEvent*) { started << id; };
    router.onGestureEnd = [&finished](const QString& id, QEvent*) { finished << id; };
    router.setStrokeShortcuts({paintBinding(), panBinding()});
    checkInt(router.strokeShortcutCount(), 2, "оба жеста зарегистрированы");

    // Krita не взводит долгие жесты, пока курсор не наведён на холст
    // (`actionsSuppressed()` = `!cursorEntered()`, а KisInputManager зовёт enterEvent() на
    // QEvent::Enter). Наш окно-фильтр делает то же самое.
    check(!router.mousePress(Qt::LeftButton), "без наведения курсора жест не начинается");
    router.mouseRelease(Qt::LeftButton);
    router.entered();

    // Наведение курсора само взводит рисование: набор клавиш и кнопок пуст, а у жеста
    // «ЛКМ без модификаторов» нет условий — ровно так KisToolInvocationAction в Krita
    // показывает готовность инструмента под курсором.
    checkText(ready.join(QLatin1Char(',')), QStringLiteral("PAINT"), "наведение взвело кисть");
    ready.clear();
    deactivated.clear();

    // Ready: Space нажат, кнопка ещё нет — матчер «взводит» панораму и снимает готовность кисти.
    router.keyPress(Qt::Key_Space, Qt::NoModifier);
    checkText(ready.join(QLatin1Char(',')), QStringLiteral("canvas.pan"), "Space взвёл панораму (Ready)");
    check(!router.hasRunningShortcut(), "до нажатия кнопки жест ещё не идёт");

    // Running: ЛКМ при зажатом Space начинает панораму, а не штрих.
    check(router.mousePress(Qt::LeftButton), "нажатие кнопки поглощено жестом");
    checkText(started.join(QLatin1Char(',')), QStringLiteral("canvas.pan"), "началась панорама");
    check(router.hasRunningShortcut(), "жест идёт");
    check(router.pointerMoved(nullptr), "движение курсора ушло в жест");
    check(router.mouseRelease(Qt::LeftButton), "отпускание поглощено жестом");
    checkText(finished.join(QLatin1Char(',')), QStringLiteral("canvas.pan"), "панорама завершена");
    check(!router.hasRunningShortcut(), "после отпускания жест не идёт");

    // Space всё ещё зажат — жест снова готов (upstream: keepReadyShortcut в tryEndRunningShortcut):
    // повторное нажатие кнопки начинает панораму без пере-нажатия клавиши.
    started.clear();
    check(router.mousePress(Qt::LeftButton), "повторное нажатие снова начало жест");
    checkText(started.join(QLatin1Char(',')), QStringLiteral("canvas.pan"),
              "панорама готова, пока Space зажат");
    check(router.mouseRelease(Qt::LeftButton), "отпускание завершило повторную панораму");

    deactivated.clear();
    router.keyRelease(Qt::Key_Space, Qt::NoModifier);
    checkText(deactivated.join(QLatin1Char(',')), QStringLiteral("canvas.pan"),
              "отпускание Space сняло готовность панорамы");

    // ЛКМ без модификаторов — штрих кистью.
    started.clear();
    finished.clear();
    check(router.mousePress(Qt::LeftButton), "ЛКМ без модификаторов поглощена жестом рисования");
    checkText(started.join(QLatin1Char(',')), QStringLiteral("PAINT"), "начался штрих");
    check(router.pointerMoved(nullptr), "движение ушло в штрих");
    check(router.mouseRelease(Qt::LeftButton), "отпускание завершило штрих");
    checkText(finished.join(QLatin1Char(',')), QStringLiteral("PAINT"), "штрих завершён");

    // --- 6. Потеря фокуса завершает идущий жест ------------------------------------------
    started.clear();
    finished.clear();
    router.keyPress(Qt::Key_Space, Qt::NoModifier);
    router.mousePress(Qt::LeftButton);
    check(router.hasRunningShortcut(), "панорама идёт до потери фокуса");
    router.lostFocus();
    checkText(finished.join(QLatin1Char(',')), QStringLiteral("canvas.pan"),
              "потеря фокуса завершила панораму (KisShortcutMatcher::lostFocusEvent)");
    check(!router.hasRunningShortcut(), "после потери фокуса ничего не идёт");
    check(router.matcher().debugPressedKeys().isEmpty(), "после потери фокуса клавиши не зажаты");
    router.gainedFocus();

    // --- 7. Текстовое поле: буквенные действия молчат, worksInText работают ---------------
    actions.clear();
    router.setTextInputActive(true);
    check(!router.keyPress(Qt::Key_B, Qt::NoModifier), "в текстовом поле B не переключает инструмент");
    check(actions.isEmpty(), "в текстовом поле буквенная команда не выполнена");
    router.keyRelease(Qt::Key_B, Qt::NoModifier);

    check(!router.keyPress(Qt::Key_Control, Qt::ControlModifier), "Ctrl сам по себе не съедает событие");
    check(router.keyPress(Qt::Key_S, Qt::ControlModifier), "Ctrl+S работает и в текстовом поле");
    checkText(actions.join(QLatin1Char(',')), QStringLiteral("SAVE"),
              "worksInText-действие осталось доступным");
    router.keyRelease(Qt::Key_S, Qt::ControlModifier);
    router.keyRelease(Qt::Key_Control, Qt::NoModifier);

    // Исключения профиля (`worksInText`) работают и в текстовом поле: отмена и сохранение
    // должны быть доступны, даже когда фокус в поле ввода. Буквенные команды холста — нет.
    actions.clear();
    router.keyPress(Qt::Key_Control, Qt::ControlModifier);
    check(router.keyPress(Qt::Key_Z, Qt::ControlModifier), "Ctrl+Z в текстовом поле остаётся доступным");
    checkText(actions.join(QLatin1Char(',')), QStringLiteral("UNDO"),
              "worksInText-действие UNDO выполнено в текстовом поле");
    router.keyRelease(Qt::Key_Z, Qt::ControlModifier);
    router.keyRelease(Qt::Key_Control, Qt::NoModifier);

    actions.clear();
    check(!router.keyPress(Qt::Key_E, Qt::NoModifier), "E в текстовом поле не переключает ластик");
    check(actions.isEmpty(), "команда холста в текстовом поле молчит");
    router.keyRelease(Qt::Key_E, Qt::NoModifier);
    router.setTextInputActive(false);

    // --- 8. Открытый попап: только глобальные действия -----------------------------------
    actions.clear();
    router.setPopupOpen(true);
    check(!router.keyPress(Qt::Key_B, Qt::NoModifier), "в попапе буквенное действие холста молчит");
    router.keyRelease(Qt::Key_B, Qt::NoModifier);
    router.keyPress(Qt::Key_Control, Qt::ControlModifier);
    check(router.keyPress(Qt::Key_Z, Qt::ControlModifier), "в попапе глобальный Ctrl+Z работает");
    checkText(actions.join(QLatin1Char(',')), QStringLiteral("UNDO"), "глобальное действие выполнено");
    router.keyRelease(Qt::Key_Z, Qt::ControlModifier);
    router.keyRelease(Qt::Key_Control, Qt::NoModifier);
    router.setPopupOpen(false);

    // --- 9. Подавление действий (захват комбинации, модальное окно) ----------------------
    actions.clear();
    router.setActionsSuppressed(true);
    router.keyPress(Qt::Key_Control, Qt::ControlModifier);
    router.keyPress(Qt::Key_Z, Qt::ControlModifier);
    check(actions.isEmpty(), "при подавлении Ctrl+Z не выполняется");
    router.keyRelease(Qt::Key_Z, Qt::ControlModifier);
    router.keyRelease(Qt::Key_Control, Qt::NoModifier);
    router.setActionsSuppressed(false);

    // --- 10. KisShortcutConfiguration: сериализация профиля ввода ------------------------
    {
        KisShortcutConfiguration config;
        config.setType(KisShortcutConfiguration::KeyCombinationType);
        config.setMode(3);
        config.setKeys({Qt::Key_Control, Qt::Key_Z});

        const QString serialized = config.serialize();
        check(serialized.startsWith(QLatin1Char('{')) && serialized.endsWith(QLatin1Char('}')),
              "сериализованная привязка в формате {…}");

        KisShortcutConfiguration restored;
        check(restored.unserialize(serialized), "привязка читается обратно");
        check(restored == config, "прочитанная привязка равна исходной (operator==)");
        checkInt(static_cast<int>(restored.type()), static_cast<int>(KisShortcutConfiguration::KeyCombinationType),
                 "тип привязки сохранился");
        checkInt(static_cast<int>(restored.mode()), 3, "режим действия сохранился");
        checkInt(restored.keys().size(), 2, "обе клавиши сохранились");

        checkText(KisShortcutConfiguration::keysToText({Qt::Key_Control, Qt::Key_Z}),
                  QStringLiteral("Ctrl + Z"), "keysToText: Ctrl + Z");
        // Текст кнопки собирается из i18nc + i18ncp: наш shim переводов не имеет, поэтому
        // проверяем содержательную часть, а не точную форму множественного числа.
        check(KisShortcutConfiguration::buttonsToText(Qt::LeftButton).contains(QLatin1String("Left")),
              "buttonsToText: Left");
        checkText(KisShortcutConfiguration::wheelToText(KisShortcutConfiguration::WheelUp),
                  QStringLiteral("Mouse Wheel Up"), "wheelToText: Mouse Wheel Up");
    }

    // --- 11. Сводка для строки состояния --------------------------------------------------
    // Только QStringLiteral: QLatin1String с кириллицей сравнивал бы байты UTF-8 как Latin-1.
    check(router.summary().contains(QStringLiteral("привязок клавиш")), "summary() описывает привязки");
    check(router.summary().contains(QStringLiteral("жестов 2")), "summary() видит оба жеста");

    if (g_failures == 0) {
        std::printf("OK: блок 5 — матчер ввода Krita и мост к реестру горячих клавиш\n");
        return 0;
    }
    std::printf("FAILED: %d проверок\n", g_failures);
    return 1;
}
