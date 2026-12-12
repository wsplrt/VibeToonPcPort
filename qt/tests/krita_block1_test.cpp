// Блок 1 прямого переноса Krita: проверяем именно СКОПИРОВАННЫЙ код Krita, а не наши
// формулы рядом с ним.
//
//   * libs/image/kis_spacing_information.h      — спейсинг в родном типе Krita;
//   * libs/image/kis_timing_information.h       — интервальный (airbrush) спейсинг;
//   * libs/image/brushengine/KisStrokeSpeedMeasurer.cpp — измеритель скорости штриха;
//   * наш слой: dabSpacingForRadius считает шаг через KisSpacingInformation,
//     vt::StrokeSpeed — тонкая обёртка над измерителем Krita.

#include "kis_spacing_information.h"
#include "KisStrokeSpeedMeasurer.h"
#include "kis_timing_information.h"
#include "StrokeSampler.h"
#include "StrokeSpeed.h"

#include <QPointF>
#include <QtGlobal>

#include <cmath>
#include <cstdio>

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

// ---------------------------------------------------------------------------------------
// KisSpacingInformation (Krita, libs/image/kis_spacing_information.h)
// ---------------------------------------------------------------------------------------
void testSpacingInformation() {
    const KisSpacingInformation isotropic(4.0);
    check(isotropic.isDistanceSpacingEnabled(), "KisSpacingInformation: спейсинг включён по умолчанию");
    check(isotropic.isIsotropic(), "KisSpacingInformation(4.0): изотропный");
    checkNear(isotropic.distanceSpacing().x(), 4.0, "изотропный шаг по X");
    checkNear(isotropic.distanceSpacing().y(), 4.0, "изотропный шаг по Y");
    checkNear(isotropic.scalarApprox(), 4.0, "изотропный scalarApprox");
    checkNear(isotropic.rotation(), 0.0, "изотропный: без поворота");
    check(!isotropic.coordinateSystemFlipped(), "изотропный: система координат не отражена");

    // Анизотропный шаг: (3, 4) → длина вектора 5 — это и есть scalarApprox в Krita.
    const KisSpacingInformation anisotropic(QPointF(3.0, 4.0), 0.25, true);
    check(!anisotropic.isIsotropic(), "KisSpacingInformation(QPointF(3,4)): анизотропный");
    checkNear(anisotropic.distanceSpacing().x(), 3.0, "анизотропный шаг по X");
    checkNear(anisotropic.distanceSpacing().y(), 4.0, "анизотропный шаг по Y");
    checkNear(anisotropic.scalarApprox(), 5.0, "анизотропный scalarApprox = длина вектора");
    checkNear(anisotropic.rotation(), 0.25, "поворот оттиска сохраняется");
    check(anisotropic.coordinateSystemFlipped(), "отражение системы координат сохраняется");

    const KisSpacingInformation disabled(false, 9.0);
    check(!disabled.isDistanceSpacingEnabled(), "спейсинг можно отключить (airbrush по времени)");
    checkNear(disabled.distanceSpacing().x(), 9.0, "отключённый спейсинг хранит значение");
}

// ---------------------------------------------------------------------------------------
// KisTimingInformation (Krita, libs/image/kis_timing_information.h)
// ---------------------------------------------------------------------------------------
void testTimingInformation() {
    // LONG_TIME — константа Krita «примерно десять лет» вместо бесконечности.
    check(LONG_TIME > 1e11, "LONG_TIME — заведомо больше любого штриха");
    check(!std::isinf(LONG_TIME), "LONG_TIME не бесконечность (иначе ломается арифметика)");

    const KisTimingInformation off;
    check(!off.isTimedSpacingEnabled(), "KisTimingInformation(): интервальный спейсинг выключен");
    checkNear(off.timedSpacingInterval(), LONG_TIME, "выключенный интервал == LONG_TIME");

    const KisTimingInformation on(250.0);
    check(on.isTimedSpacingEnabled(), "KisTimingInformation(250): включён");
    checkNear(on.timedSpacingInterval(), 250.0, "интервал берётся как задан");
}

// ---------------------------------------------------------------------------------------
// KisStrokeSpeedMeasurer (Krita, libs/image/brushengine/KisStrokeSpeedMeasurer.cpp)
// ---------------------------------------------------------------------------------------
void testStrokeSpeedMeasurer() {
    // 10 px за 10 мс = 1 px/мс. Окно 40 мс — как в Krita для кистей.
    KisStrokeSpeedMeasurer measurer(40);
    checkNear(measurer.currentSpeed(), 0.0, "без событий скорость 0");
    checkNear(measurer.averageSpeed(), 0.0, "без событий средняя скорость 0");
    checkNear(measurer.maxSpeed(), 0.0, "без событий максимум 0");

    measurer.addSample(QPointF(0, 0), 0);
    checkNear(measurer.currentSpeed(), 0.0, "одно событие — окно пустое, скорость 0");

    measurer.addSample(QPointF(10, 0), 10);
    checkNear(measurer.currentSpeed(), 1.0, "10 px за 10 мс → 1 px/мс");
    checkNear(measurer.averageSpeed(), 1.0, "средняя от начала штриха тоже 1 px/мс");
    checkNear(measurer.maxSpeed(), 0.0, "максимум не фиксируется, пока не набралось окно 40 мс");

    measurer.addSample(QPointF(30, 0), 20);
    checkNear(measurer.currentSpeed(), 1.5, "30 px за 20 мс → 1.5 px/мс по окну");
    checkNear(measurer.averageSpeed(), 1.5, "средняя от начала штриха — 1.5 px/мс");
    checkNear(measurer.maxSpeed(), 0.0, "окно ещё не набрано (20 мс < 40) — максимум не зафиксирован");

    measurer.addSample(QPointF(80, 0), 40);
    // К этому моменту прошло 40 мс — Krita фиксирует максимум по окну сглаживания.
    checkNear(measurer.currentSpeed(), 2.0, "80 px за 40 мс → 2.0 px/мс");
    checkNear(measurer.maxSpeed(), 2.0, "после окна 40 мс максимум зафиксирован");
    checkNear(measurer.averageSpeed(), 2.0, "средняя от начала штриха — 2.0 px/мс");

    // addSamples: пачка точек за одно событие — время между ними Krita распределяет сама.
    KisStrokeSpeedMeasurer batch(40);
    QVector<QPointF> points;
    points << QPointF(0, 0) << QPointF(5, 0) << QPointF(10, 0);
    batch.addSamples(points, 20);
    check(batch.averageSpeed() > 0.0, "addSamples: пачка точек даёт ненулевую среднюю скорость");

    // reset действительно обнуляет состояние.
    batch.reset();
    checkNear(batch.currentSpeed(), 0.0, "reset: текущая скорость 0");
    checkNear(batch.maxSpeed(), 0.0, "reset: максимум 0");
    checkNear(batch.averageSpeed(), 0.0, "reset: средняя 0");

    // Обратный ход времени не должен ронять приложение: Krita внутри проверяет порядок.
    KisStrokeSpeedMeasurer weird(40);
    weird.addSample(QPointF(0, 0), 100);
    weird.addSample(QPointF(5, 0), 50);
    check(std::isfinite(weird.currentSpeed()), "обратное время: скорость остаётся конечной");
}

// ---------------------------------------------------------------------------------------
// Наша обёртка vt::StrokeSpeed поверх измерителя Krita
// ---------------------------------------------------------------------------------------
void testStrokeSpeedWrapper() {
    vt::StrokeSpeed speed(40);
    check(!speed.hasSample(), "StrokeSpeed: до штриха событий нет");
    checkNear(speed.current(), 0.0, "StrokeSpeed: до штриха скорость 0");

    speed.addSample(QPointF(0, 0), 0);
    speed.addSample(QPointF(8, 0), 10);
    check(speed.hasSample(), "StrokeSpeed: событие учтено");
    checkNear(speed.current(), 0.8, "StrokeSpeed: 8 px за 10 мс → 0.8 px/мс");

    speed.reset();
    check(!speed.hasSample(), "StrokeSpeed: reset очищает признак события");
    checkNear(speed.current(), 0.0, "StrokeSpeed: после reset скорость 0");
    checkNear(speed.max(), 0.0, "StrokeSpeed: после reset максимум 0");

    speed.begin();
    check(speed.elapsedMs() >= 0, "StrokeSpeed: begin запускает часы");
    speed.addPoint(QPointF(1, 1));
    check(speed.hasSample(), "StrokeSpeed: addPoint учитывает точку");
}

// ---------------------------------------------------------------------------------------
// Наш шаг оттисков теперь считается через тип Krita
// ---------------------------------------------------------------------------------------
void testDabSpacingThroughKritaType() {
    // Те же числа, что в нативном dabSpacing (DesktopStrokeSampler.h) и в тесте Qt.
    checkNear(vt::dabSpacingForRadius(0.01), 0.5, "шаг: радиус 0.01 → минимум 0.5 px");
    checkNear(vt::dabSpacingForRadius(1.0), 0.5, "шаг: радиус 1 → 0.5 px");
    checkNear(vt::dabSpacingForRadius(5.0), 1.0, "шаг: радиус 5 → 1.0 px");
    checkNear(vt::dabSpacingForRadius(20.0), 4.0, "шаг: радиус 20 → 4.0 px");
    checkNear(vt::dabSpacingForRadius(60.0), 12.0, "шаг: радиус 60 → 12.0 px");
    checkNear(vt::dabSpacingForRadius(240.0), 48.0, "шаг: радиус 240 → 48.0 px");

    // Инвариант непрерывности: шаг никогда не больше радиуса.
    for (qreal r = 0.1; r < 400.0; r += 0.7) {
        const qreal step = vt::dabSpacingForRadius(r);
        check(step <= std::max<qreal>(0.5, r) + 1e-9, "шаг не больше радиуса (мазок без разрывов)");
        check(step >= 0.5 - 1e-9, "шаг не меньше 0.5 px");
    }

    // Мусор на входе не превращается в NaN.
    const qreal nan = std::nan("");
    checkNear(vt::dabSpacingForRadius(nan), 0.5, "шаг: NaN радиуса → минимум");
    checkNear(vt::dabSpacingForRadius(0.0), 0.5, "шаг: нулевой радиус → минимум");
    checkNear(vt::dabSpacingForRadius(10.0, 0.0), 0.5, "шаг: нулевой коэффициент → минимум");

    // Шаг через KisSpacingInformation эквивалентен прямому расчёту «доля диаметра».
    const qreal r = 32.0;
    const qreal coeff = 0.10;
    const KisSpacingInformation reference(2.0 * r * coeff);
    checkNear(vt::dabSpacingForRadius(r, coeff), reference.scalarApprox(),
              "dabSpacingForRadius == KisSpacingInformation.scalarApprox (родной тип Krita)");
}

}  // namespace

int main() {
    testSpacingInformation();
    testTimingInformation();
    testStrokeSpeedMeasurer();
    testStrokeSpeedWrapper();
    testDabSpacingThroughKritaType();

    if (g_failures == 0) {
        std::printf("OK: Блок 1 Krita (спейсинг, тайминг, измеритель скорости) пройден\n");
    }
    return g_failures == 0 ? 0 : 1;
}
