/*
 *  SPDX-FileCopyrightText: 2019 Dmitry Kazakov <dimula73@gmail.com>
 *
 *  SPDX-License-Identifier: GPL-2.0-or-later
 */

#include "KoAlphaDarkenParamsWrapper.h"

// [Блок 7, наше отклонение от upstream] Убраны <ksharedconfig.h>/<kconfiggroup.h>:
// KConfig — часть KDE Frameworks, в порте её нет. В upstream значение читается из конфига
// Krita (`useCreamyAlphaDarken`, по умолчанию true); у нас настроек нет, поэтому всегда
// «creamy» — поведение Krita по умолчанию. Когда появится файл настроек порта (Блок 8),
// сюда вернётся чтение конфига.
#include "kis_debug.h"


bool useCreamyAlphaDarken()
{
    return true;
}
