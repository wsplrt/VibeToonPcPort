#pragma once

#include <QPointF>
#include <QVector>

#include "BrushPreset.h"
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
    /** Размер оттиска в пикселях с учётом давления (Блок 3: настройки кисти). */
    QPointF size;
    qreal opacity = 1.0;
    qreal flow = 1.0;
    qreal hardness = 0.6;
    BrushEngineMode engineMode = BrushEngineMode::Paint;
    qreal smudgeStrength = 0.35;
    qreal smudgeLength = 1.0;
    QPointF smudgeFrom;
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
 * Блок 3: спейсинг и тайминг больше не константы — их считает `vt::BrushPreset` по настройкам
 * кисти через родные `KisPaintOpUtils::effectiveSpacing()`/`effectiveTiming()`. Поэтому
 * `updateSpacing()` реально пересчитывает шаг (например, при изменении давления), а не просто
 * повторяет прежнее значение.
 */
class KritaDabSink {
public:
    explicit KritaDabSink(const BrushPreset* preset = nullptr);

    KisSpacingInformation paintAt(const KisPaintInformation& info);
    KisTimingInformation updateTimingImpl(const KisPaintInformation& info);

    void updateSpacing(const KisPaintInformation& info, KisDistanceInformation& distance);
    void updateTiming(const KisPaintInformation& info, KisDistanceInformation& distance);

    const QVector<KritaDab>& dabs() const { return m_dabs; }
    void clear() { m_dabs.clear(); }
    void resetStroke() { m_dabs.clear(); m_hasLastDab = false; }

    void setPreset(const BrushPreset* preset) { m_preset = preset; }

private:
    const BrushPreset* m_preset = nullptr;
    QVector<KritaDab> m_dabs;
    QPointF m_lastDabPos;
    bool m_hasLastDab = false;
};

/**
 * Шаг оттисков движком Krita между событиями пера.
 *
 * Схема ровно как в paintop Krita: в начале штриха ставится оттиск в точке касания, затем
 * `KisPaintOpUtils::paintLine()` проходит отрезок до нового события и сам решает, где
 * поставить оттиски (изотропный или анизотропный спейсинг, поворот, накопленное расстояние,
 * интервальный/аэрозольный тайминг). Наш код не дублирует эту арифметику: он только
 * передаёт точки, время и настройки кисти.
 *
 * Блок 3: шаг и интервал берутся из `vt::BrushPreset` (размер оттиска, доля шага, изотропность,
 * авто-спейсинг, аэрограф), а не из жёсткой константы. `KisSpacingInformation` пересчитывается
 * на каждом оттиске, поэтому давление может менять шаг без перезапуска штриха.
 */
class StrokeStepper {
public:
    /**
     * Старый конструктор Блока 2: постоянный шаг в пикселях. Внутри превращается в пресет
     * «кисть 1 px, шаг = dabSpacing, изотропный», т.е. поведение Блока 2 сохраняется.
     */
    explicit StrokeStepper(qreal dabSpacing, qreal timingIntervalMs = LONG_TIME);

    /** Конструктор Блока 3: все настройки кисти — из пресета. */
    explicit StrokeStepper(const BrushPreset& preset);

    const BrushPreset& preset() const { return m_preset; }

    /** Применить новые настройки кисти (в том числе посреди штриха). */
    void applyPreset(const BrushPreset& preset);

    /** Оставить прежнее имя для совместимости: постоянный шаг в пикселях. */
    void setSpacing(qreal dabSpacing);

    /** Текущий шаг по расстоянию при полном давлении, px. */
    qreal spacing() const { return m_preset.nominalSpacing(); }

    /** Начать штрих: точка касания сразу даёт оттиск (как в Krita). */
    QVector<KritaDab> begin(const QPointF& pos, qreal timeMs, qreal pressure = 1.0);

    /** Продолжить штрих до новой точки; возвращает только новые оттиски. */
    QVector<KritaDab> stepTo(const QPointF& pos, qreal timeMs, qreal pressure = 1.0);

    int totalDabs() const { return m_totalDabs; }
    const KisDistanceInformation& distanceInfo() const { return m_distance; }

private:
    void resetDistanceInformation(const KisPaintInformation& info);

    BrushPreset m_preset;
    KritaDabSink m_sink;
    KisDistanceInformation m_distance;
    KisPaintInformation m_last;
    int m_totalDabs = 0;
};

}  // namespace vt
