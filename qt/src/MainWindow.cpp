// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "MainWindow.h"

#include "BrushSettingsPanel.h"
#include "CanvasHostWidget.h"
#include "CommandBus.h"
#include "ProjectIO.h"
#include "StudioShell.h"
#include "WindowSessionFilter.h"

#include <QAction>
#include <QActionGroup>
#include <QApplication>
#include <QDockWidget>
#include <QFrame>
#include <QGridLayout>
#include <QScrollArea>
#include <QListWidget>
#include <QSizePolicy>
#include <QSignalBlocker>
#include <QTreeWidget>
#include <QTreeWidgetItem>
#include <QTableWidget>
#include <QHeaderView>

#include <cmath>
#include <iterator>
#include <QCheckBox>
#include <QCloseEvent>
#include <QDebug>
#include <QColorDialog>
#include <QComboBox>
#include <QCursor>
#include <QEvent>
#include <QFileDialog>
#include <QFileInfo>
#include <QFocusEvent>
#include <QImageReader>
#include <QJsonArray>
#include <QJsonObject>
#include <QKeyEvent>
#include <QLabel>
#include <QLineF>
#include <QLineEdit>
#include <QPlainTextEdit>
#include <QPointingDevice>
#include <QHBoxLayout>
#include <QIcon>
#include <QMenu>
#include <QMenuBar>
#include <QMessageBox>
#include <QMouseEvent>
#include <QPainter>
#include <QPen>
#include <QPixmap>
#include <QPushButton>
#include <QSpinBox>
#include <QSlider>
#include <QStatusBar>
#include <QSettings>
#include <QToolBar>
#include <QDoubleSpinBox>
#include <functional>
#include <QTabletEvent>
#include <QToolButton>
#include <QTimer>
#include <QShortcut>
#include <QTextEdit>
#include <QTouchEvent>
#include <QVBoxLayout>
#include <QWheelEvent>
#include <QtMath>

MainWindow::MainWindow(QWidget* parent) : QMainWindow(parent) {
    qInfo() << "Startup stage: MainWindow constructor entered; InputRouter member initialized";
    setWindowTitle(QStringLiteral("VibeToon Studio — Qt"));
    resize(1360, 900);
    setDockNestingEnabled(true);
    vt::shell::applyDarkStudioStyle(this);

    m_commands = new CommandBus(this);
    qInfo() << "Startup stage: creating CanvasHostWidget";
    m_canvas = new CanvasHostWidget(this);
    qInfo() << "Startup stage: CanvasHostWidget constructed; size=" << m_canvas->size()
            << "native=" << m_canvas->testAttribute(Qt::WA_NativeWindow);
    m_commands->registerHandler(QStringLiteral("undo"), [this] { return m_canvas && m_canvas->undoLastStroke(); });
    m_commands->registerHandler(QStringLiteral("redo"), [this] { return m_canvas && m_canvas->redoStroke(); });
    setCentralWidget(m_canvas);
    m_brushPanel = new vt::BrushSettingsPanel(this);
    connect(m_brushPanel, &vt::BrushSettingsPanel::presetChanged, this, [this](const vt::BrushPreset& preset) {
        m_canvas->setBrushPreset(preset);
        refreshToolCursor();
    });
    connect(m_brushPanel, &vt::BrushSettingsPanel::statusMessage, this, [this](const QString& message) {
        statusBar()->showMessage(message, 4000);
    });
    m_canvas->setBrushPreset(m_brushPanel->preset());
    connect(m_canvas, &CanvasHostWidget::viewChanged, this, [this](qreal) {
        refreshToolCursor();
        updateLayerDiagnostics();
    });

    buildStudioDocks();
    buildStudioToolbar();
    buildMenus();
    buildStatusBar();
    connect(m_canvas, &CanvasHostWidget::strokeCommitted, this, [this] {
        recordStrokeEdit();
        updateLayerDiagnostics();
    });

    // Жест перемещения/ресайза приходит из Win32-сообщений; во время него canvas держит
    // последний кадр, а пересоздание DXGI-буферов откладывается до стабилизации размера.
    m_sessionFilter = new WindowSessionFilter(this);
    QApplication::instance()->installNativeEventFilter(m_sessionFilter);
    // Native filters run inside the Win32 dispatch stack. Queue widget work so no repaint,
    // ResizeBuffers or Present can run reentrantly while QWindowsContext handles that message.
    connect(m_sessionFilter, &WindowSessionFilter::gestureChanged,
            m_canvas, &CanvasHostWidget::onGestureChanged, Qt::QueuedConnection);
    connect(m_sessionFilter, &WindowSessionFilter::clientResized,
            m_canvas, &CanvasHostWidget::onClientResized, Qt::QueuedConnection);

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
    restoreStudioSettings();
    refreshToolCursor();
    // Capture both E down/up globally, including when a dock receives the paired keyup.
    QApplication::instance()->installEventFilter(this);
    setFocusPolicy(Qt::StrongFocus);
}

void MainWindow::buildStudioToolbar() {
    auto* mainToolbar = new QToolBar(QStringLiteral("Main"), this);
    addToolBar(Qt::TopToolBarArea, mainToolbar);
    mainToolbar->setObjectName(QStringLiteral("mainToolbar"));
    mainToolbar->setMovable(false);
    mainToolbar->setIconSize(QSize(20, 20));
    auto addAction = [this, mainToolbar](const QString& title, const QString& resource,
                                         const std::function<void()>& callback) {
        QAction* action = mainToolbar->addAction(QIcon(resource), title);
        action->setToolTip(title);
        connect(action, &QAction::triggered, this, callback);
    };
    addAction(QStringLiteral("Open"), QStringLiteral(":/breeze/document-open.svg"), [this] { openProject(); });
    addAction(QStringLiteral("Save"), QStringLiteral(":/breeze/document-save.svg"), [this] { saveProject(false); });
    mainToolbar->addSeparator();
    addAction(QStringLiteral("Undo"), QStringLiteral(":/breeze/edit-undo.svg"), [this] { undoLastEditorAction(); });
    addAction(QStringLiteral("Redo"), QStringLiteral(":/breeze/edit-redo.svg"), [this] { redoLastEditorAction(); });
    mainToolbar->addSeparator();
    addAction(QStringLiteral("Zoom in"), QStringLiteral(":/breeze/zoom-in.svg"),
              [this] { m_canvas->setZoom(m_canvas->viewZoom() * 1.25); });
    addAction(QStringLiteral("Zoom out"), QStringLiteral(":/breeze/zoom-out.svg"),
              [this] { m_canvas->setZoom(m_canvas->viewZoom() * 0.8); });

    // Krita-style Tool Options: a single compact row, kept independent from the docked
    // detailed settings panel. Every control edits the same BrushPreset model.
    auto* options = new QToolBar(QStringLiteral("Tool Options"), this);
    addToolBar(Qt::TopToolBarArea, options);
    options->setObjectName(QStringLiteral("toolOptionsToolbar"));
    options->setMovable(false);
    options->setIconSize(QSize(18, 18));
    auto addLabel = [options](const QString& text) {
        auto* label = new QLabel(text, options);
        label->setMargin(2);
        options->addWidget(label);
    };
    auto makeSpin = [options](const QString& name, qreal minimum, qreal maximum,
                              int decimals, qreal value, const QString& suffix = QString()) {
        auto* spin = new QDoubleSpinBox(options);
        spin->setObjectName(name);
        spin->setRange(minimum, maximum);
        spin->setDecimals(decimals);
        spin->setValue(value);
        spin->setSuffix(suffix);
        spin->setMaximumWidth(92);
        options->addWidget(spin);
        return spin;
    };
    const auto& initial = m_brushPanel->preset().settings();
    addLabel(QStringLiteral("Size"));
    auto* size = makeSpin(QStringLiteral("toolOptionSize"), 1.0, 500.0, 1, initial.dabWidth, QStringLiteral(" px"));
    addLabel(QStringLiteral("Opacity"));
    auto* opacity = makeSpin(QStringLiteral("toolOptionOpacity"), 0.0, 100.0, 0, initial.opacity * 100.0, QStringLiteral("%"));
    addLabel(QStringLiteral("Flow"));
    auto* flow = makeSpin(QStringLiteral("toolOptionFlow"), 0.0, 100.0, 0, initial.flow * 100.0, QStringLiteral("%"));
    addLabel(QStringLiteral("Blend"));
    m_toolBlendMode = new QComboBox(options);
    m_toolBlendMode->setObjectName(QStringLiteral("toolOptionBlendMode"));
    m_toolBlendMode->addItems(m_canvas->availableBlendModes());
    m_toolBlendMode->setCurrentText(m_canvas->blendMode());
    m_toolBlendMode->setMaximumWidth(120);
    options->addWidget(m_toolBlendMode);
    connect(m_toolBlendMode, &QComboBox::currentTextChanged, this, [this](const QString& mode) {
        if (m_canvas->setBlendMode(mode)) m_canvas->requestFullFrame();
    });
    addLabel(QStringLiteral("Smoothing"));
    auto* smoothing = new QComboBox(options);
    smoothing->setObjectName(QStringLiteral("toolOptionSmoothing"));
    smoothing->addItem(QStringLiteral("Off"), int(vt::StrokeSmoothingMode::Off));
    smoothing->addItem(QStringLiteral("Basic"), int(vt::StrokeSmoothingMode::Basic));
    smoothing->addItem(QStringLiteral("Stabilizer"), int(vt::StrokeSmoothingMode::Stabilizer));
    smoothing->addItem(QStringLiteral("Weighted"), int(vt::StrokeSmoothingMode::Weighted));
    smoothing->setCurrentIndex(smoothing->findData(int(initial.smoothingMode)));
    smoothing->setMaximumWidth(105);
    options->addWidget(smoothing);
    addLabel(QStringLiteral("Strength"));
    auto* smoothingStrength = makeSpin(QStringLiteral("toolOptionSmoothingStrength"), 0.0, 100.0, 0,
                                       initial.smoothingStrength * 100.0, QStringLiteral("%"));
    smoothingStrength->setMaximumWidth(68);
    addLabel(QStringLiteral("Delay"));
    auto* stabilizerDelay = makeSpin(QStringLiteral("toolOptionStabilizerDelay"), 0.0, 500.0, 0,
                                     initial.stabilizerDelayMs, QStringLiteral("ms"));
    stabilizerDelay->setMaximumWidth(76);
    addLabel(QStringLiteral("Smudge"));
    auto* smudgeStrength = makeSpin(QStringLiteral("toolOptionSmudgeStrength"), 0.0, 100.0, 0,
                                    initial.smudgeStrength * 100.0, QStringLiteral("%"));
    auto* smudgeLength = makeSpin(QStringLiteral("toolOptionSmudgeLength"), 0.1, 5.0, 1,
                                  initial.smudgeLength, QStringLiteral("×"));
    auto applyBrush = [this](const std::function<void(vt::BrushSpacingSettings&)>& edit) {
        auto settings = m_brushPanel->preset().settings();
        edit(settings);
        const vt::BrushPreset updated(settings);
        m_brushPanel->setPreset(updated);
        m_canvas->setBrushPreset(updated);
        refreshToolCursor();
    };
    connect(size, qOverload<double>(&QDoubleSpinBox::valueChanged), this, [applyBrush](double value) {
        applyBrush([value](auto& s) { s.dabWidth = s.dabHeight = value; });
    });
    connect(opacity, qOverload<double>(&QDoubleSpinBox::valueChanged), this, [applyBrush](double value) {
        applyBrush([value](auto& s) { s.opacity = value / 100.0; });
    });
    connect(flow, qOverload<double>(&QDoubleSpinBox::valueChanged), this, [applyBrush](double value) {
        applyBrush([value](auto& s) { s.flow = value / 100.0; });
    });
    connect(smoothing, qOverload<int>(&QComboBox::currentIndexChanged), this, [applyBrush, smoothing](int) {
        const auto mode = static_cast<vt::StrokeSmoothingMode>(smoothing->currentData().toInt());
        applyBrush([mode](auto& s) { s.smoothingMode = mode; });
    });
    connect(smoothingStrength, qOverload<double>(&QDoubleSpinBox::valueChanged), this, [applyBrush](double value) {
        applyBrush([value](auto& s) { s.smoothingStrength = value / 100.0; });
    });
    connect(stabilizerDelay, qOverload<double>(&QDoubleSpinBox::valueChanged), this, [applyBrush](double value) {
        applyBrush([value](auto& s) { s.stabilizerDelayMs = value; });
    });
    connect(smudgeStrength, qOverload<double>(&QDoubleSpinBox::valueChanged), this, [applyBrush](double value) {
        applyBrush([value](auto& s) { s.smudgeStrength = value / 100.0; });
    });
    connect(smudgeLength, qOverload<double>(&QDoubleSpinBox::valueChanged), this, [applyBrush](double value) {
        applyBrush([value](auto& s) { s.smudgeLength = value; });
    });
    connect(m_brushPanel, &vt::BrushSettingsPanel::presetChanged, this,
            [size, opacity, flow, smudgeStrength, smudgeLength, smoothing, smoothingStrength, stabilizerDelay](const vt::BrushPreset& preset) {
        const QSignalBlocker b1(size), b2(opacity), b3(flow), b4(smudgeStrength), b5(smudgeLength),
            b6(smoothing), b7(smoothingStrength), b8(stabilizerDelay);
        const auto& s = preset.settings();
        size->setValue(s.dabWidth); opacity->setValue(s.opacity * 100.0); flow->setValue(s.flow * 100.0);
        smudgeStrength->setValue(s.smudgeStrength * 100.0); smudgeLength->setValue(s.smudgeLength);
        smoothing->setCurrentIndex(smoothing->findData(int(s.smoothingMode)));
        smoothingStrength->setValue(s.smoothingStrength * 100.0); stabilizerDelay->setValue(s.stabilizerDelayMs);
    });
}

void MainWindow::restoreStudioSettings() {
    constexpr int layoutVersion = 2;
    QSettings settings(QStringLiteral("VibeToon"), QStringLiteral("Studio"));
    if (settings.value(QStringLiteral("window/layoutVersion"), 0).toInt() != layoutVersion) {
        settings.remove(QStringLiteral("window/state"));
        settings.remove(QStringLiteral("window/geometry"));
    }
    settings.setValue(QStringLiteral("window/layoutVersion"), layoutVersion);
    vt::shell::restoreWindowState(*this, settings, layoutVersion);
    if (m_brushPanel && settings.contains(QStringLiteral("brush/preset"))) {
        vt::BrushPreset preset;
        if (preset.fromXml(settings.value(QStringLiteral("brush/preset")).toString())) {
            m_brushPanel->setPreset(preset);
            if (m_canvas) m_canvas->setBrushPreset(preset);
        }
    }
    const QString tool = settings.value(QStringLiteral("brush/tool"), QStringLiteral("TOOL_BRUSH")).toString();
    if (tool.startsWith(QStringLiteral("TOOL_"))) setActiveTool(tool);
}

void MainWindow::saveStudioSettings() {
    constexpr int layoutVersion = 2;
    QSettings settings(QStringLiteral("VibeToon"), QStringLiteral("Studio"));
    settings.setValue(QStringLiteral("window/layoutVersion"), layoutVersion);
    vt::shell::saveWindowState(*this, settings, layoutVersion);
    if (m_brushPanel) settings.setValue(QStringLiteral("brush/preset"), m_brushPanel->preset().toXml());
    settings.setValue(QStringLiteral("brush/tool"), m_activeTool);
    settings.sync();
}

void MainWindow::buildStudioDocks() {
    // Narrow, icon-only toolbox rail; all buttons keep an accessible name and a tooltip.
    auto* toolbox = new QWidget(this);
    auto* toolboxLayout = new QVBoxLayout(toolbox);
    toolboxLayout->setContentsMargins(3, 4, 3, 4);
    toolboxLayout->setSpacing(2);
    const struct Tool { const char* id; const char* title; const char* icon; } toolItems[] = {
        {"TOOL_BRUSH", "Brush", ":/breeze/draw-brush.svg"},
        {"TOOL_SMUDGE", "Smudge", ":/breeze/blur.svg"},
        {"TOOL_MARKER", "Marker", ":/breeze/draw-brush.svg"},
        {"TOOL_ERASER", "Eraser", ":/breeze/draw-eraser.svg"},
        {"TOOL_BUCKET", "Fill", ":/breeze/tool_flood_fill.svg"},
        {"TOOL_MARQUEE", "Rectangular selection", ":/breeze/edit-select.svg"},
        {"TOOL_LASSO", "Freehand selection", ":/breeze/edit-select-lasso.svg"},
        {"TOOL_EYEDROPPER", "Color sampler", ":/breeze/color-picker.svg"},
        {"TOOL_HAND", "Pan", ":/breeze/transform-move.svg"},
        {"TOOL_ZOOM", "Zoom", ":/breeze/zoom-in.svg"},
    };
    for (const auto& item : toolItems) {
        auto* button = new QToolButton(toolbox);
        button->setIcon(QIcon(QString::fromLatin1(item.icon)));
        button->setIconSize(QSize(22, 22));
        button->setToolTip(QString::fromLatin1(item.title));
        button->setAccessibleName(QString::fromLatin1(item.title));
        button->setCheckable(true);
        button->setAutoRaise(true);
        button->setFixedSize(36, 36);
        button->setProperty("actionId", QString::fromLatin1(item.id));
        toolboxLayout->addWidget(button);
        connect(button, &QToolButton::clicked, this,
                [this, id = QString::fromLatin1(item.id)] { setActiveTool(id); });
        if (m_activeTool == QLatin1String(item.id)) button->setChecked(true);
    }
    auto* selectionTools = new QHBoxLayout;
    selectionTools->setSpacing(1);
    auto* clearSelection = new QToolButton(toolbox);
    clearSelection->setText(QStringLiteral("×")); clearSelection->setToolTip(QStringLiteral("Clear selection pixels · Delete"));
    auto* deselect = new QToolButton(toolbox);
    deselect->setText(QStringLiteral("○")); deselect->setToolTip(QStringLiteral("Deselect · Ctrl+D / Esc"));
    for (QToolButton* button : {clearSelection, deselect}) {
        button->setAutoRaise(true); button->setFixedSize(34, 30);
        selectionTools->addWidget(button);
    }
    toolboxLayout->addLayout(selectionTools);
    toolboxLayout->addStretch(1);
    connect(clearSelection, &QToolButton::clicked, this, [this] { runAction(QStringLiteral("CLEAR_SELECTION_PIXELS")); });
    connect(deselect, &QToolButton::clicked, this, [this] { runAction(QStringLiteral("DESELECT")); });
    m_toolboxDock = new QDockWidget(QStringLiteral("Toolbox"), this);
    m_toolboxDock->setObjectName(QStringLiteral("toolboxDock"));
    m_toolboxDock->setFeatures(QDockWidget::DockWidgetMovable | QDockWidget::DockWidgetFloatable);
    m_toolboxDock->setTitleBarWidget(new QWidget(m_toolboxDock));
    m_toolboxDock->setWidget(toolbox);
    m_toolboxDock->setMinimumWidth(48); m_toolboxDock->setMaximumWidth(58);
    addDockWidget(Qt::LeftDockWidgetArea, m_toolboxDock);

    // Layers live in their own right-side dock, no longer combined with the toolbox.
    auto* layers = new QWidget(this);
    auto* layersLayout = new QVBoxLayout(layers);
    layersLayout->setContentsMargins(5, 5, 5, 5);
    m_layerTree = new QTreeWidget(layers);
    m_layerTree->setHeaderLabels({QStringLiteral("Имя"), QStringLiteral("Состояние")});
    m_layerTree->setRootIsDecorated(false);
    m_layerTree->setAlternatingRowColors(true);
    m_layerTree->setMinimumWidth(190);
    layersLayout->addWidget(m_layerTree, 1);
    auto* layerButtons = new QHBoxLayout;
    auto* addLayer = new QPushButton(QStringLiteral("+"), layers);
    auto* removeLayer = new QPushButton(QStringLiteral("−"), layers);
    auto* moveUp = new QPushButton(QStringLiteral("↑"), layers);
    auto* moveDown = new QPushButton(QStringLiteral("↓"), layers);
    for (QPushButton* button : {addLayer, removeLayer, moveUp, moveDown}) button->setMaximumHeight(28);
    layerButtons->addWidget(addLayer); layerButtons->addWidget(removeLayer);
    layerButtons->addWidget(moveUp); layerButtons->addWidget(moveDown);
    layersLayout->addLayout(layerButtons);
    m_layersDock = new QDockWidget(QStringLiteral("Слои"), this);
    m_layersDock->setObjectName(QStringLiteral("layersDock"));
    m_layersDock->setWidget(layers);
    m_layersDock->setMinimumWidth(220);
    addDockWidget(Qt::RightDockWidgetArea, m_layersDock);
    connect(addLayer, &QPushButton::clicked, this, [this] {
        resetEditHistoryForLayerChange();
        const int id = m_canvas->layerStack().addLayer();
        m_canvas->layerStack().setActiveLayer(id);
        m_timeline.addTrack(QStringLiteral("Слой %1").arg(id), id, false);
        m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        rebuildLayerTree(); rebuildTimelineGrid();
    });
    connect(removeLayer, &QPushButton::clicked, this, [this] {
        const int layerId = m_canvas->layerStack().activeLayerId();
        if (m_canvas->layerStack().layerCount() > 1) resetEditHistoryForLayerChange();
        if (!m_canvas->layerStack().removeLayer(layerId)) {
            statusBar()->showMessage(QStringLiteral("Нельзя удалить последний слой"), 2500); return;
        }
        const auto track = std::find_if(m_timeline.tracks().begin(), m_timeline.tracks().end(),
            [layerId](const vt::TimelineModel::Track& t) { return t.layerId == layerId; });
        if (track != m_timeline.tracks().end()) m_timeline.removeTrack(track->id, false);
        m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        rebuildLayerTree(); rebuildTimelineGrid();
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

    // The palette is independent from tool settings and layers, as a dock tab.
    auto* paletteWidget = new QWidget(this);
    auto* paletteLayout = new QVBoxLayout(paletteWidget);
    paletteLayout->setContentsMargins(6, 6, 6, 6);
    auto* colorButton = new QToolButton(paletteWidget);
    colorButton->setText(QStringLiteral("Foreground color"));
    colorButton->setToolButtonStyle(Qt::ToolButtonTextBesideIcon);
    auto applySwatch = [colorButton](const QColor& color) {
        QPixmap swatch(18, 18); swatch.fill(color); colorButton->setIcon(QIcon(swatch));
    };
    applySwatch(m_canvas->paintColor());
    connect(colorButton, &QToolButton::clicked, this, [this, applySwatch] {
        const QColor chosen = QColorDialog::getColor(m_canvas->paintColor(), this, QStringLiteral("Foreground color"));
        if (!chosen.isValid()) return;
        m_canvas->setPaintColor(chosen); applySwatch(chosen);
    });
    paletteLayout->addWidget(colorButton);
    auto* paletteScroll = new QScrollArea(paletteWidget);
    paletteScroll->setWidgetResizable(true);
    paletteScroll->setFrameShape(QFrame::NoFrame);
    auto* swatches = new QWidget(paletteScroll);
    auto* paletteGrid = new QGridLayout(swatches);
    paletteGrid->setContentsMargins(2, 2, 2, 2);
    paletteGrid->setSpacing(4);
    const QColor paletteColors[] = {
        QColor(QStringLiteral("#111318")), QColor(QStringLiteral("#ffffff")), QColor(QStringLiteral("#e53935")),
        QColor(QStringLiteral("#fb8c00")), QColor(QStringLiteral("#fdd835")), QColor(QStringLiteral("#43a047")),
        QColor(QStringLiteral("#1e88e5")), QColor(QStringLiteral("#8e24aa")), QColor(QStringLiteral("#8d6e63")),
        QColor(QStringLiteral("#90a4ae")), QColor(QStringLiteral("#ef9a9a")), QColor(QStringLiteral("#80cbc4")),
    };
    for (int i = 0; i < int(std::size(paletteColors)); ++i) {
        auto* swatch = new QToolButton(swatches);
        swatch->setMinimumSize(28, 28);
        swatch->setSizePolicy(QSizePolicy::Expanding, QSizePolicy::Preferred);
        swatch->setStyleSheet(QStringLiteral("QToolButton { background:%1; border:1px solid #777; padding:0; }")
                                  .arg(paletteColors[i].name()));
        swatch->setToolTip(paletteColors[i].name(QColor::HexRgb));
        connect(swatch, &QToolButton::clicked, this, [this, applySwatch, color = paletteColors[i]] {
            m_canvas->setPaintColor(color); applySwatch(color);
        });
        paletteGrid->addWidget(swatch, i / 4, i % 4);
    }
    paletteScroll->setWidget(swatches);
    paletteLayout->addWidget(paletteScroll, 1);
    m_paletteDock = new QDockWidget(QStringLiteral("Цвета / палитра"), this);
    m_paletteDock->setObjectName(QStringLiteral("paletteDock"));
    m_paletteDock->setWidget(paletteWidget);
    m_paletteDock->setMinimumWidth(220);
    addDockWidget(Qt::RightDockWidgetArea, m_paletteDock);

    // Detailed settings remain reachable in a scrollable tool-options dock. The frequently
    // used controls are mirrored in the compact horizontal Tool Options bar above the canvas.
    auto* settingsWidget = new QWidget(this);
    auto* settingsLayout = new QVBoxLayout(settingsWidget);
    settingsLayout->setContentsMargins(6, 6, 6, 6);
    auto* opacityLabel = new QLabel(QStringLiteral("Непрозрачность активного слоя"), settingsWidget);
    settingsLayout->addWidget(opacityLabel);
    m_layerOpacity = new QSlider(Qt::Horizontal, settingsWidget);
    m_layerOpacity->setRange(0, 100); m_layerOpacity->setValue(100);
    m_layerOpacity->setToolTip(QStringLiteral("Opacity активного слоя"));
    settingsLayout->addWidget(m_layerOpacity);

    auto* fillToleranceLabel = new QLabel(QStringLiteral("Bucket tolerance · 0"), settingsWidget);
    m_fillTolerance = new QSlider(Qt::Horizontal, settingsWidget);
    m_fillTolerance->setObjectName(QStringLiteral("bucketTolerance"));
    m_fillTolerance->setRange(0, 255); m_fillTolerance->setValue(0);
    m_fillTolerance->setToolTip(QStringLiteral("Допуск RGBA, 0–255"));
    settingsLayout->addWidget(fillToleranceLabel); settingsLayout->addWidget(m_fillTolerance);
    connect(m_fillTolerance, &QSlider::valueChanged, this, [fillToleranceLabel](int value) {
        fillToleranceLabel->setText(QStringLiteral("Bucket tolerance · %1").arg(value));
    });
    auto* fillGrowLabel = new QLabel(QStringLiteral("Bucket grow · 0 px"), settingsWidget);
    m_fillGrow = new QSlider(Qt::Horizontal, settingsWidget);
    m_fillGrow->setObjectName(QStringLiteral("bucketGrow"));
    m_fillGrow->setRange(-32, 32); m_fillGrow->setValue(0);
    m_fillGrow->setToolTip(QStringLiteral("Расширение края (>0) / сужение (<0), px"));
    settingsLayout->addWidget(fillGrowLabel); settingsLayout->addWidget(m_fillGrow);
    connect(m_fillGrow, &QSlider::valueChanged, this, [fillGrowLabel](int value) {
        fillGrowLabel->setText(QStringLiteral("Bucket grow · %1 px").arg(value));
    });
    connect(m_layerOpacity, &QSlider::valueChanged, this, [this, opacityLabel](int value) {
        const int id = m_canvas->layerStack().activeLayerId();
        if (m_canvas->layerStack().setOpacity(id, value / 100.0)) {
            opacityLabel->setText(QStringLiteral("Непрозрачность активного слоя · %1 %").arg(value));
            m_canvas->requestFullFrame();
        }
    });
    auto* dither = new QCheckBox(QStringLiteral("Дайзеринг"), settingsWidget);
    connect(dither, &QCheckBox::toggled, m_canvas, &CanvasHostWidget::setDitheringEnabled);
    settingsLayout->addWidget(dither);
    auto* brushScroll = new QScrollArea(settingsWidget);
    brushScroll->setObjectName(QStringLiteral("brushSettingsScroll"));
    brushScroll->setWidgetResizable(true);
    brushScroll->setFrameShape(QFrame::NoFrame);
    brushScroll->setHorizontalScrollBarPolicy(Qt::ScrollBarAsNeeded);
    brushScroll->setVerticalScrollBarPolicy(Qt::ScrollBarAsNeeded);
    brushScroll->setMinimumWidth(0);
    m_brushPanel->setMinimumWidth(0);
    brushScroll->setWidget(m_brushPanel);
    settingsLayout->addWidget(brushScroll, 1);
    m_propertiesDock = new QDockWidget(QStringLiteral("Настройки инструмента"), this);
    m_propertiesDock->setObjectName(QStringLiteral("toolSettingsDock"));
    m_propertiesDock->setWidget(settingsWidget);
    m_propertiesDock->setMinimumWidth(250);
    addDockWidget(Qt::RightDockWidgetArea, m_propertiesDock);

    // Brush/preset browser is a separate tab, not mixed into the old properties panel.
    auto* presetWidget = new QWidget(this);
    auto* presetLayout = new QVBoxLayout(presetWidget);
    presetLayout->setContentsMargins(6, 6, 6, 6);
    auto* presets = new QListWidget(presetWidget);
    presets->setObjectName(QStringLiteral("brushPresetsList"));
    presets->addItem(QStringLiteral("Basic Round"));
    presets->addItem(QStringLiteral("Soft Brush"));
    presets->addItem(QStringLiteral("Smudge"));
    presets->setCurrentRow(0);
    presetLayout->addWidget(presets, 1);
    auto* presetHint = new QLabel(QStringLiteral("Presets edit the active BrushPreset model."), presetWidget);
    presetHint->setWordWrap(true);
    presetLayout->addWidget(presetHint);
    connect(presets, &QListWidget::currentRowChanged, this, [this](int row) {
        if (row < 0 || !m_brushPanel) return;
        auto settings = m_brushPanel->preset().settings();
        if (row == 0) {
            settings.engineMode = vt::BrushEngineMode::Paint;
            settings.hardness = 0.75; settings.flow = 1.0; settings.smudgeStrength = 0.35;
        } else if (row == 1) {
            settings.engineMode = vt::BrushEngineMode::Paint;
            settings.hardness = 0.25; settings.flow = 0.65;
        } else {
            settings.engineMode = vt::BrushEngineMode::Smudge;
            settings.smudgeStrength = 0.6; settings.smudgeLength = 1.0;
        }
        m_brushPanel->setPreset(vt::BrushPreset(settings));
        m_canvas->setBrushPreset(m_brushPanel->preset());
        if (settings.engineMode == vt::BrushEngineMode::Smudge) setActiveTool(QStringLiteral("TOOL_SMUDGE"));
        else if (m_activeTool == QLatin1String("TOOL_SMUDGE")) setActiveTool(QStringLiteral("TOOL_BRUSH"));
    });
    m_brushesDock = new QDockWidget(QStringLiteral("Кисти / пресеты"), this);
    m_brushesDock->setObjectName(QStringLiteral("brushPresetsDock"));
    m_brushesDock->setWidget(presetWidget);
    m_brushesDock->setMinimumWidth(210);
    addDockWidget(Qt::RightDockWidgetArea, m_brushesDock);

    // Diagnostics are opt-in; normal use keeps stroke/job counters out of the canvas status bar.
    auto* diagnosticsWidget = new QWidget(this);
    auto* diagnosticsLayout = new QVBoxLayout(diagnosticsWidget);
    diagnosticsLayout->setContentsMargins(5, 5, 5, 5);
    m_diagnostics = new QLabel(diagnosticsWidget);
    m_diagnostics->setWordWrap(true);
    m_diagnostics->setTextInteractionFlags(Qt::TextSelectableByMouse);
    diagnosticsLayout->addWidget(m_diagnostics);
    diagnosticsLayout->addStretch(1);
    m_diagnosticsDock = new QDockWidget(QStringLiteral("Диагностика (опционально)"), this);
    m_diagnosticsDock->setObjectName(QStringLiteral("diagnosticsDock"));
    m_diagnosticsDock->setWidget(diagnosticsWidget);
    addDockWidget(Qt::RightDockWidgetArea, m_diagnosticsDock);
    m_diagnosticsDock->hide();

    // Exposure-sheet controls are backed by a UI-independent timeline model.
    auto* timeline = new QWidget(this);
    auto* timelineLayout = new QVBoxLayout(timeline);
    timelineLayout->setContentsMargins(8, 4, 8, 4);
    auto* transport = new QHBoxLayout;
    auto makeTransport = [timeline, transport](const QString& label) {
        auto* button = new QToolButton(timeline); button->setText(label); button->setMaximumHeight(26); button->setAutoRaise(true); transport->addWidget(button); return button;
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
    auto* onionRow = new QHBoxLayout;
    auto* onionEnabled = new QCheckBox(QStringLiteral("Onion"), timeline);
    auto* onionKeys = new QCheckBox(QStringLiteral("Только ключи"), timeline);
    auto* onionBefore = new QSpinBox(timeline); onionBefore->setRange(0, 5); onionBefore->setValue(1); onionBefore->setPrefix(QStringLiteral("← "));
    auto* onionAfter = new QSpinBox(timeline); onionAfter->setRange(0, 5); onionAfter->setValue(1); onionAfter->setPrefix(QStringLiteral("→ "));
    auto* onionOpacity = new QSlider(Qt::Horizontal, timeline); onionOpacity->setRange(0, 100); onionOpacity->setValue(38); onionOpacity->setMaximumWidth(110);
    onionRow->addWidget(onionEnabled); onionRow->addWidget(onionBefore); onionRow->addWidget(onionAfter);
    onionRow->addWidget(onionKeys); onionRow->addWidget(new QLabel(QStringLiteral("α"), timeline)); onionRow->addWidget(onionOpacity);
    onionRow->addStretch(1); timelineLayout->addLayout(onionRow);
    m_timeline.addTrack(QStringLiteral("Слой 1"), m_canvas->layerStack().activeLayerId(), false);
    m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
    m_timelineGrid = new QTableWidget(timeline);
    m_timelineGrid->setSelectionMode(QAbstractItemView::SingleSelection);
    m_timelineGrid->setSelectionBehavior(QAbstractItemView::SelectItems);
    m_timelineGrid->horizontalHeader()->setDefaultSectionSize(34);
    m_timelineGrid->verticalHeader()->setDefaultSectionSize(22);
    m_timelineGrid->setMinimumHeight(72);
    timelineLayout->addWidget(m_timelineGrid, 1);
    auto syncTimeline = [this, timelineInfo, play] {
        const QSignalBlocker blocker(m_timelineScrubber);
        m_timelineScrubber->setRange(0, m_timeline.frameCount() - 1);
        m_timelineScrubber->setValue(m_timeline.activeFrame());
        timelineInfo->setText(QStringLiteral("Кадр %1/%2 · In %3 · Out %4 · %5 дорожек")
            .arg(m_timeline.activeFrame() + 1).arg(m_timeline.frameCount())
            .arg(m_timeline.inFrame() + 1).arg(m_timeline.outFrame() + 1).arg(m_timeline.tracks().size()));
        play->setText(play->isChecked() ? QStringLiteral("Ⅱ") : QStringLiteral("▶"));
        rebuildTimelineGrid();
        updateLayerDiagnostics();
    };
    connect(m_timelineGrid, &QTableWidget::cellClicked, this, [this, syncTimeline](int, int frame) {
        if (!m_canvas->strokeRunning() && m_timeline.seek(frame)) m_canvas->setTimelineFrame(&m_timeline, frame); syncTimeline();
    });
    connect(m_timelineScrubber, &QSlider::valueChanged, this, [this, syncTimeline](int frame) {
        if (!m_canvas->strokeRunning() && m_timeline.seek(frame)) m_canvas->setTimelineFrame(&m_timeline, frame); syncTimeline();
    });
    connect(previous, &QToolButton::clicked, this, [this, syncTimeline] {
        const int frame = m_timeline.activeFrame() - 1;
        if (!m_canvas->strokeRunning() && m_timeline.seek(frame)) m_canvas->setTimelineFrame(&m_timeline, frame); syncTimeline();
    });
    connect(next, &QToolButton::clicked, this, [this, syncTimeline] {
        const int frame = m_timeline.activeFrame() + 1;
        if (!m_canvas->strokeRunning() && m_timeline.seek(frame)) m_canvas->setTimelineFrame(&m_timeline, frame); syncTimeline();
    });
    connect(markIn, &QToolButton::clicked, this, [this, syncTimeline] { m_timeline.setInToPlayhead(); syncTimeline(); });
    connect(markOut, &QToolButton::clicked, this, [this, syncTimeline] { m_timeline.setOutToPlayhead(); syncTimeline(); });
    connect(range, &QToolButton::clicked, this, [this, syncTimeline] { m_timeline.selectInOutRange(); syncTimeline(); });
    connect(hold, &QToolButton::clicked, this, [this, syncTimeline] {
        if (!m_canvas->strokeRunning() && m_timeline.holdFrame()) { recordTimelineEdit(); m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame()); } syncTimeline();
    });
    connect(blank, &QToolButton::clicked, this, [this, syncTimeline] {
        if (!m_canvas->strokeRunning() && m_timeline.addBlankFrame()) { recordTimelineEdit(); m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame()); } syncTimeline();
    });
    auto* duplicate = makeTransport(QStringLiteral("Duplicate"));
    connect(duplicate, &QToolButton::clicked, this, [this, syncTimeline] {
        const int sourceFrame = m_timeline.activeFrame();
        if (!m_canvas->strokeRunning() && m_timeline.duplicateFrame()) {
            for (const auto& track : m_timeline.tracks()) {
                const int source = m_timeline.celIdAt(track.id, sourceFrame);
                const int target = m_timeline.celIdAt(track.id, m_timeline.activeFrame());
                if (source > 0 && target > 0 && source != target) m_canvas->layerStack().copyCelSurface(track.layerId, source, target);
            }
            recordTimelineEdit(); m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        } syncTimeline();
    });
    connect(ripple, &QToolButton::clicked, this, [this, syncTimeline] {
        if (!m_canvas->strokeRunning() && m_timeline.rippleDeleteSelection()) { recordTimelineEdit(); m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame()); } syncTimeline();
    });
    connect(addTrack, &QToolButton::clicked, this, [this, syncTimeline] {
        resetEditHistoryForLayerChange();
        const int id = m_canvas->layerStack().addLayer();
        m_canvas->layerStack().setActiveLayer(id);
        m_timeline.addTrack(QStringLiteral("Слой %1").arg(id), id, false);
        m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame()); syncTimeline(); rebuildLayerTree();
    });
    m_playbackTimer = new QTimer(this); m_playbackTimer->setInterval(100);
    connect(play, &QToolButton::toggled, this, [this, syncTimeline](bool playing) {
        if (playing) m_playbackTimer->start(); else m_playbackTimer->stop(); syncTimeline();
    });
    connect(m_playbackTimer, &QTimer::timeout, this, [this, play, syncTimeline] {
        if (m_canvas->strokeRunning()) return;
        if (!m_timeline.advancePlayback(true)) play->setChecked(false);
        else m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        syncTimeline();
    });
    auto* holdShortcut = new QShortcut(QKeySequence(Qt::Key_F5), this);
    connect(holdShortcut, &QShortcut::activated, hold, &QToolButton::click);
    auto updateOnion = [this, onionEnabled, onionBefore, onionAfter, onionOpacity, onionKeys] {
        m_onionSkin.enabled = onionEnabled->isChecked();
        m_onionSkin.before = onionBefore->value(); m_onionSkin.after = onionAfter->value();
        m_onionSkin.opacity = onionOpacity->value() / 100.0f;
        m_onionSkin.keyframesOnly = onionKeys->isChecked();
        m_canvas->setOnionSkinSettings(m_onionSkin);
    };
    connect(onionEnabled, &QCheckBox::toggled, this, updateOnion);
    connect(onionKeys, &QCheckBox::toggled, this, updateOnion);
    connect(onionBefore, qOverload<int>(&QSpinBox::valueChanged), this, updateOnion);
    connect(onionAfter, qOverload<int>(&QSpinBox::valueChanged), this, updateOnion);
    connect(onionOpacity, &QSlider::valueChanged, this, updateOnion);
    syncTimeline(); updateOnion();
    m_timelineDock = new QDockWidget(QStringLiteral("Таймлайн"), this);
    m_timelineDock->setObjectName(QStringLiteral("timelineDock"));
    m_timelineDock->setWidget(timeline);
    m_timelineDock->setFeatures(QDockWidget::DockWidgetMovable | QDockWidget::DockWidgetFloatable |
                                QDockWidget::DockWidgetClosable);
    m_timelineDock->setMinimumHeight(135);
    addDockWidget(Qt::BottomDockWidgetArea, m_timelineDock);

    tabifyDockWidget(m_layersDock, m_propertiesDock);
    tabifyDockWidget(m_propertiesDock, m_brushesDock);
    tabifyDockWidget(m_brushesDock, m_paletteDock);
    m_layersDock->raise();
    resizeDocks({m_layersDock, m_propertiesDock, m_brushesDock, m_paletteDock},
                {250, 250, 250, 250}, Qt::Horizontal);
    resizeDocks({m_timelineDock}, {150}, Qt::Vertical);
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
    updateLayerDiagnostics();
}

void MainWindow::updateLayerDiagnostics() {
    if (!m_canvas) return;
    const auto& layers = m_canvas->layerStack();
    const QString frame = QStringLiteral("%1/%2").arg(m_timeline.activeFrame() + 1).arg(m_timeline.frameCount());
    if (m_statusInfo) {
        m_statusInfo->setText(QStringLiteral("Zoom %1%   ·   Layer %2   ·   Frame %3   ·   Tiles %4")
            .arg(m_canvas->zoom() * 100.0, 0, 'f', 0)
            .arg(layers.activeLayerId()).arg(frame).arg(layers.totalTiles()));
    }
    if (m_diagnostics) {
        m_diagnostics->setText(QStringLiteral("Layers: %1\nTiles: %2\nZoom: %3%\n%4")
            .arg(layers.layerCount()).arg(layers.totalTiles())
            .arg(m_canvas->zoom() * 100.0, 0, 'f', 0).arg(m_canvas->diagnosticsText()));
    }
}

void MainWindow::rebuildTimelineGrid() {
    if (!m_timelineGrid) return;
    const QSignalBlocker blocker(m_timelineGrid);
    const int frames = m_timeline.frameCount();
    m_timelineGrid->setRowCount(int(m_timeline.tracks().size()));
    m_timelineGrid->setColumnCount(frames);
    QStringList headers;
    headers.reserve(frames);
    for (int frame = 0; frame < frames; ++frame) headers << QString::number(frame + 1);
    m_timelineGrid->setHorizontalHeaderLabels(headers);
    QStringList tracks;
    for (const auto& track : m_timeline.tracks()) tracks << track.name;
    m_timelineGrid->setVerticalHeaderLabels(tracks);
    for (int row = 0; row < int(m_timeline.tracks().size()); ++row) {
        const auto& track = m_timeline.tracks()[size_t(row)];
        for (int frame = 0; frame < frames; ++frame) {
            auto* item = new QTableWidgetItem;
            int celId = 0;
            bool isStart = false;
            bool isKeyframe = false;
            for (const auto& cel : track.cels) {
                if (frame >= cel.start && frame < cel.start + cel.length) {
                    celId = cel.id; isStart = (frame == cel.start); isKeyframe = isStart && cel.keyframe; break;
                }
            }
            item->setText(celId == 0 ? QString() : isStart ? (isKeyframe ? QStringLiteral("◆") : QStringLiteral("◦")) : QStringLiteral("━"));
            item->setTextAlignment(Qt::AlignCenter);
            item->setFlags(Qt::ItemIsEnabled | Qt::ItemIsSelectable);
            item->setToolTip(celId == 0 ? QStringLiteral("Пустая экспозиция")
                : QStringLiteral("%1 · cel %2%3").arg(track.name).arg(celId)
                    .arg(isKeyframe ? QStringLiteral(" · ключ") : QStringLiteral(" · удержание")));
            if (frame == m_timeline.activeFrame()) item->setBackground(QColor(0x3c, 0x67, 0x7a));
            else if (celId != 0) item->setBackground(QColor(0x34, 0x35, 0x3e));
            m_timelineGrid->setItem(row, frame, item);
        }
    }
    m_timelineGrid->setCurrentCell(-1, -1);
}

void MainWindow::recordTimelineEdit() {
    m_undoKinds.push_back(true);
    m_redoKinds.clear();
}

void MainWindow::recordStrokeEdit() {
    m_undoKinds.push_back(false);
    m_redoKinds.clear();
}

void MainWindow::ensureActiveExposure() {
    if (!m_canvas) return;
    const int layerId = m_canvas->layerStack().activeLayerId();
    auto track = std::find_if(m_timeline.tracks().begin(), m_timeline.tracks().end(),
        [layerId](const vt::TimelineModel::Track& item) { return item.layerId == layerId; });
    if (track == m_timeline.tracks().end()) {
        m_timeline.addTrack(m_canvas->layerStack().name(layerId), layerId);
        recordTimelineEdit();
    } else if (m_timeline.ensureExposure(track->id, m_timeline.activeFrame())) {
        recordTimelineEdit();
    }
    m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
    rebuildTimelineGrid();
    if (!m_canvas->layerStack().isVisible(layerId) || m_canvas->layerStack().opacity(layerId) <= 0.0) {
        statusBar()->showMessage(QStringLiteral("Внимание: активный слой скрыт или прозрачен — правка сохранится, но не будет видна"), 4500);
    }
}

void MainWindow::resetEditHistoryForLayerChange() {
    m_canvas->clearUndoHistory();
    m_timeline.clearHistory();
    m_undoKinds.clear();
    m_redoKinds.clear();
    statusBar()->showMessage(QStringLiteral("Состав слоёв изменён · история очистена для безопасности буферов"), 3000);
}

bool MainWindow::undoLastEditorAction() {
    if (m_canvas && m_canvas->strokeRunning()) return m_canvas->cancelCurrentStroke();
    if (m_undoKinds.empty()) return m_canvas && m_canvas->undoLastStroke();
    const bool timelineEdit = m_undoKinds.back();
    const bool ok = timelineEdit ? m_timeline.undo() : (m_canvas && m_canvas->undoLastStroke());
    if (!ok) return false;
    m_undoKinds.pop_back();
    m_redoKinds.push_back(timelineEdit);
    if (timelineEdit) m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
    return true;
}

bool MainWindow::redoLastEditorAction() {
    if (m_canvas && m_canvas->strokeRunning()) return false;
    if (m_redoKinds.empty()) return m_canvas && m_canvas->redoStroke();
    const bool timelineEdit = m_redoKinds.back();
    const bool ok = timelineEdit ? m_timeline.redo() : (m_canvas && m_canvas->redoStroke());
    if (!ok) return false;
    m_redoKinds.pop_back();
    m_undoKinds.push_back(timelineEdit);
    if (timelineEdit) m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
    return true;
}

void MainWindow::refreshToolCursor() {
    if (!m_canvas) return;
    const QString displayedTool = m_temporaryEraser.active()
        ? QStringLiteral("TOOL_ERASER") : m_activeTool;
    for (QToolButton* button : findChildren<QToolButton*>()) {
        const QString id = button->property("actionId").toString();
        if (!id.isEmpty()) button->setChecked(id == displayedTool);
    }
    if (!m_temporaryEraser.active() && (m_panActive || m_activeTool == QLatin1String("TOOL_HAND"))) {
        m_canvas->setCursor(m_panActive ? Qt::ClosedHandCursor : Qt::OpenHandCursor);
        return;
    }
    if (!m_temporaryEraser.active() &&
        (m_activeTool == QLatin1String("TOOL_MARQUEE") || m_activeTool == QLatin1String("TOOL_LASSO") ||
         m_activeTool == QLatin1String("TOOL_EYEDROPPER") || m_activeTool == QLatin1String("TOOL_BUCKET"))) {
        m_canvas->setCursor(Qt::CrossCursor);
        return;
    }
    if (!m_temporaryEraser.active() && m_activeTool == QLatin1String("TOOL_ZOOM")) {
        m_canvas->setCursor(Qt::SizeVerCursor);
        return;
    }
    const qreal diameter = qBound<qreal>(6.0, m_brushPanel->preset().settings().dabWidth * m_canvas->viewZoom(), 96.0);
    const int side = qMax(16, qCeil(diameter) + 4);
    QPixmap pixmap(side, side);
    pixmap.fill(Qt::transparent);
    QPainter painter(&pixmap);
    painter.setRenderHint(QPainter::Antialiasing, true);
    const qreal inset = (side - diameter) / 2.0;
    painter.setPen(QPen(Qt::black, 3.0));
    painter.drawEllipse(QRectF(inset, inset, diameter, diameter));
    painter.setPen(QPen(Qt::white, 1.0));
    painter.drawEllipse(QRectF(inset, inset, diameter, diameter));
    const QPoint hotspot(side / 2, side / 2);
    m_canvas->setCursor(QCursor(pixmap, hotspot.x(), hotspot.y()));
}

void MainWindow::refreshTemporaryEraserUi() {
    if (!m_canvas) return;
    const bool active = m_temporaryEraser.active();
    m_canvas->setBlendMode(active || m_activeTool == QLatin1String("TOOL_ERASER")
        ? QStringLiteral("erase") : QStringLiteral("normal"));
    refreshToolCursor();
    if (active) statusBar()->showMessage(QStringLiteral("Временный ластик · отпустите E / верните перо"), 0);
    else statusBar()->showMessage(QStringLiteral("Инструмент: %1").arg(m_activeTool.mid(5).toLower()), 2000);
}

void MainWindow::setActiveTool(const QString& id) {
    if (id != m_activeTool && m_canvas && m_canvas->strokeRunning()) m_canvas->cancelCurrentStroke();
    m_activeTool = id;
    if (m_brushPanel && m_canvas) {
        vt::BrushSpacingSettings settings = m_brushPanel->preset().settings();
        settings.engineMode = id == QLatin1String("TOOL_SMUDGE")
            ? vt::BrushEngineMode::Smudge : vt::BrushEngineMode::Paint;
        m_brushPanel->setPreset(vt::BrushPreset(settings));
        m_canvas->setBrushPreset(m_brushPanel->preset());
    }
    vt::InputRouter::StrokeBinding paint;
    paint.id = QStringLiteral("PAINT"); paint.title = QStringLiteral("Рисование");
    paint.button = Qt::LeftButton; paint.priority = 0;
    vt::InputRouter::StrokeBinding pan;
    pan.id = QStringLiteral("canvas.pan"); pan.title = QStringLiteral("Панорама холста");
    pan.vk = (id == QLatin1String("TOOL_HAND")) ? 0 : 32;
    pan.button = Qt::LeftButton; pan.priority = 10;
    const bool nonPaintingTool = id == QLatin1String("TOOL_HAND") || id == QLatin1String("TOOL_BUCKET") ||
        id == QLatin1String("TOOL_MARQUEE") || id == QLatin1String("TOOL_LASSO");
    m_input.setStrokeShortcuts(nonPaintingTool
        ? QVector<vt::InputRouter::StrokeBinding>{pan}
        : QVector<vt::InputRouter::StrokeBinding>{paint, pan});
    for (QToolButton* button : findChildren<QToolButton*>()) {
        if (button->property("actionId").toString().isEmpty()) continue;
        button->setChecked(button->property("actionId").toString() == id);
    }
    for (QActionGroup* group : findChildren<QActionGroup*>()) {
        for (QAction* action : group->actions())
            if (!action->data().toString().isEmpty()) action->setChecked(action->data().toString() == id);
    }
    if (m_temporaryEraser.active() || id == QLatin1String("TOOL_ERASER")) {
        m_canvas->setBlendMode(QStringLiteral("erase"));
    } else {
        m_canvas->setBlendMode(QStringLiteral("normal"));
        if (id == QLatin1String("TOOL_MARKER")) {
            vt::BrushSpacingSettings settings = m_brushPanel->preset().settings();
            settings.hardness = 1.0;
            settings.flow = 0.85;
            m_brushPanel->setPreset(vt::BrushPreset(settings));
            m_canvas->setBrushPreset(m_brushPanel->preset());
        }
    }
    m_commands->trigger(QStringLiteral("tool.") + id.mid(5).toLower());
    refreshToolCursor();
    if (m_temporaryEraser.active())
        statusBar()->showMessage(QStringLiteral("Временный ластик · отпустите E / верните перо"), 0);
    else
        statusBar()->showMessage(QStringLiteral("Инструмент: %1").arg(id.mid(5).toLower()), 2000);
}

bool MainWindow::runAction(const QString& id) {
    if (id == QLatin1String("SELECT_ALL")) {
        m_canvas->selectionMask().setCanvasBounds(m_canvas->view().visibleCanvasRect());
        m_canvas->selectionMask().selectAll(); m_canvas->requestFullFrame(); return true;
    }
    if (id == QLatin1String("DESELECT")) {
        m_selectionDragging = false; m_lassoPoints.clear(); m_canvas->deselect(); return true;
    }
    if (id == QLatin1String("CLEAR_SELECTION_PIXELS")) {
        ensureActiveExposure();
        const bool changed = m_canvas->clearSelectionPixels();
        statusBar()->showMessage(changed ? QStringLiteral("Выделение очищено · Ctrl+Z отменит")
                                         : QStringLiteral("В выделении нет пикселей для очистки"), 2500);
        return true;
    }
    if (id == QLatin1String("FILL_SELECTION")) {
        ensureActiveExposure();
        QPointF screen = m_canvas->mapFromGlobal(QCursor::pos());
        if (!m_canvas->selectionMask().isEmpty()) {
            const QPoint p = m_canvas->selectionMask().firstSelectedPoint();
            screen = m_canvas->view().canvasToScreen(QPointF(p) + QPointF(0.5, 0.5));
        }
        const bool changed = m_canvas->fillAreaAt(screen, m_fillTolerance->value(), m_fillGrow->value(),
                                                   m_brushPanel->preset().settings().opacity);
        statusBar()->showMessage(changed ? QStringLiteral("Заливка выполнена · Ctrl+Z отменит")
                                         : QStringLiteral("Заливка не изменила пиксели"), 2500);
        return true;
    }
    if (id == QLatin1String("SAVE")) return saveProject(false);
    if (id == QLatin1String("SAVE_AS")) return saveProject(true);
    if (id == QLatin1String("NEW_PROJECT")) return newProject();
    if (id == QLatin1String("OPEN_PSD")) return openProject();
    // Пока это каркас: часть действий уходит в шину команд, остальные честно не выполняются
    // (и об этом сообщается в строке состояния), а не «молча ничего не делают».
    if (id == QLatin1String("CANCEL_TOOL")) {
        if (m_selectionDragging || !m_canvas->selectionMask().isEmpty()) {
            m_selectionDragging = false; m_lassoPoints.clear(); m_canvas->deselect();
            statusBar()->showMessage(QStringLiteral("Выделение снято"), 2000);
            return true;
        }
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
        if (undoLastEditorAction()) {
            statusBar()->showMessage(QStringLiteral("Последнее действие отменено"), 2500);
            return true;
        }
        m_commands->trigger(QStringLiteral("undo"));
        return true;
    }
    if (id == QLatin1String("REDO")) {
        if (redoLastEditorAction()) {
            statusBar()->showMessage(QStringLiteral("Последнее действие повторено"), 2500);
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
    if (id == QLatin1String("BRUSH_SMALLER") || id == QLatin1String("BRUSH_LARGER")) {
        vt::BrushSpacingSettings settings = m_brushPanel->preset().settings();
        const qreal factor = id == QLatin1String("BRUSH_SMALLER") ? 0.8 : 1.25;
        settings.dabWidth = qBound<qreal>(1.0, settings.dabWidth * factor, 500.0);
        settings.dabHeight = qBound<qreal>(1.0, settings.dabHeight * factor, 500.0);
        m_brushPanel->setPreset(vt::BrushPreset(settings));
        m_canvas->setBrushPreset(m_brushPanel->preset());
        return true;
    }
    if (id == QLatin1String("ZOOM_IN") || id == QLatin1String("ZOOM_OUT")) {
        m_canvas->setZoom(m_canvas->viewZoom() * (id == QLatin1String("ZOOM_IN") ? 1.25 : 0.8));
        return true;
    }
    statusBar()->showMessage(QStringLiteral("Действие «%1» ещё не подключено в Qt-оболочке").arg(id), 3000);
    return false;
}

bool MainWindow::textInputActive() const {
    return vt::isTextInputWidget(QApplication::focusWidget());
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

void MainWindow::beginSelectionGesture(const QPointF& screenPos, Qt::KeyboardModifiers modifiers) {
    if (!m_canvas) return;
    auto& selection = m_canvas->selectionMask();
    selection.setCanvasBounds(m_canvas->view().visibleCanvasRect());
    m_selectionStart = m_canvas->view().screenToCanvas(screenPos);
    m_selectionCombine = modifiers.testFlag(Qt::AltModifier) ? vt::SelectionCombineMode::Subtract
        : modifiers.testFlag(Qt::ShiftModifier) ? vt::SelectionCombineMode::Add
                                                : vt::SelectionCombineMode::Replace;
    m_selectionDragging = true;
    m_lassoPoints.clear();
    if (m_activeTool == QLatin1String("TOOL_LASSO")) m_lassoPoints.append(m_selectionStart);
}

void MainWindow::updateSelectionGesture(const QPointF& screenPos) {
    if (!m_selectionDragging || m_activeTool != QLatin1String("TOOL_LASSO")) return;
    const QPointF point = m_canvas->view().screenToCanvas(screenPos);
    if (m_lassoPoints.isEmpty() || QLineF(m_lassoPoints.back(), point).length() >= 1.0)
        m_lassoPoints.append(point);
}

void MainWindow::finishSelectionGesture(const QPointF& screenPos) {
    if (!m_selectionDragging) return;
    const QPointF end = m_canvas->view().screenToCanvas(screenPos);
    if (m_activeTool == QLatin1String("TOOL_MARQUEE")) {
        const QRect rect(QPoint(qFloor(m_selectionStart.x()), qFloor(m_selectionStart.y())),
                         QPoint(qFloor(end.x()), qFloor(end.y())));
        m_canvas->selectionMask().setRect(rect.normalized(), m_selectionCombine);
    } else {
        updateSelectionGesture(screenPos);
        if (m_lassoPoints.size() >= 3) {
            m_canvas->selectionMask().setPolygon(QPolygonF(m_lassoPoints), m_selectionCombine);
        } else {
            const QPoint pixel(qFloor(m_selectionStart.x()), qFloor(m_selectionStart.y()));
            m_canvas->selectionMask().setRect(QRect(pixel, QSize(1, 1)), m_selectionCombine);
        }
    }
    m_selectionDragging = false;
    m_lassoPoints.clear();
    m_canvas->requestFullFrame();
}

bool MainWindow::eventFilter(QObject* watched, QEvent* event) {
    // The native DXGI child can receive tablet events itself; observe all canvas descendants.
    if (event->type() == QEvent::TabletPress || event->type() == QEvent::TabletMove ||
        event->type() == QEvent::TabletRelease) {
        QWidget* target = qobject_cast<QWidget*>(watched);
        for (QWidget* current = target; current; current = current->parentWidget()) {
            if (current == m_canvas) {
                const bool eraserPointer = static_cast<QTabletEvent*>(event)->pointerType() == QPointingDevice::PointerType::Eraser;
                if (m_temporaryEraser.tabletPointerIsEraser(eraserPointer)) refreshTemporaryEraserUi();
                break;
            }
        }
    }
    // Pair keydown/up globally and reset on focus loss, including a focus move into editors.
    if (event->type() == QEvent::FocusOut && m_temporaryEraser.focusLost()) refreshTemporaryEraserUi();
    if (event->type() == QEvent::KeyPress || event->type() == QEvent::KeyRelease) {
        auto* key = static_cast<QKeyEvent*>(event);
        if (key->key() == Qt::Key_E && event->type() == QEvent::KeyRelease &&
            m_temporaryEraser.keyboardHeld()) {
            m_temporaryEraser.keyRelease(key->isAutoRepeat());
            refreshTemporaryEraserUi();
            key->accept();
            return true;
        }
        if (key->key() == Qt::Key_E && event->type() == QEvent::KeyPress &&
            key->modifiers() == Qt::NoModifier && !textInputActive()) {
            m_temporaryEraser.keyPress(key->isAutoRepeat(), false);
            refreshTemporaryEraserUi();
            key->accept();
            return true;
        }
    }

    // The native DXGI child owns a separate HWND. Route events from it and any other
    // canvas descendants through the same matcher instead of assuming the host is receiver.
    QWidget* target = qobject_cast<QWidget*>(watched);
    bool canvasTarget = false;
    for (QWidget* current = target; current; current = current->parentWidget()) {
        if (current == m_canvas) { canvasTarget = true; break; }
    }
    if (canvasTarget) {
        switch (event->type()) {
        case QEvent::KeyPress:
            m_input.setTextInputActive(textInputActive());
            if (m_input.keyPress(static_cast<QKeyEvent*>(event))) return true;
            break;
        case QEvent::KeyRelease:
            if (m_input.keyRelease(static_cast<QKeyEvent*>(event))) return true;
            break;
        case QEvent::MouseButtonPress:
        case QEvent::MouseButtonDblClick: {
            const QPointF pos = eventPosition(event);
            const auto* mouse = static_cast<QMouseEvent*>(event);
            const bool selectionTool = m_activeTool == QLatin1String("TOOL_MARQUEE") ||
                                       m_activeTool == QLatin1String("TOOL_LASSO");
            if (selectionTool && mouse->button() == Qt::LeftButton) {
                if (m_input.mousePress(mouse->button(), event)) return true; // Space+ЛКМ сохраняет панораму.
                beginSelectionGesture(pos, mouse->modifiers());
                return true;
            }
            if (m_activeTool == QLatin1String("TOOL_BUCKET")) {
                if (m_input.mousePress(static_cast<QMouseEvent*>(event))) return true; // Space+ЛКМ остаётся панорамой.
                ensureActiveExposure();
                const qreal opacity = m_brushPanel->preset().settings().opacity;
                const bool changed = m_canvas->fillAreaAt(pos, m_fillTolerance->value(), m_fillGrow->value(), opacity);
                statusBar()->showMessage(changed ? QStringLiteral("Область залита · Ctrl+Z отменит")
                                                 : QStringLiteral("Заливка не изменила пиксели"), 2500);
                return true;
            }
            if (m_activeTool == QLatin1String("TOOL_ZOOM")) {
                const auto* mouse = static_cast<QMouseEvent*>(event);
                m_canvas->zoomAt(pos, mouse->button() == Qt::RightButton ? -1 : 1);
                return true;
            }
            if (m_activeTool == QLatin1String("TOOL_EYEDROPPER")) {
                const QColor sampled = m_canvas->sampleColorAtScreenPos(pos);
                if (sampled.isValid()) m_canvas->setPaintColor(sampled);
                setActiveTool(QStringLiteral("TOOL_BRUSH"));
                return true;
            }
            if (m_input.mousePress(static_cast<QMouseEvent*>(event))) return true;
            break;
        }
        case QEvent::MouseButtonRelease: {
            auto* mouse = static_cast<QMouseEvent*>(event);
            if (m_selectionDragging && mouse->button() == Qt::LeftButton) {
                m_input.mouseRelease(mouse->button(), event);
                finishSelectionGesture(eventPosition(event));
                return true;
            }
            if (m_input.mouseRelease(mouse)) return true;
            break;
        }
        case QEvent::MouseMove:
            if (m_selectionDragging) {
                updateSelectionGesture(eventPosition(event));
                return true;
            }
            if (m_input.pointerMoved(event)) return true;
            break;
        case QEvent::TabletPress:
        case QEvent::TabletRelease: {
            const QPointF pos = eventPosition(event);
            const bool selectionTool = m_activeTool == QLatin1String("TOOL_MARQUEE") ||
                                       m_activeTool == QLatin1String("TOOL_LASSO");
            if (selectionTool && event->type() == QEvent::TabletPress) {
                if (m_input.mousePress(Qt::LeftButton, event)) return true;
                beginSelectionGesture(pos, static_cast<QTabletEvent*>(event)->modifiers());
                return true;
            }
            if (m_selectionDragging && event->type() == QEvent::TabletRelease) {
                m_input.mouseRelease(Qt::LeftButton, event);
                finishSelectionGesture(pos);
                return true;
            }
            if (m_activeTool == QLatin1String("TOOL_BUCKET") && event->type() == QEvent::TabletPress) {
                if (m_input.mousePress(Qt::LeftButton, event)) return true; // Space+перо не теряет панораму.
                ensureActiveExposure();
                const qreal opacity = m_brushPanel->preset().settings().opacity;
                const bool changed = m_canvas->fillAreaAt(pos, m_fillTolerance->value(), m_fillGrow->value(), opacity);
                statusBar()->showMessage(changed ? QStringLiteral("Область залита · Ctrl+Z отменит")
                                                 : QStringLiteral("Заливка не изменила пиксели"), 2500);
                return true;
            }
            if (m_activeTool == QLatin1String("TOOL_ZOOM") && event->type() == QEvent::TabletPress) {
                m_canvas->zoomAt(pos, 1);
                return true;
            }
            if (m_activeTool == QLatin1String("TOOL_EYEDROPPER") && event->type() == QEvent::TabletPress) {
                const QColor sampled = m_canvas->sampleColorAtScreenPos(pos);
                if (sampled.isValid()) m_canvas->setPaintColor(sampled);
                setActiveTool(QStringLiteral("TOOL_BRUSH"));
                return true;
            }
            if (event->type() == QEvent::TabletPress
                    ? m_input.mousePress(Qt::LeftButton, event)
                    : m_input.mouseRelease(Qt::LeftButton, event)) return true;
            break;
        }
        case QEvent::TabletMove:
            if (m_selectionDragging) { updateSelectionGesture(eventPosition(event)); return true; }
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
    if (m_temporaryEraser.focusLost()) refreshTemporaryEraserUi();
    // Krita (KisShortcutMatcher::lostFocusEvent): потеря фокуса завершает долгое действие
    // и очищает состояние, иначе штрих «висит» на отпускании, которое уже не придёт.
    if (m_canvas && m_canvas->strokeRunning()) m_canvas->cancelCurrentStroke();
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
        if (m_temporaryEraser.focusLost()) refreshTemporaryEraserUi();
        if (m_canvas && m_canvas->strokeRunning()) m_canvas->cancelCurrentStroke();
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
    case QEvent::MouseMove: {
        const auto* mouse = static_cast<QMouseEvent*>(event);
        return m_canvas ? mouse->globalPosition() - QPointF(m_canvas->mapToGlobal(QPoint(0, 0))) : mouse->position();
    }
    case QEvent::TabletPress:
    case QEvent::TabletMove:
    case QEvent::TabletRelease: {
        const auto* tablet = static_cast<QTabletEvent*>(event);
        return m_canvas ? tablet->globalPosition() - QPointF(m_canvas->mapToGlobal(QPoint(0, 0))) : tablet->position();
    }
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
        // Resolve/create the active layer's exposure before the stroke memento is captured.
        ensureActiveExposure();
        // Матчер решил, что это штрих: холст ставит init-джоб в очередь штрихов (Блок 4).
        if (m_canvas) m_canvas->beginStrokeAt(pos, eventPressure(event));
        updateLayerDiagnostics();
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
        updateLayerDiagnostics();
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
            refreshToolCursor();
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
        refreshToolCursor();
    }
}

bool MainWindow::saveProject(bool saveAs) {
    QString path = m_projectPath;
    if (saveAs || path.isEmpty()) {
        path = QFileDialog::getSaveFileName(this, QStringLiteral("Сохранить проект"), path,
                                            QStringLiteral("VibeToon Qt project (*.vtp)"));
        if (path.isEmpty()) return false;
        if (!path.endsWith(QStringLiteral(".vtp"), Qt::CaseInsensitive)) path += QStringLiteral(".vtp");
    }
    QString error;
    if (!vt::ProjectIO::saveProject(path, m_canvas->layerStack(), m_timeline, m_onionSkin, &error)) {
        QMessageBox::warning(this, QStringLiteral("Сохранение не удалось"), error);
        return false;
    }
    m_projectPath = path;
    statusBar()->showMessage(QStringLiteral("Проект сохранён: %1").arg(path), 4000);
    return true;
}

bool MainWindow::openProject() {
    const QString path = QFileDialog::getOpenFileName(this, QStringLiteral("Открыть проект или PSD"), {},
        QStringLiteral("VibeToon project (*.vtp);;PSD image (*.psd);;All files (*)"));
    if (path.isEmpty()) return false;
    if (QFileInfo(path).suffix().compare(QStringLiteral("vtp"), Qt::CaseInsensitive) == 0) {
        resetEditHistoryForLayerChange();
        QString error;
        int activeLayer = -1;
        if (!vt::ProjectIO::loadProject(path, m_canvas->layerStack(), m_timeline, m_onionSkin, &activeLayer, &error)) {
            QMessageBox::warning(this, QStringLiteral("Открытие не удалось"), error);
            return false;
        }
        m_canvas->layerStack().setActiveLayer(activeLayer);
        m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        m_canvas->setOnionSkinSettings(m_onionSkin);
        m_timelineScrubber->setRange(0, m_timeline.frameCount() - 1);
        m_timelineScrubber->setValue(m_timeline.activeFrame());
        m_projectPath = path;
        rebuildLayerTree();
        rebuildTimelineGrid();
        m_canvas->requestFullFrame();
        statusBar()->showMessage(QStringLiteral("Проект открыт: %1").arg(path), 4000);
        return true;
    }

    QImageReader reader(path);
    reader.setAutoTransform(true);
    const QImage image = reader.read();
    if (image.isNull()) {
        QMessageBox::warning(this, QStringLiteral("PSD import"),
            QStringLiteral("Qt не смог прочитать PSD: %1").arg(reader.errorString()));
        return false;
    }
    newProject();
    m_canvas->surface().loadImage(image);
    m_canvas->requestFullFrame();
    statusBar()->showMessage(QStringLiteral("PSD прочитан как сведённый растр (%1×%2); PSD-слои/имена/opacity/blend не импортированы")
                                 .arg(image.width()).arg(image.height()), 7000);
    return true;
}

bool MainWindow::newProject() {
    resetEditHistoryForLayerChange();
    m_canvas->layerStack().reset();
    QJsonObject blank;
    blank.insert(QStringLiteral("frameCount"), 1);
    blank.insert(QStringLiteral("activeFrame"), 0);
    blank.insert(QStringLiteral("inFrame"), 0);
    blank.insert(QStringLiteral("outFrame"), 0);
    blank.insert(QStringLiteral("selectionAnchor"), 0);
    blank.insert(QStringLiteral("selection"), QJsonArray{0});
    blank.insert(QStringLiteral("tracks"), QJsonArray{});
    m_timeline.fromJson(blank);
    const int layerId = m_canvas->layerStack().activeLayerId();
    m_timeline.addTrack(QStringLiteral("Слой 1"), layerId, false);
    m_onionSkin = vt::OnionSkinSettings{};
    m_canvas->setTimelineFrame(&m_timeline, 0);
    m_canvas->setOnionSkinSettings(m_onionSkin);
    m_timelineScrubber->setRange(0, 0);
    m_timelineScrubber->setValue(0);
    m_projectPath.clear();
    rebuildLayerTree();
    rebuildTimelineGrid();
    m_canvas->requestFullFrame();
    statusBar()->showMessage(QStringLiteral("Создан новый проект"), 2500);
    return true;
}

bool MainWindow::exportFrames() {
    const QString directory = QFileDialog::getExistingDirectory(this, QStringLiteral("Каталог PNG sequence"));
    if (directory.isEmpty()) return false;
    QString error;
    if (!vt::ProjectIO::exportPngSequence(directory, m_canvas->layerStack(), m_timeline, &error)) {
        QMessageBox::warning(this, QStringLiteral("Экспорт не удался"), error);
        return false;
    }
    statusBar()->showMessage(QStringLiteral("PNG sequence сохранена: %1").arg(directory), 4000);
    return true;
}

bool MainWindow::exportVideoOrGif() {
    const QString path = QFileDialog::getSaveFileName(this, QStringLiteral("Экспорт видео или GIF"), {},
        QStringLiteral("GIF (*.gif);;MP4 video (*.mp4)"));
    if (path.isEmpty()) return false;
    QString error;
    if (!vt::ProjectIO::exportEncoded(path, m_canvas->layerStack(), m_timeline, 12, &error)) {
        QMessageBox::warning(this, QStringLiteral("Экспорт encoder"), error);
        return false;
    }
    statusBar()->showMessage(QStringLiteral("Анимация экспортирована: %1").arg(path), 4000);
    return true;
}

void MainWindow::buildMenus() {
    auto* file = menuBar()->addMenu(QStringLiteral("Файл"));
    file->addAction(QStringLiteral("Новый проект"), this, [this] { newProject(); });
    file->addAction(QStringLiteral("Открыть проект / PSD…"), this, [this] { openProject(); });
    file->addAction(QStringLiteral("Сохранить проект"), this, [this] { saveProject(false); });
    file->addAction(QStringLiteral("Сохранить проект как…"), this, [this] { saveProject(true); });
    file->addSeparator();
    file->addAction(QStringLiteral("Экспорт PNG sequence…"), this, [this] { exportFrames(); });
    file->addAction(QStringLiteral("Экспорт видео / GIF через ffmpeg…"), this, [this] { exportVideoOrGif(); });
    file->addSeparator();
    file->addAction(QStringLiteral("Экспорт PSD (недоступно)"), this, [this] {
        QMessageBox::information(this, QStringLiteral("PSD export"),
            QStringLiteral("PSD layer export не подключён: Qt-порт пока не имеет PSD document backend.\n"
                           "Сохраните проект в собственный формат или экспортируйте PNG sequence."));
    });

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
    if (m_toolboxDock) window->addAction(m_toolboxDock->toggleViewAction());
    if (m_layersDock) window->addAction(m_layersDock->toggleViewAction());
    if (m_brushesDock) window->addAction(m_brushesDock->toggleViewAction());
    if (m_paletteDock) window->addAction(m_paletteDock->toggleViewAction());
    if (m_propertiesDock) window->addAction(m_propertiesDock->toggleViewAction());
    if (m_diagnosticsDock) window->addAction(m_diagnosticsDock->toggleViewAction());
    if (m_timelineDock) window->addAction(m_timelineDock->toggleViewAction());
}

void MainWindow::buildStatusBar() {
    statusBar()->setSizeGripEnabled(false);
    statusBar()->setMaximumHeight(25);
    m_statusInfo = new QLabel(this);
    m_statusInfo->setObjectName(QStringLiteral("canvasStatusInfo"));
    m_statusInfo->setMinimumWidth(0);
    statusBar()->addPermanentWidget(m_statusInfo, 1);
    updateLayerDiagnostics();
    connect(m_canvas, &CanvasHostWidget::gestureChanged, this, [this](bool active) {
        m_canvas->setStatusText(active ? QStringLiteral("жест: только последний кадр")
                                       : QStringLiteral("жест закончился: полный кадр"));
    });
    connect(m_canvas, &CanvasHostWidget::settledSizeChanged, this, [this](int width, int height) {
        statusBar()->showMessage(QStringLiteral("Размер устоялся: %1x%2 — можно пересоздавать буферы").arg(width).arg(height), 2500);
    });
}

void MainWindow::closeEvent(QCloseEvent* event) {
    saveStudioSettings();
    // Закрываем жест до разрушения Qt/DXGI HWND и отключаем нативный фильтр до выхода.
    if (m_canvas && m_canvas->strokeRunning()) m_canvas->cancelCurrentStroke();
    if (m_sessionFilter) QApplication::instance()->removeNativeEventFilter(m_sessionFilter);
    QMainWindow::closeEvent(event);
}
