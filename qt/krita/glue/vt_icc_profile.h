/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 9, наш файл] Загрузка ICC-профилей из файлов для порта.
 *
 *  В Krita это делает плагин `plugins/color/lcms2engine` (`KoIccColorProfile`,
 *  `KoIccColorSpaceEngine::addProfile`). Каталог плагина в снимке KDE/krita@3e209ff6
 *  содержит только CMakeLists.txt — исходников нет. Поэтому чтение профиля написано
 *  заново на lcms2 (MIT, через цель `vt-lcms`), но поверх настоящих классов Krita:
 *  `KoColorProfile` / `KoDummyColorProfile` (LGPL-2.1-or-later) и реестра профилей
 *  `KoColorProfileStorage` (GPL-2.0-or-later, скопирован в этом блоке).
 *
 *  Что даёт порту: профиль из файла `.icc/.icm` становится обычным `KoColorProfile`,
 *  регистрируется в `KoColorSpaceRegistry` (реестр забирает владение) и может быть
 *  передан в `rgb8(profile)` / `rgb16(profile)` — то есть у холста появляется
 *  управляемый цвет вместо «unmanaged» профиля-заглушки.
 *
 *  Отклонение от upstream: `uniqueId()` считаем как MD5 от байтов профиля, а не через
 *  `cmsGetProfileInfo(cmsInfoProfileID)`/`cmsMD5computeID`: ID в ICC-заголовке есть не у
 *  всех профилей, а MD5 от данных детерминирован и одинаков для одинаковых файлов.
 */
#ifndef VT_ICC_PROFILE_H
#define VT_ICC_PROFILE_H

#include <QByteArray>
#include <QString>

#include <memory>

// Базовый класс профиля-заглушки Krita (LGPL-2.1-or-later): цветовые запросы остаются
// заглушечными, как у неуправляемого профиля, а данные ICC добавляет наш наследник.
#include "colorprofiles/KoDummyColorProfile.h"

namespace vt {

/**
 * ICC-профиль, прочитанный из файла или из памяти.
 *
 * Наследник `KoDummyColorProfile`: все «цветовые» запросы (colorants, TRC, suitability)
 * остаются заглушечными, как у неуправляемого профиля Krita, а реальными становятся
 * `valid()`, `name()`, `rawData()` и `uniqueId()`. Этого достаточно, чтобы реестр
 * зарегистрировал профиль и связал его с цветовым пространством.
 */
class IccFileProfile : public KoDummyColorProfile
{
public:
    IccFileProfile(const QByteArray& data, const QString& name, const QString& fileName);
    ~IccFileProfile() override;

    KoColorProfile* clone() const override;
    bool valid() const override;
    float version() const override;
    QByteArray rawData() const override;
    QByteArray uniqueId() const override;

    /** Описание профиля из ICC (`cmsInfoDescription`), может быть пустым. */
    QString description() const;

    /** Байты профиля (то, что лежало в файле). */
    const QByteArray& data() const;

private:
    QByteArray m_data;
    QString m_description;
    QByteArray m_uniqueId;
};

/// Собран ли порт с lcms2 (без него загрузка профилей недоступна).
bool iccFileProfilesAvailable();

/**
 * Прочитать ICC-профиль из байтов.
 * @param data    содержимое файла профиля
 * @param nameHint имя профиля; если пусто, берётся описание из ICC
 * @param error   текст ошибки (если вернули nullptr)
 * @return новый профиль (владеет вызывающий) или nullptr
 */
KoColorProfile* loadIccProfileData(const QByteArray& data,
                                   const QString& nameHint = QString(),
                                   QString* error = nullptr);

/**
 * Прочитать ICC-профиль из файла (`.icc`, `.icm`).
 * @return новый профиль (владеет вызывающий) или nullptr
 */
KoColorProfile* loadIccProfileFile(const QString& path, QString* error = nullptr);

/**
 * Прочитать профиль из файла и зарегистрировать его в реестре Krita.
 * Владение переходит реестру (`KoColorSpaceRegistry::addProfile`).
 * @return зарегистрированный профиль или nullptr
 */
const KoColorProfile* registerIccProfileFile(const QString& path, QString* error = nullptr);

/// Сколько профилей из файлов загружено за время работы (для тестов и строки состояния).
int loadedIccProfileCount();

} // namespace vt

#endif // VT_ICC_PROFILE_H
