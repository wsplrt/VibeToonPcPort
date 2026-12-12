// НАШ файл (не из Krita) — минимальная замена libs/global/kis_assert.cpp.
//
// В Krita те же три функции реализованы через QMessageBox, QApplication и
// KLocalizedString (libs/global/kis_assert.cpp). Эти зависимости тянут Gui и локализацию
// KDE, которых в Блоке 1 нет, а без определений не слинкуется KisStrokeSpeedMeasurer
// (он использует KIS_SAFE_ASSERT_RECOVER_RETURN_VALUE).
//
// Поведение: recoverable-срабатывание пишем в лог и продолжаем (как Krita в релизе),
// exception-вариант бросает std::runtime_error — молча продолжать после такого нельзя.
#include "kis_assert.h"

#include <QDebug>

#include <sstream>
#include <stdexcept>
#include <string>

namespace {

std::string compose(const char* kind, const char* assertion, const char* where, const char* file, int line) {
    std::ostringstream out;
    out << "krita assert (" << kind << "): " << (assertion ? assertion : "?");
    if (where && *where) out << " (" << where << ")";
    out << " at " << (file ? file : "?") << ':' << line;
    return out.str();
}

}  // namespace

void kis_assert_recoverable(const char* assertion, const char* file, int line) {
    qWarning("%s", compose("recoverable", assertion, nullptr, file, line).c_str());
}

// "safe" вариант Krita отличает от обычного тем, что не уходит в отладочный диалог
// (его используют в коде, где срабатывание возможно на данных пользователя, а не из-за
// ошибки программиста). Логируем и продолжаем.
void kis_safe_assert_recoverable(const char* assertion, const char* file, int line) {
    qWarning("%s", compose("safe-recoverable", assertion, nullptr, file, line).c_str());
}

void kis_assert_exception(const char* assertion, const char* file, int line) {
    throw std::runtime_error(compose("exception", assertion, nullptr, file, line));
}

void kis_assert_x_exception(const char* assertion, const char* where, const char* what, const char* file, int line) {
    Q_UNUSED(what);
    throw std::runtime_error(compose("exception", assertion, where, file, line));
}
