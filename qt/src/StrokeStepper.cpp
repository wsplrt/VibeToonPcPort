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
// (Блок 1), сюда она придёт через кривые скорости в следующих блоках.
constexpr qreal kUnknownSpeed = 1.0;

KisPaintInformation makeInfo(const QPointF& pos, qreal timeMs, qreal pressure) {
    const qreal clampedPressure = std::clamp(std::isfinite(pressure) ? pressure : 1.0, qreal(0.0), qreal(1.0));
    return KisPaintInformation(pos, clampedPressure, kNoTilt, kNoTilt, kNoRotation,
                               kNoTangentialPressure, kDefaultPerspective, timeMs, kUnknownSpeed);
}

/**
 * Пресет для старого (Блок 2) конструктора «постоянный шаг в пикселях».
 * Кисть 1×1 px, изотропный шаг = dabSpacing, давление на размер не влияет — ровно то
 * поведение, которое проверяют тесты Блока 2.
 */
BrushPreset makeLegacyPreset(qreal dabSpacing, qreal timingIntervalMs) {
    BrushSpacingSettings settings;
    settings.dabWidth = 1.0;
    settings.dabHeight = 1.0;
    settings.spacingValue = (std::isfinite(dabSpacing) && dabSpacing > 0.0) ? dabSpacing : 0.5;
    settings.distanceSpacingEnabled = true;
    settings.isotropicSpacing = true;
    settings.autoSpacingActive = false;
    settings.useSpacingUpdates = false;
    settings.pressureControlsSize = false;
    settings.timingEnabled = std::isfinite(timingIntervalMs) && timingIntervalMs > 0.0 &&
                             timingIntervalMs < LONG_TIME;
    settings.timingIntervalMs = settings.timingEnabled ? timingIntervalMs : 20.0;
    return BrushPreset(settings);
}

}  // namespace

KritaDabSink::KritaDabSink(const BrushPreset* preset) : m_preset(preset) {}

KisSpacingInformation KritaDabSink::paintAt(const KisPaintInformation& info) {
    KritaDab dab;
    dab.pos = info.pos();
    dab.pressure = info.pressure();
    dab.time = info.currentTime();
    if (m_preset) {
        dab.size = m_preset->dabSize(info);
        const BrushSpacingSettings& settings = m_preset->settings();
        const qreal pressure = std::clamp(std::isfinite(info.pressure()) ? info.pressure() : qreal(1.0),
                                          qreal(0.0), qreal(1.0));
        const qreal pressureAlpha = 1.0 - settings.pressureOpacityStrength +
                                   settings.pressureOpacityStrength * pressure;
        dab.opacity = settings.opacity * pressureAlpha;
        dab.flow = settings.flow;
        dab.hardness = settings.hardness;
    }
    m_dabs.append(dab);

    // Как paintop Krita: оттиск сообщает движку, какой спейсинг при нём действовал.
    // Именно это значение registerPaintedDab() сохранит как текущее.
    if (!m_preset) return KisSpacingInformation();
    return m_preset->spacing(info);
}

KisTimingInformation KritaDabSink::updateTimingImpl(const KisPaintInformation& info) {
    // ВАЖНО: это значение registerPaintedDab() записывает как текущий тайминг. Если вернуть
    // «выключенный» KisTimingInformation(), аэрозольные оттиски исчезнут после первого оттиска
    // (ошибка, найденная в Блоке 2). Поэтому тайминг всегда считается из настроек кисти.
    if (!m_preset) return KisTimingInformation();
    return m_preset->timing(info);
}

void KritaDabSink::updateSpacing(const KisPaintInformation& info, KisDistanceInformation& distance) {
    if (!m_preset) return;
    // Настройки кисти могли измениться (давление, связь шага с размером) — пересчитываем шаг.
    distance.updateSpacing(m_preset->spacing(info));
}

void KritaDabSink::updateTiming(const KisPaintInformation& info, KisDistanceInformation& distance) {
    if (!m_preset) return;
    distance.updateTiming(m_preset->timing(info));
}

StrokeStepper::StrokeStepper(qreal dabSpacing, qreal timingIntervalMs)
    : m_preset(makeLegacyPreset(dabSpacing, timingIntervalMs))
    , m_sink(&m_preset)
    , m_distance(LONG_TIME, LONG_TIME, 0) {
    resetDistanceInformation(makeInfo(QPointF(), 0.0, 1.0));
}

StrokeStepper::StrokeStepper(const BrushPreset& preset)
    : m_preset(preset)
    , m_sink(&m_preset)
    , m_distance(LONG_TIME, LONG_TIME, 0) {
    resetDistanceInformation(makeInfo(QPointF(), 0.0, 1.0));
}

void StrokeStepper::applyPreset(const BrushPreset& preset) {
    m_preset = preset;
    m_sink.setPreset(&m_preset);
    // Если штрих уже идёт — сразу подхватываем новые шаг и интервал, не сбрасывая накопленное
    // расстояние (mid-stroke смена размера кисти в Krita работает так же).
    if (m_distance.isStarted()) {
        m_distance.updateSpacing(m_preset.spacing(m_last));
        m_distance.updateTiming(m_preset.timing(m_last));
    }
}

void StrokeStepper::setSpacing(qreal dabSpacing) {
    // Поведение Блока 2 сохраняется: нулевой/отрицательный шаг не зацикливает цикл оттисков.
    const qreal safe = (std::isfinite(dabSpacing) && dabSpacing > 0.0) ? dabSpacing : 0.5;
    BrushSpacingSettings settings = m_preset.settings();
    // В Krita шаг — доля размера: переводим пиксели в долю так, чтобы размер кисти не потерялся.
    const qreal significant = std::max(settings.dabWidth, settings.dabHeight);
    settings.spacingValue = (settings.autoSpacingActive || significant <= 0.0) ? safe : safe / significant;
    settings.pressureControlsSize = false;  // постоянный шаг, как в Блоке 2
    applyPreset(BrushPreset(settings));
}

void StrokeStepper::resetDistanceInformation(const KisPaintInformation& info) {
    // Интервал пересчёта спейсинга — из настроек кисти (Krita: KisSpacingOption::usingSpacingUpdates()).
    const BrushSpacingSettings& s = m_preset.settings();
    const qreal spacingUpdateInterval = s.useSpacingUpdates ? s.spacingUpdateIntervalMs : LONG_TIME;

    m_distance = KisDistanceInformation(spacingUpdateInterval, LONG_TIME, 0);
    m_distance.updateSpacing(m_preset.spacing(info));
    m_distance.updateTiming(m_preset.timing(info));
}

QVector<KritaDab> StrokeStepper::begin(const QPointF& pos, qreal timeMs, qreal pressure) {
    m_sink.clear();
    // Свежий KisDistanceInformation на каждый штрих: он копит расстояние и время,
    // и «хвост» предыдущего штриха дал бы первый оттиск не там, где касание.
    m_last = makeInfo(pos, timeMs, pressure);
    resetDistanceInformation(m_last);
    m_totalDabs = 0;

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
