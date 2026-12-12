#include "MainWindow.h"

#include "CanvasHostWidget.h"
#include "CommandBus.h"
#include "WindowSessionFilter.h"

#include <QAction>
#include <QApplication>
#include <QCloseEvent>
#include <QLabel>
#include <QMenuBar>
#include <QStatusBar>

MainWindow::MainWindow(QWidget* parent) : QMainWindow(parent) {
    setWindowTitle(QStringLiteral("VibeToon (Qt-порт) — каркас Блока 1"));
    resize(1280, 820);

    m_commands = new CommandBus(this);
    m_canvas = new CanvasHostWidget(this);
    setCentralWidget(m_canvas);

    // Жест перемещения/ресайза приходит из Win32-сообщений (WM_ENTERSIZEMOVE/..): так же,
    // как это делает GLFW. Фильтр ставится на приложение и не глотает сообщения.
    m_sessionFilter = new WindowSessionFilter(this);
    QApplication::instance()->installNativeEventFilter(m_sessionFilter);
    connect(m_sessionFilter, &WindowSessionFilter::gestureChanged, m_canvas, &CanvasHostWidget::onGestureChanged);
    connect(m_sessionFilter, &WindowSessionFilter::clientResized, m_canvas, &CanvasHostWidget::onClientResized);

    // Историю правок подключает Блок 2. До этого команда «отменить» не теряется, а
    // откладывается — то самое «превью ещё не создано», но без отказа пользователю.
    connect(m_commands, &CommandBus::commandDeferred, this, [this](const QString& name) {
        statusBar()->showMessage(QStringLiteral("Команда «%1» отложена: документ ещё создаётся").arg(name), 4000);
    });
    connect(m_commands, &CommandBus::deferredCommandRan, this, [this](const QString& name) {
        statusBar()->showMessage(QStringLiteral("Отложенная команда «%1» выполнена").arg(name), 3000);
    });

    buildMenus();
    buildStatusBar();
}

void MainWindow::buildMenus() {
    auto* edit = menuBar()->addMenu(QStringLiteral("Правка"));
    auto* undo = edit->addAction(QStringLiteral("Отменить"));
    undo->setShortcut(QKeySequence::Undo);
    connect(undo, &QAction::triggered, this, [this] { m_commands->trigger(QStringLiteral("undo")); });

    auto* redo = edit->addAction(QStringLiteral("Повторить"));
    redo->setShortcuts({QKeySequence(QStringLiteral("Ctrl+Shift+Z")), QKeySequence(QStringLiteral("Ctrl+Y"))});
    connect(redo, &QAction::triggered, this, [this] { m_commands->trigger(QStringLiteral("redo")); });

    auto* view = menuBar()->addMenu(QStringLiteral("Вид"));
    view->addAction(QStringLiteral("Сбросить вид"), this, [this] { m_commands->trigger(QStringLiteral("view.reset")); });
}

void MainWindow::buildStatusBar() {
    auto* hint = new QLabel(QStringLiteral("Блок 1: окно и хост каркаса; документ и рендер — в Блоках 2–3"), this);
    statusBar()->addWidget(hint);
    connect(m_canvas, &CanvasHostWidget::gestureChanged, this, [this](bool active) {
        m_canvas->setStatusText(active ? QStringLiteral("жест: только последний кадр")
                                       : QStringLiteral("жест закончился: полный кадр"));
    });
    connect(m_canvas, &CanvasHostWidget::settledSizeChanged, this, [this](int width, int height) {
        statusBar()->showMessage(QStringLiteral("Размер устоялся: %1x%2 — можно пересоздавать буферы").arg(width).arg(height), 2500);
    });
}

void MainWindow::closeEvent(QCloseEvent* event) {
    if (m_sessionFilter) QApplication::instance()->removeNativeEventFilter(m_sessionFilter);
    QMainWindow::closeEvent(event);
}
