// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "StudioColorMath.h"

#include <cmath>
#include <cstdlib>
#include <iostream>

namespace {
void check(bool condition, const char* message) {
    if (!condition) { std::cerr << "FAIL: " << message << '\n'; std::exit(1); }
}
void near(qreal actual, qreal expected, const char* message) {
    check(std::abs(actual - expected) < 0.02, message);
}
}

int main() {
    const QSizeF size(156, 156);
    check(vt::colorPickerDragMode(QPointF(78, 78), size) == vt::ColorPickerDragMode::SaturationValue,
          "center of SV square edits saturation/value");
    check(vt::colorPickerDragMode(QPointF(120.1, 120.1), size) == vt::ColorPickerDragMode::SaturationValue,
          "SV square corners take precedence over the hue ring");
    check(vt::colorPickerDragMode(QPointF(78, 5), size) == vt::ColorPickerDragMode::Hue,
          "outer ring edits hue");

    near(vt::hueForPoint(QPointF(156, 78), size), 0, "right edge is red hue zero");
    near(vt::hueForPoint(QPointF(78, 156), size), 90, "bottom edge maps clockwise to hue 90");
    near(vt::hueForPoint(QPointF(0, 78), size), 180, "left edge maps to hue 180");
    near(vt::hueForPoint(QPointF(78, 0), size), 270, "top edge maps to hue 270");

    const auto left = vt::saturationValueForPoint(QPointF(35.88, 78), size);
    near(left.first, 0, "left square edge has zero saturation");
    near(left.second, 0.5, "vertical center has half value");
    const auto topRight = vt::saturationValueForPoint(QPointF(120.12, 35.88), size);
    near(topRight.first, 1, "right square edge has full saturation");
    near(topRight.second, 1, "top square edge has full value");
    const auto outside = vt::saturationValueForPoint(QPointF(-500, 900), size);
    near(outside.first, 0, "drag outside square clamps saturation");
    near(outside.second, 0, "drag outside square clamps value");
    std::cout << "StudioColorMath test passed\n";
    return 0;
}
