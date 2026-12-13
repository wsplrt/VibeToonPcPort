#pragma once

#include <QElapsedTimer>
#include <QPointF>

#include "KisStrokeSpeedMeasurer.h"

namespace vt {

/**
 * Скорость штриха — обёртка над **родным** `KisStrokeSpeedMeasurer` из Krita
 * (`libs/image/brushengine/KisStrokeSpeedMeasurer.cpp`, GPL-2.0-or-later, Блок 1).
 *
 * Krita измеряет скорость в «пикселях на миллисекунду» по подписанному расстоянию с
 * линейной интерполяцией времени между событиями и хранит окно сглаживания. Здесь мы
 * не переписываем арифметику: класс считает всё сам, а обёртка только ведёт время
 * (`QElapsedTimer`) и запоминает, что событие вообще было.
 *
 * Зачем: кривые «скорость → размер/давление/интервал» (следующие блоки) требуют ровно
 * этой величины, а считать её «на глаз» в каждом слое — источник расхождений, как было
 * со спейсингом в раунде 23.
 */
class StrokeSpeed {
public:
    /** `smoothWindowMs` — окно сглаживания Krita (в самой Krita для кистей 40 мс). */
    explicit StrokeSpeed(int smoothWindowMs = 40);

    /** Начать новый штрих: сбрасывает накопленное и запускает часы. */
    void begin();

    /** Учесть точку штриха; время берётся из собственных часов обёртки. */
    void addPoint(const QPointF& pos);

    /** То же, но с явным временем (мс от начала штриха) — так тестируется без таймера. */
    void addSample(const QPointF& pos, int timeMs);

    void reset();

    bool hasSample() const { return m_haveSample; }

    /** Скорость по последнему окну сглаживания (px/мс). */
    qreal current() const;
    /** Средняя скорость от начала штриха (px/мс). */
    qreal average() const;
    /** Максимум, зафиксированный за штрих (px/мс). */
    qreal max() const;

    /** Сколько миллисекунд прошло с начала штриха. */
    int elapsedMs() const;

private:
    KisStrokeSpeedMeasurer m_measurer;
    QElapsedTimer m_clock;
    bool m_haveSample = false;
};

}  // namespace vt
