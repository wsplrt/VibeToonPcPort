// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <QAbstractNativeEventFilter>
#include <QObject>
#include <QPointer>

class QWidget;

/**
 * Жест перемещения/ресайза окна на уровне Win32-сообщений.
 *
 * Windows во время перетаскивания/ресайза крутит модальный цикл (`WM_ENTERSIZEMOVE` ..
 * `WM_EXITSIZEMOVE`), и обычный цикл рендера перестаёт получать кадры — именно из-за этого
 * окно «лагало». Паттерн взят из GLFW (`src/win32_window.c`) и Dear ImGui (#3672):
 *   * на входе в жест переключаемся на «лёгкий» режим — только повторный вывод последнего
 *     кадра, без пересборки композита и без `ResizeBuffers`;
 *   * на выходе — один полный кадр с новым размером;
 *   * `WM_SIZE` с нулевыми размерами (свёрнутое окно) игнорируется.
 */
class WindowSessionFilter : public QObject, public QAbstractNativeEventFilter {
    Q_OBJECT

public:
    explicit WindowSessionFilter(QObject* parent = nullptr);

    bool nativeEventFilter(const QByteArray& eventType, void* message, qintptr* result) override;

signals:
    /** true — начался жест перемещения/ресайза, false — закончился. */
    void gestureChanged(bool active);

    /** Новый клиентский размер во время жеста (в пикселях, уже без нулей). */
    void clientResized(int width, int height);

private:
    QPointer<QWidget> m_targetWindow;
    bool m_active = false;
};
