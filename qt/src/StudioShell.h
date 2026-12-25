// SPDX-FileCopyrightText: 2026 VibeToon
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

class QWidget;
class QMainWindow;
class QSettings;

namespace vt::shell {
/** Apply the Studio's compact dark palette and stable control metrics. */
void applyDarkStudioStyle(QWidget* root);
void saveWindowState(QMainWindow& window, QSettings& settings, int version = 1);
bool restoreWindowState(QMainWindow& window, const QSettings& settings, int version = 1);
}
