#include "WindowSessionFilter.h"
#include "NativeWindowMessageGuard.h"

#include <QWidget>

#ifdef _WIN32
#include <windows.h>
#endif

WindowSessionFilter::WindowSessionFilter(QObject* parent)
    : QObject(parent), m_targetWindow(qobject_cast<QWidget*>(parent)) {}

bool WindowSessionFilter::nativeEventFilter(const QByteArray& eventType, void* message, qintptr* result) {
    Q_UNUSED(result)
#ifdef _WIN32
    if (eventType != "windows_generic_MSG" && eventType != "windows_dispatcher_MSG") return false;
    if (!message) return false;
    auto* msg = static_cast<MSG*>(message);
    if (!m_targetWindow) return false;
    const WId targetId = m_targetWindow->internalWinId();
    if (!targetId || !vt::isNativeMessageForWindow(reinterpret_cast<quintptr>(msg->hwnd),
                                                    reinterpret_cast<quintptr>(targetId))) return false;
    switch (msg->message) {
        case WM_ENTERSIZEMOVE:
            if (!m_active) {
                m_active = true;
                emit gestureChanged(true);
            }
            break;
        case WM_EXITSIZEMOVE:
            if (m_active) {
                m_active = false;
                emit gestureChanged(false);
            }
            break;
        case WM_SIZE: {
            // Нулевой размер — свёрнутое или ещё не показанное окно: не трогаем буферы.
            const int width = static_cast<int>(LOWORD(msg->lParam));
            const int height = static_cast<int>(HIWORD(msg->lParam));
            if (width > 0 && height > 0) emit clientResized(width, height);
            break;
        }
        default:
            break;
    }
#else
    Q_UNUSED(eventType)
    Q_UNUSED(message)
#endif
    return false;  // не глотаем сообщение: Qt и Win32 должны увидеть его сами
}
