/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 8, наш файл] XYZA/F32 для `gamutXYY()`/`estimatedTRCXYY()`.
 *  Матрицы sRGB(D65) → XYZ взяты из стандарта IEC 61966-2-1 (те же, что в
 *  KoColorConversions Krita). Точность float, поэтому gamut-полигон строится
 *  без 8-битных потерь «простого» движка.
 */
#include "vt_xyz_f32_colorspace.h"

#include <cmath>

#include <klocalizedstring.h>

#include "KoChannelInfo.h"
#include "KoColorSpaceMaths.h"
#include "vt_composite_ops_all.h"

namespace {

// sRGB (D65) → CIE XYZ
const double kRgbToXyz[3][3] = {
    {0.4124564, 0.3575761, 0.1804375},
    {0.2126729, 0.7151522, 0.0721750},
    {0.0193339, 0.1191920, 0.9503041},
};

// CIE XYZ → sRGB (D65)
const double kXyzToRgb[3][3] = {
    { 3.2404542, -1.5371385, -0.4985314},
    {-0.9692660,  1.8760108,  0.0415560},
    { 0.0556434, -0.2040259,  1.0572252},
};

inline double srgbToLinear(double v)
{
    return v <= 0.04045 ? v / 12.92 : std::pow((v + 0.055) / 1.055, 2.4);
}

inline double linearToSrgb(double v)
{
    if (v <= 0.0) return 0.0;
    if (v >= 1.0) return 1.0;
    return v <= 0.0031308 ? v * 12.92 : 1.055 * std::pow(v, 1.0 / 2.4) - 0.055;
}

inline quint8 toByte(double v01)
{
    const double v = v01 * 255.0 + 0.5;
    return static_cast<quint8>(v < 0.0 ? 0.0 : (v > 255.0 ? 255.0 : v));
}

} // namespace

VtXyzF32ColorSpace::VtXyzF32ColorSpace()
    : KoSimpleColorSpace<KoXyzF32Traits>(colorSpaceId(),
                                         i18n("XYZ (32-bit float/channel, D65)"),
                                         XYZAColorModelID,
                                         Float32BitsColorDepthID)
{
    // Каналы (как у KoLabColorSpace): байтовое смещение, индекс, отображаемая позиция.
    addChannel(new KoChannelInfo(i18n("X"), KoXyzF32Traits::x_pos * sizeof(float),
                                 KoXyzF32Traits::x_pos, KoChannelInfo::COLOR,
                                 KoChannelInfo::FLOAT32, sizeof(float)));
    addChannel(new KoChannelInfo(i18n("Y"), KoXyzF32Traits::y_pos * sizeof(float),
                                 KoXyzF32Traits::y_pos, KoChannelInfo::COLOR,
                                 KoChannelInfo::FLOAT32, sizeof(float)));
    addChannel(new KoChannelInfo(i18n("Z"), KoXyzF32Traits::z_pos * sizeof(float),
                                 KoXyzF32Traits::z_pos, KoChannelInfo::COLOR,
                                 KoChannelInfo::FLOAT32, sizeof(float)));
    addChannel(new KoChannelInfo(i18n("Alpha"), KoXyzF32Traits::alpha_pos * sizeof(float),
                                 KoXyzF32Traits::alpha_pos, KoChannelInfo::ALPHA,
                                 KoChannelInfo::FLOAT32, sizeof(float)));

    addStandardCompositeOps<KoXyzF32Traits>(this);
}

VtXyzF32ColorSpace::~VtXyzF32ColorSpace() = default;

QString VtXyzF32ColorSpace::colorSpaceId()
{
    return QStringLiteral("XYZA32F");
}

KoColorSpace *VtXyzF32ColorSpace::clone() const
{
    return new VtXyzF32ColorSpace();
}

void VtXyzF32ColorSpace::fromQColor(const QColor &c, quint8 *dst) const
{
    const double r = srgbToLinear(c.redF());
    const double g = srgbToLinear(c.greenF());
    const double b = srgbToLinear(c.blueF());

    float *pixel = reinterpret_cast<float *>(dst);
    pixel[KoXyzF32Traits::x_pos] = static_cast<float>(kRgbToXyz[0][0] * r + kRgbToXyz[0][1] * g + kRgbToXyz[0][2] * b);
    pixel[KoXyzF32Traits::y_pos] = static_cast<float>(kRgbToXyz[1][0] * r + kRgbToXyz[1][1] * g + kRgbToXyz[1][2] * b);
    pixel[KoXyzF32Traits::z_pos] = static_cast<float>(kRgbToXyz[2][0] * r + kRgbToXyz[2][1] * g + kRgbToXyz[2][2] * b);
    pixel[KoXyzF32Traits::alpha_pos] = static_cast<float>(c.alphaF());
}

void VtXyzF32ColorSpace::toQColor(const quint8 *src, QColor *c) const
{
    const float *pixel = reinterpret_cast<const float *>(src);
    const double x = pixel[KoXyzF32Traits::x_pos];
    const double y = pixel[KoXyzF32Traits::y_pos];
    const double z = pixel[KoXyzF32Traits::z_pos];

    double rgb[3];
    for (int i = 0; i < 3; ++i) {
        rgb[i] = linearToSrgb(kXyzToRgb[i][0] * x + kXyzToRgb[i][1] * y + kXyzToRgb[i][2] * z);
    }

    c->setRgba(qRgba(toByte(rgb[0]), toByte(rgb[1]), toByte(rgb[2]),
                     toByte(pixel[KoXyzF32Traits::alpha_pos])));
}

VtXyzF32ColorSpaceFactory::VtXyzF32ColorSpaceFactory()
    : KoSimpleColorSpaceFactory(VtXyzF32ColorSpace::colorSpaceId(),
                                i18n("XYZ (32-bit float/channel, D65)"),
                                true,
                                XYZAColorModelID,
                                Float32BitsColorDepthID)
{
}

KoColorSpace *VtXyzF32ColorSpaceFactory::createColorSpace(const KoColorProfile *) const
{
    return new VtXyzF32ColorSpace();
}
