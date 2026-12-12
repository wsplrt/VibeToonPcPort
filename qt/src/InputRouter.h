// НАШ файл (не из Krita).
//
// Мост между оболочкой и матчером ввода Krita (`KisShortcutMatcher`). В Krita эту роль
// играет `KisInputManager`: он держит матчер, строит привязки из профиля ввода
// (KisInputProfile), знает про фокус, текстовый режим инструмента и передаёт события
// матчеру, а действия исполняют сами (`KisAbstractInputAction`).
//
// У нас профиль — `vt::ShortcutMap` (общий JSON с Compose-версией), действия — команды
// оболочки (`MainWindow::runAction`), а долгие жесты — штрих кистью и панорама.
// Поэтому `InputRouter`:
//   * строит привязки матчера из реестра (одна привязка реестра — один
//     `KisSingleActionShortcut`, жест — один `KisStrokeShortcut`);
//   * решает, какие привязки вообще отдавать матчеру сейчас: контекст (холст/шкала/
//     глобальный), ввод в текстовом поле (`worksInText`) и открытый попап остаются
//     правилами `ShortcutMap::actionFor()`, а не дублируются здесь;
//   * нормализует события Qt (`QKeyEvent`/`QMouseEvent`) в вызовы матчера и обратно —
//     «съедено ли событие»;
//   * чинит рассинхрон модификаторов (Windows теряет отпускания) и завершает жест при
//     потере фокуса — как `KisInputManager` в Krita.
#pragma once

#include <QHash>
#include <QPointF>
#include <QSet>
#include <QString>
#include <QVector>
#include <Qt>

#include <functional>
#include <memory>

class KisShortcutMatcher;
class QEvent;
class QKeyEvent;
class QMouseEvent;
class QWheelEvent;

namespace vt {

class CommandAction;
class ShortcutMap;

class InputRouter {
public:
    /** Долгий жест: клавиша-модификатор (AWT-код), кнопка и приоритет. */
    struct StrokeBinding {
        QString id;
        QString title;
        /** Клавиша, которую держат перед нажатием (AWT-код; 0 — без клавиши). */
        int vk = 0;
        Qt::MouseButton button = Qt::LeftButton;
        /** Больше — важнее, если подходят несколько жестов. */
        int priority = 0;
    };

    explicit InputRouter(const ShortcutMap* map);
    ~InputRouter();

    InputRouter(const InputRouter&) = delete;
    InputRouter& operator=(const InputRouter&) = delete;

    /** Жесты оболочки (рисование, панорама): пересобирает привязки. */
    void setStrokeShortcuts(const QVector<StrokeBinding>& bindings);
    const QVector<StrokeBinding>& strokeShortcuts() const { return m_strokes; }

    /**
     * Пересобрать привязки клавиш из реестра с учётом текущего состояния интерфейса.
     * Вызывается после загрузки/правки профиля и при смене контекста.
     */
    void rebuild();

    /** Одиночное действие (клавиша) — id команды реестра. */
    std::function<void(const QString& id)> onAction;
    /** Жест готов к началу: модификаторы нажаты, ждём кнопку (состояние Ready). */
    std::function<void(const QString& id)> onGestureReady;
    /**
     * Жест перестал быть кандидатом: либо Ready снят до нажатия кнопки, либо жест уже
     * завершён (так же ведёт себя `deactivate()` у `KisAbstractInputAction`).
     */
    std::function<void(const QString& id)> onGestureDeactivated;
    /** Жест начался, продолжается, закончился. `event` — нажатие/движение/отпускание. */
    std::function<void(const QString& id, QEvent* event)> onGestureStart;
    std::function<void(const QString& id, QEvent* event)> onGestureUpdate;
    std::function<void(const QString& id, QEvent* event)> onGestureEnd;

    // --- клавиатура ---------------------------------------------------------------------
    /**
     * `autoRepeat` — событие автоповтора. Матчер обрабатывает его отдельно: удержание
     * `B` не должно переключать инструменты, а удержание `Ctrl+Z` — отменять всё подряд.
     */
    bool keyPress(Qt::Key key, Qt::KeyboardModifiers modifiers, bool autoRepeat = false);
    bool keyRelease(Qt::Key key, Qt::KeyboardModifiers modifiers);
    bool keyPress(QKeyEvent* event);
    bool keyRelease(QKeyEvent* event);

    // --- мышь/перо ----------------------------------------------------------------------
    /** true — событие превратилось в жест и его нельзя отдавать дальше (холсту). */
    bool mousePress(Qt::MouseButton button, QEvent* event = nullptr);
    bool mouseRelease(Qt::MouseButton button, QEvent* event = nullptr);
    bool mousePress(QMouseEvent* event);
    bool mouseRelease(QMouseEvent* event);
    /** Движение курсора: true — его поглотил идущий жест. */
    bool pointerMoved(QEvent* event);
    bool wheel(QWheelEvent* event);
    /** Курсор вошёл на холст / ушёл с него (матчер не начинает действия без курсора). */
    void entered();
    void left();

    // --- состояние интерфейса -----------------------------------------------------------
    /** Потеря фокуса: незаконченный жест завершается, состояние чистится. */
    void lostFocus(const QPointF& localPos = QPointF());
    /** Фокус вернулся: состояние сбрасывается и собирается заново. */
    void gainedFocus();
    /** Ввод в текстовом поле: работает только то, что помечено `worksInText`. */
    void setTextInputActive(bool active);
    bool textInputActive() const { return m_textInput; }
    /** Открыт попап/модальное окно: работают только глобальные действия профиля. */
    void setPopupOpen(bool open);
    /** Активна ли временная шкала (контекст `Timeline` реестра). */
    void setTimelineActive(bool active);
    /** Полный запрет начала действий (например, пока захватывается комбинация). */
    void setActionsSuppressed(bool suppressed);

    bool hasRunningShortcut() const;
    /** Строка для лога/строки состояния: привязки, жесты, зажатые клавиши. */
    QString summary() const;

    /** Доступ к матчеру Krita — для тестов и диагностики. */
    KisShortcutMatcher& matcher();
    const KisShortcutMatcher& matcher() const;

    int keyBindingCount() const { return m_keyBindings; }
    int strokeShortcutCount() const { return m_strokes.size(); }

private:
    CommandAction* actionFor(const QString& id, const QString& title, int priority = 0, bool gesture = false);
    void wire(CommandAction* action);
    void clearBindings();
    /** Сверка состояния модификаторов с событием: чинит потерянные отпускания. */
    void syncModifiers(Qt::KeyboardModifiers modifiers);

    const ShortcutMap* m_map = nullptr;
    std::unique_ptr<KisShortcutMatcher> m_matcher;
    QHash<QString, CommandAction*> m_actions;
    QVector<StrokeBinding> m_strokes;
    int m_keyBindings = 0;

    bool m_textInput = false;
    bool m_popupOpen = false;
    bool m_timelineActive = true;
    bool m_suppressed = false;
};

}  // namespace vt
