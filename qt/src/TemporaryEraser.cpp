// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "TemporaryEraser.h"

#include <QAbstractSpinBox>
#include <QComboBox>
#include <QLineEdit>
#include <QPlainTextEdit>
#include <QTextEdit>
#include <QWidget>

namespace vt {

bool TemporaryEraserState::keyPress(bool autoRepeat, bool textInputActive) {
    if (autoRepeat || textInputActive) return false;
    const bool wasActive = active();
    m_keyHeld = true;
    return wasActive != active();
}

bool TemporaryEraserState::keyRelease(bool autoRepeat) {
    if (autoRepeat || !m_keyHeld) return false;
    const bool wasActive = active();
    m_keyHeld = false;
    return wasActive != active();
}

bool TemporaryEraserState::tabletPointerIsEraser(bool isEraser) {
    const bool wasActive = active();
    m_tabletEraser = isEraser;
    return wasActive != active();
}

bool TemporaryEraserState::focusLost() {
    const bool wasActive = active();
    m_keyHeld = false;
    m_tabletEraser = false;
    return wasActive != active();
}

bool isTextInputWidget(const QWidget* widget) {
    for (const QWidget* current = widget; current; current = current->parentWidget()) {
        if (qobject_cast<const QLineEdit*>(current) ||
            qobject_cast<const QAbstractSpinBox*>(current) ||
            qobject_cast<const QTextEdit*>(current) ||
            qobject_cast<const QPlainTextEdit*>(current)) {
            return true;
        }
        if (const auto* combo = qobject_cast<const QComboBox*>(current); combo && combo->isEditable()) {
            return true;
        }
    }
    return false;
}

}  // namespace vt
