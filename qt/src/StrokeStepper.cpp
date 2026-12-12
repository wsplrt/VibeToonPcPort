#include "StrokeStepper.h"

#include <algorithm>
#include <cmath>
#include <limits>

#include "kis_paintop_utils.h"

namespace vt {

namespace {

// Наклон/поворот/давление пера, которых у нас пока нет (Блок 3 добавит их из QTabletEvent).
constexpr qreal kNoTilt = 0.0;
constexpr qreal kNoRotation = 0.0;
constexpr qreal kNoTangentialPressure = 0.0;
// Перспектива в Krita — 1.0 для обычного пера (0 — «бесконечно далеко»).
constexpr qreal kDefaultPerspective = 1.0;
// Скорость (px/мс) в KisPaintInformation; реальную скорость считает KisStrokeSpeedMeasurer
// (Блок 1), сюда она придёт в следующем блоке через кривые скорости.
constexpr qreal kUnknownSpeed = 1.0;

KisPaintInformation makeInfo(const QPointF& pos, qreal timeMs, qreal pressure) {
    const qreal clampedPressure = std::clamp(std::isfinite(pressure) ? pressure : 1.0, qreal(0.0), qreal(1.0));
    return KisPaintInformation(pos, clampedPressure, kNoTilt, kNoTilt, kNoRotation,
                               kNoTangentialPressure, kDefaultPerspective, timeMs, kUnknownSpeed);
}

// Интервальный (аэрозольный) спейсинг: объект должен быть «включённым», иначе
// KisDistanceInformation::registerPaintedDab() перезапишет им текущий тайминг и оттиски
// по времени перестанут появляться (см. KisPaintInformation::paintAt).
KisTimingInformation makeTiming(qreal timingIntervalMs) {
    if (std::isfinite(timingIntervalMs) && timingIntervalMs > 0.0 && timingIntervalMs < LONG_TIME) {
        return KisTimingInformation(timingIntervalMs);
    }
    return KisTimingInformation();
}

KisSpacingInformation makeSpacing(qreal spacing) {
    const qreal safe = (std::isfinite(spacing) && spacing > 0.0) ? spacing : 0.5;
    return KisSpacingInformation(safe);
}

}  // namespace

KritaDabSink::KritaDabSink(qreal spacing, const KisTimingInformation& timing)
    : m_spacing((std::isfinite(spacing) && spacing > 0.0) ? spacing : 0.5)
    , m_spacingInfo(makeSpacing(spacing))
    , m_timingInfo(timing) {
}

void KritaDabSink::setSpacing(qreal spacing) {
    if (!std::isfinite(spacing) || spacing <= 0.0) return;
    m_spacing = spacing;
    m_spacingInfo = makeSpacing(spacing);
}

KisSpacingInformation KritaDabSink::paintAt(const KisPaintInformation& info) {
    KritaDab dab;
    dab.pos = info.pos();
    dab.pressure = info.pressure();
    dab.time = info.currentTime();
    m_dabs.append(dab);
    // Как paintop Krita: оттиск сообщает движку, какой спейсинг при нём действовал.
    return m_spacingInfo;
}

KisTimingInformation KritaDabSink::updateTimingImpl(const KisPaintInformation& info) {
    Q_UNUSED(info);
    return m_timingInfo;
}

void KritaDabSink::updateSpacing(const KisPaintInformation& info, KisDistanceInformation& distance) {
    Q_UNUSED(info);
    // У нас спейсинг постоянный (в Krita его может менять давление) — фиксируем текущий.
    distance.updateSpacing(m_spacingInfo);
}

void KritaDabSink::updateTiming(const KisPaintInformation& info, KisDistanceInformation& distance) {
    Q_UNUSED(info);
    distance.updateTiming(m_timingInfo);
}

StrokeStepper::StrokeStepper(qreal dabSpacing, qreal timingIntervalMs)
    : m_sink(dabSpacing, makeTiming(timingIntervalMs))
    , m_distance(LONG_TIME, LONG_TIME, 0)
    , m_timing(makeTiming(timingIntervalMs))
    , m_timingIntervalMs(timingIntervalMs) {
    m_distance.updateSpacing(makeSpacing(dabSpacing));
    m_distance.updateTiming(m_timing);
}

void StrokeStepper::setSpacing(qreal dabSpacing) {
    m_sink.setSpacing(dabSpacing);
    m_distance.updateSpacing(makeSpacing(m_sink.spacing()));
}

QVector<KritaDab> StrokeStepper::begin(const QPointF& pos, qreal timeMs, qreal pressure) {
    m_sink.clear();
    // Свежий KisDistanceInformation на каждый штрих: он копит расстояние и время,
    // и «хвост» предыдущего штриха дал бы первый оттиск не там, где касание.
    m_distance = KisDistanceInformation(LONG_TIME, LONG_TIME, 0);
    m_distance.updateSpacing(makeSpacing(m_sink.spacing()));
    m_distance.updateTiming(m_timing);
    m_totalDabs = 0;

    m_last = makeInfo(pos, timeMs, pressure);
    m_last.paintAt(m_sink, &m_distance);
    m_totalDabs += m_sink.dabs().size();
    return m_sink.dabs();
}

QVector<KritaDab> StrokeStepper::stepTo(const QPointF& pos, qreal timeMs, qreal pressure) {
    m_sink.clear();
    const KisPaintInformation next = makeInfo(pos, timeMs, pressure);
    // Родной цикл Krita: он сам интерполирует позицию/давление и решает, где ставить оттиски.
    KisPaintOpUtils::paintLine(m_sink, m_last, next, &m_distance, false, 0.0);
    m_last = next;
    m_totalDabs += m_sink.dabs().size();
    return m_sink.dabs();
}

}  // namespace vt
