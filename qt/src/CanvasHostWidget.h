#pragma once

#include <QElapsedTimer>
#include <QPointF>
#include <QWidget>

#include "PaintStrokeStrategy.h"
#include "StrokeQueue.h"
#include "StrokeSpeed.h"
#include "StrokeStepper.h"
#include "TileSurface.h"

class QKeyEvent;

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

    /** Скорость последнего штриха (px/мс) — считается родным измерителем Krita. */
    qreal strokeSpeed() const { return m_speed.current(); }

    /** Сколько оттисков поставил движок Krita в текущем/последнем штрихе. */
    int dabCount() const { return m_dabs.size(); }

    /** Настройки кисти (Блок 3): шаг и аэрозольный интервал считаются из них. */
    void setBrushPreset(const vt::BrushPreset& preset);
    const vt::BrushPreset& brushPreset() const { return m_stepper.preset(); }

    /**
     * Блок 4: очередь штрихов Krita. Каждый жест пера — это штрих (`KisStroke`) с джобами
     * init/dab/finish/cancel, а не прямой вызов движка из обработчика мыши. Отмена (Esc)
     * закрывает штрих cancel-джобом и снимает оттиски этого штриха.
     */
    bool cancelCurrentStroke();
    bool hasOpenedStroke() const { return m_strokeQueue.hasOpenedStrokes(); }
    vt::StrokeQueue& strokeQueue() { return m_strokeQueue; }
    const vt::StrokeQueue& strokeQueue() const { return m_strokeQueue; }

    /**
     * Блок 5: штрих запускает не сам холст, а матчер ввода Krita (`KisShortcutMatcher`):
     * рисование — долгий жест «кнопка мыши без модификаторов» (в Krita это
     * `KisToolInvocationAction`), панорама — жест «Space + ЛКМ». Матчер решает, что жест
     * начался, и зовёт эти методы; события мыши до виджета в этом случае не доходят.
     */
    void beginStrokeAt(const QPointF& pos);
    void extendStrokeTo(const QPointF& pos);
    void finishStrokeAt(const QPointF& pos);
    bool strokeRunning() const { return m_strokeStrategy != nullptr; }

    /**
     * Блок 6: тайловый пиксельный слой холста — `KisTiledDataManager` Krita (тайлы 64×64)
     * плюс цветовое пространство pigment RGBA8 и композитная операция OVER. Каждый оттиск
     * штриха ставится в этот слой, поэтому после штриха у холста есть реальные пиксели,
     * а не только список оттисков.
     */
    vt::TileSurface& surface() { return m_surface; }
    const vt::TileSurface& surface() const { return m_surface; }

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
    void keyPressEvent(QKeyEvent* event) override;

private:
    static constexpr int kSettleMillis = 120;

    bool m_gestureActive = false;
    bool m_settlePending = false;
    QElapsedTimer m_lastResize;
    int m_pendingWidth = 0;
    int m_pendingHeight = 0;
    QString m_status;
    /** Блок 1: скорость штриха меряет KisStrokeSpeedMeasurer из Krita. */
    vt::StrokeSpeed m_speed;
    /** Блоки 2–3: шаг оттисков считает KisDistanceInformation + paintLine из Krita,
     *  а сами шаг и интервал берутся из настроек кисти (vt::BrushPreset). */
    vt::StrokeStepper m_stepper;
    QVector<vt::KritaDab> m_dabs;
    /** Блок 4: очередь штрихов (наша адаптация KisStrokesQueue) и текущий штрих. */
    vt::StrokeQueue m_strokeQueue;
    /**
     * Стратегией владеет сам штрих (`QScopedPointer<KisStrokeStrategy>` в kis_stroke.h, как в
     * Krita), поэтому здесь только сырой указатель. Он обнуляется, как только штрих уходит из
     * очереди: дальше объект уже удалён.
     */
    vt::PaintStrokeStrategy* m_strokeStrategy = nullptr;
    KisStrokeId m_currentStroke;
    /** Итог последнего штриха: живёт вне стратегии, потому что стратегию удаляет KisStroke. */
    vt::PaintStrokeResult m_strokeResult;
    /** Обновить подпись внизу холста по текущим измерениям. */
    void refreshSpeedStatus(bool finished);

    /** Блок 6: поставить в тайловый слой все оттиски, которых там ещё нет. */
    void paintNewDabsIntoTiles();
    /** Блок 6: перерисовать слой с нуля по текущему списку оттисков (после отмены). */
    void rebuildTilesFromDabs();

    /** Блок 6: пиксельный слой в тайлах Krita. */
    vt::TileSurface m_surface;
    /** Сколько оттисков уже перенесено в тайловый слой. */
    int m_tiledDabs = 0;
};
