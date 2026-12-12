#include "StrokeSpeed.h"

namespace vt {

StrokeSpeed::StrokeSpeed(int smoothWindowMs)
    : m_measurer(smoothWindowMs > 0 ? smoothWindowMs : 1) {
}

void StrokeSpeed::begin() {
    reset();
    m_clock.start();
}

void StrokeSpeed::addPoint(const QPointF& pos) {
    if (!m_haveSample && !m_clock.isValid()) m_clock.start();
    addSample(pos, elapsedMs());
}

void StrokeSpeed::addSample(const QPointF& pos, int timeMs) {
    if (!m_clock.isValid()) m_clock.start();
    // Отрицательное время (часы «назад») Krita не ждёт: она сама проверяет порядок
    // (KIS_SAFE_ASSERT_RECOVER в purgeOldSamples), поэтому подрезаем на входе.
    m_measurer.addSample(pos, timeMs < 0 ? 0 : timeMs);
    m_haveSample = true;
}

int StrokeSpeed::elapsedMs() const {
    return m_clock.isValid() ? static_cast<int>(m_clock.elapsed()) : 0;
}

qreal StrokeSpeed::current() const {
    return m_measurer.currentSpeed();
}

qreal StrokeSpeed::average() const {
    return m_measurer.averageSpeed();
}

qreal StrokeSpeed::max() const {
    return m_measurer.maxSpeed();
}

void StrokeSpeed::reset() {
    m_measurer.reset();
    m_haveSample = false;
    m_clock.invalidate();
}

}  // namespace vt
