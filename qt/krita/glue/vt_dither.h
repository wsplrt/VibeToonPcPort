/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 9, наш файл] Дайзеринг Krita в порте.
 *
 *  Сам алгоритм — код Krita, скопированный как есть:
 *    * `libs/pigment/KisDitherMaths.h`        (MIT + GPL-2.0-or-later, маска 4096 значений);
 *    * `libs/pigment/KisDitherOp.h/.cpp`?     (GPL-2.0-or-later, интерфейс `KisDitherOp`);
 *    * `libs/pigment/KisDitherOpImpl.h`       (GPL-2.0-or-later, шаблон с Bayer/blue-noise);
 *    * `libs/pigment/dithering/KisRgbDitherOpFactory.h` (GPL-2.0-or-later,
 *      `addStandardDitherOps<Traits>()` — регистрирует DITHER_NONE/BAYER/BLUE_NOISE).
 *
 *  Здесь только связка: где хранить «включён ли дайзеринг» и как получить операцию
 *  Krita для пары пространств (16 бит → 8 бит). В Krita дайзеринг включается в
 *  настройках отображения и работает при переводе в 8-битную глубину; у нас он
 *  применяется в `vt::TileSurface::stampDab()`, когда цвет приходит из 16-битного
 *  пространства (`KoColor` в LABA16/RGBA16) — это ровно тот случай, где без
 *  дайзеринга на градиентах появляются полосы.
 *
 *  Ограничение снимка: остальные фабрики дайзеринга (`dithering/KisCmykDitherOpFactory.h`
 *  и др.) в KDE/krita@3e209ff6 лежат без .cpp и определяют тот же шаблон
 *  `addStandardDitherOps()`, поэтому в один TU их включать нельзя. Для RGBA-пространств
 *  (наши холсты) достаточно `KisRgbDitherOpFactory.h`.
 */
#ifndef VT_DITHER_H
#define VT_DITHER_H

#include <QtGlobal>

class KoColorSpace;

namespace vt {

/** Тип дайзеринга — значения из `KisDitherOp.h` Krita. */
enum class DitherKind {
    None = 0,   ///< без дайзеринга (простое масштабирование глубины)
    Bayer = 1,  ///< упорядоченный 8×8 Байер — значение по умолчанию в Krita
    BlueNoise = 2, ///< синий шум 64×64
};

/**
 * Зарегистрировать на пространстве стандартные dither-операции Krita
 * (`addStandardDitherOps<KoBgrU8Traits>` / `<KoBgrU16Traits>`). Повторный вызов
 * для того же пространства ничего не делает.
 * @return false, если пространство не RGBA (у остальных моделей операций нет)
 */
bool ensureDitherOps(const KoColorSpace* colorSpace);

/** Есть ли у пространства dither-операция в указанную глубину (например, 8 бит). */
bool hasDitherOp(const KoColorSpace* colorSpace, DitherKind kind);

/**
 * Сконвертировать строку пикселей RGBA16 → RGBA8 с дайзерингом Krita.
 * @param src16      пространство источника (16 бит на канал, RGBA)
 * @param srcRow     строка пикселей источника
 * @param dstRow     приёмник (8 бит на канал, RGBA)
 * @param x, y       координаты строки в координатах изображения (маска зависит от них)
 * @param columns    сколько пикселей
 * @return false, если операция недоступна (тогда вызывающий конвертирует без дайзеринга)
 */
bool ditherRowRgba16ToRgba8(const KoColorSpace* src16,
                            const quint8* srcRow,
                            int srcRowStride,
                            quint8* dstRow,
                            int dstRowStride,
                            int x,
                            int y,
                            int columns,
                            DitherKind kind = DitherKind::Bayer);

/**
 * Значение маски дайзеринга Krita в точке (0..65535) — для тестов и диагностики.
 * Повторяет `KisDitherMaths::mask` (4096 значений, период 64×64).
 */
int ditherMaskValue(int x, int y);

} // namespace vt

#endif // VT_DITHER_H
