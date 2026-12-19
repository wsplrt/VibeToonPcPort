// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <QMainWindow>
#include <QPoint>
#include <QPointF>
#include <QRect>

#include <functional>
#include <memory>
#include <vector>

#include "BrushPreset.h"
#include "InputRouter.h"
#include "ShortcutMap.h"
#include "TimelineModel.h"
#include "TemporaryEraser.h"

class QKeyEvent;
class CanvasHostWidget;
class QDockWidget;
class QTreeWidget;
class QTableWidget;
class QLabel;
class QSlider;
class QTemporaryDir;
class QTimer;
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
    void closeEvent(QCloseEvent* event) override;

private:
    void buildMenus();
    void buildStatusBar();
    void buildStudioDocks();
    void rebuildLayerTree();
    void rebuildTimelineGrid();
    struct HistoryAction {
        QString label;
        std::function<bool()> undo;
        std::function<bool()> redo;
    };
    void recordTimelineEdit();
    void recordStrokeEdit();
    void recordHistoryAction(HistoryAction action);
    void applyLayerVisibility(int layerId, bool visible);
    void applyLayerOpacity(int layerId, qreal opacity);
    void applyLayerBlendMode(int layerId, const QString& blendMode);
    void applyBrushPreset(const vt::BrushPreset& preset);
    struct ProjectSnapshot {
        std::shared_ptr<QTemporaryDir> storage;
        QString path;
    };
    std::shared_ptr<ProjectSnapshot> captureProjectSnapshot();
    bool restoreProjectSnapshot(const std::shared_ptr<ProjectSnapshot>& snapshot);
    void resetEditHistoryForLayerChange();
    void prepareHistoryForSnapshotMutation();
    void clearUnsafeHistoryForLayerStructure();
    bool moveSelectionPixels(const QRect& sourceRect, const QPoint& delta);
    void beginSelectionGesture(const QPointF& screenPos);
    void updateSelectionGesture(const QPointF& screenPos);
    void finishSelectionGesture(const QPointF& screenPos);
    bool undoLastEditorAction();
    bool redoLastEditorAction();
    void setActiveTool(const QString& id);
    void refreshToolCursor();
    void refreshTemporaryEraserUi();
    bool saveProject(bool saveAs = false);
    bool openProject();
    bool newProject();
    bool exportFrames();
    bool exportFramesZip();
    bool exportVideoOrGif();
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

    /** Реестр горячих клавиш: один источник правды для меню, жестов и профиля JSON. */
    vt::ShortcutMap m_shortcuts;
    /**
     * Блок 5: ввод через `KisShortcutMatcher` Krita. Объявлен после реестра, потому что
     * строит привязки из него.
     */
    vt::InputRouter m_input{&m_shortcuts};
    /** Momentary override: source state only; selected tool and brush preset are never rewritten. */
    vt::TemporaryEraserState m_temporaryEraser;
    CanvasHostWidget* m_canvas = nullptr;
    /** Блок 3: настройки кисти (размер, шаг, изотропность, аэрозоль) — драйвер спейсинга. */
    vt::BrushSettingsPanel* m_brushPanel = nullptr;
    vt::BrushPreset m_lastAppliedBrushPreset;
    int m_opacityEditLayerId = -1;
    qreal m_opacityBeforeEdit = 1.0;
    CommandBus* m_commands = nullptr;
    WindowSessionFilter* m_sessionFilter = nullptr;
    /** Панорама (Space + ЛКМ): предыдущая экранная точка жеста. */
    QPointF m_panLastPos;
    bool m_panActive = false;
    QRect m_selectionRect;
    QRect m_selectionBeforeGesture;
    QPointF m_selectionStart;
    QPoint m_selectionMoveDelta;
    bool m_selectionDrawing = false;
    bool m_selectionMoving = false;
    QDockWidget* m_layersDock = nullptr;
    QDockWidget* m_propertiesDock = nullptr;
    QDockWidget* m_timelineDock = nullptr;
    QTreeWidget* m_layerTree = nullptr;
    QTableWidget* m_timelineGrid = nullptr;
    QLabel* m_diagnostics = nullptr;
    QSlider* m_timelineScrubber = nullptr;
    QSlider* m_layerOpacity = nullptr;
    QTimer* m_playbackTimer = nullptr;
    vt::TimelineModel m_timeline;
    vt::OnionSkinSettings m_onionSkin;
    /** One interleaved history for strokes, timeline edits and reversible document properties. */
    std::vector<HistoryAction> m_undoHistory, m_redoHistory;
    QString m_activeTool = QStringLiteral("TOOL_BRUSH");
    QString m_projectPath;
};
