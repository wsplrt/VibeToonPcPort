#pragma once

#include <QPointF>
#include <QVector>

#include "kis_distance_information.h"
#include "kis_paint_information.h"
#include "kis_spacing_information.h"
#include "kis_timing_information.h"

namespace vt {

/** Один оттиск, который поставил движок Krita. */
struct KritaDab {
    QPointF pos;
    qreal pressure = 1.0;
    qreal time = 0.0;
};

/**
 * Приёмник оттисков для **родного** цикла Krita `KisPaintOpUtils::paintLine()`
 * (`libs/image/brushengine/kis_paintop_utils.h`, GPL-2.0-or-later, Krita-блок 2).
 *
 * `paintLine()` — шаблон над «кистью»: он ожидает от неё ровно четыре метода, которые в
 * настоящем paintop'е Krita считают размер/непрозрачность и обновляют спейсинг по пресету:
 *   * `paintAt(const KisPaintInformation&)` — нарисовать оттиск, вернуть применённый спейсинг;
 *   * `updateTimingImpl(const KisPaintInformation&)` — вернуть применённый тайминг;
 *   * `updateSpacing(...)`, `updateTiming(...)` — обновить интервалы «между кадрами» пресета.
 *
 * Здесь «кисть» ничего не закрашивает: она записывает позиции оттисков, поэтому весь шаг
 * по расстоянию считает код Krita — тот же, что в обычной кисти Krita с включённым
 * distance-spacing. Наш слой только складывает результат в список.
 */
class KritaDabSink {
public:
    KritaDabSink(qreal spacing, const KisTimingInformation& timing);

    KisSpacingInformation paintAt(const KisPaintInformation& info);
    KisTimingInformation updateTimingImpl(const KisPaintInformation& info);

    void updateSpacing(const KisPaintInformation& info, KisDistanceInformation& distance);
    void updateTiming(const KisPaintInformation& info, KisDistanceInformation& distance);

    const QVector<KritaDab>& dabs() const { return m_dabs; }
    void clear() { m_dabs.clear(); }

    void setSpacing(qreal spacing);
    qreal spacing() const { return m_spacing; }

private:
    qreal m_spacing;
    KisSpacingInformation m_spacingInfo;
    KisTimingInformation m_timingInfo;
    QVector<KritaDab> m_dabs;
};

/**
 * Шаг оттисков движком Krita между событиями пера.
 *
 * Схема ровно как в paintop Krita: в начале штриха ставится оттиск в точке касания, затем
 * `KisPaintOpUtils::paintLine()` проходит отрезок до нового события и сам решает, где
 * поставить оттиски (изотропный или анизотропный спейсинг, поворот, накопленное расстояние,
 * интервальный/аэрозольный тайминг). Наш код не дублирует эту арифметику: он только
 * передаёт точки и время.
 *
 * Значения давления/наклона/времени передаются в `KisPaintInformation` — тот самый объект,
 * который Krita отдаёт кистям, поэтому дальше (Блоки 3–7) к нему можно подключать кривые
 * «давление/скорость/наклон» без переделки.
 */
class StrokeStepper {
public:
    /**
     * @param dabSpacing шаг оттисков в пикселях (в Krita — `KisSpacingInformation`).
     * @param timingIntervalMs интервал интервального спейсинга (аэрограф); по умолчанию
     *        `LONG_TIME` — выключен, как у обычной кисти.
     */
    explicit StrokeStepper(qreal dabSpacing, qreal timingIntervalMs = LONG_TIME);

    void setSpacing(qreal dabSpacing);

    /** Начать штрих: точка касания сразу даёт оттиск (как в Krita). */
    QVector<KritaDab> begin(const QPointF& pos, qreal timeMs, qreal pressure = 1.0);

    /** Продолжить штрих до новой точки; возвращает только новые оттиски. */
    QVector<KritaDab> stepTo(const QPointF& pos, qreal timeMs, qreal pressure = 1.0);

    qreal spacing() const { return m_sink.spacing(); }
    int totalDabs() const { return m_totalDabs; }
    const KisDistanceInformation& distanceInfo() const { return m_distance; }

private:
    KritaDabSink m_sink;
    KisDistanceInformation m_distance;
    KisPaintInformation m_last;
    KisTimingInformation m_timing;
    qreal m_timingIntervalMs;
    int m_totalDabs = 0;
};

}  // namespace vt
