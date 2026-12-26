#include "desktop/ConsoleEncoding.h"

#ifdef _WIN32
#include <windows.h>
#endif

namespace vt::desktop {

unsigned int consoleOutputCodePage() {
#ifdef _WIN32
    return static_cast<unsigned int>(::GetConsoleOutputCP());
#else
    return 0;
#endif
}

bool ensureUtf8ConsoleOutput() {
#ifdef _WIN32
    const UINT current = ::GetConsoleOutputCP();
    // 0 — консоли нет (stdout/stderr перенаправлены в файл/пайп): переключать нечего,
    // UTF-8 уже «правильная» кодировка для файла.
    if (current == 0) return true;
    if (current == CP_UTF8) return true;
    return ::SetConsoleOutputCP(CP_UTF8) != FALSE;
#else
    return true;
#endif
}

}  // namespace vt::desktop
