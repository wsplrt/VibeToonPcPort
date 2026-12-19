// НАШ файл (не из Krita).
// SPDX-FileCopyrightText: 2026 VibeToon
// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "UndoStack.h"

namespace vt {

UndoStack::~UndoStack() { clear(); }

void UndoStack::dispose(Entry& entry) {
    for (Entry& child : entry.children) dispose(child);
    if (entry.discard) entry.discard();
}

void UndoStack::invokeUndo(Entry& entry) {
    if (!entry.children.empty()) {
        for (auto it = entry.children.rbegin(); it != entry.children.rend(); ++it) invokeUndo(*it);
    } else if (entry.undo) entry.undo();
}

void UndoStack::invokeRedo(Entry& entry) {
    if (!entry.children.empty()) {
        for (Entry& child : entry.children) invokeRedo(child);
    } else if (entry.redo) entry.redo();
}

void UndoStack::append(Entry entry) {
    while (m_commands.size() > m_index) {
        dispose(m_commands.back());
        m_commands.pop_back();
    }
    if (!m_macros.empty()) m_macros.back().children.push_back(std::move(entry));
    else {
        m_commands.push_back(std::move(entry));
        m_index = m_commands.size();
    }
}

void UndoStack::pushExecuted(Command command) {
    Entry entry{std::move(command.text), std::move(command.undo), std::move(command.redo),
                std::move(command.discard), {}};
    append(std::move(entry));
}

void UndoStack::beginMacro(const QString& text) {
    m_macros.push_back(Entry{text, {}, {}, {}, {}});
}

bool UndoStack::endMacro() {
    if (m_macros.empty()) return false;
    Entry macro = std::move(m_macros.back());
    m_macros.pop_back();
    if (macro.children.empty()) return false;
    append(std::move(macro));
    return true;
}

bool UndoStack::undo() {
    if (!m_macros.empty() || !canUndo()) return false;
    invokeUndo(m_commands[--m_index]);
    return true;
}

bool UndoStack::redo() {
    if (!m_macros.empty() || !canRedo()) return false;
    invokeRedo(m_commands[m_index++]);
    return true;
}

void UndoStack::clearRedo() {
    if (!m_macros.empty()) return;
    while (m_commands.size() > m_index) {
        dispose(m_commands.back());
        m_commands.pop_back();
    }
}

void UndoStack::clear() {
    for (Entry& entry : m_commands) dispose(entry);
    for (Entry& entry : m_macros) dispose(entry);
    m_commands.clear();
    m_macros.clear();
    m_index = 0;
}

QString UndoStack::undoText() const {
    return canUndo() ? m_commands[m_index - 1].text : QString();
}
QString UndoStack::redoText() const {
    return canRedo() ? m_commands[m_index].text : QString();
}

} // namespace vt
