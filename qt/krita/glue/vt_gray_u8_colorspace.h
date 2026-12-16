/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 9, наш файл] Цветовое пространство GRAYA/U8 (серый + альфа, 8 бит).
 *
 *  Зачем своё: в Krita пространства CMYK/GRAY/YCbCr-F16/F32 живут в плагине
 *  `plugins/color/lcms2engine`, а его исходников в снимке KDE/krita@3e209ff6 нет
 *  (каталог содержит только CMakeLists.txt). В самом `libs/pigment/colorspaces/`
 *  снимка есть только Alpha, Lab, RgbU8/U16 и Simple — источников GRAY/CMYK/YCbCr
 *  там нет. Поэтому GRAYA/U8 собирается из шаблонов pigment, как XYZA/F32 в Блоке 8:
 *  `KoSimpleColorSpace<KoGrayU8Traits>` + настоящие Krita-типы
 *  `KoGrayU8Traits` / `KoChannelInfo` / `KoColorSpaceMaths` / общие операции наложения.
 *
 *  Конверсии в/из QColor: яркость считаем по Rec.709 (0.2126 R + 0.7152 G + 0.0722 B) —
 *  той же формуле, что использует `KisGradientConversion`/`KoColorConversions` Krita
 *  для перевода RGB в серый. Остальные пары (RGBA8↔GRAYA8, LABA16→GRAYA8, ...)
 *  проходят через «простой» движок Krita (`KoSimpleColorSpaceEngine`, toQColor/fromQColor),
 *  поэтому в реестр не нужно добавлять фабрики конверсий.
 */
#ifndef VT_GRAY_U8_COLORSPACE_H
#define VT_GRAY_U8_COLORSPACE_H

#include <QColor>

#include "KoSimpleColorSpace.h"
#include "KoSimpleColorSpaceFactory.h"
#include "KoColorModelStandardIds.h"

struct KoGrayU8Traits;

/**
 * GRAYA/U8: один цветовой канал (серый) + альфа, 8 бит на канал.
 */
class VtGrayU8ColorSpace : public KoSimpleColorSpace<KoGrayU8Traits>
{
public:
    VtGrayU8ColorSpace();
    ~VtGrayU8ColorSpace() override;

    static QString colorSpaceId();

    KoColorSpace *clone() const;

    void fromQColor(const QColor &color, quint8 *dst) const override;
    void toQColor(const quint8 *src, QColor *c) const override;
};

class VtGrayU8ColorSpaceFactory : public KoSimpleColorSpaceFactory
{
public:
    VtGrayU8ColorSpaceFactory();

    KoColorSpace *createColorSpace(const KoColorProfile *) const override;
};

#endif // VT_GRAY_U8_COLORSPACE_H
