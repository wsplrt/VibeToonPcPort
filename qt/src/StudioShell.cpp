// SPDX-FileCopyrightText: 2026 VibeToon
// SPDX-License-Identifier: GPL-3.0-or-later
#include "StudioShell.h"

#include <QWidget>
#include <QMainWindow>
#include <QSettings>

namespace vt::shell {
void applyDarkStudioStyle(QWidget* root) {
    if (!root) return;
    root->setStyleSheet(QStringLiteral(
        "QMainWindow,QDockWidget,QWidget { background:#1e1e24; color:#e6e6ec; }"
        "QDockWidget::title { background:#292a33; padding:7px 10px; font-weight:600; min-height:20px; }"
        "QToolButton,QPushButton { background:#30313b; border:1px solid #41434f; border-radius:4px; padding:5px 8px; min-height:24px; }"
        "QToolButton:hover,QPushButton:hover { background:#3b3d49; }"
        "QToolButton:checked { background:#4c7187; border-color:#73b8d4; }"
        "QTreeWidget,QListWidget,QSlider,QTableWidget { background:#22232a; alternate-background-color:#292a32; }"
        "QHeaderView::section { background:#292a33; padding:5px; border:0; min-height:22px; }"
        "QStatusBar { background:#25262e; color:#b8bbc5; }"
        "QToolBar { spacing:3px; padding:2px 4px; border:0; min-height:28px; }"
        "QToolBar QLabel { padding:0 2px; color:#b8bbc5; }"
        "QToolBar QDoubleSpinBox,QToolBar QComboBox { min-height:20px; max-height:24px; padding:1px 3px; }"
        "QMenuBar { background:#25262e; } QMenuBar::item:selected { background:#3a3b46; }"
    ));
}

void saveWindowState(QMainWindow& window, QSettings& settings, int version) {
    settings.setValue(QStringLiteral("window/geometry"), window.saveGeometry());
    settings.setValue(QStringLiteral("window/state"), window.saveState(version));
}

bool restoreWindowState(QMainWindow& window, const QSettings& settings, int version) {
    bool restored = false;
    if (settings.contains(QStringLiteral("window/geometry")))
        restored = window.restoreGeometry(settings.value(QStringLiteral("window/geometry")).toByteArray()) || restored;
    if (settings.contains(QStringLiteral("window/state")))
        restored = window.restoreState(settings.value(QStringLiteral("window/state")).toByteArray(), version) || restored;
    return restored;
}
}
