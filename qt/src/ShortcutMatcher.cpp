#include "ShortcutMatcher.h"

#include "ShortcutMap.h"

#include <algorithm>

namespace vt {
namespace {

KeyChord chordFor(int vk, Qt::KeyboardModifiers modifiers) {
    KeyChord chord;
    chord.key = vk;
    chord.ctrl = modifiers.testFlag(Qt::ControlModifier);
    chord.shift = modifiers.testFlag(Qt::ShiftModifier);
    chord.alt = modifiers.testFlag(Qt::AltModifier);
    return chord;
}

}  // namespace

bool ShortcutMatcher::isModifier(int vk) {
    return vk == kVkShift || vk == kVkControl || vk == kVkAlt || vk == kVkMeta;
}

ShortcutMatcher::ShortcutMatcher(const ShortcutMap* map) : m_map(map) {}

void ShortcutMatcher::addStrokeShortcut(const StrokeShortcut& shortcut) { m_strokes.append(shortcut); }

void ShortcutMatcher::setTextInputActive(bool active) {
    m_textInput = active;
    updateReady();
}

void ShortcutMatcher::setTimelineActive(bool active) {
    m_timelineActive = active;
    updateReady();
}

void ShortcutMatcher::setActionsSuppressed(bool suppressed) {
    m_suppressed = suppressed;
    if (suppressed) updateReady();
}

Qt::KeyboardModifiers ShortcutMatcher::trackedModifiers() const {
    Qt::KeyboardModifiers modifiers;
    if (m_keys.contains(kVkShift)) modifiers |= Qt::ShiftModifier;
    if (m_keys.contains(kVkControl)) modifiers |= Qt::ControlModifier;
    if (m_keys.contains(kVkAlt)) modifiers |= Qt::AltModifier;
    if (m_keys.contains(kVkMeta)) modifiers |= Qt::MetaModifier;
    return modifiers;
}

bool ShortcutMatcher::trySingleAction(int vk) {
    if (m_suppressed || !m_map) return false;
    // Модификаторы берём из собственного состояния, а не из события: если на Windows
    // потерялось отпускание Ctrl, событие `Z` придёт без флага, а комбинация — всё ещё
    // `Ctrl+Z`. Рассинхрон лечится `reinitializeFromPolledKeys()`.
    const KeyChord chord = chordFor(vk, trackedModifiers());
    const QString id = m_map->actionFor(chord, m_textInput, /*popupOpen=*/false, m_timelineActive);
    if (id.isEmpty()) return false;
    if (onAction) onAction(id);
    return true;
}

bool ShortcutMatcher::keyPressed(int vk, bool autoRepeat) {
    if (vk == 0) return false;
    if (autoRepeat) {
        // Действие по автоповтору не выполняется (у Krita авто-повтор идёт отдельным путём
        // и не включает саму клавишу в набор комбинации). Событие всё равно съедаем, если
        // клавиша вообще что-то значит, чтобы автоповтор не утёк в чужие обработчики.
        return m_keys.contains(vk) || (!m_suppressed && m_map && m_map->hasBindingForKey(vk));
    }
    bool consumed = false;
    if (!hasRunningStroke()) {
        consumed = trySingleAction(vk);
    }
    if (!m_keys.contains(vk)) m_keys.append(vk);
    updateReady();
    return consumed;
}

bool ShortcutMatcher::keyReleased(int vk) {
    if (vk == 0) return false;
    if (!m_keys.contains(vk)) return false;
    m_keys.removeAll(vk);
    updateReady();
    return true;
}

bool ShortcutMatcher::buttonPressed(Qt::MouseButton button) {
    if (!m_buttons.contains(button)) m_buttons.append(button);
    if (hasRunningStroke()) return false;
    if (m_readyId.isEmpty()) return false;
    m_runningId = m_readyId;
    if (onStrokeStart) onStrokeStart(m_runningId);
    return true;
}

bool ShortcutMatcher::buttonReleased(Qt::MouseButton button) {
    m_buttons.removeAll(button);
    if (!hasRunningStroke()) {
        updateReady();
        return false;
    }
    const QString finished = m_runningId;
    m_runningId.clear();
    if (onStrokeEnd) onStrokeEnd(finished);
    updateReady();
    return true;
}

void ShortcutMatcher::lostFocus() {
    // Krita: lostFocusEvent() → forceEndRunningShortcut() + forceDeactivateAllActions().
    // Нарисованное не откатываем: отпускание кнопки потерялось, но работа пользователя уже есть.
    if (hasRunningStroke()) {
        const QString finished = m_runningId;
        m_runningId.clear();
        if (onStrokeEnd) onStrokeEnd(finished);
    }
    m_keys.clear();
    m_buttons.clear();
    m_readyId.clear();
}

void ShortcutMatcher::reinitialize() {
    if (hasRunningStroke()) {
        const QString finished = m_runningId;
        m_runningId.clear();
        if (onStrokeEnd) onStrokeEnd(finished);
    }
    m_keys.clear();
    m_buttons.clear();
    m_readyId.clear();
}

void ShortcutMatcher::reinitializeButtons() {
    m_buttons.clear();
    updateReady();
}

bool ShortcutMatcher::reinitializeFromPolledKeys(const QVector<int>& pressedKeys) {
    bool changed = false;
    const QVector<int> ours = m_keys;
    for (int key : ours) {
        if (!pressedKeys.contains(key)) {
            changed = keyReleased(key) || changed;
        }
    }
    for (int key : pressedKeys) {
        if (key == 0 || m_keys.contains(key)) continue;
        keyPressed(key, /*autoRepeat=*/false);
        changed = true;
    }
    return changed;
}

bool ShortcutMatcher::modifiersInSync(Qt::KeyboardModifiers modifiers) const {
    const auto check = [this, modifiers](int vk, Qt::KeyboardModifier flag) {
        return m_keys.contains(vk) == modifiers.testFlag(flag);
    };
    return check(kVkShift, Qt::ShiftModifier) && check(kVkControl, Qt::ControlModifier) &&
           check(kVkAlt, Qt::AltModifier) && check(kVkMeta, Qt::MetaModifier);
}

bool ShortcutMatcher::reinitializeModifiers(Qt::KeyboardModifiers modifiers) {
    bool changed = false;
    const auto apply = [this, modifiers, &changed](int vk, Qt::KeyboardModifier flag) {
        const bool held = m_keys.contains(vk);
        const bool reported = modifiers.testFlag(flag);
        if (held == reported) return;
        if (reported) {
            m_keys.append(vk);
        } else {
            m_keys.removeAll(vk);
        }
        changed = true;
    };
    apply(kVkShift, Qt::ShiftModifier);
    apply(kVkControl, Qt::ControlModifier);
    apply(kVkAlt, Qt::AltModifier);
    apply(kVkMeta, Qt::MetaModifier);
    if (changed) updateReady();
    return changed;
}

void ShortcutMatcher::updateReady() {
    m_readyId.clear();
    if (m_suppressed || !m_runningId.isEmpty()) return;

    // У Krita Ready-состояние требует «только модификаторы + клавиша действия»: буква,
    // зажатая вместе с другой буквой, не должна включать долгое действие.
    bool onlyModifiersAndKey = true;
    for (int key : m_keys) {
        if (!isModifier(key)) {
            const bool isStrokeKey = std::any_of(m_strokes.begin(), m_strokes.end(),
                                                 [key](const StrokeShortcut& s) { return s.vk == key; });
            if (!isStrokeKey) {
                onlyModifiersAndKey = false;
                break;
            }
        }
    }
    if (!onlyModifiersAndKey) return;
    // Ввод в тексте глушит долгие действия целиком (у Krita — suppressAllKeyboardActions).
    if (m_textInput) return;

    const StrokeShortcut* best = nullptr;
    for (const auto& stroke : m_strokes) {
        if (stroke.vk != 0 && !m_keys.contains(stroke.vk)) continue;
        if (stroke.button != Qt::LeftButton && !m_buttons.contains(stroke.button)) continue;
        if (!best || stroke.priority > best->priority) best = &stroke;
    }
    if (best) m_readyId = best->id;
}

}  // namespace vt
