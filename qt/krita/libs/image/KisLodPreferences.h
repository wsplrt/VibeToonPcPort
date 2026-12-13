// [Блок 4, наше отклонение от upstream] В KDE/krita @ 3e209ff6 у этого файла НЕТ строки
// SPDX-License-Identifier: он входит в libs/image, где подавляющее большинство файлов помечено
// GPL-2.0-or-later, и распространяется на тех же условиях. Сам код не менялся — добавлена
// только эта строка, чтобы у каждого скопированного файла был зафиксирован SPDX.
// SPDX-License-Identifier: GPL-2.0-or-later

#ifndef KISLODPREFERENCES_H
#define KISLODPREFERENCES_H

#include <QFlags>
#include "kis_assert.h"

struct KisLodPreferences
{
    enum PreferenceFlag {
        None = 0x0,
        LodSupported = 0x1,
        LodPreferred = 0x2
    };
    Q_DECLARE_FLAGS(PreferenceFlags, PreferenceFlag)

    KisLodPreferences() = default;

    KisLodPreferences(PreferenceFlags flags, int desiredLevelOfDetail)
        : m_flags(flags), m_desiredLevelOfDetail(desiredLevelOfDetail)
    {
        KIS_SAFE_ASSERT_RECOVER(m_desiredLevelOfDetail == 0 || m_flags & LodSupported) {
            m_desiredLevelOfDetail = 0;
        }
    }

    KisLodPreferences(int desiredLevelOfDetail)
        : m_flags(LodSupported | LodPreferred), m_desiredLevelOfDetail(desiredLevelOfDetail)
    {
    }

    PreferenceFlags flags() const {
        return m_flags;
    }

    bool lodPreferred() const {
        return m_flags & LodPreferred;
    }

    bool lodSupported() const {
        return m_flags & LodSupported;
    }

    int desiredLevelOfDetail() const {
        return m_desiredLevelOfDetail;
    }

private:
    PreferenceFlags m_flags = None;
    int m_desiredLevelOfDetail = 0;
};

Q_DECLARE_OPERATORS_FOR_FLAGS(KisLodPreferences::PreferenceFlags)

#endif // KISLODPREFERENCES_H
