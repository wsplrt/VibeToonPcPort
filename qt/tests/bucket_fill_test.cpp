// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "BucketFill.h"

#include <QCoreApplication>
#include <cstdio>

namespace {
int failures = 0;
void check(bool condition, const char* message) {
    if (!condition) { std::printf("FAIL: %s\n", message); ++failures; }
}
}

int main(int argc, char** argv) {
    QCoreApplication app(argc, argv);
    QImage image(18, 18, QImage::Format_ARGB32);
    image.fill(Qt::white);
    for (int p = 3; p <= 14; ++p) {
        image.setPixelColor(p, 3, Qt::black); image.setPixelColor(p, 14, Qt::black);
        image.setPixelColor(3, p, Qt::black); image.setPixelColor(14, p, Qt::black);
    }
    check(!vt::BucketFill::apply(image, QPoint(5, 5), QColor(220, 30, 40)).isEmpty(),
          "flood-fill completes inside a closed contour");
    check(image.pixelColor(5, 5).red() > 200 && image.pixelColor(1, 1) == QColor(Qt::white),
          "closed contour isolates fill from exterior");
    check(vt::BucketFill::apply(image, QPoint(-1, 5), Qt::red).isEmpty(),
          "out-of-bounds seed is a safe no-op");
    check(vt::BucketFill::apply(image, QPoint(5, 5), QColor(220, 30, 40)).isEmpty(),
          "same-color fill is a no-op");

    QImage masked(8, 2, QImage::Format_ARGB32);
    masked.fill(Qt::white);
    QImage clip(3, 2, QImage::Format_Grayscale8); clip.fill(255);
    check(!vt::BucketFill::apply(masked, QPoint(1, 0), Qt::red, 0, 0, 1.0, &clip, QPoint(-1, 0)).isEmpty(),
          "selection-constrained fill succeeds from a selected seed");
    check(masked.pixelColor(3, 0).red() > 200 && masked.pixelColor(4, 0) == QColor(Qt::white),
          "bucket fill cannot cross the selection mask boundary");
    check(vt::BucketFill::apply(masked, QPoint(4, 0), Qt::blue, 0, 0, 1.0, &clip, QPoint(-1, 0)).isEmpty(),
          "bucket fill rejects a seed outside the active selection");

    QImage tolerance(3, 1, QImage::Format_ARGB32);
    tolerance.setPixelColor(0, 0, QColor(0, 0, 0));
    tolerance.setPixelColor(1, 0, QColor(12, 12, 12));
    tolerance.setPixelColor(2, 0, QColor(30, 30, 30));
    vt::BucketFill::apply(tolerance, QPoint(0, 0), Qt::red, 0);
    check(tolerance.pixelColor(1, 0).red() == 12, "zero tolerance does not leak into a neighboring tone");
    vt::BucketFill::apply(tolerance, QPoint(1, 0), Qt::blue, 12);
    check(tolerance.pixelColor(1, 0).blue() > 200 && tolerance.pixelColor(2, 0).red() == 30,
          "tolerance includes only colors within channel delta");

    QImage dilation(5, 3, QImage::Format_ARGB32);
    dilation.fill(Qt::black);
    for (int y = 0; y < dilation.height(); ++y) {
        dilation.setPixelColor(1, y, Qt::white); dilation.setPixelColor(2, y, Qt::white);
    }
    vt::BucketFill::apply(dilation, QPoint(1, 1), Qt::green, 0, 1, 0.5);
    check(dilation.pixelColor(3, 1).green() > 0 && dilation.pixelColor(4, 1) == QColor(Qt::black),
          "positive grow dilates the region by one pixel");
    check(dilation.pixelColor(1, 1).alpha() == 255,
          "fill opacity blends into existing pixels without changing opaque alpha");

    QImage erosion(6, 3, QImage::Format_ARGB32);
    erosion.fill(Qt::black);
    for (int y = 0; y < erosion.height(); ++y)
        for (int x = 1; x <= 4; ++x) erosion.setPixelColor(x, y, Qt::white);
    vt::BucketFill::apply(erosion, QPoint(2, 1), Qt::yellow, 0, -1);
    check(erosion.pixelColor(1, 1) == QColor(Qt::white) && erosion.pixelColor(2, 1).green() > 200,
          "negative grow erodes the fill mask at its boundary");

    QImage large(4097, 4096, QImage::Format_ARGB32);
    check(!large.isNull(), "guard test image allocated");
    large.fill(Qt::transparent);
    check(vt::BucketFill::apply(large, QPoint(0, 0), Qt::red).isEmpty(),
          "large fill guard rejects pathological allocation before traversal");

    if (!failures) std::puts("OK: BucketFill — contour, tolerance, grow/shrink, opacity and boundaries");
    return failures ? 1 : 0;
}
