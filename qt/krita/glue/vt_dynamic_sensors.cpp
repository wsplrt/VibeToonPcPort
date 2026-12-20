/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 10, наш файл] Реализация сенсоров — см. vt_dynamic_sensors.h и отклонения там же.
 *
 *  Все формулы `value()` — из Krita `3e209ff6`:
 *    sensors/KisDynamicSensors.h, sensors/KisDynamicSensorDistance.cpp,
 *    KisDynamicSensorFade.cpp, KisDynamicSensorTime.cpp,
 *    KisDynamicSensorDrawingAngle.cpp, KisDynamicSensorFuzzy.cpp
 */
#include "vt_dynamic_sensors.h"

#include <QtMath>

#include <algorithm>
#include <cmath>

#include "kis_algebra_2d.h"
#include "kis_paint_information.h"
#include "vt_curve_math.h"
#include "vt_curve_option.h"

namespace vt {
namespace dynamic_sensors {

// ---------------------------------------------------------------------------------------
// База: кривая сенсора и преобразования (KisDynamicSensor::parameter)
// ---------------------------------------------------------------------------------------

Sensor::Sensor(const char* id, KisCubicCurve curve)
    : Sensor(QString::fromLatin1(id), std::move(curve)) {
}

Sensor::Sensor(QString id, KisCubicCurve curve)
    : m_id(std::move(id))
    , m_curve(std::move(curve))
    // В Krita identity-кривая заменяется на std::nullopt в конструкторе сенсора:
    // `if (m_curve->isIdentity()) m_curve = std::nullopt;`
    , m_hasCurve(!m_curve.isIdentity()) {
}

Sensor::~Sensor() = default;

bool Sensor::isAdditive() const {
    return false;
}

bool Sensor::isAbsoluteRotation() const {
    return false;
}

qreal Sensor::parameter(const KisPaintInformation& info) const {
    const qreal val = value(info);
    if (!m_hasCurve) return val;

    // Krita: additive → additiveToScaling, absoluteRotation → wrapValue(val + 0.5, 0, 1),
    // остальные — как есть. Затем кривая через таблицу на 256 значений и обратно.
    qreal scaledVal = isAdditive()          ? curve_math::additiveToScaling(val)
                      : isAbsoluteRotation() ? KisAlgebra2D::wrapValue(val + 0.5, 0.0, 1.0)
                                             : val;

    const QVector<qreal> transfer = m_curve.floatTransfer(256);
    scaledVal = KisCubicCurve::interpolateLinear(scaledVal, transfer);

    return isAdditive()          ? curve_math::scalingToAdditive(scaledVal)
           : isAbsoluteRotation() ? KisAlgebra2D::wrapValue(scaledVal + 0.5, 0.0, 1.0)
                                  : scaledVal;
}

// ---------------------------------------------------------------------------------------
// Простые сенсоры (KisDynamicSensors.h)
// ---------------------------------------------------------------------------------------

SpeedSensor::SpeedSensor(KisCubicCurve curve) : Sensor(QString::fromLatin1(sensor_id::Speed), std::move(curve)) {
}

qreal SpeedSensor::value(const KisPaintInformation& info) const {
    return info.drawingSpeed();
}

RotationSensor::RotationSensor(KisCubicCurve curve)
    : Sensor(QString::fromLatin1(sensor_id::Rotation), std::move(curve)) {
}

qreal RotationSensor::value(const KisPaintInformation& info) const {
    return info.rotation() / 180.0;
}

PressureSensor::PressureSensor(KisCubicCurve curve)
    : Sensor(QString::fromLatin1(sensor_id::Pressure), std::move(curve)) {
}

qreal PressureSensor::value(const KisPaintInformation& info) const {
    return info.pressure();
}

PressureInSensor::PressureInSensor(KisCubicCurve curve)
    : Sensor(QString::fromLatin1(sensor_id::PressureIn), std::move(curve)) {
}

qreal PressureInSensor::value(const KisPaintInformation& info) const {
    return !info.isHoveringMode() ? info.maxPressure() : 0.0;
}

XTiltSensor::XTiltSensor(KisCubicCurve curve) : Sensor(QString::fromLatin1(sensor_id::XTilt), std::move(curve)) {
}

qreal XTiltSensor::value(const KisPaintInformation& info) const {
    return 1.0 - std::fabs(info.xTilt()) / 60.0;
}

YTiltSensor::YTiltSensor(KisCubicCurve curve) : Sensor(QString::fromLatin1(sensor_id::YTilt), std::move(curve)) {
}

qreal YTiltSensor::value(const KisPaintInformation& info) const {
    return 1.0 - std::fabs(info.yTilt()) / 60.0;
}

TiltDirectionSensor::TiltDirectionSensor(KisCubicCurve curve)
    : Sensor(QString::fromLatin1(sensor_id::TiltDirection), std::move(curve)) {
}

qreal TiltDirectionSensor::value(const KisPaintInformation& info) const {
    return curve_math::scalingToAdditive(KisPaintInformation::tiltDirection(info, true));
}

TiltElevationSensor::TiltElevationSensor(KisCubicCurve curve)
    : Sensor(QString::fromLatin1(sensor_id::TiltElevation), std::move(curve)) {
}

qreal TiltElevationSensor::value(const KisPaintInformation& info) const {
    return KisPaintInformation::tiltElevation(info, 60.0, 60.0, true);
}

PerspectiveSensor::PerspectiveSensor(KisCubicCurve curve)
    : Sensor(QString::fromLatin1(sensor_id::Perspective), std::move(curve)) {
}

qreal PerspectiveSensor::value(const KisPaintInformation& info) const {
    return info.perspective();
}

TangentialPressureSensor::TangentialPressureSensor(KisCubicCurve curve)
    : Sensor(QString::fromLatin1(sensor_id::TangentialPressure), std::move(curve)) {
}

qreal TangentialPressureSensor::value(const KisPaintInformation& info) const {
    return info.tangentialPressure();
}

// ---------------------------------------------------------------------------------------
// Сенсоры с длиной: distance / fade / time
// ---------------------------------------------------------------------------------------

namespace {
/** Длина 0 или отрицательная в делении дала бы inf/NaN — в Krita длина приходит из XML. */
int sanitizedLength(int length) {
    return length > 0 ? length : 1;
}
}  // namespace

DistanceSensor::DistanceSensor(int length, bool periodic, KisCubicCurve curve)
    : Sensor(QString::fromLatin1(sensor_id::Distance), std::move(curve))
    , m_length(sanitizedLength(length))
    , m_periodic(periodic) {
}

qreal DistanceSensor::value(const KisPaintInformation& info) const {
    if (info.isHoveringMode()) return 1.0;

    const qreal distance = m_periodic ? std::fmod(info.totalStrokeLength(), qreal(m_length))
                                      : std::min(info.totalStrokeLength(), qreal(m_length));

    return distance / m_length;
}

FadeSensor::FadeSensor(int length, bool periodic, KisCubicCurve curve)
    : Sensor(QString::fromLatin1(sensor_id::Fade), std::move(curve))
    , m_length(sanitizedLength(length))
    , m_periodic(periodic) {
}

qreal FadeSensor::value(const KisPaintInformation& info) const {
    if (info.isHoveringMode()) return 1.0;

    const int currentValue =
        m_periodic ? info.currentDabSeqNo() % m_length : qMin(info.currentDabSeqNo(), m_length);

    return qreal(currentValue) / m_length;
}

TimeSensor::TimeSensor(int length, bool periodic, KisCubicCurve curve)
    : Sensor(QString::fromLatin1(sensor_id::Time), std::move(curve))
    , m_length(sanitizedLength(length))
    , m_periodic(periodic) {
}

qreal TimeSensor::value(const KisPaintInformation& info) const {
    if (info.isHoveringMode()) return 1.0;

    const qreal currentTime = m_periodic ? std::fmod(info.currentTime(), qreal(m_length))
                                         : std::min(info.currentTime(), qreal(m_length));

    return currentTime / qreal(m_length);
}

// ---------------------------------------------------------------------------------------
// Угол и случайность
// ---------------------------------------------------------------------------------------

DrawingAngleSensor::DrawingAngleSensor(bool lockedAngleMode, qreal angleOffset, KisCubicCurve curve)
    : Sensor(QString::fromLatin1(sensor_id::DrawingAngle), std::move(curve))
    , m_lockedAngleMode(lockedAngleMode)
    , m_angleOffset(angleOffset) {
}

qreal DrawingAngleSensor::value(const KisPaintInformation& info) const {
    // Krita: «so that we are in 0.0..1.0» — 0.5 + угол/(2π) + смещение в градусах.
    qreal ret = 0.5 + info.drawingAngle(m_lockedAngleMode) / (2.0 * M_PI) + m_angleOffset / 360.0;

    // Смещение могло вывести за 1.0 — upstream вычитает ровно один оборот.
    if (ret > 1.0) ret -= 1.0;

    return ret;
}

FuzzySensor::FuzzySensor(bool perStroke, const QString& perStrokeRandomSourceKey, KisCubicCurve curve)
    : Sensor(QString::fromLatin1(perStroke ? sensor_id::FuzzyPerStroke : sensor_id::FuzzyPerDab),
             std::move(curve))
    , m_perStroke(perStroke)
    , m_perStrokeRandomSourceKey(perStrokeRandomSourceKey) {
}

qreal FuzzySensor::value(const KisPaintInformation& info) const {
    qreal result = 0.0;

    if (!info.isHoveringMode()) {
        result = m_perStroke ? info.perStrokeRandomSource()->generateNormalized(m_perStrokeRandomSourceKey)
                             : info.randomSource()->generateNormalized();
        // 0..1 → -1..1: fuzzy-сенсор additive, как в Krita.
        result = 2.0 * result - 1.0;
    }

    return result;
}

}  // namespace dynamic_sensors
}  // namespace vt
