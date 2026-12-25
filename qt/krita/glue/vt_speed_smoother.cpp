/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 10, наш файл] Реализация `vt::FilteredRollingMean` и `vt::SpeedSmoother` —
 *  см. vt_speed_smoother.h и отклонения там же.
 */
#include "vt_speed_smoother.h"

#include <QElapsedTimer>

#include <algorithm>
#include <cmath>

namespace vt {

FilteredRollingMean::FilteredRollingMean(int windowSize, qreal effectivePortion)
    : m_windowSize(windowSize > 0 ? windowSize : 1)
    , m_effectivePortion(std::clamp(std::isfinite(effectivePortion) ? effectivePortion : qreal(0.0),
                                    qreal(0.0), qreal(1.0))) {
}

void FilteredRollingMean::addValue(qreal value) {
    // O(1), как boost::circular_buffer::push_back: места нет — вытесняем самое старое.
    if (m_values.size() >= m_windowSize) {
        m_values.remove(0);
    }
    m_values.append(value);
}

qreal FilteredRollingMean::filteredMean() const {
    if (m_values.isEmpty()) return 0.0;

    // Ровно как KisFilteredRollingMean::filteredMean(): «полезных» элементов не меньше
    // одного, остальные делятся на два хвоста — снизу и сверху.
    const int usefulElements = qMax(1, qRound(m_effectivePortion * m_values.size()));
    const int cutOffTotal = int(m_values.size()) - usefulElements;

    if (cutOffTotal <= 0) {
        qreal sum = 0.0;
        for (qreal v : m_values) sum += v;
        return sum / m_values.size();
    }

    const int cutMin = qRound(0.5 * cutOffTotal);
    const int cutMax = cutOffTotal - cutMin;

    // `QVarLengthArray` не имеет конструктора (данные, количество) — в отличие от `QVector`.
    // Копируем вручную (значений не больше kMaxHistory = 512, буфер на 64 — как у upstream).
    QVarLengthArray<qreal, 64> sorted;
    sorted.reserve(int(m_values.size()));
    for (qreal v : m_values) sorted.append(v);
    std::sort(sorted.begin(), sorted.end());

    qreal sum = 0.0;
    for (int i = cutMin; i < sorted.size() - cutMax; ++i) sum += sorted[i];
    const int num = int(sorted.size()) - cutMax - cutMin;
    return num > 0 ? sum / num : 0.0;
}

bool FilteredRollingMean::isEmpty() const {
    return m_values.isEmpty();
}

SpeedSmoother::SpeedSmoother(int numSmoothingSamples, bool useTimestamps)
    : m_useTimestamps(useTimestamps)
    , m_numSmoothingSamples(numSmoothingSamples > 0 ? numSmoothingSamples : 1) {
}

void SpeedSmoother::setNumSmoothingSamples(int samples) {
    m_numSmoothingSamples = samples > 0 ? samples : 1;
}

void SpeedSmoother::clear() {
    m_distances.clear();
    m_distances.append(DistancePoint{0.0, 0.0});
    m_lastPoint = QPointF();
    m_lastTime = 0.0;
    m_lastSpeed = 0.0;
}

qreal SpeedSmoother::nextSpeed(const QPointF& pt, qreal timestamp) {
    // При `useTimestamps == false` время берём из собственных монотонных часов — как
    // `m_d->timer.nsecsElapsed()` в Krita. Статический таймер на процесс: он не влияет на
    // результат, важна только разница между событиями.
    qreal time = timestamp;
    if (!m_useTimestamps) {
        static QElapsedTimer clock;
        if (!clock.isValid()) clock.start();
        time = qreal(clock.nsecsElapsed()) / 1000000.0;
    }
    return nextSpeedImpl(pt, time);
}

qreal SpeedSmoother::nextSpeedImpl(const QPointF& pt, qreal time) {
    if (m_lastPoint.isNull()) {
        m_lastPoint = pt;
        m_lastTime = time;
        m_lastSpeed = 0.0;
        return 0.0;
    }

    const qreal dx = pt.x() - m_lastPoint.x();
    const qreal dy = pt.y() - m_lastPoint.y();
    const qreal dist = std::hypot(dx, dy);

    // Перо «прыгнуло» на то же место — это не движение, а повторное событие (в Krita так
    // ведут себя Android-планшеты). Скорость не пересчитываем.
    if (qFuzzyIsNull(dist)) return m_lastSpeed;

    const qreal timeDiff = time - m_lastTime;
    // Отрицательный интервал (часы «назад», события вне порядка) в среднее не пускаем:
    // Krita проверяет порядок в KIS_SAFE_ASSERT_RECOVER, у нас — просто пропуск.
    if (timeDiff > 0.0) m_timeDiffsMean.addValue(timeDiff);
    const qreal avgTimeDiff = m_timeDiffsMean.filteredMean();

    m_lastPoint = pt;
    m_lastTime = time;

    if (m_distances.size() >= kMaxHistory) m_distances.remove(0);
    m_distances.append(DistancePoint{dist, time});

    qreal totalDistance = 0.0;
    qreal totalTime = 0.0;
    int itemsSearched = 0;

    for (int i = int(m_distances.size()) - 1; i >= 0; --i) {
        ++itemsSearched;
        totalDistance += m_distances[i].distance;

        // Отметки времени планшета ненадёжны: время набираем по средней частоте событий.
        totalTime += avgTimeDiff;

        if (itemsSearched > m_numSmoothingSamples && totalDistance > kMinTrackingDistance) {
            break;
        }
    }

    if (totalTime > 0.0 && totalDistance > kMinTrackingDistance) {
        m_lastSpeed = totalDistance / totalTime;
    }

    return m_lastSpeed;
}

}  // namespace vt
