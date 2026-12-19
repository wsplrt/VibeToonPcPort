// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <QString>

#include "LayerStack.h"
#include "TimelineModel.h"

namespace vt {

/** Native Qt project serialization and frame export helpers (custom VibeToon code). */
class ProjectIO {
public:
    static bool saveProject(const QString& path, const LayerStack& layers,
                            const TimelineModel& timeline, const OnionSkinSettings& onion,
                            QString* error = nullptr);
    static bool loadProject(const QString& path, LayerStack& layers, TimelineModel& timeline,
                            OnionSkinSettings& onion, int* activeLayerId = nullptr,
                            QString* error = nullptr);
    static bool exportPngSequence(const QString& directory, const LayerStack& layers,
                                  const TimelineModel& timeline, QString* error = nullptr);
    /** Uses an installed ffmpeg executable; reports a diagnostic if none is available. */
    static bool exportEncoded(const QString& path, const LayerStack& layers,
                              const TimelineModel& timeline, int framesPerSecond = 12,
                              QString* error = nullptr);
};

} // namespace vt
