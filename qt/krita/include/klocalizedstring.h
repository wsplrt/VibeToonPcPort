// НАШ файл (не из Krita, и не KDE).
//
// Настоящий KLocalizedString — часть KDE Frameworks (ki18n): переводы, каталоги .mo,
// подстановка %1. В нашем Qt-каркасе KDE-фреймворков нет, а скопированный код Krita
// использует из него ровно две функции — i18n() и i18nc() — в сообщениях об ошибках XML
// (libs/global/kis_dom_utils.cpp). Здесь они возвращают исходный текст и поддерживают
// подстановку %.N через QString::arg(), чтобы диагностика оставалась читаемой.
//
// Ключевое отличие от KDE: переводов нет (интерфейс проекта русскоязычный и свой), но
// сигнатуры совместимы, поэтому upstream-код компилируется без правок.
#pragma once

#include <QString>

#include <initializer_list>

inline QString i18n(const char *text) {
    return QString::fromUtf8(text);
}

inline QString i18nc(const char *context, const char *text) {
    Q_UNUSED(context);
    return QString::fromUtf8(text);
}

namespace KLocalizedStringShim {

// Подстановка аргументов: в KDE это делает KLocalizedString, у нас — QString::arg().
template <typename... Args>
inline QString substitute(const QString &text, Args... args) {
    QString result = text;
    (void)std::initializer_list<int>{0, ((void)(result = result.arg(args)), 0)...};
    return result;
}

}  // namespace KLocalizedStringShim

// i18n("текст %1", value) — как в KDE: текст + аргументы подставляются в %.N.
template <typename T, typename... Args>
inline QString i18n(const char *text, T first, Args... rest) {
    return KLocalizedStringShim::substitute(QString::fromUtf8(text), first, rest...);
}

template <typename T, typename... Args>
inline QString i18nc(const char *context, const char *text, T first, Args... rest) {
    Q_UNUSED(context);
    return KLocalizedStringShim::substitute(QString::fromUtf8(text), first, rest...);
}
