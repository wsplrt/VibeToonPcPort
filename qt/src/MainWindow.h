// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <QMainWindow>
#include <QByteArray>
#include <QHash>
#include <QImage>
#include <QPair>
#include <QPointF>
#include <QString>
#include <QVector>
#include <QColor>

#include <functional>
#include <vector>

#include "InputRouter.h"
#include "ShortcutMap.h"
#include "TimelineModel.h"
#include "TemporaryEraser.h"
#include "SelectionMask.h"

class QKeyEvent;
class CanvasHostWidget;
class QDockWidget;
class QTreeWidget;
class QTableWidget;
class QStackedWidget;
class QListWidget;
class QLabel;
class QSlider;
class QComboBox;
class QTimer;
class QMenu;
class QMenuBar;
class QCheckBox;
class QToolButton;
class QSpinBox;
class QUndoStack;
namespace vt { class BrushSettingsPanel; }
class CommandBus;
class WindowSessionFilter;

/**
 * Главное окно Qt-порта (Блок 1).
 *
 * Задача блока — каркас окна и хоста без лагов при ресайзе/перетаскивании, а не весь
 * редактор: документ, слои и рендер подключаются в Блоках 2–3. Здесь же живёт шина
 * команд, чтобы «Отменить»/«Повторить» не зависели от того, готов ли уже холст.
 *
 * Блок 3 добавляет панель настроек кисти: шаг оттисков и аэрозольный интервал больше не
 * константы в коде, а результат настроек, которые считает родной код Krita.
 *
 * Блок 5 заменяет самодельный матчер ввода на настоящий `KisShortcutMatcher` из Krita
 * (через наш мост `vt::InputRouter`): он решает, когда нажатие превращается в команду, а
 * когда — в долгий жест (штрих кистью, панорама), и держит состояние клавиш, кнопок и
 * фокуса. Окно только исполняет то, что он решил.
 */
class MainWindow : public QMainWindow {
    Q_OBJECT

public:
    explicit MainWindow(QWidget* parent = nullptr);

protected:
    bool eventFilter(QObject* watched, QEvent* event) override;
    void keyPressEvent(QKeyEvent* event) override;
    void keyReleaseEvent(QKeyEvent* event) override;
    void mousePressEvent(QMouseEvent* event) override;
    void mouseReleaseEvent(QMouseEvent* event) override;
    void focusOutEvent(QFocusEvent* event) override;
    void focusInEvent(QFocusEvent* event) override;
    void changeEvent(QEvent* event) override;
    bool nativeEvent(const QByteArray& eventType, void* message, qintptr* result) override;
    void closeEvent(QCloseEvent* event) override;

private:
    void buildMenus();
    void buildWindowChrome();
    void buildStatusBar();
    void buildStudioDocks();
    void buildStudioToolbar();
    void restoreStudioSettings();
    void saveStudioSettings();
    void rebuildLayerTree();
    void updateLayerDiagnostics();
    void rebuildTimelineGrid();
    void refreshTimelineSummary();
    struct TimelineRow { int layerId = 0; int trackId = 0; bool group = false; int depth = 0; int start = -1; int end = -1; };
    enum class EditKind { Timeline, Stroke, LayerStructure };
    void recordTimelineEdit();
    void recordStrokeEdit();
    void recordStructureEdit();
    void ensureActiveExposure();
    void resetEditHistoryForLayerChange();
    bool undoLastEditorAction();
    bool redoLastEditorAction();
    void setActiveTool(const QString& id);
    void refreshToolCursor();
    void refreshTemporaryEraserUi();
    bool saveProject(bool saveAs = false);
    bool openProject();
    bool openProjectPath(const QString& path);
    bool newProject();
    void rememberRecentProject(const QString& path);
    void rebuildRecentProjectsMenu();
    void showWelcomeDialog();
    void showEditorRoute();
    void showSettingsDialog();
    void showShortcutsDialog();
    void showAboutDialog();
    bool exportFrames();
    bool exportVideoOrGif();
    bool saveToolMetadata();
    bool loadToolMetadata();
    /** Выполняет действие реестра; false — действие есть, но оболочка его пока не умеет. */
    bool runAction(const QString& id);
    /** Идёт ли ввод в текстовом поле — буквенные действия там молчат. */
    bool textInputActive() const;

    /** Позиция события в координатах холста (мышь/перо/палец). */
    QPointF eventPosition(QEvent* event) const;
    /** Блок 10: давление пера из события (`QTabletEvent::pressure()`), у мыши — 1.0. */
    qreal eventPressure(QEvent* event) const;
    /** Жест начался / продолжается / закончился — решение принял матчер. */
    void gestureStarted(const QString& id, QEvent* event);
    void gestureUpdated(const QString& id, QEvent* event);
    void gestureFinished(const QString& id, QEvent* event);
    /** Курсор «готов начать жест» / обычный. */
    void setGestureCursor(const QString& id, bool active);
    void beginSelectionGesture(const QPointF& screenPos, Qt::KeyboardModifiers modifiers);
    void updateSelectionGesture(const QPointF& screenPos);
    void finishSelectionGesture(const QPointF& screenPos);

    /** Реестр горячих клавиш: один источник правды для меню, жестов и профиля JSON. */
    vt::ShortcutMap m_shortcuts;
    /**
     * Блок 5: ввод через `KisShortcutMatcher` Krita. Объявлен после реестра, потому что
     * строит привязки из него.
     */
    vt::InputRouter m_input{&m_shortcuts};
    /** Momentary override tracks input sources without mutating the selected tool or brush preset. */
    vt::TemporaryEraserState m_temporaryEraser;
    CanvasHostWidget* m_canvas = nullptr;
    /** Блок 3: настройки кисти (размер, шаг, изотропность, аэрозоль) — драйвер спейсинга. */
    vt::BrushSettingsPanel* m_brushPanel = nullptr;
    CommandBus* m_commands = nullptr;
    WindowSessionFilter* m_sessionFilter = nullptr;
    /** Панорама (Space + ЛКМ): предыдущая экранная точка жеста. */
    QPointF m_panLastPos;
    bool m_panActive = false;
    bool m_selectionDragging = false;
    QPointF m_selectionStart;
    QVector<QPointF> m_lassoPoints;
    vt::SelectionCombineMode m_selectionCombine = vt::SelectionCombineMode::Replace;
    QDockWidget* m_toolboxDock = nullptr;
    QDockWidget* m_layersDock = nullptr;
    QDockWidget* m_brushesDock = nullptr;
    QDockWidget* m_diagnosticsDock = nullptr;
    QDockWidget* m_timelineDock = nullptr;
    QCheckBox* m_alphaLockToggle = nullptr;
    QCheckBox* m_stabilizerToggle = nullptr;
    QMenu* m_recentProjectsMenu = nullptr;
    QMenuBar* m_studioMenuBar = nullptr;
    QLabel* m_statusInfo = nullptr;
    QComboBox* m_toolBlendMode = nullptr;
    QTreeWidget* m_layerTree = nullptr;
    QTableWidget* m_timelineGrid = nullptr;
    QStackedWidget* m_centralRoutes = nullptr;
    QWidget* m_welcomePage = nullptr;
    QListWidget* m_welcomeRecent = nullptr;
    bool m_welcomeRouteActive = false;
    bool m_menuBarWasVisible = true;
    bool m_statusBarWasVisible = true;
    QLabel* m_diagnostics = nullptr;
    QSlider* m_timelineScrubber = nullptr;
    QLabel* m_timelineInfo = nullptr;
    QToolButton* m_timelinePlay = nullptr;
    QCheckBox* m_onionToggle = nullptr;
    QCheckBox* m_loopToggle = nullptr;
    QSpinBox* m_playbackFps = nullptr;
    bool m_loopPlayback = true;
    QUndoStack* m_brushPresetHistory = nullptr;
    QString m_lastBrushPresetXml;
    bool m_applyingBrushHistory = false;
    std::function<void(const QColor&)> m_applyForegroundColor;
    QSlider* m_layerOpacity = nullptr;
    QSlider* m_fillTolerance = nullptr;
    QSlider* m_fillGrow = nullptr;
    QTimer* m_playbackTimer = nullptr;
    vt::TimelineModel m_timeline;
    QVector<TimelineRow> m_timelineRows;
    QHash<QString, QPair<quint64, QImage>> m_celThumbnailCache;
    int m_celResizeTrackId = 0;
    int m_celResizeId = 0;
    int m_celResizeStart = 0;
    int m_celResizeLength = 0;
    int m_celResizeEdge = 0;
    int m_celResizeRow = -1;
    QWidget* m_celResizePreview = nullptr;
    bool m_celResizeActive = false;
    bool m_groupTimelineDragActive = false;
    int m_groupTimelineDragId = 0;
    int m_groupTimelineDragStart = -1;
    int m_groupTimelineDragEnd = -1;
    int m_groupTimelineDragRow = -1;
    int m_groupTimelineDragOriginX = 0;
    vt::OnionSkinSettings m_onionSkin;
    /** true = timeline model operation, false = committed canvas stroke. */
    std::vector<EditKind> m_undoKinds, m_redoKinds;
    QString m_activeTool = QStringLiteral("TOOL_BRUSH");
    QString m_projectPath;
};
