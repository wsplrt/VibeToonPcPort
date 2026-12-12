/*
 *  This file is part of the KDE project
 *  SPDX-FileCopyrightText: 2012 Arjen Hiemstra <ahiemstra@heimr.nl>
 *
 *  SPDX-License-Identifier: GPL-2.0-or-later
 *
 */

#include "kis_touch_shortcut.h"

#include <kis_algebra_2d.h>
#include "kis_abstract_input_action.h"

// [Блок 5, наше отклонение от upstream] Убран include "kis_config.h": он тянет pigment (Блок 6)
// ради одной настройки KisConfig::disableTouchOnCanvas() (см. isAvailable()).

#include <QTouchEvent>

// [Блок 5, наше отклонение от upstream] Явные стандартные заголовки: upstream полагается на
// транзитивные include (в Krita их приносит PCH), а при сборке отдельным файлом MSVC этого
// не прощает.
#include <algorithm>
#include <cmath>
#include <limits>
#include <numeric>

class KisTouchShortcut::Private
{
public:
    Private(TouchGestureAction type)
        : minTouchPoints(0)
        , maxTouchPoints(0)
        , type(type)
        , isTouchPainting(false)
        , minDragThreshold(16)
    { }

    int minTouchPoints;
    int maxTouchPoints;
    TouchGestureAction type;
    bool isTouchPainting;
    qreal minDragThreshold;
};

KisTouchShortcut::KisTouchShortcut(KisAbstractInputAction* action, int index, TouchGestureAction type)
    : KisAbstractShortcut(action, index)
    , d(new Private(type))
{

}

KisTouchShortcut::~KisTouchShortcut()
{
    delete d;
}

qreal KisTouchShortcut::minDragThreshold() const
{
    return d->minDragThreshold;
}

void KisTouchShortcut::setMinDragThreshold(qreal value)
{
    d->minDragThreshold = value;
}

int KisTouchShortcut::priority() const
{
    return d->isTouchPainting ? std::numeric_limits<int>::max() : action()->priority();
}

bool KisTouchShortcut::isHoldType() const
{
    return d->type == KisShortcutConfiguration::OneFingerHold;
}

void KisTouchShortcut::setMinimumTouchPoints(int min)
{
    d->minTouchPoints = min;
}

void KisTouchShortcut::setMaximumTouchPoints(int max)
{
    d->maxTouchPoints = max;
}

void KisTouchShortcut::setIsTouchPainting(bool value)
{
    d->isTouchPainting = value;
}

bool KisTouchShortcut::isAvailable(KisInputActionGroupsMask mask) const
{
    // [Блок 5, наше отклонение от upstream] Upstream запрещает жест рисования пальцем, если
    // в настройках Krita включено «Отключить сенсорный ввод на холсте»
    // (KisConfig::disableTouchOnCanvas()). Настройки и её хранилища (kis_config.h → pigment)
    // в Блоке 5 ещё нет, поэтому действует поведение по умолчанию — сенсорный ввод разрешён.
    return KisAbstractShortcut::isAvailable(mask);
}

bool KisTouchShortcut::matchTapType(const QTouchEvent *event, Qt::TouchPointStates allowedStates)
{
    return matchTouchPoint(event, allowedStates)
        && (d->type >= KisShortcutConfiguration::OneFingerTap && d->type <= KisShortcutConfiguration::FiveFingerTap);
}

bool KisTouchShortcut::matchDragType(const QTouchEvent *event, Qt::TouchPointStates allowedStates)
{
    return touchDragDistance(event, allowedStates) > d->minDragThreshold &&
        matchTouchPoint(event, allowedStates)
        && (d->type >= KisShortcutConfiguration::OneFingerDrag && d->type <= KisShortcutConfiguration::FiveFingerDrag);
}

bool KisTouchShortcut::matchHoldType(const QTouchEvent *event, Qt::TouchPointStates allowedStates)
{
    return isHoldType() && matchTouchPoint(event, allowedStates);
}

int KisTouchShortcut::countTouchPoints(const QTouchEvent *event, Qt::TouchPointStates allowedStates)
{
#if QT_VERSION < QT_VERSION_CHECK(6, 0, 0)
    auto points = event->touchPoints();
    using TouchPoint = QTouchEvent::TouchPoint;
#else
    auto points = event->points();
    using TouchPoint = QEventPoint;
#endif

    const int count =
        std::count_if(points.begin(), points.end(), [=] (const TouchPoint &point) {
            auto state = static_cast<Qt::TouchPointState>(point.state());
            return allowedStates.testFlag(state);
        });

    return count;
}

qreal KisTouchShortcut::touchDragDistance(const QTouchEvent *event, Qt::TouchPointStates allowedStates)
{
#if QT_VERSION < QT_VERSION_CHECK(6, 0, 0)
    auto points = event->touchPoints();
    using TouchPoint = QTouchEvent::TouchPoint;
#else
    auto points = event->points();
    using TouchPoint = QEventPoint;
#endif

    return std::sqrt(std::accumulate(points.begin(), points.end(), qreal(0),
        [&] (qreal maxOffsetSq, const TouchPoint &point) {
            auto state = static_cast<Qt::TouchPointState>(point.state());
            if (!allowedStates.testFlag(state)) {
                return maxOffsetSq;
            }

            return std::max(maxOffsetSq, KisAlgebra2D::normSquared(point.pos() - point.startPos()));
        }));
}

bool KisTouchShortcut::matchTouchPoint(const QTouchEvent *event, Qt::TouchPointStates allowedStates)
{
    const int numStillActivePoints = countTouchPoints(event, allowedStates);

    return numStillActivePoints >= d->minTouchPoints && numStillActivePoints <= d->maxTouchPoints;
}
