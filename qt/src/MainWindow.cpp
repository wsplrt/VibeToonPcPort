#include "MainWindow.h"

#include "BrushSettingsPanel.h"
#include "CanvasHostWidget.h"
#include "CommandBus.h"
#include "WindowSessionFilter.h"

#include <QAction>
#include <QApplication>
#include <QDockWidget>
#include <QFrame>
#include <QGridLayout>
#include <QScrollArea>
#include <QSignalBlocker>
#include <QTreeWidget>
#include <QTreeWidgetItem>

#include <cmath>
#include <iterator>
#include <QCheckBox>
#include <QCloseEvent>
#include <QColorDialog>
#include <QComboBox>
#include <QCursor>
#include <QEvent>
#include <QFocusEvent>
#include <QKeyEvent>
#include <QLabel>
#include <QLineEdit>
#include <QHBoxLayout>
#include <QIcon>
#include <QMenu>
#include <QMenuBar>
#include <QMouseEvent>
#include <QPixmap>
#include <QSpinBox>
#include <QSlider>
#include <QStatusBar>
#include <QTabletEvent>
#include <QToolButton>
#include <QTimer>
#include <QShortcut>
#include <QTextEdit>
#include <QTouchEvent>
#include <QVBoxLayout>
#include <QWheelEvent>

MainWindow::MainWindow(QWidget* parent) : QMainWindow(parent) {
    setWindowTitle(QStringLiteral("VibeToon Studio — Qt"));
    resize(1360, 900);
    setDockNestingEnabled(true);
    setStyleSheet(QStringLiteral(
        "QMainWindow,QDockWidget,QWidget { background:#1e1e24; color:#e6e6ec; }"
        "QDockWidget::title { background:#292a33; padding:7px 10px; font-weight:600; }"
        "QToolButton,QPushButton { background:#30313b; border:1px solid #41434f; border-radius:4px; padding:5px 8px; }"
        "QToolButton:hover,QPushButton:hover { background:#3b3d49; }"
        "QToolButton:checked { background:#4c7187; border-color:#73b8d4; }"
        "QTreeWidget,QListWidget,QSlider { background:#22232a; alternate-background-color:#292a32; }"
        "QHeaderView::section { background:#292a33; padding:5px; border:0; }"
        "QStatusBar { background:#25262e; color:#b8bbc5; }"
        "QMenuBar { background:#25262e; } QMenuBar::item:selected { background:#3a3b46; }"
    ));

    m_commands = new CommandBus(this);
    m_canvas = new CanvasHostWidget(this);
    m_commands->registerHandler(QStringLiteral("undo"), [this] { return m_canvas && m_canvas->undoLastStroke(); });
    m_commands->registerHandler(QStringLiteral("redo"), [this] { return m_canvas && m_canvas->redoStroke(); });
    setCentralWidget(m_canvas);
    m_brushPanel = new vt::BrushSettingsPanel(this);
    connect(m_brushPanel, &vt::BrushSettingsPanel::presetChanged, m_canvas, &CanvasHostWidget::setBrushPreset);
    connect(m_brushPanel, &vt::BrushSettingsPanel::statusMessage, this, [this](const QString& message) {
        statusBar()->showMessage(message, 4000);
    });
    m_canvas->setBrushPreset(m_brushPanel->preset());

    buildStudioDocks();
    buildMenus();
    buildStatusBar();

    // Жест перемещения/ресайза приходит из Win32-сообщений; во время него canvas держит
    // последний кадр, а пересоздание DXGI-буферов откладывается до стабилизации размера.
    m_sessionFilter = new WindowSessionFilter(this);
    QApplication::instance()->installNativeEventFilter(m_sessionFilter);
    connect(m_sessionFilter, &WindowSessionFilter::gestureChanged, m_canvas, &CanvasHostWidget::onGestureChanged);
    connect(m_sessionFilter, &WindowSessionFilter::clientResized, m_canvas, &CanvasHostWidget::onClientResized);

    connect(m_commands, &CommandBus::commandDeferred, this, [this](const QString& name) {
        statusBar()->showMessage(QStringLiteral("Команда «%1» отложена: документ ещё создаётся").arg(name), 4000);
    });
    connect(m_commands, &CommandBus::deferredCommandRan, this, [this](const QString& name) {
        statusBar()->showMessage(QStringLiteral("Отложенная команда «%1» выполнена").arg(name), 3000);
    });

    const int applied = m_shortcuts.load(vt::ShortcutMap::defaultProfilePath());
    statusBar()->showMessage(QStringLiteral("Горячие клавиши: %1; применено привязок %2")
                                 .arg(m_shortcuts.summary()).arg(applied), 5000);
    m_input.onAction = [this](const QString& id) { runAction(id); };
    m_input.onGestureReady = [this](const QString& id) { setGestureCursor(id, true); };
    m_input.onGestureDeactivated = [this](const QString& id) { setGestureCursor(id, false); };
    m_input.onGestureStart = [this](const QString& id, QEvent* event) { gestureStarted(id, event); };
    m_input.onGestureUpdate = [this](const QString& id, QEvent* event) { gestureUpdated(id, event); };
    m_input.onGestureEnd = [this](const QString& id, QEvent* event) { gestureFinished(id, event); };
    vt::InputRouter::StrokeBinding paint;
    paint.id = QStringLiteral("PAINT"); paint.title = QStringLiteral("Рисование");
    paint.button = Qt::LeftButton; paint.priority = 0;
    vt::InputRouter::StrokeBinding pan;
    pan.id = QStringLiteral("canvas.pan"); pan.title = QStringLiteral("Панорама холста");
    pan.vk = 32; pan.button = Qt::LeftButton; pan.priority = 10;
    m_input.setTimelineActive(false);
    m_input.setStrokeShortcuts({paint, pan});
    m_canvas->installEventFilter(this);
    setFocusPolicy(Qt::StrongFocus);
}

void MainWindow::buildStudioDocks() {
    // Left dock: compact tool rail plus the real tile-layer stack already owned by CanvasPipeline.
    auto* left = new QWidget(this);
    auto* leftLayout = new QVBoxLayout(left);
    leftLayout->setContentsMargins(8, 8, 8, 8);
    leftLayout->addWidget(new QLabel(QStringLiteral("ИНСТРУМЕНТЫ"), left));
    auto* tools = new QGridLayout;
    const struct Tool { const char* id; const char* title; } toolItems[] = {
        {"TOOL_BRUSH", "Кисть"}, {"TOOL_MARKER", "Маркер"}, {"TOOL_ERASER", "Ластик"},
        {"TOOL_EYEDROPPER", "Пипетка"}, {"TOOL_HAND", "Рука"}, {"TOOL_ZOOM", "Масштаб"},
    };
    for (int i = 0; i < int(std::size(toolItems)); ++i) {
        auto* button = new QToolButton(left);
        button->setText(QString::fromUtf8(toolItems[i].title));
        button->setCheckable(true);
        button->setProperty("actionId", QString::fromLatin1(toolItems[i].id));
        button->setMinimumHeight(34);
        tools->addWidget(button, i / 2, i % 2);
        connect(button, &QToolButton::clicked, this, [this, id = QString::fromLatin1(toolItems[i].id)] { setActiveTool(id); });
        if (i == 0) button->setChecked(true);
    }
    leftLayout->addLayout(tools);
    leftLayout->addWidget(new QLabel(QStringLiteral("СЛОИ"), left));
    m_layerTree = new QTreeWidget(left);
    m_layerTree->setHeaderLabels({QStringLiteral("Имя"), QStringLiteral("Состояние")});
    m_layerTree->setRootIsDecorated(false);
    m_layerTree->setAlternatingRowColors(true);
    leftLayout->addWidget(m_layerTree, 1);
    auto* layerButtons = new QHBoxLayout;
    auto* addLayer = new QPushButton(QStringLiteral("+ Слой"), left);
    auto* removeLayer = new QPushButton(QStringLiteral("−"), left);
    auto* moveUp = new QPushButton(QStringLiteral("↑"), left);
    auto* moveDown = new QPushButton(QStringLiteral("↓"), left);
    layerButtons->addWidget(addLayer); layerButtons->addWidget(removeLayer);
    layerButtons->addWidget(moveUp); layerButtons->addWidget(moveDown);
    leftLayout->addLayout(layerButtons);
    m_layersDock = new QDockWidget(QStringLiteral("Инструменты / слои"), this);
    m_layersDock->setObjectName(QStringLiteral("layersDock"));
    m_layersDock->setWidget(left);
    m_layersDock->setMinimumWidth(220);
    addDockWidget(Qt::LeftDockWidgetArea, m_layersDock);
    connect(addLayer, &QPushButton::clicked, this, [this] {
        const int id = m_canvas->layerStack().addLayer();
        m_canvas->layerStack().setActiveLayer(id); rebuildLayerTree(); m_canvas->requestFullFrame();
    });
    connect(removeLayer, &QPushButton::clicked, this, [this] {
        if (!m_canvas->layerStack().removeLayer(m_canvas->layerStack().activeLayerId())) {
            statusBar()->showMessage(QStringLiteral("Нельзя удалить последний слой"), 2500); return;
        }
        rebuildLayerTree(); m_canvas->requestFullFrame();
    });
    connect(moveUp, &QPushButton::clicked, this, [this] {
        if (m_canvas->layerStack().moveLayer(m_canvas->layerStack().activeLayerId(), 1)) {
            rebuildLayerTree(); m_canvas->requestFullFrame();
        }
    });
    connect(moveDown, &QPushButton::clicked, this, [this] {
        if (m_canvas->layerStack().moveLayer(m_canvas->layerStack().activeLayerId(), -1)) {
            rebuildLayerTree(); m_canvas->requestFullFrame();
        }
    });
    connect(m_layerTree, &QTreeWidget::itemChanged, this, [this](QTreeWidgetItem* item, int) {
        const int id = item->data(0, Qt::UserRole).toInt();
        m_canvas->layerStack().setVisible(id, item->checkState(0) == Qt::Checked);
        m_canvas->requestFullFrame();
    });
    connect(m_layerTree, &QTreeWidget::currentItemChanged, this, [this](QTreeWidgetItem* current) {
        if (!current) return;
        const int id = current->data(0, Qt::UserRole).toInt();
        if (m_canvas->layerStack().setActiveLayer(id)) m_canvas->requestFullFrame();
        if (m_layerOpacity) {
            const QSignalBlocker blocker(m_layerOpacity);
            m_layerOpacity->setValue(qRound(m_canvas->layerStack().opacity(id) * 100.0));
        }
        rebuildLayerTree();
    });

    // Right dock groups color/brush properties and lightweight renderer diagnostics.
    auto* properties = new QWidget(this);
    auto* propLayout = new QVBoxLayout(properties);
    propLayout->setContentsMargins(8, 8, 8, 8);
    auto* colorButton = new QToolButton(properties);
    colorButton->setText(QStringLiteral("Цвет кисти"));
    colorButton->setToolButtonStyle(Qt::ToolButtonTextBesideIcon);
    auto applySwatch = [colorButton](const QColor& color) {
        QPixmap swatch(18, 18); swatch.fill(color); colorButton->setIcon(QIcon(swatch));
    };
    applySwatch(m_canvas->paintColor());
    connect(colorButton, &QToolButton::clicked, this, [this, applySwatch] {
        const QColor chosen = QColorDialog::getColor(m_canvas->paintColor(), this, QStringLiteral("Цвет кисти"));
        if (!chosen.isValid()) return;
        m_canvas->setPaintColor(chosen); applySwatch(chosen);
    });
    propLayout->addWidget(colorButton);
    auto* blend = new QComboBox(properties);
    blend->addItems(m_canvas->availableBlendModes()); blend->setCurrentText(m_canvas->blendMode());
    connect(blend, &QComboBox::currentTextChanged, this, [this](const QString& mode) {
        if (m_canvas->setBlendMode(mode)) m_canvas->requestFullFrame();
    });
    propLayout->addWidget(blend);
    auto* opacityLabel = new QLabel(QStringLiteral("Непрозрачность активного слоя"), properties);
    propLayout->addWidget(opacityLabel);
    m_layerOpacity = new QSlider(Qt::Horizontal, properties);
    m_layerOpacity->setRange(0, 100); m_layerOpacity->setValue(100);
    m_layerOpacity->setToolTip(QStringLiteral("Opacity активного слоя"));
    propLayout->addWidget(m_layerOpacity);
    connect(m_layerOpacity, &QSlider::valueChanged, this, [this, opacityLabel](int value) {
        const int id = m_canvas->layerStack().activeLayerId();
        if (m_canvas->layerStack().setOpacity(id, value / 100.0)) {
            opacityLabel->setText(QStringLiteral("Непрозрачность активного слоя · %1 %").arg(value));
            m_canvas->requestFullFrame();
        }
    });
    auto* dither = new QCheckBox(QStringLiteral("Дайзеринг"), properties);
    connect(dither, &QCheckBox::toggled, m_canvas, &CanvasHostWidget::setDitheringEnabled);
    propLayout->addWidget(dither);
    auto* brushScroll = new QScrollArea(properties);
    brushScroll->setWidgetResizable(true); brushScroll->setFrameShape(QFrame::NoFrame);
    brushScroll->setWidget(m_brushPanel);
    propLayout->addWidget(brushScroll, 1);
    m_diagnostics = new QLabel(properties);
    m_diagnostics->setWordWrap(true);
    m_diagnostics->setTextInteractionFlags(Qt::TextSelectableByMouse);
    m_diagnostics->setStyleSheet(QStringLiteral("color:#aab3c4; padding:6px; background:#25262e;"));
    propLayout->addWidget(m_diagnostics);
    m_propertiesDock = new QDockWidget(QStringLiteral("Свойства / диагностика"), this);
    m_propertiesDock->setObjectName(QStringLiteral("propertiesDock"));
    m_propertiesDock->setWidget(properties); m_propertiesDock->setMinimumWidth(300);
    addDockWidget(Qt::RightDockWidgetArea, m_propertiesDock);

    // Exposure-sheet controls are backed by a UI-independent timeline model.
    auto* timeline = new QWidget(this);
    auto* timelineLayout = new QVBoxLayout(timeline);
    timelineLayout->setContentsMargins(8, 4, 8, 4);
    auto* transport = new QHBoxLayout;
    auto makeTransport = [timeline, transport](const QString& label) {
        auto* button = new QToolButton(timeline); button->setText(label); transport->addWidget(button); return button;
    };
    auto* previous = makeTransport(QStringLiteral("◀"));
    auto* play = makeTransport(QStringLiteral("▶")); play->setCheckable(true);
    auto* next = makeTransport(QStringLiteral("▶|"));
    auto* markIn = makeTransport(QStringLiteral("In"));
    auto* markOut = makeTransport(QStringLiteral("Out"));
    auto* range = makeTransport(QStringLiteral("Select I–O"));
    auto* hold = makeTransport(QStringLiteral("F5 Hold"));
    auto* blank = makeTransport(QStringLiteral("+ Кадр"));
    auto* ripple = makeTransport(QStringLiteral("Ripple −"));
    auto* addTrack = makeTransport(QStringLiteral("+ Трек"));
    auto* timelineInfo = new QLabel(timeline);
    transport->addWidget(timelineInfo); transport->addStretch(1); timelineLayout->addLayout(transport);
    m_timelineScrubber = new QSlider(Qt::Horizontal, timeline);
    m_timelineScrubber->setRange(0, 0); timelineLayout->addWidget(m_timelineScrubber);
    m_timeline.addTrack(QStringLiteral("Кадры"));
    auto syncTimeline = [this, timelineInfo, play] {
        const QSignalBlocker blocker(m_timelineScrubber);
        m_timelineScrubber->setRange(0, m_timeline.frameCount() - 1);
        m_timelineScrubber->setValue(m_timeline.activeFrame());
        timelineInfo->setText(QStringLiteral("Кадр %1/%2 · In %3 · Out %4 · %5 дорожек")
            .arg(m_timeline.activeFrame() + 1).arg(m_timeline.frameCount())
            .arg(m_timeline.inFrame() + 1).arg(m_timeline.outFrame() + 1).arg(m_timeline.tracks().size()));
        play->setText(play->isChecked() ? QStringLiteral("Ⅱ") : QStringLiteral("▶"));
    };
    connect(m_timelineScrubber, &QSlider::valueChanged, this, [this, syncTimeline](int frame) { m_timeline.seek(frame); syncTimeline(); });
    connect(previous, &QToolButton::clicked, this, [this, syncTimeline] { m_timeline.seek(m_timeline.activeFrame() - 1); syncTimeline(); });
    connect(next, &QToolButton::clicked, this, [this, syncTimeline] { m_timeline.seek(m_timeline.activeFrame() + 1); syncTimeline(); });
    connect(markIn, &QToolButton::clicked, this, [this, syncTimeline] { m_timeline.setInToPlayhead(); syncTimeline(); });
    connect(markOut, &QToolButton::clicked, this, [this, syncTimeline] { m_timeline.setOutToPlayhead(); syncTimeline(); });
    connect(range, &QToolButton::clicked, this, [this, syncTimeline] { m_timeline.selectInOutRange(); syncTimeline(); });
    connect(hold, &QToolButton::clicked, this, [this, syncTimeline] { m_timeline.holdFrame(); syncTimeline(); });
    connect(blank, &QToolButton::clicked, this, [this, syncTimeline] { m_timeline.addBlankFrame(); syncTimeline(); });
    connect(ripple, &QToolButton::clicked, this, [this, syncTimeline] { m_timeline.rippleDeleteSelection(); syncTimeline(); });
    connect(addTrack, &QToolButton::clicked, this, [this, syncTimeline] { m_timeline.addTrack(QString()); syncTimeline(); });
    m_playbackTimer = new QTimer(this); m_playbackTimer->setInterval(100);
    connect(play, &QToolButton::toggled, this, [this, syncTimeline](bool playing) {
        if (playing) m_playbackTimer->start(); else m_playbackTimer->stop(); syncTimeline();
    });
    connect(m_playbackTimer, &QTimer::timeout, this, [this, play, syncTimeline] {
        if (!m_timeline.advancePlayback(true)) play->setChecked(false); syncTimeline();
    });
    auto* holdShortcut = new QShortcut(QKeySequence(Qt::Key_F5), this);
    connect(holdShortcut, &QShortcut::activated, hold, &QToolButton::click);
    syncTimeline();
    m_timelineDock = new QDockWidget(QStringLiteral("Таймлайн"), this);
    m_timelineDock->setObjectName(QStringLiteral("timelineDock")); m_timelineDock->setWidget(timeline);
    addDockWidget(Qt::BottomDockWidgetArea, m_timelineDock);

    resizeDocks({m_layersDock, m_propertiesDock}, {260, 330}, Qt::Horizontal);
    resizeDocks({m_timelineDock}, {190}, Qt::Vertical);
    rebuildLayerTree();
}

void MainWindow::rebuildLayerTree() {
    if (!m_layerTree || !m_canvas) return;
    const QSignalBlocker blocker(m_layerTree);
    m_layerTree->clear();
    auto& layers = m_canvas->layerStack();
    for (int index = layers.layerCount() - 1; index >= 0; --index) {
        const auto* layer = layers.layerAt(index);
        if (!layer) continue;
        auto* item = new QTreeWidgetItem(m_layerTree);
        item->setText(0, layer->name);
        item->setText(1, layer->id == layers.activeLayerId() ? QStringLiteral("Активен") : QString());
        item->setData(0, Qt::UserRole, layer->id);
        item->setFlags(item->flags() | Qt::ItemIsUserCheckable | Qt::ItemIsSelectable | Qt::ItemIsEnabled);
        item->setCheckState(0, layer->visible ? Qt::Checked : Qt::Unchecked);
        if (layer->id == layers.activeLayerId()) m_layerTree->setCurrentItem(item);
    }
    if (m_diagnostics) m_diagnostics->setText(QStringLiteral("Слои: %1 · тайлы: %2 · зум: %3 %")
        .arg(layers.layerCount()).arg(layers.totalTiles()).arg(m_canvas->zoom() * 100.0, 0, 'f', 0));
}

void MainWindow::setActiveTool(const QString& id) {
    m_activeTool = id;
    for (QToolButton* button : findChildren<QToolButton*>()) {
        if (button->property("actionId").toString().isEmpty()) continue;
        button->setChecked(button->property("actionId").toString() == id);
    }
    m_commands->trigger(QStringLiteral("tool.") + id.mid(5).toLower());
    statusBar()->showMessage(QStringLiteral("Инструмент: %1").arg(id.mid(5).toLower()), 2000);
}

bool MainWindow::runAction(const QString& id) {
    // Пока это каркас: часть действий уходит в шину команд, остальные честно не выполняются
    // (и об этом сообщается в строке состояния), а не «молча ничего не делают».
    if (id == QLatin1String("CANCEL_TOOL")) {
        // Блок 5: Esc приходит от матчера как команда профиля (CANCEL_TOOL, контекст «холст»)
        // и отменяет открытый штрих через очередь Блок 4 — ровно как в Krita, где Esc
        // останавливает текущий штрих инструмента.
        const bool cancelled = m_canvas && m_canvas->cancelCurrentStroke();
        statusBar()->showMessage(cancelled ? QStringLiteral("Штрих отменён: оттиски этого штриха сняты")
                                           : QStringLiteral("Отменять нечего: открытого штриха нет"),
                                 2500);
        return true;
    }
    if (id == QLatin1String("UNDO")) {
        // Раунд 32: отмена штриха уровня холста. Полного стека undo (KUndo2Command +
        // memento тайлов) в порте пока нет, поэтому «Отменить» снимает последний
        // завершённый штрих, а если его нет — команда уходит в шину (и откладывается).
        if (m_canvas && m_canvas->undoLastStroke()) {
            statusBar()->showMessage(QStringLiteral("Отменён последний штрих (осталось отменяемых: %1)")
                                         .arg(m_canvas->undoableStrokes()),
                                     3000);
            return true;
        }
        m_commands->trigger(QStringLiteral("undo"));
        return true;
    }
    if (id == QLatin1String("REDO")) {
        if (m_canvas && m_canvas->redoStroke()) {
            statusBar()->showMessage(QStringLiteral("Повторён последний отменённый штрих"), 2500);
        } else {
            m_commands->trigger(QStringLiteral("redo"));
        }
        return true;
    }
    if (id == QLatin1String("RESET_VIEW")) {
        if (m_canvas) m_canvas->resetView();
        m_commands->trigger(QStringLiteral("view.reset"));
        return true;
    }
    if (id.startsWith(QLatin1String("TOOL_"))) {
        setActiveTool(id);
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
    // Esc (отмена штриха) сюда тоже приходит через матчер: в профиле это команда
    // CANCEL_TOOL контекста «холст», и её исполняет runAction() — как в Krita, где Esc
    // останавливает текущий штрих инструмента. Холст держит свой обработчик Esc только
    // как страховку на случай подавленных действий.
    // Состояние ввода сообщаем матчеру на каждом событии: фокус может смениться без
    // нашего участия (клик в поле, закрытие диалога), и тогда буквенные действия молчат.
    m_input.setTextInputActive(textInputActive());
    if (m_input.keyPress(event)) {
        event->accept();
        return;
    }
    QMainWindow::keyPressEvent(event);
}

void MainWindow::keyReleaseEvent(QKeyEvent* event) {
    if (m_input.keyRelease(event)) {
        event->accept();
        return;
    }
    QMainWindow::keyReleaseEvent(event);
}

void MainWindow::mousePressEvent(QMouseEvent* event) {
    if (m_input.mousePress(event)) {
        event->accept();
        return;
    }
    QMainWindow::mousePressEvent(event);
}

void MainWindow::mouseReleaseEvent(QMouseEvent* event) {
    if (m_input.mouseRelease(event)) {
        event->accept();
        return;
    }
    QMainWindow::mouseReleaseEvent(event);
}

bool MainWindow::eventFilter(QObject* watched, QEvent* event) {
    // Холст — отдельный виджет: его события не доходят до окна, поэтому матчер получает их
    // здесь, ДО обработчиков самого холста (как префильтр KisInputManager в Krita).
    // Поглощённое событие до холста не доходит: именно поэтому Space+ЛКМ перестаёт рисовать.
    if (watched == m_canvas) {
        switch (event->type()) {
        case QEvent::KeyPress:
            m_input.setTextInputActive(textInputActive());
            if (m_input.keyPress(static_cast<QKeyEvent*>(event))) return true;
            break;
        case QEvent::KeyRelease:
            if (m_input.keyRelease(static_cast<QKeyEvent*>(event))) return true;
            break;
        case QEvent::MouseButtonPress:
            if (m_input.mousePress(static_cast<QMouseEvent*>(event))) return true;
            break;
        case QEvent::MouseButtonRelease:
            if (m_input.mouseRelease(static_cast<QMouseEvent*>(event))) return true;
            break;
        case QEvent::MouseMove:
            if (m_input.pointerMoved(event)) return true;
            break;
        case QEvent::Wheel:
            if (m_input.wheel(static_cast<QWheelEvent*>(event))) return true;
            break;
        case QEvent::Enter:
            m_input.entered();
            break;
        case QEvent::Leave:
            m_input.left();
            break;
        default:
            break;
        }
    }
    return QMainWindow::eventFilter(watched, event);
}

void MainWindow::focusOutEvent(QFocusEvent* event) {
    // Krita (KisShortcutMatcher::lostFocusEvent): потеря фокуса завершает долгое действие
    // и очищает состояние, иначе штрих «висит» на отпускании, которое уже не придёт.
    m_input.lostFocus(m_canvas ? m_canvas->mapFromGlobal(QCursor::pos()) : QPointF());
    QMainWindow::focusOutEvent(event);
}

void MainWindow::focusInEvent(QFocusEvent* event) {
    // Krita (KisShortcutMatcher::reinitialize): за время без фокуса часть событий могла не
    // дойти, поэтому состояние собирается заново и готовые действия пересчитываются.
    m_input.gainedFocus();
    QMainWindow::focusInEvent(event);
}

void MainWindow::changeEvent(QEvent* event) {
    // Окно перестало быть активным (Alt+Tab): потерянное отпускание не должно оставлять жест открытым.
    if (event->type() == QEvent::ActivationChange && !isActiveWindow()) {
        m_input.lostFocus(m_canvas ? m_canvas->mapFromGlobal(QCursor::pos()) : QPointF());
    }
    // Qt пересчитывает logical geometry при переходе между экранами; запрос кадра после
    // ScreenChangeInternal обновляет swap-chain viewport уже с новым devicePixelRatio.
    if (event->type() == QEvent::ScreenChangeInternal && m_canvas) {
        m_canvas->requestFullFrame();
        statusBar()->showMessage(QStringLiteral("Экран/DPI изменён · %1×%2 logical px · DPR %3")
            .arg(m_canvas->width()).arg(m_canvas->height())
            .arg(m_canvas->devicePixelRatioF(), 0, 'f', 2), 2500);
    }
    QMainWindow::changeEvent(event);
}

QPointF MainWindow::eventPosition(QEvent* event) const {
    if (!event) return QPointF();

    switch (event->type()) {
    case QEvent::MouseButtonPress:
    case QEvent::MouseButtonDblClick:
    case QEvent::MouseButtonRelease:
    case QEvent::MouseMove:
        return static_cast<QMouseEvent*>(event)->position();
    case QEvent::TabletPress:
    case QEvent::TabletMove:
    case QEvent::TabletRelease:
        return static_cast<QTabletEvent*>(event)->position();
    case QEvent::TouchBegin:
    case QEvent::TouchUpdate:
    case QEvent::TouchEnd: {
        const auto* touch = static_cast<QTouchEvent*>(event);
        return touch->points().isEmpty() ? QPointF() : touch->points().constFirst().position();
    }
    default:
        return QPointF();
    }
}

qreal MainWindow::eventPressure(QEvent* event) const {
    if (!event) return 1.0;
    // Перо отдаёт давление 0..1; у мыши и тача его нет — считаем «полным нажатием».
    if (event->type() == QEvent::TabletPress || event->type() == QEvent::TabletMove ||
        event->type() == QEvent::TabletRelease) {
        const qreal pressure = static_cast<QTabletEvent*>(event)->pressure();
        return std::isfinite(pressure) ? qBound<qreal>(0.0, pressure, 1.0) : 1.0;
    }
    return 1.0;
}

void MainWindow::gestureStarted(const QString& id, QEvent* event) {
    const QPointF pos = eventPosition(event);

    if (id == QLatin1String("PAINT")) {
        // Матчер решил, что это штрих: холст ставит init-джоб в очередь штрихов (Блок 4).
        // Блок 10: давление пера уходит вместе с точкой — от него зависит размер оттиска.
        if (m_canvas) m_canvas->beginStrokeAt(pos, eventPressure(event));
        return;
    }
    if (id == QLatin1String("canvas.pan")) {
        if (m_canvas) {
            m_canvas->setCursor(Qt::ClosedHandCursor);
            // Раунд 32: панорама больше не «пишет текст в статус», а сдвигает вид холста.
            m_panActive = true;
            m_panLastPos = pos;
            m_canvas->setStatusText(QStringLiteral("панорама: %1, %2").arg(pos.x()).arg(pos.y()));
        }
        statusBar()->showMessage(QStringLiteral("Жест: панорама холста (Space + ЛКМ)"), 0);
        return;
    }
    statusBar()->showMessage(QStringLiteral("Жест: %1").arg(id), 0);
}

void MainWindow::gestureUpdated(const QString& id, QEvent* event) {
    const QPointF pos = eventPosition(event);

    if (id == QLatin1String("PAINT")) {
        if (m_canvas) m_canvas->extendStrokeTo(pos, eventPressure(event));
        return;
    }
    if (id == QLatin1String("canvas.pan")) {
        if (m_canvas && m_panActive) {
            const QPointF delta = pos - m_panLastPos;
            m_panLastPos = pos;
            if (!delta.isNull()) m_canvas->panBy(delta);
        }
        if (m_canvas) {
            m_canvas->setStatusText(QStringLiteral("панорама: %1, %2 · зум %3 %")
                                        .arg(pos.x())
                                        .arg(pos.y())
                                        .arg(m_canvas->zoom() * 100.0, 0, 'f', 0));
        }
        return;
    }
}

void MainWindow::gestureFinished(const QString& id, QEvent* event) {
    const QPointF pos = eventPosition(event);

    if (id == QLatin1String("PAINT")) {
        // Отпускание кнопки закрывает штрих finish-джобом: очередь пуста, зависших нет.
        if (m_canvas) m_canvas->finishStrokeAt(pos, eventPressure(event));
        return;
    }
    if (id == QLatin1String("canvas.pan")) {
        m_panActive = false;
        if (m_canvas) {
            m_canvas->unsetCursor();
            m_canvas->setStatusText(QString());
        }
        statusBar()->showMessage(QStringLiteral("Панорама завершена"), 1500);
        return;
    }
    statusBar()->showMessage(QStringLiteral("Жест завершён: %1").arg(id), 1500);
}

void MainWindow::setGestureCursor(const QString& id, bool active) {
    if (!m_canvas) return;
    if (id != QLatin1String("canvas.pan")) return;
    // Состояние Ready у матчера: модификаторы нажаты, кнопка ещё нет. Krita в этот момент
    // показывает курсор будущего действия — здесь это «открытая рука».
    if (active) {
        m_canvas->setCursor(Qt::OpenHandCursor);
    } else {
        m_canvas->unsetCursor();
    }
}

void MainWindow::buildMenus() {
    // ВАЖНО: пункты меню намеренно не получают `setShortcut`.
    // Горячие клавиши разбирает только реестр (ShortcutMap), иначе Ctrl+Z срабатывал бы
    // мимо профиля: переназначенная комбинация продолжала бы работать по старой схеме,
    // а одна и та же клавиша могла бы выполнить действие дважды.
    auto* edit = menuBar()->addMenu(QStringLiteral("Правка"));
    auto* undo = edit->addAction(QStringLiteral("Отменить"));
    connect(undo, &QAction::triggered, this, [this] { runAction(QStringLiteral("UNDO")); });

    auto* redo = edit->addAction(QStringLiteral("Повторить"));
    connect(redo, &QAction::triggered, this, [this] { runAction(QStringLiteral("REDO")); });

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
    view->addAction(QStringLiteral("Сбросить вид"), this, [this] { runAction(QStringLiteral("RESET_VIEW")); });
    view->addSeparator();
    auto* window = menuBar()->addMenu(QStringLiteral("Окно"));
    if (m_layersDock) window->addAction(m_layersDock->toggleViewAction());
    if (m_propertiesDock) window->addAction(m_propertiesDock->toggleViewAction());
    if (m_timelineDock) window->addAction(m_timelineDock->toggleViewAction());
}

void MainWindow::buildStatusBar() {
    auto* hint = new QLabel(QStringLiteral("Блок 5: ввод и сочетания клавиш — KisShortcutMatcher из Krita"), this);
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
    // Закрываем жест до разрушения Qt/DXGI HWND и отключаем нативный фильтр до выхода.
    if (m_canvas && m_canvas->strokeRunning()) m_canvas->cancelCurrentStroke();
    if (m_sessionFilter) QApplication::instance()->removeNativeEventFilter(m_sessionFilter);
    QMainWindow::closeEvent(event);
}
