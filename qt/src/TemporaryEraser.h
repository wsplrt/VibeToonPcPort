// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

class QWidget;

namespace vt {

/** Tracks momentary eraser sources without changing the selected tool or brush preset. */
class TemporaryEraserState {
public:
    /** Returns true only when the effective eraser state changed. */
    bool keyPress(bool autoRepeat, bool textInputActive);
    bool keyRelease(bool autoRepeat);
    bool tabletPointerIsEraser(bool isEraser);
    bool focusLost();

    bool active() const { return m_keyHeld || m_tabletEraser; }
    bool keyboardHeld() const { return m_keyHeld; }
    bool tabletActive() const { return m_tabletEraser; }

private:
    bool m_keyHeld = false;
    bool m_tabletEraser = false;
};

/** True when the focused widget (or one of its parents) is a text editor. */
bool isTextInputWidget(const QWidget* widget);

}  // namespace vt
