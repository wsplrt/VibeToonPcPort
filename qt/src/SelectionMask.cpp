// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "SelectionMask.h"

#include <QPainter>

#include <algorithm>

namespace vt {
namespace {
constexpr qint64 kMaxMaskPixels = 16LL * 1024 * 1024;
}

void SelectionMask::setCanvasBounds(const QRect& bounds) {
    m_canvasBounds = bounds;
}

QImage SelectionMask::shapeForRect(const QRect& rect) const {
    QRect clipped = rect.normalized();
    if (!m_canvasBounds.isEmpty()) clipped = clipped.intersected(m_canvasBounds);
    if (clipped.isEmpty() || qint64(clipped.width()) * clipped.height() > kMaxMaskPixels) return {};
    QImage shape(clipped.size(), QImage::Format_Grayscale8);
    shape.fill(255);
    return shape;
}

QImage SelectionMask::shapeForPolygon(const QPolygonF& polygon, QRect* bounds) const {
    if (polygon.size() < 3) return {};
    QRect clipped = polygon.boundingRect().toAlignedRect();
    if (!m_canvasBounds.isEmpty()) clipped = clipped.intersected(m_canvasBounds);
    if (clipped.isEmpty() || qint64(clipped.width()) * clipped.height() > kMaxMaskPixels) return {};
    QImage raster(clipped.size(), QImage::Format_ARGB32_Premultiplied);
    raster.fill(Qt::black);
    QPainter painter(&raster);
    painter.setRenderHint(QPainter::Antialiasing, true);
    painter.translate(-clipped.topLeft());
    painter.setPen(Qt::NoPen);
    painter.setBrush(Qt::white);
    painter.drawPolygon(polygon);
    painter.end();
    *bounds = clipped;
    return raster.convertToFormat(QImage::Format_Grayscale8);
}

void SelectionMask::setRect(const QRect& rect, SelectionCombineMode mode) {
    const QRect shapeBounds = (!m_canvasBounds.isEmpty() ? rect.normalized().intersected(m_canvasBounds) : rect.normalized());
    combine(shapeForRect(rect), shapeBounds, mode);
}

void SelectionMask::setPolygon(const QPolygonF& polygon, SelectionCombineMode mode) {
    QRect shapeBounds;
    QImage shape = shapeForPolygon(polygon, &shapeBounds);
    combine(shape, shapeBounds, mode);
}

void SelectionMask::combine(const QImage& shape, const QRect& shapeBounds, SelectionCombineMode mode) {
    m_outlineDirty = true;
    if (mode == SelectionCombineMode::Replace) {
        m_mask = shape;
        m_bounds = shape.isNull() ? QRect() : shapeBounds;
        trim();
        return;
    }
    if (shape.isNull()) return;
    if (mode == SelectionCombineMode::Subtract && m_mask.isNull()) return;

    const QRect resultBounds = mode == SelectionCombineMode::Add && !m_mask.isNull()
        ? m_bounds.united(shapeBounds) : (m_mask.isNull() ? shapeBounds : m_bounds);
    if (qint64(resultBounds.width()) * resultBounds.height() > kMaxMaskPixels) return;
    QImage result(resultBounds.size(), QImage::Format_Grayscale8);
    result.fill(0);
    for (int y = 0; y < result.height(); ++y) {
        auto* output = result.scanLine(y);
        const int canvasY = resultBounds.y() + y;
        for (int x = 0; x < result.width(); ++x) {
            const int canvasX = resultBounds.x() + x;
            const int oldValue = coverageAt(canvasX, canvasY);
            int shapeValue = 0;
            if (shapeBounds.contains(canvasX, canvasY))
                shapeValue = shape.constScanLine(canvasY - shapeBounds.y())[canvasX - shapeBounds.x()];
            output[x] = static_cast<uchar>(mode == SelectionCombineMode::Add
                ? qMax(oldValue, shapeValue)
                : (oldValue * (255 - shapeValue) + 127) / 255);
        }
    }
    m_mask = result;
    m_bounds = resultBounds;
    trim();
}

void SelectionMask::clear() {
    m_outlineDirty = true;
    m_outlineCache.clear();
    m_mask = QImage();
    m_bounds = QRect();
}

void SelectionMask::selectAll() {
    if (m_canvasBounds.isEmpty() ||
        qint64(m_canvasBounds.width()) * m_canvasBounds.height() > kMaxMaskPixels) return;
    m_outlineDirty = true;
    m_bounds = m_canvasBounds;
    m_mask = QImage(m_bounds.size(), QImage::Format_Grayscale8);
    m_mask.fill(255);
}

void SelectionMask::invert() {
    if (m_canvasBounds.isEmpty()) return;
    if (m_mask.isNull()) {
        selectAll();
        return;
    }
    if (qint64(m_canvasBounds.width()) * m_canvasBounds.height() > kMaxMaskPixels) return;
    m_outlineDirty = true;
    QImage inverted(m_canvasBounds.size(), QImage::Format_Grayscale8);
    inverted.fill(0);
    for (int y = 0; y < inverted.height(); ++y) {
        auto* output = inverted.scanLine(y);
        const int canvasY = m_canvasBounds.y() + y;
        for (int x = 0; x < inverted.width(); ++x)
            output[x] = static_cast<uchar>(255 - coverageAt(m_canvasBounds.x() + x, canvasY));
    }
    m_mask = inverted;
    m_bounds = m_canvasBounds;
    trim();
}

quint8 SelectionMask::coverageAt(int x, int y) const {
    if (m_mask.isNull() || !m_bounds.contains(x, y)) return 0;
    return m_mask.constScanLine(y - m_bounds.y())[x - m_bounds.x()];
}

QPoint SelectionMask::firstSelectedPoint() const {
    if (m_mask.isNull()) return {};
    for (int y = 0; y < m_mask.height(); ++y) {
        const auto* line = m_mask.constScanLine(y);
        for (int x = 0; x < m_mask.width(); ++x)
            if (line[x]) return m_bounds.topLeft() + QPoint(x, y);
    }
    return {};
}

QVector<QLineF> SelectionMask::boundarySegments() const {
    if (!m_outlineDirty) return m_outlineCache;
    QVector<QLineF> lines;
    if (m_mask.isNull()) { m_outlineCache.clear(); m_outlineDirty = false; return m_outlineCache; }
    for (int y = 0; y < m_mask.height(); ++y) {
        for (int x = 0; x < m_mask.width(); ++x) {
            if (!m_mask.constScanLine(y)[x]) continue;
            const qreal left = m_bounds.x() + x, top = m_bounds.y() + y;
            if (x == 0 || !m_mask.constScanLine(y)[x - 1]) lines.append(QLineF(left, top, left, top + 1));
            if (x + 1 == m_mask.width() || !m_mask.constScanLine(y)[x + 1]) lines.append(QLineF(left + 1, top, left + 1, top + 1));
            if (y == 0 || !m_mask.constScanLine(y - 1)[x]) lines.append(QLineF(left, top, left + 1, top));
            if (y + 1 == m_mask.height() || !m_mask.constScanLine(y + 1)[x]) lines.append(QLineF(left, top + 1, left + 1, top + 1));
        }
    }
    m_outlineCache = lines;
    m_outlineDirty = false;
    return m_outlineCache;
}

void SelectionMask::trim() {
    if (m_mask.isNull()) { m_bounds = QRect(); return; }
    int left = m_mask.width(), top = m_mask.height(), right = -1, bottom = -1;
    for (int y = 0; y < m_mask.height(); ++y) {
        const auto* line = m_mask.constScanLine(y);
        for (int x = 0; x < m_mask.width(); ++x) {
            if (!line[x]) continue;
            left = qMin(left, x); top = qMin(top, y); right = qMax(right, x); bottom = qMax(bottom, y);
        }
    }
    if (right < left) { clear(); return; }
    const QRect crop(left, top, right - left + 1, bottom - top + 1);
    m_mask = m_mask.copy(crop);
    m_bounds = QRect(m_bounds.topLeft() + crop.topLeft(), crop.size());
}

} // namespace vt
