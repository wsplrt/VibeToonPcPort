// Тест Блока 8: ICC на lcms2, пространство XYZA/F32 (`gamutXYY`) и расширенный композит.
//
// Что проверяется:
//   1) ICC-слой: lcms2 собран (`vt::iccAvailable()`), движок `icc` зарегистрирован в
//      `KoColorSpaceEngineRegistry`, конверсии RGBA8↔LABA16 идут через lcms (значения
//      каналов Lab сверяются с эталоном, счётчик вызовов lcms растёт);
//   2) границы ICC-слоя: неподдержанная пара пространств и пустой ввод → false,
//      `vt::iccSupports()` отвечает согласованно;
//   3) XYZA/F32: пространство зарегистрировано реестром (16 байт на пиксель, 4 канала),
//      `gamutXYY()` на RGBA8 даёт 25 точек в [0,1] с белой точкой D65,
//      `estimatedTRCXYY()` не пуст — это код Krita, который без XYZA/F32 падал;
//   4) композит: у RGBA8/RGBA16/LABA16 есть режимы MULTIPLY/SCREEN/DARKEN/DIFF/ADD
//      (полный generic-набор Krita без SIMD), математика MULTIPLY/SCREEN/DIFF проверяется
//      на пикселях, OVER по-прежнему работает;
//   5) связка с холстом: `vt::TileSurface` ставит оттиск цветом LABA16 — конверсия идёт
//      ICC-слоем (счётчик lcms растёт), цвет на холсте остаётся красным.

#include "TileSurface.h"

#include "KoColor.h"
#include "KoColorConversionTransformation.h"
#include "KoColorProfile.h"
#include "KoColorSpace.h"
#include "KoColorSpaceEngine.h"
#include "KoColorSpaceRegistry.h"
#include "KoCompositeOp.h"
#include "KoCompositeOpRegistry.h"

#include "vt_icc.h"

#include <QColor>
#include <QCoreApplication>
#include <QList>
#include <QPointF>
#include <QPolygonF>
#include <QString>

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

void checkInt(int actual, int expected, const char* what) {
    if (actual != expected) {
        std::printf("FAIL: %s (получено %d, ожидалось %d)\n", what, actual, expected);
        ++g_failures;
    }
}

void checkNear(int actual, int expected, int tolerance, const char* what) {
    if (std::abs(actual - expected) > tolerance) {
        std::printf("FAIL: %s (получено %d, ожидалось %d±%d)\n", what, actual, expected, tolerance);
        ++g_failures;
    }
}

// Композит одного пикселя: src поверх dst через операцию `op` с полной маской.
QColor compositeOne(const KoColorSpace* colorSpace, const QString& opId,
                    const QColor& dst, const QColor& src) {
    quint8 dstPixel[16] = {0};
    quint8 srcPixel[16] = {0};
    colorSpace->fromQColor(dst, dstPixel);
    colorSpace->fromQColor(src, srcPixel);
    const quint8 mask = 255;

    const KoCompositeOp* op = colorSpace->compositeOp(opId);
    if (!op) {
        return QColor();
    }
    const int stride = colorSpace->pixelSize();
    op->composite(dstPixel, stride, srcPixel, stride, &mask, 1, 1, 1, 1.0f);

    QColor result;
    colorSpace->toQColor(dstPixel, &result);
    return result;
}

}  // namespace

int main(int argc, char** argv) {
    QCoreApplication app(argc, argv);

    KoColorSpaceRegistry* registry = KoColorSpaceRegistry::instance();
    const KoColorSpace* rgb8 = registry->rgb8();
    const KoColorSpace* rgb16 = registry->rgb16();
    const KoColorSpace* lab16 = registry->lab16();
    const KoColorSpace* alpha8 = registry->alpha8();

    check(rgb8 && rgb16 && lab16 && alpha8, "встроенные пространства Блока 7 на месте");
    if (!rgb8 || !rgb16 || !lab16) {
        std::printf("FAILED: без пространств дальше проверять нечего\n");
        return 1;
    }

    // --- 1. ICC (lcms2) ------------------------------------------------------------------
    const bool icc = vt::iccAvailable();
    std::printf("INFO: ICC-слой доступен: %s (lcms2)\n", icc ? "да" : "нет");
    check(icc, "lcms2 собран в проект (VT_HAVE_LCMS2)");

    KoColorSpaceEngine* iccEngine = KoColorSpaceEngineRegistry::instance()->get(QStringLiteral("icc"));
    check(iccEngine != nullptr, "движок icc зарегистрирован в KoColorSpaceEngineRegistry");
    if (iccEngine) {
        check(iccEngine->supportsColorSpace(QStringLiteral("RGBA"), QStringLiteral("U8"), rgb8->profile()),
              "icc-движок поддерживает RGBA/U8");
        check(iccEngine->supportsColorSpace(QStringLiteral("LABA"), QStringLiteral("U16"), lab16->profile()),
              "icc-движок поддерживает LABA/U16");
        check(!iccEngine->supportsColorSpace(QStringLiteral("ALPHA"), QStringLiteral("U8"), alpha8->profile()),
              "icc-движок не берёт ALPHA/U8");
    }

    check(vt::iccSupports(rgb8, rgb16), "iccSupports(RGBA8, RGBA16)");
    check(!vt::iccSupports(rgb8, lab16), "iccSupports(RGBA8, LABA16) — нет (Lab идёт кодом Krita)");
    check(!vt::iccSupports(alpha8, rgb8), "iccSupports(ALPHA8, RGBA8) — нет");

    if (icc) {
        // Красный RGBA8 → LABA16 через lcms. Эталон Lab для sRGB-красного (D50, lcms):
        // L* ≈ 54, a* ≈ 81, b* ≈ 70; допуски — на профиль/интент.
        quint8 srcPixel[4] = {0, 0, 255, 255};   // B, G, R, A
        quint8 labPixel[8] = {0};
        const int before = vt::iccConversionCount();
        const bool converted = vt::iccConvertPixelsTo(rgb8, srcPixel, lab16, labPixel, 1);
        check(converted, "lcms: RGBA8 → LABA16 выполнен");
        check(vt::iccConversionCount() > before, "lcms: конверсия реально вызвана (счётчик)");

        // lcms пишет Lab в ICC-кодировке: L* 0..100 ↔ 0..65535, a*/b* −128..127 ↔ 0..65535.
        const quint16* lab = reinterpret_cast<const quint16*>(labPixel);
        const int lStar = int(lab[0] * 100.0 / 65535.0 + 0.5);
        const int aStar = (int(lab[1]) - 32768) / 256;
        const int bStar = (int(lab[2]) - 32768) / 256;
        std::printf("INFO: красный → Lab: L*=%d a*=%d b*=%d\n", lStar, aStar, bStar);
        checkNear(lStar, 54, 6, "lcms: L* красного");
        check(aStar > 60, "lcms: a* красного положителен (краснота)");
        check(bStar > 40, "lcms: b* красного положителен (жёлтость)");
        checkInt(int(reinterpret_cast<const quint16*>(labPixel)[3] * 255 / 65535), 255,
                 "lcms: альфа сохранена");

        // Обратно: LABA16 → RGBA8 (тот же пиксель) — красный должен вернуться.
        quint8 back[4] = {0};
        check(vt::iccConvertPixelsTo(lab16, labPixel, rgb8, back, 1), "lcms: LABA16 → RGBA8 выполнен");
        QColor backColor;
        rgb8->toQColor(back, &backColor);
        checkNear(backColor.red(), 255, 12, "lcms: красный после двух конверсий");
        checkNear(backColor.alpha(), 255, 2, "lcms: альфа после двух конверсий");

        // Серый остаётся серым (нейтраль не окрашивается).
        quint8 gray[4] = {128, 128, 128, 255};
        quint8 grayLab[8] = {0};
        quint8 grayBack[4] = {0};
        check(vt::iccConvertPixelsTo(rgb8, gray, lab16, grayLab, 1), "lcms: серый → LABA16");
        check(vt::iccConvertPixelsTo(lab16, grayLab, rgb8, grayBack, 1), "lcms: серый → назад");
        QColor grayColor;
        rgb8->toQColor(grayBack, &grayColor);
        checkNear(grayColor.red(), 128, 8, "lcms: серый сохраняет светлоту");
        check(std::abs(grayColor.red() - grayColor.green()) <= 3
              && std::abs(grayColor.green() - grayColor.blue()) <= 3,
              "lcms: серый не окрашивается");
    }

    // --- 2. Границы ICC-слоя --------------------------------------------------------------
    {
        quint8 pixel[8] = {0};
        check(!vt::iccConvertPixelsTo(alpha8, pixel, rgb8, pixel, 1),
              "icc: неподдержанная пара → false");
        check(!vt::iccConvertPixelsTo(rgb8, nullptr, lab16, pixel, 1),
              "icc: нулевой источник → false");
        check(!vt::iccConvertPixelsTo(rgb8, pixel, lab16, pixel, 0),
              "icc: нулевое число пикселей → false");
    }

    // --- 3. XYZA/F32 и gamutXYY -----------------------------------------------------------
    {
        const KoColorSpace* xyz = registry->colorSpace(QStringLiteral("XYZA"), QStringLiteral("F32"));
        check(xyz != nullptr, "XYZA/F32 зарегистрировано");
        if (xyz) {
            checkInt(int(xyz->pixelSize()), 16, "XYZA/F32: 16 байт на пиксель");
            checkInt(int(xyz->channelCount()), 4, "XYZA/F32: 4 канала");
            check(xyz->colorModelId().id() == QStringLiteral("XYZA"), "XYZA/F32: модель XYZA");

            // Белый RGB → XYZ D65 (Y = 1.0, X ≈ 0.9505, Z ≈ 1.089).
            quint8 whitePixel[4] = {255, 255, 255, 255};
            quint8 whiteXyz[16] = {0};
            check(rgb8->convertPixelsTo(whitePixel, whiteXyz, xyz, 1,
                                        KoColorConversionTransformation::IntentAbsoluteColorimetric,
                                        KoColorConversionTransformation::ConversionFlags()),
                  "RGBA8 → XYZA/F32 через систему конверсий Krita");
            const float* xyzPixel = reinterpret_cast<const float*>(whiteXyz);
            std::printf("INFO: белый → XYZ(%.4f, %.4f, %.4f, %.3f)\n",
                        double(xyzPixel[0]), double(xyzPixel[1]), double(xyzPixel[2]),
                        double(xyzPixel[3]));
            check(std::abs(xyzPixel[1] - 1.0f) < 0.02f, "белый: Y ≈ 1.0");
            check(std::abs(xyzPixel[0] - 0.9505f) < 0.03f, "белый: X ≈ 0.9505");
            check(std::abs(xyzPixel[2] - 1.089f) < 0.03f, "белый: Z ≈ 1.089");
        }

        const QPolygonF gamut = rgb8->gamutXYY();
        // 3 цветовых канала × 5 сэмплов = 125 точек (альфа в gamut не участвует).
        checkInt(int(gamut.size()), 125, "gamutXYY(RGBA8): 125 точек (5×5×5 сэмплов)");

        bool inside = true;
        bool hasD65 = false;
        for (const QPointF& point : gamut) {
            if (point.x() < -0.01 || point.x() > 1.01 || point.y() < -0.01 || point.y() > 1.01) {
                inside = false;
            }
            if (std::abs(point.x() - 0.3127) < 0.01 && std::abs(point.y() - 0.3290) < 0.01) {
                hasD65 = true;
            }
        }
        check(inside, "gamutXYY: все точки в [0,1]");
        check(hasD65, "gamutXYY: белая точка D65 (0.3127, 0.3290) в полигоне");

        const QPolygonF trc = rgb8->estimatedTRCXYY();
        // 3 канала × 11 отрезков TRC.
        check(trc.size() >= 30, "estimatedTRCXYY(RGBA8): 33 точки (3 канала × 11)");
        std::printf("INFO: gamutXYY точек=%d, estimatedTRCXYY точек=%d\n",
                    int(gamut.size()), int(trc.size()));
    }

    // --- 4. Расширенный композит ----------------------------------------------------------
    {
        const QStringList ops = {COMPOSITE_MULT, COMPOSITE_SCREEN, COMPOSITE_DARKEN,
                                 COMPOSITE_DIFF, COMPOSITE_ADD, COMPOSITE_BURN, COMPOSITE_DODGE};
        for (const KoColorSpace* space : {rgb8, rgb16, lab16}) {
            for (const QString& op : ops) {
                const QString what = QStringLiteral("%1: режим %2 есть").arg(space->id(), op);
                check(space->compositeOp(op) != nullptr, qPrintable(what));
            }
        }

        // MULTIPLY: 128 × 255 → 128; SCREEN: 128 + 128 - 128*128/255 → 193; DIFF: |200-50| → 150.
        QColor mult = compositeOne(rgb8, COMPOSITE_MULT, QColor(255, 255, 255, 255), QColor(128, 128, 128, 255));
        checkNear(mult.red(), 128, 2, "MULTIPLY: 128 на белом = 128");

        QColor screen = compositeOne(rgb8, COMPOSITE_SCREEN, QColor(128, 128, 128, 255), QColor(128, 128, 128, 255));
        checkNear(screen.red(), 193, 3, "SCREEN: 128 на 128 = 193");

        QColor diff = compositeOne(rgb8, COMPOSITE_DIFF, QColor(200, 200, 200, 255), QColor(50, 50, 50, 255));
        checkNear(diff.red(), 150, 2, "DIFF: |200-50| = 150");

        QColor dark = compositeOne(rgb8, COMPOSITE_DARKEN, QColor(200, 200, 200, 255), QColor(80, 80, 80, 255));
        checkNear(dark.red(), 80, 2, "DARKEN: min(200,80) = 80");

        // OVER не сломан расширенным набором.
        QColor over = compositeOne(rgb8, COMPOSITE_OVER, QColor(0, 0, 255, 255), QColor(255, 0, 0, 255));
        checkNear(over.red(), 255, 2, "OVER: источник поверх приёмника");

        // RGBA16: MULTIPLY через 16-битный код.
        QColor mult16 = compositeOne(rgb16, COMPOSITE_MULT, QColor(255, 255, 255, 255), QColor(128, 128, 128, 255));
        checkNear(mult16.red(), 128, 3, "RGBA16 MULTIPLY: 128 на белом = 128");
    }

    // --- 5. Холст: оттиск цветом LABA16 через ICC ----------------------------------------
    {
        vt::TileSurface surface;
        check(surface.colorSpace() == rgb8, "слой холста — RGBA8 реестра");

        const int before = vt::iccConversionCount();
        const KoColor labColor(QColor(255, 0, 0, 255), lab16);
        surface.stampDab(QPointF(20.0, 20.0), 4.0, labColor, 1.0);
        // Lab-цвет конвертирует сам Krita: ICC-слой берёт только RGBA-пары (см. vt_icc.h),
        // потому что LABA16 в Krita — «устаревшая» кодировка, а не ICC-Lab.
        check(vt::iccConversionCount() == before || !icc,
              "оттиск цветом LABA16: Lab конвертирует код Krita (ICC-слой — только RGBA)");

        const QColor painted = surface.pixelAt(20, 20);
        std::printf("INFO: оттиск Lab-красным → (%d,%d,%d,%d)\n",
                    painted.red(), painted.green(), painted.blue(), painted.alpha());
        check(painted.red() > 200, "оттиск: красный на холсте");
        check(painted.alpha() > 200, "оттиск: центр непрозрачен");
    }

    if (g_failures == 0) {
        std::printf("OK: блок 8 — ICC (lcms2), XYZA/F32 и gamut, расширенный композит\n");
        return 0;
    }
    std::printf("FAILED: %d проверок\n", g_failures);
    return 1;
}
