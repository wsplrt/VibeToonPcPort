#include "MainWindow.h"

#include "BrushSettingsPanel.h"
#include "CanvasHostWidget.h"
#include "CommandBus.h"
#include "WindowSessionFilter.h"

#include <QAction>
#include <QApplication>

#include <cmath>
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
#include <QMenuBar>
#include <QMouseEvent>
#include <QPixmap>
#include <QSpinBox>
#include <QStatusBar>
#include <QTabletEvent>
#include <QToolButton>
#include <QTextEdit>
#include <QTouchEvent>
#include <QVBoxLayout>
#include <QWheelEvent>

MainWindow::MainWindow(QWidget* parent) : QMainWindow(parent) {
    setWindowTitle(QStringLiteral("VibeToon (Qt-порт) — Блоки 1–5: холст, движок оттисков, настройки кисти, очередь штрихов, "
                                 "матчер ввода Krita"));
    resize(1280, 820);

    m_commands = new CommandBus(this);
    m_canvas = new CanvasHostWidget(this);
    m_commands->registerHandler(QStringLiteral("undo"), [this] {
        return m_canvas && m_canvas->undoLastStroke();
    });
    m_commands->registerHandler(QStringLiteral("redo"), [this] {
        return m_canvas && m_canvas->redoStroke();
    });
    m_brushPanel = new vt::BrushSettingsPanel(this);

    // Панель кисти над холстом: настройки сразу уходят в движок оттисков (Блок 3).
    auto* central = new QWidget(this);
    auto* centralLayout = new QVBoxLayout(central);
    centralLayout->setContentsMargins(0, 0, 0, 0);
    centralLayout->setSpacing(0);
    centralLayout->addWidget(m_brushPanel);

    // Раунд 32: цвет кисти и режим наложения стали настраиваемыми. Раньше цвет оттисков
    // был зашит в `CanvasHostWidget` константой, а режим всегда был OVER.
    auto* styleRow = new QWidget(central);
    auto* styleLayout = new QHBoxLayout(styleRow);
    styleLayout->setContentsMargins(8, 4, 8, 4);
    auto* colorButton = new QToolButton(styleRow);
    colorButton->setText(QStringLiteral("Цвет кисти"));
    colorButton->setToolButtonStyle(Qt::ToolButtonTextBesideIcon);
    const auto applySwatch = [colorButton](const QColor& color) {
        QPixmap swatch(16, 16);
        swatch.fill(color);
        colorButton->setIcon(QIcon(swatch));
    };
    applySwatch(m_canvas->paintColor());
    connect(colorButton, &QToolButton::clicked, this, [this, applySwatch] {
        const QColor chosen = QColorDialog::getColor(m_canvas->paintColor(), this,
                                                     QStringLiteral("Цвет кисти"));
        if (!chosen.isValid()) return;
        // Цвет уходит в `KoColor` пространства слоя — конверсию делает pigment/ICC.
        m_canvas->setPaintColor(chosen);
        applySwatch(chosen);
        statusBar()->showMessage(QStringLiteral("Цвет кисти: %1 (KoColor, конверсия Krita)")
                                     .arg(chosen.name(QColor::HexRgb)), 3000);
    });
    styleLayout->addWidget(colorButton);

    auto* blendBox = new QComboBox(styleRow);
    blendBox->addItems(m_canvas->availableBlendModes());
    blendBox->setCurrentText(m_canvas->blendMode());
    blendBox->setToolTip(QStringLiteral("Режим наложения оттисков (композитные операции Krita)"));
    connect(blendBox, &QComboBox::currentTextChanged, this, [this](const QString& id) {
        if (m_canvas->setBlendMode(id)) {
            statusBar()->showMessage(QStringLiteral("Режим наложения: %1").arg(id), 3000);
        }
    });
    styleLayout->addWidget(blendBox);

    // Блок 9: дайзеринг Krita для 16-битных цветов (полосы на градиентах).
    auto* ditherBox = new QCheckBox(QStringLiteral("Дайзеринг"), styleRow);
    ditherBox->setToolTip(QStringLiteral("Дайзеринг Krita при переводе 16-битных цветов в 8 бит"));
    connect(ditherBox, &QCheckBox::toggled, this, [this](bool on) {
        m_canvas->setDitheringEnabled(on);
        statusBar()->showMessage(on ? QStringLiteral("Дайзеринг Krita включён (Bayer)")
                                    : QStringLiteral("Дайзеринг выключен"),
                                 3000);
    });
    styleLayout->addWidget(ditherBox);

    // Блок 10: стабилизатор штриха — сэмплер + отложенная отрисовка Krita. По умолчанию
    // выключен: без него штрих идёт ровно под пером, как в Блоках 2–9.
    auto* stabilizeBox = new QCheckBox(QStringLiteral("Стабилизатор"), styleRow);
    stabilizeBox->setToolTip(QStringLiteral("Стабилизация Krita: сэмплер событий + отложенная отрисовка (20 мс)"));
    connect(stabilizeBox, &QCheckBox::toggled, this, [this](bool on) {
        m_canvas->setStabilizerEnabled(on);
        statusBar()->showMessage(on ? QStringLiteral("Стабилизатор Krita включён")
                                    : QStringLiteral("Стабилизатор выключен"),
                                 3000);
    });
    styleLayout->addWidget(stabilizeBox);

    auto* delayedBox = new QCheckBox(QStringLiteral("Задержка"), styleRow);
    delayedBox->setToolTip(QStringLiteral("Отложенная отрисовка: штрих догоняет перо (delayedPaint)"));
    delayedBox->setChecked(m_canvas->stabilizerDelayedPaintEnabled());
    connect(delayedBox, &QCheckBox::toggled, this, [this](bool on) {
        m_canvas->setStabilizerDelayedPaint(on);
        statusBar()->showMessage(on ? QStringLiteral("Отложенная отрисовка включена")
                                    : QStringLiteral("Мгновенная отрисовка"),
                                 3000);
    });
    styleLayout->addWidget(delayedBox);

    auto* smoothingSpin = new QSpinBox(styleRow);
    smoothingSpin->setRange(1, 64);
    smoothingSpin->setValue(m_canvas->stabilizerSmoothing());
    smoothingSpin->setToolTip(QStringLiteral("Окно усреднения стабилизатора (в Krita — stabilizerDeque)"));
    connect(smoothingSpin, QOverload<int>::of(&QSpinBox::valueChanged), this, [this](int value) {
        m_canvas->setStabilizerSmoothing(value);
    });
    styleLayout->addWidget(new QLabel(QStringLiteral("окно"), styleRow));
    styleLayout->addWidget(smoothingSpin);

    auto* resetView = new QToolButton(styleRow);
    resetView->setText(QStringLiteral("Сбросить вид"));
    connect(resetView, &QToolButton::clicked, this, [this] { m_canvas->resetView(); });
    styleLayout->addWidget(resetView);

    auto* zoomLabel = new QLabel(QStringLiteral("зум 100 %"), styleRow);
    connect(m_canvas, &CanvasHostWidget::viewChanged, this, [zoomLabel](qreal zoom) {
        zoomLabel->setText(QStringLiteral("зум %1 %").arg(zoom * 100.0, 0, 'f', 0));
    });
    styleLayout->addWidget(zoomLabel);
    styleLayout->addStretch(1);
    centralLayout->addWidget(styleRow);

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

    // Блок 5: ввод считает настоящий `KisShortcutMatcher` из Krita (наш мост — InputRouter).
    // Привязки клавиш он получает из реестра выше (профиль общий с Compose-версией), а
    // долгие жесты объявляются здесь — ровно как профиль ввода Krita объявляет
    // KisStrokeShortcut: клавиша-модификатор + кнопка.
    m_input.onAction = [this](const QString& id) { runAction(id); };
    m_input.onGestureReady = [this](const QString& id) { setGestureCursor(id, true); };
    m_input.onGestureDeactivated = [this](const QString& id) { setGestureCursor(id, false); };
    m_input.onGestureStart = [this](const QString& id, QEvent* event) { gestureStarted(id, event); };
    m_input.onGestureUpdate = [this](const QString& id, QEvent* event) { gestureUpdated(id, event); };
    m_input.onGestureEnd = [this](const QString& id, QEvent* event) { gestureFinished(id, event); };

    // Рисование: ЛКМ без модификаторов (в Krita это KisToolInvocationAction — тоже долгий жест).
    vt::InputRouter::StrokeBinding paint;
    paint.id = QStringLiteral("PAINT");
    paint.title = QStringLiteral("Рисование");
    paint.button = Qt::LeftButton;
    paint.priority = 0;

    // Space + ЛКМ — панорама холста: тот же жест, что описан в схеме управления Compose-версии.
    // Приоритет выше рисования: при зажатом Space кнопка мыши начинает панораму, а не штрих.
    vt::InputRouter::StrokeBinding pan;
    pan.id = QStringLiteral("canvas.pan");
    pan.title = QStringLiteral("Панорама холста");
    pan.vk = 32;  // VK_SPACE
    pan.button = Qt::LeftButton;
    pan.priority = 10;

    // Временной шкалы в оболочке пока нет: Space должен принадлежать панораме, а не
    // PLAY_TOGGLE (это команда контекста Timeline в профиле).
    m_input.setTimelineActive(false);
    m_input.setStrokeShortcuts({paint, pan});
    statusBar()->showMessage(QStringLiteral("Матчер ввода Krita: %1").arg(m_input.summary()), 6000);

    // Фокус нужен окну для клавиатуры: без него keyPressEvent не приходит.
    setFocusPolicy(Qt::StrongFocus);

    buildMenus();
    buildStatusBar();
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
    // Окно перестало быть активным (Alt+Tab, клик в другое окно): это тот же случай, что
    // потеря фокуса — отпускание кнопки уже не придёт, и жест нужно завершить.
    if (event->type() == QEvent::ActivationChange && !isActiveWindow()) {
        m_input.lostFocus(m_canvas ? m_canvas->mapFromGlobal(QCursor::pos()) : QPointF());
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
    if (m_sessionFilter) QApplication::instance()->removeNativeEventFilter(m_sessionFilter);
    QMainWindow::closeEvent(event);
}
