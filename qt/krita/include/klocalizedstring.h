// НАШ файл (не из Krita, и не KDE).
//
// Настоящий KLocalizedString — часть KDE Frameworks (ki18n): переводы, каталоги .mo,
// подстановка %1. В нашем Qt-каркасе KDE-фреймворков нет, а скопированный код Krita
// использует из него ровно две функции — i18n() и i18nc() — в сообщениях об ошибках XML
// (libs/global/kis_dom_utils.cpp). Здесь они возвращают исходный текст и поддерживают
// подстановку %.N через QString::arg(), чтобы диагностика оставалась читаемой.
//
// [Блок 4] Добавлены i18np()/i18ncp() — их использует скопированный
// libs/command/kundo2magicstring.h (тексты отмены с числом: «%1 слоёв»). Множественное
// число выбирается по первому аргументу (1 → единственное, иначе множественное), как в KDE;
// самих правил плюрализации языка у нас нет, потому что нет каталогов переводов.
//
// Ключевое отличие от KDE: переводов нет (интерфейс проекта русскоязычный и свой), но
// сигнатуры совместимы, поэтому upstream-код компилируется без правок.
#pragma once

#include <QString>

#include <initializer_list>
#include <type_traits>

// [Блок 6] Настоящий KLocalizedString (ki18n) — класс отложенного перевода: строка хранится
// вместе с контекстом и аргументами, а переводится в момент toString(). Скопированный
// libs/global/KoID.{h,cpp} использует его как поле имени ресурса (`boost::optional<
// KLocalizedString>` + KisLazyStorage), поэтому здесь нужен именно тип с toString()/isEmpty(),
// а не только свободные i18n(). Переводов у нас нет: строка возвращается как есть.
class KLocalizedString {
public:
    KLocalizedString() = default;
    KLocalizedString(const QString &text) : m_text(text) {}
    KLocalizedString(const char *text) : m_text(QString::fromUtf8(text)) {}

    bool isEmpty() const { return m_text.isEmpty(); }
    QString toString() const { return m_text; }
    QString toString(const QString &arg1) const { return m_text.arg(arg1); }
    QString toString(const QString &arg1, const QString &arg2) const { return m_text.arg(arg1, arg2); }

    /** Цепочка аргументов KDE: subs(arg).subs(arg2) — у нас просто подстановка через arg(). */
    KLocalizedString &subs(const QString &arg) {
        m_text = m_text.arg(arg);
        return *this;
    }

private:
    QString m_text;
};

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

// [Блок 6] ki18n()/ki18nc() — отложенный перевод (аналог KDE): у нас возвращают готовый
// KLocalizedString с исходным текстом. Их требует KoColorModelStandardIds.cpp:
// `KoID("RGBA", ki18n("Red Green Blue Alpha"))`.
inline KLocalizedString ki18n(const char *text) {
    return KLocalizedString(QString::fromUtf8(text));
}

inline KLocalizedString ki18nc(const char *context, const char *text) {
    Q_UNUSED(context);
    return KLocalizedString(QString::fromUtf8(text));
}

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

namespace KLocalizedStringShim {

// Правило KDE: форму выбирает первый аргумент, если он целое число 1.
// if constexpr, а не перегрузки: перегрузки с одинаковыми параметрами различались бы только
// SFINAE и стали бы неоднозначными при вызове.
template <typename T>
inline const char *selectForm(const char *singular, const char *plural, const T &value) {
    if constexpr (std::is_integral_v<T>) {
        return value == 1 ? singular : plural;
    } else {
        Q_UNUSED(value);
        return plural;
    }
}

}  // namespace KLocalizedStringShim

// i18np("один %1", "%1 штук", count) — без контекста.
template <typename A1, typename... Args>
inline QString i18np(const char *singular, const char *plural, const A1 &first, Args... rest) {
    return KLocalizedStringShim::substitute(
        QString::fromUtf8(KLocalizedStringShim::selectForm(singular, plural, first)), first, rest...);
}

// i18ncp("контекст", "один %1", "%1 штук", count, ...) — с контекстом.
template <typename A1, typename... Args>
inline QString i18ncp(const char *context, const char *singular, const char *plural,
                      const A1 &first, Args... rest) {
    Q_UNUSED(context);
    return KLocalizedStringShim::substitute(
        QString::fromUtf8(KLocalizedStringShim::selectForm(singular, plural, first)), first, rest...);
}
