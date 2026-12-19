// НАШ файл (не из Krita).
// SPDX-FileCopyrightText: 2026 VibeToon
// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <QString>
#include <cstddef>
#include <functional>
#include <memory>
#include <vector>

namespace vt {

/** Небольшой стек команд с семантикой KUndo2QStack: команды уже выполнены при push(). */
class UndoStack {
public:
    struct Command {
        QString text;
        std::function<void()> undo;
        std::function<void()> redo;
        std::function<void()> discard;
    };

    UndoStack() = default;
    ~UndoStack();
    UndoStack(const UndoStack&) = delete;
    UndoStack& operator=(const UndoStack&) = delete;

    void pushExecuted(Command command);
    void beginMacro(const QString& text);
    bool endMacro();
    bool undo();
    bool redo();
    /** Discard redo commands and release their mementos without touching undo history. */
    void clearRedo();
    void clear();

    bool canUndo() const { return m_index > 0; }
    bool canRedo() const { return m_index < m_commands.size(); }
    int count() const { return int(m_commands.size()); }
    int index() const { return int(m_index); }
    QString undoText() const;
    QString redoText() const;

private:
    struct Entry {
        QString text;
        std::function<void()> undo;
        std::function<void()> redo;
        std::function<void()> discard;
        std::vector<Entry> children;
    };
    static void invokeUndo(Entry& entry);
    static void invokeRedo(Entry& entry);
    static void dispose(Entry& entry);
    void append(Entry entry);

    std::vector<Entry> m_commands;
    std::vector<Entry> m_macros;
    std::size_t m_index = 0;
};

} // namespace vt
