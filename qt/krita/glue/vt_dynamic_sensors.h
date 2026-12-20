/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 10, наш файл] Сенсоры пера для кривых кисти — порт `KisDynamicSensor`-семейства.
 *
 *  В Krita это `plugins/paintops/libpaintop/sensors/` (GPL-2.0-or-later):
 *    * `KisDynamicSensor.{h,cpp}`      — база: id, кривая, `parameter()` (2022 Dmitry Kazakov);
 *    * `KisDynamicSensors.{h,cpp}`     — простые сенсоры (2006-2022, Cyrille Berger и др.);
 *    * `KisDynamicSensorDistance/Fade/Time/DrawingAngle/Fuzzy.{h,cpp}` — сенсоры с
 *      длиной, углом и случайностью.
 *
 *  Формулы `value()` перенесены **дословно**, включая преобразования кривой в
 *  `parameter()`:
 *    * additive-сенсоры (rotation, tilt direction, fuzzy) — значение сначала переводится
 *      в 0..1 (`additiveToScaling`), прогоняется через кривую и возвращается в -1..1
 *      (`scalingToAdditive`);
 *    * absoluteRotation (drawing angle) — сдвиг на 0.5 и `wrapValue(0, 1)` до и после кривой;
 *    * identity-кривая — значение не трогается вообще (в Krita такая кривая заменяется на
 *      `std::nullopt`, у нас — флаг `hasCurve`).
 *
 *  Отклонения от upstream:
 *    * `KoID` не используется: идентификатор — `QString` из `vt::sensor_id` (см.
 *      vt_curve_option.h), потому что `KoID` тянет `KLocalizedString` и `boost::optional`;
 *    * `KisSensorData`/`KisKritaSensorPack` (XML-сериализация, `KisPropertiesConfiguration`)
 *      не перенесены — данные сенсора (длина, периодичность, угол, режим) задаются
 *      напрямую в конструкторе;
 *    * `KisDynamicSensorFuzzy` использует `KisRandomSource`/`KisPerStrokeRandomSource`
 *      Krita как есть (типы уже скопированы в Блоке 2), без правок.
 */
#pragma once

#include <QString>

#include <kis_paint_information.h>

#include "vt_cubic_curve.h"

namespace vt {
namespace dynamic_sensors {

/**
 * База сенсора — как `KisDynamicSensor`.
 *
 * `parameter(info)` — значение после кривой; `value(info)` — «сырое» значение сенсора.
 * Наследники задают только `value()`, `isAdditive()` и `isAbsoluteRotation()`.
 */
class Sensor {
public:
    /**
     * Два конструктора, а не один: `perStroke ? sensor_id::A : sensor_id::B` даёт
     * `const char*`, и MSVC SI в таком виде не находит `QString(const char*)`
     * (C2665: «no overloaded function could convert all the argument types»).
     */
    explicit Sensor(const char* id, KisCubicCurve curve);
    explicit Sensor(QString id, KisCubicCurve curve);
    virtual ~Sensor();

    Sensor(const Sensor&) = delete;
    Sensor& operator=(const Sensor&) = delete;

    const QString& id() const { return m_id; }

    /** Значение сенсора после кривой (Krita: `KisDynamicSensor::parameter`). */
    qreal parameter(const KisPaintInformation& info) const;

    virtual bool isAdditive() const;
    virtual bool isAbsoluteRotation() const;

protected:
    /** «Сырое» значение сенсора (Krita: `KisDynamicSensor::value`). */
    virtual qreal value(const KisPaintInformation& info) const = 0;

    /** Кривая сенсора; `nullptr` — кривая identity, значение не преобразуется. */
    const KisCubicCurve* curve() const { return m_hasCurve ? &m_curve : nullptr; }

private:
    QString m_id;
    KisCubicCurve m_curve;
    bool m_hasCurve = false;
};

/** Сенсор «Speed»: скорость в px/мс (Krita: `KisDynamicSensorSpeed`). */
class SpeedSensor : public Sensor {
public:
    explicit SpeedSensor(KisCubicCurve curve = KisCubicCurve());

protected:
    qreal value(const KisPaintInformation& info) const override;
};

/** Сенсор «Rotation»: поворот пера / 180 (Krita: `KisDynamicSensorRotation`, additive). */
class RotationSensor : public Sensor {
public:
    explicit RotationSensor(KisCubicCurve curve = KisCubicCurve());

    bool isAdditive() const override { return true; }

protected:
    qreal value(const KisPaintInformation& info) const override;
};

/** Сенсор «Pressure»: давление 0..1 (Krita: `KisDynamicSensorPressure`). */
class PressureSensor : public Sensor {
public:
    explicit PressureSensor(KisCubicCurve curve = KisCubicCurve());

protected:
    qreal value(const KisPaintInformation& info) const override;
};

/**
 * Сенсор «PressureIn»: максимум давления за штрих (Krita: `KisDynamicSensorPressureIn`).
 * В режиме наведения пера над холстом — 0.
 */
class PressureInSensor : public Sensor {
public:
    explicit PressureInSensor(KisCubicCurve curve = KisCubicCurve());

protected:
    qreal value(const KisPaintInformation& info) const override;
};

/** Сенсор «X-Tilt»: 1 - |наклон по X| / 60 (Krita: `KisDynamicSensorXTilt`). */
class XTiltSensor : public Sensor {
public:
    explicit XTiltSensor(KisCubicCurve curve = KisCubicCurve());

protected:
    qreal value(const KisPaintInformation& info) const override;
};

/** Сенсор «Y-Tilt»: 1 - |наклон по Y| / 60 (Krita: `KisDynamicSensorYTilt`). */
class YTiltSensor : public Sensor {
public:
    explicit YTiltSensor(KisCubicCurve curve = KisCubicCurve());

protected:
    qreal value(const KisPaintInformation& info) const override;
};

/** Сенсор «Tilt direction» (`ascension`), additive (Krita: `KisDynamicSensorTiltDirection`). */
class TiltDirectionSensor : public Sensor {
public:
    explicit TiltDirectionSensor(KisCubicCurve curve = KisCubicCurve());

    bool isAdditive() const override { return true; }

protected:
    qreal value(const KisPaintInformation& info) const override;
};

/** Сенсор «Tilt elevation» (`declination`) (Krita: `KisDynamicSensorTiltElevation`). */
class TiltElevationSensor : public Sensor {
public:
    explicit TiltElevationSensor(KisCubicCurve curve = KisCubicCurve());

protected:
    qreal value(const KisPaintInformation& info) const override;
};

/** Сенсор «Perspective» (Krita: `KisDynamicSensorPerspective`). */
class PerspectiveSensor : public Sensor {
public:
    explicit PerspectiveSensor(KisCubicCurve curve = KisCubicCurve());

protected:
    qreal value(const KisPaintInformation& info) const override;
};

/** Сенсор «Tangential pressure» (колесо аэрографа) (Krita: `KisDynamicSensorTangentialPressure`). */
class TangentialPressureSensor : public Sensor {
public:
    explicit TangentialPressureSensor(KisCubicCurve curve = KisCubicCurve());

protected:
    qreal value(const KisPaintInformation& info) const override;
};

/**
 * Сенсор «Distance»: пройденный путь / длина, с периодом при `periodic`
 * (Krita: `KisDynamicSensorDistance`, по умолчанию длина 30 px).
 */
class DistanceSensor : public Sensor {
public:
    DistanceSensor(int length, bool periodic, KisCubicCurve curve = KisCubicCurve());

protected:
    qreal value(const KisPaintInformation& info) const override;

private:
    int m_length;
    bool m_periodic;
};

/**
 * Сенсор «Fade»: номер оттиска / длина (Krita: `KisDynamicSensorFade`, по умолчанию 1000
 * оттисков — то есть «плавное появление» на длинном штрихе).
 */
class FadeSensor : public Sensor {
public:
    FadeSensor(int length, bool periodic, KisCubicCurve curve = KisCubicCurve());

protected:
    qreal value(const KisPaintInformation& info) const override;

private:
    int m_length;
    bool m_periodic;
};

/**
 * Сенсор «Time»: время от начала штриха / длина, в мс
 * (Krita: `KisDynamicSensorTime`, по умолчанию 30 мс).
 */
class TimeSensor : public Sensor {
public:
    TimeSensor(int length, bool periodic, KisCubicCurve curve = KisCubicCurve());

protected:
    qreal value(const KisPaintInformation& info) const override;

private:
    int m_length;
    bool m_periodic;
};

/**
 * Сенсор «Drawing angle»: направление штриха, нормированное в 0..1
 * (Krita: `KisDynamicSensorDrawingAngle`, absolute rotation).
 *
 * @param lockedAngleMode использовать зафиксированный угол (Krita: `lockedAngleMode`);
 * @param angleOffset     смещение в градусах (Krita: `angleOffset`).
 */
class DrawingAngleSensor : public Sensor {
public:
    DrawingAngleSensor(bool lockedAngleMode, qreal angleOffset,
                       KisCubicCurve curve = KisCubicCurve());

    bool isAbsoluteRotation() const override { return true; }

protected:
    qreal value(const KisPaintInformation& info) const override;

private:
    bool m_lockedAngleMode;
    qreal m_angleOffset;
};

/**
 * Сенсоры «Fuzzy» (случайное значение -1..1, additive) — за оттиск и за штрих
 * (Krita: `KisDynamicSensorFuzzyPerDab` / `KisDynamicSensorFuzzyPerStroke`).
 *
 * В Krita случайное число берётся из `KisRandomSource`/`KisPerStrokeRandomSource`
 * у `KisPaintInformation`; ключ для «за штрих» — `<префикс опции>FuzzyStroke`, поэтому
 * разные опции (размер, непрозрачность) получают разные последовательности.
 */
class FuzzySensor : public Sensor {
public:
    /**
     * @param perStroke             true — одно значение на штрих, false — на оттиск;
     * @param perStrokeRandomSourceKey ключ источника «за штрих» (в Krita:
     *                              `<prefix>FuzzyStroke`).
     */
    FuzzySensor(bool perStroke, const QString& perStrokeRandomSourceKey,
                KisCubicCurve curve = KisCubicCurve());

    bool isAdditive() const override { return true; }

protected:
    qreal value(const KisPaintInformation& info) const override;

private:
    bool m_perStroke;
    QString m_perStrokeRandomSourceKey;
};

}  // namespace dynamic_sensors
}  // namespace vt
