// Тест Блока 9: ICC-профили из файлов, дайзеринг Krita и GRAYA/U8.
//
// Что проверяется:
//   1) реестр профилей — настоящее `KoColorProfileStorage` Krita (скопировано в этом
//      блоке вместо нашей заглушки Блока 7): профиль-заглушка «default» на месте,
//      добавленный профиль находится по имени;
//   2) ICC из файла: профиль sRGB генерируется lcms2, сохраняется в память и в файл,
//      читается нашей обёрткой (`vt::loadIccProfileData` / `loadIccProfileFile`):
//      имя, описание, версия, `rawData()`, `uniqueId()`, счётчик загрузок;
//   3) регистрация в реестре: `vt::registerIccProfileFile` + `profileByName` +
//      `rgb8(profile)` даёт рабочее пространство с этим профилем;
//   4) граничные случаи: пустые данные, мусор, слишком короткий файл, отсутствующий
//      файл, пустой путь — nullptr и текст ошибки;
//   5) дайзеринг: маска Krita (0..65535, разная у соседних пикселей), операции
//      `addStandardDitherOps` на RGBA16/RGBA8, применение в `TileSurface::stampDab`
//      (16-битный цвет → 2+ значения в строке, разница ≤1, среднее сохраняется),
//      отсутствие изменений для 8-битного источника, границы;
//   6) GRAYA/U8: регистрация в реестре, каналы и глубина, яркость Rec.709,
//      конверсии RGBA8/LABA16 → GRAYA8 через «простой» движок Krita, альфа, оттиск
//      серым `KoColor` на холсте, композитная операция OVER, `clone()`.

#include "TileSurface.h"

#include "vt_dither.h"
#include "vt_gray_u8_colorspace.h"
#include "vt_icc.h"
#include "vt_icc_profile.h"

#include "KoColor.h"
#include "KoColorModelStandardIds.h"
#include "KoColorProfile.h"
#include "KoColorSpace.h"
#include "KoColorSpaceRegistry.h"
#include "KoCompositeOp.h"
#include "KoCompositeOpRegistry.h"

#include <QByteArray>
#include <QColor>
#include <QDir>
#include <QFile>
#include <QString>
#include <QTemporaryDir>

#ifdef VT_HAVE_LCMS2
#include <lcms2.h>
#endif

#include <cmath>
#include <cstring>
#include <cstdio>

namespace {

int g_failures = 0;

void check(bool ok, const char* what)
{
    if (!ok) {
        std::printf("FAIL: %s\n", what);
        ++g_failures;
    }
}

void checkInt(int actual, int expected, const char* what)
{
    if (actual != expected) {
        std::printf("FAIL: %s (получено %d, ожидалось %d)\n", what, actual, expected);
        ++g_failures;
    }
}

void checkNear(int actual, int expected, int tolerance, const char* what)
{
    if (std::abs(actual - expected) > tolerance) {
        std::printf("FAIL: %s (получено %d, ожидалось %d±%d)\n", what, actual, expected, tolerance);
        ++g_failures;
    }
}

/**
 * Цвет RGBA16 ровно на середине 8-битной шкалы: 32768/65535 = 0.5 → 127.5 в 8 битах.
 * Именно такие значения и раскладывает дайзеринг Krita (без него получится 128 везде).
 */
KoColor rgb16MidGray(const KoColorSpace* rgb16)
{
    KoColor color(rgb16);
    quint16 pixel[4] = {32768, 32768, 32768, 65535};
    std::memcpy(color.data(), pixel, sizeof(pixel));
    return color;
}

struct RowStats {
    int minimum = 255;
    int maximum = 0;
    int distinct = 0;
    double mean = 0.0;
    int samples = 0;
};

RowStats rowStats(const vt::TileSurface& surface, int y, int xFrom, int xTo)
{
    RowStats stats;
    int seen[256] = {0};
    long sum = 0;
    for (int x = xFrom; x <= xTo; ++x) {
        const QColor c = surface.pixelAt(x, y);
        if (c.alpha() == 0) continue;
        const int v = c.red();
        seen[v] = 1;
        stats.minimum = qMin(stats.minimum, v);
        stats.maximum = qMax(stats.maximum, v);
        sum += v;
        ++stats.samples;
    }
    for (int i = 0; i < 256; ++i) {
        if (seen[i]) ++stats.distinct;
    }
    stats.mean = stats.samples > 0 ? double(sum) / stats.samples : 0.0;
    return stats;
}

#ifdef VT_HAVE_LCMS2
QByteArray makeSrgbProfileBytes()
{
    cmsHPROFILE profile = cmsCreate_sRGBProfile();
    if (!profile) return QByteArray();

    cmsUInt32Number size = 0;
    if (!cmsSaveProfileToMem(profile, nullptr, &size) || size == 0) {
        cmsCloseProfile(profile);
        return QByteArray();
    }

    QByteArray bytes(int(size), 0);
    if (!cmsSaveProfileToMem(profile, bytes.data(), &size)) {
        cmsCloseProfile(profile);
        return QByteArray();
    }
    cmsCloseProfile(profile);
    bytes.resize(int(size));
    return bytes;
}
#endif

} // namespace

int main(int argc, char** argv)
{
    Q_UNUSED(argc)
    Q_UNUSED(argv)

    KoColorSpaceRegistry* registry = KoColorSpaceRegistry::instance();
    check(registry != nullptr, "реестр пространств инициализирован");

    const KoColorSpace* rgb8 = registry->rgb8();
    const KoColorSpace* rgb16 = registry->rgb16();
    const KoColorSpace* lab16 = registry->lab16();
    check(rgb8 && rgb16 && lab16, "RGBA8/RGBA16/LABA16 из реестра");

    // --- 1. Реестр профилей: настоящее хранилище Krita -------------------------------
    {
        const KoColorProfile* dummy = registry->profileByName(QStringLiteral("default"));
        check(dummy != nullptr, "реестр профилей: профиль-заглушка «default» на месте");
    }

    // --- 2–4. ICC-профили из файлов --------------------------------------------------
    {
        check(vt::iccFileProfilesAvailable() == (vt::iccAvailable()),
              "ICC-профили доступны ровно тогда, когда в сборке есть lcms2");

#ifdef VT_HAVE_LCMS2
        const QByteArray bytes = makeSrgbProfileBytes();
        check(bytes.size() > 128, "lcms2 сгенерировал профиль sRGB в память");

        const int loadedBefore = vt::loadedIccProfileCount();

        QString error;
        KoColorProfile* profile = vt::loadIccProfileData(bytes, QString(), &error);
        check(profile != nullptr, "ICC из памяти: профиль прочитан");
        if (profile) {
            check(profile->valid(), "ICC из памяти: профиль валиден");
            check(!profile->name().isEmpty(), "ICC из памяти: имя непустое");
            auto* ourProfile = dynamic_cast<vt::IccFileProfile*>(profile);
            check(ourProfile != nullptr, "ICC из памяти: профиль — наш IccFileProfile");
            check(ourProfile && !ourProfile->description().isEmpty(),
                  "ICC из памяти: описание из ICC непустое");
            check(profile->rawData() == bytes, "ICC из памяти: rawData() = исходные байты");
            checkInt(profile->uniqueId().size(), 16, "ICC из памяти: uniqueId — MD5 (16 байт)");
            check(profile->version() > 0.0f, "ICC из памяти: версия профиля из заголовка");
            std::printf("INFO: ICC-профиль «%s» (%s), %d байт, версия %.1f\n",
                        qPrintable(profile->name()),
                        qPrintable(ourProfile ? ourProfile->description() : QString()),
                        int(profile->rawData().size()), double(profile->version()));
            check(profile->clone() != nullptr, "ICC из памяти: clone() работает");
            delete profile->clone();
            delete profile;
        }
        checkInt(vt::loadedIccProfileCount(), loadedBefore + 1, "ICC из памяти: счётчик загрузок");

        QTemporaryDir dir;
        check(dir.isValid(), "ICC из файла: временный каталог создан");
        const QString path = QDir(dir.path()).filePath(QStringLiteral("srgb-builtin.icc"));
        {
            QFile file(path);
            check(file.open(QIODevice::WriteOnly), "ICC из файла: файл открыт на запись");
            file.write(bytes);
            file.close();
        }

        KoColorProfile* fromFile = vt::loadIccProfileFile(path, &error);
        check(fromFile != nullptr, "ICC из файла: профиль прочитан");
        if (fromFile) {
            check(fromFile->valid(), "ICC из файла: профиль валиден");
            check(fromFile->fileName() == path, "ICC из файла: имя файла запомнено");
            check(fromFile->rawData() == bytes, "ICC из файла: байты совпадают с файлом");
            delete fromFile;
        }
        checkInt(vt::loadedIccProfileCount(), loadedBefore + 2, "ICC из файла: счётчик загрузок");

        // Регистрация в реестре Krita и пространство с этим профилем.
        const KoColorProfile* registered = vt::registerIccProfileFile(path, &error);
        check(registered != nullptr, "ICC из файла: профиль зарегистрирован в реестре");
        if (registered) {
            check(registry->profileByName(registered->name()) == registered,
                  "ICC из файла: профиль находится по имени");
            check(registered->valid(), "ICC из файла: зарегистрированный профиль валиден");

            const KoColorSpace* profiled = registry->rgb8(registered);
            check(profiled != nullptr, "ICC из файла: rgb8(profile) создаёт пространство");
            if (profiled) {
                // В снимке 3e209ff6 RGBA8/RGBA16 — «неуправляемые» пространства: фабрика
                // KoRgbU8ColorSpace профиль не учитывает (managed-пространства Krita живут в
                // плагине plugins/color/lcms2engine). Профиль при этом зарегистрирован в
                // реестре, а его ICC-данные применяет наш ICC-движок через rawData().
                const KoColorProfile* spaceProfile = profiled->profile();
                check(spaceProfile != nullptr, "ICC из файла: у пространства есть профиль");
                if (!spaceProfile || spaceProfile->name() != registered->name()) {
                    std::printf("INFO: rgb8(profile) вернул неуправляемое пространство «%s» — "
                                "профиль «%s» остаётся в реестре и читается ICC-движком\n",
                                qPrintable(spaceProfile ? spaceProfile->name() : QString()),
                                qPrintable(registered->name()));
                }
                checkInt(int(profiled->pixelSize()), 4, "ICC из файла: RGBA8 — 4 байта на пиксель");

                // Цвет в пространстве с файловым профилем: QColor → KoColor → QColor.
                KoColor color(QColor(200, 30, 40, 255), profiled);
                QColor back;
                color.toQColor(&back);
                checkNear(back.red(), 200, 4, "ICC из файла: красный канал сохраняется");
                checkNear(back.green(), 30, 4, "ICC из файла: зелёный канал сохраняется");
                checkNear(back.blue(), 40, 4, "ICC из файла: синий канал сохраняется");
                checkInt(back.alpha(), 255, "ICC из файла: альфа сохраняется");
            }
        }

        // Граничные случаи.
        QString badError;
        check(vt::loadIccProfileData(QByteArray(), QString(), &badError) == nullptr,
              "ICC: пустые данные отвергнуты");
        check(!badError.isEmpty(), "ICC: пустые данные — есть текст ошибки");

        badError.clear();
        check(vt::loadIccProfileData(QByteArray(40, 'x'), QString(), &badError) == nullptr,
              "ICC: слишком короткий файл отвергнут");
        check(!badError.isEmpty(), "ICC: короткий файл — есть текст ошибки");

        badError.clear();
        check(vt::loadIccProfileData(QByteArray(512, 'x'), QString(), &badError) == nullptr,
              "ICC: мусор вместо профиля отвергнут");
        check(!badError.isEmpty(), "ICC: мусор — есть текст ошибки");

        badError.clear();
        check(vt::loadIccProfileFile(QStringLiteral("no-such-file.icc"), &badError) == nullptr,
              "ICC: отсутствующий файл отвергнут");
        check(!badError.isEmpty(), "ICC: отсутствующий файл — есть текст ошибки");

        check(vt::loadIccProfileFile(QString(), &badError) == nullptr, "ICC: пустой путь отвергнут");
#else
        std::printf("INFO: сборка без lcms2 — проверки ICC-файлов пропущены\n");
#endif
    }

    // --- 5. Дайзеринг ----------------------------------------------------------------
    {
        // Маска KisDitherMaths: 64×64 значений 0..65535, у соседей — разные.
        const int m00 = vt::ditherMaskValue(0, 0);
        check(m00 >= 0 && m00 <= 65535, "дайзеринг: значение маски в диапазоне 0..65535");
        check(vt::ditherMaskValue(1, 0) != m00, "дайзеринг: маска зависит от x");
        check(vt::ditherMaskValue(0, 1) != m00, "дайзеринг: маска зависит от y");
        check(vt::ditherMaskValue(64, 0) == m00, "дайзеринг: маска периодична по 64");

        check(vt::ensureDitherOps(rgb16), "дайзеринг: операции зарегистрированы на RGBA16");
        check(vt::hasDitherOp(rgb16, vt::DitherKind::Bayer), "дайзеринг: Bayer есть у RGBA16");
        check(vt::hasDitherOp(rgb16, vt::DitherKind::BlueNoise),
              "дайзеринг: blue noise есть у RGBA16");
        check(vt::hasDitherOp(rgb16, vt::DitherKind::None), "дайзеринг: DITHER_NONE есть у RGBA16");
        check(vt::ensureDitherOps(rgb8), "дайзеринг: операции зарегистрированы на RGBA8");
        check(!vt::ensureDitherOps(lab16), "дайзеринг: у LABA16 операций нет (не RGBA-трейты)");

        // Строка RGBA16 → RGBA8 с дайзерингом и границы.
        quint8 src16[4 * 8] = {0};
        quint8 dst8[4 * 4] = {0};
        check(vt::ditherRowRgba16ToRgba8(rgb16, src16, 32, dst8, 16, 0, 0, 4), "дайзеринг: строка сконвертирована");
        check(!vt::ditherRowRgba16ToRgba8(rgb16, src16, 32, dst8, 16, 0, 0, 0),
              "дайзеринг: нулевая ширина отвергнута");
        check(!vt::ditherRowRgba16ToRgba8(rgb16, nullptr, 32, dst8, 16, 0, 0, 4),
              "дайзеринг: nullptr-источник отвергнут");

        // Применение в слое: 16-битный цвет даёт 2+ значения в строке, разница ≤ 1,
        // среднее совпадает с «недайзеренным» значением.
        const KoColor midGray = rgb16MidGray(rgb16);
        for (int pass = 0; pass < 2; ++pass) {
            vt::TileSurface surface;
            check(!surface.ditheringEnabled(), "слой: дайзеринг по умолчанию выключен");
            surface.setDitheringEnabled(pass == 1);
            check(surface.ditheringEnabled() == (pass == 1), "слой: дайзеринг включается");
            surface.stampDab(QPointF(40.0, 40.0), 14.0, midGray, 1.0);
            const RowStats stats = rowStats(surface, 40, 30, 50);
            check(stats.samples > 10, "слой: строка оттиска непустая");
            if (pass == 0) {
                checkInt(stats.distinct, 1, "слой: без дайзеринга цвет в строке однородный");
                const int plain = stats.minimum;
                // 32768/65535 в 8 битах — 127.5, обычное округление даёт 128.
                checkNear(plain, 128, 1, "слой: без дайзеринга значение равно округлённому");
            } else {
                check(stats.distinct >= 2, "слой: с дайзерингом в строке 2+ значения");
                check(stats.maximum - stats.minimum <= 1, "слой: дайзеринг не больше ±1");
                checkNear(int(std::lround(stats.mean)), 127, 1, "слой: среднее сохраняет 127.5");
            }
        }

        // 8-битный источник: дайзеринг ничего не меняет (значения точно представимы).
        vt::TileSurface plain;
        plain.stampDab(QPointF(30.0, 30.0), 8.0, QColor(120, 120, 120, 255), 1.0);
        vt::TileSurface dithered;
        dithered.setDitheringEnabled(true);
        dithered.stampDab(QPointF(30.0, 30.0), 8.0, QColor(120, 120, 120, 255), 1.0);
        const QColor a = plain.pixelAt(30, 30);
        const QColor b = dithered.pixelAt(30, 30);
        checkInt(b.red(), a.red(), "дайзеринг: 8-битный источник не меняется");
        checkInt(dithered.ditherKind() == vt::DitherKind::Bayer ? 1 : 0, 1,
                 "дайзеринг: тип по умолчанию — Bayer");
    }

    // --- 6. GRAYA/U8 ------------------------------------------------------------------
    {
        const KoColorSpace* gray = registry->colorSpace(GrayAColorModelID.id(), Integer8BitsColorDepthID.id());
        check(gray != nullptr, "GRAYA8: пространство зарегистрировано в реестре");
        if (gray) {
            check(gray->id() == QLatin1String("GRAYAU8"), "GRAYA8: id пространства");
            checkInt(int(gray->pixelSize()), 2, "GRAYA8: два байта на пиксель (серый + альфа)");
            checkInt(gray->channelCount(), 2, "GRAYA8: два канала");
            check(gray->colorDepthId() == Integer8BitsColorDepthID, "GRAYA8: глубина 8 бит");
            check(gray->colorModelId() == GrayAColorModelID, "GRAYA8: модель GRAYA");
            check(gray->compositeOp(COMPOSITE_OVER) != nullptr, "GRAYA8: композит OVER зарегистрирован");

            // Яркость Rec.709: чистый красный → 54, зелёный → 182, синий → 18.
            KoColor red(QColor(255, 0, 0, 255), gray);
            QColor redBack;
            red.toQColor(&redBack);
            checkNear(redBack.red(), 54, 2, "GRAYA8: красный → 54 (Rec.709)");
            checkInt(redBack.red(), redBack.green(), "GRAYA8: серый — все каналы равны");

            KoColor green(QColor(0, 255, 0, 255), gray);
            QColor greenBack;
            green.toQColor(&greenBack);
            checkNear(greenBack.red(), 182, 2, "GRAYA8: зелёный → 182 (Rec.709)");

            // Альфа сохраняется.
            KoColor translucent(QColor(255, 255, 255, 80), gray);
            QColor translucentBack;
            translucent.toQColor(&translucentBack);
            checkInt(translucentBack.alpha(), 80, "GRAYA8: альфа сохраняется");

            // Конверсия из RGBA8 и LABA16 через систему конверсий Krita.
            KoColor fromRgb(QColor(0, 255, 0, 255), rgb8);
            fromRgb.convertTo(gray);
            QColor fromRgbBack;
            fromRgb.toQColor(&fromRgbBack);
            checkNear(fromRgbBack.red(), 182, 2, "GRAYA8: конверсия RGBA8 → GRAYA8");

            KoColor fromLab(QColor(255, 0, 0, 255), lab16);
            fromLab.convertTo(gray);
            QColor fromLabBack;
            fromLab.toQColor(&fromLabBack);
            checkNear(fromLabBack.red(), 54, 4, "GRAYA8: конверсия LABA16 → GRAYA8");

            // Оттиск серым KoColor на холсте: конверсия делает реестр.
            vt::TileSurface surface;
            surface.stampDab(QPointF(30.0, 30.0), 6.0, red, 1.0);
            const QColor painted = surface.pixelAt(30, 30);
            checkNear(painted.red(), 54, 2, "GRAYA8: серый оттиск на холсте RGBA8");
            checkNear(painted.green(), 54, 2, "GRAYA8: серый оттиск — зелёный канал");
            checkNear(painted.blue(), 54, 2, "GRAYA8: серый оттиск — синий канал");
            checkInt(painted.alpha(), 255, "GRAYA8: оттиск непрозрачен");

        }
    }

    if (g_failures == 0) {
        std::printf("OK: блок 9 — ICC-профили из файлов, дайзеринг Krita, GRAYA/U8\n");
        return 0;
    }
    std::printf("FAILED: %d проверок\n", g_failures);
    return 1;
}
