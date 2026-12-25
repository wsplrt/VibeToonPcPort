// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <QPair>
#include <QPointF>
#include <QSizeF>

#include <algorithm>
#include <cmath>

namespace vt {

enum class ColorPickerDragMode { Hue, SaturationValue };

inline constexpr qreal HUE_RING_WIDTH_FRACTION = 0.15;
inline constexpr qreal SV_SQUARE_FRACTION = 0.54;

// The square takes precedence at its corners, where the corner radius can overlap the hue ring.
inline ColorPickerDragMode colorPickerDragMode(const QPointF& point, const QSizeF& size) {
    const qreal cx = size.width() / 2.0;
    const qreal cy = size.height() / 2.0;
    const qreal half = std::min(size.width(), size.height()) / 2.0 * SV_SQUARE_FRACTION;
    const bool inside = point.x() >= cx - half && point.x() <= cx + half
        && point.y() >= cy - half && point.y() <= cy + half;
    return inside ? ColorPickerDragMode::SaturationValue : ColorPickerDragMode::Hue;
}

// Hue starts at 3 o'clock and advances clockwise, matching Compose's HSV picker.
inline qreal hueForPoint(const QPointF& point, const QSizeF& size) {
    const qreal cx = size.width() / 2.0;
    const qreal cy = size.height() / 2.0;
    constexpr qreal pi = 3.14159265358979323846;
    const qreal degrees = std::atan2(point.y() - cy, point.x() - cx) * 180.0 / pi;
    return std::fmod(std::fmod(degrees, 360.0) + 360.0, 360.0);
}

// Saturation increases left-to-right; value decreases top-to-bottom; both clamp during drags.
inline QPair<qreal, qreal> saturationValueForPoint(const QPointF& point, const QSizeF& size) {
    const qreal cx = size.width() / 2.0;
    const qreal cy = size.height() / 2.0;
    const qreal half = std::min(size.width(), size.height()) / 2.0 * SV_SQUARE_FRACTION;
    const qreal saturation = std::clamp((point.x() - (cx - half)) / (2.0 * half), 0.0, 1.0);
    const qreal value = std::clamp(1.0 - (point.y() - (cy - half)) / (2.0 * half), 0.0, 1.0);
    return {saturation, value};
}

} // namespace vt
