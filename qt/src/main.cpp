#include "MainWindow.h"

#include <QApplication>
#include <QLocale>

int main(int argc, char** argv) {
    // Qt6 работает с текстом в UTF-16 внутри и в UTF-8 в интерфейсе/логах: кодировка
    // системы (CP1251/CP866) больше не влияет на имена слоёв PSD — в Kotlin-версии
    // именно из-за неё в логе появлялись «?Обычный слой» и «╨╕╨╖ ╨║╤Н╤И╨░».
    QLocale::setDefault(QLocale(QLocale::Russian, QLocale::Russia));

    QApplication app(argc, argv);
    QApplication::setApplicationName(QStringLiteral("VibeToon"));
    QApplication::setApplicationDisplayName(QStringLiteral("VibeToon"));
    QApplication::setOrganizationName(QStringLiteral("VibeToon"));

    MainWindow window;
    window.show();
    return app.exec();
}
