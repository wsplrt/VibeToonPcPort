// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <QColor>
#include <QImage>
#include <QPoint>
#include <QRect>

namespace vt {

/** Non-recursive scanline bucket fill over a bounded ARGB32 cel image. */
class BucketFill {
public:
    /**
     * Fill the connected region containing seed. Tolerance compares the maximum absolute
     * RGBA-channel delta (0..255); positive grow dilates and negative grow erodes the mask.
     * The image is modified in place using source-over with the requested opacity.
     * Returns the changed image-space rectangle, or an empty rect when nothing changed.
     */
    static QRect apply(QImage& image, const QPoint& seed, const QColor& color,
                       int tolerance = 0, int grow = 0, qreal opacity = 1.0);
};

}  // namespace vt
