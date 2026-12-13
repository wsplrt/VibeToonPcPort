#pragma once

#include <QColor>
#include <QElapsedTimer>
#include <QImage>
#include <QPointF>
#include <QStringList>
#include <QWidget>

#include "CanvasPipeline.h"
#include "CanvasView.h"
#include "StrokeSpeed.h"

class QKeyEvent;
class QResizeEvent;
class QWheelEvent;

/**
 * Хост холста: дочерняя нативная поверхность, в которую Блок 3 подключит
 * swap chain Direct3D 11 / DXGI (как сейчас делает AWT-холст в Kotlin-версии).
 *
 * Путь кадра (Блоки 1–8, сквозная проверка — раунд 32):
 *   ввод (KisShortcutMatcher) → `CanvasHostWidget::beginStrokeAt/extendStrokeTo/finishStrokeAt`
 *   → `vt::CanvasPipeline` (очередь штрихов Krita → оттиски → тайловый слой `KisTiledDataManager`)
 *   → `TileSurface::toImage()` → `paintEvent` выводит **тайловый буфер**, а не список оттисков.
 *
 * Вид (зум/панорама) считает `vt::CanvasView`: колесо — зум под курсором, Space+ЛКМ —
 * панорама, оба меняют только отображение, пиксели слоя остаются в координатах холста.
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
    int dabCount() const { return m_pipeline.dabCount(); }

    /** Настройки кисти (Блок 3): шаг и аэрозольный интервал считаются из них. */
    void setBrushPreset(const vt::BrushPreset& preset);
    const vt::BrushPreset& brushPreset() const { return m_pipeline.brushPreset(); }

    /**
     * Блок 4: очередь штрихов Krita. Каждый жест пера — это штрих (`KisStroke`) с джобами
     * init/dab/finish/cancel, а не прямой вызов движка из обработчика мыши. Отмена (Esc)
     * закрывает штрих cancel-джобом и снимает оттиски этого штриха.
     */
    bool cancelCurrentStroke();
    bool hasOpenedStroke() const { return m_pipeline.hasOpenedStroke(); }
    const vt::StrokeQueue& strokeQueue() const { return m_pipeline.queue(); }

    /**
     * Блок 5: штрих запускает не сам холст, а матчер ввода Krita (`KisShortcutMatcher`):
     * рисование — долгий жест «кнопка мыши без модификаторов» (в Krita это
     * `KisToolInvocationAction`), панорама — жест «Space + ЛКМ». Матчер решает, что жест
     * начался, и зовёт эти методы; события мыши до виджета в этом случае не доходят.
     * Координаты — экранные (координаты виджета): холст сам переводит их в канву по зуму/панораме.
     */
    void beginStrokeAt(const QPointF& screenPos);
    void extendStrokeTo(const QPointF& screenPos);
    void finishStrokeAt(const QPointF& screenPos);
    bool strokeRunning() const { return m_pipeline.strokeRunning(); }

    /**
     * Блок 6: тайловый пиксельный слой холста — `KisTiledDataManager` Krita (тайлы 64×64)
     * плюс цветовое пространство pigment RGBA8 и композитная операция Krita. Каждый оттиск
     * штриха ставится в этот слой, поэтому после штриха у холста есть реальные пиксели,
     * а не только список оттисков. Из этого слоя холст и берёт кадр для экрана.
     */
    vt::TileSurface& surface() { return m_pipeline.surface(); }
    const vt::TileSurface& surface() const { return m_pipeline.surface(); }

    /** Кадр холста (прямоугольник канвы) — то, что уходит на экран в `paintEvent`. */
    QImage renderCanvasImage(const QRect& canvasRect) const { return m_pipeline.renderImage(canvasRect); }

    // --- стиль: цвет (KoColor) и режим наложения -------------------------------------
    /**
     * Блок 7–8: цвет кисти — `KoColor` в пространстве слоя. Раньше он был зашит в
     * `paintNewDabsIntoTiles()` константой `QColor(20,20,24)`, теперь его задаёт интерфейс.
     */
    void setPaintColor(const QColor& color);
    QColor paintColor() const { return m_pipeline.paintColor(); }

    /**
     * Режим наложения оттисков: id операций Krita (`normal` = OVER, `multiply`, `screen`, …).
     * Оттиски смешиваются с уже нарисованным композитной операцией пространства слоя.
     */
    bool setBlendMode(const QString& id);
    QString blendMode() const { return m_pipeline.blendMode(); }
    QStringList availableBlendModes() const { return m_pipeline.availableBlendModes(); }

    /** Дайзеринг Krita (Блок 9): для 16-битных цветов при переводе в 8 бит. */
    void setDitheringEnabled(bool enabled);
    bool ditheringEnabled() const { return m_pipeline.ditheringEnabled(); }

    // --- отмена и вид ----------------------------------------------------------------
    /** Отменить последний завершённый штрих (Undo). @return false, если отменять нечего. */
    bool undoLastStroke();
    bool canUndoStroke() const { return m_pipeline.undoableStrokes() > 0; }
    int undoableStrokes() const { return m_pipeline.undoableStrokes(); }

    /** Панорама: сдвиг вида в пикселях экрана (Space + ЛКМ). */
    void panBy(const QPointF& screenDelta);
    qreal zoom() const { return m_view.zoom(); }
    void setZoom(qreal zoom);
    /** Зум колесом с удержанием точки под курсором. */
    void zoomAt(const QPointF& screenAnchor, int wheelSteps);
    /** Сбросить масштаб и панораму к виду по умолчанию. */
    void resetView();
    const vt::CanvasView& view() const { return m_view; }

signals:
    /** Размер устоялся — можно пересоздавать буферы (Блок 3: ResizeBuffers + attach). */
    void settledSizeChanged(int width, int height);

    /** Начало/конец жеста: рендерер переключает «живой» и «полный» режимы. */
    void gestureChanged(bool active);

    /** Вид изменился (зум/панорама) — окно обновляет подпись масштаба. */
    void viewChanged(qreal zoom);

public slots:
    /** Приходит из WindowSessionFilter (WM_ENTERSIZEMOVE/WM_EXITSIZEMOVE). */
    void onGestureChanged(bool active);

    /** Приходит из WindowSessionFilter (WM_SIZE). */
    void onClientResized(int width, int height);

protected:
    void paintEvent(QPaintEvent* event) override;
    void resizeEvent(QResizeEvent* event) override;
    void keyPressEvent(QKeyEvent* event) override;
    void wheelEvent(QWheelEvent* event) override;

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
    /** Блоки 2–8: весь путь «штрих → оттиски → тайлы → кадр» — в конвейере без GUI. */
    vt::CanvasPipeline m_pipeline;
    /** Отображение холста: зум и панорама (наш `CanvasView`, без GUI). */
    vt::CanvasView m_view;

    /** Обновить подпись внизу холста по текущим измерениям. */
    void refreshSpeedStatus(bool finished);
    /** Перерисовать только область «грязи» после оттисков/отмены. */
    void updateFromPipeline();
};
