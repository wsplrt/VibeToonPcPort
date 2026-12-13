// Шаг оттисков и грязные прямоугольники по образцу KisPaintOpUtils (Krita):
// effectiveSpacing/calcAutoSpacing, равномерные оттиски между событиями, патчи-прямоугольники.

#include "StrokeSampler.h"

#include <QCoreApplication>
#include <QRect>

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

bool nearly(qreal a, qreal b, qreal eps = 1e-3) { return std::abs(a - b) <= eps; }

void checkNear(qreal actual, qreal expected, const char* what, qreal eps = 1e-3) {
    if (!nearly(actual, expected, eps)) {
        std::printf("FAIL: %s (получено %.4f, ожидалось %.4f)\n", what, double(actual), double(expected));
        ++g_failures;
    }
}

}  // namespace

int main(int argc, char** argv) {
    QCoreApplication app(argc, argv);
    using vt::DabSample;

    // --- Эффективный шаг ----------------------------------------------------------------
    // Обычный режим: доля диаметра.
    checkNear(vt::effectiveSpacing(20.0, 0.12, 1.0, false), 2.4, "шаг 12% от 20 px");
    // Авто-шаг растёт как корень (Krita: calcAutoSpacing): coeff * sqrt(diameter).
    checkNear(vt::effectiveSpacing(20.0, 1.0, 1.0, true, 0.5), 0.5 * std::sqrt(20.0), "авто-шаг от диаметра");
    checkNear(vt::effectiveSpacing(0.5, 1.0, 1.0, true, 0.5, 0.05), 0.25, "малый диаметр — линейный участок");
    // Линейный шаг от lod не зависит (в Krita lod применяется только к авто-шагу).
    checkNear(vt::effectiveSpacing(20.0, 0.12, 2.0, false), 2.4, "линейный шаг не зависит от lod");
    // Авто-шаг с lod: lod * coeff * sqrt(diameter / lod) — как calcAutoSpacing в Krita.
    checkNear(vt::effectiveSpacing(20.0, 1.0, 2.0, true, 0.5), 2.0 * 0.5 * std::sqrt(10.0), "авто-шаг с lod");
    // Нижняя граница: кисть 1 px не даёт тысячи оттисков на пиксель.
    checkNear(vt::effectiveSpacing(1.0, 0.02, 1.0, false, 0.5, 0.5), 0.5, "шаг не меньше минимума");
    // Мусор на входе не ломает вычисление.
    checkNear(vt::effectiveSpacing(std::nan(""), std::nan(""), 0.0, true, 0.5, 0.5), 0.5, "NaN → минимум");

    // --- Непрерывность мазка (та же формула, что в нативном движке) ---------------------
    // Шаг = доля ДИАМЕТРА, но не больше радиуса: иначе между оттисками появляется зазор,
    // и линия выглядит «точечками». Проверяем на всём диапазоне толщин.
    bool continuityOk = true;
    for (const qreal radius : {0.3, 1.0, 2.0, 6.0, 20.0, 60.0, 240.0}) {
        const qreal step = vt::dabSpacingForRadius(radius);
        // Шаг не больше радиуса; для тонких кистей действует минимум 0.5 px (как в нативе).
        if (!(step > 0.0) || step > std::max(radius, qreal(0.5)) + 1e-9) continuityOk = false;
        // Разбиваем 400 px на оттиски этим шагом: соседние центры не должны расходиться
        // больше чем на шаг, а покрытие — не иметь дыр.
        DabSample a;
        a.pos = QPointF(0, 0);
        a.radius = radius;
        DabSample b = a;
        b.pos = QPointF(400, 0);
        const auto line = vt::dabsAlongSegment(a, b, step, 100000);
        if (line.size() < 2) { continuityOk = false; continue; }
        for (int i = 1; i < line.size(); ++i) {
            const qreal gap = std::hypot(line[i].pos.x() - line[i - 1].pos.x(),
                                         line[i].pos.y() - line[i - 1].pos.y());
            if (gap > step + 1e-6) continuityOk = false;
        }
    }
    check(continuityOk, "оттиски идут без разрывов: шаг ≤ радиуса на всех толщинах");
    checkNear(vt::dabSpacingForRadius(20.0), 4.0, "шаг 10% диаметра для радиуса 20");
    checkNear(vt::dabSpacingForRadius(0.2), 0.5, "минимальный шаг для тонкой кисти");
    checkNear(vt::dabSpacingForRadius(0.6), 0.5, "тонкая кисть упирается в минимум, а не в радиус");
    checkNear(vt::dabSpacingForRadius(std::nan("")), 0.5, "NaN-радиус → минимальный шаг");

    // --- Оттиски вдоль отрезка ----------------------------------------------------------
    DabSample from;
    from.pos = QPointF(0, 0);
    from.pressure = 0.2;
    from.radius = 4.0;
    DabSample to;
    to.pos = QPointF(100, 0);
    to.pressure = 1.0;
    to.radius = 8.0;
    const auto dabs = vt::dabsAlongSegment(from, to, 10.0);
    check(dabs.size() == 11, "100 px при шаге 10 → 11 оттисков");
    if (dabs.size() == 11) {
        checkNear(dabs.first().pos.x(), 0.0, "первый оттиск в начале отрезка");
        checkNear(dabs.last().pos.x(), 100.0, "последний оттиск в конце отрезка");
        checkNear(dabs.first().pressure, 0.2, "давление в начале");
        checkNear(dabs.last().pressure, 1.0, "давление в конце");
        checkNear(dabs[5].pressure, 0.6, "давление интерполируется");
        checkNear(dabs.last().radius, 8.0, "радиус интерполируется");
        for (int i = 1; i < dabs.size(); ++i) {
            const qreal step = dabs[i].pos.x() - dabs[i - 1].pos.x();
            if (!nearly(step, 10.0)) {
                check(false, "шаг между оттисками равномерный");
                break;
            }
        }
    }

    // Событие почти не сдвинулось: один оттиск в конечной точке (важна смена давления).
    DabSample near = from;
    near.pos = QPointF(0.5, 0.0);
    const auto single = vt::dabsAlongSegment(from, near, 10.0);
    check(single.size() == 1, "микро-отрезок даёт один оттиск");
    if (single.size() == 1) checkNear(single.first().pos.x(), 0.5, "единственный оттиск в конце отрезка");

    // Абсурдный прыжок: пустой список вместо миллионов точек.
    DabSample far = from;
    far.pos = QPointF(1'000'000.0, 0.0);
    check(vt::dabsAlongSegment(from, far, 1.0, 4096).isEmpty(), "прыжок через холст отклоняется");

    // Нулевой шаг и нечисловые координаты не приводят к зависанию.
    check(vt::dabsAlongSegment(from, to, 0.0).isEmpty(), "нулевой шаг — пусто");
    DabSample broken = from;
    broken.pos = QPointF(std::nan(""), 0.0);
    check(vt::dabsAlongSegment(broken, to, 5.0).isEmpty(), "NaN-координата — пусто");

    // --- Грязные прямоугольники ---------------------------------------------------------
    QVector<QRect> dabRects;
    for (int i = 0; i < 10; ++i) {
        dabRects.append(vt::dabRect(QPointF(20 + i * 8, 20), 6.0));
    }
    const auto patches = vt::splitDabRects(dabRects, /*idealRects=*/1, /*diameter=*/12.0, /*spacing=*/0.12);
    check(!patches.isEmpty(), "патчи построены");
    bool allIntersect = true;
    bool allBounded = true;
    for (const QRect& patch : patches) {
        bool intersects = false;
        for (const QRect& dab : dabRects) {
            if (dab.intersects(patch)) {
                intersects = true;
                break;
            }
        }
        allIntersect = allIntersect && intersects;
        allBounded = allBounded && patch.width() <= 512 && patch.height() <= 512 && patch.width() >= 128;
    }
    check(allIntersect, "каждый патч задевает хотя бы один оттиск");
    check(allBounded, "размер патча в допустимых пределах 128..512");

    // Мазок в углу большого холста не тянет за собой весь холст.
    QVector<QRect> corner;
    corner.append(vt::dabRect(QPointF(5, 5), 4.0));
    const auto cornerPatches = vt::splitDabRects(corner, 1, 40.0, 0.12);
    check(cornerPatches.size() == 1, "один оттиск в углу → один патч, а не весь холст");

    // Больше «идеальных» кусков → патчи мельче, кусков больше.
    const auto many = vt::splitDabRects(dabRects, 8, 512.0, 0.12);
    check(many.size() >= patches.size(), "дробление не уменьшает число патчей");
    if (!many.isEmpty()) {
        check(many.first().width() <= patches.first().width(), "при дроблении патч не крупнее");
    }

    // Пустой вход не даёт мусорных прямоугольников.
    check(vt::splitDabRects({}, 4, 10.0, 0.1).isEmpty(), "пустой список оттисков → пустой список патчей");

    if (g_failures == 0) {
        std::printf("OK: шаг оттисков, интерполяция и грязные прямоугольники пройдены\n");
    }
    return g_failures == 0 ? 0 : 1;
}
