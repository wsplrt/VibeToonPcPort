#include "CanvasHostWidget.h"

#include <QPainter>
#include <QResizeEvent>
#include <QTimer>

CanvasHostWidget::CanvasHostWidget(QWidget* parent) : QWidget(parent) {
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
    painter.setPen(QColor(0x9A, 0x9A, 0x9A));
    const QString text = m_gestureActive ? QStringLiteral("Холст: жест перемещения/ресайза — только последний кадр")
                                         : QStringLiteral("Холст: готов к подключению D3D11 (Блок 3)");
    painter.drawText(rect().adjusted(16, 16, -16, -16), Qt::AlignTop | Qt::TextWordWrap, text);
    if (!m_status.isEmpty()) {
        painter.setPen(QColor(0x6E, 0x8A, 0xB0));
        painter.drawText(rect().adjusted(16, 16, -16, -16), Qt::AlignBottom | Qt::TextWordWrap, m_status);
    }
}
