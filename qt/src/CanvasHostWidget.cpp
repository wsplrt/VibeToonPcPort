// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "CanvasHostWidget.h"

#include <QDebug>
#include <QKeyEvent>
#include <QMouseEvent>
#include <QPainter>
#include <QResizeEvent>
#include <QShowEvent>
#include <QTimer>
#include <QWheelEvent>

#include <QtMath>

CanvasHostWidget::CanvasHostWidget(QWidget* parent)
    : QWidget(parent) {
    qInfo() << "Startup stage: CanvasHostWidget constructor entered; initial size=" << size();
    // Нативная поверхность: Qt создаёт/регистрирует дочерний HWND до первого DXGI Present.
    setAttribute(Qt::WA_NativeWindow, true);
    setAttribute(Qt::WA_OpaquePaintEvent, true);
    setAttribute(Qt::WA_NoSystemBackground, true);
    setMinimumSize(320, 200);
    setFocusPolicy(Qt::StrongFocus);
#ifdef _WIN32
    m_dxgiCanvas = new vt::DxgiCanvasWidget(this);
    m_dxgiCanvas->setGeometry(rect());
#endif
    m_view.setViewportSize(size());
    m_resizeSettleTimer = new QTimer(this);
    m_resizeSettleTimer->setSingleShot(true);
    m_resizeSettleTimer->setInterval(kSettleMillis);
    connect(m_resizeSettleTimer, &QTimer::timeout, this, [this] {
        m_settlePending = false;
        if (m_gestureActive || m_pendingWidth <= 0 || m_pendingHeight <= 0) return;
        emit settledSizeChanged(m_pendingWidth, m_pendingHeight);
        requestFullFrame();
    });
    qInfo() << "Startup stage: CanvasHostWidget resize-settle timer initialized; interval=" << kSettleMillis << "ms";
}

void CanvasHostWidget::requestFullFrame() {
    // Native message handlers (WM_SIZE/WM_WINDOWPOS*) may call into this path. Compose/cache
    // only; child update() queues paintEvent so DXGI is never presented reentrantly in WndProc.
    if (m_gestureActive || m_settlePending) {
        presentCached();
        return;
    }
#ifdef _WIN32
    const QImage frame = composeFrame();
    if (!frame.isNull()) {
        m_cachedFrame = frame;
        if (m_dxgiCanvas) m_dxgiCanvas->setFrame(m_cachedFrame, false);
    }
#endif
    update(); // QPainter fallback and exposed parent regions
}

void CanvasHostWidget::presentCached() {
    // Native child HWNDs do not repaint when only the parent's backing store is invalidated.
    // Queue both paths; the child paintEvent presents the cached frame, never from WndProc.
#ifdef _WIN32
    if (m_dxgiCanvas && !m_cachedFrame.isNull())
        m_dxgiCanvas->setFrame(m_cachedFrame, m_gestureActive || m_settlePending);
#endif
    update();
}

void CanvasHostWidget::setBrushPreset(const vt::BrushPreset& preset) {
    // Пресет применяется сразу: шаг и тайминг пересчитывает vt::BrushPreset родными функциями
    // Krita, движок (KisDistanceInformation) получает новые KisSpacingInformation/KisTimingInformation.
    m_pipeline.setBrushPreset(preset);
    if (m_pipeline.stabilizerEnabled() && m_pipeline.strokeRunning()) startStabilizerTimer();
    else stopStabilizerTimer();
    refreshSpeedStatus(false);
    requestFullFrame();
}

void CanvasHostWidget::setStatusText(const QString& text) {
    // Operational diagnostics belong in the status bar, never painted over the artwork.
    if (m_status == text) return;
    m_status = text;
    // Suppress per-dab diagnostics while a stroke is active; the last summary arrives on commit.
    if (!m_pipeline.strokeRunning()) emit statusMessageChanged(text);
}

void CanvasHostWidget::onGestureChanged(bool active) {
    if (m_gestureActive == active) return;
    m_gestureActive = active;
    emit gestureChanged(active);
    if (active) presentCached();
    if (!active) {
        // Жест закончился: cancel any pending debounce and present one fresh full frame.
        if (m_resizeSettleTimer) m_resizeSettleTimer->stop();
        m_settlePending = false;
        if (m_pendingWidth > 0 && m_pendingHeight > 0)
            emit settledSizeChanged(m_pendingWidth, m_pendingHeight);
        requestFullFrame();
    }
}

void CanvasHostWidget::onClientResized(int width, int height) {
    if (width <= 0 || height <= 0) return; // minimized/zero-size clients never resize DXGI buffers
    m_pendingWidth = width;
    m_pendingHeight = height;
    if (m_gestureActive) { presentCached(); return; } // final buffer resize stays with the native gesture end
    m_settlePending = true;
    // Queue a cached-frame paint after the current WM_SIZE/native dispatch has returned.
    presentCached();
    // Restart a true trailing-edge debounce on every child/dock resize. A one-shot timer
    // that merely checked elapsed time could expire during a drag and never schedule the
    // final render, leaving the last cached frame visible after the dock stopped moving.
    if (m_resizeSettleTimer) m_resizeSettleTimer->start(kSettleMillis);
}

// --- ввод: экранные координаты виджета → координаты холста ---------------------------

void CanvasHostWidget::beginStrokeAt(const QPointF& screenPos) {
    beginStrokeAt(screenPos, 1.0);
}

void CanvasHostWidget::beginStrokeAt(const QPointF& screenPos, qreal pressure) {
    if (m_pipeline.layers().effectivelyLocked(m_pipeline.layers().activeLayerId())) {
        setStatusText(QStringLiteral("Активный слой заблокирован"));
        return;
    }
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
    if (m_pipeline.stabilizerEnabled()) startStabilizerTimer();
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
        stopStabilizerTimer();
        if (m_pipeline.completedStrokes() > completedBefore) emit strokeCommitted();
        refreshSpeedStatus(true);
        updateFromPipeline();
    }
}

bool CanvasHostWidget::fillAreaAt(const QPointF& screenPos, int tolerance, int grow, qreal opacity) {
    if (m_pipeline.layers().effectivelyLocked(m_pipeline.layers().activeLayerId())) {
        setStatusText(QStringLiteral("Активный слой заблокирован"));
        return false;
    }
    const QPointF canvas = m_view.screenToCanvas(screenPos);
    const QPoint seed(qFloor(canvas.x()), qFloor(canvas.y()));
    if (!m_pipeline.fillArea(seed, m_view.visibleCanvasRect(), tolerance, grow, opacity)) return false;
    emit strokeCommitted();
    updateFromPipeline();
    return true;
}

bool CanvasHostWidget::clearSelectionPixels() {
    if (m_pipeline.layers().effectivelyLocked(m_pipeline.layers().activeLayerId())) {
        setStatusText(QStringLiteral("Активный слой заблокирован"));
        return false;
    }
    if (!m_pipeline.clearSelectedPixels()) return false;
    emit strokeCommitted();
    updateFromPipeline();
    return true;
}

void CanvasHostWidget::deselect() {
    if (m_pipeline.selection().isEmpty()) return;
    m_pipeline.selection().clear();
    requestFullFrame();
}

bool CanvasHostWidget::cancelCurrentStroke() {
    // Отмена — штатная операция очереди: канцел-джоб откатывает оттиски именно этого штриха,
    // после чего слой перерисовывается по оставшимся оттискам.
    const bool cancelled = m_pipeline.cancelStroke();
    if (cancelled) {
        stopStabilizerTimer();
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

void CanvasHostWidget::clearUndoHistory() {
    m_pipeline.clearUndoHistory();
    refreshSpeedStatus(false);
    updateFromPipeline();
}

bool CanvasHostWidget::setTimelineFrame(const vt::TimelineModel* timeline, int frame) {
    if (!timeline || !m_pipeline.setTimelineFrame(*timeline, frame)) return false;
    m_timeline = timeline;
    requestFullFrame();
    return true;
}

void CanvasHostWidget::setOnionSkinSettings(const vt::OnionSkinSettings& settings) {
    m_onionSkin = settings;
    requestFullFrame();
}

QColor CanvasHostWidget::sampleColorAtScreenPos(const QPointF& screenPos) const {
    const QPointF point = m_view.screenToCanvas(screenPos);
    const QRect pixelRect(qFloor(point.x()), qFloor(point.y()), 1, 1);
    // The sampler reads the visible layer composite, not just the active paint layer.
    // Transparent pixels have no source color; keep the current foreground in that case.
    const QImage composite = m_pipeline.renderImage(pixelRect);
    if (composite.isNull()) return QColor();
    const QColor sampled = composite.pixelColor(0, 0);
    return sampled.alpha() == 0 ? QColor() : sampled;
}

void CanvasHostWidget::setPaintColor(const QColor& color) {
    // Цвет уходит в `KoColor` пространства слоя (конверсия pigment/ICC, Блоки 7–8).
    m_pipeline.setPaintColor(color);
    refreshSpeedStatus(false);
    requestFullFrame();
}

void CanvasHostWidget::setAlphaLockEnabled(bool enabled) {
    m_pipeline.setAlphaLockEnabled(enabled);
    refreshSpeedStatus(false);
}

void CanvasHostWidget::setDitheringEnabled(bool enabled) {
    m_pipeline.setDitheringEnabled(enabled);
    refreshSpeedStatus(false);
    requestFullFrame();
}

// --- Блок 10: стабилизатор ------------------------------------------------------------

void CanvasHostWidget::setStabilizerEnabled(bool enabled) {
    m_pipeline.setStabilizerEnabled(enabled);
    if (enabled && m_pipeline.strokeRunning()) startStabilizerTimer();
    else stopStabilizerTimer();
    refreshSpeedStatus(false);
    requestFullFrame();
}

void CanvasHostWidget::startStabilizerTimer() {
    if (!m_stabilizerTimer) {
        m_stabilizerTimer = new QTimer(this);
        connect(m_stabilizerTimer, &QTimer::timeout, this, &CanvasHostWidget::onStabilizerTick);
    }
    const int interval = qMax(1, qRound(m_pipeline.brushPreset().settings().stabilizerDelayMs));
    m_stabilizerTimer->setInterval(interval);
    if (!m_stabilizerTimer->isActive()) m_stabilizerTimer->start();
}

void CanvasHostWidget::stopStabilizerTimer() {
    if (m_stabilizerTimer) m_stabilizerTimer->stop();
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
    if (!m_pipeline.strokeRunning()) {
        stopStabilizerTimer();
        return;
    }
    refreshSpeedStatus(false);
    updateFromPipeline();
}

bool CanvasHostWidget::setBlendMode(const QString& id) {
    const bool ok = m_pipeline.setBlendMode(id);
    if (ok) {
        refreshSpeedStatus(false);
        requestFullFrame();
    }
    return ok;
}

// --- вид: зум и панорама -------------------------------------------------------------

void CanvasHostWidget::panBy(const QPointF& screenDelta) {
    m_view.panBy(screenDelta);
    requestFullFrame(); // view changes must reach the native child as well as Qt backing store
}

void CanvasHostWidget::setZoom(qreal zoom) {
    m_view.setViewportSize(size());
    m_view.setZoom(zoom);
    emit viewChanged(m_view.zoom());
    requestFullFrame();
}

void CanvasHostWidget::zoomAt(const QPointF& screenAnchor, int wheelSteps) {
    m_view.setViewportSize(size());
    if (!m_view.zoomStep(screenAnchor, wheelSteps)) return;
    emit viewChanged(m_view.zoom());
    requestFullFrame();
}

void CanvasHostWidget::resetView() {
    m_view.reset();
    emit viewChanged(m_view.zoom());
    requestFullFrame();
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
    // Быстрый путь после оттиска: отсекаем область оттисков в координатах экрана.
    // Это важно при zoom-out: штрих за пределами viewport не должен запускать полный render.
    const QRect screenRect = m_view.visibleScreenRectForCanvasRect(dirty).intersected(rect());
    if (screenRect.isEmpty()) return;
#ifdef _WIN32
    // DXGI presents a complete swap-chain frame, but avoid recomposing it for invisible dabs.
    requestFullFrame();
    return;
#endif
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

void CanvasHostWidget::showEvent(QShowEvent* event) {
    QWidget::showEvent(event);
#ifdef _WIN32
    // Realize the Qt-owned native child during the normal show lifecycle, not from paintEvent.
    // This ensures QWindowsContext has registered its HWND before DXGI attaches to it.
    if (m_dxgiCanvas && m_dxgiCanvas->isHidden()) {
        m_dxgiCanvas->show();
        qInfo() << "Startup stage: DXGI child widget shown by CanvasHostWidget::showEvent; hwnd="
                << reinterpret_cast<void*>(m_dxgiCanvas->internalWinId());
    }
#endif
}

void CanvasHostWidget::resizeEvent(QResizeEvent* event) {
    QWidget::resizeEvent(event);
    if (m_dxgiCanvas) m_dxgiCanvas->setGeometry(rect());
    m_view.setViewportSize(event->size());
    onClientResized(event->size().width(), event->size().height());
}

QImage CanvasHostWidget::composeFrame() const {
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

    // Contrast marching-ants outline stays in canvas coordinates, so zoom/pan transform
    // and cosmetic pens keep it aligned and one logical pixel wide at any display scale.
    if (!m_pipeline.selection().isEmpty()) {
        painter.save();
        painter.setWorldTransform(m_view.canvasToScreenTransform());
        const auto edges = m_pipeline.selection().boundarySegments();
        QPen dark(Qt::black, 1.0, Qt::DashLine); dark.setCosmetic(true); dark.setDashOffset(4.0);
        QPen light(Qt::white, 1.0, Qt::DashLine); light.setCosmetic(true);
        painter.setPen(dark); painter.drawLines(edges);
        painter.setPen(light); painter.drawLines(edges);
        painter.restore();
    }

    // Canvas viewport is artwork-only. Gesture diagnostics, status messages and zoom are
    // surfaced in the application status bar instead of obscuring the image.
    painter.end();
    return frameImage;
}

void CanvasHostWidget::paintEvent(QPaintEvent* event) {
    Q_UNUSED(event)
    if (!m_firstPaintLogged) {
        m_firstPaintLogged = true;
        qInfo() << "Startup stage: CanvasHostWidget first paint; client=" << size()
                << "DXGI child=" << (m_dxgiCanvas ? m_dxgiCanvas->size() : QSize());
    }
    if (m_gestureActive || m_settlePending) {
        if (m_cachedFrame.isNull()) m_cachedFrame = composeFrame();
        if (m_cachedFrame.isNull()) return;
#ifdef _WIN32
        if (m_dxgiCanvas) m_dxgiCanvas->setFrame(m_cachedFrame, true);
#endif
        QPainter cachedPainter(this);
        cachedPainter.drawImage(rect(), m_cachedFrame);
        return;
    }
    QImage frameImage = composeFrame();
    if (frameImage.isNull()) return;
    m_cachedFrame = frameImage;
#ifdef _WIN32
    // DXGI owns a separate native child HWND, outside this widget's backing-store flush.
    // Submit on that child's queued paint cycle; still paint this backing store as fallback.
    if (m_dxgiCanvas) m_dxgiCanvas->setFrame(frameImage, false);
#endif
    QPainter fallback(this);
    fallback.drawImage(rect(), frameImage);
}
