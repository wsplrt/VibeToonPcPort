// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
// НАШ файл (не из Krita).
//
// Сквозное ядро холста без GUI: очередь штрихов Krita (Блок 4) → оттиски движка шага
// (Блоки 2–3) → тайловые слои (Блок 11) → кадр для экрана (`LayerStack::toImage`).
// Плюс отмена текущего штриха и memento undo/redo завершённых штриховых транзакций.
//
// Зачем отдельный класс: раньше эта логика была размазана по `CanvasHostWidget` и её нельзя
// было проверить в ctest без создания окна. Теперь виджет — тонкая обвязка (ввод, масштаб,
// `paintEvent`), а весь путь «ввод → пиксели → кадр» живёт здесь и покрыт тестом
// `KritaCanvasPipeline`.
//
// В Krita это делает связка `KisStrokesQueue` + `KisPainter` + `KisPaintDevice` + `KisCanvas2`;
// каждый кусок — огромный слой (ноды, paintop'ы, проекция, memento), поэтому здесь только
// те части, что уже перенесены блоками 2–8.
#pragma once

#include <QColor>
#include <QHash>
#include <QImage>
#include <QPair>
#include <QPointF>
#include <QRect>
#include <QString>
#include <QStringList>
#include <QVector>

#include <QElapsedTimer>

#include <memory>

#include "KoColor.h"

#include "BrushPreset.h"
#include "PaintStrokeStrategy.h"
#include "StrokeStabilizer.h"
#include "StrokeQueue.h"
#include "StrokeStepper.h"
#include "TileSurface.h"
#include "LayerStack.h"
#include "UndoStack.h"
#include "TimelineModel.h"
#include "SelectionMask.h"

namespace vt {

class StrokeStepper;

/**
 * Сквозной путь холста: штрих → оттиски → тайлы → кадр, с отменой.
 *
 * Конвейер не знает про Qt-виджеты и цикл событий: все шаги выполняются синхронно, ровно
 * так же, как `CanvasHostWidget` зовёт их из обработчиков ввода.
 */
class CanvasPipeline {
public:
    CanvasPipeline();
    ~CanvasPipeline();

    CanvasPipeline(const CanvasPipeline&) = delete;
    CanvasPipeline& operator=(const CanvasPipeline&) = delete;

    // --- ввод (штрих) ---------------------------------------------------------------
    /** Начать штрих в точке канвы: init-джоб выполняется сразу, первый оттиск — в тайлах. */
    void beginStroke(const QPointF& canvasPos, qreal pressure = 1.0);
    /** Продолжить штрих: одно событие пера — один dab-джоб. */
    void extendStrokeTo(const QPointF& canvasPos, qreal pressure = 1.0);
    /**
     * Завершить штрих: finish-джоб, очередь пуста, оттиски остаются на холсте.
     * @param addFinalDab поставить оттиск в последней точке (обычный путь). Стабилизатор
     *                    передаёт false: его «хвост» уже дошёл до этой точки сглаженным.
     */
    void finishStroke(const QPointF& canvasPos, bool addFinalDab = true, qreal pressure = 1.0);

    /**
     * Отменить текущий (незавершённый) штрих — Esc: cancel-джоб снимает оттиски именно
     * этого штриха, слой перерисовывается по оставшимся оттискам.
     * @return false, если отменять нечего (штрих уже завершён).
     */
    bool cancelStroke();

    /** Fill a connected region in the active cel, bounded by the supplied visible canvas area. */
    bool fillArea(const QPoint& canvasPos, const QRect& visibleBounds, int tolerance,
                  int grow, qreal opacity);
    SelectionMask& selection() { return m_selection; }
    const SelectionMask& selection() const { return m_selection; }
    bool clearSelectedPixels();

    // --- Блок 10: стабилизатор штриха ------------------------------------------------------
    /**
     * Стабилизатор Krita: `KisStabilizedEventsSampler` + `KisStabilizerDelayedPaintHelper`.
     * Сырые точки пера проходят через него **до** движка оттисков, поэтому оттиски
     * ставятся уже по сглаженной траектории.
     */
    StrokeStabilizer& stabilizer() { return m_stabilizer; }
    const StrokeStabilizer& stabilizer() const { return m_stabilizer; }

    /** Включить/выключить стабилизацию (в GUI — кнопка, в тестах — напрямую). */
    void setStabilizerEnabled(bool enabled);
    bool stabilizerEnabled() const { return m_stabilizer.enabled(); }

    /** Включить/выключить «догоняющую» отложенную отрисовку. */
    void setStabilizerDelayedPaint(bool enabled) { m_stabilizer.setDelayedPaintEnabled(enabled); }

    /**
     * Тик стабилизатора: в GUI вызывается таймером 20 мс, в тестах — явно. Отложенные
     * точки дорисовываются в тайлы, «грязь» копится как обычно.
     */
    void stabilizerTick();

    /**
     * Точка пера с давлением: единая точка входа для GUI. Если стабилизатор включён,
     * точка уходит в него, и оттиски появляются из сглаженного потока; иначе — сразу в
     * `beginStroke`/`extendStrokeTo`/`finishStroke` (старое поведение Блоков 2–9).
     */
    void beginInputStroke(const QPointF& canvasPos, qreal pressure, qreal timeMs);
    void extendInputStroke(const QPointF& canvasPos, qreal pressure, qreal timeMs);
    void finishInputStroke(const QPointF& canvasPos, qreal pressure, qreal timeMs);

    /**
     * Отменить последний **завершённый** штрих (Undo на уровне штрихов).
     *
     * Krita делает это через стек undo (`KUndo2Command` + memento тайлов); у нас стека
     * пока нет, поэтому конвейер помнит диапазоны оттисков каждого штриха и снимает
     * последний диапазон из `m_dabs`, после чего перерисовывает слой.
     *
     * @return false, если отменять нечего (нет завершённых штрихов).
     */
    bool undoLastStroke();
    bool redoLastStroke();
    bool canRedoStroke() const { return m_undo.canRedo(); }
    void clearUndoHistory();

    bool strokeRunning() const { return m_strategy != nullptr; }
    bool hasOpenedStroke() const { return m_queue.hasOpenedStrokes(); }

    // --- стиль кисти ---------------------------------------------------------------
    /** Цвет оттисков. Внутри хранится `KoColor` в пространстве слоя (LCMS-конверсия, Блок 8). */
    void setPaintColor(const QColor& color);
    QColor paintColor() const { return m_paintColorRgba; }
    void setAlphaLockEnabled(bool enabled) { m_alphaLock = enabled; }
    bool alphaLockEnabled() const { return m_alphaLock; }

    /** Режим наложения оттисков (`over` по умолчанию, `multiply`, `screen`, …). */
    bool setBlendMode(const QString& id);
    QString blendMode() const { return surface().compositeOpId(); }
    /** Режимы, которые реально зарегистрированы у пространства слоя. */
    QStringList availableBlendModes() const;

    /**
     * Дайзеринг Krita (Блок 9): включён — цвета из 16-битных пространств переводятся
     * в 8 бит dither-операцией Krita, иначе на градиентах видны полосы.
     */
    void setDitheringEnabled(bool enabled);
    bool ditheringEnabled() const;

    void setBrushPreset(const BrushPreset& preset);
    const BrushPreset& brushPreset() const { return m_stepper.preset(); }
    /** Текущий шаг оттисков, px (родной расчёт Krita по настройкам кисти). */
    qreal spacing() const { return m_stepper.spacing(); }

    // --- вывод на экран ------------------------------------------------------------
    /** Кадр: прямоугольник канвы как изображение (прозрачный вне нарисованного). */
    QImage renderImage(const QRect& canvasRect) const;
    QImage renderTimelineImage(const TimelineModel& timeline, int frame, const QRect& canvasRect,
                               const struct OnionSkinSettings& onion) const;
    bool setTimelineFrame(const TimelineModel& timeline, int frame);

    /**
     * Накопленная «грязь» — область канвы, которую надо перерисовать (оттиски с прошлого
     * кадра, отмена, undo). `takeDirtyRect()` отдаёт её и очищает накопитель.
     */
    QRect takeDirtyRect();
    QRect dirtyRect() const { return m_dirty; }
    /** Пометить весь слой грязным (смена цвета/режима, сброс вида). */
    void markAllDirty();

    // --- состояние -----------------------------------------------------------------
    TileSurface& surface();
    const TileSurface& surface() const;
    LayerStack& layers() { return m_layers; }
    const LayerStack& layers() const { return m_layers; }

    int dabCount() const { return int(m_dabs.size()); }
    /**
     * Оттиски как есть (для тестов и диагностики: координаты, давление, размер).
     * Список принадлежит конвейеру и меняется при штрихах — не хранить ссылку.
     */
    const QVector<KritaDab>& dabsForTest() const { return m_dabs; }
    /** Сколько оттисков уже перенесено в тайлы (остальные появятся на следующем шаге). */
    int tiledDabs() const { return m_tiledDabs; }
    /** Завершённых штрихов, которые можно отменить. */
    int undoableStrokes() const { return int(m_strokeRanges.size()); }
    int completedStrokes() const { return m_completedStrokes; }
    const PaintStrokeResult& lastResult() const { return m_result; }
    const StrokeQueue& queue() const { return m_queue; }

    /** Сводка для строки состояния: оттиски, очередь, отмены. */
    QString statusText() const;

private:
    /** Поставить в тайлы все оттиски, которых там ещё нет; копит грязь. */
    void paintNewDabsIntoTiles();
    /** Перерисовать слой с нуля по текущему списку оттисков (отмена/undo). */
    void rebuildTilesFromDabs();
    /** Снять с тайлов область последних оттисков — грязь для частичной перерисовки. */
    void markDirtyForDab(const KritaDab& dab);

    /**
     * Провести стабилизированную линию: оттиски считает движок Krita
     * (`StrokeStepper::stepTo`) и они сразу ставятся в тайлы. Используется колбэком
     * стабилизатора и «хвостом» при завершении штриха.
     */
    void paintStabilizedLine(const KisPaintInformation& from, const KisPaintInformation& to);
    /** Подключить колбэки стабилизатора к конвейеру (вызывается в конструкторе). */
    void connectStabilizer();

    /** Идёт ли сейчас штрих с давлением через стабилизатор (для finish/cancel). */
    bool m_inputStrokeActive = false;
    /** Последняя точка, пришедшая из ввода — от неё начинается первая линия. */
    KisPaintInformation m_lastInputInfo;
    bool m_hasInputInfo = false;
    QElapsedTimer m_strokeClock;
    StrokeStabilizer m_stabilizer;

    StrokeQueue m_queue;
    StrokeStepper m_stepper;
    QVector<KritaDab> m_dabs;
    PaintStrokeResult m_result;
    PaintStrokeStrategy* m_strategy = nullptr;
    KisStrokeId m_stroke;
    /** Индекс первого оттиска текущего штриха — с него начинается диапазон undo. */
    int m_currentStrokeFirstDab = 0;
    struct MementoHolder;
    /** Точка отката тайлов текущего штриха; Krita-типы скрыты из GUI-заголовка. */
    std::shared_ptr<MementoHolder> m_strokeMemento;
    /** Выполненные транзакции штрихов; undo/redo меняют этот стек и memento тайлов. */
    QVector<QPair<int, int>> m_strokeRanges;
    int m_completedStrokes = 0;
    UndoStack m_undo;

    LayerStack m_layers;
    SelectionMask m_selection;
    /** Цвет оттисков в RGBA — то, что показывает интерфейс. */
    QColor m_paintColorRgba{20, 20, 24, 255};
    bool m_alphaLock = false;
    /** Тот же цвет как значение pigment в пространстве слоя (Блок 7). */
    KoColor m_paintColor;

    int m_tiledDabs = 0;
    QRect m_dirty;
    mutable QHash<QString, QImage> m_timelineFrameCache;
    mutable QStringList m_timelineCacheLru;
};

}  // namespace vt
