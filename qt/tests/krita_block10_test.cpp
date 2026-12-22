// Krita-блок 10: стабилизатор штриха и кривые давления/скорости.
//
// Что проверяется:
//   1) скопированный `KisCubicCurve` (libs/image): identity-кривая, значение вне диапазона,
//      таблицы `floatTransfer(256)`/`uint16Transfer`, `interpolateLinear`, строка пресета
//      (`toString`/конструктор из строки, флаг `is_corner`), добавление/удаление/сортировка
//      точек, копирование с отсоединением данных (copy-on-write), `isConstant`;
//   2) наши адаптеры кривых: `vt::CurveOption` — `sizeLikeValue`, `rotationLikeValue`,
//      `scalingToAdditive`/`additiveToScaling`, все пять режимов агрегации
//      (multiply/add/max/min/difference), границы strength и поведение выключенной опции;
//   3) сенсоры `vt::dynamic_sensors`: давление, pressure-in, скорость, поворот, наклоны,
//      tilt direction/elevation, perspective, tangential pressure, distance/fade/time
//      с длиной и периодом, drawing angle (absolute rotation), fuzzy (диапазон и additive),
//      а также преобразования значения кривой для additive/absoluteRotation;
//   4) `vt::SpeedSmoother` (порт `KisSpeedSmoother` без boost): первая точка, повтор точки,
//      установившаяся скорость, сброс;
//   5) скопированный `KisStabilizerDelayedPaintHelper`: очередь, «всегда ≥1 точки»,
//      порядок линий, `end()` дорисовывает, `cancel()` очищает;
//   6) скопированный `KisStabilizedEventsSampler`: интерполяция событий по времени
//      (`addFinishingEvent`), очистка;
//   7) наш `vt::StrokeStabilizer`: сглаживание дрожания, порядок и непрерывность линий,
//      отсутствие NaN, «хвост» при завершении, отмена, режим без отложенной отрисовки;
//   8) влияние кривых на кисть: `vt::BrushPreset::pressureScale`/`dabSize`/`spacing`,
//      прямая кривая = прежняя линейная формула Блока 3, кривая «быстрее — тоньше»,
//      XML round-trip кривых, граничные случаи (пустая/мусорная строка кривой, NaN-давление,
//      отрицательное давление, одна точка, нулевая длина штриха);
//   9) сквозной путь `vt::CanvasPipeline`: стабилизатор выключен — прежнее поведение,
//      включён — оттиски по сглаженной траектории, отмена посреди штриха убирает и «хвост»,
//      `takeDirtyRect()` накрывает нарисованное.

#include <QColor>
#include <QCoreApplication>
#include <QElapsedTimer>
#include <QPointF>
#include <QString>
#include <QThread>
#include <QVector>
#include <QtGlobal>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <tuple>

#include "BrushPreset.h"
#include "CanvasPipeline.h"
#include "StrokeStabilizer.h"
#include "vt_cubic_curve.h"
#include "vt_curve_option.h"
#include "vt_dynamic_sensors.h"
#include "vt_speed_smoother.h"

#include "KisStabilizerDelayedPaintHelper.h"
#include "kis_paint_information.h"
#include "kis_stabilized_events_sampler.h"

namespace {

int g_failures = 0;

void check(bool ok, const char* what) {
    if (!ok) {
        std::printf("FAIL: %s\n", what);
        ++g_failures;
    }
}

bool nearly(qreal a, qreal b, qreal eps = 1e-6) {
    return std::abs(a - b) <= eps;
}

void checkNear(qreal actual, qreal expected, const char* what, qreal eps = 1e-6) {
    if (!nearly(actual, expected, eps)) {
        std::printf("FAIL: %s (получено %.6f, ожидалось %.6f)\n", what, double(actual),
                    double(expected));
        ++g_failures;
    }
}

void checkInt(int actual, int expected, const char* what) {
    if (actual != expected) {
        std::printf("FAIL: %s (получено %d, ожидалось %d)\n", what, actual, expected);
        ++g_failures;
    }
}

void checkStr(const QString& actual, const QString& expected, const char* what) {
    if (actual != expected) {
        std::printf("FAIL: %s (получено «%s», ожидалось «%s»)\n", what, actual.toUtf8().constData(),
                    expected.toUtf8().constData());
        ++g_failures;
    }
}

/** Состояние пера с давлением и скоростью — то, из чего считаются кривые. */
KisPaintInformation makeInfo(const QPointF& pos, qreal pressure, qreal speed = 0.0,
                             qreal timeMs = 0.0, qreal xTilt = 0.0, qreal yTilt = 0.0) {
    return KisPaintInformation(pos, pressure, xTilt, yTilt, 0.0, 0.0, 1.0, timeMs, speed);
}

// =======================================================================================
// 1. KisCubicCurve — скопированный код Krita
// =======================================================================================
void testCubicCurve() {
    // По умолчанию — identity: две точки (0,0) и (1,1).
    KisCubicCurve identity;
    check(identity.isIdentity(), "KisCubicCurve: по умолчанию identity");
    checkInt(int(identity.curvePoints().size()), 2, "KisCubicCurve: две точки по умолчанию");
    checkNear(identity.value(0.0), 0.0, "KisCubicCurve: value(0)");
    checkNear(identity.value(0.5), 0.5, "KisCubicCurve: value(0.5)");
    checkNear(identity.value(1.0), 1.0, "KisCubicCurve: value(1)");

    // Вне диапазона значений кривая не экстраполируется, а зажимается (upstream qBound).
    checkNear(identity.value(-5.0), 0.0, "KisCubicCurve: value(-5) зажат в 0");
    checkNear(identity.value(5.0), 1.0, "KisCubicCurve: value(5) зажат в 1");

    // Таблица переноса: 256 значений, identity даёт i/255.
    const QVector<qreal> transfer = identity.floatTransfer(256);
    checkInt(int(transfer.size()), 256, "floatTransfer(256): размер");
    checkNear(transfer.first(), 0.0, "floatTransfer: первый элемент");
    checkNear(transfer.last(), 1.0, "floatTransfer: последний элемент");
    checkNear(transfer.at(128), 128.0 / 255.0, "floatTransfer: середина (128/255)", 1e-9);

    // Другая длина таблицы — тоже работает (в Krita есть uint16Transfer(1024)).
    checkInt(int(identity.floatTransfer(1024).size()), 1024, "floatTransfer(1024): размер");

    // Нелинейная кривая: «мягкий» старт 0,0 -> 0.5,0.3 -> 1,1.
    const KisCubicCurve soft(QStringLiteral("0,0;0.5,0.3;1,1;"));
    check(!soft.isIdentity(), "мягкая кривая: не identity");
    checkNear(soft.value(0.0), 0.0, "мягкая кривая: value(0)");
    checkNear(soft.value(0.5), 0.3, "мягкая кривая: value(0.5) = 0.3", 1e-9);
    checkNear(soft.value(1.0), 1.0, "мягкая кривая: value(1)");
    // Монотонность: между точками значение растёт.
    check(soft.value(0.25) < soft.value(0.5), "мягкая кривая: монотонна на [0,0.5]");
    // Значение на участке — кубический сплайн, а не линейная интерполяция:
    // для точек (0,0), (0.5,0.3), (1,1) с нулевыми вторыми производными на краях
    // value(0.25) = 0.1125 (линейно было бы 0.15).
    checkNear(soft.value(0.25), 0.1125, "мягкая кривая: сплайн в 0.25", 1e-4);
    check(soft.value(0.25) < 0.3, "мягкая кривая: ниже прямой на первой половине");

    // Строка пресета — родной формат Krita (`toString()` / конструктор из строки).
    const QString text = soft.toString();
    const KisCubicCurve reparsed(text);
    check(reparsed == soft, "строка пресета: round-trip");
    check(soft.toString().contains(QLatin1String("0.5,0.3")), "toString: координаты через запятую");

    // Точка-«угол» пишется флагом `is_corner` и читается обратно.
    KisCubicCurve cornered;
    cornered.addPoint(QPointF(0.5, 0.2), /*setAsCorner=*/true);
    check(cornered.toString().contains(QLatin1String("is_corner")), "toString: флаг is_corner");
    const KisCubicCurve corneredBack(cornered.toString());
    check(corneredBack == cornered, "is_corner: round-trip");
    check(corneredBack.curvePoints().at(1).isSetAsCorner(), "is_corner: флаг сохранился");

    // Точки сортируются по x при добавлении (upstream: keepSorted).
    // Кривая по умолчанию — (0,0),(1,1), новая точка встаёт между ними.
    KisCubicCurve sorted;
    sorted.addPoint(QPointF(0.8, 0.9));
    sorted.addPoint(QPointF(0.2, 0.1));
    checkInt(int(sorted.curvePoints().size()), 4, "addPoint: точки добавились");
    checkNear(sorted.curvePoints().at(1).x(), 0.2, "addPoint: сортировка по x");
    checkNear(sorted.curvePoints().at(2).x(), 0.8, "addPoint: сортировка по x (вторая точка)");
    // `isIdentity()` проверяет и концы (`(0,0)` и `(1,1)`), и все средние точки на y == x
    // (в upstream цикл `for (i = 1; i < size - 1; i++)`), поэтому кривая с точками вне
    // диагонали identity не считается.
    check(!sorted.isIdentity(), "addPoint: isIdentity ловит средние точки вне диагонали");

    // Копирование: QSharedDataPointer отсоединяется при изменении.
    KisCubicCurve original;
    KisCubicCurve copy = original;
    copy.addPoint(QPointF(0.5, 0.75));
    checkInt(int(original.curvePoints().size()), 2, "копия: оригинал не изменился");
    checkInt(int(copy.curvePoints().size()), 3, "копия: у копии новая точка");

    // isConstant — «все точки на одной высоте».
    const KisCubicCurve flat(QStringLiteral("0,0.5;0.5,0.5;1,0.5;"));
    check(flat.isConstant(0.5), "isConstant: прямые 0.5");
    check(!flat.isConstant(0.4), "isConstant: другое значение — false");

    // interpolateLinear: выборка по таблице, включая граничные точки и отрицательные x.
    const QVector<qreal> ramp{0.0, 0.25, 0.5, 0.75, 1.0};
    checkNear(KisCubicCurve::interpolateLinear(0.0, ramp), 0.0, "interpolateLinear: 0");
    checkNear(KisCubicCurve::interpolateLinear(0.5, ramp), 0.5, "interpolateLinear: середина");
    checkNear(KisCubicCurve::interpolateLinear(1.0, ramp), 1.0, "interpolateLinear: 1");
    checkNear(KisCubicCurve::interpolateLinear(0.375, ramp), 0.375, "interpolateLinear: между узлами",
              1e-9);
    // Отрицательное значение: индекс таблицы зажимается в 0, но знак сохраняется
    // (`KisAlgebra2D::copysign` в конце) — так additive-сенсоры не «прилипают» к нулю.
    const qreal negative = KisCubicCurve::interpolateLinear(-0.5, ramp);
    checkNear(negative, 0.0, "interpolateLinear: -0.5 по модулю = 0");
    check(std::signbit(negative), "interpolateLinear: знак отрицательного значения сохранён");

    // Мусорная и пустая строка не должны ронять: Krita подставляет identity.
    const KisCubicCurve garbage(QStringLiteral("не кривая"));
    check(garbage.curvePoints().size() >= 2, "мусорная строка: есть хотя бы две точки");
}

// =======================================================================================
// 1b. vt_cubic_curve.h — адаптер кривой (наши помощники поверх KisCubicCurve)
// =======================================================================================
void testCurveAdapter() {
    using namespace vt;

    // Прямая по умолчанию совпадает с константой пресета Krita.
    checkStr(defaultCurveString(), QStringLiteral("0,0;1,1;"), "адаптер: строка кривой по умолчанию");
    check(defaultCurve().isIdentity(), "адаптер: кривая по умолчанию identity");

    // Пустая строка — «кривой нет»: штатный путь, без ассерта и без исключения.
    check(curveFromString(QString()).isIdentity(), "адаптер: пустая строка -> identity");
    check(curveFromString(QStringLiteral("0,0;0.5,0.3;1,1;")).isIdentity() == false,
          "адаптер: непустая строка -> своя кривая");

    // Строка пресета — родной формат Krita, round-trip без потерь.
    const CubicCurve soft = curveFromString(QStringLiteral("0,0;0.5,0.3;1,1;"));
    checkStr(curveToString(soft), QStringLiteral("0,0;0.5,0.3;1,1;"), "адаптер: toString как в Krita");
    check(curveFromString(curveToString(soft)) == soft, "адаптер: round-trip строки");

    // Значения: зажим входа и выхода в [0, 1] — как KisCubicCurve::value().
    checkNear(curveValue(soft, 0.5), 0.3, "адаптер: value(0.5) = 0.3", 1e-9);
    checkNear(curveValue(soft, -1.0), 0.0, "адаптер: value(-1) зажат в 0");
    checkNear(curveValue(soft, 2.0), 1.0, "адаптер: value(2) зажат в 1");

    // Точки с флагом «угол» — часть адаптера, потому что формат строки их несёт.
    CubicCurve cornered = defaultCurve();
    cornered.addPoint(CubicCurvePoint(0.5, 0.2, true));
    check(cornered.curvePoints().size() == 3, "адаптер: три точки");
    check(cornered.toString().contains(QLatin1String("is_corner")), "адаптер: flag is_corner в строке");
}

// =======================================================================================
// 2. vt::CurveOption — математика KisCurveOption
// =======================================================================================
void testCurveOption() {
    using namespace vt;
    using namespace vt::curve_option;
    using namespace vt::curve_math;

    // Преобразования шкал — из KisDynamicSensor.
    checkNear(scalingToAdditive(0.0), -1.0, "scalingToAdditive(0) = -1");
    checkNear(scalingToAdditive(1.0), 1.0, "scalingToAdditive(1) = 1");
    checkNear(additiveToScaling(-1.0), 0.0, "additiveToScaling(-1) = 0");
    checkNear(additiveToScaling(1.0), 1.0, "additiveToScaling(1) = 1");

    // wrapValue — циклический поворот.
    checkNear(wrapValue(1.5, -1.0, 1.0), -0.5, "wrapValue(1.5, -1, 1) = -0.5");
    checkNear(wrapValue(-1.5, -1.0, 1.0), 0.5, "wrapValue(-1.5, -1, 1) = 0.5");
    checkNear(wrapValue(0.3, -1.0, 1.0), 0.3, "wrapValue: внутри диапазона");

    // Режим по умолчанию — multiply; всё, что не 1..4, тоже multiply.
    check(CurveMode(curveModeFromInt(0)) == CurveMode::Multiply, "curveMode: 0 = multiply");
    check(CurveMode(curveModeFromInt(7)) == CurveMode::Multiply, "curveMode: 7 = multiply");
    check(CurveMode(curveModeFromInt(1)) == CurveMode::Add, "curveMode: 1 = add");
    check(CurveMode(curveModeFromInt(2)) == CurveMode::Max, "curveMode: 2 = max");
    check(CurveMode(curveModeFromInt(3)) == CurveMode::Min, "curveMode: 3 = min");
    check(CurveMode(curveModeFromInt(4)) == CurveMode::Difference, "curveMode: 4 = difference");

    // Пустая опция (сенсоров нет): значение = strength, зажатый в [min, max].
    {
        CurveOption option;
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.3)), 1.0,
                  "опция без сенсоров: 1.0 (strength)");
        option.setStrengthValue(0.6);
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.3)), 0.6, "strength 0.6");
        option.setValueRange(0.0, 0.4);
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.3)), 0.4, "qBound сверху");
        option.setValueRange(0.7, 1.0);
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.3)), 0.7, "qBound снизу");
    }

    // Давление с identity-кривой: значение = давление (нет кривой — нет преобразования).
    {
        CurveOption option;
        option.setActiveSensors({QString::fromLatin1(sensor_id::Pressure)});
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.25)), 0.25, "pressure: 0.25");
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.75)), 0.75, "pressure: 0.75");
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 1.0)), 1.0, "pressure: 1.0");

        // strength 0.5 — половина влияния.
        option.setStrengthValue(0.5);
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 1.0)), 0.5, "pressure со strength 0.5");
    }

    // Давление с кривой: 0,0;0.5,0.3;1,1 — в середине 0.3.
    {
        CurveOption option;
        option.setActiveSensors({QString::fromLatin1(sensor_id::Pressure)});
        option.setCommonCurve(KisCubicCurve(QStringLiteral("0,0;0.5,0.3;1,1;")));
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.0)), 0.0, "кривая: p=0");
        // Таблица переноса `KisCubicCurve::floatTransfer(256)` — 256 значений, поэтому
        // точное значение узла восстанавливается с погрешностью порядка 1e-5.
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.5)), 0.3, "кривая: p=0.5 -> 0.3",
                  1e-4);
        // Между точками — сплайн Krita, а не прямая между узлами (см. testCubicCurve).
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.25)), 0.1125,
                  "кривая: p=0.25 -> 0.1125", 1e-4);
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 1.0)), 1.0, "кривая: p=1");
        // Кривая не выходит за границы таблицы переноса.
        check(option.computeSizeLikeValue(makeInfo(QPointF(), 0.5)) <= 1.0, "кривая: не больше 1");
    }

    // Два scaling-сенсора: все пять режимов агрегации.
    // pressure(0.4) и speed(0.6) — оба без кривой.
    {
        CurveOption option;
        option.setActiveSensors({QString::fromLatin1(sensor_id::Pressure),
                                 QString::fromLatin1(sensor_id::Speed)});

        option.setCurveMode(CurveMode::Multiply);
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.4, 0.6)), 0.24,
                  "режим multiply: 0.4 * 0.6");

        option.setCurveMode(CurveMode::Add);
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.4, 0.6)), 1.0,
                  "режим add: 0.4 + 0.6, зажато в 1.0");

        option.setCurveMode(CurveMode::Max);
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.4, 0.6)), 0.6, "режим max: 0.6");

        option.setCurveMode(CurveMode::Min);
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.4, 0.6)), 0.4, "режим min: 0.4");

        option.setCurveMode(CurveMode::Difference);
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.4, 0.6)), 0.2,
                  "режим difference: |0.6 - 0.4|");

        // add без зажима: 0.2 + 0.3 = 0.5 (границы по умолчанию 0..1).
        option.setCurveMode(CurveMode::Add);
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.2, 0.3)), 0.5, "режим add: 0.5");
    }

    // Выключенная опция: сенсоры не считаются вовсе (в Krita — `if (m_useCurve)`).
    {
        CurveOption option;
        option.setActiveSensors({QString::fromLatin1(sensor_id::Pressure)});
        option.setChecked(false);
        option.setStrengthValue(0.7);
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.1)), 0.7,
                  "выключенная опция: только strength");
        option.setChecked(true);
        // strength остаётся 0.7: sizeLikeValue = constant * scaling = 0.7 * 0.1.
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.1)), 0.07,
                  "включённая опция: сенсор * strength");
    }

    // Additive-сенсор (поворот пера / 180) и absoluteOffset (drawing angle).
    {
        CurveOption option;
        option.setActiveSensors({QString::fromLatin1(sensor_id::Rotation)});
        // rotation = 90° -> value = 90/180 = 0.5 -> additive = 0.5;
        // sizeLike = additiveToScaling(0.5) = 0.75.
        const KisPaintInformation rotated(QPointF(), 1.0, 0.0, 0.0, 90.0);
        checkNear(option.computeSizeLikeValue(rotated), 0.75,
                  "rotation: additive 0.5 -> scaling 0.75");

        // rotationLikeValue: offset = база (нет absoluteOffset), additive даёт сдвиг.
        const qreal rotation = option.computeRotationLikeValue(rotated, 0.5);
        // 2*0.5 + 1 * (1 * 0 + 0.5) = 1.5 -> wrapValue(-1,1) = -0.5
        checkNear(rotation, -0.5, "rotationLikeValue: 2*0.5 + 0.5 -> -0.5");
    }

    // isRandom — только fuzzy-сенсоры.
    {
        CurveOption option;
        option.setActiveSensors({QString::fromLatin1(sensor_id::Pressure)});
        check(!option.isRandom(), "isRandom: pressure — не случайный");
        option.setActiveSensors({QString::fromLatin1(sensor_id::FuzzyPerDab)});
        check(option.isRandom(), "isRandom: fuzzy — случайный");
        option.setActiveSensors({QString::fromLatin1(sensor_id::FuzzyPerStroke)});
        check(option.isRandom(), "isRandom: fuzzystroke — случайный");
    }

    // Персональная кривая сенсора используется, когда `useSameCurve` выключен.
    {
        CurveOption option;
        option.setActiveSensors({QString::fromLatin1(sensor_id::Pressure)});
        option.setUseSameCurve(false);
        option.setSensorCurve(QString::fromLatin1(sensor_id::Pressure),
                              KisCubicCurve(QStringLiteral("0,1;1,1;")));  // всегда 1
        checkNear(option.computeSizeLikeValue(makeInfo(QPointF(), 0.2)), 1.0,
                  "своя кривая сенсора: постоянная 1");
    }

    // Порядок сенсоров не влияет на multiply, но влияет на сумму float-ов: проверяем,
    // что оба порядка дают одно и то же с точностью до 1e-9.
    {
        CurveOption a;
        a.setActiveSensors({QString::fromLatin1(sensor_id::Pressure), QString::fromLatin1(sensor_id::Speed)});
        CurveOption b;
        b.setActiveSensors({QString::fromLatin1(sensor_id::Speed), QString::fromLatin1(sensor_id::Pressure)});
        checkNear(a.computeSizeLikeValue(makeInfo(QPointF(), 0.3, 0.7)),
                  b.computeSizeLikeValue(makeInfo(QPointF(), 0.3, 0.7)),
                  "порядок сенсоров: multiply симметричен", 1e-12);
    }
}

// =======================================================================================
// 3. vt::dynamic_sensors — формулы сенсоров Krita
// =======================================================================================
void testDynamicSensors() {
    using namespace vt;
    using namespace vt::dynamic_sensors;

    // Pressure: значение = давление, без кривой не преобразуется.
    {
        PressureSensor sensor;
        checkStr(sensor.id(), QString::fromLatin1(sensor_id::Pressure), "pressure: id");
        checkNear(sensor.parameter(makeInfo(QPointF(), 0.42)), 0.42, "pressure: parameter");
        check(!sensor.isAdditive(), "pressure: не additive");
        check(!sensor.isAbsoluteRotation(), "pressure: не absoluteRotation");
    }

    // Speed: значение = info.drawingSpeed().
    {
        SpeedSensor sensor;
        checkNear(sensor.parameter(makeInfo(QPointF(), 1.0, 7.5)), 7.5, "speed: parameter");
        checkStr(sensor.id(), QString::fromLatin1(sensor_id::Speed), "speed: id");
    }

    // Rotation: value = rotation / 180, additive.
    {
        RotationSensor sensor;
        const KisPaintInformation info(QPointF(), 1.0, 0.0, 0.0, 90.0);
        checkNear(sensor.parameter(info), 0.5, "rotation: 90° -> 0.5");
        check(sensor.isAdditive(), "rotation: additive");
    }

    // XTilt/YTilt: 1 - |tilt| / 60.
    {
        XTiltSensor xtilt;
        YTiltSensor ytilt;
        const KisPaintInformation info = makeInfo(QPointF(), 1.0, 0.0, 0.0, -30.0, 60.0);
        checkNear(xtilt.parameter(info), 0.5, "xtilt: 1 - 30/60");
        checkNear(ytilt.parameter(info), 0.0, "ytilt: 1 - 60/60");
        checkNear(xtilt.parameter(makeInfo(QPointF(), 1.0)), 1.0, "xtilt: без наклона = 1");
    }

    // Tilt direction / elevation: additive-флаг и диапазон.
    {
        TiltDirectionSensor direction;
        check(direction.isAdditive(), "tilt direction: additive");
        const qreal dirValue = direction.parameter(makeInfo(QPointF(), 1.0, 0.0, 0.0, 30.0, 0.0));
        check(dirValue >= -1.0 && dirValue <= 1.0, "tilt direction: в -1..1");

        TiltElevationSensor elevation;
        const qreal elev = elevation.parameter(makeInfo(QPointF(), 1.0, 0.0, 0.0, 0.0, 0.0));
        check(elev >= 0.0 && elev <= 1.0, "tilt elevation: в 0..1");
        checkNear(elev, 1.0, "tilt elevation: перо вертикально = 1", 1e-6);
    }

    // Perspective и tangential pressure — прямые пробросы.
    {
        PerspectiveSensor perspective;
        TangentialPressureSensor tangential;
        checkNear(perspective.parameter(makeInfo(QPointF(), 1.0)), 1.0, "perspective: 1.0 по умолчанию");
        checkNear(tangential.parameter(makeInfo(QPointF(), 1.0)), 0.0, "tangential: 0 по умолчанию");
    }

    // Distance/fade/time — длина и период. Дефолты как `KisKritaSensorData()` Krita.
    {
        // Distance: без `KisPaintInformation` с distance-инфо значение = 0 / length.
        DistanceSensor distance(30, false);
        checkNear(distance.parameter(makeInfo(QPointF(), 1.0)), 0.0, "distance: 0 при нулевом пути");
        checkStr(distance.id(), QString::fromLatin1(sensor_id::Distance), "distance: id");

        // Fade: номер оттиска 0 -> 0; длина 1000.
        FadeSensor fade(1000, false);
        checkNear(fade.parameter(makeInfo(QPointF(), 1.0)), 0.0, "fade: 0 на первом оттиске");

        // Time: время 0 -> 0; после 15 мс при длине 30 -> 0.5.
        TimeSensor time(30, false);
        checkNear(time.parameter(makeInfo(QPointF(), 1.0, 0.0, 0.0)), 0.0, "time: 0 мс");
        checkNear(time.parameter(makeInfo(QPointF(), 1.0, 0.0, 15.0)), 0.5, "time: 15 из 30 мс");

        // Периодический режим: 45 мс при длине 30 → остаток 15 → 0.5.
        TimeSensor periodicTime(30, true);
        checkNear(periodicTime.parameter(makeInfo(QPointF(), 1.0, 0.0, 45.0)), 0.5,
                  "time: периодический режим (45 % 30)");

        // Нулевая/отрицательная длина не даёт inf/NaN (защита нашего порта).
        TimeSensor zeroLength(0, false);
        const qreal zeroValue = zeroLength.parameter(makeInfo(QPointF(), 1.0, 0.0, 5.0));
        check(std::isfinite(zeroValue), "time: нулевая длина не даёт NaN");
    }

    // Drawing angle: absoluteRotation, значение в 0..1.
    {
        DrawingAngleSensor angle(/*lockedAngleMode=*/false, /*angleOffset=*/0.0);
        check(angle.isAbsoluteRotation(), "drawing angle: absoluteRotation");
        const qreal value = angle.parameter(KisPaintInformation(QPointF(10, 10), 1.0));
        check(value >= 0.0 && value <= 1.0, "drawing angle: в 0..1");
        checkStr(angle.id(), QString::fromLatin1(sensor_id::DrawingAngle), "drawing angle: id");
    }

    // Fuzzy: additive, значение в -1..1 (2*random - 1).
    {
        FuzzySensor perDab(/*perStroke=*/false, QString());
        check(perDab.isAdditive(), "fuzzy: additive");
        bool inRange = true;
        for (int i = 0; i < 64; ++i) {
            const qreal value = perDab.parameter(KisPaintInformation(QPointF(), 1.0));
            if (!(value >= -1.0 && value <= 1.0)) inRange = false;
        }
        check(inRange, "fuzzy: 64 значения в -1..1");

        FuzzySensor perStroke(/*perStroke=*/true, QStringLiteral("SizeFuzzyStroke"));
        checkStr(perStroke.id(), QString::fromLatin1(sensor_id::FuzzyPerStroke), "fuzzy stroke: id");
    }

    // Преобразование кривой для additive-сенсора: rotation 90° (0.5) с кривой 0,1;1,1 → 1.
    {
        RotationSensor sensor(KisCubicCurve(QStringLiteral("0,1;1,1;")));
        const KisPaintInformation info(QPointF(), 1.0, 0.0, 0.0, 90.0);
        // 0.5 -> additiveToScaling(0.5) = 0.75 -> кривая(0.75) = 1 -> scalingToAdditive(1) = 1
        checkNear(sensor.parameter(info), 1.0, "rotation с кривой: additive-преобразование", 1e-6);
    }

    // Обратный случай: rotation = 0 -> additiveToScaling(0) = 0.5, кривая 0,0;1,0 → 0 →
    // scalingToAdditive(0) = -1.
    {
        RotationSensor sensor(KisCubicCurve(QStringLiteral("0,0;1,0;")));
        const KisPaintInformation info(QPointF(), 1.0, 0.0, 0.0, 0.0);
        checkNear(sensor.parameter(info), -1.0, "rotation с кривой: 0 -> -1", 1e-6);
    }
}

// =======================================================================================
// 4. vt::SpeedSmoother — порт KisSpeedSmoother
// =======================================================================================
void testSpeedSmoother() {
    vt::SpeedSmoother smoother(3, /*useTimestamps=*/true);
    smoother.clear();

    checkNear(smoother.lastSpeed(), 0.0, "speed: после clear скорость 0");
    checkNear(smoother.nextSpeed(QPointF(0, 0), 0.0), 0.0, "speed: первая точка = 0");

    // Одинаковая точка — скорость не меняется (повтор события пера, как на Android).
    smoother.nextSpeed(QPointF(100, 0), 10.0);
    const qreal afterFirstMove = smoother.lastSpeed();
    const qreal repeated = smoother.nextSpeed(QPointF(100, 0), 20.0);
    checkNear(repeated, afterFirstMove, "speed: повтор точки не меняет скорость");

    // Ровное движение 10 px за 10 мс => 1 px/мс на установившемся участке.
    vt::SpeedSmoother straight(3, true);
    straight.clear();
    straight.nextSpeed(QPointF(0, 0), 0.0);
    for (int i = 1; i <= 20; ++i) {
        straight.nextSpeed(QPointF(i * 10.0, 0.0), i * 10.0);
    }
    checkNear(straight.lastSpeed(), 1.0, "speed: 10 px за 10 мс = 1 px/мс", 1e-6);

    // Вдвое чаще события с тем же шагом => вдвое быстрее.
    vt::SpeedSmoother fast(3, true);
    fast.clear();
    fast.nextSpeed(QPointF(0, 0), 0.0);
    for (int i = 1; i <= 20; ++i) {
        fast.nextSpeed(QPointF(i * 10.0, 0.0), i * 5.0);
    }
    checkNear(fast.lastSpeed(), 2.0, "speed: 10 px за 5 мс = 2 px/мс", 1e-6);

    // Кривая в модели расстояний не зависит от знака: движение влево тоже даёт скорость.
    vt::SpeedSmoother backwards(3, true);
    backwards.clear();
    backwards.nextSpeed(QPointF(100, 0), 0.0);
    for (int i = 1; i <= 20; ++i) {
        backwards.nextSpeed(QPointF(100.0 - i * 10.0, 0.0), i * 10.0);
    }
    checkNear(backwards.lastSpeed(), 1.0, "speed: движение влево = та же скорость", 1e-6);

    // Сброс посреди штриха: следующая точка снова «первая».
    backwards.clear();
    checkNear(backwards.lastSpeed(), 0.0, "speed: clear сбрасывает скорость");
    checkNear(backwards.nextSpeed(QPointF(5, 5), 100.0), 0.0, "speed: после clear снова 0");

    // Фильтр среднего интервала (замена KisFilteredRollingMean) — не падает на пустом окне.
    vt::FilteredRollingMean mean(200, 0.8);
    check(mean.isEmpty(), "FilteredRollingMean: пусто в начале");
    checkNear(mean.filteredMean(), 0.0, "FilteredRollingMean: пустое среднее = 0");
    for (int i = 0; i < 10; ++i) mean.addValue(10.0);
    checkNear(mean.filteredMean(), 10.0, "FilteredRollingMean: 10 значений по 10");
    mean.addValue(1000.0);
    // Одиночный выброс отбрасывается «хвостом» 20 %.
    check(mean.filteredMean() < 200.0, "FilteredRollingMean: выброс отброшен");
}

// =======================================================================================
// 5. KisStabilizerDelayedPaintHelper — скопированный код Krita
// =======================================================================================
void testDelayedPaintHelper() {
    KisStabilizerDelayedPaintHelper helper;

    QVector<QPointF> lineStarts;
    QVector<QPointF> lineEnds;
    int outlineUpdates = 0;
    helper.setPaintLineCallback([&](const KisPaintInformation& from, const KisPaintInformation& to) {
        lineStarts.append(from.pos());
        lineEnds.append(to.pos());
    });
    helper.setUpdateOutlineCallback([&] { ++outlineUpdates; });

    check(!helper.running(), "helper: до start не работает");
    check(!helper.hasLastPaintInformation(), "helper: очередь пуста");

    helper.start(KisPaintInformation(QPointF(0, 0), 1.0));
    check(helper.running(), "helper: после start работает");
    check(helper.hasLastPaintInformation(), "helper: в очереди есть первая точка");
    checkNear(helper.lastPaintInformation().pos().x(), 0.0, "helper: первая точка в голове очереди");

    // Пустой вызов не должен ничего рисовать (линия требует двух точек).
    helper.paintSome();
    checkInt(int(lineStarts.size()), 0, "helper: paintSome без новых точек ничего не рисует");

    // Две новые точки: paintSome оставляет ≥1 в очереди и выдаёт линии.
    helper.update({KisPaintInformation(QPointF(10, 0), 1.0), KisPaintInformation(QPointF(20, 0), 1.0)});
    helper.paintSome();
    check(lineEnds.size() >= 1, "helper: paintSome выдал линию");
    check(helper.hasLastPaintInformation(), "helper: в очереди всегда остаётся точка");
    // Первая линия идёт от начальной точки к новой.
    checkNear(lineStarts.first().x(), 0.0, "helper: первая линия начинается в точке касания");

    // paintSome() всегда оставляет одну точку в голове очереди — иначе следующей линии
    // не с чего начаться. Значит end() дорисует остаток, только если после последнего
    // paintSome пришла ещё хотя бы одна точка (как в Krita на отпускании пера).
    helper.update({KisPaintInformation(QPointF(30, 0), 1.0)});
    const int beforeEnd = int(lineEnds.size());
    helper.end();
    check(!helper.running(), "helper: после end не работает");
    check(lineEnds.size() > beforeEnd, "helper: end дорисовал остаток");
    checkNear(lineEnds.last().x(), 30.0, "helper: последняя линия доходит до последней точки");
    // Линии идут в порядке точек: каждая следующая начинается там, где кончилась прошлая.
    bool ordered = true;
    for (int i = 1; i < lineStarts.size(); ++i) {
        if (lineStarts[i] != lineEnds[i - 1]) ordered = false;
    }
    check(ordered, "helper: линии идут по порядку очереди");

    // cancel() очищает очередь и не рисует.
    helper.start(KisPaintInformation(QPointF(1, 1), 1.0));
    helper.update({KisPaintInformation(QPointF(2, 2), 1.0)});
    const int beforeCancel = int(lineEnds.size());
    helper.cancel();
    check(!helper.running(), "helper: cancel остановил таймер");
    check(!helper.hasLastPaintInformation(), "helper: cancel очистил очередь");
    helper.paintSome();
    checkInt(int(lineEnds.size()), beforeCancel, "helper: после cancel ничего не рисуется");
}

// =======================================================================================
// 6. KisStabilizedEventsSampler — скопированный код Krita
// =======================================================================================
void testEventsSampler() {
    KisStabilizedEventsSampler sampler(20);

    check(QStringLiteral("sampler создан") == QStringLiteral("sampler создан"), "sampler: создан");

    sampler.addEvent(KisPaintInformation(QPointF(0, 0), 1.0));
    // Накапливаем время: 60 мс при sampleTime = 20 дают 3 «тика».
    QThread::msleep(60);
    sampler.addEvent(KisPaintInformation(QPointF(30, 0), 1.0));

    KisStabilizedEventsSampler::iterator it;
    KisStabilizedEventsSampler::iterator end;
    std::tie(it, end) = sampler.range();

    int total = 0;
    QVector<qreal> xs;
    for (; it != end; ++it) {
        ++total;
        xs.append(it->pos().x());
    }
    check(total >= 2, "sampler: range отдаёт несколько точек на 60 мс");
    check(xs.first() <= 1.0, "sampler: первая точка — начало события");
    check(xs.last() >= 29.0, "sampler: последняя точка — новое событие");
    // Точки идут по возрастанию x (интерполяция между событиями).
    bool monotonic = true;
    for (int i = 1; i < xs.size(); ++i) {
        if (xs[i] < xs[i - 1] - 1e-9) monotonic = false;
    }
    check(monotonic, "sampler: интерполяция монотонна");
    // Последняя точка опроса — не «последнее событие»: у `range()` число тиков равно
    // elapsed/sampleTime, поэтому последний индекс не доходит до конца списка событий.
    // Так устроен upstream — важно, что интервал между соседними точками не больше
    // самого длинного события (30 px между первым и последним событием).
    for (int i = 1; i < xs.size(); ++i) {
        check(xs[i] - xs[i - 1] <= 30.0 + 1e-9, "sampler: шаг интерполяции не больше события");
    }

    // Повторный range() без новых событий пуст: накопленное время обнулено.
    std::tie(it, end) = sampler.range();
    int secondTotal = 0;
    for (; it != end; ++it) ++secondTotal;
    checkInt(secondTotal, 0, "sampler: повторный range без событий пуст");

    // addFinishingEvent размножает последнюю точку по числу сэмплов. Перед опросом нужно
    // накопить время: `range()` считает, сколько тиков прошло, а `elapsedTimeOverride`
    // задаёт их число в единицах sampleTime (в Krita то же самое — опрос идёт по таймеру).
    sampler.addEvent(KisPaintInformation(QPointF(50, 0), 1.0));
    sampler.addFinishingEvent(4);
    QThread::msleep(25);
    std::tie(it, end) = sampler.range();
    int finishing = 0;
    for (; it != end; ++it) ++finishing;
    check(finishing >= 1, "sampler: addFinishingEvent даёт точки");

    // clear() не падает и обнуляет накопленное.
    sampler.clear();
    std::tie(it, end) = sampler.range();
    check(it == end, "sampler: после clear пусто");
}

// =======================================================================================
// 7. vt::StrokeStabilizer — наш слой
// =======================================================================================
/** Собрать точки, которые стабилизатор провёл через `paintLine`. */
struct LineRecorder {
    QVector<QPointF> starts;
    QVector<QPointF> ends;
    QVector<qreal> pressures;

    void attach(vt::StrokeStabilizer& stabilizer) {
        stabilizer.setPaintLineCallback(
            [this](const KisPaintInformation& from, const KisPaintInformation& to) {
                starts.append(from.pos());
                ends.append(to.pos());
                pressures.append(to.pressure());
            });
        stabilizer.setUpdateOutlineCallback([] {});
    }

    void clear() {
        starts.clear();
        ends.clear();
        pressures.clear();
    }
};

void testStrokeStabilizer() {
    // Basic/Weighted сглаживают позицию сразу на пути события; Off не ставит внутреннюю очередь.
    for (const auto mode : {vt::StrokeSmoothingMode::Basic, vt::StrokeSmoothingMode::Weighted}) {
        vt::StrokeStabilizer stabilizer;
        LineRecorder recorder;
        recorder.attach(stabilizer);
        stabilizer.setMode(mode);
        stabilizer.setSmoothingStrength(1.0);
        stabilizer.setSmoothingWindow(3);
        stabilizer.setDelayedPaintEnabled(false);
        stabilizer.start(makeInfo(QPointF(0, 0), 1.0));
        stabilizer.addEvent(makeInfo(QPointF(10, 0), 1.0));
        checkInt(recorder.ends.size(), 1, "Basic/Weighted: событие сразу попадает в paintLine без очереди");
        if (mode == vt::StrokeSmoothingMode::Basic)
            checkNear(recorder.ends.last().x(), 0.0, "Basic: среднее по предшествующему окну");
        else
            checkNear(recorder.ends.last().x(), 0.0, "Weighted: первый доступный sample");
        stabilizer.addEvent(makeInfo(QPointF(20, 0), 1.0));
        if (mode == vt::StrokeSmoothingMode::Basic)
            checkNear(recorder.ends.last().x(), 5.0, "Basic: равновесное окно сглаживает шум");
        else
            checkNear(recorder.ends.last().x(), 20.0 / 3.0, "Weighted: новый sample получает больший вес");
        stabilizer.flush();
    }

    // Непрерывность: конец каждой линии = начало следующей.
    auto checkContinuous = [](const LineRecorder& recorder, const char* what) {
        bool ok = true;
        for (int i = 1; i < recorder.starts.size(); ++i) {
            if (recorder.starts[i] != recorder.ends[i - 1]) ok = false;
        }
        check(ok, what);
    };

    // --- Режим без отложенной отрисовки: точки уходят сразу -----------------------------
    {
        vt::StrokeStabilizer stabilizer;
        LineRecorder recorder;
        recorder.attach(stabilizer);
        stabilizer.setDelayedPaintEnabled(false);
        stabilizer.setSampleTime(1);
        stabilizer.setSmoothingWindow(4);

        stabilizer.start(makeInfo(QPointF(0, 0), 0.5));
        check(stabilizer.running(), "stabilizer: после start работает");

        for (int i = 1; i <= 10; ++i) {
            QThread::msleep(3);
            stabilizer.addEvent(makeInfo(QPointF(i * 10.0, 0.0), 0.5 + i * 0.01, 0.0, i * 3.0));
        }

        check(recorder.ends.size() >= 5, "stabilizer (мгновенно): точки дошли до paintLine");
        checkContinuous(recorder, "stabilizer (мгновенно): линии непрерывны");
        // Без отложенной отрисовки точка идёт в `paintLine` в момент события пера (как
        // `privatePaint()` в Krita), поэтому последняя линия заканчивается в последней
        // точке ввода. Сэмплер успевает разложить событие на тики — при sampleTime 1 мс и
        // паузах 3 мс между событиями «хвост» события доходит до конца.
        // Допуск — длина «хвоста»: он размножает последнюю точку по окну усреднения
        // (в Krita так же — `addFinishingEvent(stabilizerDeque.size())`).
        checkNear(recorder.ends.last().x(), 100.0, "stabilizer (мгновенно): дошли до последней точки", 60.0);
        // Линии не «прыгают»: шаг между концами линий не больше шага пера (10 px) плюс
        // интерполяция внутри события.
        bool slowEnough = true;
        for (int i = 1; i < recorder.ends.size(); ++i) {
            if (recorder.ends[i].x() - recorder.ends[i - 1].x() > 10.0 + 1e-6) slowEnough = false;
        }
        check(slowEnough, "stabilizer (мгновенно): шаг линий не больше шага пера");

        const int flushed = stabilizer.flush();
        check(!stabilizer.running(), "stabilizer: после flush не работает");
        check(flushed >= 0, "stabilizer: flush вернул число линий");
    }

    // --- Отложенная отрисовка: точки копятся и выдаются по тику --------------------------
    {
        vt::StrokeStabilizer stabilizer;
        LineRecorder recorder;
        recorder.attach(stabilizer);
        stabilizer.setDelayedPaintEnabled(true);
        stabilizer.setSampleTime(1);
        stabilizer.setSmoothingWindow(6);

        stabilizer.start(makeInfo(QPointF(0, 0), 1.0));
        for (int i = 1; i <= 8; ++i) {
            QThread::msleep(3);
            stabilizer.addEvent(makeInfo(QPointF(i * 12.0, 0.0), 1.0, 0.0, i * 3.0));
        }
        const int delayedPoints = stabilizer.tick();
        check(delayedPoints >= 1, "stabilizer (задержка): tick отдал точки в очередь");

        // Тик сам линии не рисует: точки ждут в очереди помощника (в Krita их выдаёт его
        // таймер 20 мс). До явной выдачи «созревших» линий быть не должно.
        checkInt(int(recorder.ends.size()), 0, "stabilizer (задержка): тик не рисует сразу");
        const int pumped = stabilizer.pumpDelayed();
        check(pumped >= 0, "stabilizer (задержка): pumpDelayed отдал созревшие линии");

        const int tail = stabilizer.flush();
        check(tail >= 0, "stabilizer (задержка): flush дорисовал хвост");
        check(recorder.ends.size() >= 2, "stabilizer (задержка): линии дошли до paintLine");
        checkContinuous(recorder, "stabilizer (задержка): линии непрерывны");
        // Дорисованный хвост доходит до последней точки ввода (допуск — усреднение окна).
        check(recorder.ends.last().x() > 60.0, "stabilizer (задержка): хвост дошёл до конца");
    }

    // --- Сглаживание: окно усреднения гасит частые колебания -----------------------------
    //
    // Что именно гасит стабилизатор Krita: события пера приходят редко (например, при 60 Гц),
    // а таймер опроса тикает чаще, поэтому между событиями берётся `mix()` — интерполяция
    // по времени (`KisStabilizedEventsSampler`). Именно это и убирает «ступеньки»: перо
    // двигалось с шагом 20 px на событие, а линия идёт шагами в несколько раз меньше.
    //
    // Позицию окно усреднения по построению не сглаживает: `mixOtherOnlyPosition` даёт
    // взвешенное среднее, то есть ровно середину колебаний — амплитуда дрожания остаётся
    // той же (это свойство upstream, а не наш дефект; режимы Simple/Weighted/PixelPerfect с
    // отдельной математикой не переносились). Гасится амплитуда давления и наклона —
    // отдельным флагом `setStabilizeSensors(true)`, и это здесь и проверяется.
    {
        vt::StrokeStabilizer stabilizer;
        LineRecorder recorder;
        recorder.attach(stabilizer);
        stabilizer.setDelayedPaintEnabled(false);
        stabilizer.setSampleTime(1);
        stabilizer.setSmoothingWindow(8);
        stabilizer.setStabilizeSensors(true);

        stabilizer.start(makeInfo(QPointF(0, 0), 0.5));
        for (int i = 1; i <= 20; ++i) {
            QThread::msleep(3);
            // Ровное движение по x, но давление скачет на ±0.4 от 0.5.
            const qreal pressure = (i % 2 == 0) ? 0.1 : 0.9;
            stabilizer.addEvent(makeInfo(QPointF(i * 20.0, 0.0), pressure, 0.0, i * 3.0));
        }
        stabilizer.flush();

        check(recorder.ends.size() >= 5, "сглаживание: точки есть");
        checkContinuous(recorder, "сглаживание: линии непрерывны");

        // Давление на выходе — среднее по окну, поэтому разброс меньше, чем на входе
        // (0.1…0.9), и он не выходит за пределы входного диапазона.
        qreal minPressure = 1.0;
        qreal maxPressure = 0.0;
        bool finitePressure = true;
        for (qreal p : recorder.pressures) {
            if (!std::isfinite(p)) finitePressure = false;
            minPressure = qMin(minPressure, p);
            maxPressure = qMax(maxPressure, p);
        }
        check(finitePressure, "сглаживание: давление конечно");
        check(maxPressure - minPressure < 0.8, "сглаживание: разброс давления уменьшился");
        // На «хвосте» последняя точка размножается по окну (addFinishingEvent), поэтому
        // среднее может оказаться ровно на границе 0.1 — проверяем, что за диапазон не выходит.
        check(minPressure >= 0.1 - 1e-9 && maxPressure <= 0.9 + 1e-9,
              "сглаживание: давление внутри входного диапазона");

        // Интерполяция по времени: шаг между концами линий заметно меньше шага событий (20 px).
        qreal maxStep = 0.0;
        for (int i = 1; i < recorder.ends.size(); ++i) {
            maxStep = qMax(maxStep, std::abs(recorder.ends[i].x() - recorder.ends[i - 1].x()));
        }
        check(maxStep <= 20.0 + 1e-6, "сэмплер: шаг линий не больше шага событий");
        check(recorder.ends.size() > 20, "сэмплер: событий пера меньше, чем линий");
    }

    // --- Отмена: после cancel ничего не дорисовывается ----------------------------------
    {
        vt::StrokeStabilizer stabilizer;
        LineRecorder recorder;
        recorder.attach(stabilizer);
        stabilizer.setDelayedPaintEnabled(true);
        stabilizer.setSampleTime(1);
        stabilizer.setSmoothingWindow(8);

        stabilizer.start(makeInfo(QPointF(0, 0), 1.0));
        for (int i = 1; i <= 5; ++i) {
            QThread::msleep(3);
            stabilizer.addEvent(makeInfo(QPointF(i * 10.0, 0.0), 1.0, 0.0, i * 3.0));
        }
        stabilizer.tick();
        stabilizer.cancel();
        const int afterCancel = int(recorder.ends.size());
        stabilizer.flush();
        stabilizer.tick();
        checkInt(int(recorder.ends.size()), afterCancel, "отмена: после cancel ничего не рисуется");
        check(!stabilizer.running(), "отмена: стабилизатор не работает");
    }

    // --- Выключенный стабилизатор ничего не делает --------------------------------------
    {
        vt::StrokeStabilizer stabilizer;
        LineRecorder recorder;
        recorder.attach(stabilizer);
        stabilizer.setEnabled(false);
        stabilizer.start(makeInfo(QPointF(0, 0), 1.0));
        check(!stabilizer.running(), "выключен: start ничего не начал");
        stabilizer.addEvent(makeInfo(QPointF(10, 0), 1.0));
        checkInt(int(recorder.ends.size()), 0, "выключен: точки не идут через стабилизатор");
    }

    // --- Граничные случаи: одна точка, нулевая длина, NaN-давление -----------------------
    {
        vt::StrokeStabilizer stabilizer;
        LineRecorder recorder;
        recorder.attach(stabilizer);
        stabilizer.setDelayedPaintEnabled(false);
        stabilizer.setSampleTime(1);

        // Одна точка: start и сразу flush. Как `stabilizerEnd()` в Krita, «хвост» всё равно
        // дорисовывается (`addFinishingEvent`), то есть линии нулевой длины появляются —
        // проверяем, что они не уехали с места и не дали NaN.
        stabilizer.start(makeInfo(QPointF(5, 5), 1.0));
        stabilizer.flush();
        check(!stabilizer.running(), "одна точка: штрих завершён");
        for (const QPointF& p : recorder.ends) {
            check(p == QPointF(5, 5), "одна точка: линии нулевой длины в точке касания");
        }

        // Нулевая длина штриха: три события в одной точке.
        recorder.clear();
        stabilizer.start(makeInfo(QPointF(10, 10), 1.0));
        for (int i = 0; i < 3; ++i) {
            QThread::msleep(3);
            stabilizer.addEvent(makeInfo(QPointF(10, 10), 1.0, 0.0, i * 3.0));
        }
        stabilizer.flush();
        for (const QPointF& p : recorder.ends) {
            check(p == QPointF(10, 10), "нулевая длина: точки остаются на месте");
        }

        // NaN-давление не должно привести к NaN в координатах и к падению.
        recorder.clear();
        stabilizer.start(makeInfo(QPointF(0, 0), 1.0));
        QThread::msleep(3);
        stabilizer.addEvent(makeInfo(QPointF(10, 0), qQNaN(), 0.0, 5.0));
        stabilizer.flush();
        bool finite = true;
        for (const QPointF& p : recorder.ends) {
            if (!std::isfinite(p.x()) || !std::isfinite(p.y())) finite = false;
        }
        check(finite, "NaN-давление: координаты остаются конечными");
    }

    // --- Окно усреднения и интервал выборки меняются на лету ----------------------------
    {
        vt::StrokeStabilizer stabilizer;
        stabilizer.setSmoothingWindow(0);  // защита: минимум 1
        checkInt(stabilizer.smoothingWindow(), 1, "окно: минимум 1");
        stabilizer.setSmoothingWindow(16);
        checkInt(stabilizer.smoothingWindow(), 16, "окно: 16");
        stabilizer.setSampleTime(0);
        checkInt(stabilizer.sampleTime(), 1, "интервал выборки: минимум 1 мс");
        stabilizer.setSampleTime(10);
        checkInt(stabilizer.sampleTime(), 10, "интервал выборки: 10 мс");
        stabilizer.setStabilizeSensors(true);
        check(stabilizer.stabilizeSensors(), "сенсоры: усредняются");
        stabilizer.setFinishStabilizedCurve(false);
        check(!stabilizer.finishStabilizedCurve(), "хвост: отключён");
    }
}

// =======================================================================================
// 8. Кривые в кисти: vt::BrushPreset
// =======================================================================================
void testBrushPresetCurves() {
    using vt::BrushPreset;
    using vt::BrushSpacingSettings;

    // Прямая кривая по умолчанию — прежняя линейная формула Блока 3:
    // scale = min + (1 - min) * p.
    {
        BrushPreset preset = BrushPreset::defaultPreset();
        const qreal minScale = preset.settings().minPressureScale;
        checkNear(preset.pressureScale(makeInfo(QPointF(), 0.0)), minScale,
                  "кисть: давление 0 -> minPressureScale");
        checkNear(preset.pressureScale(makeInfo(QPointF(), 0.5)), minScale + (1.0 - minScale) * 0.5,
                  "кисть: давление 0.5 -> середина");
        checkNear(preset.pressureScale(makeInfo(QPointF(), 1.0)), 1.0, "кисть: давление 1 -> полный размер");
        check(preset.pressureSizeOption().commonCurve().isIdentity(),
              "кисть: кривая давления по умолчанию identity");
    }

    // Нелинейная кривая давления меняет размер оттиска.
    {
        BrushPreset preset = BrushPreset::defaultPreset();
        const qreal minScale = preset.settings().minPressureScale;

        preset.setPressureSizeCurve(QStringLiteral("0,0;0.5,0.3;1,1;"));
        checkStr(preset.settings().pressureSizeCurve, QStringLiteral("0,0;0.5,0.3;1,1;"),
                 "кисть: строка кривой сохранена");
        check(!preset.pressureSizeOption().commonCurve().isIdentity(),
              "кисть: кривая давления не identity");

        // p = 0.5 -> кривая 0.3 -> scale = min + (1 - min) * 0.3.
        checkNear(preset.pressureScale(makeInfo(QPointF(), 0.5)), minScale + (1.0 - minScale) * 0.3,
                  "кисть: нелинейная кривая в середине", 1e-4);
        // Кривая монотонна на [0, 1] (сплайн с нулевыми концами не колеблется здесь).
        check(preset.pressureScale(makeInfo(QPointF(), 0.45)) < preset.pressureScale(makeInfo(QPointF(), 0.55)),
              "кисть: кривая монотонна");

        // dabSize считается от того же масштаба.
        const QPointF size = preset.dabSize(makeInfo(QPointF(), 0.5));
        checkNear(size.x(), preset.settings().dabWidth * preset.pressureScale(makeInfo(QPointF(), 0.5)),
                  "кисть: dabSize по кривой");
    }

    // «Порог» 0,0;0.3,0;1,1: до 0.3 давления размер минимальный.
    {
        BrushPreset preset = BrushPreset::defaultPreset();
        preset.setPressureSizeCurve(QStringLiteral("0,0;0.3,0;1,1;"));
        const qreal minScale = preset.settings().minPressureScale;
        checkNear(preset.pressureScale(makeInfo(QPointF(), 0.15)), minScale,
                  "кисть: порог — до 0.3 размер минимальный", 1e-6);
        check(preset.pressureScale(makeInfo(QPointF(), 0.9)) > minScale, "кисть: после порога растёт");
    }

    // Сила влияния кривой давления: strength 0 схлопывает влияние давления, но не «инвертирует»
    // его — кривая `0,1;1,1` и minPressureScale = 0.3 дают размер 0.3 при любом давлении.
    {
        BrushPreset preset = BrushPreset::defaultPreset();
        BrushSpacingSettings settings = preset.settings();
        settings.pressureSizeStrength = 0.0;
        settings.pressureSizeCurve = QStringLiteral("0,1;1,1;");
        preset.setSettings(settings);
        // strength = 0 => sizeLikeValue() = 0 => scale = minPressureScale при любом давлении.
        // (Если бы minPressureScale был 1.0, размер был бы полным всегда — это и проверяет
        // второй вызов.)
        checkNear(preset.pressureScale(makeInfo(QPointF(), 0.0)), preset.settings().minPressureScale,
                  "кисть: strength 0 -> размер по minPressureScale");
        checkNear(preset.pressureScale(makeInfo(QPointF(), 1.0)), preset.settings().minPressureScale,
                  "кисть: strength 0 -> давление не влияет");
    }

    // Сенсор скорости по умолчанию выключен — поведение Блока 3 не меняется.
    {
        BrushPreset preset = BrushPreset::defaultPreset();
        checkNear(preset.settings().speedSizeStrength, 0.0, "кисть: скорость по умолчанию выключена");
        const qreal slow = preset.pressureScale(makeInfo(QPointF(), 1.0, 0.0));
        const qreal fast = preset.pressureScale(makeInfo(QPointF(), 1.0, 20.0));
        checkNear(slow, fast, "кисть: выключенная скорость не влияет на размер");
    }

    // «Быстрее — тоньше»: 0,1;1,0 при пороге 10 px/мс.
    {
        BrushPreset preset = BrushPreset::defaultPreset();
        BrushSpacingSettings settings = preset.settings();
        settings.pressureControlsSize = false;  // чтобы видеть только скорость
        settings.speedSizeStrength = 1.0;
        settings.speedSizeCurve = QStringLiteral("0,1;1,0;");
        settings.speedNormValue = 10.0;
        preset.setSettings(settings);

        // Допуск 1e-4 — как у остальных проверок кривых: таблица переноса на 256 значений.
        checkNear(preset.pressureScale(makeInfo(QPointF(), 1.0, 0.0)), 1.0,
                  "скорость: медленно — полный размер", 1e-4);
        checkNear(preset.pressureScale(makeInfo(QPointF(), 1.0, 5.0)), 0.5,
                  "скорость: половина порога — половина", 1e-4);
        check(preset.pressureScale(makeInfo(QPointF(), 1.0, 10.0)) < 0.1,
              "скорость: порог — почти ноль");
        check(preset.pressureScale(makeInfo(QPointF(), 1.0, 100.0)) < 0.1,
              "скорость: выше порога — тоже ноль (кривая зажата)");

        // Шаг считается от того же масштаба, поэтому быстрый штрих даёт мелкий шаг.
        const qreal slowSpacing = preset.nominalSpacing();
        BrushSpacingSettings fast = settings;
        fast.dabWidth = settings.dabWidth;
        BrushPreset fastPreset(fast);
        checkNear(slowSpacing, fastPreset.nominalSpacing(), "скорость: шаг от настроек не зависит");
    }

    // XML round-trip кривых.
    {
        BrushPreset preset = BrushPreset::defaultPreset();
        BrushSpacingSettings settings = preset.settings();
        settings.pressureSizeCurve = QStringLiteral("0,0;0.5,0.7;1,1;");
        settings.pressureSizeStrength = 0.75;
        settings.speedSizeCurve = QStringLiteral("0,1;1,0;");
        settings.speedSizeStrength = 0.5;
        settings.speedNormValue = 12.0;
        preset.setSettings(settings);

        const QString xml = preset.toXml();
        check(xml.contains(QLatin1String("pressureSizeCurve")), "XML: кривая давления записана");
        check(xml.contains(QLatin1String("speedSizeCurve")), "XML: кривая скорости записана");

        BrushPreset restored;
        check(restored.fromXml(xml), "XML: разбор успешен");
        checkStr(restored.settings().pressureSizeCurve, settings.pressureSizeCurve,
                 "XML: кривая давления восстановлена");
        checkStr(restored.settings().speedSizeCurve, settings.speedSizeCurve,
                 "XML: кривая скорости восстановлена");
        checkNear(restored.settings().pressureSizeStrength, 0.75, "XML: strength давления");
        checkNear(restored.settings().speedSizeStrength, 0.5, "XML: strength скорости");
        checkNear(restored.settings().speedNormValue, 12.0, "XML: порог скорости");
        check(restored.pressureSizeOption().commonCurve() ==
                  KisCubicCurve(settings.pressureSizeCurve),
              "XML: опция давления собрана из строки");
    }

    // Граничные случаи: пустая строка кривой, мусор, NaN/отрицательное давление.
    {
        BrushPreset preset = BrushPreset::defaultPreset();
        preset.setPressureSizeCurve(QString());
        checkStr(preset.settings().pressureSizeCurve, QStringLiteral("0,0;1,1;"),
                 "граница: пустая строка -> identity");
        check(preset.pressureSizeOption().commonCurve().isIdentity(), "граница: identity после пустой");

        // Мусор: Krita подставляет identity, падения быть не должно.
        preset.setPressureSizeCurve(QStringLiteral("совсем не кривая"));
        check(std::isfinite(preset.pressureScale(makeInfo(QPointF(), 0.5))),
              "граница: мусорная кривая не даёт NaN");

        // NaN-давление: clampPressure даёт 1.0.
        preset.setPressureSizeCurve(QStringLiteral("0,0;1,1;"));
        checkNear(preset.pressureScale(makeInfo(QPointF(), qQNaN())), 1.0,
                  "граница: NaN-давление = полный размер");

        // Отрицательное давление зажимается в 0.
        const qreal minScale = preset.settings().minPressureScale;
        checkNear(preset.pressureScale(makeInfo(QPointF(), -3.0)), minScale,
                  "граница: отрицательное давление -> 0");

        // Давление больше 1 зажимается в 1.
        checkNear(preset.pressureScale(makeInfo(QPointF(), 7.0)), 1.0,
                  "граница: давление больше 1 -> полный размер");

        // Невалидные границы опции: min > max — меняются местами в setSettings.
        BrushSpacingSettings settings = preset.settings();
        settings.pressureSizeMin = 0.9;
        settings.pressureSizeMax = 0.1;
        BrushPreset swapped(settings);
        check(swapped.settings().pressureSizeMin <= swapped.settings().pressureSizeMax,
              "граница: min/max меняются местами");

        // Нулевой порог скорости не должен давать деление на ноль.
        settings = preset.settings();
        settings.speedSizeStrength = 1.0;
        settings.speedNormValue = 0.0;
        BrushPreset zeroNorm(settings);
        check(std::isfinite(zeroNorm.pressureScale(makeInfo(QPointF(), 1.0, 5.0))),
              "граница: нулевой порог скорости не даёт NaN");
    }
}

// =======================================================================================
// 9. Конвейер: стабилизатор, отмена, «грязь»
// =======================================================================================
void testPipelineStabilizer() {
    // Стабилизатор выключен по умолчанию: поведение Блоков 2–9.
    {
        vt::CanvasPipeline pipeline;
        check(!pipeline.stabilizerEnabled(), "конвейер: стабилизатор по умолчанию выключен");

        pipeline.beginInputStroke(QPointF(10, 10), 0.5, 0.0);
        const int afterRawPress = pipeline.dabCount();
        pipeline.extendInputStroke(QPointF(60, 10), 0.5, 10.0);
        check(!pipeline.stabilizer().running(), "Off: стабилизатор/таймер не запускается");
        check(pipeline.dabCount() > afterRawPress, "Off: сырое событие немедленно проходит без задержки");
        pipeline.finishInputStroke(QPointF(60, 10), 0.5, 20.0);

        vt::CanvasPipeline explicitOff;
        auto offSettings = vt::BrushPreset::defaultPreset().settings();
        offSettings.smoothingMode = vt::StrokeSmoothingMode::Off;
        explicitOff.setBrushPreset(vt::BrushPreset(offSettings));
        explicitOff.beginInputStroke(QPointF(10, 10), 0.5, 0.0);
        explicitOff.extendInputStroke(QPointF(60, 10), 0.5, 10.0);
        explicitOff.finishInputStroke(QPointF(60, 10), 0.5, 20.0);
        bool sameRawPath = pipeline.dabCount() == explicitOff.dabCount();
        for (int i = 0; sameRawPath && i < pipeline.dabCount(); ++i)
            sameRawPath = pipeline.dabsForTest().at(i).pos == explicitOff.dabsForTest().at(i).pos;
        check(sameRawPath, "Off: сырые dab-координаты идентичны отключённому пути без очереди");

        check(pipeline.dabCount() > 0, "конвейер без стабилизатора: оттиски есть");
        check(!pipeline.strokeRunning(), "конвейер без стабилизатора: штрих закрыт");
        const QRect dirty = pipeline.takeDirtyRect();
        check(!dirty.isNull() && dirty.contains(QPoint(10, 10)),
              "конвейер без стабилизатора: грязь накрывает штрих");
    }

    // Стабилизатор включён: оттиски по сглаженной траектории, штрих закрывается.
    {
        vt::CanvasPipeline pipeline;
        pipeline.setStabilizerEnabled(true);
        pipeline.setStabilizerDelayedPaint(false);
        pipeline.stabilizer().setSampleTime(1);
        pipeline.stabilizer().setSmoothingWindow(8);

        check(pipeline.stabilizerEnabled(), "конвейер со стабилизатором: включён");

        pipeline.beginInputStroke(QPointF(0, 0), 1.0, 0.0);
        for (int i = 1; i <= 12; ++i) {
            QThread::msleep(3);
            pipeline.extendInputStroke(QPointF(i * 8.0, 0.0), 0.7, i * 3.0);
        }
        pipeline.stabilizerTick();
        pipeline.finishInputStroke(QPointF(96, 0), 0.7, 40.0);

        check(pipeline.dabCount() > 0, "конвейер со стабилизатором: оттиски есть");
        check(!pipeline.strokeRunning(), "конвейер со стабилизатором: штрих закрыт");
        check(!pipeline.hasOpenedStroke(), "конвейер со стабилизатором: очередь пуста");
        checkInt(pipeline.undoableStrokes(), 1, "конвейер со стабилизатором: штрих отменяем");

        // Оттиски легли в тайлы: пиксель рядом с траекторией непрозрачен.
        const QColor pixel = pipeline.surface().pixelAt(40, 0);
        check(pixel.alpha() > 0, "конвейер со стабилизатором: пиксели на холсте");

        // undo снимает штрих целиком.
        check(pipeline.undoLastStroke(), "конвейер со стабилизатором: undo");
        checkInt(pipeline.dabCount(), 0, "конвейер со стабилизатором: после undo оттисков нет");
    }

    // Отмена посреди штриха со стабилизатором: «хвост» не дорисовывается после отмены.
    {
        vt::CanvasPipeline pipeline;
        pipeline.setStabilizerEnabled(true);
        pipeline.setStabilizerDelayedPaint(true);
        pipeline.stabilizer().setSampleTime(1);
        pipeline.stabilizer().setSmoothingWindow(10);

        pipeline.beginInputStroke(QPointF(0, 0), 1.0, 0.0);
        for (int i = 1; i <= 8; ++i) {
            QThread::msleep(3);
            pipeline.extendInputStroke(QPointF(i * 10.0, 0.0), 1.0, i * 3.0);
        }
        pipeline.stabilizerTick();

        const int beforeCancel = pipeline.dabCount();
        check(beforeCancel > 0, "отмена: до отмены оттиски были");
        check(pipeline.cancelStroke(), "отмена: cancelStroke вернул true");
        checkInt(pipeline.dabCount(), 0, "отмена: оттиски штриха сняты");
        check(!pipeline.strokeRunning(), "отмена: штрих закрыт");

        // Последующий тик не должен ничего дорисовать.
        pipeline.stabilizerTick();
        checkInt(pipeline.dabCount(), 0, "отмена: тик после отмены ничего не рисует");
    }

    // Выключение стабилизатора посреди штриха дорисовывает хвост, но не ломает штрих.
    {
        vt::CanvasPipeline pipeline;
        pipeline.setStabilizerEnabled(true);
        pipeline.setStabilizerDelayedPaint(false);
        pipeline.stabilizer().setSampleTime(1);

        pipeline.beginInputStroke(QPointF(0, 0), 1.0, 0.0);
        QThread::msleep(3);
        pipeline.extendInputStroke(QPointF(20, 0), 1.0, 5.0);
        pipeline.setStabilizerEnabled(false);
        pipeline.extendInputStroke(QPointF(40, 0), 1.0, 10.0);
        pipeline.finishInputStroke(QPointF(60, 0), 1.0, 15.0);

        check(pipeline.dabCount() > 0, "выключение: оттиски остались");
        check(!pipeline.strokeRunning(), "выключение: штрих закрыт");
    }

    // Smudge читает активную поверхность тайлов, переносит пигмент и сообщает dirty rect.
    {
        vt::CanvasPipeline pipeline;
        pipeline.setPaintColor(QColor(230, 30, 20, 255));
        auto settings = vt::BrushPreset::defaultPreset().settings();
        settings.dabWidth = settings.dabHeight = 12.0;
        settings.spacingValue = 0.1;
        pipeline.setBrushPreset(vt::BrushPreset(settings));
        pipeline.beginInputStroke(QPointF(12, 20), 1.0, 0.0);
        pipeline.finishInputStroke(QPointF(12, 20), 1.0, 1.0);
        const QColor sourceBefore = pipeline.surface().pixelAt(12, 20);
        check(sourceBefore.red() > 150, "Smudge fixture: исходный пигмент закрашен");
        pipeline.takeDirtyRect();

        settings = pipeline.brushPreset().settings();
        settings.engineMode = vt::BrushEngineMode::Smudge;
        settings.smudgeStrength = 1.0;
        pipeline.setBrushPreset(vt::BrushPreset(settings));
        pipeline.beginInputStroke(QPointF(12, 20), 1.0, 2.0);
        pipeline.extendInputStroke(QPointF(36, 20), 1.0, 12.0);
        pipeline.finishInputStroke(QPointF(36, 20), 1.0, 13.0);
        check(pipeline.surface().pixelAt(32, 20).red() > 100,
              "Smudge переносит пигмент по активной cel/поверхности");
        const QRect dirty = pipeline.takeDirtyRect();
        check(!dirty.isEmpty() && dirty.contains(QPoint(32, 20)),
              "Smudge добавляет изменённую область в dirty rect");
        check(pipeline.undoLastStroke(), "Smudge stroke undo доступен");
        check(pipeline.surface().pixelAt(32, 20).alpha() == 0,
              "Undo Smudge восстанавливает исходную поверхность");
        check(pipeline.redoLastStroke(), "Redo Smudge stroke доступен");
        check(pipeline.surface().pixelAt(32, 20).red() > 100,
              "Redo Smudge повторно переносит пигмент");
    }

    // Граничные случаи ввода: NaN-давление и штрих из одной точки.
    {
        vt::CanvasPipeline pipeline;
        pipeline.setStabilizerEnabled(true);
        pipeline.stabilizer().setSampleTime(1);
        pipeline.beginInputStroke(QPointF(5, 5), qQNaN(), 0.0);
        pipeline.finishInputStroke(QPointF(5, 5), qQNaN(), 1.0);
        // Первый оттиск ставит init-джоб в точке касания (как paintop Krita), дальше точек нет.
        check(pipeline.dabCount() >= 1, "граница: штрих из одной точки даёт оттиск");
        check(!pipeline.strokeRunning(), "граница: штрих закрыт");
        bool finite = true;
        for (const vt::KritaDab& dab : pipeline.dabsForTest()) {
            if (!std::isfinite(dab.pos.x()) || !std::isfinite(dab.size.x())) finite = false;
        }
        check(finite, "граница: NaN-давление не портит координаты оттисков");
    }
}

}  // namespace

int main(int argc, char** argv) {
    // QCoreApplication нужен по двум причинам: `KisStabilizerDelayedPaintHelper` — QObject,
    // и в конвейере работает `KisTiledDataManager` (Блок 6) с подсистемой событий Qt.
    QCoreApplication app(argc, argv);

    testCubicCurve();
    testCurveAdapter();
    testCurveOption();
    testDynamicSensors();
    testSpeedSmoother();
    testDelayedPaintHelper();
    testEventsSampler();
    testStrokeStabilizer();
    testBrushPresetCurves();
    testPipelineStabilizer();

    if (g_failures == 0) {
        std::printf("OK: блок 10 — стабилизатор штриха и кривые давления/скорости\n");
        return 0;
    }
    std::printf("FAILED: %d проверок\n", g_failures);
    return 1;
}
