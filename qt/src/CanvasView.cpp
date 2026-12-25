// НАШ файл (не из Krita). Масштаб/панорама холста — см. CanvasView.h.
#include "CanvasView.h"

#include <QtMath>

#include <cmath>

namespace vt {

void CanvasView::setViewportSize(const QSize& size) {
    m_viewport = size;
}

void CanvasView::setZoom(qreal zoom) {
    const qreal clamped = qBound(kMinZoom, zoom, kMaxZoom);
    if (qFuzzyCompare(clamped, m_zoom)) return;
    // Точка канвы в центре вьюпорта остаётся на месте — как при выборе «100 %» в Krita.
    const QPointF center(m_viewport.width() / 2.0, m_viewport.height() / 2.0);
    const QPointF canvasCenter = screenToCanvas(center);
    m_zoom = clamped;
    m_pan = center - canvasCenter * m_zoom;
}

void CanvasView::zoomAt(const QPointF& screenAnchor, qreal factor) {
    if (factor <= 0.0) return;
    const QPointF canvasAnchor = screenToCanvas(screenAnchor);
    m_zoom = qBound(kMinZoom, m_zoom * factor, kMaxZoom);
    // Экранная точка под курсором должна показывать ту же точку канвы.
    m_pan = screenAnchor - canvasAnchor * m_zoom;
}

bool CanvasView::zoomStep(const QPointF& screenAnchor, int steps) {
    if (steps == 0) return false;
    const qreal factor = std::pow(1.25, steps);
    const qreal before = m_zoom;
    zoomAt(screenAnchor, factor);
    return !qFuzzyCompare(before, m_zoom);
}

void CanvasView::setPan(const QPointF& pan) {
    m_pan = pan;
}

void CanvasView::panBy(const QPointF& delta) {
    m_pan += delta;
}

QPointF CanvasView::canvasToScreen(const QPointF& canvasPoint) const {
    return canvasPoint * m_zoom + m_pan;
}

QPointF CanvasView::screenToCanvas(const QPointF& screenPoint) const {
    return (screenPoint - m_pan) / m_zoom;
}

QRectF CanvasView::canvasRectOnScreen(const QRectF& canvasRect) const {
    const QPointF topLeft = canvasToScreen(canvasRect.topLeft());
    return QRectF(topLeft, canvasRect.size() * m_zoom);
}

QRect CanvasView::screenRectForCanvasRect(const QRect& canvasRect) const {
    // Немного расширяем: границы оттиска попадают между пикселями экрана.
    return canvasRectOnScreen(QRectF(canvasRect)).toAlignedRect().adjusted(-2, -2, 2, 2);
}

QRect CanvasView::visibleScreenRectForCanvasRect(const QRect& canvasRect) const {
    return screenRectForCanvasRect(canvasRect).intersected(QRect(QPoint(0, 0), m_viewport));
}

QRect CanvasView::visibleCanvasRect() const {
    // QRect(topLeft, bottomRight) в Qt включает оба угла, поэтому размер считаем явно:
    // иначе видимая область «толстеет» на 1 пиксель и в кадр попадает лишняя строка.
    const QPointF topLeft = screenToCanvas(QPointF(0.0, 0.0));
    const QPointF bottomRight = screenToCanvas(QPointF(m_viewport.width(), m_viewport.height()));
    const int x0 = qFloor(topLeft.x());
    const int y0 = qFloor(topLeft.y());
    const int x1 = qCeil(bottomRight.x());
    const int y1 = qCeil(bottomRight.y());
    return QRect(x0, y0, qMax(0, x1 - x0), qMax(0, y1 - y0));
}

bool CanvasView::isIdentity() const {
    return qFuzzyCompare(m_zoom, 1.0) && m_pan.isNull();
}

void CanvasView::reset() {
    m_zoom = 1.0;
    m_pan = QPointF(0.0, 0.0);
}

void CanvasView::centerOn(const QRect& canvasRect) {
    if (canvasRect.isEmpty()) return;
    m_pan = QPointF(m_viewport.width() / 2.0 - canvasRect.center().x() * m_zoom,
                    m_viewport.height() / 2.0 - canvasRect.center().y() * m_zoom);
}

QTransform CanvasView::canvasToScreenTransform() const {
    QTransform transform;
    transform.translate(m_pan.x(), m_pan.y());
    transform.scale(m_zoom, m_zoom);
    return transform;
}

}  // namespace vt
