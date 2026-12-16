/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 10, наш файл] Мелкая математика кривых кисти, общая для `vt_curve_option` и
 *  `vt_dynamic_sensors`.
 *
 *  Вынесено в отдельный заголовок, чтобы адаптеры не зависели друг от друга по кругу:
 *  `vt_curve_option.h` объявляет сенсоры, `vt_dynamic_sensors.h` нуждается в
 *  преобразованиях значений. Формулы — из Krita:
 *    * `KisDynamicSensor::scalingToAdditive()` / `additiveToScaling()` — inline-статика
 *      класса сенсора в `sensors/KisDynamicSensor.h`;
 *    * `KisAlgebra2D::wrapValue(value, min, max)` — `libs/global/kis_algebra_2d.h`
 *      (там же, где он уже скопирован в Блоке 2).
 */
#pragma once

#include <QtGlobal>

#include <cmath>

#include "kis_algebra_2d.h"

namespace vt {
namespace curve_math {

/** `scaling → additive`: 0..1 ⇒ -1..1 (Krita: `KisDynamicSensor::scalingToAdditive`). */
inline qreal scalingToAdditive(qreal x) {
    return -1.0 + 2.0 * x;
}

/** `additive → scaling`: -1..1 ⇒ 0..1 (Krita: `KisDynamicSensor::additiveToScaling`). */
inline qreal additiveToScaling(qreal x) {
    return 0.5 * (1.0 + x);
}

/**
 * Завернуть значение в [min, max) — Krita: `KisAlgebra2D::wrapValue(value, min, max)`,
 * то есть `wrapValue(value - min, max - min) + min` поверх `fmod`.
 *
 * Отличие от upstream только в защите от вырожденного окна: при `max <= min` деление на
 * ноль дало бы NaN, поэтому возвращается `min` (у Krita такой вызов невозможен — она
 * всегда передаёт -1..1).
 */
inline qreal wrapValue(qreal value, qreal min, qreal max) {
    if (!(max > min)) return min;
    return KisAlgebra2D::wrapValue(value, min, max);
}

}  // namespace curve_math
}  // namespace vt
