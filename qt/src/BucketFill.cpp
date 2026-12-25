// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "BucketFill.h"

#include <QPoint>
#include <QVector>

#include <algorithm>
#include <cmath>

namespace vt {
namespace {

constexpr qint64 kMaxFillPixels = 16LL * 1024 * 1024;

void morphMask(const QVector<quint8>& input, QVector<quint8>& output,
               int width, int height, int radius, bool dilate) {
    QVector<quint8> horizontal(input.size(), 0);
    const int diameter = radius * 2 + 1;
    for (int y = 0; y < height; ++y) {
        int count = 0;
        for (int x = 0; x <= radius && x < width; ++x) count += input[y * width + x] != 0;
        for (int x = 0; x < width; ++x) {
            horizontal[y * width + x] = dilate ? (count > 0) : (count == diameter);
            const int removeX = x - radius;
            const int addX = x + radius + 1;
            if (removeX >= 0) count -= input[y * width + removeX] != 0;
            if (addX < width) count += input[y * width + addX] != 0;
        }
    }
    output.resize(input.size());
    for (int x = 0; x < width; ++x) {
        int count = 0;
        for (int y = 0; y <= radius && y < height; ++y) count += horizontal[y * width + x] != 0;
        for (int y = 0; y < height; ++y) {
            output[y * width + x] = dilate ? (count > 0) : (count == diameter);
            const int removeY = y - radius;
            const int addY = y + radius + 1;
            if (removeY >= 0) count -= horizontal[removeY * width + x] != 0;
            if (addY < height) count += horizontal[addY * width + x] != 0;
        }
    }
}

bool withinTolerance(QRgb pixel, QRgb target, int tolerance) {
    return qAbs(qRed(pixel) - qRed(target)) <= tolerance &&
           qAbs(qGreen(pixel) - qGreen(target)) <= tolerance &&
           qAbs(qBlue(pixel) - qBlue(target)) <= tolerance &&
           qAbs(qAlpha(pixel) - qAlpha(target)) <= tolerance;
}

QRgb sourceOver(QRgb destination, const QColor& source, int sourceAlpha) {
    const int destinationAlpha = qAlpha(destination);
    const int inverse = 255 - sourceAlpha;
    const int outAlpha = sourceAlpha + (destinationAlpha * inverse + 127) / 255;
    if (outAlpha <= 0) return qRgba(0, 0, 0, 0);
    const auto channel = [sourceAlpha, inverse, destinationAlpha, outAlpha](int src, int dst) {
        const int premultiplied = src * sourceAlpha + (dst * destinationAlpha * inverse + 127) / 255;
        return qBound(0, (premultiplied + outAlpha / 2) / outAlpha, 255);
    };
    return qRgba(channel(source.red(), qRed(destination)),
                  channel(source.green(), qGreen(destination)),
                  channel(source.blue(), qBlue(destination)), outAlpha);
}

}  // namespace

QRect BucketFill::apply(QImage& image, const QPoint& seed, const QColor& color,
                        int tolerance, int grow, qreal opacity,
                        const QImage* selectionMask, const QPoint& selectionOffset) {
    if (image.isNull() || image.format() != QImage::Format_ARGB32 || !image.rect().contains(seed) || !color.isValid())
        return {};
    const qint64 area = qint64(image.width()) * image.height();
    if (area <= 0 || area > kMaxFillPixels) return {};
    tolerance = qBound(0, tolerance, 255);
    grow = qBound(-64, grow, 64);
    if (!std::isfinite(opacity)) return {};
    opacity = qBound<qreal>(0.0, opacity, 1.0);
    const int sourceAlpha = qBound(0, qRound(color.alpha() * opacity), 255);
    if (sourceAlpha == 0) return {};

    const int width = image.width(), height = image.height();
    const auto selectionCoverage = [selectionMask, selectionOffset](int x, int y) -> int {
        if (!selectionMask || selectionMask->isNull()) return 255;
        const int maskX = x + selectionOffset.x();
        const int maskY = y + selectionOffset.y();
        if (maskX < 0 || maskY < 0 || maskX >= selectionMask->width() || maskY >= selectionMask->height()) return 0;
        if (selectionMask->format() == QImage::Format_Grayscale8)
            return selectionMask->constScanLine(maskY)[maskX];
        return qAlpha(selectionMask->pixel(maskX, maskY));
    };
    if (selectionCoverage(seed.x(), seed.y()) == 0) return {};
    const QRgb target = image.pixel(seed);
    QVector<quint8> selected(int(area), 0);
    QVector<QPoint> pending;
    pending.append(seed);
    while (!pending.isEmpty()) {
        const QPoint point = pending.takeLast();
        const int y = point.y();
        int x = point.x();
        const int row = y * width;
        if (selected[row + x] || selectionCoverage(x, y) == 0 ||
            !withinTolerance(image.pixel(x, y), target, tolerance)) continue;
        int left = x;
        while (left > 0 && !selected[row + left - 1] && selectionCoverage(left - 1, y) > 0 &&
               withinTolerance(image.pixel(left - 1, y), target, tolerance)) --left;
        int right = x;
        while (right + 1 < width && !selected[row + right + 1] && selectionCoverage(right + 1, y) > 0 &&
               withinTolerance(image.pixel(right + 1, y), target, tolerance)) ++right;
        for (int fillX = left; fillX <= right; ++fillX) selected[row + fillX] = 1;
        for (int neighborY : {y - 1, y + 1}) {
            if (neighborY < 0 || neighborY >= height) continue;
            const int neighborRow = neighborY * width;
            bool inRun = false;
            for (int scanX = left; scanX <= right; ++scanX) {
                const bool matches = !selected[neighborRow + scanX] && selectionCoverage(scanX, neighborY) > 0 &&
                    withinTolerance(image.pixel(scanX, neighborY), target, tolerance);
                if (matches && !inRun) pending.append(QPoint(scanX, neighborY));
                inRun = matches;
            }
        }
    }

    if (grow != 0) {
        QVector<quint8> morphed;
        morphMask(selected, morphed, width, height, qAbs(grow), grow > 0);
        selected.swap(morphed);
    }

    int minX = width, minY = height, maxX = -1, maxY = -1;
    for (int y = 0; y < height; ++y) {
        auto* line = reinterpret_cast<QRgb*>(image.scanLine(y));
        for (int x = 0; x < width; ++x) {
            if (!selected[y * width + x]) continue;
            const int coverage = selectionCoverage(x, y);
            if (coverage == 0) continue;
            const QRgb result = sourceOver(line[x], color, (sourceAlpha * coverage + 127) / 255);
            if (result == line[x]) continue;
            line[x] = result;
            minX = qMin(minX, x); minY = qMin(minY, y);
            maxX = qMax(maxX, x); maxY = qMax(maxY, y);
        }
    }
    return maxX < minX ? QRect() : QRect(QPoint(minX, minY), QPoint(maxX, maxY));
}

}  // namespace vt
