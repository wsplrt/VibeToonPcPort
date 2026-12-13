// НАШ файл (не из Krita).
//
// Действие для матчера ввода Krita. `KisShortcutMatcher` умеет работать только с
// `KisAbstractInputAction`: он вызывает у действия activate()/begin()/inputEvent()/end()
// и спрашивает у него группу, приоритет и доступность. Наши команды живут в
// `vt::ShortcutMap` (id, заголовок, контекст) и исполняются в `MainWindow`, поэтому
// нужен тонкий мост: действие, которое просто зовёт обработчик.
//
// В Krita такую роль играют десятки наследников (KisToolInvocationAction,
// KisZoomAction, KisPanAction...), каждый со своей логикой. Нам на Блоке 5 достаточно
// одного класса с колбэками: сама логика (отмена, панорама, штрих) остаётся в оболочке.
#pragma once

#include <QString>

#include <functional>

#include "kis_abstract_input_action.h"

class QEvent;

namespace vt {

/**
 * Действие матчера: «команда реестра горячих клавиш» с колбэками вместо логики.
 *
 * Одно действие обслуживает все привязки одной команды (несколько комбинаций — это
 * разные `shortcutIndex`), поэтому матчер видит его как одну команду, а индексы нужны
 * только для отладочного вывода (`shortcutIndexes()`).
 *
 * Тип срабатывания задаёт мост (`InputRouter`): клавиатурная привязка создаёт «одиночное»
 * действие, жест — «долгое». Внутри это ровно то, что описано в документации
 * `KisAbstractInputAction`:
 *   * `begin(shortcut, nullptr)` + `end(nullptr)` — одиночное действие (клавиша/колесо);
 *   * `begin(shortcut, event)` … `inputEvent(event)` … `end(event)` — долгий жест
 *     (штрих кистью, панорама), где `event` — нажатие/движение/отпускание кнопки.
 *
 * Почему тип задаётся явно, а не выводится из `event == nullptr`: матчер передаёт событие
 * как есть, и при вызове из теста/диагностики оно может быть нулевым. Тогда «угадывание»
 * по событию превратило бы начало жеста в одиночную команду.
 */
class CommandAction : public KisAbstractInputAction {
public:
    CommandAction(const QString& id, const QString& title, int priority = 0, bool gesture = false);

    // KisAbstractInputAction: что видит матчер.
    void activate(int shortcut) override;
    void deactivate(int shortcut) override;
    void begin(int shortcut, QEvent* event) override;
    void inputEvent(QEvent* event) override;
    void end(QEvent* event) override;
    int priority() const override;
    KisInputActionGroup inputActionGroup(int shortcut) const override;
    bool isShortcutRequired(int shortcut) const override;
    bool canIgnoreModifiers() const override;

    /** Имена привязок для отладочного вывода матчера (`dbgInputMatcher`). */
    void setBindingNames(const QHash<QString, int>& names);

    /**
     * Приоритет нужен матчеру при конфликте жестов: у одного действия он задаётся первой
     * привязкой, поэтому при повторной регистрации с большим приоритетом его поднимаем.
     */
    void setPriority(int priority);

    /** Идёт ли сейчас долгий жест этого действия. */
    bool gestureRunning() const { return m_gestureRunning; }

    /** Долгое действие (жест) или одиночное (клавиша/колесо). */
    bool isGesture() const { return m_gesture; }
    void setGesture(bool gesture) { m_gesture = gesture; }

    std::function<void(const QString& id)> onActivate;
    std::function<void(const QString& id)> onDeactivate;
    std::function<void(const QString& id, QEvent* event)> onBegin;
    std::function<void(const QString& id, QEvent* event)> onInput;
    std::function<void(const QString& id, QEvent* event)> onEnd;

private:
    bool m_gesture = false;
    bool m_gestureRunning = false;
    int m_priority = 0;
};

}  // namespace vt
