// Krita-блок 2: движок шага оттисков (`KisDistanceInformation` + `KisPaintInformation`) и
// родной цикл `KisPaintOpUtils::paintLine()`.
//
// Проверяем именно скопированный код Krita:
//   * `KisPaintInformation` — позиция, давление, время, XML-сериализация (KisDomUtils);
//   * `KisDistanceInformation` — накопленный шаг, интервал спейсинга, регистрация оттисков;
//   * `KisPaintOpUtils::paintLine()` — цикл, который в Krita вызывают кисти.
// Наш слой (`vt::StrokeStepper`) только передаёт точки и складывает результат.

#include <QDomDocument>
#include <QPointF>
#include <QVector>
#include <QtGlobal>

#include <algorithm>
#include <cmath>
#include <limits>
#include <cstdio>

#include "StrokeStepper.h"
#include "kis_distance_information.h"
#include "kis_paint_information.h"
#include "kis_spacing_information.h"
#include "kis_paintop_utils.h"
#include "kis_timing_information.h"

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
        std::printf("FAIL: %s (получено %.6f, ожидалось %.6f)\n", what, double(actual), double(expected));
        ++g_failures;
    }
}

qreal distanceBetween(const QPointF& a, const QPointF& b) {
    return std::hypot(b.x() - a.x(), b.y() - a.y());
}

// ---------------------------------------------------------------------------------------
// KisPaintInformation: то, что Krita отдаёт кисти на каждый оттиск
// ---------------------------------------------------------------------------------------
void testPaintInformation() {
    const KisPaintInformation info(QPointF(12.5, 7.25), 0.4);
    checkNear(info.pos().x(), 12.5, "KisPaintInformation.pos().x");
    checkNear(info.pos().y(), 7.25, "KisPaintInformation.pos().y");
    checkNear(info.pressure(), 0.4, "KisPaintInformation.pressure");

    // mix() — интерполяция оттиска между двумя событиями (используется в paintLine).
    const KisPaintInformation a(QPointF(0, 0), 0.2);
    const KisPaintInformation b(QPointF(100, 50), 0.8);
    const KisPaintInformation mid = KisPaintInformation::mix(0.5, a, b);
    checkNear(mid.pos().x(), 50.0, "mix: середина по X");
    checkNear(mid.pos().y(), 25.0, "mix: середина по Y");
    checkNear(mid.pressure(), 0.5, "mix: середина по давлению");

    // XML-сериализация — родной путь Krita (KisDomUtils + QDomDocument).
    QDomDocument doc;
    QDomElement el = doc.createElement("paint_information");
    doc.appendChild(el);
    info.toXML(doc, el);
    const KisPaintInformation restored = KisPaintInformation::fromXML(el);
    checkNear(restored.pos().x(), 12.5, "toXML/fromXML: X сохраняется");
    checkNear(restored.pos().y(), 7.25, "toXML/fromXML: Y сохраняется");
    checkNear(restored.pressure(), 0.4, "toXML/fromXML: давление сохраняется");
}

// ---------------------------------------------------------------------------------------
// KisDistanceInformation: движок решает, где поставить следующий оттиск
// ---------------------------------------------------------------------------------------
void testDistanceInformation() {
    // getSpacingInterval() в Krita — это интервал, через который paintop пересчитывает спейсинг
    // (задаётся конструктором), а сам шаг оттисков лежит в currentSpacing().
    KisDistanceInformation distance(LONG_TIME, LONG_TIME, 0);
    distance.updateSpacing(KisSpacingInformation(10.0));
    check(distance.currentSpacing().isDistanceSpacingEnabled(), "спейсинг по расстоянию включён");
    checkNear(distance.currentSpacing().distanceSpacing().x(), 10.0, "шаг оттисков берётся из KisSpacingInformation");
    checkNear(distance.getSpacingInterval(), LONG_TIME, "интервал обновления спейсинга — из конструктора");
    check(!distance.isStarted(), "до первого оттиска штрих не начат");
    check(!distance.hasLastPaintInformation(), "до первого оттиска нет данных о пере");
}

// Вспомогательный «paintop» для прямых проверок KisDistanceInformation.
class CountingOp {
public:
    QVector<QPointF> dabs;
    KisSpacingInformation paintAt(const KisPaintInformation& info) {
        dabs.append(info.pos());
        return KisSpacingInformation(10.0);
    }
    KisTimingInformation updateTimingImpl(const KisPaintInformation&) { return KisTimingInformation(); }
    void updateSpacing(const KisPaintInformation&, KisDistanceInformation&) {}
    void updateTiming(const KisPaintInformation&, KisDistanceInformation&) {}
};

// ---------------------------------------------------------------------------------------
// Родной цикл Krita через vt::StrokeStepper
// ---------------------------------------------------------------------------------------
void testStepperStraightLine() {
    constexpr qreal spacing = 10.0;
    vt::StrokeStepper stepper(spacing);
    checkNear(stepper.spacing(), spacing, "StrokeStepper: шаг сохраняется");

    QVector<vt::KritaDab> dabs = stepper.begin(QPointF(0, 0), 0.0, 1.0);
    check(dabs.size() == 1, "начало штриха даёт ровно один оттиск в точке касания");
    checkNear(dabs.first().pos.x(), 0.0, "первый оттиск в точке касания");

    // События идут вдвое чаще шага: движок Krita сам решает, где ставить оттиски.
    for (qreal x = 5.0; x <= 200.0; x += 5.0) {
        dabs += stepper.stepTo(QPointF(x, 0), x, 1.0);
    }

    check(dabs.size() >= 19 && dabs.size() <= 22,
          "200 px при шаге 10 → около 21 оттиска (20 плюс касание)");

    // Расстояние между соседними оттисками не должно превышать шаг (иначе мазок рвётся)
    // и не должно схлопываться в ноль.
    qreal maxGap = 0.0;
    qreal minGap = 1e9;
    for (int i = 1; i < dabs.size(); ++i) {
        const qreal gap = distanceBetween(dabs[i - 1].pos, dabs[i].pos);
        maxGap = std::max(maxGap, gap);
        minGap = std::min(minGap, gap);
    }
    check(maxGap <= spacing + 0.5, "зазор между оттисками не больше шага");
    check(minGap > 0.1, "оттиски не дублируются в одной точке");

    // Все оттиски — на линии y=0, и координата X монотонно растёт.
    bool monotone = true;
    bool onLine = true;
    for (int i = 0; i < dabs.size(); ++i) {
        onLine = onLine && std::abs(dabs[i].pos.y()) < 1e-6;
        if (i > 0) monotone = monotone && dabs[i].pos.x() >= dabs[i - 1].pos.x();
    }
    check(onLine, "прямой штрих даёт оттиски на прямой");
    check(monotone, "оттиски идут по направлению штриха");

    check(stepper.totalDabs() == dabs.size(), "totalDabs совпадает с числом выданных оттисков");
}

void testStepperContinuesAcrossSegments() {
    constexpr qreal spacing = 8.0;
    vt::StrokeStepper stepper(spacing);
    QVector<vt::KritaDab> dabs = stepper.begin(QPointF(0, 0), 0.0, 1.0);

    // Ломаная: вправо, вниз, влево — как реальный жест мышью по пикселям.
    const QVector<QPointF> path = {
        QPointF(40, 0), QPointF(80, 0), QPointF(80, 40), QPointF(80, 80), QPointF(40, 80), QPointF(0, 80)};
    qreal t = 0.0;
    for (const QPointF& p : path) {
        t += 16.0;
        dabs += stepper.stepTo(p, t, 1.0);
    }

    check(dabs.size() > 20, "ломаная 200 px при шаге 8 даёт много оттисков");

    // Шаг не должен «теряться» на стыке сегментов: расстояние между соседними оттисками
    // остаётся в пределах шага и на повороте.
    qreal maxGap = 0.0;
    for (int i = 1; i < dabs.size(); ++i) {
        maxGap = std::max(maxGap, distanceBetween(dabs[i - 1].pos, dabs[i].pos));
    }
    check(maxGap <= spacing + 0.5, "на стыке сегментов шаг не превышает интервал");

    // Последний оттиск не ушёл за пределы пути.
    const QPointF last = dabs.last().pos;
    check(last.x() >= -1e-6 && last.x() <= 80.0 + 1e-6, "последний оттиск внутри пути по X");
    check(last.y() >= -1e-6 && last.y() <= 80.0 + 1e-6, "последний оттиск внутри пути по Y");
}

void testStepperSmallSpacing() {
    vt::StrokeStepper stepper(2.0);
    QVector<vt::KritaDab> dabs = stepper.begin(QPointF(0, 0), 0.0, 1.0);
    for (qreal x = 1.0; x <= 100.0; x += 1.0) {
        dabs += stepper.stepTo(QPointF(x, 0), x, 1.0);
    }
    // 100 px при шаге 2 → 50 оттисков плюс касание; допускаем ±2 из-за округления в движке.
    check(dabs.size() >= 49 && dabs.size() <= 53, "мелкий шаг 2 px даёт ~51 оттиск на 100 px");

    // Нулевой/отрицательный шаг не должен превращаться в бесконечный цикл.
    vt::StrokeStepper degenerate(0.0);
    check(degenerate.spacing() > 0.0, "нулевой шаг заменяется безопасным минимумом");
    QVector<vt::KritaDab> few = degenerate.begin(QPointF(0, 0), 0.0, 1.0);
    few += degenerate.stepTo(QPointF(10, 0), 10.0, 1.0);
    check(!few.isEmpty(), "вырожденный шаг всё равно даёт оттиски");
}

void testBrushOpacityFlowHardnessPreset() {
    vt::BrushSpacingSettings settings;
    settings.opacity = 0.42;
    settings.flow = 0.27;
    settings.hardness = 0.83;
    vt::BrushPreset preset(settings);
    vt::StrokeStepper stepper(preset);
    const auto dabs = stepper.begin(QPointF(3, 4), 0.0, 1.0);
    check(dabs.size() == 1, "brush settings generate an initial dab");
    if (!dabs.isEmpty()) {
        checkNear(dabs.first().opacity, 0.42, "dab carries brush opacity");
        checkNear(dabs.first().flow, 0.27, "dab carries brush flow");
        checkNear(dabs.first().hardness, 0.83, "dab carries brush hardness");
    }
    const QString xml = preset.toXml();
    vt::BrushPreset restored;
    check(restored.fromXml(xml), "brush visual settings round-trip in preset XML");
    checkNear(restored.settings().opacity, 0.42, "preset opacity restored");
    checkNear(restored.settings().flow, 0.27, "preset flow restored");
    checkNear(restored.settings().hardness, 0.83, "preset hardness restored");
    settings.opacity = 2.0;
    settings.flow = -1.0;
    settings.hardness = std::numeric_limits<qreal>::quiet_NaN();
    const vt::BrushPreset sanitized(settings);
    checkNear(sanitized.settings().opacity, 1.0, "opacity clamps to 0..1");
    checkNear(sanitized.settings().flow, 0.0, "flow clamps to 0..1");
    checkNear(sanitized.settings().hardness, 0.6, "invalid hardness uses safe default");
}

void testDistanceInfoRegistration() {
    // Прямая проверка движка: paintLine() сам двигает KisDistanceInformation и регистрирует
    // оттиски через registerPaintedDab() — ровно как в настоящей кисти Krita.
    CountingOp op;
    KisDistanceInformation distance(LONG_TIME, LONG_TIME, 0);
    distance.updateSpacing(KisSpacingInformation(10.0));

    KisPaintInformation start(QPointF(0, 0), 1.0);   // paintAt() не константный
    start.paintAt(op, &distance);
    check(distance.isStarted(), "после paintAt штрих считается начатым");
    check(op.dabs.size() == 1, "paintAt вызвал кисть один раз");
    check(distance.hasLastPaintInformation(), "движок запомнил последнюю информацию о пере");

    const KisPaintInformation next(QPointF(35, 0), 1.0);
    KisPaintOpUtils::paintLine(op, start, next, &distance, false, 0.0);

    check(op.dabs.size() == 4, "35 px при шаге 10 → три оттиска плюс начальный");
    if (op.dabs.size() == 4) {
        checkNear(op.dabs[1].x(), 10.0, "первый шаг — 10 px", 0.5);
        checkNear(op.dabs[2].x(), 20.0, "второй шаг — 20 px", 0.5);
        checkNear(op.dabs[3].x(), 30.0, "третий шаг — 30 px", 0.5);
    }
}

void testTimingInformationInStepper() {
    // Интервальный (аэрограф) спейсинг: при неподвижном пере оттиски идут по времени.
    vt::StrokeStepper stepper(4.0, 20.0);
    QVector<vt::KritaDab> dabs = stepper.begin(QPointF(0, 0), 0.0, 1.0);
    for (qreal t = 5.0; t <= 100.0; t += 5.0) {
        dabs += stepper.stepTo(QPointF(0, 0), t, 1.0);
    }
    check(dabs.size() > 1, "без движения пера временной спейсинг даёт оттиски по времени");
}

}  // namespace

int main() {
    testPaintInformation();
    testDistanceInformation();
    testStepperStraightLine();
    testStepperContinuesAcrossSegments();
    testStepperSmallSpacing();
    testBrushOpacityFlowHardnessPreset();
    testDistanceInfoRegistration();
    testTimingInformationInStepper();

    if (g_failures == 0) {
        std::printf("OK: Krita-блок 2 (KisDistanceInformation, KisPaintInformation, paintLine) пройден\n");
    }
    return g_failures == 0 ? 0 : 1;
}
