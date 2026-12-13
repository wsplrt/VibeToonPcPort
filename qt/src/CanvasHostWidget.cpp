#include "CanvasHostWidget.h"

#include "KoColor.h"

#include <QKeyEvent>
#include <QMouseEvent>
#include <QPainter>
#include <QResizeEvent>
#include <QTimer>

CanvasHostWidget::CanvasHostWidget(QWidget* parent)
    : QWidget(parent)
    , m_stepper(vt::BrushPreset::defaultPreset()) {
    // Нативная поверхность: Блок 3 отдаст winId() в DXGI как HWND для дочернего swap chain.
    setAttribute(Qt::WA_NativeWindow, true);
    setAttribute(Qt::WA_OpaquePaintEvent, true);
    setAttribute(Qt::WA_NoSystemBackground, true);
    setMinimumSize(320, 200);
    setFocusPolicy(Qt::StrongFocus);
    m_lastResize.start();
}

void CanvasHostWidget::requestFullFrame() {
    // Во время жеста полный кадр не считаем: Windows крутит модальный цикл, кадр всё равно
    // не успеет — вместо этого повторно выводим готовый (DXGI растянет его сам).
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
    m_stepper.applyPreset(preset);
    refreshSpeedStatus(false);
    update();
}

void CanvasHostWidget::setStatusText(const QString& text) {
    if (m_status == text) return;
    m_status = text;
    update();
}

void CanvasHostWidget::onGestureChanged(bool active) {
    if (m_gestureActive == active) return;
    m_gestureActive = active;
    emit gestureChanged(active);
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

void CanvasHostWidget::beginStrokeAt(const QPointF& pos) {
    // Страховка от потерянного отпускания кнопки: незакрытый штрих стоял бы стеной перед новым.
    if (m_strokeQueue.hasOpenedStrokes()) cancelCurrentStroke();
    // Блок 4: жест пера — это штрих в очереди (как KisStrokesFacade::startStroke() в Krita).
    // Стратегия ставит init-джоб, очередь выполняет его сразу: оттиск в точке касания.
    m_speed.begin();
    m_speed.addPoint(pos);
    m_strokeStrategy = new vt::PaintStrokeStrategy(&m_stepper, &m_dabs, &m_strokeResult, pos, m_speed.elapsedMs());
    m_currentStroke = m_strokeQueue.startStroke(m_strokeStrategy);
    m_strokeQueue.processQueue();
    paintNewDabsIntoTiles();
    refreshSpeedStatus(false);
    update();
}

void CanvasHostWidget::extendStrokeTo(const QPointF& pos) {
    m_speed.addPoint(pos);
    // Одно событие пера — один dab-джоб: очередь решает, когда его выполнить.
    // Если штрих уже отменён (Esc), стратегии нет и событие просто обновляет подпись.
    if (m_strokeStrategy) {
        m_strokeQueue.addJob(m_currentStroke, m_strokeStrategy->createDabData(pos, m_speed.elapsedMs()));
        m_strokeQueue.processQueue();
        paintNewDabsIntoTiles();
    }
    refreshSpeedStatus(false);
    update();
}

void CanvasHostWidget::finishStrokeAt(const QPointF& pos) {
    if (!m_speed.hasSample()) return;
    m_speed.addPoint(pos);
    // Закрываем штрих: последний dab-джоб, затем finish. После processQueue() очередь
    // пуста — это и есть «штрих корректно завершён, зависших состояний нет».
    if (m_strokeStrategy) {
        m_strokeQueue.addJob(m_currentStroke, m_strokeStrategy->createDabData(pos, m_speed.elapsedMs()));
        m_strokeQueue.endStroke(m_currentStroke);
        m_strokeQueue.processQueue();
        paintNewDabsIntoTiles();
        // Штрих завершён и убран из очереди — стратегию уже удалил KisStroke.
        m_strokeStrategy = nullptr;
    }
    refreshSpeedStatus(true);
    update();
}

bool CanvasHostWidget::cancelCurrentStroke() {
    // Отмена — штатная операция очереди: канцел-джоб откатывает оттиски именно этого штриха.
    // Если штриха нет (уже завершён и убран из очереди) — честно говорим «нечего отменять».
    if (!m_strokeQueue.hasOpenedStrokes()) return false;
    const bool cancelled = m_strokeQueue.cancelStroke(m_currentStroke);
    m_strokeQueue.processQueue();
    // Блок 6: канцел-джоб снял оттиски штриха из списка — слой тайлов перерисовываем
    // с нуля по оставшимся оттискам (Krita в такой ситуации откатывает memento тайлов).
    rebuildTilesFromDabs();
    // Отменённый штрих закрыт и убран из очереди: стратегия удалена вместе с ним.
    m_strokeStrategy = nullptr;
    refreshSpeedStatus(false);
    update();
    return cancelled;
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

void CanvasHostWidget::paintNewDabsIntoTiles() {
    // Оттиски считает движок Krita (KisDistanceInformation + paintLine), а ставим их в
    // тайловый слой мы: в Krita это делает KisPainter поверх KisPaintDevice, которых
    // в порте пока нет (Блок 7). Радиус — половина диаметра маски кисти с учётом давления.
    // Цвет кисти — `KoColor` (Блок 7): значение цвета pigment Krita, привязанное к
    // пространству слоя. Если позже появится выбор цвета в другом пространстве (Lab, RGB16),
    // конверсию сделает `vt::TileSurface::stampDab()` системой конверсий Krita.
    const KoColor paintColor(QColor(20, 20, 24, 255), m_surface.colorSpace());

    for (; m_tiledDabs < m_dabs.size(); ++m_tiledDabs) {
        const vt::KritaDab& dab = m_dabs.at(m_tiledDabs);
        const qreal diameter = qMax(dab.size.x(), dab.size.y());
        if (diameter <= 0.0) continue;
        m_surface.stampDab(dab.pos, diameter / 2.0, paintColor,
                           qBound<qreal>(0.05, dab.pressure, 1.0));
    }
}

void CanvasHostWidget::rebuildTilesFromDabs() {
    m_surface.clearAll();
    m_tiledDabs = 0;
    paintNewDabsIntoTiles();
}

void CanvasHostWidget::refreshSpeedStatus(bool finished) {
    // Единицы — как у Krita: пиксели на миллисекунду (1 px/мс = 1000 px/с).
    const qreal current = m_speed.current();
    const qreal average = m_speed.average();
    const qreal peak = m_speed.max();
    const vt::BrushSpacingSettings& brush = m_stepper.preset().settings();
    QString mode = brush.isotropicSpacing ? QStringLiteral("изотропный") : QStringLiteral("анизотропный");
    if (brush.autoSpacingActive) mode += QStringLiteral(", авто");
    if (!brush.distanceSpacingEnabled) mode += QStringLiteral(", без шага по расстоянию");
    if (brush.timingEnabled) {
        mode += QStringLiteral(", аэрозоль %1 мс").arg(brush.timingIntervalMs, 0, 'f', 0);
    }
    const QString text = QStringLiteral("Оттисков: %0 · размер %1 px · шаг %2 px (%3) · скорость %4 px/мс, "
                                        "средняя %5, максимум %6%7")
                             .arg(m_dabs.size())
                             .arg(brush.dabWidth, 0, 'f', 1)
                             .arg(m_stepper.spacing(), 0, 'f', 2)
                             .arg(mode)
                             .arg(current, 0, 'f', 2)
                             .arg(average, 0, 'f', 2)
                             .arg(peak, 0, 'f', 2)
                             .arg(finished ? QStringLiteral(" — штрих завершён") : QString());
    // Блок 4: видно, что жест идёт через очередь штрихов, а не напрямую в движок.
    QString queueText = QStringLiteral(" · очередь: джобов %1, открытых штрихов %2")
                            .arg(m_strokeQueue.executedJobs())
                            .arg(m_strokeQueue.openedStrokes());
    if (!m_strokeQueue.isEmpty()) {
        queueText += QStringLiteral(" (штрихов %1, нагрузка %2)")
                         .arg(m_strokeQueue.strokeCount())
                         .arg(m_strokeQueue.sizeMetric());
    }
    // Отмена видна и после того, как штрих убран из очереди: итог живёт в m_strokeResult.
    if (m_strokeResult.cancelledDabs > 0) {
        queueText += QStringLiteral(" · отменено оттисков: %1").arg(m_strokeResult.cancelledDabs);
    }
    setStatusText(text + queueText);
}

void CanvasHostWidget::resizeEvent(QResizeEvent* event) {
    QWidget::resizeEvent(event);
    onClientResized(event->size().width(), event->size().height());
}

void CanvasHostWidget::paintEvent(QPaintEvent* event) {
    Q_UNUSED(event)
    QPainter painter(this);
    // Заглушка холста до Блока 3: тёмная «бумага» и состояние хоста. Когда сюда придёт
    // DXGI-вывод, эта отрисовка останется только как аварийный фон.
    painter.fillRect(rect(), QColor(0x17, 0x1A, 0x1F));
    // Оттиски, которые поставил движок шага Krita (KisDistanceInformation + paintLine).
    // Настоящая кисть Krita закрашивает ими слои; здесь они показывают, что шаг действительно
    // считается родным кодом, а не нашей интерполяцией.
    if (!m_dabs.isEmpty()) {
        painter.setRenderHint(QPainter::Antialiasing, true);
        painter.setPen(Qt::NoPen);
        painter.setBrush(QColor(0x6E, 0x9A, 0xD0, 160));
        // Размер каждого оттиска — из настроек кисти с учётом давления (Блок 3), поэтому
        // на холсте видно, что шаг и размер действительно меняются настройками.
        const QPointF fallback(m_stepper.preset().settings().dabWidth,
                               m_stepper.preset().settings().dabHeight);
        for (const vt::KritaDab& dab : m_dabs) {
            const QPointF size = dab.size.isNull() ? fallback : dab.size;
            painter.drawEllipse(dab.pos, size.x() * 0.5, size.y() * 0.5);
        }
    }
    painter.setPen(QColor(0x9A, 0x9A, 0x9A));
    const QString text = m_gestureActive ? QStringLiteral("Холст: жест перемещения/ресайза — только последний кадр")
                                         : QStringLiteral("Холст: готов к подключению D3D11 (Блок 3)");
    painter.drawText(rect().adjusted(16, 16, -16, -16), Qt::AlignTop | Qt::TextWordWrap, text);
    if (!m_status.isEmpty()) {
        painter.setPen(QColor(0x6E, 0x8A, 0xB0));
        painter.drawText(rect().adjusted(16, 16, -16, -16), Qt::AlignBottom | Qt::TextWordWrap, m_status);
    }
}
