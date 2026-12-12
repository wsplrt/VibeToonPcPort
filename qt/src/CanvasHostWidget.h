#pragma once

#include <QElapsedTimer>
#include <QWidget>

/**
 * Хост холста: дочерняя нативная поверхность, в которую Блок 3 подключит
 * swap chain Direct3D 11 / DXGI (как сейчас делает AWT-холст в Kotlin-версии).
 *
 * Блок 1 даёт каркас и правильную политику жеста:
 *   * виджет всегда нативный (`WA_NativeWindow`) — winId() можно отдавать DXGI как HWND;
 *   * во время жеста перемещения/ресайза (WM_ENTERSIZEMOVE) тяжёлая работа не
 *     запускается: холст только показывает последний готовый кадр (`presentCached()`);
 *   * после жеста (WM_EXITSIZEMOVE) — ровно один полный кадр с новым размером;
 *   * ресайз «дребезжит»: размер считается устоявшимся после 120 мс без изменений
 *     (та же политика, что в Kotlin-версии — ResizeSmoothing).
 */
class CanvasHostWidget : public QWidget {
    Q_OBJECT

public:
    explicit CanvasHostWidget(QWidget* parent = nullptr);

    bool gestureActive() const { return m_gestureActive; }

    /** Заглушка «отрисовать кадр»: в Блоке 3 здесь будет renderFrame(). */
    void requestFullFrame();

    /** Лёгкий путь во время жеста: показать уже готовый кадр, ничего не пересобирая. */
    void presentCached();

    void setStatusText(const QString& text);

signals:
    /** Размер устоялся — можно пересоздавать буферы (Блок 3: ResizeBuffers + attach). */
    void settledSizeChanged(int width, int height);

    /** Начало/конец жеста: рендерер переключает «живой» и «полный» режимы. */
    void gestureChanged(bool active);

public slots:
    /** Приходит из WindowSessionFilter (WM_ENTERSIZEMOVE/WM_EXITSIZEMOVE). */
    void onGestureChanged(bool active);

    /** Приходит из WindowSessionFilter (WM_SIZE). */
    void onClientResized(int width, int height);

protected:
    void paintEvent(QPaintEvent* event) override;
    void resizeEvent(QResizeEvent* event) override;

private:
    static constexpr int kSettleMillis = 120;

    bool m_gestureActive = false;
    bool m_settlePending = false;
    QElapsedTimer m_lastResize;
    int m_pendingWidth = 0;
    int m_pendingHeight = 0;
    QString m_status;
};
