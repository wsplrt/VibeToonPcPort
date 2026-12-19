/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 9, наш файл] Дайзеринг Krita в порте — см. vt_dither.h.
 */
#include "vt_dither.h"

// <limits>/<cstring> нужны шаблону KisDitherOpImpl.h (numeric_limits, memcpy):
// upstream полагается на транзитивные включения, для MSVC надёжнее явно.
#include <cstring>
#include <limits>

// KoBgrU8Traits/KoBgrU16Traits приходят из dithering/KisRgbDitherOpFactory.h
// (он подключает KisDitherOpImpl.h -> KoColorSpaceTraits.h с трейтами).
#include "KoColorModelStandardIds.h"
#include "KoColorSpace.h"

#include "KisDitherMaths.h"
#include "KisDitherOp.h"
#include "dithering/KisRgbDitherOpFactory.h"

#include <QMutex>
#include <QMutexLocker>
#include <QSet>

namespace {

QMutex g_ditherLock;
QSet<const KoColorSpace*> g_ditherRegistered;

DitherType toKritaDitherType(vt::DitherKind kind)
{
    switch (kind) {
    case vt::DitherKind::None:
        return DITHER_NONE;
    case vt::DitherKind::BlueNoise:
        return DITHER_BLUE_NOISE;
    case vt::DitherKind::Bayer:
        break;
    }
    return DITHER_BAYER;
}

} // namespace

namespace vt {

bool ensureDitherOps(const KoColorSpace* colorSpace)
{
    if (!colorSpace) return false;

    {
        QMutexLocker locker(&g_ditherLock);
        if (g_ditherRegistered.contains(colorSpace)) return true;
    }

    // `addDitherOpsByDepth()` Krita добавляет операции к самому пространству, поэтому
    // указатель нужен неконстантный. Пространства принадлежат реестру и живут всё время
    // работы приложения — снимать константность здесь безопасно.
    KoColorSpace* space = const_cast<KoColorSpace*>(colorSpace);
    const QString depth = colorSpace->colorDepthId().id();

    // Только RGBA-пространства: dither-операции Krita типизированы трейтами
    // KoBgrU8Traits/KoBgrU16Traits, для Lab/Alpha они читали бы пиксели неправильно.
    if (colorSpace->colorModelId() != RGBAColorModelID) return false;

    bool registered = false;
    if (depth == Integer8BitsColorDepthID.id()) {
        addStandardDitherOps<KoBgrU8Traits>(space);
        registered = true;
    } else if (depth == Integer16BitsColorDepthID.id()) {
        addStandardDitherOps<KoBgrU16Traits>(space);
        registered = true;
    }

    if (registered) {
        QMutexLocker locker(&g_ditherLock);
        g_ditherRegistered.insert(colorSpace);
    }
    return registered;
}

bool hasDitherOp(const KoColorSpace* colorSpace, DitherKind kind)
{
    if (!colorSpace) return false;
    return colorSpace->ditherOp(Integer8BitsColorDepthID.id(), toKritaDitherType(kind)) != nullptr;
}

bool ditherRowRgba16ToRgba8(const KoColorSpace* src16,
                            const quint8* srcRow,
                            int srcRowStride,
                            quint8* dstRow,
                            int dstRowStride,
                            int x,
                            int y,
                            int columns,
                            DitherKind kind)
{
    if (!src16 || !srcRow || !dstRow || columns <= 0) return false;
    if (!ensureDitherOps(src16)) return false;

    const KisDitherOp* op = src16->ditherOp(Integer8BitsColorDepthID.id(), toKritaDitherType(kind));
    if (!op) return false;

    op->dither(srcRow, srcRowStride, dstRow, dstRowStride, x, y, columns, 1);
    return true;
}

int ditherMaskValue(int x, int y)
{
    // Ровно та же индексация, что в KisDitherMaths::dither_factor_blue_noise_64():
    // маска 64×64, младшие 6 бит координат.
    return int(KisDitherMaths::mask.at(((y & 0x3f) << 6) | (x & 0x3f)));
}

} // namespace vt
