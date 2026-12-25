/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 8, наш файл] ICC-слой на lcms2 (см. vt_icc.h). Архитектура повторяет
 *  Krita: KoColorSpaceEngine с id "icc" + KoColorConversionTransformation,
 *  внутри которого cmsHTRANSFORM. Код Krita из plugins/color/lcms2engine не
 *  переносился: в снимке KDE/krita@3e209ff6 нет его исходников.
 */
#include "vt_icc.h"

#include "KoColorConversionTransformation.h"
#include "KoColorProfile.h"
#include "KoColorProfileQuery.h"
#include "KoColorSpace.h"
#include "KoColorSpaceEngine.h"

#include <atomic>

#ifdef VT_HAVE_LCMS2

#include <lcms2.h>

namespace {

std::atomic<int> s_conversionCounter{0};

/// Открывает icc-профиль пространства: настоящий ICC, иначе стандартный для модели.
cmsHPROFILE lcmsProfileForSpace(const KoColorSpace *colorSpace)
{
    const KoColorProfile *profile = colorSpace ? colorSpace->profile() : nullptr;
    if (profile) {
        const QByteArray raw = profile->rawData();
        if (raw.size() > 128) {
            cmsHPROFILE handle = cmsOpenProfileFromMem(raw.constData(), cmsUInt32Number(raw.size()));
            if (handle) { // cmsCloseProfile в вызывающем коде
                return handle;
            }
        }
    }
    if (!colorSpace) {
        return nullptr;
    }
    const QString modelId = colorSpace->colorModelId().id();
    if (modelId == QLatin1String("RGBA")) {
        // [наше отклонение] RGBA-пространства порта «unmanaged»; в Krita на этом
        // месте профиль пользователя (sRGB/AdobeRGB/…), у нас — стандартный sRGB.
        return cmsCreate_sRGBProfile();
    }
    if (modelId == QLatin1String("LABA")) {
        return cmsCreateLab4Profile(nullptr);
    }
    if (modelId == QLatin1String("XYZA")) {
        return cmsCreateXYZProfile();
    }
    return nullptr;
}

/// Формат пикселей lcms для пространств, которые поддерживает наш ICC-слой.
cmsUInt32Number lcmsFormatForSpace(const KoColorSpace *colorSpace)
{
    if (!colorSpace) {
        return 0;
    }
    const QString modelId = colorSpace->colorModelId().id();
    const QString depthId = colorSpace->colorDepthId().id();
    if (modelId == QLatin1String("RGBA")) {
        // Порядок каналов RGBA-пространств Krita — B, G, R, A (KoBgrU8Traits/KoBgrU16Traits).
        if (depthId == QLatin1String("U8")) return TYPE_BGRA_8;
        if (depthId == QLatin1String("U16")) return TYPE_BGRA_16;
    }
    if (modelId == QLatin1String("LABA") && depthId == QLatin1String("U16")) {
        // Готового макроса «Lab + альфа» в lcms2 нет: PT_Lab, 3 цветовых канала,
        // 1 extra-канал (альфа) и 2 байта на канал. Альфу переносит cmsFLAGS_COPY_ALPHA.
        return COLORSPACE_SH(PT_Lab) | CHANNELS_SH(3) | BYTES_SH(2) | EXTRA_SH(1);
    }
    return 0;
}

cmsUInt32Number lcmsIntent(KoColorConversionTransformation::Intent intent)
{
    switch (intent) {
    case KoColorConversionTransformation::IntentRelativeColorimetric:
        return INTENT_RELATIVE_COLORIMETRIC;
    case KoColorConversionTransformation::IntentSaturation:
        return INTENT_SATURATION;
    case KoColorConversionTransformation::IntentAbsoluteColorimetric:
        return INTENT_ABSOLUTE_COLORIMETRIC;
    case KoColorConversionTransformation::IntentPerceptual:
    default:
        return INTENT_PERCEPTUAL;
    }
}

cmsUInt32Number lcmsFlags(KoColorConversionTransformation::ConversionFlags flags)
{
    // Как в Krita: альфу переносит lcms, иначе LabA/BGRA теряют прозрачность.
    cmsUInt32Number result = cmsFLAGS_COPY_ALPHA;
    if (flags.testFlag(KoColorConversionTransformation::BlackpointCompensation)) {
        result |= cmsFLAGS_BLACKPOINTCOMPENSATION;
    }
    if (flags.testFlag(KoColorConversionTransformation::NoOptimization)) {
        result |= cmsFLAGS_NOOPTIMIZE;
    }
    if (flags.testFlag(KoColorConversionTransformation::HighQuality)) {
        result |= cmsFLAGS_HIGHRESPRECALC;
    }
    if (flags.testFlag(KoColorConversionTransformation::LowQuality)) {
        result |= cmsFLAGS_LOWRESPRECALC;
    }
    return result;
}

class VtLcmsTransformation : public KoColorConversionTransformation
{
public:
    VtLcmsTransformation(const KoColorSpace *srcColorSpace,
                         const KoColorSpace *dstColorSpace,
                         cmsHTRANSFORM handle,
                         Intent renderingIntent,
                         ConversionFlags conversionFlags)
        : KoColorConversionTransformation(srcColorSpace, dstColorSpace, renderingIntent, conversionFlags)
        , m_handle(handle)
    {
    }

    ~VtLcmsTransformation() override
    {
        if (m_handle) {
            cmsDeleteTransform(m_handle);
        }
    }

    void transform(const quint8 *src, quint8 *dst, qint32 nPixels) const override
    {
        if (!m_handle || nPixels <= 0) {
            return;
        }
        cmsDoTransform(m_handle, src, dst, cmsUInt32Number(nPixels));
        s_conversionCounter.fetch_add(1, std::memory_order_relaxed);
    }

private:
    cmsHTRANSFORM m_handle;
};

class VtLcmsEngine : public KoColorSpaceEngine
{
public:
    VtLcmsEngine()
        : KoColorSpaceEngine(QStringLiteral("icc"), QStringLiteral("ICC (lcms2)"))
    {
    }

    KoColorConversionTransformation *createColorTransformation(const KoColorSpace *srcColorSpace,
                                                               const KoColorSpace *dstColorSpace,
                                                               KoColorConversionTransformation::Intent renderingIntent,
                                                               KoColorConversionTransformation::ConversionFlags conversionFlags) const override
    {
        const cmsUInt32Number srcFormat = lcmsFormatForSpace(srcColorSpace);
        const cmsUInt32Number dstFormat = lcmsFormatForSpace(dstColorSpace);
        if (!srcFormat || !dstFormat) {
            return nullptr;
        }

        cmsHPROFILE srcProfile = lcmsProfileForSpace(srcColorSpace);
        cmsHPROFILE dstProfile = lcmsProfileForSpace(dstColorSpace);
        if (!srcProfile || !dstProfile) {
            if (srcProfile) cmsCloseProfile(srcProfile);
            if (dstProfile) cmsCloseProfile(dstProfile);
            return nullptr;
        }

        cmsHTRANSFORM handle = cmsCreateTransform(srcProfile, srcFormat,
                                                 dstProfile, dstFormat,
                                                 lcmsIntent(renderingIntent),
                                                 lcmsFlags(conversionFlags));
        cmsCloseProfile(srcProfile);
        cmsCloseProfile(dstProfile);

        if (!handle) {
            return nullptr;
        }
        return new VtLcmsTransformation(srcColorSpace, dstColorSpace, handle, renderingIntent, conversionFlags);
    }

    // Хранилище профилей не ведём: ICC-файлы и генерация профилей — за реестром
    // и «простым» хранилищем порта (см. vt_icc.h, отклонение).
    const KoColorProfile *addProfile(const QString &filename) override
    {
        Q_UNUSED(filename);
        return nullptr;
    }

    const KoColorProfile *addProfile(const QByteArray &data) override
    {
        Q_UNUSED(data);
        return nullptr;
    }

    const KoColorProfile *getProfile(const KoColorProfileQuery &query) override
    {
        Q_UNUSED(query);
        return nullptr;
    }

    void removeProfile(const QString &filename) override
    {
        Q_UNUSED(filename);
    }

    bool supportsColorSpace(const QString &colorModelId, const QString &colorDepthId, const KoColorProfile *profile) const override
    {
        Q_UNUSED(profile);
        if (colorModelId == QLatin1String("RGBA")) {
            return colorDepthId == QLatin1String("U8") || colorDepthId == QLatin1String("U16");
        }
        return colorModelId == QLatin1String("LABA") && colorDepthId == QLatin1String("U16");
    }
};

} // namespace

namespace vt {

bool iccAvailable()
{
    return true;
}

KoColorSpaceEngine *iccEngine()
{
    // Как плагины Krita: движок живёт до конца процесса (реестр движков им не владеет).
    static VtLcmsEngine *engine = new VtLcmsEngine;
    return engine;
}

int iccConversionCount()
{
    return s_conversionCounter.load(std::memory_order_relaxed);
}

bool iccSupports(const KoColorSpace *srcColorSpace, const KoColorSpace *dstColorSpace)
{
    // Для холста ICC-слой берёт только RGBA-пары: LABA16 в Krita хранится в «устаревшей»
    // 8-битной кодировке (L в шкале 0..255·257, a/b со смещением 0x8000), а lcms ждёт
    // ICC-кодировку Lab (L*·655.35). Прямая передача даёт неверный цвет, поэтому Lab
    // по-прежнему конвертирует сам Krita (`KoColor::convertTo`). Для явных вызовов
    // `iccConvertPixelsTo` LabA16 поддержан — там данные должны быть в кодировке lcms.
    const auto isRgba = [](const KoColorSpace *colorSpace) {
        return colorSpace && colorSpace->colorModelId().id() == QLatin1String("RGBA")
            && lcmsFormatForSpace(colorSpace) != 0;
    };
    return isRgba(srcColorSpace) && isRgba(dstColorSpace);
}

bool iccConvertPixelsTo(const KoColorSpace *srcColorSpace,
                        const quint8 *srcPixels,
                        const KoColorSpace *dstColorSpace,
                        quint8 *dstPixels,
                        quint32 numPixels,
                        KoColorConversionTransformation::Intent renderingIntent,
                        KoColorConversionTransformation::ConversionFlags conversionFlags)
{
    if (!srcColorSpace || !dstColorSpace || !srcPixels || !dstPixels || numPixels == 0) {
        return false;
    }
    VtLcmsEngine *engine = static_cast<VtLcmsEngine *>(vt::iccEngine());
    KoColorConversionTransformation *transformation =
        engine->createColorTransformation(srcColorSpace, dstColorSpace, renderingIntent, conversionFlags);
    if (!transformation) {
        return false;
    }
    transformation->transform(srcPixels, dstPixels, qint32(numPixels));
    delete transformation;
    return true;
}

} // namespace vt

#else // VT_HAVE_LCMS2

namespace vt {

bool iccAvailable()
{
    return false;
}

KoColorSpaceEngine *iccEngine()
{
    return nullptr;
}

int iccConversionCount()
{
    return 0;
}

bool iccSupports(const KoColorSpace *, const KoColorSpace *)
{
    return false;
}

bool iccConvertPixelsTo(const KoColorSpace *,
                        const quint8 *,
                        const KoColorSpace *,
                        quint8 *,
                        quint32,
                        KoColorConversionTransformation::Intent,
                        KoColorConversionTransformation::ConversionFlags)
{
    return false;
}

} // namespace vt

#endif // VT_HAVE_LCMS2
