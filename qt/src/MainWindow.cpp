#include "MainWindow.h"

#include "CanvasHostWidget.h"
#include "CommandBus.h"
#include "WindowSessionFilter.h"

#include <QAction>
#include <QApplication>
#include <QCloseEvent>
#include <QKeyEvent>
#include <QLabel>
#include <QLineEdit>
#include <QMenuBar>
#include <QStatusBar>
#include <QTextEdit>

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

    // Профиль горячих клавиш общий с Compose-версией (`~/.vibetoon/shortcuts.json`):
    // оболочки должны понимать один и тот же JSON, иначе перенастройка «теряется» при смене окна.
    const QString profilePath = vt::ShortcutMap::defaultProfilePath();
    const int applied = m_shortcuts.load(profilePath);
    statusBar()->showMessage(
        QStringLiteral("Горячие клавиши: %1; применено привязок %2").arg(m_shortcuts.summary()).arg(applied), 6000);

    buildMenus();
    buildStatusBar();
}

bool MainWindow::runAction(const QString& id) {
    // Пока это каркас: часть действий уходит в шину команд, остальные честно не выполняются
    // (и об этом сообщается в строке состояния), а не «молча ничего не делают».
    if (id == QLatin1String("UNDO")) { m_commands->trigger(QStringLiteral("undo")); return true; }
    if (id == QLatin1String("REDO")) { m_commands->trigger(QStringLiteral("redo")); return true; }
    if (id == QLatin1String("RESET_VIEW")) { m_commands->trigger(QStringLiteral("view.reset")); return true; }
    if (id.startsWith(QLatin1String("TOOL_"))) {
        m_commands->trigger(QStringLiteral("tool.") + id.mid(5).toLower());
        return true;
    }
    statusBar()->showMessage(QStringLiteral("Действие «%1» ещё не подключено в Qt-оболочке").arg(id), 3000);
    return false;
}

void MainWindow::keyPressEvent(QKeyEvent* event) {
    // Удержание клавиши не должно повторять действие (кисть бы «дрожала», а зум улетал).
    if (event->isAutoRepeat()) {
        QMainWindow::keyPressEvent(event);
        return;
    }
    const int vk = vt::qtKeyToVk(event->key());
    if (vk == 0) {
        QMainWindow::keyPressEvent(event);
        return;
    }
    vt::KeyChord chord;
    chord.key = vk;
    chord.ctrl = event->modifiers().testFlag(Qt::ControlModifier);
    chord.shift = event->modifiers().testFlag(Qt::ShiftModifier);
    chord.alt = event->modifiers().testFlag(Qt::AltModifier);

    // Ввод текста и модальные диалоги отсекают буквенные хоткеи — так же, как в Compose-версии.
    QWidget* focus = QApplication::focusWidget();
    const bool inTextField = qobject_cast<QLineEdit*>(focus) != nullptr || qobject_cast<QTextEdit*>(focus) != nullptr;
    const bool popupOpen = QApplication::activeModalWidget() != nullptr;
    const QString action = m_shortcuts.actionFor(chord, inTextField, popupOpen, /*timelineActive=*/true);
    if (action.isEmpty()) {
        QMainWindow::keyPressEvent(event);
        return;
    }
    if (!runAction(action)) {
        qInfo("keys: %s → %s нажат, но не выполнен", qUtf8Printable(chord.token()), qUtf8Printable(action));
    }
    event->accept();
}

void MainWindow::buildMenus() {
    // ВАЖНО: пункты меню намеренно не получают `setShortcut`.
    // Горячие клавиши разбирает только реестр (ShortcutMap), иначе Ctrl+Z срабатывал бы
    // мимо профиля: переназначенная комбинация продолжала бы работать по старой схеме,
    // а одна и та же клавиша могла бы выполнить действие дважды.
    auto* edit = menuBar()->addMenu(QStringLiteral("Правка"));
    auto* undo = edit->addAction(QStringLiteral("Отменить"));
    connect(undo, &QAction::triggered, this, [this] { m_commands->trigger(QStringLiteral("undo")); });

    auto* redo = edit->addAction(QStringLiteral("Повторить"));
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
