// SPDX-FileCopyrightText: 2026 VibeToon
// SPDX-License-Identifier: GPL-3.0-or-later
#include <QApplication>
#include <QIcon>
#include <QStringList>

#include <cstdlib>
#include <iostream>

int main(int argc, char** argv) {
    QApplication app(argc, argv);
    const QStringList keys{
        QStringLiteral("arrow-back-up"), QStringLiteral("arrow-forward-up"),
        QStringLiteral("brush"), QStringLiteral("device-floppy"), QStringLiteral("eraser"),
        QStringLiteral("eye-off"), QStringLiteral("eye"), QStringLiteral("eyedropper"),
        QStringLiteral("focus-2"), QStringLiteral("marker"), QStringLiteral("player-pause"),
        QStringLiteral("player-play"), QStringLiteral("rotate-ccw"), QStringLiteral("rotate-cw"),
        QStringLiteral("stack-2")};
    for (const auto& key : keys) {
        const QIcon icon(QStringLiteral(":/tabler/") + key + QStringLiteral(".svg"));
        if (icon.isNull() || icon.pixmap(24, 24).isNull()) {
            std::cerr << "QIcon failed to load Compose vector resource: " << key.toStdString() << '\n';
            return EXIT_FAILURE;
        }
    }
    const QIcon windowIcon(QStringLiteral(":/icons/vibetoon_icon.png"));
    if (windowIcon.isNull() || windowIcon.pixmap(48, 48).isNull()) {
        std::cerr << "QIcon failed to load the application icon\n";
        return EXIT_FAILURE;
    }
    return EXIT_SUCCESS;
}
