/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 9, наш файл] GRAYA/U8 — см. vt_gray_u8_colorspace.h.
 */
#include "vt_gray_u8_colorspace.h"

#include <cmath>

#include <klocalizedstring.h>

#include "KoChannelInfo.h"
#include "KoColorSpaceMaths.h"
#include "KoGrayColorSpaceTraits.h"
#include "vt_composite_ops_all.h"

namespace {

inline quint8 toByte(qreal v01)
{
    const qreal v = v01 * 255.0 + 0.5;
    return static_cast<quint8>(qBound<qreal>(0.0, v, 255.0));
}

} // namespace

VtGrayU8ColorSpace::VtGrayU8ColorSpace()
    : KoSimpleColorSpace<KoGrayU8Traits>(colorSpaceId(),
                                         i18n("Gray (8-bit integer/channel)"),
                                         GrayAColorModelID,
                                         Integer8BitsColorDepthID)
{
    // Каналы как у KoGrayColorSpace Krita: серый + альфа.
    addChannel(new KoChannelInfo(i18n("Gray"), KoGrayU8Traits::gray_pos * sizeof(quint8),
                                 KoGrayU8Traits::gray_pos, KoChannelInfo::COLOR,
                                 KoChannelInfo::UINT8, sizeof(quint8)));
    addChannel(new KoChannelInfo(i18n("Alpha"), KoGrayU8Traits::alpha_pos * sizeof(quint8),
                                 KoGrayU8Traits::alpha_pos, KoChannelInfo::ALPHA,
                                 KoChannelInfo::UINT8, sizeof(quint8)));

    // Общие операции наложения Krita: для трейтов без RGB регистрируются только те,
    // что не требуют красного/зелёного/синего каналов (OVER, ERASE, ...).
    addStandardCompositeOps<KoGrayU8Traits>(this);
}

VtGrayU8ColorSpace::~VtGrayU8ColorSpace() = default;

QString VtGrayU8ColorSpace::colorSpaceId()
{
    return QStringLiteral("GRAYAU8");
}

KoColorSpace *VtGrayU8ColorSpace::clone() const
{
    return new VtGrayU8ColorSpace();
}

void VtGrayU8ColorSpace::fromQColor(const QColor &color, quint8 *dst) const
{
    // Rec.709 — та же яркость, что Krita берёт при переводе RGB в серый.
    const qreal luminance = 0.2126 * color.redF() + 0.7152 * color.greenF() + 0.0722 * color.blueF();
    dst[KoGrayU8Traits::gray_pos] = toByte(luminance);
    dst[KoGrayU8Traits::alpha_pos] = static_cast<quint8>(color.alpha());
}

void VtGrayU8ColorSpace::toQColor(const quint8 *src, QColor *color) const
{
    const quint8 gray = src[KoGrayU8Traits::gray_pos];
    color->setRgba(qRgba(gray, gray, gray, src[KoGrayU8Traits::alpha_pos]));
}

VtGrayU8ColorSpaceFactory::VtGrayU8ColorSpaceFactory()
    : KoSimpleColorSpaceFactory(VtGrayU8ColorSpace::colorSpaceId(),
                                i18n("Gray (8-bit integer/channel)"),
                                true,
                                GrayAColorModelID,
                                Integer8BitsColorDepthID)
{
}

KoColorSpace *VtGrayU8ColorSpaceFactory::createColorSpace(const KoColorProfile *) const
{
    return new VtGrayU8ColorSpace();
}
