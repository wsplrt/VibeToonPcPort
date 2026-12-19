// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "CanvasHostWidget.h"

#include <QKeyEvent>
#include <QMouseEvent>
#include <QPainter>
#include <QPen>
#include <QResizeEvent>
#include <QTimer>
#include <QWheelEvent>

#include <QtMath>

CanvasHostWidget::CanvasHostWidget(QWidget* parent)
    : QWidget(parent) {
    // Нативная поверхность: Блок 3 отдаст winId() в DXGI как HWND для дочернего swap chain.
    setAttribute(Qt::WA_NativeWindow, true);
    setAttribute(Qt::WA_OpaquePaintEvent, true);
    setAttribute(Qt::WA_NoSystemBackground, true);
    setMinimumSize(320, 200);
    setFocusPolicy(Qt::StrongFocus);
#ifdef _WIN32
    m_dxgiCanvas = new vt::DxgiCanvasWidget(this);
    m_dxgiCanvas->setGeometry(rect());
#endif
    m_lastResize.start();
    m_view.setViewportSize(size());
}

void CanvasHostWidget::requestFullFrame() {
    // Во время жеста перемещения/ресайза полный кадр не считаем: Windows крутит модальный
    // цикл, кадр всё равно не успеет — вместо этого повторно выводим готовый.
    if (m_gestureActive) {
        presentCached();
        return;
    }
    update();
}

void CanvasHostWidget::presentCached() {
    // В Блоке 3: Present() последнего back buffer без пересборки сцены.
    repaint();
}

void CanvasHostWidget::setBrushPreset(const vt::BrushPreset& preset) {
    // Пресет применяется сразу: шаг и тайминг пересчитывает vt::BrushPreset родными функциями
    // Krita, движок (KisDistanceInformation) получает новые KisSpacingInformation/KisTimingInformation.
    m_pipeline.setBrushPreset(preset);
    refreshSpeedStatus(false);
    update();
}

void CanvasHostWidget::setStatusText(const QString& text) {
    if (m_status == text) return;
    m_status = text;
    update();
}

void CanvasHostWidget::setSelectionRect(const QRectF& canvasRect) {
    m_selectionRect = canvasRect.normalized();
    update();
}

void CanvasHostWidget::onGestureChanged(bool active) {
    if (m_gestureActive == active) return;
    m_gestureActive = active;
    emit gestureChanged(active);
    if (active) presentCached();
    if (!active) {
        // Жест закончился: размер фиксируем сразу, полный кадр — следующим шагом.
        if (m_pendingWidth > 0 && m_pendingHeight > 0) {
            emit settledSizeChanged(m_pendingWidth, m_pendingHeight);
        }
        requestFullFrame();
    }
}

void CanvasHostWidget::onClientResized(int width, int height) {
    m_pendingWidth = width;
    m_pendingHeight = height;
    m_lastResize.restart();
    if (m_gestureActive) return;  // во время жеста размеры не фиксируем
    if (m_settlePending) return;
    m_settlePending = true;
    // Тот же дебаунс, что в Kotlin-версии: буферы трогаем только после 120 мс покоя.
    QTimer::singleShot(kSettleMillis, this, [this] {
        m_settlePending = false;
        if (m_gestureActive || m_lastResize.elapsed() < kSettleMillis) return;
        if (m_pendingWidth > 0 && m_pendingHeight > 0) {
            emit settledSizeChanged(m_pendingWidth, m_pendingHeight);
        }
        requestFullFrame();
    });
}

// --- ввод: экранные координаты виджета → координаты холста ---------------------------

void CanvasHostWidget::beginStrokeAt(const QPointF& screenPos) {
    beginStrokeAt(screenPos, 1.0);
}

void CanvasHostWidget::beginStrokeAt(const QPointF& screenPos, qreal pressure) {
    // Экранная точка переводится в канву по текущему зуму/панораме: штрих попадает
    // в то место холста, которое видит пользователь.
    const QPointF canvasPos = m_view.screenToCanvas(screenPos);
    m_pressure = qBound<qreal>(0.0, pressure, 1.0);
    m_speed.begin();
    m_speed.addPoint(canvasPos);
    // Блок 4: жест пера — штрих в очереди (KisStrokesFacade::startStroke() в Krita).
    // Блок 10: точка идёт через конвейер, который при включённом стабилизаторе сначала
    // пропускает её через сэмплер Krita и только потом ставит оттиски.
    m_pipeline.beginInputStroke(canvasPos, m_pressure, qreal(m_speed.elapsedMs()));
    refreshSpeedStatus(false);
    updateFromPipeline();
}

void CanvasHostWidget::extendStrokeTo(const QPointF& screenPos) {
    extendStrokeTo(screenPos, m_pressure);
}

void CanvasHostWidget::extendStrokeTo(const QPointF& screenPos, qreal pressure) {
    const QPointF canvasPos = m_view.screenToCanvas(screenPos);
    m_pressure = qBound<qreal>(0.0, pressure, 1.0);
    m_speed.addPoint(canvasPos);
    // Одно событие пера — один dab-джоб (или одна точка стабилизатора, которая затем
    // превратится в несколько dab-джобов — как в Krita).
    if (m_pipeline.strokeRunning()) {
        m_pipeline.extendInputStroke(canvasPos, m_pressure, qreal(m_speed.elapsedMs()));
        refreshSpeedStatus(false);
        updateFromPipeline();
    }
}

void CanvasHostWidget::finishStrokeAt(const QPointF& screenPos) {
    finishStrokeAt(screenPos, m_pressure);
}

void CanvasHostWidget::finishStrokeAt(const QPointF& screenPos, qreal pressure) {
    if (!m_speed.hasSample()) return;
    const QPointF canvasPos = m_view.screenToCanvas(screenPos);
    m_pressure = qBound<qreal>(0.0, pressure, 1.0);
    m_speed.addPoint(canvasPos);
    // Отпускание кнопки закрывает штрих finish-джобом: очередь пуста, зависших нет.
    // Блок 10: до этого стабилизатор дорисовывает «хвост», иначе последние 20 мс штриха
    // пропали бы (в Krita — `stabilizerEnd()` перед finish-джобом).
    if (m_pipeline.strokeRunning()) {
        const int completedBefore = m_pipeline.completedStrokes();
        m_pipeline.finishInputStroke(canvasPos, m_pressure, qreal(m_speed.elapsedMs()));
        if (m_pipeline.completedStrokes() > completedBefore) emit strokeCommitted();
        refreshSpeedStatus(true);
        updateFromPipeline();
    }
}

bool CanvasHostWidget::cancelCurrentStroke() {
    // Отмена — штатная операция очереди: канцел-джоб откатывает оттиски именно этого штриха,
    // после чего слой перерисовывается по оставшимся оттискам.
    const bool cancelled = m_pipeline.cancelStroke();
    if (cancelled) {
        refreshSpeedStatus(false);
        updateFromPipeline();
    }
    return cancelled;
}

bool CanvasHostWidget::undoLastStroke() {
    const bool undone = m_pipeline.undoLastStroke();
    if (undone) {
        refreshSpeedStatus(false);
        updateFromPipeline();
    }
    return undone;
}

bool CanvasHostWidget::redoStroke() {
    const bool redone = m_pipeline.redoLastStroke();
    if (redone) {
        refreshSpeedStatus(false);
        updateFromPipeline();
    }
    return redone;
}

void CanvasHostWidget::clearRedoHistory() {
    m_pipeline.clearRedoHistory();
}

void CanvasHostWidget::clearUndoHistory() {
    m_pipeline.clearUndoHistory();
    refreshSpeedStatus(false);
    updateFromPipeline();
}

bool CanvasHostWidget::setTimelineFrame(const vt::TimelineModel* timeline, int frame) {
    if (!timeline || !m_pipeline.setTimelineFrame(*timeline, frame)) return false;
    m_timeline = timeline;
    update();
    return true;
}

void CanvasHostWidget::setOnionSkinSettings(const vt::OnionSkinSettings& settings) {
    m_onionSkin = settings;
    update();
}

QColor CanvasHostWidget::sampleColorAtScreenPos(const QPointF& screenPos) const {
    const QPointF point = m_view.screenToCanvas(screenPos);
    return m_pipeline.surface().pixelAt(qFloor(point.x()), qFloor(point.y()));
}

void CanvasHostWidget::setPaintColor(const QColor& color) {
    // Цвет уходит в `KoColor` пространства слоя (конверсия pigment/ICC, Блоки 7–8).
    m_pipeline.setPaintColor(color);
    refreshSpeedStatus(false);
    update();
}

void CanvasHostWidget::setDitheringEnabled(bool enabled) {
    m_pipeline.setDitheringEnabled(enabled);
    refreshSpeedStatus(false);
    update();
}

// --- Блок 10: стабилизатор ------------------------------------------------------------

void CanvasHostWidget::setStabilizerEnabled(bool enabled) {
    m_pipeline.setStabilizerEnabled(enabled);
    // Таймер нужен только на время штриха: он «вытягивает» отложенные точки наружу, когда
    // перо стоит на месте (в Krita — `stabilizerPollTimer` в `KisToolFreehandHelper`).
    if (enabled) {
        if (!m_stabilizerTimer) {
            m_stabilizerTimer = new QTimer(this);
            m_stabilizerTimer->setInterval(20);
            connect(m_stabilizerTimer, &QTimer::timeout, this, &CanvasHostWidget::onStabilizerTick);
        }
        m_stabilizerTimer->start();
    } else if (m_stabilizerTimer) {
        m_stabilizerTimer->stop();
    }
    refreshSpeedStatus(false);
    update();
}

void CanvasHostWidget::setStabilizerDelayedPaint(bool enabled) {
    m_pipeline.setStabilizerDelayedPaint(enabled);
    refreshSpeedStatus(false);
}

void CanvasHostWidget::setStabilizerSmoothing(int window) {
    m_pipeline.stabilizer().setSmoothingWindow(window);
    refreshSpeedStatus(false);
}

void CanvasHostWidget::onStabilizerTick() {
    // Тик приходит и между строками: если стабилизатор ничего не накопил, вызов дешёвый.
    // `stabilizerTick()` совмещает оба шага Krita: опрос сэмплера и выдачу «созревших»
    // точек отложенной очереди (её в upstream будит собственный таймер помощника 20 мс).
    // Ни один из шагов не отдаёт точку дважды, поэтому вызывать можно на каждый кадр.
    m_pipeline.stabilizerTick();
    if (!m_pipeline.strokeRunning()) return;
    refreshSpeedStatus(false);
    updateFromPipeline();
}

bool CanvasHostWidget::setBlendMode(const QString& id) {
    const bool ok = m_pipeline.setBlendMode(id);
    if (ok) {
        refreshSpeedStatus(false);
        update();
    }
    return ok;
}

// --- вид: зум и панорама -------------------------------------------------------------

void CanvasHostWidget::panBy(const QPointF& screenDelta) {
    m_view.panBy(screenDelta);
    update();  // сдвиг вида двигает всё изображение, частичной перерисовки тут нет
}

void CanvasHostWidget::setZoom(qreal zoom) {
    m_view.setViewportSize(size());
    m_view.setZoom(zoom);
    emit viewChanged(m_view.zoom());
    update();
}

void CanvasHostWidget::zoomAt(const QPointF& screenAnchor, int wheelSteps) {
    m_view.setViewportSize(size());
    if (!m_view.zoomStep(screenAnchor, wheelSteps)) return;
    emit viewChanged(m_view.zoom());
    update();
}

void CanvasHostWidget::resetView() {
    m_view.reset();
    emit viewChanged(m_view.zoom());
    update();
}

void CanvasHostWidget::keyPressEvent(QKeyEvent* event) {
    // Esc отменяет текущий штрих — как в Krita (KisShortcutMatcher → tryCancelCurrentStroke).
    // Обработчик стоит на холсте, потому что при рисовании фокус у него.
    if (event->key() == Qt::Key_Escape && cancelCurrentStroke()) {
        event->accept();
        return;
    }
    QWidget::keyPressEvent(event);
}

void CanvasHostWidget::wheelEvent(QWheelEvent* event) {
    // Колесо — зум вокруг курсора: точка холста под курсором не «убегает».
    const int steps = event->angleDelta().y() / 120;
    if (steps != 0) {
        zoomAt(event->position(), steps);
        event->accept();
        return;
    }
    QWidget::wheelEvent(event);
}

// --- кадр ----------------------------------------------------------------------------

void CanvasHostWidget::updateFromPipeline() {
    const QRect dirty = m_pipeline.takeDirtyRect();
    if (dirty.isNull()) {
        update();
        return;
    }
    // Быстрый путь после оттиска: перерисовываем не весь холст, а прямоугольник оттисков,
    // переведённый в экранные координаты (как `KisCanvas2::updateCanvas()` в Krita).
    const QRect screenRect = m_view.screenRectForCanvasRect(dirty).intersected(rect());
    if (screenRect.isEmpty()) {
        update();
        return;
    }
    update(screenRect);
}

void CanvasHostWidget::refreshSpeedStatus(bool finished) {
    // Единицы — как у Krita: пиксели на миллисекунду (1 px/мс = 1000 px/с).
    const qreal current = m_speed.current();
    const qreal average = m_speed.average();
    const qreal peak = m_speed.max();
    const vt::BrushSpacingSettings& brush = m_pipeline.brushPreset().settings();
    QString mode = brush.isotropicSpacing ? QStringLiteral("изотропный") : QStringLiteral("анизотропный");
    if (brush.autoSpacingActive) mode += QStringLiteral(", авто");
    if (!brush.distanceSpacingEnabled) mode += QStringLiteral(", без шага по расстоянию");
    if (brush.timingEnabled) {
        mode += QStringLiteral(", аэрозоль %1 мс").arg(brush.timingIntervalMs, 0, 'f', 0);
    }
    const QString text = QStringLiteral("Оттисков: %0 · размер %1 px · шаг %2 px (%3) · скорость %4 px/мс, "
                                        "средняя %5, максимум %6%7")
                             .arg(m_pipeline.dabCount())
                             .arg(brush.dabWidth, 0, 'f', 1)
                             .arg(m_pipeline.spacing(), 0, 'f', 2)
                             .arg(mode)
                             .arg(current, 0, 'f', 2)
                             .arg(average, 0, 'f', 2)
                             .arg(peak, 0, 'f', 2)
                             .arg(finished ? QStringLiteral(" — штрих завершён") : QString());
    // Блок 4: видно, что жест идёт через очередь штрихов, а не напрямую в движок.
    const vt::StrokeQueue& queue = m_pipeline.queue();
    QString queueText = QStringLiteral(" · очередь: джобов %1, открытых штрихов %2, отменяемых %3")
                            .arg(queue.executedJobs())
                            .arg(queue.openedStrokes())
                            .arg(m_pipeline.undoableStrokes());
    if (!queue.isEmpty()) {
        queueText += QStringLiteral(" (штрихов %1, нагрузка %2)")
                         .arg(queue.strokeCount())
                         .arg(queue.sizeMetric());
    }
    // Отмена видна и после того, как штрих убран из очереди: итог живёт в результате штриха.
    if (m_pipeline.lastResult().cancelledDabs > 0) {
        queueText += QStringLiteral(" · отменено оттисков: %1").arg(m_pipeline.lastResult().cancelledDabs);
    }
    if (m_pipeline.stabilizerEnabled()) {
        queueText += QStringLiteral(" · стабилизатор: окно %1, отложенных линий %2")
                         .arg(m_pipeline.stabilizer().smoothingWindow())
                         .arg(m_pipeline.stabilizer().delayedLines());
    }
    queueText += QStringLiteral(" · цвет %1, режим %2, дайзеринг %3")
                     .arg(m_pipeline.paintColor().name(QColor::HexRgb))
                     .arg(m_pipeline.blendMode())
                     .arg(m_pipeline.ditheringEnabled() ? QStringLiteral("вкл") : QStringLiteral("выкл"));
    setStatusText(text + queueText);
}

void CanvasHostWidget::resizeEvent(QResizeEvent* event) {
    QWidget::resizeEvent(event);
    if (m_dxgiCanvas) m_dxgiCanvas->setGeometry(rect());
    m_view.setViewportSize(event->size());
    onClientResized(event->size().width(), event->size().height());
}

void CanvasHostWidget::paintEvent(QPaintEvent* event) {
    Q_UNUSED(event)
    if ((m_gestureActive || m_settlePending) && !m_cachedFrame.isNull()) {
#ifdef _WIN32
        if (m_dxgiCanvas && m_dxgiCanvas->presentFrame(m_cachedFrame, true)) return;
#endif
        QPainter cachedPainter(this);
        cachedPainter.drawImage(rect(), m_cachedFrame);
        return;
    }
    QImage frameImage(size(), QImage::Format_ARGB32);
    frameImage.fill(QColor(0x17, 0x1A, 0x1F));
    QPainter painter(&frameImage);
    // Кадр сначала строится в CPU-буфере: он служит fallback для QPainter и входом DXGI.
    // DXGI получает полный готовый кадр на собственном дочернем HWND, не трогая backing store Qt.
    // Фон вокруг холста: тёмная «подложка», как рабочее поле в Krita.
    painter.fillRect(rect(), QColor(0x17, 0x1A, 0x1F));

    // Кадр берётся из тайлового слоя Krita: `KisTiledDataManager` → `TileSurface::toImage()`.
    // Раньше здесь рисовался список оттисков эллипсами — то есть на экране не было тех
    // пикселей, что лежат в тайлах. Теперь экран показывает именно слой.
    const QRect visible = m_view.visibleCanvasRect();
    const QRectF paper = m_view.canvasRectOnScreen(QRectF(visible));
    painter.fillRect(paper, QColor(0xF4, 0xF1, 0xEA));  // «бумага» под прозрачными пикселями

    const QImage frame = renderCanvasImage(visible);
    if (!frame.isNull()) {
        // При уменьшении сглаживаем, при увеличении — нет: пиксели видны, как в Krita.
        painter.setRenderHint(QPainter::SmoothPixmapTransform, m_view.zoom() < 1.0);
        painter.drawImage(paper, frame);
    }

    // Граница нарисованной области (extent тайлов) — видно, где кончается слой.
    const QRect extent = m_pipeline.layers().dirtyRect();
    if (!extent.isEmpty()) {
        painter.setRenderHint(QPainter::Antialiasing, false);
        painter.setPen(QColor(0x4A, 0x50, 0x5A));
        painter.setBrush(Qt::NoBrush);
        painter.drawRect(m_view.canvasRectOnScreen(QRectF(extent)).adjusted(0, 0, -1, -1));
    }

    if (!m_selectionRect.isEmpty()) {
        const QRectF selectionOnScreen = m_view.canvasRectOnScreen(m_selectionRect).intersected(QRectF(rect()));
        painter.setBrush(Qt::NoBrush);
        painter.setPen(QPen(Qt::black, 2.0, Qt::DashLine));
        painter.drawRect(selectionOnScreen);
        painter.setPen(QPen(Qt::white, 1.0, Qt::DashLine));
        painter.drawRect(selectionOnScreen.adjusted(1.0, 1.0, -1.0, -1.0));
    }

    painter.setPen(QColor(0x9A, 0x9A, 0x9A));
    const QString text = m_gestureActive ? QStringLiteral("Холст: жест перемещения/ресайза — только последний кадр")
                                         : QStringLiteral("Холст: тайлы KisTiledDataManager → экран");
    painter.drawText(rect().adjusted(16, 16, -16, -16), Qt::AlignTop | Qt::TextWordWrap, text);
    if (!m_status.isEmpty()) {
        painter.setPen(QColor(0x6E, 0x8A, 0xB0));
        painter.drawText(rect().adjusted(16, 16, -16, -16), Qt::AlignBottom | Qt::TextWordWrap, m_status);
    }
    painter.setPen(QColor(0x8A, 0x8A, 0x8A));
    painter.drawText(rect().adjusted(16, 16, -16, -16), Qt::AlignBottom | Qt::AlignRight,
                     QStringLiteral("зум %1 %").arg(m_view.zoom() * 100.0, 0, 'f', 0));
    painter.end();
    m_cachedFrame = frameImage;
#ifdef _WIN32
    if (m_dxgiCanvas && m_dxgiCanvas->presentFrame(frameImage, false)) return;
#endif
    // QPainter path остаётся функциональным fallback (также используется вне Windows).
    QPainter fallback(this);
    fallback.drawImage(rect(), frameImage);
}
