// Тест Блока 6: тайлы Krita (`KisTiledDataManager`) и цвет/пигмент (`KoColorSpace`,
// `KoRgbU8ColorSpace`, `KoCompositeOpOver`) — на коде Krita, через наш `vt::TileSurface`.
//
// Что проверяется:
//   1) цветовое пространство RGBA8 из pigment: размер пикселя, каналы, alpha-позиция,
//      идентификаторы модели/глубины, QColor↔пиксель, прозрачность;
//   2) композитная операция pigment (`KoCompositeOpOver`): OVER на прозрачном фоне,
//      учёт маски и непрозрачности, порядок «источник поверх приёмника»;
//   3) тайлы Krita: запись/чтение байтов, границы тайла 64×64, extent, копирование
//      менеджера (copy-on-write), очистка;
//   4) наш тайловый слой: оттиск кисти кругами, нарезка оттиска на патчи по тайлам
//      (в том числе через границу четырёх тайлов), чтение пикселей.
//
// GUI не нужен: тайлы и пигмент работают с байтами, Qt-типами и QColor.

#include "TileSurface.h"

#include "KoColorSpace.h"
#include "KoCompositeOp.h"
#include "KoCompositeOpRegistry.h"
#include "colorspaces/KoRgbU8ColorSpace.h"
#include "compositeops/KoCompositeOpOver.h"
#include "kis_tile_data.h"
#include "kis_tiled_data_manager.h"

#include <QColor>
#include <QCoreApplication>
#include <QPointF>
#include <QRect>
#include <QVector>

#include <cstring>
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

void checkText(const QString& actual, const QString& expected, const char* what) {
    if (actual != expected) {
        std::printf("FAIL: %s (получено «%s», ожидалось «%s»)\n", what, qPrintable(actual),
                    qPrintable(expected));
        ++g_failures;
    }
}

}  // namespace

int main(int argc, char** argv) {
    QCoreApplication app(argc, argv);

    vt::TileSurface surface;
    const KoColorSpace* cs = surface.colorSpace();

    // --- 1. Цветовое пространство RGBA8 из pigment Krita --------------------------------
    check(cs != nullptr, "цветовое пространство создано");
    checkInt(static_cast<int>(cs->pixelSize()), 4, "RGBA8: 4 байта на пиксель");
    checkInt(static_cast<int>(cs->channelCount()), 4, "RGBA8: 4 канала");
    checkInt(static_cast<int>(cs->colorChannelCount()), 3, "RGBA8: 3 цветовых канала");
    checkInt(static_cast<int>(cs->alphaPos()), 3, "RGBA8: альфа — четвёртый канал");
    checkText(cs->colorModelId().id(), QStringLiteral("RGBA"), "модель цвета — RGBA");
    checkText(cs->colorDepthId().id(), QStringLiteral("U8"), "глубина — 8 бит на канал");
    check(cs->hasHighDynamicRange() == false, "RGBA8 не HDR");

    {
        quint8 pixel[4] = {0, 0, 0, 0};
        cs->fromQColor(QColor(10, 20, 30, 255), pixel);
        // Порядок каналов у RGBA8 Krita — BGRA в памяти (стратегия KoBgrU8Traits).
        checkInt(pixel[0], 30, "BGRA: синий первым");
        checkInt(pixel[1], 20, "BGRA: зелёный вторым");
        checkInt(pixel[2], 10, "BGRA: красный третьим");
        checkInt(pixel[3], 255, "альфа последняя");

        QColor back;
        cs->toQColor(pixel, &back);
        check(back == QColor(10, 20, 30, 255), "QColor → пиксель → QColor без искажений");

        checkInt(static_cast<int>(cs->opacityU8(pixel)), 255, "opacityU8() читает альфу");
        cs->setOpacity(pixel, quint8(128), 1);
        checkInt(static_cast<int>(cs->opacityU8(pixel)), 128, "setOpacity() пишет альфу");
    }

    // --- 2. Композитная операция pigment: OVER ------------------------------------------
    check(cs->compositeOp(COMPOSITE_OVER) != nullptr, "пространство знает операцию OVER");
    // Поведение Krita: на неизвестный идентификатор `compositeOp()` пишет предупреждение
    // в лог и возвращает OVER, а не nullptr (см. KoColorSpace::compositeOp).
    check(cs->compositeOp(QStringLiteral("no-such-op")) == cs->compositeOp(COMPOSITE_OVER),
          "неизвестная операция заменяется на OVER (как в Krita)");

    {
        // Приёмник — прозрачный, источник — непрозрачный красный с маской 50%.
        quint8 src[4] = {0, 0, 0, 0};
        cs->fromQColor(QColor(200, 40, 10, 255), src);

        quint8 dst[4] = {0, 0, 0, 0};
        const quint8 mask = 128;

        const KoCompositeOp* over = cs->compositeOp(COMPOSITE_OVER);
        over->composite(dst, 4, src, 4, &mask, 1, 1, 1, 1.0f);

        QColor result;
        cs->toQColor(dst, &result);
        check(result.alpha() > 100 && result.alpha() < 160, "OVER с маской 50%: альфа ≈ половина");
        check(result.red() > 180, "OVER с маской 50%: красный канал источникa");

        // Без маски и с полной непрозрачностью OVER заменяет прозрачный приёмник.
        quint8 dst2[4] = {0, 0, 0, 0};
        over->composite(dst2, 4, src, 4, nullptr, 0, 1, 1, 1.0f);
        QColor solid;
        cs->toQColor(dst2, &solid);
        check(solid == QColor(200, 40, 10, 255), "OVER без маски даёт цвет источника");

        // OVER поверх непрозрачного приёмника с непрозрачностью 0.5 смешивает цвета.
        quint8 dst3[4] = {0, 0, 0, 0};
        cs->fromQColor(QColor(0, 0, 200, 255), dst3);
        over->composite(dst3, 4, src, 4, nullptr, 0, 1, 1, 0.5f);
        QColor blended;
        cs->toQColor(dst3, &blended);
        check(blended.red() > 50 && blended.blue() > 50, "OVER 50% смешивает источник и приёмник");
        check(blended.alpha() == 255, "OVER поверх непрозрачного остаётся непрозрачным");
    }

    // --- 3. Тайлы Krita ----------------------------------------------------------------
    checkInt(KisTileData::WIDTH, 64, "ширина тайла Krita — 64");
    checkInt(KisTileData::HEIGHT, 64, "высота тайла Krita — 64");

    KisTiledDataManager* dm = surface.dataManager();
    check(dm != nullptr, "менеджер тайлов создан");
    check(dm->extent().isEmpty(), "новый слой пуст");

    {
        // Пишем 4 пикселя в разных тайлах и читаем обратно.
        quint8 one[4], two[4];
        cs->fromQColor(QColor(1, 2, 3, 255), one);
        cs->fromQColor(QColor(9, 8, 7, 255), two);

        dm->writeBytes(one, 1, 1, 1, 1, 4);
        dm->writeBytes(two, 100, 70, 1, 1, 4);

        quint8 back[4] = {0, 0, 0, 0};
        dm->readBytes(back, 1, 1, 1, 1, 4);
        QColor first;
        cs->toQColor(back, &first);
        check(first == QColor(1, 2, 3, 255), "пиксель из первого тайла прочитан");

        dm->readBytes(back, 100, 70, 1, 1, 4);
        QColor second;
        cs->toQColor(back, &second);
        check(second == QColor(9, 8, 7, 255), "пиксель из второго тайла прочитан");

        check(dm->extent().contains(QRect(1, 1, 1, 1)), "extent покрывает первый пиксель");
        check(dm->extent().contains(QRect(100, 70, 1, 1)), "extent покрывает второй пиксель");
        checkInt(surface.tileCount(), 4, "два пикселя в разных углах — четыре тайла");

        // Копия менеджера — copy-on-write, как у Krita: правка копии не меняет оригинал.
        KisTiledDataManager copy(*dm);
        quint8 three[4];
        cs->fromQColor(QColor(50, 60, 70, 255), three);
        copy.writeBytes(three, 1, 1, 1, 1, 4);

        quint8 orig[4] = {0, 0, 0, 0};
        dm->readBytes(orig, 1, 1, 1, 1, 4);
        QColor origColor;
        cs->toQColor(orig, &origColor);
        check(origColor == QColor(1, 2, 3, 255), "copy-on-write: оригинал не изменился");

        dm->clear();
        check(dm->extent().isEmpty(), "clear() освобождает тайлы");
    }

    // --- 4. Наш тайловый слой: оттиски и патчи ------------------------------------------
    surface.clearAll();
    checkInt(surface.tileCount(), 0, "после clearAll() тайлов нет");

    const QColor black(0, 0, 0, 255);
    const int patches = surface.stampDab(QPointF(10.0, 10.0), 3.0, black, 1.0);
    checkInt(patches, 1, "маленький оттиск — один патч");
    check(surface.pixelAt(10, 10).alpha() > 200, "центр оттиска закрашен");
    checkInt(surface.pixelAt(10, 40).alpha(), 0, "вне оттиска пиксель прозрачен");

    // Оттиск через границу четырёх тайлов: точка (64, 64) — стык тайлов.
    surface.clearAll();
    const int crossing = surface.stampDab(QPointF(64.0, 64.0), 6.0, QColor(255, 0, 0, 255), 1.0);
    check(crossing >= 4, "оттиск на стыке тайлов режется на 4 патча");
    check(surface.pixelAt(63, 63).red() > 200, "пиксель в левом верхнем тайле закрашен");
    check(surface.pixelAt(65, 65).red() > 200, "пиксель в правом нижнем тайле закрашен");
    check(surface.pixelAt(64, 20).alpha() == 0, "вне оттиска (другой тайл) пусто");

    check(surface.extent().contains(QRect(58, 58, 13, 13)), "extent покрывает оттиск");
    check(surface.paintedPixels() > 0, "закрашенных пикселей больше нуля");
    check(surface.summary().contains(QStringLiteral("тайлы")), "summary() описывает тайлы");

    // Непрозрачность оттиска: два оттиска по 50% дают плотнее, чем один.
    surface.clearAll();
    surface.stampDab(QPointF(5.0, 5.0), 2.0, black, 0.5);
    const int oneDabAlpha = surface.pixelAt(5, 5).alpha();
    surface.stampDab(QPointF(5.0, 5.0), 2.0, black, 0.5);
    const int twoDabAlpha = surface.pixelAt(5, 5).alpha();
    check(oneDabAlpha > 0 && oneDabAlpha < 200, "половинный оттиск полупрозрачен");
    check(twoDabAlpha > oneDabAlpha, "второй половинный оттиск плотнее первого");

    if (g_failures == 0) {
        std::printf("OK: блок 6 — тайлы Krita и цвет/пигмент (RGBA8 + OVER)\n");
        return 0;
    }
    std::printf("FAILED: %d проверок\n", g_failures);
    return 1;
}
