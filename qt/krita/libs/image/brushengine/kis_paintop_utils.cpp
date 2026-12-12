/*
 *  SPDX-FileCopyrightText: 2017 Dmitry Kazakov <dimula73@gmail.com>
 *
 *  SPDX-License-Identifier: GPL-2.0-or-later
 */

// [Блок 3, наше отклонение от upstream]
// Из файла удалены splitAndFilterDabRect() и splitDabsIntoRects(): они режут оттиски на
// патчи для тайлового рендера и требуют KritaUtils (krita_utils.h) и KisRenderedDab
// (pigment + тайлы). Это Блок 6; вместе с ним функции вернутся как есть.
// Соответственно убраны include "krita_utils.h" и <KisRenderedDab.h> — они были нужны
// только удалённым функциям. Остальные функции (effectiveSpacing(), effectiveTiming())
// перенесены без единой правки.

#include "kis_paintop_utils.h"

#include "krita_container_utils.h"

#include <functional>

namespace KisPaintOpUtils {


KisSpacingInformation effectiveSpacing(qreal dabWidth, qreal dabHeight, qreal extraScale, bool distanceSpacingEnabled, bool isotropicSpacing, qreal rotation, bool axesFlipped, qreal spacingVal, bool autoSpacingActive, qreal autoSpacingCoeff, qreal lodScale)
{
    QPointF spacing;

    if (!isotropicSpacing) {
        if (autoSpacingActive) {
            spacing = calcAutoSpacing(QPointF(dabWidth, dabHeight), autoSpacingCoeff, lodScale);
        } else {
            spacing = QPointF(dabWidth, dabHeight);
            spacing *= spacingVal;
        }
    }
    else {
        qreal significantDimension = qMax(dabWidth, dabHeight);
        if (autoSpacingActive) {
            significantDimension = calcAutoSpacing(significantDimension, autoSpacingCoeff);
        } else {
            significantDimension *= spacingVal;
        }
        spacing = QPointF(significantDimension, significantDimension);
        rotation = 0.0;
        axesFlipped = false;
    }

    spacing *= extraScale;

    return KisSpacingInformation(distanceSpacingEnabled, spacing, rotation, axesFlipped);
}

KisTimingInformation effectiveTiming(bool timingEnabled, qreal timingInterval, qreal rateExtraScale)
{

    if (!timingEnabled) {
        return KisTimingInformation();
    }
    else {
        qreal scaledInterval = rateExtraScale <= 0.0 ? LONG_TIME : timingInterval / rateExtraScale;
        return KisTimingInformation(scaledInterval);
    }
}

// [Блок 3, наше отклонение от upstream] Здесь в upstream идут splitAndFilterDabRect() и
// splitDabsIntoRects() (см. шапку файла) — они вернутся в Блоке 6 вместе с тайлами.

}
