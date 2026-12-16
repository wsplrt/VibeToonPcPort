/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 8, наш файл] Цветовое пространство XYZA/F32 (D65).
 *
 *  Зачем своё: в Krita все F32-пространства живут в плагине
 *  plugins/color/lcms2engine (LcmsColorSpace + icc-профили), а каталог этого
 *  плагина в снимке KDE/krita@3e209ff6 содержит только CMakeLists.txt —
 *  исходников нет. Поэтому XYZA/F32 собирается у нас на шаблонах pigment
 *  (KoSimpleColorSpace + KoXyzF32Traits) и регистрируется в реестре.
 *  Нужен для кода Krita `KoColorSpace::gamutXYY()`/`estimatedTRCXYY()`:
 *  они конвертируют сэмплы пространства в «XYZA», «F32» и берут xy-координаты.
 */
#ifndef VT_XYZ_F32_COLORSPACE_H
#define VT_XYZ_F32_COLORSPACE_H

#include <QColor>

#include "KoSimpleColorSpace.h"
#include "KoSimpleColorSpaceFactory.h"
#include "KoColorModelStandardIds.h"

struct KoXyzF32Traits;

/**
 * XYZA, 32 бита с плавающей точкой на канал, белая точка D65.
 * Порядок каналов — X, Y, Z, A (как в KoXyzTraits).
 */
class VtXyzF32ColorSpace : public KoSimpleColorSpace<KoXyzF32Traits>
{
public:
    VtXyzF32ColorSpace();
    ~VtXyzF32ColorSpace() override;

    static QString colorSpaceId();

    KoColorSpace *clone() const;

    void fromQColor(const QColor &color, quint8 *dst) const override;
    void toQColor(const quint8 *src, QColor *c) const override;
};

class VtXyzF32ColorSpaceFactory : public KoSimpleColorSpaceFactory
{
public:
    VtXyzF32ColorSpaceFactory();

    KoColorSpace *createColorSpace(const KoColorProfile *) const override;
};

#endif // VT_XYZ_F32_COLORSPACE_H
