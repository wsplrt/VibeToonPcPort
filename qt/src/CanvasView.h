// НАШ файл (не из Krita).
//
// Масштаб и панорама холста Qt-порта: чистая математика «канва → экран», без GUI.
// В Krita это делает `KisCoordinatesConverter` + `KisCanvas2` (зум, поворот, зеркала,
// dpi), но он тянет весь слой UI. Здесь — только то, что нужно нашему холсту:
// равномерный зум, сдвиг панорамы и перевод прямоугольников/точек между системами.
//
// Почему отдельный класс, а не поля виджета: так отображение можно проверить в ctest
// без создания окон (тест `KritaCanvasPipeline`), а `CanvasHostWidget` остаётся тонким.
#pragma once

#include <QPointF>
#include <QRect>
#include <QRectF>
#include <QSize>
#include <QTransform>

namespace vt {

class CanvasView {
public:
    static constexpr qreal kMinZoom = 0.05;
    static constexpr qreal kMaxZoom = 32.0;

    /** Размер видимой области (обычно размер виджета холста). */
    void setViewportSize(const QSize& size);
    QSize viewportSize() const { return m_viewport; }

    qreal zoom() const { return m_zoom; }
    /** Установить зум, сохранив точку холста в центре вьюпорта (как «100 %» в Krita). */
    void setZoom(qreal zoom);
    /** Изменить зум, удержав точку канвы под экранной точкой `screenAnchor`. */
    void zoomAt(const QPointF& screenAnchor, qreal factor);
    /** Зум колесом: factor = 1.25^(шаги); точка под курсором не «убегает». */
    bool zoomStep(const QPointF& screenAnchor, int steps);

    QPointF pan() const { return m_pan; }
    void setPan(const QPointF& pan);
    void panBy(const QPointF& delta);

    /** Точка канвы → точка экрана и обратно. */
    QPointF canvasToScreen(const QPointF& canvasPoint) const;
    QPointF screenToCanvas(const QPointF& screenPoint) const;

    /** Прямоугольник канвы → прямоугольник экрана (для `QPainter::drawImage`). */
    QRectF canvasRectOnScreen(const QRectF& canvasRect) const;
    /** То же для целых пикселей канвы — область `update()` после оттиска. */
    QRect screenRectForCanvasRect(const QRect& canvasRect) const;
    /** Dirty canvas bounds clipped to the current viewport; empty means no visible work. */
    QRect visibleScreenRectForCanvasRect(const QRect& canvasRect) const;

    /** Какой прямоугольник канвы виден целиком/частично: его и рендерит холст. */
    QRect visibleCanvasRect() const;

    /** По умолчанию (зум 1, без сдвига) — весь холст в левом верхнем углу вьюпорта. */
    bool isIdentity() const;

    /** Сбросить вид: зум 1, панорама 0 (пункт меню «Сбросить вид»). */
    void reset();

    /** Центрировать заданный прямоугольник канвы во вьюпорте. */
    void centerOn(const QRect& canvasRect);

    /** Матрица для `QPainter` (для отладочных наложений в экранных координатах). */
    QTransform canvasToScreenTransform() const;

private:
    QSize m_viewport{800, 600};
    qreal m_zoom = 1.0;
    QPointF m_pan{0.0, 0.0};
};

}  // namespace vt
