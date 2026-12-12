#pragma once

#include <QMainWindow>

class CanvasHostWidget;
class CommandBus;
class WindowSessionFilter;

/**
 * Главное окно Qt-порта (Блок 1).
 *
 * Задача блока — каркас окна и хоста без лагов при ресайзе/перетаскивании, а не весь
 * редактор: документ, слои и рендер подключаются в Блоках 2–3. Здесь же живёт шина
 * команд, чтобы «Отменить»/«Повторить» не зависели от того, готов ли уже холст.
 */
class MainWindow : public QMainWindow {
    Q_OBJECT

public:
    explicit MainWindow(QWidget* parent = nullptr);

protected:
    void closeEvent(QCloseEvent* event) override;

private:
    void buildMenus();
    void buildStatusBar();

    CanvasHostWidget* m_canvas = nullptr;
    CommandBus* m_commands = nullptr;
    WindowSessionFilter* m_sessionFilter = nullptr;
};
