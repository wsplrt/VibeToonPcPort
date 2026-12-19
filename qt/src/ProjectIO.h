// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <QColor>
#include <QString>

#include "BrushPreset.h"
#include "LayerStack.h"
#include "TimelineModel.h"

namespace vt {

/** Native Qt project serialization and frame export helpers (custom VibeToon code). */
class ProjectIO {
public:
    static bool saveProject(const QString& path, const LayerStack& layers,
                            const TimelineModel& timeline, const OnionSkinSettings& onion,
                            QString* error = nullptr, const BrushPreset* brushPreset = nullptr,
                            const QColor* paintColor = nullptr);
    static bool loadProject(const QString& path, LayerStack& layers, TimelineModel& timeline,
                            OnionSkinSettings& onion, int* activeLayerId = nullptr,
                            QString* error = nullptr, BrushPreset* brushPreset = nullptr,
                            QColor* paintColor = nullptr);
    static bool exportPngSequence(const QString& directory, const LayerStack& layers,
                                  const TimelineModel& timeline, QString* error = nullptr);
    /** Store each rendered frame as an uncompressed PNG entry in a standard ZIP archive. */
    static bool exportPngZip(const QString& path, const LayerStack& layers,
                             const TimelineModel& timeline, QString* error = nullptr);
    /** Uses an installed ffmpeg executable; reports a diagnostic if none is available. */
    static bool exportEncoded(const QString& path, const LayerStack& layers,
                              const TimelineModel& timeline, int framesPerSecond = 12,
                              QString* error = nullptr);
};

} // namespace vt
