/* This file is part of the KDE project
 * SPDX-FileCopyrightText: 2012 Arjen Hiemstra <ahiemstra@heimr.nl>
 * SPDX-FileCopyrightText: 2026 Ayanami Kaine <personal@ayanamikaine.com>
 *
 *  SPDX-License-Identifier: GPL-2.0-or-later
 */

#include "kis_abstract_input_action.h"

#include <QPointF>
#include <QMouseEvent>
#include <QTabletEvent>
#include <QTouchEvent>
#include <QWheelEvent>
#include <QNativeGestureEvent>
#include <klocalizedstring.h>
#include <kis_debug.h>

// [Блок 5, наше отклонение от upstream] Убраны <input/kis_input_manager.h> и <kis_canvas2.h>:
// они тянут весь UI Krita. Нужен был единственный вызов — canvas()->canvasWidget() для
// пересчёта глобальных координат NativeGesture (обход бага Qt на macOS, см. eventPos()).
// KisInputManager остаётся только forward-объявлением (указатель в Private), как и в
// upstream-заголовке, поэтому класс не нужен целиком.


class Q_DECL_HIDDEN KisAbstractInputAction::Private
{
public:
    QString id;
    QString name;
    QString description;
    QHash<QString, int> indexes;

    QPointF lastCursorPosition;
    QPointF startCursorPosition;

    static KisInputManager *inputManager;
};

KisInputManager *KisAbstractInputAction::Private::inputManager = 0;

KisAbstractInputAction::KisAbstractInputAction(const QString &id)
    : d(new Private)
{
    d->id = id;
    d->indexes.insert(i18n("Activate"), 0);
}

KisAbstractInputAction::~KisAbstractInputAction()
{
    delete d;
}

void KisAbstractInputAction::activate(int shortcut)
{
    Q_UNUSED(shortcut);
}

void KisAbstractInputAction::deactivate(int shortcut)
{
    Q_UNUSED(shortcut);
}

bool KisAbstractInputAction::trySwitchShortcut(int oldShortcut, int newShortcut)
{
    Q_UNUSED(oldShortcut);
    Q_UNUSED(newShortcut);
    return false;
}

void KisAbstractInputAction::begin(int shortcut, QEvent *event)
{
    Q_UNUSED(shortcut);

    if (event) {
        d->lastCursorPosition = eventPosF(event);
        d->startCursorPosition = d->lastCursorPosition;
    }
}

void KisAbstractInputAction::inputEvent(QEvent *event)
{
    if (event) {
        QPointF newPosition = eventPosF(event);
        cursorMoved(d->lastCursorPosition, newPosition);
        cursorMovedAbsolute(d->startCursorPosition, newPosition);
        d->lastCursorPosition = newPosition;
    }
}

void KisAbstractInputAction::end(QEvent *event)
{
    Q_UNUSED(event);
}

void KisAbstractInputAction::cursorMoved(const QPointF &lastPos, const QPointF &pos)
{
    Q_UNUSED(lastPos);
    Q_UNUSED(pos);
}

void KisAbstractInputAction::cursorMovedAbsolute(const QPointF &startPos, const QPointF &pos)
{
    Q_UNUSED(startPos);
    Q_UNUSED(pos);
}

bool KisAbstractInputAction::supportsHiResInputEvents(int shortcut) const
{
    Q_UNUSED(shortcut);
    return false;
}

KisInputActionGroup KisAbstractInputAction::inputActionGroup(int shortcut) const
{
    Q_UNUSED(shortcut);
    return ModifyingActionGroup;
}

KisInputManager* KisAbstractInputAction::inputManager() const
{
    return Private::inputManager;
}

QString KisAbstractInputAction::name() const
{
    return d->name;
}

QString KisAbstractInputAction::description() const
{
    return d->description;
}

int KisAbstractInputAction::priority() const
{
    return 0;
}

bool KisAbstractInputAction::canIgnoreModifiers() const
{
    return false;
}

QHash< QString, int > KisAbstractInputAction::shortcutIndexes() const
{
    return d->indexes;
}

QString KisAbstractInputAction::id() const
{
    return d->id;
}

void KisAbstractInputAction::setName(const QString &name)
{
    d->name = name;
}

void KisAbstractInputAction::setDescription(const QString &description)
{
    d->description = description;
}

void KisAbstractInputAction::setShortcutIndexes(const QHash< QString, int > &indexes)
{
    d->indexes = indexes;
}

void KisAbstractInputAction::setInputManager(KisInputManager *manager)
{
    Private::inputManager = manager;
}

bool KisAbstractInputAction::isShortcutRequired(int shortcut) const
{
    Q_UNUSED(shortcut);
    return false;
}

QPoint KisAbstractInputAction::eventPos(const QEvent *event)
{
    if(!event) {
        return QPoint();
    }

    switch (event->type()) {
    case QEvent::MouseMove:
    case QEvent::MouseButtonPress:
    case QEvent::MouseButtonDblClick:
    case QEvent::MouseButtonRelease:
        // [Блок 5, наше отклонение от upstream] В Qt6 у QMouseEvent нет pos() — есть position().
        return static_cast<const QMouseEvent*>(event)->position().toPoint();

    case QEvent::TabletMove:
    case QEvent::TabletPress:
    case QEvent::TabletRelease:
        // [Блок 5] QTabletEvent::pos() в Qt6 тоже нет — только position().
        return static_cast<const QTabletEvent*>(event)->position().toPoint();

    case QEvent::TouchBegin:
    case QEvent::TouchUpdate:
    case QEvent::TouchEnd:
        // [Блок 5] В Qt6 нет QTouchEvent::TouchPoint с pos(): есть QEventPoint и points().
        return static_cast<const QTouchEvent *>(event)->points().at(0).position().toPoint();

    case QEvent::Wheel:
        return static_cast<const QWheelEvent*>(event)->position().toPoint();

    case QEvent::NativeGesture: {
        // [Блок 5, наше отклонение от upstream] Upstream пересчитывает глобальные координаты
        // через canvas()->canvasWidget()->mapFromGlobal(): это обход бага Qt на macOS и требует
        // KisCanvas2 (весь UI Krita). Берём position() самого события: на Windows (наша целевая
        // платформа) она уже в координатах виджета.
        return static_cast<const QNativeGestureEvent*>(event)->position().toPoint();
    }

    default:
        warnUI << "KisAbstractInputAction" << d->name << "tried to process event data from an unhandled event type" << event->type();
        return QPoint();
    }
}

QPointF KisAbstractInputAction::eventPosF(const QEvent *event) {

    if(!event) {
        return QPoint();
    }

    switch (event->type()) {
    case QEvent::MouseMove:
    case QEvent::MouseButtonPress:
    case QEvent::MouseButtonDblClick:
    case QEvent::MouseButtonRelease:
        // [Блок 5, наше отклонение от upstream] localPos() в Qt6 — устаревшая обёртка над position().
        return static_cast<const QMouseEvent*>(event)->position();

    case QEvent::TabletMove:
    case QEvent::TabletPress:
    case QEvent::TabletRelease:
        // [Блок 5] posF() в Qt6 заменён на position().
        return static_cast<const QTabletEvent*>(event)->position();

    case QEvent::TouchBegin:
    case QEvent::TouchUpdate:
    case QEvent::TouchEnd:
        // [Блок 5] QEventPoint::position() вместо TouchPoint::pos().
        return static_cast<const QTouchEvent *>(event)->points().at(0).position();

    case QEvent::Wheel:
        return static_cast<const QWheelEvent*>(event)->position();

    case QEvent::NativeGesture: {
        // [Блок 5, наше отклонение от upstream] См. eventPos(): вместо пересчёта через
        // KisCanvas2 берём position() самого события.
        return static_cast<const QNativeGestureEvent*>(event)->position();
    }
    default:
        warnUI << "KisAbstractInputAction" << d->name << "tried to process event data from an unhandled event type" << event->type();
        return QPointF();
    }
}

bool KisAbstractInputAction::isAvailable() const
{
    return true;
}
