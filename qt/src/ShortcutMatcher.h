#pragma once

#include <QString>
#include <QVector>
#include <Qt>

#include <functional>

namespace vt {

class ShortcutMap;

/**
 * «Долгое» действие: ждёт модификаторов в состоянии Ready и начинается по кнопке мыши/пера.
 *
 * Адаптация модели `KisStrokeShortcut` из Krita (`libs/ui/input/kis_shortcut_matcher.h`):
 * у Krita действие проходит состояния Idle → Ready → Running, где Ready означает «все
 * модификаторы нажаты, ждём кнопку», а Running — «пользователь ведёт штрих/панораму».
 * Кода Krita здесь нет: перенесена сама модель состояний, выраженная нашими типами.
 */
struct StrokeShortcut {
    /** Идентификатор действия, который увидит оболочка (`canvas.pan`). */
    QString id;
    /** Клавиша, которую держат перед нажатием кнопки (AWT-код, 0 — без клавиши). */
    int vk = 0;
    Qt::MouseButton button = Qt::LeftButton;
    /** Больше — важнее, если подходят несколько действий (как `priority()` у Krita). */
    int priority = 0;
};

/**
 * Матчер ввода: клавиши, модификаторы, кнопки и фокус — в одном месте.
 *
 * Взят как архитектурный образец у `KisShortcutMatcher` (Krita, GPL-2.0-or-later):
 *   * нажатая клавиша попадает в набор **после** попытки выполнить действие, поэтому
 *     комбинация не считает собственную клавишу модификатором;
 *   * авто-повтор клавиши не повторяет действие (иначе удержание `B` переключало бы
 *     инструменты, а удержание `Ctrl+Z` — отменяло бы всё подряд);
 *   * состояние клавиш — источник истины для модификаторов, а не событие: события на
 *     Windows теряются, и `modifiersInSync()`/`reinitializeFromPolledKeys()` позволяют
 *     сверить и починить рассинхрон (у Krita — `sanityCheckModifiersCorrectness` и
 *     `handlePolledKeys`, там это включено именно для Windows);
 *   * потеря фокуса окном завершает активное долгое действие и очищает состояние
 *     (`lostFocusEvent` у Krita), иначе штрих «висит» до отпускания несуществующей кнопки.
 *
 * Клавиши хранятся в AWT-кодах — в том же виде, в каком их понимает `ShortcutMap`
 * (профиль `~/.vibetoon/shortcuts.json` общий с Compose-версией).
 */
class ShortcutMatcher {
public:
    explicit ShortcutMatcher(const ShortcutMap* map);

    void addStrokeShortcut(const StrokeShortcut& shortcut);

    /** Ввод в текстовом поле: буквенные действия молчат, «всегда доступные» работают. */
    void setTextInputActive(bool active);
    void setTimelineActive(bool active);
    /** Временный запрет действий (модальное окно, захват комбинации). */
    void setActionsSuppressed(bool suppressed);

    /**
     * Обрабатывает нажатие клавиши. `autoRepeat` — событие автоповтора.
     * Возвращает true, если событие «съедено» (действие выполнено или автоповтор подавлен).
     */
    bool keyPressed(int vk, bool autoRepeat = false);
    bool keyReleased(int vk);

    bool buttonPressed(Qt::MouseButton button);
    bool buttonReleased(Qt::MouseButton button);

    /** Окно потеряло фокус: долгое действие принудительно завершается, состояние чистится. */
    void lostFocus();
    /** Полный сброс (переключение окна/смена инструмента). */
    void reinitialize();
    /** Сброс только кнопок — например, после потери захвата мыши. */
    void reinitializeButtons();
    /**
     * Синхронизация с реально зажатыми клавишами (у Krita — `handlePolledKeys`).
     * Возвращает true, если состояние изменилось.
     */
    bool reinitializeFromPolledKeys(const QVector<int>& pressedKeys);
    /** Совпадает ли наше состояние модификаторов с тем, что сообщает событие. */
    bool modifiersInSync(Qt::KeyboardModifiers modifiers) const;
    /**
     * Приводит состояние только модификаторов к тому, что сообщило событие.
     * У Krita это `fixShortcutMatcherModifiersState`: остальные зажатые клавиши не трогаем,
     * иначе «починка» сбрасывала бы, например, зажатый Shift во время выделения.
     */
    bool reinitializeModifiers(Qt::KeyboardModifiers modifiers);

    QVector<int> pressedKeys() const { return m_keys; }
    QString readyAction() const { return m_readyId; }
    QString runningAction() const { return m_runningId; }
    bool hasRunningStroke() const { return !m_runningId.isEmpty(); }
    Qt::KeyboardModifiers trackedModifiers() const;

    /** Одиночное действие выполнено (одно нажатие — один вызов). */
    std::function<void(const QString&)> onAction;
    std::function<void(const QString&)> onStrokeStart;
    std::function<void(const QString&)> onStrokeEnd;

    /** AWT-коды модификаторов: по ним строится состояние, а не по флагам события. */
    static constexpr int kVkShift = 16;
    static constexpr int kVkControl = 17;
    static constexpr int kVkAlt = 18;
    static constexpr int kVkMeta = 91;
    static bool isModifier(int vk);

private:
    const ShortcutMap* m_map;
    QVector<StrokeShortcut> m_strokes;
    QVector<int> m_keys;
    QVector<Qt::MouseButton> m_buttons;
    QString m_readyId;
    QString m_runningId;
    bool m_textInput = false;
    bool m_timelineActive = true;
    bool m_suppressed = false;

    void updateReady();
    bool trySingleAction(int vk);
};

}  // namespace vt
