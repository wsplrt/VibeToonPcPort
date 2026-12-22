// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <QColor>
#include <QImage>
#include <QPointF>
#include <QStringList>
#include <QWidget>

#include "CanvasPipeline.h"
#include "CanvasView.h"
#include "DxgiSwapChain.h"
#include "StrokeSpeed.h"

class QKeyEvent;
class QResizeEvent;
class QShowEvent;
class QTimer;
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
    QString diagnosticsText() const { return m_pipeline.statusText(); }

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

    /**
     * Блок 10: те же три метода, но с давлением пера из `QTabletEvent::pressure()`
     * (мышь даёт 1.0). Давление — то, из чего считается размер оттиска кривой Krita.
     */
    void beginStrokeAt(const QPointF& screenPos, qreal pressure);
    void extendStrokeTo(const QPointF& screenPos, qreal pressure);
    void finishStrokeAt(const QPointF& screenPos, qreal pressure);
    /** Apply one bucket fill at a screen-space point; bounds are finite to the current view/cel. */
    bool fillAreaAt(const QPointF& screenPos, int tolerance, int grow, qreal opacity);
    vt::SelectionMask& selectionMask() { return m_pipeline.selection(); }
    const vt::SelectionMask& selectionMask() const { return m_pipeline.selection(); }
    bool clearSelectionPixels();
    void deselect();
    bool strokeRunning() const { return m_pipeline.strokeRunning(); }

    /**
     * Блок 6: тайловый пиксельный слой холста — `KisTiledDataManager` Krita (тайлы 64×64)
     * плюс цветовое пространство pigment RGBA8 и композитная операция Krita. Каждый оттиск
     * штриха ставится в этот слой, поэтому после штриха у холста есть реальные пиксели,
     * а не только список оттисков. Из этого слоя холст и берёт кадр для экрана.
     */
    vt::TileSurface& surface() { return m_pipeline.surface(); }
    const vt::TileSurface& surface() const { return m_pipeline.surface(); }

    /** Bind the current exposure sheet for frame switching and display-only onion compositing. */
    bool setTimelineFrame(const vt::TimelineModel* timeline, int frame);
    void setOnionSkinSettings(const vt::OnionSkinSettings& settings);

    /** Кадр холста (прямоугольник канвы) — то, что уходит на экран в `paintEvent`. */
    QImage renderCanvasImage(const QRect& canvasRect) const {
        return m_timeline ? m_pipeline.renderTimelineImage(*m_timeline, m_timeline->activeFrame(), canvasRect, m_onionSkin)
                          : m_pipeline.renderImage(canvasRect);
    }

    // --- стиль: цвет (KoColor) и режим наложения -------------------------------------
    /**
     * Блок 7–8: цвет кисти — `KoColor` в пространстве слоя. Раньше он был зашит в
     * `paintNewDabsIntoTiles()` константой `QColor(20,20,24)`, теперь его задаёт интерфейс.
     */
    void setPaintColor(const QColor& color);
    QColor paintColor() const { return m_pipeline.paintColor(); }
    void setAlphaLockEnabled(bool enabled);
    bool alphaLockEnabled() const { return m_pipeline.alphaLockEnabled(); }
    QColor sampleColorAtScreenPos(const QPointF& screenPos) const;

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

    // --- Блок 10: стабилизатор штриха ------------------------------------------------------
    /** Стабилизация (сэмплер + отложенная отрисовка Krita). По умолчанию выключена. */
    void setStabilizerEnabled(bool enabled);
    bool stabilizerEnabled() const { return m_pipeline.stabilizerEnabled(); }
    /** «Догоняющий» проход: точки рисуются с задержкой 20 мс, штрих плавнее. */
    void setStabilizerDelayedPaint(bool enabled);
    bool stabilizerDelayedPaintEnabled() const { return m_pipeline.stabilizer().delayedPaintEnabled(); }
    /** Размер окна усреднения (в Krita — длина `stabilizerDeque`). */
    void setStabilizerSmoothing(int window);
    int stabilizerSmoothing() const { return m_pipeline.stabilizer().smoothingWindow(); }
    /** Сколько линий стабилизатор провёл «отложенным» путём — для строки состояния. */
    int stabilizerDelayedLines() const { return m_pipeline.stabilizer().delayedLines(); }

    // --- отмена и вид ----------------------------------------------------------------
    /** Отменить последний завершённый штрих (Undo). @return false, если отменять нечего. */
    bool undoLastStroke();
    /** Сбросить стек undo/redo перед изменением состава слоёв. */
    void clearUndoHistory();
    bool canUndoStroke() const { return m_pipeline.undoableStrokes() > 0; }
    int undoableStrokes() const { return m_pipeline.undoableStrokes(); }
    bool redoStroke();
    bool canRedoStroke() const { return m_pipeline.canRedoStroke(); }
    vt::LayerStack& layerStack() { return m_pipeline.layers(); }

    /** Панорама: сдвиг вида в пикселях экрана (Space + ЛКМ). */
    void panBy(const QPointF& screenDelta);
    qreal zoom() const { return m_view.zoom(); }
    QSize presentationWidgetSize() const { return m_dxgiCanvas ? m_dxgiCanvas->size() : size(); }
    void setZoom(qreal zoom);
    qreal viewZoom() const { return m_view.zoom(); }
    /** Зум колесом с удержанием точки под курсором. */
    void zoomAt(const QPointF& screenAnchor, int wheelSteps);
    /** Сбросить масштаб и панораму к виду по умолчанию. */
    void resetView();
    const vt::CanvasView& view() const { return m_view; }

signals:
    /** A committed paint transaction, used to interleave timeline edits with stroke Undo/Redo. */
    void strokeCommitted();

    /** Размер устоялся — можно пересоздавать буферы (Блок 3: ResizeBuffers + attach). */
    void settledSizeChanged(int width, int height);

    /** Начало/конец жеста: рендерер переключает «живой» и «полный» режимы. */
    void gestureChanged(bool active);

    /** Вид изменился (зум/панорама) — окно обновляет подпись масштаба. */
    void viewChanged(qreal zoom);

    /** Short operational feedback for the application status bar (never canvas overlay). */
    void statusMessageChanged(const QString& message);

public slots:
    /** Приходит из WindowSessionFilter (WM_ENTERSIZEMOVE/WM_EXITSIZEMOVE). */
    void onGestureChanged(bool active);

    /** Приходит из WindowSessionFilter (WM_SIZE). */
    void onClientResized(int width, int height);

protected:
    void showEvent(QShowEvent* event) override;
    void paintEvent(QPaintEvent* event) override;
    void resizeEvent(QResizeEvent* event) override;
    void keyPressEvent(QKeyEvent* event) override;
    void wheelEvent(QWheelEvent* event) override;

private:
    static constexpr int kSettleMillis = 120;

    bool m_gestureActive = false;
    bool m_settlePending = false;
    bool m_firstPaintLogged = false;
    int m_pendingWidth = 0;
    int m_pendingHeight = 0;
    QString m_status;
    /** Last complete CPU frame; used during the modal Win32 move/resize loop. */
    QImage m_cachedFrame;
    /** Блок 10: таймер отложенной отрисовки стабилизатора (в Krita — 20 мс). */
    QTimer* m_stabilizerTimer = nullptr;
    QTimer* m_resizeSettleTimer = nullptr;
    /** Давление пера текущего жеста (мышь — 1.0), для кривой давления. */
    qreal m_pressure = 1.0;
    /** Блок 1: скорость штриха меряет KisStrokeSpeedMeasurer из Krita. */
    vt::StrokeSpeed m_speed;
    /** Блоки 2–8: весь путь «штрих → оттиски → тайлы → кадр» — в конвейере без GUI. */
    vt::CanvasPipeline m_pipeline;
    const vt::TimelineModel* m_timeline = nullptr;
    vt::OnionSkinSettings m_onionSkin;
    /** Отображение холста: зум и панорама (наш `CanvasView`, без GUI). */
    vt::CanvasView m_view;
    /** DXGI flip-model child HWND; if device/swap-chain initialization fails QPainter remains active. */
    vt::DxgiCanvasWidget* m_dxgiCanvas = nullptr;

    /** Обновить подпись внизу холста по текущим измерениям. */
    void refreshSpeedStatus(bool finished);
    /** Блок 10: тик стабилизатора по таймеру (в Krita — `stabilizerPollTimer`). */
    void onStabilizerTick();
    /** Перерисовать только область «грязи» после оттисков/отмены. */
    void updateFromPipeline();
    void startStabilizerTimer();
    void stopStabilizerTimer();
    QImage composeFrame() const;
};
