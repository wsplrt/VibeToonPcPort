// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "MainWindow.h"

#include "BrushSettingsPanel.h"
#include "CanvasHostWidget.h"
#include "CommandBus.h"
#include "ProjectIO.h"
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
#include <QTableWidget>
#include <QHeaderView>

#include <algorithm>
#include <cmath>
#include <iterator>
#include <QCheckBox>
#include <QCloseEvent>
#include <QColorDialog>
#include <QComboBox>
#include <QCursor>
#include <QEvent>
#include <QFileDialog>
#include <QFileInfo>
#include <QFocusEvent>
#include <QImageReader>
#include <QInputDialog>
#include <QJsonArray>
#include <QJsonObject>
#include <QKeyEvent>
#include <QLabel>
#include <QLineEdit>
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
#include <QTabletEvent>
#include <QToolButton>
#include <QTimer>
#include <QShortcut>
#include <QTextEdit>
#include <QPlainTextEdit>
#include <QTemporaryDir>
#include <QTouchEvent>
#include <QVBoxLayout>
#include <QWheelEvent>
#include <QtMath>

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
    m_lastAppliedBrushPreset = m_brushPanel->preset();
    connect(m_brushPanel, &vt::BrushSettingsPanel::presetChanged, this, [this](const vt::BrushPreset& preset) {
        applyBrushPreset(preset);
        const QString tool = preset.settings().tool;
        const QString target = tool == QLatin1String("MARKER") ? QStringLiteral("TOOL_MARKER")
            : tool == QLatin1String("ERASER") ? QStringLiteral("TOOL_ERASER") : QStringLiteral("TOOL_BRUSH");
        if (target != m_activeTool) setActiveTool(target);
    });
    connect(m_brushPanel, &vt::BrushSettingsPanel::statusMessage, this, [this](const QString& message) {
        statusBar()->showMessage(message, 4000);
    });
    applyBrushPreset(m_brushPanel->preset());
    connect(m_canvas, &CanvasHostWidget::viewChanged, this, [this](qreal) { refreshToolCursor(); });

    buildStudioDocks();
    buildMenus();
    buildStatusBar();
    connect(m_canvas, &CanvasHostWidget::strokeCommitted, this, &MainWindow::recordStrokeEdit);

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
    refreshToolCursor();
    // The application filter sees key releases even when a child owns focus; this is
    // essential for a held modifier to unwind when focus moves to docks or text fields.
    QApplication::instance()->installEventFilter(this);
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
        {"TOOL_SELECT", "Выделение"},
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
        const auto before = captureProjectSnapshot();
        if (!before) return;
        prepareHistoryForSnapshotMutation();
        const int id = m_canvas->layerStack().addLayer();
        m_canvas->layerStack().setActiveLayer(id);
        m_timeline.addTrack(QStringLiteral("Слой %1").arg(id), id, false);
        m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        rebuildLayerTree(); rebuildTimelineGrid();
        const auto after = captureProjectSnapshot();
        if (!after) { restoreProjectSnapshot(before); return; }
        recordHistoryAction({QStringLiteral("Добавление слоя"),
            [this, before] { return restoreProjectSnapshot(before); },
            [this, after] { return restoreProjectSnapshot(after); }});
    });
    connect(removeLayer, &QPushButton::clicked, this, [this] {
        const int layerId = m_canvas->layerStack().activeLayerId();
        if (m_canvas->layerStack().layerCount() <= 1) {
            statusBar()->showMessage(QStringLiteral("Нельзя удалить последний слой"), 2500);
            return;
        }
        const auto before = captureProjectSnapshot();
        if (!before) return;
        prepareHistoryForSnapshotMutation();
        if (!m_canvas->layerStack().removeLayer(layerId)) {
            statusBar()->showMessage(QStringLiteral("Не удалось удалить слой"), 2500); return;
        }
        const auto track = std::find_if(m_timeline.tracks().begin(), m_timeline.tracks().end(),
            [layerId](const vt::TimelineModel::Track& t) { return t.layerId == layerId; });
        if (track != m_timeline.tracks().end()) m_timeline.removeTrack(track->id, false);
        m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        rebuildLayerTree(); rebuildTimelineGrid();
        const auto after = captureProjectSnapshot();
        if (!after) { restoreProjectSnapshot(before); return; }
        recordHistoryAction({QStringLiteral("Удаление слоя"),
            [this, before] { return restoreProjectSnapshot(before); },
            [this, after] { return restoreProjectSnapshot(after); }});
    });
    auto moveLayerWithHistory = [this](int delta) {
        const int id = m_canvas->layerStack().activeLayerId();
        if (!m_canvas->layerStack().moveLayer(id, delta)) return;
        rebuildLayerTree();
        m_canvas->requestFullFrame();
        recordHistoryAction({QStringLiteral("Порядок слоёв"),
            [this, id, delta] {
                const bool changed = m_canvas->layerStack().moveLayer(id, -delta);
                if (changed) { rebuildLayerTree(); m_canvas->requestFullFrame(); }
                return changed;
            },
            [this, id, delta] {
                const bool changed = m_canvas->layerStack().moveLayer(id, delta);
                if (changed) { rebuildLayerTree(); m_canvas->requestFullFrame(); }
                return changed;
            }});
    };
    connect(moveUp, &QPushButton::clicked, this, [moveLayerWithHistory] { moveLayerWithHistory(1); });
    connect(moveDown, &QPushButton::clicked, this, [moveLayerWithHistory] { moveLayerWithHistory(-1); });
    connect(m_layerTree, &QTreeWidget::itemChanged, this, [this](QTreeWidgetItem* item, int column) {
        const int id = item->data(0, Qt::UserRole).toInt();
        if (column == 0) {
            const QString beforeName = m_canvas->layerStack().name(id);
            const QString afterName = item->text(0).trimmed().left(96);
            if (!afterName.isEmpty() && beforeName != afterName && m_canvas->layerStack().setName(id, afterName)) {
                rebuildLayerTree();
                m_canvas->requestFullFrame();
                recordHistoryAction({QStringLiteral("Имя слоя"),
                    [this, id, beforeName] {
                        const bool changed = m_canvas->layerStack().setName(id, beforeName);
                        if (changed) { rebuildLayerTree(); m_canvas->requestFullFrame(); }
                        return changed;
                    },
                    [this, id, afterName] {
                        const bool changed = m_canvas->layerStack().setName(id, afterName);
                        if (changed) { rebuildLayerTree(); m_canvas->requestFullFrame(); }
                        return changed;
                    }});
            } else if (beforeName != afterName) {
                rebuildLayerTree();
            }
        }
        if (column == 1) { rebuildLayerTree(); return; }
        const bool before = m_canvas->layerStack().isVisible(id);
        const bool after = item->checkState(0) == Qt::Checked;
        if (before == after) return;
        applyLayerVisibility(id, after);
        recordHistoryAction({QStringLiteral("Видимость слоя"),
            [this, id, before] { applyLayerVisibility(id, before); return true; },
            [this, id, after] { applyLayerVisibility(id, after); return true; }});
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
    colorButton->setObjectName(QStringLiteral("paintColorButton"));
    colorButton->setText(QStringLiteral("Цвет кисти"));
    colorButton->setToolButtonStyle(Qt::ToolButtonTextBesideIcon);
    auto applySwatch = [colorButton](const QColor& color) {
        QPixmap swatch(18, 18); swatch.fill(color); colorButton->setIcon(QIcon(swatch));
    };
    applySwatch(m_canvas->paintColor());
    auto setPaintColorWithHistory = [this, applySwatch](const QColor& color) {
        const QColor before = m_canvas->paintColor();
        if (!color.isValid() || color == before) return;
        m_canvas->setPaintColor(color);
        applySwatch(color);
        recordHistoryAction({QStringLiteral("Цвет кисти"),
            [this, before, applySwatch] { m_canvas->setPaintColor(before); applySwatch(before); return true; },
            [this, color, applySwatch] { m_canvas->setPaintColor(color); applySwatch(color); return true; }});
    };
    connect(colorButton, &QToolButton::clicked, this, [this, setPaintColorWithHistory] {
        const QColor chosen = QColorDialog::getColor(m_canvas->paintColor(), this, QStringLiteral("Цвет кисти"));
        if (chosen.isValid()) setPaintColorWithHistory(chosen);
    });
    propLayout->addWidget(colorButton);
    auto* palette = new QWidget(properties);
    auto* paletteGrid = new QGridLayout(palette);
    paletteGrid->setContentsMargins(0, 0, 0, 0);
    const QColor paletteColors[] = {
        QColor(QStringLiteral("#111318")), QColor(QStringLiteral("#ffffff")), QColor(QStringLiteral("#e53935")),
        QColor(QStringLiteral("#fb8c00")), QColor(QStringLiteral("#fdd835")), QColor(QStringLiteral("#43a047")),
        QColor(QStringLiteral("#1e88e5")), QColor(QStringLiteral("#8e24aa")), QColor(QStringLiteral("#8d6e63")),
        QColor(QStringLiteral("#90a4ae")),
    };
    for (int i = 0; i < int(std::size(paletteColors)); ++i) {
        auto* swatch = new QToolButton(palette);
        swatch->setFixedSize(24, 24);
        swatch->setStyleSheet(QStringLiteral("QToolButton { background:%1; border:1px solid #777; padding:0; }")
                                  .arg(paletteColors[i].name()));
        swatch->setToolTip(paletteColors[i].name(QColor::HexRgb));
        connect(swatch, &QToolButton::clicked, this, [setPaintColorWithHistory, color = paletteColors[i]] {
            setPaintColorWithHistory(color);
        });
        paletteGrid->addWidget(swatch, i / 5, i % 5);
    }
    propLayout->addWidget(palette);
    auto* blend = new QComboBox(properties);
    blend->addItems(m_canvas->availableBlendModes()); blend->setCurrentText(m_canvas->blendMode());
    connect(blend, &QComboBox::currentTextChanged, this, [this, blend](const QString& mode) {
        const int id = m_canvas->layerStack().activeLayerId();
        const QString before = m_canvas->layerStack().blendMode(id);
        if (before == mode) return;
        applyLayerBlendMode(id, mode);
        recordHistoryAction({QStringLiteral("Режим смешивания слоя"),
            [this, blend, id, before] {
                applyLayerBlendMode(id, before);
                const QSignalBlocker blocker(blend); blend->setCurrentText(before);
                return true;
            },
            [this, blend, id, mode] {
                applyLayerBlendMode(id, mode);
                const QSignalBlocker blocker(blend); blend->setCurrentText(mode);
                return true;
            }});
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
        const qreal before = m_canvas->layerStack().opacity(id);
        const qreal after = value / 100.0;
        if (qFuzzyCompare(before + 1.0, after + 1.0)) return;
        applyLayerOpacity(id, after);
        opacityLabel->setText(QStringLiteral("Непрозрачность активного слоя · %1 %").arg(value));
        recordHistoryAction({QStringLiteral("Непрозрачность слоя"),
            [this, opacityLabel, id, before] {
                applyLayerOpacity(id, before);
                opacityLabel->setText(QStringLiteral("Непрозрачность активного слоя · %1 %")
                                          .arg(qRound(before * 100.0)));
                return true;
            },
            [this, opacityLabel, id, after] {
                applyLayerOpacity(id, after);
                opacityLabel->setText(QStringLiteral("Непрозрачность активного слоя · %1 %")
                                          .arg(qRound(after * 100.0)));
                return true;
            }});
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
        item->setFlags(item->flags() | Qt::ItemIsUserCheckable | Qt::ItemIsSelectable | Qt::ItemIsEnabled |
                       Qt::ItemIsEditable);
        item->setCheckState(0, layer->visible ? Qt::Checked : Qt::Unchecked);
        if (layer->id == layers.activeLayerId()) m_layerTree->setCurrentItem(item);
    }
    if (m_diagnostics) m_diagnostics->setText(QStringLiteral("Слои: %1 · тайлы: %2 · зум: %3 %")
        .arg(layers.layerCount()).arg(layers.totalTiles()).arg(m_canvas->zoom() * 100.0, 0, 'f', 0));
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
    // A newly applied edit invalidates redo in every subsystem, not just TimelineModel.
    if (m_canvas) m_canvas->clearRedoHistory();
    m_redoHistory.clear();
    recordHistoryAction({QStringLiteral("Изменение таймлайна"),
        [this] {
            if (!m_timeline.undo()) return false;
            m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
            rebuildTimelineGrid();
            return true;
        },
        [this] {
            if (!m_timeline.redo()) return false;
            m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
            rebuildTimelineGrid();
            return true;
        }});
}

void MainWindow::recordStrokeEdit() {
    // Undo of a previous timeline operation must not remain redoable after a new stroke.
    m_timeline.clearRedoHistory();
    m_redoHistory.clear();
    recordHistoryAction({QStringLiteral("Штрих"),
        [this] { return m_canvas && m_canvas->undoLastStroke(); },
        [this] { return m_canvas && m_canvas->redoStroke(); }});
}

void MainWindow::recordHistoryAction(HistoryAction action) {
    if (!action.undo || !action.redo) return;
    if (m_canvas) m_canvas->clearRedoHistory();
    m_timeline.clearRedoHistory();
    m_redoHistory.clear();
    m_undoHistory.push_back(std::move(action));
}

void MainWindow::applyLayerVisibility(int layerId, bool visible) {
    if (!m_canvas->layerStack().setVisible(layerId, visible)) return;
    rebuildLayerTree();
    m_canvas->requestFullFrame();
}

void MainWindow::applyLayerOpacity(int layerId, qreal opacity) {
    if (!m_canvas->layerStack().setOpacity(layerId, opacity)) return;
    if (layerId == m_canvas->layerStack().activeLayerId() && m_layerOpacity) {
        const QSignalBlocker blocker(m_layerOpacity);
        m_layerOpacity->setValue(qRound(opacity * 100.0));
    }
    rebuildLayerTree();
    m_canvas->requestFullFrame();
}

void MainWindow::applyLayerBlendMode(int layerId, const QString& blendMode) {
    if (!m_canvas->layerStack().setBlendMode(layerId, blendMode)) return;
    m_canvas->requestFullFrame();
}

void MainWindow::applyBrushPreset(const vt::BrushPreset& preset) {
    const vt::BrushPreset before = m_lastAppliedBrushPreset;
    const auto apply = [this](const vt::BrushPreset& value) {
        m_canvas->setBrushPreset(value);
        m_canvas->setStabilizerEnabled(value.settings().stabilizerEnabled);
        m_canvas->setStabilizerSmoothing(1 + qRound(value.settings().stabilizerStrength * 19.0));
        m_lastAppliedBrushPreset = value;
        const QString tool = value.settings().tool == QLatin1String("MARKER") ? QStringLiteral("TOOL_MARKER")
            : value.settings().tool == QLatin1String("ERASER") ? QStringLiteral("TOOL_ERASER") : QStringLiteral("TOOL_BRUSH");
        if (m_activeTool != tool) setActiveTool(tool);
        refreshToolCursor();
    };
    apply(preset);
    if (before.toXml() == preset.toXml()) return;
    recordHistoryAction({QStringLiteral("Настройки кисти"),
        [this, before, apply] {
            m_brushPanel->setPreset(before);
            apply(before);
            return true;
        },
        [this, preset, apply] {
            m_brushPanel->setPreset(preset);
            apply(preset);
            return true;
        }});
}

std::shared_ptr<MainWindow::ProjectSnapshot> MainWindow::captureProjectSnapshot() {
    auto snapshot = std::make_shared<ProjectSnapshot>();
    snapshot->storage = std::make_shared<QTemporaryDir>();
    if (!snapshot->storage->isValid()) return {};
    snapshot->path = snapshot->storage->filePath(QStringLiteral("history.vtp"));
    const vt::BrushPreset brush = m_brushPanel->preset();
    const QColor color = m_canvas->paintColor();
    QString error;
    if (!vt::ProjectIO::saveProject(snapshot->path, m_canvas->layerStack(), m_timeline,
                                    m_onionSkin, &error, &brush, &color)) {
        statusBar()->showMessage(QStringLiteral("Не удалось сохранить снимок Undo: %1").arg(error), 5000);
        return {};
    }
    return snapshot;
}

bool MainWindow::restoreProjectSnapshot(const std::shared_ptr<ProjectSnapshot>& snapshot) {
    if (!snapshot || !snapshot->storage || !snapshot->storage->isValid()) return false;
    // Release mementos before ProjectIO replaces TileSurface owners.
    m_canvas->clearUndoHistory();
    m_timeline.clearHistory();
    QString error;
    int activeLayer = -1;
    vt::BrushPreset brush = m_brushPanel->preset();
    QColor color = m_canvas->paintColor();
    if (!vt::ProjectIO::loadProject(snapshot->path, m_canvas->layerStack(), m_timeline,
                                    m_onionSkin, &activeLayer, &error, &brush, &color)) {
        statusBar()->showMessage(QStringLiteral("Не удалось восстановить снимок Undo: %1").arg(error), 5000);
        return false;
    }
    m_canvas->layerStack().setActiveLayer(activeLayer);
    m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
    m_brushPanel->setPreset(brush);
    m_lastAppliedBrushPreset = brush;
    applyBrushPreset(brush);
    m_canvas->setPaintColor(color);
    if (auto* colorButton = findChild<QToolButton*>(QStringLiteral("paintColorButton"))) {
        QPixmap swatch(18, 18);
        swatch.fill(color);
        colorButton->setIcon(QIcon(swatch));
    }
    m_canvas->setOnionSkinSettings(m_onionSkin);
    m_timelineScrubber->setRange(0, m_timeline.frameCount() - 1);
    m_timelineScrubber->setValue(m_timeline.activeFrame());
    rebuildLayerTree();
    rebuildTimelineGrid();
    m_canvas->requestFullFrame();
    return true;
}

bool MainWindow::moveSelectionPixels(const QRect& sourceRect, const QPoint& delta) {
    if (!m_canvas || m_canvas->strokeRunning() || sourceRect.isEmpty() || delta.isNull()) return false;
    const auto before = captureProjectSnapshot();
    if (!before) return false;
    prepareHistoryForSnapshotMutation();
    if (!m_canvas->surface().movePixels(sourceRect, delta)) {
        restoreProjectSnapshot(before);
        return false;
    }
    const QRect movedRect = sourceRect.translated(delta);
    const auto after = captureProjectSnapshot();
    if (!after) {
        restoreProjectSnapshot(before);
        return false;
    }
    m_selectionRect = movedRect;
    m_canvas->setSelectionRect(QRectF(m_selectionRect));
    m_canvas->requestFullFrame();
    recordHistoryAction({QStringLiteral("Перемещение выделения"),
        [this, before, sourceRect] {
            if (!restoreProjectSnapshot(before)) return false;
            m_selectionRect = sourceRect;
            m_canvas->setSelectionRect(QRectF(m_selectionRect));
            return true;
        },
        [this, after, movedRect] {
            if (!restoreProjectSnapshot(after)) return false;
            m_selectionRect = movedRect;
            m_canvas->setSelectionRect(QRectF(m_selectionRect));
            return true;
        }});
    return true;
}

void MainWindow::beginSelectionGesture(const QPointF& screenPos) {
    if (!m_canvas) return;
    const QPointF canvasPos = m_canvas->view().screenToCanvas(screenPos);
    m_selectionBeforeGesture = m_selectionRect;
    m_selectionStart = canvasPos;
    m_selectionMoveDelta = QPoint();
    if (!m_selectionRect.isEmpty() && m_selectionRect.contains(canvasPos.toPoint())) {
        m_selectionMoving = true;
        m_selectionDrawing = false;
    } else {
        m_selectionDrawing = true;
        m_selectionMoving = false;
        m_selectionRect = QRect();
        m_canvas->setSelectionRect(QRectF());
    }
}

void MainWindow::updateSelectionGesture(const QPointF& screenPos) {
    if (!m_canvas) return;
    const QPointF canvasPos = m_canvas->view().screenToCanvas(screenPos);
    if (m_selectionDrawing) {
        m_selectionRect = QRectF(m_selectionStart, canvasPos).normalized().toAlignedRect();
        m_canvas->setSelectionRect(QRectF(m_selectionRect));
    } else if (m_selectionMoving) {
        m_selectionMoveDelta = QPoint(qRound(canvasPos.x() - m_selectionStart.x()),
                                      qRound(canvasPos.y() - m_selectionStart.y()));
        m_canvas->setSelectionRect(QRectF(m_selectionRect.translated(m_selectionMoveDelta)));
    }
}

void MainWindow::finishSelectionGesture(const QPointF& screenPos) {
    updateSelectionGesture(screenPos);
    if (m_selectionMoving && !m_selectionMoveDelta.isNull()) {
        const QRect previous = m_selectionRect;
        if (!moveSelectionPixels(previous, m_selectionMoveDelta)) {
            m_canvas->setSelectionRect(QRectF(previous));
            statusBar()->showMessage(QStringLiteral("Не удалось переместить выбранные пиксели"), 3000);
        }
    }
    m_selectionDrawing = false;
    m_selectionMoving = false;
    m_selectionMoveDelta = QPoint();
    if (m_canvas) m_canvas->setSelectionRect(QRectF(m_selectionRect));
}

void MainWindow::clearUnsafeHistoryForLayerStructure() {
    const auto unsafe = [](const HistoryAction& action) {
        return action.label == QLatin1String("Штрих") ||
               action.label == QLatin1String("Изменение таймлайна");
    };
    std::erase_if(m_undoHistory, unsafe);
    std::erase_if(m_redoHistory, unsafe);
}

void MainWindow::prepareHistoryForSnapshotMutation() {
    clearUnsafeHistoryForLayerStructure();
    m_redoHistory.clear();
    m_canvas->clearUndoHistory();
    m_timeline.clearHistory();
}

void MainWindow::resetEditHistoryForLayerChange() {
    m_canvas->clearUndoHistory();
    m_timeline.clearHistory();
    m_undoHistory.clear();
    m_redoHistory.clear();
    statusBar()->showMessage(QStringLiteral("Состав слоёв изменён · история очистена для безопасности буферов"), 3000);
}

bool MainWindow::undoLastEditorAction() {
    if (m_canvas && m_canvas->strokeRunning()) return m_canvas->cancelCurrentStroke();
    if (m_undoHistory.empty()) return false;
    if (!m_undoHistory.back().undo()) return false;
    m_redoHistory.push_back(std::move(m_undoHistory.back()));
    m_undoHistory.pop_back();
    return true;
}

bool MainWindow::redoLastEditorAction() {
    if (m_canvas && m_canvas->strokeRunning()) return false;
    if (m_redoHistory.empty()) return false;
    if (!m_redoHistory.back().redo()) return false;
    m_undoHistory.push_back(std::move(m_redoHistory.back()));
    m_redoHistory.pop_back();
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
    if (!m_temporaryEraser.active() && m_activeTool == QLatin1String("TOOL_EYEDROPPER")) {
        m_canvas->setCursor(Qt::CrossCursor);
        return;
    }
    if (!m_temporaryEraser.active() && m_activeTool == QLatin1String("TOOL_ZOOM")) {
        m_canvas->setCursor(Qt::SizeVerCursor);
        return;
    }
    if (!m_temporaryEraser.active() && m_activeTool == QLatin1String("TOOL_SELECT")) {
        m_canvas->setCursor(Qt::CrossCursor);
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
    const QString mode = active || m_activeTool == QLatin1String("TOOL_ERASER")
        ? QStringLiteral("erase") : QStringLiteral("normal");
    m_canvas->setBlendMode(mode);
    refreshToolCursor();
    if (active) {
        statusBar()->showMessage(QStringLiteral("Временный ластик · отпустите E / верните перо"), 0);
    } else {
        statusBar()->showMessage(QStringLiteral("Инструмент: %1").arg(m_activeTool.mid(5).toLower()), 2000);
    }
}

void MainWindow::setActiveTool(const QString& id) {
    m_activeTool = id;
    if (id == QLatin1String("TOOL_BRUSH") || id == QLatin1String("TOOL_MARKER") ||
        id == QLatin1String("TOOL_ERASER")) {
        vt::BrushSpacingSettings settings = m_brushPanel->preset().settings();
        const QString presetTool = id == QLatin1String("TOOL_MARKER") ? QStringLiteral("MARKER")
            : id == QLatin1String("TOOL_ERASER") ? QStringLiteral("ERASER") : QStringLiteral("BRUSH");
        if (settings.tool != presetTool) {
            settings.tool = presetTool;
            m_brushPanel->setPreset(vt::BrushPreset(settings));
            applyBrushPreset(m_brushPanel->preset());
        }
    }
    vt::InputRouter::StrokeBinding paint;
    paint.id = QStringLiteral("PAINT"); paint.title = QStringLiteral("Рисование");
    paint.button = Qt::LeftButton; paint.priority = 0;
    vt::InputRouter::StrokeBinding pan;
    pan.id = QStringLiteral("canvas.pan"); pan.title = QStringLiteral("Панорама холста");
    pan.vk = (id == QLatin1String("TOOL_HAND")) ? 0 : 32;
    pan.button = Qt::LeftButton; pan.priority = 10;
    m_input.setStrokeShortcuts((id == QLatin1String("TOOL_HAND") || id == QLatin1String("TOOL_SELECT"))
        ? QVector<vt::InputRouter::StrokeBinding>{pan}
        : QVector<vt::InputRouter::StrokeBinding>{paint, pan});
    for (QToolButton* button : findChildren<QToolButton*>()) {
        if (button->property("actionId").toString().isEmpty()) continue;
        button->setChecked(button->property("actionId").toString() == id);
    }
    if (m_temporaryEraser.active() || id == QLatin1String("TOOL_ERASER"))
        m_canvas->setBlendMode(QStringLiteral("erase"));
    else
        m_canvas->setBlendMode(QStringLiteral("normal"));
    m_commands->trigger(QStringLiteral("tool.") + id.mid(5).toLower());
    refreshToolCursor();
    if (m_temporaryEraser.active())
        statusBar()->showMessage(QStringLiteral("Временный ластик · отпустите E / верните перо"), 0);
    else
        statusBar()->showMessage(QStringLiteral("Инструмент: %1").arg(id.mid(5).toLower()), 2000);
}

bool MainWindow::runAction(const QString& id) {
    if (id == QLatin1String("SAVE")) return saveProject(false);
    if (id == QLatin1String("SAVE_AS")) return saveProject(true);
    if (id == QLatin1String("NEW_PROJECT")) return newProject();
    if (id == QLatin1String("OPEN_PSD")) return openProject();
    // Пока это каркас: часть действий уходит в шину команд, остальные честно не выполняются
    // (и об этом сообщается в строке состояния), а не «молча ничего не делают».
    if (id == QLatin1String("CANCEL_TOOL")) {
        if (m_selectionDrawing || m_selectionMoving) {
            m_selectionDrawing = false;
            m_selectionMoving = false;
            m_selectionMoveDelta = QPoint();
            m_selectionRect = m_selectionBeforeGesture;
            if (m_canvas) m_canvas->setSelectionRect(QRectF(m_selectionRect));
            statusBar()->showMessage(QStringLiteral("Операция выделения отменена"), 2000);
            return true;
        }
        if (m_activeTool == QLatin1String("TOOL_SELECT") && !m_selectionRect.isEmpty()) {
            m_selectionRect = QRect();
            if (m_canvas) m_canvas->setSelectionRect(QRectF());
            statusBar()->showMessage(QStringLiteral("Выделение снято"), 2000);
            return true;
        }
        // Esc cancels an open paint transaction through Krita's stroke queue.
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

bool MainWindow::eventFilter(QObject* watched, QEvent* event) {
    // Tablet events can target the native DXGI child rather than CanvasHostWidget itself.
    // Observe any descendant at application scope so pointer inversion works in both paths.
    if (event->type() == QEvent::TabletPress || event->type() == QEvent::TabletMove ||
        event->type() == QEvent::TabletRelease) {
        QWidget* target = qobject_cast<QWidget*>(watched);
        bool belongsToCanvas = false;
        for (QWidget* current = target; current; current = current->parentWidget()) {
            if (current == m_canvas) { belongsToCanvas = true; break; }
        }
        if (belongsToCanvas) {
            const bool eraserPointer = static_cast<QTabletEvent*>(event)->pointerType() == QTabletEvent::Eraser;
            if (m_temporaryEraser.tabletPointerIsEraser(eraserPointer)) refreshTemporaryEraserUi();
        }
    }

    // Install at QApplication level so E press/release is paired even when the canvas is
    // not the event receiver. FocusOut clears both sources before a lost keyup can stick.
    if (event->type() == QEvent::FocusOut && m_temporaryEraser.focusLost()) {
        refreshTemporaryEraserUi();
    }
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
        case QEvent::TabletPress:
            if (m_activeTool == QLatin1String("TOOL_SELECT")) {
                beginSelectionGesture(eventPosition(event));
                return true;
            }
            break;
        case QEvent::TabletMove:
            if (m_selectionDrawing || m_selectionMoving) {
                updateSelectionGesture(eventPosition(event));
                return true;
            }
            break;
        case QEvent::TabletRelease:
            if (m_selectionDrawing || m_selectionMoving) {
                finishSelectionGesture(eventPosition(event));
                return true;
            }
            break;
        case QEvent::MouseButtonPress:
            if (m_activeTool == QLatin1String("TOOL_SELECT") &&
                static_cast<QMouseEvent*>(event)->button() == Qt::LeftButton) {
                beginSelectionGesture(static_cast<QMouseEvent*>(event)->position());
                return true;
            }
            if (m_activeTool == QLatin1String("TOOL_ZOOM")) {
                const auto* mouse = static_cast<QMouseEvent*>(event);
                m_canvas->zoomAt(mouse->position(), mouse->button() == Qt::RightButton ? -1 : 1);
                return true;
            }
            if (m_activeTool == QLatin1String("TOOL_EYEDROPPER")) {
                const QColor sampled = m_canvas->sampleColorAtScreenPos(static_cast<QMouseEvent*>(event)->position());
                if (sampled.isValid()) m_canvas->setPaintColor(sampled);
                setActiveTool(QStringLiteral("TOOL_BRUSH"));
                return true;
            }
            if (m_input.mousePress(static_cast<QMouseEvent*>(event))) return true;
            break;
        case QEvent::MouseButtonRelease:
            if (m_selectionDrawing || m_selectionMoving) {
                finishSelectionGesture(static_cast<QMouseEvent*>(event)->position());
                return true;
            }
            if (m_input.mouseRelease(static_cast<QMouseEvent*>(event))) return true;
            break;
        case QEvent::MouseMove:
            if (m_selectionDrawing || m_selectionMoving) {
                updateSelectionGesture(static_cast<QMouseEvent*>(event)->position());
                return true;
            }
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
        // Resolve/create the active layer's exposure before the stroke memento is captured.
        if (m_canvas) {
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
        }
        // Матчер решил, что это штрих: холст ставит init-джоб в очередь штрихов (Блок 4).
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
    const vt::BrushPreset brushPreset = m_brushPanel->preset();
    const QColor paintColor = m_canvas->paintColor();
    if (!vt::ProjectIO::saveProject(path, m_canvas->layerStack(), m_timeline, m_onionSkin,
                                    &error, &brushPreset, &paintColor)) {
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
        vt::BrushPreset loadedBrush = m_brushPanel->preset();
        QColor loadedPaintColor = m_canvas->paintColor();
        if (!vt::ProjectIO::loadProject(path, m_canvas->layerStack(), m_timeline, m_onionSkin,
                                        &activeLayer, &error, &loadedBrush, &loadedPaintColor)) {
            QMessageBox::warning(this, QStringLiteral("Открытие не удалось"), error);
            return false;
        }
        m_selectionRect = QRect();
        m_canvas->setSelectionRect(QRectF());
        m_canvas->layerStack().setActiveLayer(activeLayer);
        m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        m_brushPanel->setPreset(loadedBrush);
        m_lastAppliedBrushPreset = loadedBrush;
        applyBrushPreset(loadedBrush);
        m_canvas->setPaintColor(loadedPaintColor);
        if (auto* colorButton = findChild<QToolButton*>(QStringLiteral("paintColorButton"))) {
            QPixmap swatch(18, 18);
            swatch.fill(loadedPaintColor);
            colorButton->setIcon(QIcon(swatch));
        }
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
    m_selectionRect = QRect();
    m_canvas->setSelectionRect(QRectF());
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

bool MainWindow::exportFramesZip() {
    const QString path = QFileDialog::getSaveFileName(this, QStringLiteral("Экспорт кадров в ZIP"),
        QStringLiteral("animation.zip"), QStringLiteral("PNG frames archive (*.zip)"));
    if (path.isEmpty()) return false;
    QString error;
    if (!vt::ProjectIO::exportPngZip(path, m_canvas->layerStack(), m_timeline, &error)) {
        QMessageBox::warning(this, QStringLiteral("Экспорт ZIP не удался"), error);
        return false;
    }
    statusBar()->showMessage(QStringLiteral("PNG-кадры упакованы: %1").arg(path), 4000);
    return true;
}

bool MainWindow::exportVideoOrGif() {
    const QString path = QFileDialog::getSaveFileName(this, QStringLiteral("Экспорт анимации / видео"), {},
        QStringLiteral("GIF (*.gif);;MP4 video (*.mp4);;QuickTime movie (*.mov)"));
    if (path.isEmpty()) return false;
    bool fpsAccepted = false;
    const int fps = QInputDialog::getInt(this, QStringLiteral("Частота экспорта"),
        QStringLiteral("Кадров в секунду (1–60):"), 12, 1, 60, 1, &fpsAccepted);
    if (!fpsAccepted) return false;
    QString error;
    if (!vt::ProjectIO::exportEncoded(path, m_canvas->layerStack(), m_timeline, fps, &error)) {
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
    file->addAction(QStringLiteral("Экспорт PNG sequence в ZIP…"), this, [this] { exportFramesZip(); });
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
