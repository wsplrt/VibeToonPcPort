/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 9, наш файл] ICC-профили из файлов — см. vt_icc_profile.h.
 */
#include "vt_icc_profile.h"

#include "KoColorProfile.h"
#include "KoColorSpaceRegistry.h"
#include "colorprofiles/KoDummyColorProfile.h"

#include <QCryptographicHash>
#include <QFile>
#include <QFileInfo>
#include <QMutex>
#include <QMutexLocker>

#ifdef VT_HAVE_LCMS2
#include <lcms2.h>
#endif

namespace {

QMutex g_counterLock;
int g_loadedProfiles = 0;

void setError(QString* error, const QString& text)
{
    if (error) *error = text;
}

} // namespace

namespace vt {

IccFileProfile::IccFileProfile(const QByteArray& data, const QString& name, const QString& fileName)
    : m_data(data)
{
    // KoColorProfile::setName() — то, по чему реестр ищет профиль (profileByName).
    setName(name);
    setFileName(fileName);

    m_uniqueId = QCryptographicHash::hash(m_data, QCryptographicHash::Md5);

#ifdef VT_HAVE_LCMS2
    if (cmsHPROFILE handle = cmsOpenProfileFromMem(m_data.constData(), cmsUInt32Number(m_data.size()))) {
        char description[256] = {0};
        cmsGetProfileInfoASCII(handle, cmsInfoDescription, "en", "US", description, sizeof(description));
        m_description = QString::fromLatin1(description);
        cmsCloseProfile(handle);
    }
#endif
}

IccFileProfile::~IccFileProfile() = default;

KoColorProfile* IccFileProfile::clone() const
{
    return new IccFileProfile(m_data, name(), fileName());
}

bool IccFileProfile::valid() const
{
    // Профиль считается валидным, если он не пуст и (при сборке с lcms2) открывается.
#ifdef VT_HAVE_LCMS2
    if (m_data.isEmpty()) return false;
    cmsHPROFILE handle = cmsOpenProfileFromMem(m_data.constData(), cmsUInt32Number(m_data.size()));
    if (!handle) return false;
    cmsCloseProfile(handle);
    return true;
#else
    return !m_data.isEmpty();
#endif
}

float IccFileProfile::version() const
{
    // Версия ICC из заголовка (байт 8 — major, 9 — minor/bugfix в BCD).
    if (m_data.size() < 10) return 0.0f;
    const int major = quint8(m_data.at(8));
    const int minor = quint8(m_data.at(9)) >> 4;
    return float(major) + float(minor) / 10.0f;
}

QByteArray IccFileProfile::rawData() const
{
    return m_data;
}

QByteArray IccFileProfile::uniqueId() const
{
    return m_uniqueId;
}

QString IccFileProfile::description() const
{
    return m_description;
}

const QByteArray& IccFileProfile::data() const
{
    return m_data;
}

bool iccFileProfilesAvailable()
{
#ifdef VT_HAVE_LCMS2
    return true;
#else
    return false;
#endif
}

KoColorProfile* loadIccProfileData(const QByteArray& data, const QString& nameHint, QString* error)
{
    if (data.isEmpty()) {
        setError(error, QStringLiteral("пустой файл профиля"));
        return nullptr;
    }
    // Минимальный размер ICC-профиля — 128 байт заголовка.
    if (data.size() < 128) {
        setError(error, QStringLiteral("файл короче заголовка ICC (128 байт): %1 байт").arg(data.size()));
        return nullptr;
    }

#ifdef VT_HAVE_LCMS2
    cmsHPROFILE handle = cmsOpenProfileFromMem(data.constData(), cmsUInt32Number(data.size()));
    if (!handle) {
        setError(error, QStringLiteral("lcms2 не смог открыть профиль (не ICC или повреждён)"));
        return nullptr;
    }
    char description[256] = {0};
    cmsGetProfileInfoASCII(handle, cmsInfoDescription, "en", "US", description, sizeof(description));
    cmsCloseProfile(handle);

    const QString iccDescription = QString::fromLatin1(description);
#else
    // Без lcms2 профиль не проверить: принимаем только по имени.
    const QString iccDescription;
#endif

    // Имя: сначала описание из самого ICC, затем подсказка (например, имя файла).
    QString name = iccDescription;
    if (name.isEmpty()) name = nameHint;
    if (name.isEmpty()) name = QStringLiteral("ICC-профиль");

    auto* profile = new IccFileProfile(data, name, QString());

    {
        QMutexLocker locker(&g_counterLock);
        ++g_loadedProfiles;
    }

    if (error) error->clear();
    return profile;
}

KoColorProfile* loadIccProfileFile(const QString& path, QString* error)
{
    if (path.isEmpty()) {
        setError(error, QStringLiteral("пустой путь к профилю"));
        return nullptr;
    }

    QFile file(path);
    if (!file.exists()) {
        setError(error, QStringLiteral("файл профиля не найден: %1").arg(path));
        return nullptr;
    }
    if (!file.open(QIODevice::ReadOnly)) {
        setError(error, QStringLiteral("не удалось открыть файл профиля: %1").arg(path));
        return nullptr;
    }

    const QByteArray data = file.readAll();
    file.close();

    // Если в ICC нет описания, имя берём из имени файла (без пути).
    // setName() в KoColorProfile защищён, поэтому имя задаётся только при создании.
    KoColorProfile* profile = loadIccProfileData(data, QFileInfo(path).completeBaseName(), error);
    if (!profile) return nullptr;

    profile->setFileName(path);
    return profile;
}

const KoColorProfile* registerIccProfileFile(const QString& path, QString* error)
{
    KoColorProfile* profile = loadIccProfileFile(path, error);
    if (!profile) return nullptr;

    KoColorSpaceRegistry* registry = KoColorSpaceRegistry::instance();
    const QString name = profile->name();

    // Реестр забирает владение профилем (KoColorProfileStorage удаляет профили).
    registry->addProfile(profile);

    return registry->profileByName(name);
}

int loadedIccProfileCount()
{
    QMutexLocker locker(&g_counterLock);
    return g_loadedProfiles;
}

} // namespace vt
