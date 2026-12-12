#pragma once

#include <QMainWindow>

#include "ShortcutMap.h"
#include "ShortcutMatcher.h"

class QKeyEvent;
class CanvasHostWidget;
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
    void closeEvent(QCloseEvent* event) override;

private:
    void buildMenus();
    void buildStatusBar();
    /** Выполняет действие реестра; false — действие есть, но оболочка его пока не умеет. */
    bool runAction(const QString& id);
    /** Идёт ли ввод в текстовом поле — буквенные действия там молчат. */
    bool textInputActive() const;

    /** Реестр горячих клавиш: один источник правды для меню, жестов и профиля JSON. */
    vt::ShortcutMap m_shortcuts;
    /** Состояние ввода: нажатые клавиши, модификаторы, долгие действия (Ready/Running). */
    vt::ShortcutMatcher m_matcher{&m_shortcuts};
    CanvasHostWidget* m_canvas = nullptr;
    /** Блок 3: настройки кисти (размер, шаг, изотропность, аэрозоль) — драйвер спейсинга. */
    vt::BrushSettingsPanel* m_brushPanel = nullptr;
    CommandBus* m_commands = nullptr;
    WindowSessionFilter* m_sessionFilter = nullptr;
};
