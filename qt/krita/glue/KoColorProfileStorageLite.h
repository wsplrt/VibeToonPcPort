// SPDX-FileCopyrightText: 2026 VibeToon contributors
// SPDX-FileCopyrightText: 2017 Dmitry Kazakov <dimula73@gmail.com>
// SPDX-License-Identifier: GPL-2.0-or-later
//
// НАШ файл (не из Krita), но подбор профилей по `KoColorProfileQuery` повторяет логику
// `libs/pigment/KoColorProfileStorage.cpp` (Krita, GPL-2.0-or-later).
//
// Упрощённое хранилище цветовых профилей для `KoColorSpaceRegistry`.
//
// В Krita это `libs/pigment/KoColorProfileStorage.{h,cpp}` (GPL-2.0-or-later): профили,
// их алиасы и кеш уникальных идентификаторов под отдельным замком, плюс загрузка icc-профилей
// с диска через `KoPluginLoader`/KDE Frameworks и lcms2. Ни того, ни другого в порте нет,
// поэтому здесь только то, что нужно реестру в Блоке 7:
//   * список профилей и алиасов по имени;
//   * поиск профилей, совместимых с фабрикой цветового пространства
//     (`KoColorSpaceFactory::profileIsCompatible` — у наших пространств это
//     `KoDummyColorProfile`, то есть «неуправляемый» профиль-заглушка Krita);
//   * поиск по `KoColorProfileQuery` через `KoColorProfile::isCompatibleWith`.
// Замка нет: реестр и так зовёт хранилище под своим `QReadWriteLock`, а порт пока
// однопоточный в части создания пространств (создаются один раз при инициализации).
// Загрузка профилей из файлов и icc-профили — Блок 8.
#pragma once

#include <QByteArray>
#include <cmath>
#include <QHash>
#include <QList>
#include <QString>

#include "KoColorProfile.h"
#include "KoColorProfileQuery.h"
#include "KoColorSpaceFactory.h"

class KoColorProfileStorage
{
public:
    KoColorProfileStorage() = default;
    ~KoColorProfileStorage() = default;

    void addProfile(KoColorProfile *profile)
    {
        if (!profile) return;
        m_profiles.append(profile);
    }

    void removeProfile(KoColorProfile *profile)
    {
        m_profiles.removeAll(profile);
        m_uniqueIdCache.clear();
    }

    bool containsProfile(const KoColorProfile *profile)
    {
        return m_profiles.contains(const_cast<KoColorProfile *>(profile));
    }

    void addProfileAlias(const QString &name, const QString &to)
    {
        m_aliases.insert(name, to);
    }

    void removeProfileAlias(const QString &name)
    {
        m_aliases.remove(name);
    }

    QString profileAlias(const QString &name) const
    {
        return m_aliases.value(name, name);
    }

    const KoColorProfile *profileByName(const QString &name) const
    {
        const QString resolved = profileAlias(name);
        for (KoColorProfile *profile : m_profiles) {
            if (profile->name() == resolved) return profile;
        }
        return nullptr;
    }

    const KoColorProfile *profileByUniqueId(const QByteArray &id)
    {
        if (m_uniqueIdCache.isEmpty()) {
            for (KoColorProfile *profile : m_profiles) {
                m_uniqueIdCache.insert(profile->uniqueId(), profile);
            }
        }
        return m_uniqueIdCache.value(id, nullptr);
    }

    QList<const KoColorProfile *> profilesFor(const KoColorSpaceFactory *csf) const
    {
        QList<const KoColorProfile *> result;
        if (!csf) return result;
        for (KoColorProfile *profile : m_profiles) {
            if (csf->profileIsCompatible(profile)) result.append(profile);
        }
        return result;
    }

    /**
     * Профили, подходящие под запрос (цветовые охваты/transfer-функция).
     * Логика повторяет KoColorProfileStorage::profilesFor(query, error) из Krita.
     */
    QList<const KoColorProfile *> profilesFor(const KoColorProfileQuery &query,
                                              double error = 0.0001)
    {
        QList<const KoColorProfile *> result;
        if (!query.isValid()) return result;

        for (KoColorProfile *profile : m_profiles) {
            bool colorantMatch = (!query.rgbColorants.isEmpty() || query.primaries != PRIMARIES_UNSPECIFIED);
            bool colorantTypeMatch = (query.primaries == PRIMARIES_UNSPECIFIED);
            bool transferMatch = (query.transfer == TRC_UNSPECIFIED);
            bool luminanceMatch = true;

            if (query.primaries != PRIMARIES_UNSPECIFIED
                && int(profile->getColorPrimaries()) == query.primaries) {
                colorantTypeMatch = true;
            }
            if (query.transfer != TRC_UNSPECIFIED
                && int(profile->getTransferCharacteristics()) == query.transfer) {
                transferMatch = true;
            }

            if (!query.rgbColorants.isEmpty() && query.primaries == PRIMARIES_UNSPECIFIED) {
                KoColorimetryUtils::xyY wp = profile->getWhitePointxyY();
                if (profile->getColorantsxyY().size() == query.rgbColorants.size()) {
                    QVector<KoColorimetryUtils::xyY> col = profile->getColorantsxyY();
                    if (col.isEmpty()) continue;

                    colorantMatch = (std::fabs(wp.x - query.whitePoint.x) < error)
                                    && (std::fabs(wp.y - query.whitePoint.y) < error);
                    if (!colorantMatch) continue;

                    for (int i = 0; i < col.size(); i++) {
                        colorantMatch = (std::fabs(col[i].x - query.rgbColorants[i].x) < error)
                                        && (std::fabs(col[i].y - query.rgbColorants[i].y) < error);
                        if (!colorantMatch) break;
                    }
                } else if (std::fabs(wp.x - query.whitePoint.x) < error
                           && std::fabs(wp.y - query.whitePoint.y) < error) {
                    colorantMatch = true;
                }
            }

            if (query.transfer == TRC_ITU_R_BT_2100_0_PQ) {
                const qreal requestedHdrReferenceWhite = query.hdrReferenceWhite.value_or(203.0);
                luminanceMatch = (profile->hdrReferenceWhite()
                                  && qFuzzyCompare(*profile->hdrReferenceWhite(), requestedHdrReferenceWhite));
            }

            if (transferMatch && colorantMatch && colorantTypeMatch && luminanceMatch) {
                result.append(profile);
            }
        }
        return result;
    }

private:
    QList<KoColorProfile *> m_profiles;
    QHash<QString, QString> m_aliases;
    QHash<QByteArray, KoColorProfile *> m_uniqueIdCache;
};
