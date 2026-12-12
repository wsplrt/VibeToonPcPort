#include "CommandAction.h"

#include <QEvent>

namespace vt {

CommandAction::CommandAction(const QString& id, const QString& title, int priority, bool gesture)
    : KisAbstractInputAction(id)
    , m_gesture(gesture)
    , m_priority(priority) {
    setName(title);
    setDescription(title);
}

void CommandAction::setBindingNames(const QHash<QString, int>& names) {
    // `setShortcutIndexes()` защищён в KisAbstractInputAction (это внутренняя деталь
    // действия), поэтому наружу выставляем только удобную обёртку.
    setShortcutIndexes(names);
}

void CommandAction::setPriority(int priority) {
    m_priority = priority;
}

void CommandAction::activate(int shortcut) {
    Q_UNUSED(shortcut)
    // Матчер вызывает activate() в состоянии Ready: все модификаторы нажаты, но кнопка
    // ещё не нажата. В Krita здесь меняют курсор, показывая, что сейчас начнётся.
    if (onActivate) onActivate(id());
}

void CommandAction::deactivate(int shortcut) {
    Q_UNUSED(shortcut)
    if (onDeactivate) onDeactivate(id());
}

void CommandAction::begin(int shortcut, QEvent* event) {
    Q_UNUSED(shortcut)
    if (!m_gesture) {
        // Одиночное действие: матчер зовёт begin(shortcut, nullptr) и сразу end(nullptr).
        if (onBegin) onBegin(id(), event);
        return;
    }

    m_gestureRunning = true;
    if (onBegin) onBegin(id(), event);
}

void CommandAction::inputEvent(QEvent* event) {
    // Базовую реализацию не зовём: она сама считает позиции по eventPosF() и вызывает
    // cursorMoved(), а нам нужны события как есть — оболочка берёт из них координаты
    // в координатах холста.
    if (m_gestureRunning && onInput) onInput(id(), event);
}

void CommandAction::end(QEvent* event) {
    if (!m_gesture || !m_gestureRunning) {
        // Одиночное действие: пара begin(nullptr) уже отработала, end() ничего не делает.
        return;
    }

    m_gestureRunning = false;
    if (onEnd) onEnd(id(), event);
}

int CommandAction::priority() const {
    // Приоритет нужен матчеру, когда подходят несколько действий (например, панорама по
    // Space+ЛКМ и рисование по ЛКМ): побеждает большее значение.
    return m_priority;
}

KisInputActionGroup CommandAction::inputActionGroup(int shortcut) const {
    Q_UNUSED(shortcut)
    // У нас все действия меняют состояние холста/изображения; маска групп по умолчанию —
    // AllActionGroup, поэтому проверка `(group & mask)` пропускает всё.
    return ModifyingActionGroup;
}

bool CommandAction::isShortcutRequired(int shortcut) const {
    Q_UNUSED(shortcut)
    return false;
}

bool CommandAction::canIgnoreModifiers() const {
    // false — как у большинства действий Krita: комбинация срабатывает только при точном
    // наборе модификаторов. Иначе «панорама Space+ЛКМ» перекрывала бы «рисование ЛКМ».
    return false;
}

}  // namespace vt
