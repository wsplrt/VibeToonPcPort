/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 10, наш файл] Параметры кисти из кривых сенсоров — порт `KisCurveOption`.
 *
 *  В Krita это `plugins/paintops/libpaintop/KisCurveOption.{h,cpp}` (GPL-2.0-or-later,
 *  2008 Boudewijn Rempt / 2011 Silvio Heinrich / 2022 Dmitry Kazakov) и
 *  `libs/image/kis_cubic_curve.h` для самой кривой. Сюда перенесена **только математика**
 *  (см. vt_curve_option.cpp), а сама кривая скопирована как есть (`kis_cubic_curve.*`).
 *
 *  Что перенесено дословно:
 *    * `ValueComponents` (constant / scaling / additive / absoluteOffset + флаги);
 *    * `sizeLikeValue()`     = qBound(min, constant * offset * scaling * additiveToScaling(additive));
 *    * `rotationLikeValue()` = wrapValue(2*offset + constant * (k*scaling + additive), -1, 1);
 *    * обход сенсоров и агрегация по `curveMode`: 0 multiply (по умолчанию), 1 add,
 *      2 max, 3 min, 4 difference;
 *    * `scalingToAdditive()` / `additiveToScaling()` — из `KisDynamicSensor`.
 *
 *  Что **не** перенесено (и почему):
 *    * `KisCurveOptionDataCommon`/`KisCurveOptionData`/`KisKritaSensorPack`/`KisSensorData`:
 *      они тянут `kis_paintop_option.h` → `KisPropertiesConfiguration`, `kis_types.h`, lager
 *      (в снимке Krita нет `lager/*.hpp`) и XML-префиксы опций paintop'а. У нас значения
 *      задаются напрямую (`setStrengthValue`, `setCommonCurve`, …);
 *    * фабрика `generateSensors()` заменена явным списком (`setActiveSensors`), но
 *      **порядок обхода сохранён** — он влияет на float-арифметику произведения/суммы.
 *
 *  Сохранены и «странности» upstream, которые легко потерять при переписывании:
 *    * при одном scaling-сенсоре значение берётся как есть, а не «умножается на 1.0»;
 *    * `sizeLikeValue()` при отсутствии absoluteOffset умножает на 1.0, а не на 0;
 *    * `qBound` в конце, поэтому strength не выводит параметр за [min, max];
 *    * `curveMode` вне 1..4 (в том числе 0) — multiply.
 */
#pragma once

#include <QHash>
#include <QString>
#include <QStringList>

#include <kis_paint_information.h>

#include <memory>
#include <vector>

#include "vt_cubic_curve.h"
#include "vt_curve_math.h"
#include "vt_dynamic_sensors.h"

namespace vt {

/**
 * Идентификаторы сенсоров Krita — строки пресета.
 *
 * В Krita это `KoID`-константы из `plugins/paintops/libpaintop/KisDynamicSensorIds.h`
 * (GPL-2.0-or-later, 2023 Dmitry Kazakov). Здесь `constexpr const char*` с теми же
 * значениями: именно они попадают в пресеты, поэтому совпадение обязательно.
 * Локализованные имена (`ki18nc`) не переносились — каталогов переводов KDE у нас нет.
 *
 * Два имени исторические: «Tilt direction» пишется как `ascension`, «Tilt elevation» —
 * как `declination` (совместимость со старыми пресетами, см. upstream).
 */
namespace sensor_id {
constexpr const char* FuzzyPerDab = "fuzzy";
constexpr const char* FuzzyPerStroke = "fuzzystroke";
constexpr const char* Speed = "speed";
constexpr const char* Fade = "fade";
constexpr const char* Distance = "distance";
constexpr const char* Time = "time";
constexpr const char* DrawingAngle = "drawingangle";
constexpr const char* Rotation = "rotation";
constexpr const char* Pressure = "pressure";
constexpr const char* PressureIn = "pressurein";
constexpr const char* XTilt = "xtilt";
constexpr const char* YTilt = "ytilt";
constexpr const char* TiltDirection = "ascension";
constexpr const char* TiltElevation = "declination";
constexpr const char* Perspective = "perspective";
constexpr const char* TangentialPressure = "tangentialpressure";
constexpr const char* SensorsList = "sensorslist";
}  // namespace sensor_id

namespace curve_option {

/** Режимы агрегации нескольких scaling-сенсоров (Krita: `curveMode`). */
enum class CurveMode {
    Multiply = 0,
    Add = 1,
    Max = 2,
    Min = 3,
    Difference = 4,
};

/** Привести произвольное число к режиму: всё, что не 1..4, — multiply (как в Krita). */
CurveMode curveModeFromInt(int mode);

/**
 * Компоненты значения параметра — как `KisCurveOption::ValueComponents`.
 *
 *   * scaling        — агрегат scaling-сенсоров (давление, скорость, …);
 *   * additive       — сумма additive-сенсоров (rotation, tilt direction, fuzzy);
 *   * absoluteOffset — абсолютный поворот (drawing angle, absolute rotation);
 *   * constant       — strength опции (обычно 1.0).
 */
struct ValueComponents {
    qreal constant = 1.0;
    qreal scaling = 1.0;
    qreal additive = 0.0;
    qreal absoluteOffset = 0.0;
    bool hasAbsoluteOffset = false;
    bool hasScaling = false;
    bool hasAdditive = false;
    qreal minSizeLikeValue = 0.0;
    qreal maxSizeLikeValue = 1.0;

    /** Значение «как размер»: qBound(min, constant*offset*scaling*additiveToScaling(additive)). */
    qreal sizeLikeValue() const;

    /**
     * Значение «как поворот»: wrapValue(2*offset + constant*(k*scaling + additive), -1, 1).
     *
     * @param normalizedBaseAngle базовый поворот, нормированный в [0, 1];
     * @param absoluteAxesFlipped зеркальный холст (в upstream — поправка 0.5 - offset);
     * @param scalingPartCoeff    вес scaling-части (у Krita 0 или 1 для разных кистей);
     * @param disableScalingPart  true — scaling-часть игнорируется.
     */
    qreal rotationLikeValue(qreal normalizedBaseAngle,
                            bool absoluteAxesFlipped,
                            qreal scalingPartCoeff,
                            bool disableScalingPart) const;
};

}  // namespace curve_option

/**
 * Опция кисти, зависящая от сенсоров — «размер от давления», «непрозрачность от скорости»
 * и т.п. (Krita: `KisCurveOption`).
 *
 * Отличие от upstream: сенсоры не создаются фабрикой из XML-данных paintop'а, а задаются
 * списком имён; кривая — общая (`useSameCurve`) или персональная для сенсора.
 */
class CurveOption {
public:
    /**
     * @param prefix    префикс ключей в пресете Krita (`Size`, `Opacity`, …);
     * @param strength  сила влияния (`strengthValue`, обычно 1.0);
     * @param minValue  нижняя граница результата (`strengthMinValue`);
     * @param maxValue  верхняя граница результата (`strengthMaxValue`);
     * @param checked   опция включена (`isChecked`).
     */
    explicit CurveOption(QString prefix = QString(),
                         qreal strength = 1.0,
                         qreal minValue = 0.0,
                         qreal maxValue = 1.0,
                         bool checked = true);

    ~CurveOption();

    /**
     * Копирование разрешено (в отличие от `KisCurveOption`, который живёт в paintop'е
     * и не копируется): `vt::BrushPreset` — значение, он копируется при смене пресета
     * (`StrokeStepper::applyPreset`) и в тестах. Сенсоры при копировании собираются
     * заново из скопированных данных (`rebuildSensors()`), поэтому указатели не делятся.
     */
    CurveOption(const CurveOption& other);
    CurveOption& operator=(const CurveOption& other);
    CurveOption(CurveOption&& other) noexcept;
    CurveOption& operator=(CurveOption&& other) noexcept;

    const QString& prefix() const { return m_prefix; }
    bool isChecked() const { return m_isChecked; }
    void setChecked(bool checked);

    qreal strengthValue() const { return m_strengthValue; }
    void setStrengthValue(qreal value);
    qreal strengthMinValue() const { return m_strengthMinValue; }
    qreal strengthMaxValue() const { return m_strengthMaxValue; }
    void setValueRange(qreal minValue, qreal maxValue);

    /** Общая кривая для всех сенсоров (Krita: `useSameCurve` + `commonCurve`). */
    bool useSameCurve() const { return m_useSameCurve; }
    void setUseSameCurve(bool use);
    void setCommonCurve(const KisCubicCurve& curve);
    const KisCubicCurve& commonCurve() const { return m_commonCurve; }

    /** Кривая конкретного сенсора (действует, если `useSameCurve() == false`). */
    void setSensorCurve(const QString& sensorId, const KisCubicCurve& curve);
    KisCubicCurve sensorCurve(const QString& sensorId) const;

    /**
     * Длина для сенсоров fade / distance / time — из upstream
     * `KisSensorWithLengthData{length, isPeriodic}`. Значения по умолчанию — как в Krita:
     * fade 1000 оттисков, distance 30 px, time 30 мс, `isPeriodic = false`.
     */
    void setSensorLength(const QString& sensorId, int length, bool periodic = false);
    int sensorLength(const QString& sensorId) const;
    bool sensorPeriodic(const QString& sensorId) const;

    /** Активные сенсоры в порядке upstream (см. `computeValueComponents`). */
    const QStringList& activeSensors() const { return m_activeSensors; }
    void setActiveSensors(const QStringList& sensors);

    curve_option::CurveMode curveMode() const { return m_curveMode; }
    void setCurveMode(curve_option::CurveMode mode);
    void setCurveModeFromInt(int mode) { setCurveMode(curve_option::curveModeFromInt(mode)); }

    /** Компоненты значения для состояния пера (Krita: `computeValueComponents`). */
    curve_option::ValueComponents computeValueComponents(const KisPaintInformation& info,
                                                         bool useStrengthValue = true) const;

    /** Значение «как размер» (Krita: `computeSizeLikeValue`). */
    qreal computeSizeLikeValue(const KisPaintInformation& info, bool useStrengthValue = true) const;

    /** Значение «как поворот» (Krita: `computeRotationLikeValue`). */
    qreal computeRotationLikeValue(const KisPaintInformation& info,
                                   qreal normalizedBaseAngle,
                                   bool absoluteAxesFlipped = false,
                                   qreal scalingPartCoeff = 1.0,
                                   bool disableScalingPart = false) const;

    /** Есть ли среди активных сенсоров случайный (fuzzy) — в Krita `isRandom()`. */
    bool isRandom() const;

private:
    void rebuildSensors();

    QString m_prefix;
    bool m_isChecked = true;
    bool m_useSameCurve = true;
    curve_option::CurveMode m_curveMode = curve_option::CurveMode::Multiply;
    qreal m_strengthValue = 1.0;
    qreal m_strengthMinValue = 0.0;
    qreal m_strengthMaxValue = 1.0;
    KisCubicCurve m_commonCurve;
    QHash<QString, KisCubicCurve> m_sensorCurves;
    QStringList m_activeSensors;
    QHash<QString, int> m_sensorLengths;
    QHash<QString, bool> m_sensorPeriodic;
    std::vector<std::unique_ptr<dynamic_sensors::Sensor>> m_sensors;
};

}  // namespace vt
