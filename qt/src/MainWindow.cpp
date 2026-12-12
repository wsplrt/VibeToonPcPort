#include "MainWindow.h"

#include "BrushSettingsPanel.h"
#include "CanvasHostWidget.h"
#include "CommandBus.h"
#include "WindowSessionFilter.h"

#include <QAction>
#include <QApplication>
#include <QCloseEvent>
#include <QFocusEvent>
#include <QKeyEvent>
#include <QLabel>
#include <QMouseEvent>
#include <QLineEdit>
#include <QMenuBar>
#include <QStatusBar>
#include <QTextEdit>
#include <QVBoxLayout>

MainWindow::MainWindow(QWidget* parent) : QMainWindow(parent) {
    setWindowTitle(QStringLiteral("VibeToon (Qt-порт) — Блоки 1–4: холст, движок оттисков, настройки кисти, очередь штрихов"));
    resize(1280, 820);

    m_commands = new CommandBus(this);
    m_canvas = new CanvasHostWidget(this);
    m_brushPanel = new vt::BrushSettingsPanel(this);

    // Панель кисти над холстом: настройки сразу уходят в движок оттисков (Блок 3).
    auto* central = new QWidget(this);
    auto* centralLayout = new QVBoxLayout(central);
    centralLayout->setContentsMargins(0, 0, 0, 0);
    centralLayout->setSpacing(0);
    centralLayout->addWidget(m_brushPanel);
    centralLayout->addWidget(m_canvas, 1);
    setCentralWidget(central);

    m_canvas->setBrushPreset(m_brushPanel->preset());
    connect(m_brushPanel, &vt::BrushSettingsPanel::presetChanged, m_canvas, &CanvasHostWidget::setBrushPreset);
    connect(m_brushPanel, &vt::BrushSettingsPanel::statusMessage, this, [this](const QString& message) {
        statusBar()->showMessage(message, 4000);
    });

    m_canvas->installEventFilter(this);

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

    // Матчер ввода (образец — KisShortcutMatcher из Krita): сам решает, когда событие
    // превращается в действие, а когда — в долгий жест. Окно только исполняет команды.
    m_matcher.onAction = [this](const QString& id) { runAction(id); };
    m_matcher.onStrokeStart = [this](const QString& id) {
        statusBar()->showMessage(QStringLiteral("Жест: %1").arg(id), 0);
    };
    m_matcher.onStrokeEnd = [this](const QString& id) {
        statusBar()->showMessage(QStringLiteral("Жест завершён: %1").arg(id), 1500);
    };
    // Space + ЛКМ — панорама холста: тот же жест, что описан в схеме управления Compose-версии.
    vt::StrokeShortcut pan;
    pan.id = QStringLiteral("canvas.pan");
    pan.vk = 32;  // VK_SPACE
    pan.button = Qt::LeftButton;
    pan.priority = 10;
    m_matcher.addStrokeShortcut(pan);
    // Фокус нужен окну для клавиатуры: без него keyPressEvent не приходит.
    setFocusPolicy(Qt::StrongFocus);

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

bool MainWindow::textInputActive() const {
    QWidget* focus = QApplication::focusWidget();
    return qobject_cast<QLineEdit*>(focus) != nullptr || qobject_cast<QTextEdit*>(focus) != nullptr;
}

void MainWindow::keyPressEvent(QKeyEvent* event) {
    // Блок 4: Esc отменяет открытый штрих, даже если фокус ушёл с холста (панель кисти).
    // Сам холст обрабатывает Esc у себя — здесь страховка для остальных виджетов окна.
    if (event->key() == Qt::Key_Escape && m_canvas && m_canvas->cancelCurrentStroke()) {
        statusBar()->showMessage(QStringLiteral("Штрих отменён: оттиски этого штриха сняты"), 2500);
        event->accept();
        return;
    }
    const int vk = vt::qtKeyToVk(event->key());
    if (vk == 0) {
        QMainWindow::keyPressEvent(event);
        return;
    }
    // Состояние ввода сообщаем матчеру на каждом событии: фокус может смениться без
    // нашего участия (клик в поле, закрытие диалога), и тогда буквенные действия молчат.
    m_matcher.setTextInputActive(textInputActive());
    // Модификаторы в событии — независимая проверка: если наше состояние разошлось с тем,
    // что реально зажато (потерянное отпускание на Windows), состояние чинится опросом.
    if (!m_matcher.modifiersInSync(event->modifiers())) {
        qInfo("keys: рассинхрон модификаторов, состояние восстановлено по событию");
        m_matcher.reinitializeModifiers(event->modifiers());
    }
    const bool consumed = m_matcher.keyPressed(vk, event->isAutoRepeat());
    if (!consumed) {
        QMainWindow::keyPressEvent(event);
        return;
    }
    event->accept();
}

void MainWindow::keyReleaseEvent(QKeyEvent* event) {
    const int vk = vt::qtKeyToVk(event->key());
    if (vk != 0 && m_matcher.keyReleased(vk)) {
        event->accept();
        return;
    }
    QMainWindow::keyReleaseEvent(event);
}

void MainWindow::mousePressEvent(QMouseEvent* event) {
    if (m_matcher.buttonPressed(event->button())) {
        event->accept();
        return;
    }
    QMainWindow::mousePressEvent(event);
}

void MainWindow::mouseReleaseEvent(QMouseEvent* event) {
    if (m_matcher.buttonReleased(event->button())) {
        event->accept();
        return;
    }
    QMainWindow::mouseReleaseEvent(event);
}

bool MainWindow::eventFilter(QObject* watched, QEvent* event) {
    // Холст — отдельный виджет: мышиные события до окна не доходят, поэтому жест
    // (Space+ЛКМ = панорама) слушаем на самом холсте. Клавиши по-прежнему идут через окно.
    if (watched == m_canvas) {
        if (event->type() == QEvent::MouseButtonPress) {
            if (m_matcher.buttonPressed(static_cast<QMouseEvent*>(event)->button())) return true;
        } else if (event->type() == QEvent::MouseButtonRelease) {
            if (m_matcher.buttonReleased(static_cast<QMouseEvent*>(event)->button())) return true;
        }
    }
    return QMainWindow::eventFilter(watched, event);
}

void MainWindow::focusOutEvent(QFocusEvent* event) {
    // Krita (KisShortcutMatcher::lostFocusEvent): потеря фокуса завершает долгое действие
    // и очищает состояние, иначе штрих «висит» на отпускании, которое уже не придёт.
    m_matcher.lostFocus();
    QMainWindow::focusOutEvent(event);
}

void MainWindow::focusInEvent(QFocusEvent* event) {
    m_matcher.reinitialize();
    QMainWindow::focusInEvent(event);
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

    // Блок 4: отмена штриха — операция очереди штрихов, а не стека undo (тот появится
    // вместе с документом). Поэтому она отдельным пунктом, а не вместо «Отменить».
    auto* cancelStroke = edit->addAction(QStringLiteral("Отменить текущий штрих"));
    connect(cancelStroke, &QAction::triggered, this, [this] {
        const bool cancelled = m_canvas && m_canvas->cancelCurrentStroke();
        statusBar()->showMessage(cancelled ? QStringLiteral("Штрих отменён: оттиски этого штриха сняты")
                                           : QStringLiteral("Отменять нечего: открытого штриха нет"),
                                 2500);
    });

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
