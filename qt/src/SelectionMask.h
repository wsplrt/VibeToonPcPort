// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <QImage>
#include <QLineF>
#include <QPoint>
#include <QPolygonF>
#include <QRect>
#include <QVector>

namespace vt {

enum class SelectionCombineMode { Replace, Add, Subtract };

/** Sparse, 8-bit canvas-space selection mask. Empty means unrestricted painting. */
class SelectionMask {
public:
    void setCanvasBounds(const QRect& bounds);
    QRect canvasBounds() const { return m_canvasBounds; }
    void setRect(const QRect& rect, SelectionCombineMode mode = SelectionCombineMode::Replace);
    void setPolygon(const QPolygonF& polygon, SelectionCombineMode mode = SelectionCombineMode::Replace);
    void clear();
    void selectAll();
    void invert();
    bool isEmpty() const { return m_mask.isNull(); }
    bool contains(int x, int y) const { return coverageAt(x, y) != 0; }
    quint8 coverageAt(int x, int y) const;
    QRect bounds() const { return m_mask.isNull() ? QRect() : m_bounds; }
    QPoint origin() const { return m_bounds.topLeft(); }
    const QImage& image() const { return m_mask; }
    QPoint firstSelectedPoint() const;
    QVector<QLineF> boundarySegments() const;

private:
    QImage shapeForRect(const QRect& rect) const;
    QImage shapeForPolygon(const QPolygonF& polygon, QRect* bounds) const;
    void combine(const QImage& shape, const QRect& shapeBounds, SelectionCombineMode mode);
    void trim();

    QRect m_canvasBounds;
    QRect m_bounds;
    QImage m_mask; // Format_Grayscale8, pixels cover [m_bounds.topLeft(), ...]
    mutable bool m_outlineDirty = true;
    mutable QVector<QLineF> m_outlineCache;
};

} // namespace vt
