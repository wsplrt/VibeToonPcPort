/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 10, наш файл] Стабилизатор штриха для холста порта.
 *
 *  Собирает вместе два скопированных класса Krita:
 *
 *    * `KisStabilizedEventsSampler` (`qt/krita/libs/ui/tool/kis_stabilized_events_sampler.*`,
 *      GPL-2.0-or-later, 2016 Dmitry Kazakov) — «растягивает» пришедшие события пера на
 *      число тиков по времени и интерполирует точки между ними. Отсюда берётся собственно
 *      сглаживание: событий приходит меньше, чем тиков, движение становится плавным;
 *
 *    * `KisStabilizerDelayedPaintHelper` (`qt/krita/libs/ui/tool/KisStabilizerDelayedPaintHelper.*`,
 *      GPL-2.0-or-later, 2016 Alvin Wong) — очередь «отложенной» отрисовки: точки не
 *      рисуются сразу, а ждут в `QQueue<TimedPaintInfo>` и выдаются колбэком
 *      `paintLine(from, to)` по таймеру 20 мс. Это и даёт «хвост», который догоняет перо.
 *
 *  Логика — как `KisToolFreehandHelper` в Krita:
 *    * `start()`   ↔ `stabilizerStart()`;
 *    * `tick()`    ↔ `stabilizerPollAndPaint()`;
 *    * `flush()`   ↔ `stabilizerEnd()`;
 *    * `stabilizedInfo()` ↔ `getStabilizedPaintInfo()`.
 *
 *  Отклонения от Krita (см. docs/qt/krita-blocks.md §11):
 *    * `KisConfig` не перенесён: параметры (`sampleTime`, окно усреднения, включённость) —
 *      обычные поля и сеттеры, а не настройки Krita;
 *    * таймер `QTimer` внутри `KisStabilizerDelayedPaintHelper` не запускается сам по себе
 *      «где-то в фоне»: `vt::CanvasPipeline` вызывает `tick()` синхронно из своих методов,
 *      чтобы путь «ввод → пиксели» оставался проверяемым в ctest без цикла событий.
 *      В GUI `CanvasHostWidget` дополнительно дергает `tick()` по таймеру 20 мс;
 *    * `KisSmoothingOptions` (Simple/Weighted/PixelPerfect/…) не перенесён: реализован
 *      режим STABILIZER — ровно то, что дают эти два класса.
 *
 *  Все точки наружу выходят **только** через колбэк `paintLine(from, to)` — как в Krita,
 *  где рисование идёт вне обработчика ввода. Поэтому тест проверяет и порядок линий, и то,
 *  что ни одна точка не потерялась и не задвоилась.
 */
#pragma once

#include <QElapsedTimer>
#include <QPointF>
#include <QQueue>
#include <QVector>

#include <functional>
#include <memory>

#include "BrushBehavior.h"
#include "KisStabilizerDelayedPaintHelper.h"
#include "kis_paint_information.h"
#include "kis_stabilized_events_sampler.h"

namespace vt {

class StrokeStabilizer {
public:
    StrokeStabilizer();
    ~StrokeStabilizer();

    StrokeStabilizer(const StrokeStabilizer&) = delete;
    StrokeStabilizer& operator=(const StrokeStabilizer&) = delete;

    // --- настройки -------------------------------------------------------------------------
    /** Включён ли любой режим сглаживания; Off означает сырой прямой путь. */
    bool enabled() const { return m_enabled; }
    void setEnabled(bool enabled);
    StrokeSmoothingMode mode() const { return m_mode; }
    void setMode(StrokeSmoothingMode mode);
    qreal smoothingStrength() const { return m_smoothingStrength; }
    void setSmoothingStrength(qreal strength);

    /**
     * «Отложенная» отрисовка (`stabilizerDelayedPaint` в Krita). Выключенная — точки уходят
     * в `paintLine` сразу, штрих идёт ровно под пером, без догоняющего хвоста.
     */
    bool delayedPaintEnabled() const { return m_delayedPaintEnabled; }
    void setDelayedPaintEnabled(bool enabled);

    /**
     * Интервал выборки, мс — период опроса сэмплера (`KisStabilizedEventsSampler`).
     *
     * В Krita интервал таймера берётся из `KisConfig::stabilizerSampleSize()`: 50 мс на
     * Windows и 15 мс на остальных платформах. У нас `KisConfig` не перенесён, поэтому
     * значение — параметр, по умолчанию 20 мс: при 60 кадрах в секунду это ровно «один
     * тик на кадр», а на медленном планшете сэмплер всё равно отдаёт точки пачкой.
     */
    int sampleTime() const { return m_sampleTime; }
    void setSampleTime(int ms);

    /**
     * Размер окна усреднения (длина `stabilizerDeque` в Krita), не меньше 1.
     *
     * В Krita длина окна — это `qRound(smoothnessDistanceMax)` (по умолчанию 50 «сэмплов»,
     * см. `KisToolFreehandHelper::stabilizerStart()`); у нас по умолчанию 10, потому что
     * 50 точек окна дают заметное отставание линии от пера, а у нас нет отдельного
     * «догоняющего» режима SmoothingOptions. Окно можно менять на лету (спинбокс в GUI).
     */
    int smoothingWindow() const { return m_smoothingWindow; }
    void setSmoothingWindow(int size);

    /** Усреднять и остальные сенсоры (давление, наклон), а не только позицию. */
    bool stabilizeSensors() const { return m_stabilizeSensors; }
    void setStabilizeSensors(bool on);

    /** Дорисовывать «хвост» по завершении штриха (Krita: `finishStabilizedCurve`). */
    bool finishStabilizedCurve() const { return m_finishStabilizedCurve; }
    void setFinishStabilizedCurve(bool on);

    // --- состояние -------------------------------------------------------------------------
    /** Штрих идёт (был `start()` и не было `flush()`/`cancel()`). */
    bool running() const { return m_running; }
    /** Сколько событий ещё не «размазано» по тикам (накопилось в сэмплере). */
    int pendingEvents() const { return m_pendingEvents; }
    /** Сколько точек ждёт отложенной отрисовки в очереди помощника. */
    int delayedPoints() const { return m_delayedHelper->hasLastPaintInformation() ? 1 : 0; }

    /**
     * Начать штрих. @p info — первое состояние пера. Если стабилизатор выключен, ничего не
     * делает: вызывающий рисует напрямую.
     */
    void start(const KisPaintInformation& info);

    /**
     * Новое событие пера. При выключенной отложенной очереди сразу отдаёт точки в
     * `paintLine` (внутри вызывает `tick()`), иначе только копит их до тика.
     */
    void addEvent(const KisPaintInformation& info);

    /**
     * «Тик»: превратить накопленные события в точки по времени, усреднить их по окну и
     * отдать либо сразу в `paintLine`, либо в очередь отложенной отрисовки помощника
     * (он выдаст их по своему таймеру 20 мс, а `flush()`/`cancel()` — сразу).
     *
     * Как и `stabilizerPollAndPaint()` в Krita, тик сам `paintSome()` не вызывает: иначе
     * отложенная очередь опустошалась бы на каждом событии пера и задержки бы не было.
     *
     * @return сколько точек сэмплер отдал за этот тик.
     */
    int tick();

    /**
     * Завершить штрих: `tick()`, затем (если включено `finishStabilizedCurve`) добить
     * «хвост» через `addFinishingEvent()` и дорисовать остаток отложенной очереди.
     *
     * @return сколько линий дорисовано.
     */
    int flush();

    /** Бросить штрих (Esc): очереди и сэмплер очищаются, ничего не дорисовывается. */
    void cancel();

    // --- колбэки и результат ---------------------------------------------------------------
    /** `paintLine(from, to)` — провести линию между двумя состояниями пера. */
    void setPaintLineCallback(
        std::function<void(const KisPaintInformation&, const KisPaintInformation&)> callback);
    /** «Перерисовать контур кисти» (в Krita: `requestUpdateOutline`). */
    void setUpdateOutlineCallback(std::function<void()> callback);

    /** Последняя отданная наружу точка (продолжение штриха после «тиков»). */
    const KisPaintInformation& lastPaintedInfo() const { return m_lastPaintedInfo; }
    bool hasLastPaintedInfo() const { return m_hasPaintedInfo; }

    /** Сколько линий стабилизатор провёл всего и сколько из них — «отложенным» путём. */
    int paintedLines() const { return m_paintedLines; }
    int delayedLines() const { return m_delayedLines; }

    /**
     * Крутится ли сейчас очередь отложенной отрисовки (в Krita —
     * `stabilizerDelayedPaintHelper.running()`).
     */
    bool delayedPaintRunning() const;

    /**
     * Выдать из отложенной очереди всё, что уже «созрело» по времени
     * (в Krita — `stabilizerDelayedPaintHelper.paintSome()` из таймера 20 мс и из
     * обработчика ввода). Вызывать можно сколько угодно раз: каждая точка выдаётся один
     * раз, повторный вызов без «созревших» точек ничего не делает.
     *
     * @return сколько линий проведено.
     */
    int pumpDelayed();

private:
    /** Усреднение точки по окну — upstream `getStabilizedPaintInfo`. */
    KisPaintInformation stabilizedInfo(const KisPaintInformation& sampled) const;

    /** Отдать точку наружу: либо сразу, либо через очередь отложенной отрисовки. */
    void emitPoint(const KisPaintInformation& point, QVector<KisPaintInformation>* delayed);

    bool m_enabled = true;
    StrokeSmoothingMode m_mode = StrokeSmoothingMode::Stabilizer;
    qreal m_smoothingStrength = 0.5;
    bool m_delayedPaintEnabled = true;
    bool m_stabilizeSensors = false;
    bool m_finishStabilizedCurve = true;
    int m_sampleTime = 20;
    int m_smoothingWindow = 10;

    bool m_running = false;
    int m_pendingEvents = 0;
    /**
     * Часы опроса: `KisStabilizedEventsSampler::range()` считает
     * `elapsed = (прошедшее время + override) / sampleTime` и при нуле делит на ноль
     * (получается inf/NaN, и итератор читает `realEvents[garbage]`). В Krita опрос всегда
     * идёт по таймеру, у нас его дёргает и обработчик события пера — поэтому опрашиваем
     * только когда прошёл хотя бы один тик.
     */
    QElapsedTimer m_tickClock;
    /** Сколько сэмплов запрошено у `addFinishingEvent()` до ближайшего опроса. */
    int m_finishingSamples = 0;

    std::unique_ptr<KisStabilizedEventsSampler> m_sampler;
    std::unique_ptr<KisStabilizerDelayedPaintHelper> m_delayedHelper;
    QQueue<KisPaintInformation> m_deque;

    KisPaintInformation m_lastPaintedInfo;
    bool m_hasPaintedInfo = false;

    std::function<void(const KisPaintInformation&, const KisPaintInformation&)> m_paintLine;
    std::function<void()> m_updateOutline;

    int m_paintedLines = 0;
    int m_delayedLines = 0;
};

}  // namespace vt
