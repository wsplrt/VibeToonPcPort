// SPDX-FileCopyrightText: 2026 VibeToon
// SPDX-License-Identifier: GPL-3.0-or-later
#include "StudioShell.h"

#include <QWidget>
#include <QMainWindow>
#include <QSettings>

namespace vt::shell {
void applyDarkStudioStyle(QWidget* root) {
    if (!root) return;
    // The application-level stylesheet is loaded from the Compose Studio QSS resource.
    // Avoid a second, QWidget-scoped theme here: it would mask the shared palette.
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
