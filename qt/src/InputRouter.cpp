#include "InputRouter.h"

#include "CommandAction.h"
#include "ShortcutMap.h"

#include "kis_shortcut_matcher.h"
#include "kis_single_action_shortcut.h"
#include "kis_stroke_shortcut.h"

#include <QDebug>
#include <QEvent>
#include <QKeyEvent>
#include <QMouseEvent>
#include <QWheelEvent>

namespace vt {

InputRouter::InputRouter(const ShortcutMap* map)
    : m_map(map)
    , m_matcher(new KisShortcutMatcher) {
    qInfo() << "Startup stage: InputRouter/KisShortcutMatcher initialized; shortcut map=" << static_cast<const void*>(map);
    // Маска групп действий Krita: пока все группы разрешены, ограничивать будет только
    // реестр (`ShortcutMap::actionFor`) — у него про контексты и попапы больше информации.
    m_matcher->setInputActionGroupsMaskCallback([]() { return KisInputActionGroupsMask(AllActionGroup); });
    rebuild();
}

InputRouter::~InputRouter() {
    // Сначала матчер: он владеет привязками и удаляет их в своём деструкторе. Действия
    // (`CommandAction`) живут дольше привязок, поэтому удаляем их после.
    m_matcher.reset();
    for (auto it = m_actions.begin(); it != m_actions.end(); ++it) {
        delete it.value();
    }
    m_actions.clear();
}

CommandAction* InputRouter::actionFor(const QString& id, const QString& title, int priority, bool gesture) {
    auto it = m_actions.find(id);
    if (it != m_actions.end()) {
        if (priority > it.value()->priority()) it.value()->setPriority(priority);
        if (gesture) it.value()->setGesture(true);
        return it.value();
    }

    auto* action = new CommandAction(id, title, priority, gesture);
    m_actions.insert(id, action);
    wire(action);
    return action;
}

void InputRouter::wire(CommandAction* action) {
    // Тип действия знает сам `CommandAction` (`isGesture()`), поэтому нулевое событие
    // (тест, диагностика, потеря фокуса) не превращает жест в одиночную команду.
    action->onBegin = [this, action](const QString& id, QEvent* event) {
        if (!action->isGesture()) {
            if (onAction) onAction(id);
        } else if (onGestureStart) {
            onGestureStart(id, event);
        }
    };
    action->onInput = [this](const QString& id, QEvent* event) {
        if (onGestureUpdate) onGestureUpdate(id, event);
    };
    action->onEnd = [this](const QString& id, QEvent* event) {
        if (onGestureEnd) onGestureEnd(id, event);
    };
    action->onActivate = [this](const QString& id) {
        if (onGestureReady) onGestureReady(id);
    };
    action->onDeactivate = [this](const QString& id) {
        if (onGestureDeactivated) onGestureDeactivated(id);
    };
}

void InputRouter::clearBindings() {
    m_matcher->clearShortcuts();
    m_keyBindings = 0;
}

void InputRouter::setStrokeShortcuts(const QVector<StrokeBinding>& bindings) {
    m_strokes = bindings;
    rebuild();
}

void InputRouter::rebuild() {
    clearBindings();
    if (!m_map) return;

    // --- одиночные действия профиля -----------------------------------------------------
    for (const ShortcutAction& entry : m_map->actions()) {
        // Какие комбинации этого действия сейчас действительно принадлежат ему: реестр
        // учитывает контекст (холст/шкала/глобальный), ввод в текстовом поле и попап.
        QVector<KeyChord> effective;
        for (const KeyChord& chord : m_map->chords(entry.id)) {
            if (m_map->actionFor(chord, m_textInput, m_popupOpen, m_timelineActive) != entry.id) continue;
            if (vkToQtKey(chord.key) == 0) continue;  // клавиша без Qt-эквивалента
            effective.append(chord);
        }
        if (effective.isEmpty()) continue;

        CommandAction* action = actionFor(entry.id, entry.title);
        QHash<QString, int> names;
        QSet<QString> seen;
        int index = 0;
        for (const KeyChord& chord : effective) {
            QSet<Qt::Key> modifiers;
            int modifierBits = 0;
            if (chord.ctrl) { modifiers.insert(Qt::Key_Control); modifierBits |= 1; }
            if (chord.shift) { modifiers.insert(Qt::Key_Shift); modifierBits |= 2; }
            if (chord.alt) { modifiers.insert(Qt::Key_Alt); modifierBits |= 4; }

            // Разные коды профиля могут означать одну физическую клавишу (основной и
            // цифровой `+`): вторую такую привязку матчеру не отдаём — она всё равно
            // никогда не сработает, а приоритеты/индексы только запутает.
            const QString fingerprint =
                QStringLiteral("%1/%2").arg(static_cast<int>(vkToQtKey(chord.key))).arg(modifierBits);
            if (seen.contains(fingerprint)) continue;
            seen.insert(fingerprint);

            auto* shortcut = new KisSingleActionShortcut(action, index);
            shortcut->setKey(modifiers, static_cast<Qt::Key>(vkToQtKey(chord.key)));
            m_matcher->addShortcut(shortcut);

            names.insert(chord.display(), index);
            ++index;
            ++m_keyBindings;
        }
        action->setBindingNames(names);
    }

    // --- долгие жесты (клавиша + кнопка) ------------------------------------------------
    for (const StrokeBinding& stroke : m_strokes) {
        const QString title = stroke.title.isEmpty() ? stroke.id : stroke.title;
        CommandAction* action = actionFor(stroke.id, title, stroke.priority, /*gesture*/ true);

        QSet<Qt::Key> modifiers;
        if (stroke.vk != 0) {
            const int key = vkToQtKey(stroke.vk);
            if (key != 0) modifiers.insert(static_cast<Qt::Key>(key));
        }

        QSet<Qt::MouseButton> buttons;
        buttons.insert(stroke.button);

        auto* shortcut = new KisStrokeShortcut(action, 0);
        shortcut->setButtons(modifiers, buttons);
        m_matcher->addShortcut(shortcut);

        QHash<QString, int> names;
        names.insert(title, 0);
        action->setBindingNames(names);
    }
}

bool InputRouter::keyPress(Qt::Key key, Qt::KeyboardModifiers modifiers, bool autoRepeat) {
    // Состояние модификаторов сверяем до действия: Windows теряет отпускания (например,
    // после Alt+Space), и без сверки матчер решил бы, что Ctrl всё ещё зажат.
    syncModifiers(modifiers);

    if (autoRepeat) {
        // Автоповтор обрабатывается отдельным методом матчера (а не как новое нажатие):
        // иначе клавиша попала бы в набор дважды и «застряла» бы там.
        // Само действие на автоповторе мы намеренно не повторяем: удержание `B` не должно
        // перебирать инструменты, а удержание `Ctrl+Z` — отменять всё подряд (поведение
        // Блока 2 сохранено; в Krita autoRepeatedKeyPressed() действие повторяет).
        m_matcher->suppressAllKeyboardActions(true);
        m_matcher->autoRepeatedKeyPressed(key);
        m_matcher->suppressAllKeyboardActions(false);
        return true;
    }

    return m_matcher->keyPressed(key);
}

bool InputRouter::keyRelease(Qt::Key key, Qt::KeyboardModifiers modifiers) {
    Q_UNUSED(modifiers)
    // Отпускание считается «нашим», если матчер знал об этой клавише: иначе событие должно
    // идти дальше (например, в поле ввода панели кисти).
    const bool tracked = m_matcher->debugPressedKeys().contains(key);
    m_matcher->keyReleased(key);
    return tracked;
}

bool InputRouter::keyPress(QKeyEvent* event) {
    return keyPress(static_cast<Qt::Key>(event->key()), event->modifiers(), event->isAutoRepeat());
}

bool InputRouter::keyRelease(QKeyEvent* event) {
    return keyRelease(static_cast<Qt::Key>(event->key()), event->modifiers());
}

bool InputRouter::mousePress(Qt::MouseButton button, QEvent* event) {
    return m_matcher->buttonPressed(button, event);
}

bool InputRouter::mouseRelease(Qt::MouseButton button, QEvent* event) {
    return m_matcher->buttonReleased(button, event);
}

bool InputRouter::mousePress(QMouseEvent* event) {
    syncModifiers(event->modifiers());
    return m_matcher->buttonPressed(event->button(), event);
}

bool InputRouter::mouseRelease(QMouseEvent* event) {
    return m_matcher->buttonReleased(event->button(), event);
}

bool InputRouter::pointerMoved(QEvent* event) {
    return m_matcher->pointerMoved(event);
}

bool InputRouter::wheel(QWheelEvent* event) {
    Q_UNUSED(event)
    // Привязок к колёсику в профиле пока нет: они появятся вместе с масштабом холста
    // (Блок 8). Матчер умеет колесо с самого начала (`KisSingleActionShortcut::WheelAction`),
    // поэтому здесь достаточно не мешать событиям идти дальше.
    return false;
}

void InputRouter::entered() {
    m_matcher->enterEvent();
}

void InputRouter::left() {
    m_matcher->leaveEvent();
}

void InputRouter::lostFocus(const QPointF& localPos) {
    // Krita: KisShortcutMatcher::lostFocusEvent(). Идущий жест завершается принудительно —
    // иначе штрих «висит» до отпускания кнопки, которое уже не придёт.
    m_matcher->lostFocusEvent(localPos);

    // [Отклонение от upstream] Krita на этом и останавливается: отпущенное без фокуса
    // отпускание клавиши так и останется в состоянии матчера (у неё это ловится опросом
    // модификаторов). У нас рисование — жест «ЛКМ при пустом наборе клавиш», поэтому
    // зависший Space навсегда заблокировал бы кисть. Сбрасываем состояние целиком.
    m_matcher->reinitialize();
}

void InputRouter::gainedFocus() {
    // Krita: KisShortcutMatcher::reinitialize() — состояние собирается заново, потому что
    // за время без фокуса часть событий могла не дойти.
    m_matcher->reinitialize();
}

void InputRouter::setTextInputActive(bool active) {
    if (m_textInput == active) return;
    m_textInput = active;
    // В Krita здесь matcher.suppressAllKeyboardActions(true): молчат все клавиши. У нас
    // профиль умеет исключения (`worksInText` — отмена/сохранение), поэтому привязки
    // пересобираются по правилам реестра, а не глушатся целиком.
    rebuild();
}

void InputRouter::setPopupOpen(bool open) {
    if (m_popupOpen == open) return;
    m_popupOpen = open;
    rebuild();
}

void InputRouter::setTimelineActive(bool active) {
    if (m_timelineActive == active) return;
    m_timelineActive = active;
    rebuild();
}

void InputRouter::setActionsSuppressed(bool suppressed) {
    m_suppressed = suppressed;
    m_matcher->suppressAllActions(suppressed);
}

bool InputRouter::hasRunningShortcut() const {
    return m_matcher->hasRunningShortcut();
}

QString InputRouter::summary() const {
    return QStringLiteral("привязок клавиш %1, жестов %2, зажато клавиш %3")
        .arg(m_keyBindings)
        .arg(m_strokes.size())
        .arg(m_matcher->debugPressedKeys().size());
}

KisShortcutMatcher& InputRouter::matcher() {
    return *m_matcher;
}

const KisShortcutMatcher& InputRouter::matcher() const {
    return *m_matcher;
}

void InputRouter::syncModifiers(Qt::KeyboardModifiers modifiers) {
    // Krita на Windows: `sanityCheckModifiersCorrectness()` + `fixShortcutMatcherModifiersState()`.
    // Отличие: Krita опрашивает настоящую клавиатуру (KisExtendedModifiersMapper), а мы берём
    // модификаторы из самого события — они приходят с каждым вводом и не тянут UI-зависимости.
    const bool consistent = m_matcher->sanityCheckModifiersCorrectness(modifiers);
    if (consistent && !m_matcher->hasPolledKeys()) return;

    QVector<Qt::Key> keys;
    if (modifiers.testFlag(Qt::ShiftModifier)) keys.append(Qt::Key_Shift);
    if (modifiers.testFlag(Qt::ControlModifier)) keys.append(Qt::Key_Control);
    if (modifiers.testFlag(Qt::AltModifier)) keys.append(Qt::Key_Alt);
    if (modifiers.testFlag(Qt::MetaModifier)) keys.append(Qt::Key_Meta);

    m_matcher->handlePolledKeys(keys);
}

}  // namespace vt
