/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 10, наш файл] Адаптер кривой Krita для остальных адаптеров блока.
 *
 *  В Krita кривая «вход → выход» — это `KisCubicCurve` (`libs/image/kis_cubic_curve.h`,
 *  GPL-2.0-or-later, 2005 C. Boemann / 2009 Dmitry Kazakov / 2010 Cyrille Berger):
 *  кубический сплайн по точкам `(x, y)` с необязательным флагом «угол» (`is_corner`),
 *  `value()`, таблицы `floatTransfer(256)`/`uint16Transfer()`, `interpolateLinear()`,
 *  `isIdentity()`/`isConstant()`, строка пресета `toString()`.
 *
 *  Этот файл **не дублирует** математику: класс скопирован целиком и собирается из
 *  `krita/libs/image/kis_cubic_curve.cpp` (сплайн — на `Eigen::SparseLU`, Eigen у нас есть
 *  с Блока 2). Здесь только:
 *    * одно имя для остальных адаптеров (`vt::CubicCurve`) и короткие помощники,
 *      которые нужны нашим опциям кисти;
 *    * защита от пустой и мусорной строки кривой — пресет приходит из файла, который
 *      мог править пользователь (в Krita такой строкой занимается `KisCurveOptionData`).
 *
 *  Почему адаптер, а не переписывание: математика Krita (в том числе «зажим» значения
 *  в [0, 1] и порядок точек сплайна) должна совпадать бит-в-бит, иначе размер оттисков
 *  разойдётся с Krita на нелинейных кривых. Единственное отличие от upstream — поведение
 *  при пустой строке: в Krita это аварийная ситуация (`KIS_SAFE_ASSERT_RECOVER` + identity),
 *  у нас — штатный путь «кривой нет» (`defaultCurve()`), см. `curveFromString()`.
 *
 *  Отклонение от upstream: `KisCurveWidget` (редактор точек, ~400 строк UI) не перенесён,
 *  поэтому кривые в интерфейсе задаются заготовками в родном формате строки Krita,
 *  см. docs/qt/krita-blocks.md §11.
 */
#pragma once

#include <QString>

// `KisCubicCurvePoint` объявлен через `Q_DECLARE_METATYPE`, а `KisCubicCurve` содержит
// `QList` — без этого заголовка они не объявляются на всех компиляторах одинаково.
#include <QList>

#include <kis_cubic_curve.h>

namespace vt {

/** Кривая Krita как есть: `KisCubicCurve` (сплайн + таблицы переноса + строки пресета). */
using CubicCurve = KisCubicCurve;

/** Точка кривой: позиция `(x, y)` и признак «угол» (`is_corner`). */
using CubicCurvePoint = KisCubicCurvePoint;

/**
 * Прямая кривая пресета Krita — строка `0,0;1,1;` (`DEFAULT_CURVE_STRING` в upstream).
 * Именно она означает «сенсор не преобразуется»: `KisCubicCurve::isIdentity()`.
 */
inline QString defaultCurveString() {
    return DEFAULT_CURVE_STRING;
}

/** Кривая по умолчанию (identity): значение проходит через сенсор без изменений. */
inline CubicCurve defaultCurve() {
    return CubicCurve();
}

/**
 * Кривая из строки пресета. Пустая строка — «кривой нет», то есть identity: в Krita
 * пустая строка приходит только при повреждённом пресете, и она тоже даёт identity,
 * но с предупреждением в лог. Здесь это штатный путь, поэтому предупреждения нет.
 */
inline CubicCurve curveFromString(const QString& text) {
    if (text.isEmpty()) return CubicCurve();
    return CubicCurve(text);
}

/** Строка пресета для кривой — родной формат Krita (`x,y[,is_corner];`). */
inline QString curveToString(const CubicCurve& curve) {
    return curve.toString();
}

/** Значение кривой с зажимом входа и выхода в [0, 1] — как `KisCubicCurve::value()`. */
inline qreal curveValue(const CubicCurve& curve, qreal x) {
    return curve.value(x);
}

}  // namespace vt
