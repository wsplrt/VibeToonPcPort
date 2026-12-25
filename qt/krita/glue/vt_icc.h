/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 8, наш файл] ICC-слой на lcms2 для порта.
 *
 *  В Krita icc-движок — плагин `plugins/color/lcms2engine` (KoIccColorSpaceEngine,
 *  LcmsColorSpace, KoIccColorProfile). Каталог этого плагина в снимке
 *  KDE/krita@3e209ff6 содержит только CMakeLists.txt (исходников нет), поэтому
 *  движок написан заново, но на той же архитектуре Krita: наследник
 *  `KoColorSpaceEngine` с id `icc`, который реестр пространств уже ищет
 *  (`KoColorSpaceRegistry::profileFor()`, ветка загрузки ICC из QColorSpace).
 *
 *  Что делает: строит преобразования lcms2 между RGBA8/RGBA16/LABA16.
 *  Профили: если у пространства есть настоящий ICC (`KoColorProfile::rawData()`),
 *  он открывается через cmsOpenProfileFromMem; иначе подставляются стандартные
 *  профили модели (sRGB для RGBA — в порте RGBA-пространства «unmanaged»,
 *  Lab D50 для LABA). Своё хранилище профилей движок не ведёт: `addProfile()`/
 *  `getProfile()` возвращают nullptr, поэтому реестр работает как раньше.
 */
#ifndef VT_ICC_H
#define VT_ICC_H

#include <QString>
#include <QtGlobal>

#include "KoColorConversionTransformation.h"

class KoColorSpace;
class KoColorSpaceEngine;

namespace vt {

/// Собран ли порт с lcms2 (задаётся CMake-переменной VT_HAVE_LCMS2).
bool iccAvailable();

/// ICC-движок Krita (id "icc") или nullptr, если lcms2 нет в сборке.
KoColorSpaceEngine *iccEngine();

/// Сколько пиксельных вызовов lcms реально сделано (для тестов и диагностики).
int iccConversionCount();

/**
 * Конверсия пикселей через lcms2. Поддерживаются пары из RGBA8 / RGBA16 / LABA16.
 * @return false, если lcms2 нет или пара пространств не поддерживается —
 *         вызывающий код должен откатиться на «простой» движок Krita.
 */
bool iccConvertPixelsTo(const KoColorSpace *srcColorSpace,
                        const quint8 *srcPixels,
                        const KoColorSpace *dstColorSpace,
                        quint8 *dstPixels,
                        quint32 numPixels,
                        KoColorConversionTransformation::Intent renderingIntent = KoColorConversionTransformation::internalRenderingIntent(),
                        KoColorConversionTransformation::ConversionFlags conversionFlags = KoColorConversionTransformation::internalConversionFlags());

/**
 * Поддерживает ли ICC-слой конверсию между этими пространствами для холста
 * (без выполнения). true только для пар RGBA8/RGBA16: LABA16 в Krita хранится в
 * «устаревшей» 8-битной кодировке Lab, а не в ICC-Lab, поэтому Lab конвертирует
 * `KoColor::convertTo`. `iccConvertPixelsTo` при этом умеет и LABA16 — если данные
 * уже в ICC-кодировке (L* 0..100 ↔ 0..65535, a/b со смещением 32768).
 */
bool iccSupports(const KoColorSpace *srcColorSpace, const KoColorSpace *dstColorSpace);

} // namespace vt

#endif // VT_ICC_H
