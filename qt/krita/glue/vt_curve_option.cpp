/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 10, наш файл] Реализация `vt::CurveOption` — порт математики `KisCurveOption.cpp`
 *  (Krita 3e209ff6, GPL-2.0-or-later). См. vt_curve_option.h: там перечислено, что
 *  перенесено дословно, а что заменено.
 */
#include "vt_curve_option.h"

#include <QtGlobal>

#include <algorithm>
#include <cmath>
#include <utility>

#include "kis_paint_information.h"

namespace vt {

namespace curve_option {

CurveMode curveModeFromInt(int mode) {
    switch (mode) {
        case 1:
            return CurveMode::Add;
        case 2:
            return CurveMode::Max;
        case 3:
            return CurveMode::Min;
        case 4:
            return CurveMode::Difference;
        default:
            // В Krita множитель — это ветка `else`, то есть и 0, и любое неизвестное число.
            return CurveMode::Multiply;
    }
}

qreal ValueComponents::sizeLikeValue() const {
    // Krita: offset = hasAbsoluteOffset ? absoluteOffset : 1.0 — именно 1.0, а не 0.0:
    // «нет абсолютного смещения» значит «не менять», а не «обнулить».
    const qreal offset = hasAbsoluteOffset ? absoluteOffset : 1.0;

    const qreal realScalingPart = hasScaling ? scaling : 1.0;
    const qreal realAdditivePart = hasAdditive ? curve_math::additiveToScaling(additive) : 1.0;

    return qBound(minSizeLikeValue,
                  constant * offset * realScalingPart * realAdditivePart,
                  maxSizeLikeValue);
}

qreal ValueComponents::rotationLikeValue(qreal normalizedBaseAngle,
                                         bool absoluteAxesFlipped,
                                         qreal scalingPartCoeff,
                                         bool disableScalingPart) const {
    const qreal offset = !hasAbsoluteOffset ? normalizedBaseAngle
                         : absoluteAxesFlipped ? 0.5 - absoluteOffset
                                               : absoluteOffset;

    const qreal realScalingPart =
        hasScaling && !disableScalingPart ? curve_math::scalingToAdditive(scaling) : 0.0;
    const qreal realAdditivePart = hasAdditive ? additive : 0.0;

    qreal value = curve_math::wrapValue(
        2 * offset + constant * (scalingPartCoeff * realScalingPart + realAdditivePart), -1.0, 1.0);

    // Krita печатает qWarning и возвращает 0: NaN мог бы прийти из NaN-давления планшета.
    if (qIsNaN(value)) return 0.0;

    return value;
}

}  // namespace curve_option

// ---------------------------------------------------------------------------------------
// Порядок обхода сенсоров — как `generateSensors()` в KisCurveOption.cpp.
// ---------------------------------------------------------------------------------------

CurveOption::CurveOption(QString prefix, qreal strength, qreal minValue, qreal maxValue, bool checked)
    : m_prefix(std::move(prefix))
    , m_isChecked(checked)
    , m_strengthValue(std::isfinite(strength) ? strength : 1.0)
    , m_strengthMinValue(std::isfinite(minValue) ? minValue : 0.0)
    , m_strengthMaxValue(std::isfinite(maxValue) ? maxValue : 1.0) {
    // Значения по умолчанию для сенсоров с длиной — из `KisKritaSensorData()` Krita.
    m_sensorLengths.insert(QString::fromLatin1(sensor_id::Fade), 1000);
    m_sensorLengths.insert(QString::fromLatin1(sensor_id::Distance), 30);
    m_sensorLengths.insert(QString::fromLatin1(sensor_id::Time), 30);
    m_sensorPeriodic.insert(QString::fromLatin1(sensor_id::Fade), false);
    m_sensorPeriodic.insert(QString::fromLatin1(sensor_id::Distance), false);
    m_sensorPeriodic.insert(QString::fromLatin1(sensor_id::Time), false);
}

CurveOption::~CurveOption() = default;

CurveOption::CurveOption(const CurveOption& other)
    : m_prefix(other.m_prefix)
    , m_isChecked(other.m_isChecked)
    , m_useSameCurve(other.m_useSameCurve)
    , m_curveMode(other.m_curveMode)
    , m_strengthValue(other.m_strengthValue)
    , m_strengthMinValue(other.m_strengthMinValue)
    , m_strengthMaxValue(other.m_strengthMaxValue)
    , m_commonCurve(other.m_commonCurve)
    , m_sensorCurves(other.m_sensorCurves)
    , m_activeSensors(other.m_activeSensors)
    , m_sensorLengths(other.m_sensorLengths)
    , m_sensorPeriodic(other.m_sensorPeriodic) {
    // Сенсоры — владеющие (`unique_ptr`), поэтому не копируем вектор, а собираем заново
    // из тех же данных: результат детерминирован, состояние сенсоров — только кривая.
    rebuildSensors();
}

CurveOption& CurveOption::operator=(const CurveOption& other) {
    if (this == &other) return *this;

    m_prefix = other.m_prefix;
    m_isChecked = other.m_isChecked;
    m_useSameCurve = other.m_useSameCurve;
    m_curveMode = other.m_curveMode;
    m_strengthValue = other.m_strengthValue;
    m_strengthMinValue = other.m_strengthMinValue;
    m_strengthMaxValue = other.m_strengthMaxValue;
    m_commonCurve = other.m_commonCurve;
    m_sensorCurves = other.m_sensorCurves;
    m_activeSensors = other.m_activeSensors;
    m_sensorLengths = other.m_sensorLengths;
    m_sensorPeriodic = other.m_sensorPeriodic;
    rebuildSensors();

    return *this;
}

CurveOption::CurveOption(CurveOption&& other) noexcept
    : m_prefix(std::move(other.m_prefix))
    , m_isChecked(other.m_isChecked)
    , m_useSameCurve(other.m_useSameCurve)
    , m_curveMode(other.m_curveMode)
    , m_strengthValue(other.m_strengthValue)
    , m_strengthMinValue(other.m_strengthMinValue)
    , m_strengthMaxValue(other.m_strengthMaxValue)
    , m_commonCurve(std::move(other.m_commonCurve))
    , m_sensorCurves(std::move(other.m_sensorCurves))
    , m_activeSensors(std::move(other.m_activeSensors))
    , m_sensorLengths(std::move(other.m_sensorLengths))
    , m_sensorPeriodic(std::move(other.m_sensorPeriodic))
    , m_sensors(std::move(other.m_sensors)) {
    // Вектор сенсоров переносится как есть: у `Sensor` нет состояния, кроме id и кривой.
}

CurveOption& CurveOption::operator=(CurveOption&& other) noexcept {
    if (this == &other) return *this;

    m_prefix = std::move(other.m_prefix);
    m_isChecked = other.m_isChecked;
    m_useSameCurve = other.m_useSameCurve;
    m_curveMode = other.m_curveMode;
    m_strengthValue = other.m_strengthValue;
    m_strengthMinValue = other.m_strengthMinValue;
    m_strengthMaxValue = other.m_strengthMaxValue;
    m_commonCurve = std::move(other.m_commonCurve);
    m_sensorCurves = std::move(other.m_sensorCurves);
    m_activeSensors = std::move(other.m_activeSensors);
    m_sensorLengths = std::move(other.m_sensorLengths);
    m_sensorPeriodic = std::move(other.m_sensorPeriodic);
    m_sensors = std::move(other.m_sensors);

    return *this;
}

void CurveOption::setChecked(bool checked) {
    m_isChecked = checked;
}

void CurveOption::setStrengthValue(qreal value) {
    m_strengthValue = std::isfinite(value) ? value : 1.0;
}

void CurveOption::setValueRange(qreal minValue, qreal maxValue) {
    m_strengthMinValue = std::isfinite(minValue) ? minValue : 0.0;
    m_strengthMaxValue = std::isfinite(maxValue) ? maxValue : 1.0;
}

void CurveOption::setUseSameCurve(bool use) {
    m_useSameCurve = use;
    rebuildSensors();
}

void CurveOption::setCommonCurve(const KisCubicCurve& curve) {
    m_commonCurve = curve;
    rebuildSensors();
}

void CurveOption::setSensorCurve(const QString& sensorId, const KisCubicCurve& curve) {
    m_sensorCurves.insert(sensorId, curve);
    rebuildSensors();
}

KisCubicCurve CurveOption::sensorCurve(const QString& sensorId) const {
    return m_sensorCurves.value(sensorId, KisCubicCurve());
}

void CurveOption::setSensorLength(const QString& sensorId, int length, bool periodic) {
    m_sensorLengths.insert(sensorId, length > 0 ? length : 1);
    m_sensorPeriodic.insert(sensorId, periodic);
    rebuildSensors();
}

int CurveOption::sensorLength(const QString& sensorId) const {
    return m_sensorLengths.value(sensorId, 30);
}

bool CurveOption::sensorPeriodic(const QString& sensorId) const {
    return m_sensorPeriodic.value(sensorId, false);
}

void CurveOption::setActiveSensors(const QStringList& sensors) {
    m_activeSensors = sensors;
    rebuildSensors();
}

void CurveOption::setCurveMode(curve_option::CurveMode mode) {
    m_curveMode = mode;
}

/**
 * Примерка кривой к сенсору: в Krita `KisDynamicSensor` берёт `curveOverride` (общая кривая
 * при `useSameCurve`) или свою `data.curve`, а identity-кривая превращается в `std::nullopt`.
 * Здесь ровно это: кривая передаётся в конструктор сенсора, а признак identity проверяет
 * сам `Sensor` (см. vt_dynamic_sensors.cpp).
 */
void CurveOption::rebuildSensors() {
    m_sensors.clear();

    for (const QString& id : m_activeSensors) {
        KisCubicCurve curve = m_useSameCurve ? m_commonCurve : m_sensorCurves.value(id, KisCubicCurve());

        if (id == QLatin1String(sensor_id::Pressure)) {
            m_sensors.push_back(std::make_unique<dynamic_sensors::PressureSensor>(curve));
        } else if (id == QLatin1String(sensor_id::PressureIn)) {
            m_sensors.push_back(std::make_unique<dynamic_sensors::PressureInSensor>(curve));
        } else if (id == QLatin1String(sensor_id::Speed)) {
            m_sensors.push_back(std::make_unique<dynamic_sensors::SpeedSensor>(curve));
        } else if (id == QLatin1String(sensor_id::Rotation)) {
            m_sensors.push_back(std::make_unique<dynamic_sensors::RotationSensor>(curve));
        } else if (id == QLatin1String(sensor_id::XTilt)) {
            m_sensors.push_back(std::make_unique<dynamic_sensors::XTiltSensor>(curve));
        } else if (id == QLatin1String(sensor_id::YTilt)) {
            m_sensors.push_back(std::make_unique<dynamic_sensors::YTiltSensor>(curve));
        } else if (id == QLatin1String(sensor_id::TiltDirection)) {
            m_sensors.push_back(std::make_unique<dynamic_sensors::TiltDirectionSensor>(curve));
        } else if (id == QLatin1String(sensor_id::TiltElevation)) {
            m_sensors.push_back(std::make_unique<dynamic_sensors::TiltElevationSensor>(curve));
        } else if (id == QLatin1String(sensor_id::Perspective)) {
            m_sensors.push_back(std::make_unique<dynamic_sensors::PerspectiveSensor>(curve));
        } else if (id == QLatin1String(sensor_id::TangentialPressure)) {
            m_sensors.push_back(std::make_unique<dynamic_sensors::TangentialPressureSensor>(curve));
        } else if (id == QLatin1String(sensor_id::Distance)) {
            m_sensors.push_back(std::make_unique<dynamic_sensors::DistanceSensor>(
                sensorLength(id), sensorPeriodic(id), curve));
        } else if (id == QLatin1String(sensor_id::Fade)) {
            m_sensors.push_back(
                std::make_unique<dynamic_sensors::FadeSensor>(sensorLength(id), sensorPeriodic(id), curve));
        } else if (id == QLatin1String(sensor_id::Time)) {
            m_sensors.push_back(
                std::make_unique<dynamic_sensors::TimeSensor>(sensorLength(id), sensorPeriodic(id), curve));
        } else if (id == QLatin1String(sensor_id::DrawingAngle)) {
            m_sensors.push_back(std::make_unique<dynamic_sensors::DrawingAngleSensor>(
                /*lockedAngleMode=*/false, /*angleOffset=*/0.0, curve));
        } else if (id == QLatin1String(sensor_id::FuzzyPerDab)) {
            m_sensors.push_back(std::make_unique<dynamic_sensors::FuzzySensor>(
                /*perStroke=*/false, QString(), curve));
        } else if (id == QLatin1String(sensor_id::FuzzyPerStroke)) {
            // Ключ источника «за штрих» — как в Krita: `<prefix>FuzzyStroke`.
            m_sensors.push_back(std::make_unique<dynamic_sensors::FuzzySensor>(
                /*perStroke=*/true, m_prefix + QStringLiteral("FuzzyStroke"), curve));
        }
        // Неизвестный id игнорируется: в Krita такого сенсора просто нет в наборе.
    }
}

curve_option::ValueComponents CurveOption::computeValueComponents(const KisPaintInformation& info,
                                                                  bool useStrengthValue) const {
    curve_option::ValueComponents components;

    // Пока опция выключена, сенсоры не считаются вовсе — как `if (m_useCurve)` в Krita.
    if (m_isChecked) {
        QVector<qreal> sensorValues;

        for (const auto& sensor : m_sensors) {
            const qreal valueFromCurve = sensor->parameter(info);
            if (sensor->isAdditive()) {
                components.additive += valueFromCurve;
                components.hasAdditive = true;
            } else if (sensor->isAbsoluteRotation()) {
                components.absoluteOffset = valueFromCurve;
                components.hasAbsoluteOffset = true;
            } else {
                sensorValues.append(valueFromCurve);
                components.hasScaling = true;
            }
        }

        if (sensorValues.size() == 1) {
            components.scaling = sensorValues.first();
        } else if (sensorValues.size() > 1) {
            switch (m_curveMode) {
                case curve_option::CurveMode::Add: {
                    qreal sum = 0.0;
                    for (qreal v : sensorValues) sum += v;
                    components.scaling = sum;
                    break;
                }
                case curve_option::CurveMode::Max:
                    components.scaling = *std::max_element(sensorValues.begin(), sensorValues.end());
                    break;
                case curve_option::CurveMode::Min:
                    components.scaling = *std::min_element(sensorValues.begin(), sensorValues.end());
                    break;
                case curve_option::CurveMode::Difference: {
                    const qreal max = *std::max_element(sensorValues.begin(), sensorValues.end());
                    const qreal min = *std::min_element(sensorValues.begin(), sensorValues.end());
                    components.scaling = max - min;
                    break;
                }
                case curve_option::CurveMode::Multiply:
                default: {
                    qreal product = 1.0;
                    for (qreal v : sensorValues) product *= v;
                    components.scaling = product;
                    break;
                }
            }
        }
    }

    if (useStrengthValue) components.constant = m_strengthValue;

    components.minSizeLikeValue = m_strengthMinValue;
    components.maxSizeLikeValue = m_strengthMaxValue;

    return components;
}

qreal CurveOption::computeSizeLikeValue(const KisPaintInformation& info, bool useStrengthValue) const {
    return computeValueComponents(info, useStrengthValue).sizeLikeValue();
}

qreal CurveOption::computeRotationLikeValue(const KisPaintInformation& info,
                                            qreal normalizedBaseAngle,
                                            bool absoluteAxesFlipped,
                                            qreal scalingPartCoeff,
                                            bool disableScalingPart) const {
    // Krita всегда считает поворот со strength: `computeValueComponents(info, true)`.
    const curve_option::ValueComponents components = computeValueComponents(info, true);
    return components.rotationLikeValue(normalizedBaseAngle, absoluteAxesFlipped, scalingPartCoeff,
                                        disableScalingPart);
}

bool CurveOption::isRandom() const {
    for (const QString& id : m_activeSensors) {
        if (id == QLatin1String(sensor_id::FuzzyPerDab) ||
            id == QLatin1String(sensor_id::FuzzyPerStroke)) {
            return true;
        }
    }
    return false;
}

}  // namespace vt
