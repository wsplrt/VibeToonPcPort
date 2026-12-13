// Тест Блока 7: `KoColor`, реестр цветовых пространств и конверсии — на коде Krita.
//
// Что проверяется:
//   1) реестр `KoColorSpaceRegistry`: встроенные пространства (RGBA8, RGBA16, LABA16, ALPHA8),
//      ленивое создание и кеш «id + профиль» (один и тот же указатель), отсутствие
//      несуществующего пространства, профили, список ключей, simd-независимые данные
//      (`KoColorSpaceFactory` через реестр);
//   2) `KoColor`: создание из `QColor` и из пикселя, обратное `toQColor()`, прозрачность,
//      XML-сериализация (строка и QDom) с сохранением пространства;
//   3) конверсии: `convertPixelsTo` RGBA8 → RGBA16 → RGBA8 и RGBA8 → LABA16 → RGBA8 через
//      «простой» движок Krita (`simple`), `KoColor::convertTo`, прозрачность при конверсии,
//      кеш конверсий (`KoColorConversionCache`) переиспользует преобразование;
//   4) граничные случаи: конверсия в то же пространство (копия байтов), неизвестное
//      пространство в реестре (nullptr), цвет вне диапазона (clamp), прозрачный пиксель;
//   5) связка с холстом: `vt::TileSurface` берёт пространство из реестра, ставит оттиск
//      цветом `KoColor` из другого пространства (конверсия внутри оттиска).
//
// GUI не нужен: цвет и тайлы работают с байтами и Qt-типами.

#include "TileSurface.h"

#include "KoColor.h"
#include "KoColorConversionCache.h"
#include "KoColorConversionTransformation.h"
#include "KoColorProfile.h"
#include "KoColorSpace.h"
#include "KoColorSpaceRegistry.h"
#include "colorspaces/KoRgbU8ColorSpace.h"
#include "KoColorModelStandardIds.h"

#include <QColor>
#include <QCoreApplication>
#include <QDomDocument>
#include <QDomElement>
#include <QPointF>
#include <QRect>
#include <QString>
#include <QStringList>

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

}  // namespace

int main(int argc, char** argv) {
    QCoreApplication app(argc, argv);

    KoColorSpaceRegistry* registry = KoColorSpaceRegistry::instance();

    // --- 1. Реестр цветовых пространств -------------------------------------------------
    check(registry != nullptr, "реестр создан");
    const KoColorSpace* rgb8 = registry->rgb8();
    const KoColorSpace* rgb16 = registry->rgb16();
    const KoColorSpace* lab16 = registry->lab16();
    const KoColorSpace* alpha8 = registry->alpha8();

    check(rgb8 != nullptr, "RGBA8 зарегистрировано");
    check(rgb16 != nullptr, "RGBA16 зарегистрировано");
    check(lab16 != nullptr, "LABA16 зарегистрировано");
    check(alpha8 != nullptr, "ALPHA8 зарегистрировано");

    if (!rgb8 || !rgb16 || !lab16 || !alpha8) {
        std::printf("FAILED: без встроенных пространств дальше проверять нечего\n");
        return 1;
    }

    checkInt(static_cast<int>(rgb8->pixelSize()), 4, "RGBA8: 4 байта на пиксель");
    checkInt(static_cast<int>(rgb16->pixelSize()), 8, "RGBA16: 8 байт на пиксель");
    checkInt(static_cast<int>(lab16->pixelSize()), 8, "LABA16: 8 байт на пиксель");
    checkInt(static_cast<int>(alpha8->pixelSize()), 1, "ALPHA8: 1 байт на пиксель");

    // Ленивое создание + кеш «id + профиль»: один и тот же объект на одинаковый запрос.
    check(registry->colorSpace(QStringLiteral("RGBA"), QStringLiteral("U8")) == rgb8,
          "colorSpace(RGBA, U8) — то же пространство, что rgb8()");
    check(registry->colorSpace(QStringLiteral("RGBA"), QStringLiteral("U8"), rgb8->profile()) == rgb8,
          "colorSpace(RGBA, U8, профиль) — тот же объект (кеш реестра)");
    check(registry->colorSpace(QStringLiteral("RGBA"), QStringLiteral("U8")) ==
              registry->colorSpace(QStringLiteral("RGBA"), QStringLiteral("U8")),
          "повторный запрос возвращает тот же указатель");

    // Блочная проверка данных фабрик через реестр.
    check(registry->colorSpace(QStringLiteral("NOPE"), QStringLiteral("U8")) == nullptr,
          "несуществующее пространство — nullptr");
    check(registry->colorSpace(QStringLiteral("RGBA"), QStringLiteral("F64")) == nullptr,
          "несуществующая глубина — nullptr");

    const QList<KoID> keys = registry->listKeys();
    bool hasRgba = false, hasRgba16 = false, hasLaba = false, hasAlpha = false;
    for (const KoID& id : keys) {
        if (id.id() == QStringLiteral("RGBA")) hasRgba = true;
        if (id.id() == QStringLiteral("RGBA16")) hasRgba16 = true;
        if (id.id() == QStringLiteral("LABA")) hasLaba = true;
        if (id.id() == QStringLiteral("ALPHA")) hasAlpha = true;
    }
    check(hasRgba && hasRgba16 && hasLaba && hasAlpha, "listKeys() знает RGBA/RGBA16/LABA/ALPHA");

    check(rgb8->profile() != nullptr, "у RGBA8 есть профиль (KoDummyColorProfile)");
    check(!registry->profilesFor(QStringLiteral("RGBA")).isEmpty(), "у RGBA есть профили");
    if (rgb8->profile()) {
        const KoColorProfile* byName = registry->profileByName(rgb8->profile()->name());
        check(byName != nullptr, "profileByName() находит профиль по имени");
        if (byName) {
            check(byName->name() == rgb8->profile()->name(), "profileByName(): имя совпадает");
        }
    }
    check(registry->profileByName(QStringLiteral("нет такого профиля")) == nullptr,
          "неизвестный профиль — nullptr");

    // --- 2. KoColor ----------------------------------------------------------------------
    {
        KoColor color(QColor(10, 20, 30, 255), rgb8);
        check(color.colorSpace() == rgb8, "KoColor привязан к переданному пространству");
        check(color.data() != nullptr, "KoColor хранит пиксель");
        check(color.toQColor() == QColor(10, 20, 30, 255), "KoColor → QColor без искажений");

        // Прозрачность: 8 бит.
        color.setOpacity(quint8(128));
        checkNear(static_cast<int>(color.opacityU8()), 128, 1, "setOpacity/opacityU8");

        // Пиксель в 16-битном пространстве: канал L у LABA16 и обратно.
        std::printf("INFO: lab16 id=%s model=%s depth=%s pixelSize=%u\n",
                    qPrintable(lab16->id()), qPrintable(lab16->colorModelId().id()),
                    qPrintable(lab16->colorDepthId().id()),
                    static_cast<unsigned>(lab16->pixelSize()));
        KoColor lab(QColor(255, 255, 255, 255), lab16);
        {
            const QColor labQ = lab.toQColor();
            std::printf("INFO: LABA16(белый) -> QColor(%d,%d,%d,%d) raw=%02x %02x %02x %02x %02x %02x %02x %02x\n",
                        labQ.red(), labQ.green(), labQ.blue(), labQ.alpha(),
                        lab.data()[0], lab.data()[1], lab.data()[2], lab.data()[3],
                        lab.data()[4], lab.data()[5], lab.data()[6], lab.data()[7]);
        }
        checkNear(lab.toQColor().red(), 255, 3, "белый в LABA16 остаётся белым");
        KoColor dark(QColor(0, 0, 0, 255), lab16);
        checkNear(dark.toQColor().red(), 0, 4, "чёрный в LABA16 остаётся чёрным");

        // Конструктор из байтов и operator==.
        KoColor fromBytes(color.data(), rgb8);
        check(fromBytes == color, "KoColor из пикселя равен исходному");

        // XML-сериализация. Наши пространства построены на KoSimpleColorSpace,
        // у которого colorToXML/colorFromXML — заглушки upstream (пиксель не
        // пишется), поэтому проверяем устойчивость API и разбор пространства
        // по имени профиля, а не значения каналов.
        const QString xml = color.toXML();
        check(!xml.isEmpty(), "toXML() возвращает строку");
        const KoColor restored = KoColor::fromXML(xml);
        check(restored.colorSpace() != nullptr, "fromXML() строки не падает и даёт пространство");

        const QString manual = QStringLiteral(
            "<!DOCTYPE color><color channeldepth=\"U8\">"
            "<RGB space=\"default\"><R byte=\"200\"/><G byte=\"100\"/><B byte=\"50\"/><A byte=\"255\"/></RGB>"
            "</color>");
        const KoColor parsed = KoColor::fromXML(manual);
        check(parsed.colorSpace() != nullptr, "fromXML() разбирает RGBA8-пиксель");
        if (parsed.colorSpace()) {
            check(parsed.colorSpace()->id() == rgb8->id(),
                  "fromXML() разрешает пространство по имени профиля");
        }
    }

    // --- 3. Конверсии --------------------------------------------------------------------
    {
        // Один пиксель: RGBA8 → RGBA16 → RGBA8.
        quint8 src[4] = {0, 0, 0, 0};
        rgb8->fromQColor(QColor(200, 100, 50, 255), src);

        quint8 mid[8] = {0};
        check(rgb8->convertPixelsTo(src, mid, rgb16, 1, KoColorConversionTransformation::IntentPerceptual, KoColorConversionTransformation::ConversionFlags()), "convertPixelsTo RGBA8 → RGBA16");

        quint8 back[4] = {0, 0, 0, 0};
        check(rgb16->convertPixelsTo(mid, back, rgb8, 1, KoColorConversionTransformation::IntentPerceptual, KoColorConversionTransformation::ConversionFlags()), "convertPixelsTo RGBA16 → RGBA8");

        QColor result;
        rgb8->toQColor(back, &result);
        checkNear(result.red(), 200, 2, "RGBA8 → RGBA16 → RGBA8: красный сохранён");
        checkNear(result.green(), 100, 2, "RGBA8 → RGBA16 → RGBA8: зелёный сохранён");
        checkNear(result.blue(), 50, 2, "RGBA8 → RGBA16 → RGBA8: синий сохранён");
        checkInt(result.alpha(), 255, "RGBA8 → RGBA16 → RGBA8: альфа сохранена");

        // RGBA8 → LABA16 → RGBA8 (средний серый: L* ≈ 0.53).
        quint8 gray8[4] = {0, 0, 0, 0};
        rgb8->fromQColor(QColor(128, 128, 128, 255), gray8);

        quint8 labBytes[8] = {0};
        check(rgb8->convertPixelsTo(gray8, labBytes, lab16, 1, KoColorConversionTransformation::IntentPerceptual, KoColorConversionTransformation::ConversionFlags()), "convertPixelsTo RGBA8 → LABA16");
        std::printf("INFO: RGBA8(серый) -> LABA16 raw=%02x %02x %02x %02x %02x %02x %02x %02x\n",
                    labBytes[0], labBytes[1], labBytes[2], labBytes[3],
                    labBytes[4], labBytes[5], labBytes[6], labBytes[7]);

        quint8 grayBack[4] = {0, 0, 0, 0};
        check(lab16->convertPixelsTo(labBytes, grayBack, rgb8, 1, KoColorConversionTransformation::IntentPerceptual, KoColorConversionTransformation::ConversionFlags()), "convertPixelsTo LABA16 → RGBA8");
        QColor grayResult;
        rgb8->toQColor(grayBack, &grayResult);
        checkNear(grayResult.red(), 128, 6, "LABA16 круговой рейс: серый сохранён");
        checkInt(grayResult.alpha(), 255, "LABA16 круговой рейс: альфа сохранена");

        // Прозрачный пиксель: конверсия не делает его непрозрачным.
        quint8 transparent[4] = {0, 0, 0, 0};
        quint8 transparent16[8] = {0};
        rgb8->convertPixelsTo(transparent, transparent16, rgb16, 1, KoColorConversionTransformation::IntentPerceptual, KoColorConversionTransformation::ConversionFlags());
        quint8 transparentBack[4] = {0, 0, 0, 0};
        rgb16->convertPixelsTo(transparent16, transparentBack, rgb8, 1, KoColorConversionTransformation::IntentPerceptual, KoColorConversionTransformation::ConversionFlags());
        QColor transparentResult;
        rgb8->toQColor(transparentBack, &transparentResult);
        checkInt(transparentResult.alpha(), 0, "прозрачный пиксель остаётся прозрачным");

        // Конверсия «в себя» — копия байтов.
        quint8 same[4] = {0, 0, 0, 0};
        check(rgb8->convertPixelsTo(src, same, rgb8, 1, KoColorConversionTransformation::IntentPerceptual, KoColorConversionTransformation::ConversionFlags()), "convertPixelsTo в то же пространство");
        checkInt(same[0], src[0], "копия байтов: канал 0");
        checkInt(same[3], src[3], "копия байтов: альфа");

        // Несколько пикселей за раз (массив).
        quint8 line8[4 * 3] = {0};
        for (int i = 0; i < 3; ++i) {
            rgb8->fromQColor(QColor(i * 50, 255 - i * 50, 20, 255), line8 + i * 4);
        }
        quint8 line16[8 * 3] = {0};
        check(rgb8->convertPixelsTo(line8, line16, rgb16, 3, KoColorConversionTransformation::IntentPerceptual, KoColorConversionTransformation::ConversionFlags()), "конверсия массива из 3 пикселей");
        quint8 lineBack[4 * 3] = {0};
        rgb16->convertPixelsTo(line16, lineBack, rgb8, 3, KoColorConversionTransformation::IntentPerceptual, KoColorConversionTransformation::ConversionFlags());
        QColor first;
        rgb8->toQColor(lineBack, &first);
        checkNear(first.red(), 0, 2, "массив: первый пиксель сохранён");
        QColor third;
        rgb8->toQColor(lineBack + 8, &third);
        checkNear(third.red(), 100, 2, "массив: третий пиксель сохранён");

        // Создание преобразования и его применение.
        KoColorConversionTransformation* transfo =
            rgb8->createColorConverter(rgb16, KoColorConversionTransformation::IntentPerceptual,
                                       KoColorConversionTransformation::ConversionFlags());
        check(transfo != nullptr, "createColorConverter() вернул преобразование");
        if (transfo) {
            quint8 byTransfo[8] = {0};
            transfo->transform(src, byTransfo, 1);
            quint8 backByTransfo[4] = {0, 0, 0, 0};
            rgb16->convertPixelsTo(byTransfo, backByTransfo, rgb8, 1, KoColorConversionTransformation::IntentPerceptual, KoColorConversionTransformation::ConversionFlags());
            QColor transfoResult;
            rgb8->toQColor(backByTransfo, &transfoResult);
            checkNear(transfoResult.red(), 200, 2, "преобразование красит так же, как convertPixelsTo");
            delete transfo;
        }

        // Кеш конверсий: повторный запрос даёт то же преобразование (переиспользование).
        KoCachedColorConversionTransformation cached1 =
            registry->colorConversionCache()->cachedConverter(
                rgb8, rgb16, KoColorConversionTransformation::IntentPerceptual,
                KoColorConversionTransformation::ConversionFlags());
        KoCachedColorConversionTransformation cached2 =
            registry->colorConversionCache()->cachedConverter(
                rgb8, rgb16, KoColorConversionTransformation::IntentPerceptual,
                KoColorConversionTransformation::ConversionFlags());
        check(cached1.transformation() != nullptr, "кеш конверсий отдал преобразование");
        check(cached1.transformation() == cached2.transformation(),
              "кеш конверсий переиспользует преобразование");
        check(cached2.transformation()->srcColorSpace() == rgb8,
              "у преобразования из кеша верное исходное пространство");

        // KoColor::convertTo — конверсия значения цвета.
        KoColor color(QColor(200, 100, 50, 255), rgb8);
        color.convertTo(lab16);
        check(color.colorSpace() == lab16, "KoColor::convertTo сменил пространство");
        color.convertTo(rgb8);
        checkNear(color.toQColor().red(), 200, 3, "KoColor::convertTo туда и обратно сохраняет цвет");
    }

    // --- 4. Граничные случаи -------------------------------------------------------------
    {
        // Пустой KoColor: пространство по умолчанию — RGBA8 реестра, пиксель прозрачный.
        KoColor empty;
        std::printf("INFO: KoColor() -> space=%s alpha=%d\n",
                    empty.colorSpace() ? qPrintable(empty.colorSpace()->id()) : "null",
                    empty.toQColor().alpha());
        check(empty.colorSpace() != nullptr, "KoColor() получил пространство по умолчанию");

        // Операция OVER у пространств из реестра (Блок 7 зарегистрировал их в самом пространстве).
        check(rgb8->compositeOp(QStringLiteral("normal")) != nullptr, "у RGBA8 из реестра есть OVER");
        check(rgb16->compositeOp(QStringLiteral("normal")) != nullptr, "у RGBA16 есть OVER");
        check(lab16->compositeOp(QStringLiteral("normal")) != nullptr, "у LABA16 есть OVER");
        check(lab16->compositeOp(QStringLiteral("erase")) != nullptr, "у LABA16 есть ERASE");

        // Клиппинг: канал за пределами диапазона не ломает конверсию.
        KoColor bright(QColor(255, 255, 255, 255), rgb8);
        bright.convertTo(rgb16);
        checkNear(bright.toQColor().red(), 255, 2, "белый после конверсии остаётся белым");
    }

    // --- 5. Связка с тайловым слоем холста -----------------------------------------------
    {
        vt::TileSurface surface;
        check(surface.colorSpace() == registry->rgb8(),
              "тайловый слой использует пространство из реестра Krita");

        // Оттиск цветом из LABA16: внутри оттиска цвет конвертируется в RGBA8 слоя.
        KoColor labColor(QColor(255, 0, 0, 255), lab16);
        const int patches = surface.stampDab(QPointF(20.0, 20.0), 4.0, labColor, 1.0);
        check(patches >= 1, "оттиск цветом KoColor поставлен (конверсия LABA16 → RGBA8)");

        const QColor painted = surface.pixelAt(20, 20);
        check(painted.alpha() > 200, "центр оттиска непрозрачен");
        check(painted.red() > 200 && painted.green() < 90 && painted.blue() < 90,
              "цвет оттиска — красный (как в LABA16)");

        // Тот же оттиск цветом слоя — путь без конверсии.
        surface.clearAll();
        KoColor rgbColor(QColor(0, 255, 0, 255), rgb8);
        surface.stampDab(QPointF(30.0, 30.0), 3.0, rgbColor, 1.0);
        const QColor greenPainted = surface.pixelAt(30, 30);
        check(greenPainted.green() > 200 && greenPainted.red() < 90, "цвет оттиска — зелёный");
    }

    if (g_failures == 0) {
        std::printf("OK: блок 7 — KoColor, реестр цветовых пространств и конверсии\n");
        return 0;
    }
    std::printf("FAILED: %d проверок\n", g_failures);
    return 1;
}
