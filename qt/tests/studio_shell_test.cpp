// SPDX-FileCopyrightText: 2026 VibeToon
// SPDX-License-Identifier: GPL-3.0-or-later
#include "StudioShell.h"

#include <QApplication>
#include <QDockWidget>
#include <QMainWindow>
#include <QSettings>
#include <QTemporaryDir>

#include <cstdio>

int main(int argc, char** argv) {
    QApplication app(argc, argv);
    QTemporaryDir directory;
    if (!directory.isValid()) return 1;
    QSettings stored(directory.filePath(QStringLiteral("studio.ini")), QSettings::IniFormat);

    QMainWindow source;
    source.resize(840, 620);
    auto* sourceDock = new QDockWidget(QStringLiteral("Layers"), &source);
    sourceDock->setObjectName(QStringLiteral("layersDock"));
    source.addDockWidget(Qt::LeftDockWidgetArea, sourceDock);
    sourceDock->hide();
    vt::shell::saveWindowState(source, stored, 7);
    stored.sync();

    QMainWindow restored;
    restored.resize(480, 360);
    auto* restoredDock = new QDockWidget(QStringLiteral("Layers"), &restored);
    restoredDock->setObjectName(QStringLiteral("layersDock"));
    restored.addDockWidget(Qt::RightDockWidgetArea, restoredDock);
    const bool didRestore = vt::shell::restoreWindowState(restored, stored, 7);
    const bool areaRestored = restored.dockWidgetArea(restoredDock) == Qt::LeftDockWidgetArea;
    const bool visibilityRestored = restoredDock->isHidden();

    if (!didRestore || !areaRestored || !visibilityRestored) {
        std::fprintf(stderr, "Studio shell layout restoration failed: restored=%d area=%d hidden=%d\n",
                     int(didRestore), int(areaRestored), int(visibilityRestored));
        return 1;
    }

    QMainWindow staleLayout;
    auto* staleDock = new QDockWidget(QStringLiteral("Layers"), &staleLayout);
    staleDock->setObjectName(QStringLiteral("layersDock"));
    staleLayout.addDockWidget(Qt::RightDockWidgetArea, staleDock);
    vt::shell::restoreWindowState(staleLayout, stored, 8); // New layout version rejects old dock state.
    if (staleLayout.dockWidgetArea(staleDock) != Qt::RightDockWidgetArea) {
        std::fprintf(stderr, "Studio shell stale layout version was unexpectedly applied\n");
        return 1;
    }
    std::puts("OK: Studio shell geometry and versioned dock layout restore");
    return 0;
}
