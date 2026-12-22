// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "MainWindow.h"

#include "BrushSettingsPanel.h"
#include "CanvasHostWidget.h"
#include "CommandBus.h"
#include "ProjectIO.h"
#include "StudioShell.h"
#include "StudioColorMath.h"
#include "WindowSessionFilter.h"

#include <QAction>
#include <QActionGroup>
#include <QApplication>
#include <QByteArray>
#include <QBrush>
#include <QDockWidget>
#include <QDialog>
#include <QAbstractSpinBox>
#include <QAbstractItemView>
#include <QDropEvent>
#include <QEnterEvent>
#include <QFile>
#include <QFrame>
#include <QGridLayout>
#include <QScrollArea>
#include <QListWidget>
#include <QSizePolicy>
#include <QSignalBlocker>
#include <QStackedWidget>
#include <QTreeWidget>
#include <QTreeWidgetItem>
#include <QTableWidget>
#include <QHeaderView>
#include <QStyledItemDelegate>
#include <QStyleOptionViewItem>
#include <QStyle>

#ifdef Q_OS_WIN
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <windowsx.h>
#endif

#include <algorithm>
#include <cmath>
#include <iterator>
#include <QCheckBox>
#include <QCloseEvent>
#include <QDebug>
#include <QColorDialog>
#include <QConicalGradient>
#include <QLinearGradient>
#include <QComboBox>
#include <QCursor>
#include <QEvent>
#include <QFileDialog>
#include <QFileInfo>
#include <QFocusEvent>
#include <QFont>
#include <QStringList>
#include <QImageReader>
#include <QInputDialog>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QJsonParseError>
#include <QKeyEvent>
#include <QKeySequenceEdit>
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
#include <QSaveFile>
#include <QToolBar>
#include <QDoubleSpinBox>
#include <functional>
#include <memory>
#include <utility>
#include <QTabletEvent>
#include <QToolButton>
#include <QTimer>
#include <QShortcut>
#include <QTextEdit>
#include <QTouchEvent>
#include <QVBoxLayout>
#include <QWheelEvent>
#include <QUndoCommand>
#include <QUndoStack>
#include <QtMath>

namespace {
const QPixmap& timelineCheckerTexture() {
    static const QPixmap texture = [] {
        QImage tile(16, 16, QImage::Format_RGB32);
        QPainter painter(&tile);
        painter.fillRect(QRect(0, 0, 8, 8), QColor(0x8e, 0x8e, 0x8e));
        painter.fillRect(QRect(8, 8, 8, 8), QColor(0x8e, 0x8e, 0x8e));
        painter.fillRect(QRect(8, 0, 8, 8), QColor(0x76, 0x76, 0x76));
        painter.fillRect(QRect(0, 8, 8, 8), QColor(0x76, 0x76, 0x76));
        painter.end();
        return QPixmap::fromImage(tile);
    }();
    return texture;
}

void paintTimelineThumbnail(QPainter& painter, const QRect& content, const QImage& thumbnail) {
    painter.save();
    painter.setBrushOrigin(content.topLeft());
    painter.fillRect(content, QBrush(timelineCheckerTexture()));
    painter.restore();
    if (thumbnail.isNull() || content.isEmpty()) return;
    const QSize fitSize = thumbnail.size().scaled(content.size(), Qt::KeepAspectRatio);
    const QRect target(content.center().x() - fitSize.width() / 2,
                       content.center().y() - fitSize.height() / 2,
                       fitSize.width(), fitSize.height());
    painter.drawImage(target, thumbnail);
}

class TimelineResizePreview final : public QWidget {
public:
    explicit TimelineResizePreview(QWidget* parent = nullptr) : QWidget(parent) {
        setAttribute(Qt::WA_TransparentForMouseEvents);
        setAttribute(Qt::WA_NoSystemBackground);
        setAttribute(Qt::WA_TranslucentBackground);
        hide();
    }

    void setPreview(const QRect& oldRect, const QRect& rect, const QImage& image, int length) {
        m_oldRect = oldRect;
        m_rect = rect;
        m_image = image;
        m_length = length;
        update();
    }

protected:
    void paintEvent(QPaintEvent*) override {
        if (m_rect.isEmpty()) return;
        QPainter painter(this);
        painter.setRenderHint(QPainter::SmoothPixmapTransform, false);
        painter.fillRect(m_oldRect, QColor(QStringLiteral("#1E1E1E")));
        painter.setPen(QColor(QStringLiteral("#1A1A1A")));
        painter.drawRect(m_oldRect.adjusted(0, 0, -1, -1));
        painter.fillRect(m_rect, QColor(56, 56, 56, 238));
        const QRect content = m_rect.adjusted(8, 4, -8, -4);
        paintTimelineThumbnail(painter, content, m_image);
        if (m_length > 1) {
            painter.setPen(QColor(QStringLiteral("#DCDCDC")));
            QFont label = painter.font();
            label.setPointSize(8);
            painter.setFont(label);
            painter.drawText(content.adjusted(3, 0, -2, -1), Qt::AlignLeft | Qt::AlignBottom,
                             QStringLiteral("%1f").arg(m_length));
        }
        painter.fillRect(QRect(m_rect.left() + 1, m_rect.top() + 1, 7, m_rect.height() - 1), QColor(QStringLiteral("#3A545C")));
        painter.fillRect(QRect(m_rect.right() - 7, m_rect.top() + 1, 7, m_rect.height() - 1), QColor(QStringLiteral("#3A545C")));
        painter.setPen(QPen(QColor(QStringLiteral("#6CB4C8")), 2));
        painter.drawRect(m_rect.adjusted(1, 1, -1, -1));
    }

private:
    QRect m_oldRect;
    QRect m_rect;
    QImage m_image;
    int m_length = 0;
};

class TimelineCelDelegate final : public QStyledItemDelegate {
public:
    using QStyledItemDelegate::QStyledItemDelegate;

    void paint(QPainter* painter, const QStyleOptionViewItem& option, const QModelIndex& index) const override {
        QStyledItemDelegate::paint(painter, option, index);
        if (index.data(Qt::UserRole).toInt() <= 0) return;
        painter->save();
        const QRect cell = option.rect.adjusted(0, 0, -1, -1);
        const bool active = index.data(Qt::UserRole + 3).toBool();
        const QImage thumbnail = index.data(Qt::UserRole + 4).value<QImage>();
        {
            const QRect content = cell.adjusted(8, 4, -8, -4);
            painter->setRenderHint(QPainter::SmoothPixmapTransform, false);
            paintTimelineThumbnail(*painter, content, thumbnail);
            if (index.data(Qt::UserRole + 5).toInt() > 1) {
                painter->setPen(QColor(QStringLiteral("#DCDCDC")));
                QFont labelFont = option.font;
                labelFont.setPointSize(8);
                painter->setFont(labelFont);
                painter->drawText(content.adjusted(3, 0, -2, -1), Qt::AlignLeft | Qt::AlignBottom,
                                  QStringLiteral("%1f").arg(index.data(Qt::UserRole + 5).toInt()));
            }
        }
        const QColor handle = active ? QColor(QStringLiteral("#3A545C")) : QColor(QStringLiteral("#383838"));
        painter->fillRect(QRect(cell.left() + 1, cell.top() + 1, 7, cell.height() - 1), handle);
        painter->fillRect(QRect(cell.right() - 7, cell.top() + 1, 7, cell.height() - 1), handle);
        painter->setPen(QPen(active ? QColor(QStringLiteral("#6CB4C8")) : QColor(QStringLiteral("#1A1A1A")), active ? 2 : 1));
        painter->drawRect(cell.adjusted(active ? 1 : 0, active ? 1 : 0, active ? -1 : 0, active ? -1 : 0));
        painter->restore();
    }
};

class StudioColorPicker final : public QWidget {
public:
    explicit StudioColorPicker(QWidget* parent = nullptr) : QWidget(parent) {
        setObjectName(QStringLiteral("advancedColorSelector"));
        setFixedSize(192, 192);
        setMouseTracking(true);
        setToolTip(QStringLiteral("Drag the hue ring or saturation/value square"));
    }

    void setColor(const QColor& color, int hue) {
        if (!color.isValid()) return;
        m_color = color;
        m_hue = (hue % 360 + 360) % 360;
        update();
    }
    void setColorChanged(std::function<void(const QColor&, int)> callback) {
        m_onColor = std::move(callback);
    }

protected:
    void paintEvent(QPaintEvent*) override {
        QPainter painter(this);
        painter.setRenderHint(QPainter::Antialiasing);
        const qreal radius = qMin(width(), height()) / 2.0 - 1.0;
        const QPointF center(width() / 2.0, height() / 2.0);
        const qreal ringWidth = radius * vt::HUE_RING_WIDTH_FRACTION;
        QConicalGradient wheel(center, 0.0);
        wheel.setColorAt(0.0, QColor(255, 0, 0));
        // QConicalGradient advances counter-clockwise; reverse stops to match Compose's
        // clockwise hue mapping (red at 3 o'clock, yellow below/right).
        wheel.setColorAt(1.0 / 6.0, QColor(255, 0, 255));
        wheel.setColorAt(2.0 / 6.0, QColor(0, 0, 255));
        wheel.setColorAt(3.0 / 6.0, QColor(0, 255, 255));
        wheel.setColorAt(4.0 / 6.0, QColor(0, 255, 0));
        wheel.setColorAt(5.0 / 6.0, QColor(255, 255, 0));
        wheel.setColorAt(1.0, QColor(255, 0, 0));
        painter.setBrush(Qt::NoBrush);
        painter.setPen(QPen(QBrush(wheel), ringWidth));
        painter.drawEllipse(center, radius - ringWidth / 2.0, radius - ringWidth / 2.0);

        const qreal half = radius * vt::SV_SQUARE_FRACTION;
        const QRectF square(center.x() - half, center.y() - half, half * 2.0, half * 2.0);
        const QColor hueColor = QColor::fromHsv(m_hue, 255, 255);
        QLinearGradient horizontal(square.topLeft(), square.topRight());
        horizontal.setColorAt(0.0, Qt::white);
        horizontal.setColorAt(1.0, hueColor);
        painter.fillRect(square, horizontal);
        QLinearGradient vertical(square.topLeft(), square.bottomLeft());
        vertical.setColorAt(0.0, QColor(0, 0, 0, 0));
        vertical.setColorAt(1.0, QColor(0, 0, 0, 255));
        painter.fillRect(square, vertical);
        painter.setPen(QPen(QColor(QStringLiteral("#101010")), 1.0));
        painter.setBrush(Qt::NoBrush);
        painter.drawRect(square);

        const qreal angle = qDegreesToRadians(qreal(m_hue));
        const qreal markerRadius = radius - ringWidth / 2.0;
        const QPointF hueMarker(center.x() + qCos(angle) * markerRadius,
                                center.y() + qSin(angle) * markerRadius);
        painter.setPen(QPen(Qt::white, 2.0));
        painter.drawEllipse(hueMarker, ringWidth * 0.55, ringWidth * 0.55);
        const qreal sat = m_color.saturationF();
        const qreal val = m_color.valueF();
        const QPointF svMarker(square.left() + sat * square.width(), square.top() + (1.0 - val) * square.height());
        painter.setPen(QPen(QColor(QStringLiteral("#101010")), 2.0));
        painter.drawEllipse(svMarker, 4.0, 4.0);
    }
    void mousePressEvent(QMouseEvent* event) override {
        if (event->button() != Qt::LeftButton) return;
        const QPointF point = event->position();
        m_dragMode = vt::colorPickerDragMode(point, QSizeF(width(), height()));
        m_dragging = true;
        applyPoint(point);
        event->accept();
    }
    void mouseMoveEvent(QMouseEvent* event) override {
        if (!m_dragging || !(event->buttons() & Qt::LeftButton)) return;
        applyPoint(event->position());
        event->accept();
    }
    void mouseReleaseEvent(QMouseEvent* event) override {
        if (event->button() == Qt::LeftButton) m_dragging = false;
        QWidget::mouseReleaseEvent(event);
    }

private:
    void applyPoint(const QPointF& point) {
        if (m_dragMode == vt::ColorPickerDragMode::Hue) {
            m_hue = qRound(vt::hueForPoint(point, QSizeF(width(), height()))) % 360;
        } else {
            const auto sv = vt::saturationValueForPoint(point, QSizeF(width(), height()));
            m_color = QColor::fromHsv(m_hue, qRound(sv.first * 255.0), qRound(sv.second * 255.0), m_color.alpha());
        }
        if (m_onColor) m_onColor(m_color, m_hue);
        update();
    }

    QColor m_color = QColor(24, 24, 28);
    int m_hue = 0;
    vt::ColorPickerDragMode m_dragMode = vt::ColorPickerDragMode::Hue;
    bool m_dragging = false;
    std::function<void(const QColor&, int)> m_onColor;
};

class HierarchicalLayerTreeWidget final : public QTreeWidget {
public:
    enum class DropPosition { Viewport, OnItem, AboveItem, BelowItem };
    using QTreeWidget::QTreeWidget;
    std::function<bool(int, int, DropPosition, bool)> onLayerDrop;
protected:
    void startDrag(Qt::DropActions supportedActions) override {
        m_draggedId = currentItem() ? currentItem()->data(0, Qt::UserRole).toInt() : -1;
        QTreeWidget::startDrag(supportedActions);
        m_draggedId = -1;
    }
    void dropEvent(QDropEvent* event) override {
        QTreeWidgetItem* target = itemAt(event->position().toPoint());
        QTreeWidgetItem* source = currentItem();
        if (!source || !onLayerDrop) { event->ignore(); return; }
        const int sourceId = m_draggedId > 0 ? m_draggedId : source->data(0, Qt::UserRole).toInt();
        const int targetId = target ? target->data(0, Qt::UserRole).toInt() : -1;
        const auto indicator = target ? dropIndicatorPosition() : QAbstractItemView::OnViewport;
        DropPosition position = DropPosition::Viewport;
        if (target) {
            switch (indicator) {
            case QAbstractItemView::OnItem: position = DropPosition::OnItem; break;
            case QAbstractItemView::AboveItem: position = DropPosition::AboveItem; break;
            case QAbstractItemView::BelowItem: position = DropPosition::BelowItem; break;
            case QAbstractItemView::OnViewport: break;
            }
        }
        const bool above = target && event->position().y() < visualItemRect(target).center().y();
        if (onLayerDrop(sourceId, targetId, position, above)) event->acceptProposedAction();
        else event->ignore();
    }
private:
    int m_draggedId = -1;
};

class StudioWindowControl final : public QToolButton {
public:
    enum class Kind { Minimize, Maximize, Close };
    StudioWindowControl(Kind kind, QWidget* parent) : QToolButton(parent), m_kind(kind) {
        setFixedSize(46, 38);
        setAutoRaise(true);
        setCursor(Qt::ArrowCursor);
        setFocusPolicy(Qt::NoFocus);
        setMouseTracking(true);
    }
protected:
    void enterEvent(QEnterEvent* event) override { m_hovered = true; update(); QToolButton::enterEvent(event); }
    void leaveEvent(QEvent* event) override { m_hovered = false; update(); QToolButton::leaveEvent(event); }
    void paintEvent(QPaintEvent*) override {
        QPainter painter(this);
        if (m_hovered) painter.fillRect(rect(), m_kind == Kind::Close ? QColor(180, 50, 50) : QColor(54, 54, 54));
        painter.setRenderHint(QPainter::Antialiasing, false);
        painter.setPen(QPen(QColor(216, 216, 216), 1.2));
        const QRectF glyph((width() - 12) / 2.0, (height() - 12) / 2.0, 12, 12);
        if (m_kind == Kind::Minimize) {
            painter.drawLine(QPointF(glyph.left() + 1, glyph.bottom() - 3), QPointF(glyph.right() - 1, glyph.bottom() - 3));
        } else if (m_kind == Kind::Close) {
            painter.drawLine(glyph.topLeft() + QPointF(1, 1), glyph.bottomRight() - QPointF(1, 1));
            painter.drawLine(glyph.topRight() + QPointF(-1, 1), glyph.bottomLeft() + QPointF(1, -1));
        } else if (window() && window()->isMaximized()) {
            painter.drawRect(QRectF(glyph.left() + 3, glyph.top() + 1, 8, 8));
            painter.drawLine(QPointF(glyph.left() + 1, glyph.bottom() - 2), QPointF(glyph.left() + 1, glyph.top() + 3));
            painter.drawLine(QPointF(glyph.left() + 1, glyph.top() + 3), QPointF(glyph.right() - 4, glyph.top() + 3));
        } else {
            painter.drawRect(glyph.adjusted(1, 1, -1, -1));
        }
    }
private:
    Kind m_kind;
    bool m_hovered = false;
};

class StudioTitleBar final : public QWidget {
public:
    explicit StudioTitleBar(QMainWindow* window, QWidget* parent = nullptr) : QWidget(parent), m_window(window) {
        setObjectName(QStringLiteral("studioTitleBar"));
        setFixedHeight(38);
        setMouseTracking(true);
        setStyleSheet(QStringLiteral("#studioTitleBar { background:#202020; }"));
        auto* row = new QHBoxLayout(this);
        row->setContentsMargins(8, 0, 0, 0);
        row->setSpacing(8);
        auto* brandIcon = new QLabel(this);
        brandIcon->setPixmap(window->windowIcon().pixmap(18, 18));
        brandIcon->setAttribute(Qt::WA_TransparentForMouseEvents);
        row->addWidget(brandIcon);
        auto* brand = new QLabel(QStringLiteral("VibeToon"), this);
        QFont brandFont = brand->font();
        brandFont.setPointSize(9);
        brandFont.setWeight(QFont::DemiBold);
        brand->setFont(brandFont);
        brand->setStyleSheet(QStringLiteral("color:#D8D8D8;"));
        brand->setAttribute(Qt::WA_TransparentForMouseEvents);
        row->addWidget(brand);
        auto* document = new QLabel(QStringLiteral("Studio"), this);
        document->setStyleSheet(QStringLiteral("color:#A8A8A8; font-size:11px;"));
        document->setAttribute(Qt::WA_TransparentForMouseEvents);
        row->addWidget(document);
        row->addStretch(1);
        auto* minimize = new StudioWindowControl(StudioWindowControl::Kind::Minimize, this);
        auto* maximize = new StudioWindowControl(StudioWindowControl::Kind::Maximize, this);
        auto* close = new StudioWindowControl(StudioWindowControl::Kind::Close, this);
        minimize->setAccessibleName(QStringLiteral("Minimize window"));
        maximize->setAccessibleName(QStringLiteral("Maximize or restore window"));
        close->setAccessibleName(QStringLiteral("Close window"));
        minimize->setToolTip(QStringLiteral("Minimize"));
        maximize->setToolTip(QStringLiteral("Maximize / Restore"));
        close->setToolTip(QStringLiteral("Close"));
        row->addWidget(minimize); row->addWidget(maximize); row->addWidget(close);
        connect(minimize, &QToolButton::clicked, window, &QWidget::showMinimized);
        connect(maximize, &QToolButton::clicked, window, [window, maximize] {
            if (window->isMaximized()) window->showNormal(); else window->showMaximized();
            maximize->update();
        });
        connect(close, &QToolButton::clicked, window, &QWidget::close);
        window->installEventFilter(this);
        m_maximize = maximize;
    }
protected:
    bool eventFilter(QObject* watched, QEvent* event) override {
        if (watched == m_window && event->type() == QEvent::WindowStateChange && m_maximize) m_maximize->update();
        return QWidget::eventFilter(watched, event);
    }
    void mousePressEvent(QMouseEvent* event) override {
        if (event->button() == Qt::LeftButton && !m_window->isMaximized()) {
            m_dragging = true;
            m_windowOrigin = m_window->pos();
            m_pointerOrigin = event->globalPosition().toPoint();
            event->accept();
            return;
        }
        QWidget::mousePressEvent(event);
    }
    void mouseMoveEvent(QMouseEvent* event) override {
        if (m_dragging && (event->buttons() & Qt::LeftButton) && !m_window->isMaximized()) {
            m_window->move(m_windowOrigin + event->globalPosition().toPoint() - m_pointerOrigin);
            event->accept();
            return;
        }
        QWidget::mouseMoveEvent(event);
    }
    void mouseReleaseEvent(QMouseEvent* event) override {
        m_dragging = false;
        QWidget::mouseReleaseEvent(event);
    }
    void mouseDoubleClickEvent(QMouseEvent* event) override {
        if (event->button() == Qt::LeftButton) {
            if (m_window->isMaximized()) m_window->showNormal(); else m_window->showMaximized();
            if (m_maximize) m_maximize->update();
            event->accept();
            return;
        }
        QWidget::mouseDoubleClickEvent(event);
    }
private:
    QMainWindow* m_window = nullptr;
    StudioWindowControl* m_maximize = nullptr;
    QPoint m_windowOrigin;
    QPoint m_pointerOrigin;
    bool m_dragging = false;
};

class BrushPresetCommand final : public QUndoCommand {
public:
    BrushPresetCommand(vt::BrushPreset before, vt::BrushPreset after,
                       std::function<void(const vt::BrushPreset&)> apply)
        : m_before(std::move(before)), m_after(std::move(after)), m_apply(std::move(apply)) {
        setText(QStringLiteral("Brush settings"));
    }
    void undo() override { m_apply(m_before); }
    void redo() override {
        if (m_firstRedo) { m_firstRedo = false; return; }
        m_apply(m_after);
    }
private:
    vt::BrushPreset m_before;
    vt::BrushPreset m_after;
    std::function<void(const vt::BrushPreset&)> m_apply;
    bool m_firstRedo = true;
};
}

MainWindow::MainWindow(QWidget* parent) : QMainWindow(parent) {
    qInfo() << "Startup stage: MainWindow constructor entered; InputRouter member initialized";
    setWindowFlags(windowFlags() | Qt::FramelessWindowHint);
    setWindowTitle(QStringLiteral("VibeToon Studio — Qt"));
    setWindowIcon(QIcon(QStringLiteral(":/icons/vibetoon_icon.png")));
    resize(1360, 900);
    setDockNestingEnabled(true);
    vt::shell::applyDarkStudioStyle(this);

    m_commands = new CommandBus(this);
    qInfo() << "Startup stage: creating CanvasHostWidget";
    m_canvas = new CanvasHostWidget(this);
    m_canvas->setPaintColor(QColor(24, 24, 28));
    qInfo() << "Startup stage: CanvasHostWidget constructed; size=" << m_canvas->size()
            << "native=" << m_canvas->testAttribute(Qt::WA_NativeWindow);
    m_commands->registerHandler(QStringLiteral("undo"), [this] { return m_canvas && m_canvas->undoLastStroke(); });
    m_commands->registerHandler(QStringLiteral("redo"), [this] { return m_canvas && m_canvas->redoStroke(); });
    m_centralRoutes = new QStackedWidget(this);
    m_centralRoutes->addWidget(m_canvas);
    setCentralWidget(m_centralRoutes);
    m_brushPanel = new vt::BrushSettingsPanel(this);
    auto composeStarter = m_brushPanel->preset().settings();
    composeStarter.dabWidth = composeStarter.dabHeight = 16.0;
    composeStarter.spacingValue = 0.12;
    composeStarter.smoothingStrength = 0.65;
    m_brushPanel->setPreset(vt::BrushPreset(composeStarter));
    m_brushPresetHistory = new QUndoStack(this);
    m_lastBrushPresetXml = m_brushPanel->preset().toXml();
    connect(m_brushPanel, &vt::BrushSettingsPanel::presetChanged, this, [this](const vt::BrushPreset& preset) {
        const QString nextXml = preset.toXml();
        if (!m_applyingBrushHistory && m_brushPresetHistory && !m_lastBrushPresetXml.isEmpty()
            && nextXml != m_lastBrushPresetXml) {
            vt::BrushPreset previous;
            if (previous.fromXml(m_lastBrushPresetXml)) {
                auto applyHistory = [this](const vt::BrushPreset& value) {
                    m_applyingBrushHistory = true;
                    m_brushPanel->setPreset(value);
                    m_canvas->setBrushPreset(value);
                    m_lastBrushPresetXml = value.toXml();
                    refreshToolCursor();
                    m_applyingBrushHistory = false;
                };
                m_brushPresetHistory->push(new BrushPresetCommand(previous, preset, applyHistory));
            }
        }
        m_lastBrushPresetXml = nextXml;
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
    buildWindowChrome();
    buildStatusBar();
    if (!qEnvironmentVariableIsSet("VIBETOON_CI_SMOKE"))
        QTimer::singleShot(0, this, &MainWindow::showWelcomeDialog);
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

void MainWindow::buildWindowChrome() {
    auto* chrome = new QWidget(this);
    chrome->setObjectName(QStringLiteral("studioWindowChrome"));
    auto* layout = new QVBoxLayout(chrome);
    layout->setContentsMargins(0, 0, 0, 0);
    layout->setSpacing(0);
    layout->addWidget(new StudioTitleBar(this, chrome));
    QMenuBar* menus = m_studioMenuBar ? m_studioMenuBar : menuBar();
    menus->setNativeMenuBar(false);
    menus->setParent(chrome);
    menus->setFixedHeight(30);
    layout->addWidget(menus);
    auto* hairline = new QFrame(chrome);
    hairline->setFixedHeight(1);
    hairline->setFrameShape(QFrame::NoFrame);
    hairline->setStyleSheet(QStringLiteral("background:#333333;"));
    layout->addWidget(hairline);
    setMenuWidget(chrome);
}

void MainWindow::buildStudioToolbar() {
    // Match Compose's compact options row: history, save, brush preset, opacity and size.
    auto* options = new QToolBar(QStringLiteral("Tool Options"), this);
    addToolBar(Qt::TopToolBarArea, options);
    options->setObjectName(QStringLiteral("toolOptionsToolbar"));
    options->setMovable(false);
    options->setFloatable(false);
    options->setToolButtonStyle(Qt::ToolButtonTextOnly);
    options->setFixedHeight(48);
    auto addCommand = [this, options](const QString& label, const QString& id,
                                      const std::function<void()>& callback) {
        QAction* action = options->addAction(label);
        action->setObjectName(id);
        action->setToolTip(label);
        connect(action, &QAction::triggered, this, [callback] { callback(); });
    };
    addCommand(QStringLiteral("↶ Undo"), QStringLiteral("toolbarUndo"), [this] { undoLastEditorAction(); });
    addCommand(QStringLiteral("Redo ↷"), QStringLiteral("toolbarRedo"), [this] { redoLastEditorAction(); });
    addCommand(QStringLiteral("Save"), QStringLiteral("toolbarSave"), [this] { saveProject(false); });
    options->addSeparator();

    const auto& initial = m_brushPanel->preset().settings();
    auto* presetList = findChild<QListWidget*>(QStringLiteral("brushPresetsList"));
    auto* brushMenuButton = new QToolButton(options);
    brushMenuButton->setObjectName(QStringLiteral("brushPresetMenu"));
    brushMenuButton->setText(QStringLiteral("Brush: Default ▾"));
    brushMenuButton->setPopupMode(QToolButton::InstantPopup);
    brushMenuButton->setToolButtonStyle(Qt::ToolButtonTextOnly);
    auto* brushMenu = new QMenu(brushMenuButton);
    brushMenuButton->setMenu(brushMenu);
    options->addWidget(brushMenuButton);
    auto updateBrushLabel = [presetList, brushMenuButton](int row) {
        const QString name = presetList && row >= 0 && row < presetList->count()
            ? presetList->item(row)->text() : QStringLiteral("Default");
        brushMenuButton->setText(QStringLiteral("Brush: %1 ▾").arg(name));
    };
    auto rebuildBrushMenu = std::make_shared<std::function<void()>>();
    *rebuildBrushMenu = [this, presetList, brushMenu]() {
        brushMenu->clear();
        if (presetList) {
            for (int i = 0; i < presetList->count(); ++i) {
                const QString name = presetList->item(i)->text();
                QAction* action = brushMenu->addAction(name);
                action->setCheckable(true);
                action->setChecked(i == presetList->currentRow());
                connect(action, &QAction::triggered, this, [presetList, i] { presetList->setCurrentRow(i); });
            }
        }
        if (!brushMenu->actions().isEmpty()) brushMenu->addSeparator();
        QAction* openLab = brushMenu->addAction(QStringLiteral("Open Brush Lab…"));
        connect(openLab, &QAction::triggered, this, [this] {
            if (m_brushesDock) { m_brushesDock->show(); m_brushesDock->raise(); }
        });
    };
    if (presetList) {
        updateBrushLabel(presetList->currentRow());
        connect(presetList, &QListWidget::currentRowChanged, this, updateBrushLabel);
    }
    connect(brushMenu, &QMenu::aboutToShow, this, [rebuildBrushMenu] { (*rebuildBrushMenu)(); });
    (*rebuildBrushMenu)();

    options->addSeparator();

    auto addLabel = [options](const QString& text) {
        auto* label = new QLabel(text, options);
        label->setMargin(2);
        options->addWidget(label);
    };
    auto* opacitySlider = new QSlider(Qt::Horizontal, options);
    opacitySlider->setObjectName(QStringLiteral("toolOptionOpacitySlider"));
    opacitySlider->setRange(1, 100);
    opacitySlider->setValue(qBound(1, qRound(initial.opacity * 100.0), 100));
    opacitySlider->setMaximumWidth(130);
    auto* opacity = new QDoubleSpinBox(options);
    opacity->setObjectName(QStringLiteral("toolOptionOpacity"));
    opacity->setRange(1.0, 100.0); opacity->setDecimals(0); opacity->setSuffix(QStringLiteral("%"));
    opacity->setValue(initial.opacity * 100.0); opacity->setMaximumWidth(76);
    addLabel(QStringLiteral("Opacity")); options->addWidget(opacitySlider); options->addWidget(opacity);
    auto* sizeSlider = new QSlider(Qt::Horizontal, options);
    sizeSlider->setObjectName(QStringLiteral("toolOptionSizeSlider"));
    sizeSlider->setRange(1, 600);
    sizeSlider->setValue(qBound(1, qRound(initial.dabWidth), 600));
    sizeSlider->setMaximumWidth(130);
    auto* size = new QDoubleSpinBox(options);
    size->setObjectName(QStringLiteral("toolOptionSize"));
    size->setRange(1.0, 600.0); size->setDecimals(0); size->setSuffix(QStringLiteral(" px"));
    size->setValue(initial.dabWidth); size->setMaximumWidth(76);
    addLabel(QStringLiteral("Size")); options->addWidget(sizeSlider); options->addWidget(size);

    options->addSeparator();

    auto applyBrush = [this](const std::function<void(vt::BrushSpacingSettings&)>& edit) {
        auto settings = m_brushPanel->preset().settings();
        edit(settings);
        m_brushPanel->setPreset(vt::BrushPreset(settings));
        refreshToolCursor();
    };
    connect(sizeSlider, &QSlider::valueChanged, this, [size, applyBrush](int value) {
        const QSignalBlocker blocker(size);
        size->setValue(value);
        applyBrush([value](auto& settings) { settings.dabWidth = settings.dabHeight = value; });
    });
    connect(size, qOverload<double>(&QDoubleSpinBox::valueChanged), this, [sizeSlider, applyBrush](double value) {
        const QSignalBlocker blocker(sizeSlider);
        sizeSlider->setValue(qRound(value));
        applyBrush([value](auto& settings) { settings.dabWidth = settings.dabHeight = value; });
    });
    connect(opacitySlider, &QSlider::valueChanged, this, [opacity, applyBrush](int value) {
        const QSignalBlocker blocker(opacity);
        opacity->setValue(value);
        applyBrush([value](auto& settings) { settings.opacity = value / 100.0; });
    });
    connect(opacity, qOverload<double>(&QDoubleSpinBox::valueChanged), this, [opacitySlider, applyBrush](double value) {
        const QSignalBlocker blocker(opacitySlider);
        opacitySlider->setValue(qRound(value));
        applyBrush([value](auto& settings) { settings.opacity = value / 100.0; });
    });
    connect(m_brushPanel, &vt::BrushSettingsPanel::presetChanged, this,
            [sizeSlider, size, opacitySlider, opacity](const vt::BrushPreset& preset) {
        const auto& settings = preset.settings();
        const QSignalBlocker b1(sizeSlider), b2(size), b3(opacitySlider), b4(opacity);
        sizeSlider->setValue(qBound(1, qRound(settings.dabWidth), 600));
        size->setValue(settings.dabWidth);
        opacitySlider->setValue(qBound(1, qRound(settings.opacity * 100.0), 100));
        opacity->setValue(settings.opacity * 100.0);
    });
}

void MainWindow::restoreStudioSettings() {
    constexpr int layoutVersion = 5;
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
            m_applyingBrushHistory = true;
            m_brushPanel->setPreset(preset);
            m_lastBrushPresetXml = preset.toXml();
            m_applyingBrushHistory = false;
            if (m_canvas) m_canvas->setBrushPreset(preset);
        }
    }
    const QString tool = settings.value(QStringLiteral("brush/tool"), QStringLiteral("TOOL_BRUSH")).toString();
    if (tool.startsWith(QStringLiteral("TOOL_"))) setActiveTool(tool);
    if (m_playbackFps) m_playbackFps->setValue(settings.value(QStringLiteral("timeline/fps"), 12).toInt());
    if (m_loopToggle) m_loopToggle->setChecked(settings.value(QStringLiteral("timeline/loop"), true).toBool());
    if (m_alphaLockToggle) m_alphaLockToggle->setChecked(settings.value(QStringLiteral("canvas/alphaLock"), false).toBool());
    if (m_stabilizerToggle) m_stabilizerToggle->setChecked(settings.value(QStringLiteral("canvas/stabilizer"), false).toBool());
}

void MainWindow::saveStudioSettings() {
    constexpr int layoutVersion = 5;
    QSettings settings(QStringLiteral("VibeToon"), QStringLiteral("Studio"));
    settings.setValue(QStringLiteral("window/layoutVersion"), layoutVersion);
    vt::shell::saveWindowState(*this, settings, layoutVersion);
    if (m_brushPanel) settings.setValue(QStringLiteral("brush/preset"), m_brushPanel->preset().toXml());
    settings.setValue(QStringLiteral("brush/tool"), m_activeTool);
    if (m_playbackFps) settings.setValue(QStringLiteral("timeline/fps"), m_playbackFps->value());
    if (m_loopToggle) settings.setValue(QStringLiteral("timeline/loop"), m_loopToggle->isChecked());
    if (m_alphaLockToggle) settings.setValue(QStringLiteral("canvas/alphaLock"), m_alphaLockToggle->isChecked());
    if (m_stabilizerToggle) settings.setValue(QStringLiteral("canvas/stabilizer"), m_stabilizerToggle->isChecked());
    settings.sync();
}

void MainWindow::buildStudioDocks() {
    // Compose ToolBox layout: a three-column tool grid above a single scrollable color/options column.
    auto* toolbox = new QWidget(this);
    auto* toolboxLayout = new QVBoxLayout(toolbox);
    toolboxLayout->setContentsMargins(7, 6, 7, 6);
    toolboxLayout->setSpacing(6);
    auto* toolGrid = new QGridLayout;
    toolGrid->setContentsMargins(0, 0, 0, 0);
    toolGrid->setHorizontalSpacing(6);
    toolGrid->setVerticalSpacing(6);
    const struct Tool { const char* id; const char* title; const char* shortName; const char* icon; } toolItems[] = {
        // Compose's six primary tools occupy the first two rows in its established order.
        {"TOOL_BRUSH", "Brush", "Brush", ":/tabler/brush.svg"},
        {"TOOL_MARKER", "Marker", "Marker", ":/tabler/marker.svg"},
        {"TOOL_ERASER", "Eraser", "Eraser", ":/tabler/eraser.svg"},
        {"TOOL_EYEDROPPER", "Color sampler", "Pick", ":/tabler/eyedropper.svg"},
        {"TOOL_HAND", "Pan", "Pan", ":/breeze/transform-move.svg"},
        {"TOOL_ZOOM", "Zoom", "Zoom", ":/breeze/zoom-in.svg"},
        // Qt-only tools remain available after the Compose-matching primary set.
        {"TOOL_SMUDGE", "Smudge", "Smudge", ":/tabler/focus-2.svg"},
        {"TOOL_BUCKET", "Fill", "Fill", ":/breeze/tool_flood_fill.svg"},
        {"TOOL_MARQUEE", "Rectangular selection", "Select", ":/breeze/edit-select.svg"},
        {"TOOL_LASSO", "Freehand selection", "Lasso", ":/breeze/edit-select-lasso.svg"},
    };
    for (int i = 0; i < int(std::size(toolItems)); ++i) {
        const auto& item = toolItems[i];
        auto* button = new QToolButton(toolbox);
        button->setIcon(QIcon(QString::fromLatin1(item.icon)));
        button->setIconSize(QSize(21, 21));
        button->setText(QString::fromLatin1(item.shortName));
        button->setToolButtonStyle(Qt::ToolButtonTextUnderIcon);
        button->setToolTip(QString::fromLatin1(item.title));
        button->setAccessibleName(QString::fromLatin1(item.title));
        button->setCheckable(true);
        button->setAutoRaise(true);
        button->setFixedSize(52, 48);
        button->setStyleSheet(QStringLiteral("QToolButton { font-size:8pt; background:#383838; border:1px solid #1A1A1A; border-radius:3px; }"
            "QToolButton:checked { background:#4A6984; border-color:#5A7C99; color:#F3F3F3; }"));
        button->setProperty("actionId", QString::fromLatin1(item.id));
        toolGrid->addWidget(button, i / 3, i % 3);
        connect(button, &QToolButton::clicked, this,
                [this, id = QString::fromLatin1(item.id)] { setActiveTool(id); });
        if (m_activeTool == QLatin1String(item.id)) button->setChecked(true);
    }
    toolboxLayout->addLayout(toolGrid);
    auto* selectionTools = new QHBoxLayout;
    auto* clearSelection = new QToolButton(toolbox);
    clearSelection->setText(QStringLiteral("Clear selection"));
    clearSelection->setToolTip(QStringLiteral("Clear selection pixels · Delete"));
    auto* deselect = new QToolButton(toolbox);
    deselect->setText(QStringLiteral("Deselect"));
    deselect->setToolTip(QStringLiteral("Deselect · Ctrl+D / Esc"));
    selectionTools->addWidget(clearSelection);
    selectionTools->addWidget(deselect);
    toolboxLayout->addLayout(selectionTools);
    connect(clearSelection, &QToolButton::clicked, this, [this] { runAction(QStringLiteral("CLEAR_SELECTION_PIXELS")); });
    connect(deselect, &QToolButton::clicked, this, [this] { runAction(QStringLiteral("DESELECT")); });

    auto* toolDetailsScroll = new QScrollArea(toolbox);
    toolDetailsScroll->setObjectName(QStringLiteral("toolboxDetailsScroll"));
    toolDetailsScroll->setWidgetResizable(true);
    toolDetailsScroll->setFrameShape(QFrame::NoFrame);
    toolDetailsScroll->setHorizontalScrollBarPolicy(Qt::ScrollBarAlwaysOff);
    auto* toolDetails = new QWidget(toolDetailsScroll);
    auto* toolDetailsLayout = new QVBoxLayout(toolDetails);
    toolDetailsLayout->setContentsMargins(0, 2, 0, 2);
    toolDetailsLayout->setSpacing(8);
    toolDetailsScroll->setWidget(toolDetails);
    toolboxLayout->addWidget(toolDetailsScroll, 1);

    m_toolboxDock = new QDockWidget(QStringLiteral("Tools"), this);
    m_toolboxDock->setObjectName(QStringLiteral("toolboxDock"));
    m_toolboxDock->setFeatures(QDockWidget::DockWidgetMovable | QDockWidget::DockWidgetFloatable);
    m_toolboxDock->setWidget(toolbox);
    m_toolboxDock->setMinimumWidth(238);
    m_toolboxDock->setMaximumWidth(280);
    addDockWidget(Qt::LeftDockWidgetArea, m_toolboxDock);

    // Layers live in their own right-side dock, no longer combined with the toolbox.
    auto* layers = new QWidget(this);
    auto* layersLayout = new QVBoxLayout(layers);
    layersLayout->setContentsMargins(5, 5, 5, 5);
    auto* hierarchyTree = new HierarchicalLayerTreeWidget(layers);
    m_layerTree = hierarchyTree;
    m_layerTree->setDragEnabled(true);
    m_layerTree->setAcceptDrops(true);
    m_layerTree->setDropIndicatorShown(true);
    m_layerTree->setDragDropMode(QAbstractItemView::InternalMove);
    m_layerTree->setDefaultDropAction(Qt::MoveAction);
    hierarchyTree->onLayerDrop = [this](int sourceId, int targetId, HierarchicalLayerTreeWidget::DropPosition position, bool above) {
        bool moved = false;
        if (position == HierarchicalLayerTreeWidget::DropPosition::Viewport || targetId < 0) {
            moved = m_canvas->layerStack().reparentLayer(sourceId, -1);
        } else if (position == HierarchicalLayerTreeWidget::DropPosition::OnItem && m_canvas->layerStack().isGroup(targetId)) {
            moved = m_canvas->layerStack().reparentLayer(sourceId, targetId);
        } else {
            moved = m_canvas->layerStack().moveLayerRelativeTo(sourceId, targetId,
                position == HierarchicalLayerTreeWidget::DropPosition::AboveItem ||
                    (position == HierarchicalLayerTreeWidget::DropPosition::OnItem && above));
        }
        if (!moved) return false;
        recordStructureEdit();
        rebuildLayerTree(); rebuildTimelineGrid();
        m_canvas->requestFullFrame();
        return true;
    };
    m_layerTree->setHeaderLabels({QStringLiteral("Name"), QStringLiteral("Visible"), QStringLiteral("Lock"), QStringLiteral("State")});
    m_layerTree->setRootIsDecorated(true);
    m_layerTree->setAlternatingRowColors(true);
    m_layerTree->setSelectionMode(QAbstractItemView::ExtendedSelection);
    connect(m_layerTree, &QTreeWidget::itemExpanded, this, [this](QTreeWidgetItem* item) {
        const int id = item->data(0, Qt::UserRole).toInt();
        if (auto* layer = m_canvas->layerStack().layerById(id); layer && layer->group) {
            layer->expanded = true;
            item->setText(0, QStringLiteral("▾  ") + layer->name);
            rebuildTimelineGrid();
        }
    });
    connect(m_layerTree, &QTreeWidget::itemCollapsed, this, [this](QTreeWidgetItem* item) {
        const int id = item->data(0, Qt::UserRole).toInt();
        if (auto* layer = m_canvas->layerStack().layerById(id); layer && layer->group) {
            layer->expanded = false;
            item->setText(0, QStringLiteral("▸  ") + layer->name);
            rebuildTimelineGrid();
        }
    });
    m_layerTree->setMinimumWidth(190);
    layersLayout->addWidget(m_layerTree, 1);
    auto* layerButtons = new QHBoxLayout;
    auto* addLayer = new QPushButton(QStringLiteral("+"), layers);
    auto* removeLayer = new QPushButton(QStringLiteral("−"), layers);
    auto* moveUp = new QPushButton(QStringLiteral("↑"), layers);
    auto* moveDown = new QPushButton(QStringLiteral("↓"), layers);
    auto* groupLayers = new QPushButton(QStringLiteral("Group"), layers);
    auto* ungroupLayer = new QPushButton(QStringLiteral("Ungroup"), layers);
    for (QPushButton* button : {addLayer, removeLayer, moveUp, moveDown, groupLayers, ungroupLayer}) button->setMaximumHeight(28);
    layerButtons->addWidget(addLayer); layerButtons->addWidget(removeLayer);
    layerButtons->addWidget(groupLayers); layerButtons->addWidget(ungroupLayer);
    layerButtons->addWidget(moveUp); layerButtons->addWidget(moveDown);
    layersLayout->addLayout(layerButtons);
    m_layersDock = new QDockWidget(QStringLiteral("Layers"), this);
    m_layersDock->setObjectName(QStringLiteral("layersDock"));
    m_layersDock->setWidget(layers);
    m_layersDock->setMinimumWidth(220);
    addDockWidget(Qt::RightDockWidgetArea, m_layersDock);
    connect(addLayer, &QPushButton::clicked, this, [this] {
        resetEditHistoryForLayerChange();
        int parentId = -1;
        if (m_layerTree->currentItem()) {
            const int selectedId = m_layerTree->currentItem()->data(0, Qt::UserRole).toInt();
            parentId = m_canvas->layerStack().isGroup(selectedId) ? selectedId : m_canvas->layerStack().parentId(selectedId);
        }
        const int id = m_canvas->layerStack().addLayer(QString(), parentId);
        if (id <= 0) return;
        m_canvas->layerStack().setActiveLayer(id);
        m_timeline.addTrack(QStringLiteral("Layer %1").arg(id), id, false);
        m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        rebuildLayerTree(); rebuildTimelineGrid(); refreshTimelineSummary();
    });
    connect(groupLayers, &QPushButton::clicked, this, [this] {
        QVector<int> ids;
        for (QTreeWidgetItem* item : m_layerTree->selectedItems()) ids.push_back(item->data(0, Qt::UserRole).toInt());
        if (ids.isEmpty() && m_layerTree->currentItem()) ids.push_back(m_layerTree->currentItem()->data(0, Qt::UserRole).toInt());
        if (!m_canvas->layerStack().groupLayers(ids)) {
            statusBar()->showMessage(QStringLiteral("Select sibling layers to group"), 2500); return;
        }
        recordStructureEdit();
        rebuildLayerTree(); rebuildTimelineGrid(); m_canvas->requestFullFrame();
    });
    connect(ungroupLayer, &QPushButton::clicked, this, [this] {
        QTreeWidgetItem* item = m_layerTree->currentItem();
        if (!item || !m_canvas->layerStack().ungroupLayer(item->data(0, Qt::UserRole).toInt())) return;
        recordStructureEdit();
        rebuildLayerTree(); rebuildTimelineGrid(); m_canvas->requestFullFrame();
    });
    connect(removeLayer, &QPushButton::clicked, this, [this] {
        const int layerId = m_layerTree->currentItem()
            ? m_layerTree->currentItem()->data(0, Qt::UserRole).toInt() : m_canvas->layerStack().activeLayerId();
        QVector<int> removedLayers{layerId};
        std::function<void(int)> collect = [&](int parentId) {
            for (int child : m_canvas->layerStack().childrenOf(parentId)) {
                removedLayers.push_back(child);
                collect(child);
            }
        };
        collect(layerId);
        if (m_canvas->layerStack().layerCount() > 1) resetEditHistoryForLayerChange();
        if (!m_canvas->layerStack().removeLayer(layerId)) {
            statusBar()->showMessage(QStringLiteral("At least one raster layer must remain"), 2500); return;
        }
        QVector<int> trackIds;
        for (const auto& track : m_timeline.tracks()) if (removedLayers.contains(track.layerId)) trackIds.push_back(track.id);
        for (int trackId : trackIds) m_timeline.removeTrack(trackId, false);
        m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        rebuildLayerTree(); rebuildTimelineGrid(); refreshTimelineSummary();
    });
    connect(moveUp, &QPushButton::clicked, this, [this] {
        const int id = m_layerTree->currentItem() ? m_layerTree->currentItem()->data(0, Qt::UserRole).toInt() : m_canvas->layerStack().activeLayerId();
        if (m_canvas->layerStack().moveLayer(id, 1)) { recordStructureEdit(); rebuildLayerTree(); rebuildTimelineGrid(); m_canvas->requestFullFrame(); }
    });
    connect(moveDown, &QPushButton::clicked, this, [this] {
        const int id = m_layerTree->currentItem() ? m_layerTree->currentItem()->data(0, Qt::UserRole).toInt() : m_canvas->layerStack().activeLayerId();
        if (m_canvas->layerStack().moveLayer(id, -1)) { recordStructureEdit(); rebuildLayerTree(); rebuildTimelineGrid(); m_canvas->requestFullFrame(); }
    });
    connect(m_layerTree, &QTreeWidget::itemChanged, this, [this](QTreeWidgetItem* item, int column) {
        const int id = item->data(0, Qt::UserRole).toInt();
        if (column == 1) {
            m_canvas->layerStack().setVisible(id, item->checkState(1) == Qt::Checked);
            m_canvas->requestFullFrame();
        } else if (column == 2) {
            const bool locked = item->checkState(2) == Qt::Checked;
            m_canvas->layerStack().setLocked(id, locked);
            if (locked && id == m_canvas->layerStack().activeLayerId() && m_canvas->strokeRunning())
                m_canvas->cancelCurrentStroke();
            if (id == m_canvas->layerStack().activeLayerId())
                statusBar()->showMessage(locked ? QStringLiteral("Active layer is locked")
                                                : QStringLiteral("Active layer unlocked"), 2500);
        }
    });
    m_layerTree->setContextMenuPolicy(Qt::CustomContextMenu);
    connect(m_layerTree, &QWidget::customContextMenuRequested, this, [this](const QPoint& position) {
        auto* item = m_layerTree->itemAt(position);
        if (!item) return;
        m_layerTree->setCurrentItem(item);
        const int id = item->data(0, Qt::UserRole).toInt();
        QMenu context(this);
        QAction* addGroupAbove = context.addAction(QStringLiteral("Add Empty Group Above"));
        QAction* rename = context.addAction(QStringLiteral("Rename Layer…"));
        QAction* lock = context.addAction(m_canvas->layerStack().isLocked(id)
            ? QStringLiteral("Unlock Layer") : QStringLiteral("Lock Layer"));
        QMenu* parentMenu = context.addMenu(QStringLiteral("Move Layer To"));
        QAction* rootParent = parentMenu->addAction(QStringLiteral("Canvas Root"));
        rootParent->setData(-1);
        for (int i = 0; i < m_canvas->layerStack().layerCount(); ++i) {
            const auto* candidate = m_canvas->layerStack().layerAt(i);
            if (!candidate || !candidate->group || candidate->id == id) continue;
            QAction* moveToGroup = parentMenu->addAction(candidate->name);
            moveToGroup->setData(candidate->id);
            if (m_canvas->layerStack().parentId(id) == candidate->id) moveToGroup->setEnabled(false);
        }
        QAction* shiftLeft = nullptr;
        QAction* shiftRight = nullptr;
        if (m_canvas->layerStack().isGroup(id)) {
            context.addSeparator();
            shiftLeft = context.addAction(QStringLiteral("Shift Group Cels Left"));
            shiftRight = context.addAction(QStringLiteral("Shift Group Cels Right"));
        }
        QAction* chosen = context.exec(m_layerTree->viewport()->mapToGlobal(position));
        if (chosen == addGroupAbove) {
            const int parentId = m_canvas->layerStack().parentId(id);
            const int groupId = m_canvas->layerStack().addGroupAbove(id);
            if (groupId > 0) {
                if (parentId >= 0) m_canvas->layerStack().layerById(parentId)->expanded = true;
                recordStructureEdit();
                rebuildLayerTree(); rebuildTimelineGrid();
                std::function<QTreeWidgetItem*(QTreeWidgetItem*)> findItem = [&](QTreeWidgetItem* parent) -> QTreeWidgetItem* {
                    for (int i = 0; i < parent->childCount(); ++i) {
                        QTreeWidgetItem* child = parent->child(i);
                        if (child->data(0, Qt::UserRole).toInt() == groupId) return child;
                        if (QTreeWidgetItem* found = findItem(child)) return found;
                    }
                    return nullptr;
                };
                for (int i = 0; i < m_layerTree->topLevelItemCount(); ++i) {
                    QTreeWidgetItem* root = m_layerTree->topLevelItem(i);
                    if (root->data(0, Qt::UserRole).toInt() == groupId) { m_layerTree->setCurrentItem(root); break; }
                    if (QTreeWidgetItem* found = findItem(root)) { m_layerTree->setCurrentItem(found); break; }
                }
            }
            return;
        }
        if (chosen == lock) {
            const bool locked = !m_canvas->layerStack().isLocked(id);
            m_canvas->layerStack().setLocked(id, locked);
            if (locked && m_canvas->layerStack().effectivelyLocked(m_canvas->layerStack().activeLayerId()) && m_canvas->strokeRunning())
                m_canvas->cancelCurrentStroke();
            rebuildLayerTree();
            return;
        }
        if (chosen && chosen->parent() == parentMenu) {
            const int newParent = chosen->data().toInt();
            if (m_canvas->layerStack().reparentLayer(id, newParent)) {
                recordStructureEdit();
                rebuildLayerTree(); rebuildTimelineGrid(); m_canvas->requestFullFrame();
            }
            return;
        }
        if (chosen == shiftLeft || chosen == shiftRight) {
            QVector<int> descendantLayers;
            std::function<void(int)> collect = [&](int parentId) {
                for (int child : m_canvas->layerStack().childrenOf(parentId)) {
                    if (m_canvas->layerStack().isGroup(child)) collect(child);
                    else descendantLayers.push_back(child);
                }
            };
            collect(id);
            QVector<int> trackIds;
            for (const auto& track : m_timeline.tracks())
                if (descendantLayers.contains(track.layerId)) trackIds.push_back(track.id);
            if (!m_canvas->strokeRunning() && m_timeline.shiftTracks(trackIds, chosen == shiftRight ? 1 : -1)) {
                recordTimelineEdit();
                m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
                rebuildTimelineGrid(); refreshTimelineSummary();
            } else {
                statusBar()->showMessage(QStringLiteral("Group cels cannot move beyond timeline bounds"), 2500);
            }
            return;
        }
        if (chosen != rename) return;
        bool accepted = false;
        const QString name = QInputDialog::getText(this, QStringLiteral("Rename Layer"),
            QStringLiteral("Name:"), QLineEdit::Normal, item->text(0), &accepted).trimmed();
        if (!accepted || name.isEmpty() || !m_canvas->layerStack().setName(id, name)) return;
        for (const auto& track : m_timeline.tracks()) {
            if (track.layerId == id) { m_timeline.setTrackName(track.id, name); break; }
        }
        recordTimelineEdit();
        rebuildLayerTree();
        rebuildTimelineGrid();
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

    // Compose's Toolbox starts with its curated palette, advanced HSV selector, and color channels.
    auto* paletteWidget = new QWidget(this);
    auto* paletteLayout = new QVBoxLayout(paletteWidget);
    paletteLayout->setContentsMargins(6, 6, 6, 6);
    auto* colorButton = new QToolButton(paletteWidget);
    auto* colorPicker = new StudioColorPicker(paletteWidget);
    auto colorHue = std::make_shared<int>(0);
    colorButton->setObjectName(QStringLiteral("foregroundColorButton"));
    colorButton->setText(QStringLiteral("Foreground color"));
    colorButton->setToolButtonStyle(Qt::ToolButtonTextBesideIcon);
    auto applySwatch = [colorButton](const QColor& color) {
        QPixmap swatch(18, 18); swatch.fill(color); colorButton->setIcon(QIcon(swatch));
    };
    auto* colorFields = new QGridLayout;
    auto* hexField = new QLineEdit(paletteWidget);
    hexField->setObjectName(QStringLiteral("foregroundHex"));
    hexField->setMaxLength(9);
    hexField->setPlaceholderText(QStringLiteral("#RRGGBB[AA]"));
    colorFields->addWidget(new QLabel(QStringLiteral("HEX"), paletteWidget), 0, 0);
    colorFields->addWidget(hexField, 0, 1, 1, 3);
    auto makeColorChannel = [paletteWidget](const QString& name, int min, int max) {
        auto* spin = new QSpinBox(paletteWidget);
        spin->setRange(min, max);
        spin->setObjectName(name);
        spin->setButtonSymbols(QAbstractSpinBox::NoButtons);
        spin->setMaximumWidth(60);
        return spin;
    };
    auto* red = makeColorChannel(QStringLiteral("foregroundRed"), 0, 255);
    auto* green = makeColorChannel(QStringLiteral("foregroundGreen"), 0, 255);
    auto* blue = makeColorChannel(QStringLiteral("foregroundBlue"), 0, 255);
    auto* alpha = makeColorChannel(QStringLiteral("foregroundAlpha"), 0, 255);
    auto* hue = makeColorChannel(QStringLiteral("foregroundHue"), 0, 359);
    auto* saturation = makeColorChannel(QStringLiteral("foregroundSaturation"), 0, 100);
    auto* value = makeColorChannel(QStringLiteral("foregroundValue"), 0, 100);
    const struct { const char* label; QSpinBox* spin; int col; } rgbFields[] = {
        {"R", red, 0}, {"G", green, 1}, {"B", blue, 2}};
    for (const auto& field : rgbFields) {
        const int column = field.col * 2;
        colorFields->addWidget(new QLabel(QString::fromLatin1(field.label), paletteWidget), 1, column);
        colorFields->addWidget(field.spin, 1, column + 1);
    }
    colorFields->addWidget(new QLabel(QStringLiteral("A"), paletteWidget), 3, 0);
    colorFields->addWidget(alpha, 3, 1);
    const struct { const char* label; QSpinBox* spin; int col; } hsvFields[] = {
        {"H", hue, 0}, {"S", saturation, 1}, {"V", value, 2}};
    for (const auto& field : hsvFields) {
        const int column = field.col * 2;
        colorFields->addWidget(new QLabel(QString::fromLatin1(field.label), paletteWidget), 2, column);
        colorFields->addWidget(field.spin, 2, column + 1);
    }
    auto* recentSection = new QWidget(paletteWidget);
    auto* recentSectionLayout = new QVBoxLayout(recentSection);
    recentSectionLayout->setContentsMargins(0, 2, 0, 2);
    recentSectionLayout->setSpacing(2);
    recentSectionLayout->addWidget(new QLabel(QStringLiteral("RECENT"), recentSection));
    auto* recentColorRow = new QHBoxLayout;
    recentColorRow->setContentsMargins(0, 0, 0, 0);
    recentColorRow->setSpacing(3);
    recentSectionLayout->addLayout(recentColorRow);
    auto* colorHistoryTimer = new QTimer(paletteWidget);
    colorHistoryTimer->setSingleShot(true);
    colorHistoryTimer->setInterval(450);
    auto applyColor = [this, applySwatch, hexField, red, green, blue, alpha, hue, saturation, value, colorHistoryTimer, colorPicker, colorHue](const QColor& color, int preferredHue = -1) {
        if (!color.isValid()) return;
        int actualHue = -1;
        color.getHsv(&actualHue, nullptr, nullptr);
        if (preferredHue >= 0) *colorHue = preferredHue % 360;
        else if (actualHue >= 0) *colorHue = actualHue;
        m_canvas->setPaintColor(color);
        applySwatch(color);
        for (QToolButton* paletteSwatch : findChildren<QToolButton*>(QStringLiteral("composePaletteSwatch"))) {
            const QColor swatchColor = QColor::fromRgba(paletteSwatch->property("studioColor").toUInt());
            const bool selected = swatchColor.rgb() == color.rgb();
            paletteSwatch->setStyleSheet(QStringLiteral(
                "QToolButton { background:%1; border:%2px solid %3; border-radius:2px; padding:0; }")
                .arg(swatchColor.name()).arg(selected ? 2 : 1)
                .arg(selected ? QStringLiteral("#6CB4C8") : QStringLiteral("#3F3F3F")));
        }
        const QSignalBlocker bHex(hexField), bR(red), bG(green), bB(blue), bA(alpha), bH(hue), bS(saturation), bV(value);
        hexField->setText(color.alpha() == 255 ? color.name(QColor::HexRgb) : color.name(QColor::HexArgb));
        red->setValue(color.red()); green->setValue(color.green()); blue->setValue(color.blue()); alpha->setValue(color.alpha());
        int s = 0, v = 0;
        color.getHsv(nullptr, &s, &v);
        hue->setValue(*colorHue);
        saturation->setValue(qRound(s * 100.0 / 255.0));
        value->setValue(qRound(v * 100.0 / 255.0));
        colorPicker->setColor(color, *colorHue);
        colorHistoryTimer->start();
    };
    m_applyForegroundColor = [applyColor](const QColor& color) { applyColor(color); };
    colorPicker->setColorChanged([applyColor](const QColor& color, int selectedHue) { applyColor(color, selectedHue); });
    auto rebuildRecentColors = std::make_shared<std::function<void()>>();
    *rebuildRecentColors = [this, recentColorRow, recentSection, applyColor] {
        while (QLayoutItem* child = recentColorRow->takeAt(0)) {
            if (QWidget* widget = child->widget()) widget->deleteLater();
            delete child;
        }
        QSettings settings(QStringLiteral("VibeToon"), QStringLiteral("Studio"));
        const QStringList colors = settings.value(QStringLiteral("palette/recentColors"),
            QStringList{QStringLiteral("#FF18181C"), QStringLiteral("#FFE63434")}).toStringList();
        for (const QString& name : colors) {
            const QColor color(name);
            if (!color.isValid()) continue;
            auto* swatch = new QToolButton(recentSection);
            swatch->setFixedSize(15, 15);
            swatch->setToolTip(color.name(QColor::HexArgb));
            swatch->setStyleSheet(QStringLiteral("QToolButton { background:%1; border:1px solid #3F3F3F; padding:0; }")
                                      .arg(color.name(QColor::HexArgb)));
            connect(swatch, &QToolButton::clicked, recentSection, [applyColor, color] { applyColor(color); });
            recentColorRow->addWidget(swatch);
        }
        auto* clearRecent = new QToolButton(recentSection);
        clearRecent->setText(QStringLiteral("×"));
        clearRecent->setToolTip(QStringLiteral("Clear recent colors"));
        recentColorRow->addWidget(clearRecent);
        connect(clearRecent, &QToolButton::clicked, recentSection, [recentSection, recentColorRow] {
            QSettings settings(QStringLiteral("VibeToon"), QStringLiteral("Studio"));
            settings.remove(QStringLiteral("palette/recentColors"));
            while (QLayoutItem* child = recentColorRow->takeAt(0)) {
                if (QWidget* widget = child->widget()) widget->deleteLater();
                delete child;
            }
        });
    };
    connect(colorHistoryTimer, &QTimer::timeout, this, [this, rebuildRecentColors] {
        const QColor color = m_canvas->paintColor();
        if (!color.isValid()) return;
        QSettings settings(QStringLiteral("VibeToon"), QStringLiteral("Studio"));
        QStringList colors = settings.value(QStringLiteral("palette/recentColors")).toStringList();
        const QString name = color.name(QColor::HexArgb);
        colors.removeAll(name);
        colors.prepend(name);
        while (colors.size() > 8) colors.removeLast();
        settings.setValue(QStringLiteral("palette/recentColors"), colors);
        (*rebuildRecentColors)();
    });
    (*rebuildRecentColors)();
    applyColor(m_canvas->paintColor());
    connect(colorButton, &QToolButton::clicked, this, [this, applyColor] {
        const QColor chosen = QColorDialog::getColor(m_canvas->paintColor(), this, QStringLiteral("Foreground color"),
                                                       QColorDialog::ShowAlphaChannel);
        if (chosen.isValid()) applyColor(chosen);
    });
    auto applyRgb = [applyColor, red, green, blue, alpha] {
        applyColor(QColor(red->value(), green->value(), blue->value(), alpha->value()));
    };
    for (QSpinBox* spin : {red, green, blue, alpha})
        connect(spin, qOverload<int>(&QSpinBox::valueChanged), this, [applyRgb](int) { applyRgb(); });
    auto applyHsv = [applyColor, hue, saturation, value, alpha] {
        applyColor(QColor::fromHsv(hue->value(), qRound(saturation->value() * 255.0 / 100.0),
                                   qRound(value->value() * 255.0 / 100.0), alpha->value()), hue->value());
    };
    for (QSpinBox* spin : {hue, saturation, value})
        connect(spin, qOverload<int>(&QSpinBox::valueChanged), this, [applyHsv](int) { applyHsv(); });
    connect(hexField, &QLineEdit::editingFinished, this, [hexField, applyColor] {
        const QColor parsed(hexField->text().trimmed());
        if (parsed.isValid()) applyColor(parsed);
        else hexField->setStyleSheet(QStringLiteral("border:1px solid #D06A6A;"));
    });
    connect(hexField, &QLineEdit::textEdited, this, [hexField] { hexField->setStyleSheet(QString()); });
    auto* paletteScroll = new QScrollArea(paletteWidget);
    paletteScroll->setWidgetResizable(true);
    paletteScroll->setFrameShape(QFrame::NoFrame);
    auto* swatches = new QWidget(paletteScroll);
    auto* paletteGrid = new QGridLayout(swatches);
    paletteGrid->setContentsMargins(2, 2, 2, 2);
    paletteGrid->setSpacing(4);
    const struct { const char* name; const char* hex; } paletteColors[] = {
        {"White", "#FFFFFF"}, {"Gray 90", "#E6E6E6"}, {"Gray 78", "#C8C8C8"}, {"Gray 65", "#A6A6A6"},
        {"Gray 52", "#858585"}, {"Gray 40", "#666666"}, {"Gray 28", "#474747"}, {"Gray 18", "#2E2E2E"},
        {"Charcoal", "#1A1A1A"}, {"Black", "#000000"}, {"Crimson", "#8F1D21"}, {"Scarlet", "#D7262E"},
        {"Coral", "#F25C54"}, {"Apricot", "#F7B267"}, {"Amber", "#F48C06"}, {"Tangerine", "#E85D04"},
        {"Rust", "#9D4EDD"}, {"Plum", "#5A189A"}, {"Magenta", "#E01E84"}, {"Rose", "#FF70A6"},
        {"Lemon", "#FFF36D"}, {"Gold", "#FFD166"}, {"Sand", "#E9C46A"}, {"Lime", "#80ED99"},
        {"Emerald", "#2EC4B6"}, {"Forest", "#2A9D8F"}, {"Moss", "#4F772D"}, {"Olive", "#606C38"},
        {"Mint", "#A8DADC"}, {"Seafoam", "#52B788"}, {"Sky", "#4CC9F0"}, {"Cerulean", "#0096C7"},
        {"Cobalt", "#0077B6"}, {"Navy", "#1D3557"}, {"Indigo", "#3A0CA3"}, {"Lavender", "#B8B8FF"},
        {"Peach", "#FFD6BA"}, {"Warm Skin", "#E6A17E"}, {"Sienna", "#9C6644"}, {"Umber", "#582F0E"},
    };
    for (int i = 0; i < int(std::size(paletteColors)); ++i) {
        const QColor color(QString::fromLatin1(paletteColors[i].hex));
        auto* swatch = new QToolButton(swatches);
        swatch->setObjectName(QStringLiteral("composePaletteSwatch"));
        swatch->setProperty("studioColor", color.rgba());
        swatch->setFixedSize(17, 17);
        swatch->setStyleSheet(QStringLiteral("QToolButton { background:%1; border:1px solid #45464D; border-radius:2px; padding:0; }")
                                  .arg(color.name()));
        swatch->setToolTip(QStringLiteral("%1 · %2").arg(QString::fromLatin1(paletteColors[i].name), color.name()));
        connect(swatch, &QToolButton::clicked, this, [applyColor, color] { applyColor(color); });
        paletteGrid->addWidget(swatch, i / 10, i % 10);
    }
    paletteScroll->setWidget(swatches);
    paletteScroll->setMaximumHeight(90);
    paletteLayout->addWidget(new QLabel(QStringLiteral("PALETTE"), paletteWidget));
    paletteLayout->addWidget(paletteScroll);
    paletteLayout->addWidget(new QLabel(QStringLiteral("ADVANCED COLOR SELECTOR"), paletteWidget));
    colorPicker->setSizePolicy(QSizePolicy::Fixed, QSizePolicy::Fixed);
    paletteLayout->addWidget(colorPicker, 0, Qt::AlignHCenter);
    paletteLayout->addWidget(colorButton);
    paletteLayout->addLayout(colorFields);
    paletteLayout->addWidget(recentSection);
    toolDetailsLayout->addWidget(paletteWidget);

    // Detailed brush, bucket and layer controls stay in the Toolbox's scrollable detail column;
    // the compact horizontal Tool Options bar above the canvas mirrors frequently used controls.
    auto* settingsWidget = new QWidget(this);
    auto* settingsLayout = new QVBoxLayout(settingsWidget);
    settingsLayout->setContentsMargins(6, 6, 6, 6);
    auto* opacityLabel = new QLabel(QStringLiteral("Active Layer Opacity"), settingsWidget);
    settingsLayout->addWidget(opacityLabel);
    m_layerOpacity = new QSlider(Qt::Horizontal, settingsWidget);
    m_layerOpacity->setRange(0, 100); m_layerOpacity->setValue(100);
    m_layerOpacity->setToolTip(QStringLiteral("Opacity активного слоя"));
    settingsLayout->addWidget(m_layerOpacity);

    auto* fillToleranceLabel = new QLabel(QStringLiteral("Bucket tolerance · 0"), settingsWidget);
    m_fillTolerance = new QSlider(Qt::Horizontal, settingsWidget);
    m_fillTolerance->setObjectName(QStringLiteral("bucketTolerance"));
    m_fillTolerance->setRange(0, 255); m_fillTolerance->setValue(0);
    m_fillTolerance->setToolTip(QStringLiteral("RGBA tolerance, 0–255"));
    settingsLayout->addWidget(fillToleranceLabel); settingsLayout->addWidget(m_fillTolerance);
    connect(m_fillTolerance, &QSlider::valueChanged, this, [fillToleranceLabel](int value) {
        fillToleranceLabel->setText(QStringLiteral("Bucket tolerance · %1").arg(value));
    });
    auto* fillGrowLabel = new QLabel(QStringLiteral("Bucket grow · 0 px"), settingsWidget);
    m_fillGrow = new QSlider(Qt::Horizontal, settingsWidget);
    m_fillGrow->setObjectName(QStringLiteral("bucketGrow"));
    m_fillGrow->setRange(-32, 32); m_fillGrow->setValue(0);
    m_fillGrow->setToolTip(QStringLiteral("Expand edge (>0) / contract (<0), px"));
    settingsLayout->addWidget(fillGrowLabel); settingsLayout->addWidget(m_fillGrow);
    connect(m_fillGrow, &QSlider::valueChanged, this, [fillGrowLabel](int value) {
        fillGrowLabel->setText(QStringLiteral("Bucket grow · %1 px").arg(value));
    });
    connect(m_layerOpacity, &QSlider::valueChanged, this, [this, opacityLabel](int value) {
        const int id = m_canvas->layerStack().activeLayerId();
        if (m_canvas->layerStack().setOpacity(id, value / 100.0)) {
            opacityLabel->setText(QStringLiteral("Active Layer Opacity · %1%").arg(value));
            m_canvas->requestFullFrame();
        }
    });
    settingsLayout->addWidget(new QLabel(QStringLiteral("Brush Blend Mode"), settingsWidget));
    m_toolBlendMode = new QComboBox(settingsWidget);
    m_toolBlendMode->setObjectName(QStringLiteral("toolOptionBlendMode"));
    m_toolBlendMode->addItems(m_canvas->availableBlendModes());
    m_toolBlendMode->setCurrentText(m_canvas->blendMode());
    m_toolBlendMode->setToolTip(QStringLiteral("Paint compositing mode"));
    settingsLayout->addWidget(m_toolBlendMode);
    connect(m_toolBlendMode, &QComboBox::currentTextChanged, this, [this](const QString& mode) {
        if (m_canvas->setBlendMode(mode)) m_canvas->requestFullFrame();
    });
    auto* dither = new QCheckBox(QStringLiteral("Dithering"), settingsWidget);
    connect(dither, &QCheckBox::toggled, m_canvas, &CanvasHostWidget::setDitheringEnabled);
    settingsLayout->addWidget(dither);
    auto* toolOptionChips = new QHBoxLayout;
    m_alphaLockToggle = new QCheckBox(QStringLiteral("Alpha lock"), settingsWidget);
    m_stabilizerToggle = new QCheckBox(QStringLiteral("Stabilizer"), settingsWidget);
    connect(m_alphaLockToggle, &QCheckBox::toggled, m_canvas, &CanvasHostWidget::setAlphaLockEnabled);
    connect(m_stabilizerToggle, &QCheckBox::toggled, m_canvas, &CanvasHostWidget::setStabilizerEnabled);
    toolOptionChips->addWidget(m_alphaLockToggle);
    toolOptionChips->addWidget(m_stabilizerToggle);
    toolOptionChips->addStretch(1);
    settingsLayout->addLayout(toolOptionChips);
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
    toolDetailsLayout->addWidget(settingsWidget);

    // Compose brush library counterpart: built-ins plus persistent named BrushPreset XML.
    auto* presetWidget = new QWidget(this);
    auto* presetLayout = new QVBoxLayout(presetWidget);
    presetLayout->setContentsMargins(6, 6, 6, 6);
    auto* presets = new QListWidget(presetWidget);
    presets->setObjectName(QStringLiteral("brushPresetsList"));
    auto addPresetItem = [presets](const QString& name, const vt::BrushPreset& preset, bool custom) {
        auto* item = new QListWidgetItem(name, presets);
        item->setData(Qt::UserRole, preset.toXml());
        item->setData(Qt::UserRole + 1, custom);
        return item;
    };
    auto base = m_brushPanel->preset().settings();
    addPresetItem(QStringLiteral("Ink pen"), m_brushPanel->preset(), false);
    auto round = base; round.engineMode = vt::BrushEngineMode::Paint; round.hardness = 0.75; round.flow = 1.0;
    addPresetItem(QStringLiteral("Basic Round"), vt::BrushPreset(round), false);
    auto soft = base; soft.engineMode = vt::BrushEngineMode::Paint; soft.hardness = 0.25; soft.flow = 0.65;
    addPresetItem(QStringLiteral("Soft Brush"), vt::BrushPreset(soft), false);
    auto smudge = base; smudge.engineMode = vt::BrushEngineMode::Smudge; smudge.smudgeStrength = 0.6; smudge.smudgeLength = 1.0;
    addPresetItem(QStringLiteral("Smudge"), vt::BrushPreset(smudge), false);
    QSettings presetSettings(QStringLiteral("VibeToon"), QStringLiteral("Studio"));
    QJsonParseError presetParseError{};
    const auto storedLibrary = QJsonDocument::fromJson(
        presetSettings.value(QStringLiteral("brush/library")).toByteArray(), &presetParseError);
    auto presetLibrary = std::make_shared<QJsonObject>(presetParseError.error == QJsonParseError::NoError
        ? storedLibrary.object() : QJsonObject{});
    for (const QString& name : presetLibrary->keys()) {
        vt::BrushPreset preset;
        if (preset.fromXml(presetLibrary->value(name).toString())) addPresetItem(name, preset, true);
    }
    presetLayout->addWidget(presets, 1);
    auto* presetHint = new QLabel(QStringLiteral("Choose a preset or save the current brush settings." ), presetWidget);
    presetHint->setWordWrap(true);
    presetLayout->addWidget(presetHint);
    auto* presetButtons = new QGridLayout;
    auto* savePreset = new QPushButton(QStringLiteral("Save Current"), presetWidget);
    auto* importPreset = new QPushButton(QStringLiteral("Import XML…"), presetWidget);
    auto* exportPreset = new QPushButton(QStringLiteral("Export XML…"), presetWidget);
    auto* deletePreset = new QPushButton(QStringLiteral("Delete"), presetWidget);
    presetButtons->addWidget(savePreset, 0, 0, 1, 2);
    presetButtons->addWidget(importPreset, 1, 0);
    presetButtons->addWidget(exportPreset, 1, 1);
    presetButtons->addWidget(deletePreset, 2, 0, 1, 2);
    auto* undoPreset = new QPushButton(QStringLiteral("Undo"), presetWidget);
    auto* redoPreset = new QPushButton(QStringLiteral("Redo"), presetWidget);
    undoPreset->setEnabled(m_brushPresetHistory && m_brushPresetHistory->canUndo());
    redoPreset->setEnabled(m_brushPresetHistory && m_brushPresetHistory->canRedo());
    presetButtons->addWidget(undoPreset, 3, 0);
    presetButtons->addWidget(redoPreset, 3, 1);
    connect(undoPreset, &QPushButton::clicked, m_brushPresetHistory, &QUndoStack::undo);
    connect(redoPreset, &QPushButton::clicked, m_brushPresetHistory, &QUndoStack::redo);
    connect(m_brushPresetHistory, &QUndoStack::canUndoChanged, undoPreset, &QPushButton::setEnabled);
    connect(m_brushPresetHistory, &QUndoStack::canRedoChanged, redoPreset, &QPushButton::setEnabled);
    presetLayout->addLayout(presetButtons);
    connect(presets, &QListWidget::currentRowChanged, this, [this, presets](int row) {
        if (row < 0 || !m_brushPanel) return;
        const auto* item = presets->item(row);
        vt::BrushPreset preset;
        if (!preset.fromXml(item->data(Qt::UserRole).toString())) return;
        m_brushPanel->setPreset(preset);
        m_canvas->setBrushPreset(preset);
        if (preset.settings().engineMode == vt::BrushEngineMode::Smudge) setActiveTool(QStringLiteral("TOOL_SMUDGE"));
        else if (m_activeTool == QLatin1String("TOOL_SMUDGE")) setActiveTool(QStringLiteral("TOOL_BRUSH"));
    });
    presets->setCurrentRow(0);
    connect(savePreset, &QPushButton::clicked, this, [this, presets, presetLibrary] {
        bool accepted = false;
        const QString name = QInputDialog::getText(this, QStringLiteral("Save Preset"),
            QStringLiteral("Name:"), QLineEdit::Normal, QString(), &accepted).trimmed();
        if (!accepted || name.isEmpty()) return;
        presetLibrary->insert(name, m_brushPanel->preset().toXml());
        QSettings settings(QStringLiteral("VibeToon"), QStringLiteral("Studio"));
        settings.setValue(QStringLiteral("brush/library"), QJsonDocument(*presetLibrary).toJson(QJsonDocument::Compact));
        for (int i = 0; i < presets->count(); ++i) {
            if (presets->item(i)->text() == name && presets->item(i)->data(Qt::UserRole + 1).toBool()) {
                presets->takeItem(i); break;
            }
        }
        auto* item = new QListWidgetItem(name, presets);
        item->setData(Qt::UserRole, m_brushPanel->preset().toXml());
        item->setData(Qt::UserRole + 1, true);
        presets->setCurrentItem(item);
    });
    connect(importPreset, &QPushButton::clicked, this, [this, presets, presetLibrary] {
        const QString path = QFileDialog::getOpenFileName(this, QStringLiteral("Import Brush Preset"), {},
                                                           QStringLiteral("Brush preset XML (*.xml);;All files (*)"));
        if (path.isEmpty()) return;
        QFile file(path);
        if (!file.open(QIODevice::ReadOnly)) { QMessageBox::warning(this, QStringLiteral("Импорт"), file.errorString()); return; }
        vt::BrushPreset preset;
        if (!preset.fromXml(QString::fromUtf8(file.readAll()))) {
            QMessageBox::warning(this, QStringLiteral("Импорт"), QStringLiteral("The file does not contain a valid brush preset." )); return;
        }
        const QString name = QFileInfo(path).completeBaseName();
        presetLibrary->insert(name, preset.toXml());
        QSettings settings(QStringLiteral("VibeToon"), QStringLiteral("Studio"));
        settings.setValue(QStringLiteral("brush/library"), QJsonDocument(*presetLibrary).toJson(QJsonDocument::Compact));
        auto* item = new QListWidgetItem(name, presets);
        item->setData(Qt::UserRole, preset.toXml()); item->setData(Qt::UserRole + 1, true);
        presets->setCurrentItem(item);
    });
    connect(exportPreset, &QPushButton::clicked, this, [this, presets] {
        const auto* item = presets->currentItem();
        if (!item) return;
        const QString path = QFileDialog::getSaveFileName(this, QStringLiteral("Export Brush Preset"),
            item->text() + QStringLiteral(".xml"), QStringLiteral("Brush preset XML (*.xml)"));
        if (path.isEmpty()) return;
        QFile file(path);
        if (!file.open(QIODevice::WriteOnly | QIODevice::Truncate)) { QMessageBox::warning(this, QStringLiteral("Экспорт"), file.errorString()); return; }
        file.write(item->data(Qt::UserRole).toString().toUtf8());
    });
    connect(deletePreset, &QPushButton::clicked, this, [this, presets, presetLibrary] {
        const int row = presets->currentRow();
        auto* item = presets->currentItem();
        if (!item || !item->data(Qt::UserRole + 1).toBool()) return;
        presetLibrary->remove(item->text());
        QSettings settings(QStringLiteral("VibeToon"), QStringLiteral("Studio"));
        settings.setValue(QStringLiteral("brush/library"), QJsonDocument(*presetLibrary).toJson(QJsonDocument::Compact));
        delete presets->takeItem(row);
    });
    m_brushesDock = new QDockWidget(QStringLiteral("Brushes / Presets"), this);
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
    m_diagnosticsDock = new QDockWidget(QStringLiteral("Diagnostics (Optional)"), this);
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
    auto* play = makeTransport(QStringLiteral("▶")); play->setObjectName(QStringLiteral("timelinePlayPause")); play->setCheckable(true);
    m_timelinePlay = play;
    auto* next = makeTransport(QStringLiteral("▶|"));
    auto* markIn = makeTransport(QStringLiteral("In"));
    auto* markOut = makeTransport(QStringLiteral("Out"));
    auto* range = makeTransport(QStringLiteral("I–O"));
    auto* hold = makeTransport(QStringLiteral("Hold"));
    auto* blank = makeTransport(QStringLiteral("+Frame"));
    auto* ripple = makeTransport(QStringLiteral("Ripple"));
    auto* addCelButton = makeTransport(QStringLiteral("+ Cel"));
    auto* duplicateCelButton = makeTransport(QStringLiteral("Dup Cel"));
    auto* extendCelButton = makeTransport(QStringLiteral("+1f"));
    auto* shortenCelButton = makeTransport(QStringLiteral("−1f"));
    auto* deleteCelButton = makeTransport(QStringLiteral("Del Cel"));
    auto* addTrack = makeTransport(QStringLiteral("+ Track"));
    auto* timelineInfo = new QLabel(timeline);
    m_timelineInfo = timelineInfo;
    transport->addWidget(timelineInfo); transport->addStretch(1); timelineLayout->addLayout(transport);
    m_timelineScrubber = new QSlider(Qt::Horizontal, timeline);
    m_timelineScrubber->setRange(0, 0); timelineLayout->addWidget(m_timelineScrubber);
    auto* onionRow = new QHBoxLayout;
    auto* onionEnabled = new QCheckBox(QStringLiteral("Onion"), timeline);
    onionEnabled->setObjectName(QStringLiteral("timelineOnionEnabled"));
    onionEnabled->setChecked(m_onionSkin.enabled);
    m_onionToggle = onionEnabled;
    m_loopToggle = new QCheckBox(QStringLiteral("Loop"), timeline);
    m_loopToggle->setObjectName(QStringLiteral("timelineLoopEnabled"));
    m_loopToggle->setChecked(true);
    auto* fpsLabel = new QLabel(QStringLiteral("FPS"), timeline);
    m_playbackFps = new QSpinBox(timeline);
    m_playbackFps->setObjectName(QStringLiteral("timelineFps"));
    m_playbackFps->setRange(1, 60);
    m_playbackFps->setValue(12);
    auto* onionKeys = new QCheckBox(QStringLiteral("Keyframes Only"), timeline);
    onionKeys->setObjectName(QStringLiteral("timelineOnionKeyframesOnly"));
    onionKeys->setChecked(m_onionSkin.keyframesOnly);
    auto* onionBefore = new QSpinBox(timeline); onionBefore->setObjectName(QStringLiteral("timelineOnionBefore"));
    onionBefore->setRange(0, 5); onionBefore->setValue(m_onionSkin.before); onionBefore->setPrefix(QStringLiteral("← "));
    auto* onionAfter = new QSpinBox(timeline); onionAfter->setObjectName(QStringLiteral("timelineOnionAfter"));
    onionAfter->setRange(0, 5); onionAfter->setValue(m_onionSkin.after); onionAfter->setPrefix(QStringLiteral("→ "));
    auto* onionOpacity = new QSlider(Qt::Horizontal, timeline);
    onionOpacity->setObjectName(QStringLiteral("timelineOnionOpacity"));
    onionOpacity->setRange(0, 100); onionOpacity->setValue(qRound(m_onionSkin.opacity * 100)); onionOpacity->setMaximumWidth(90);
    auto* onionFalloff = new QSlider(Qt::Horizontal, timeline);
    onionFalloff->setObjectName(QStringLiteral("timelineOnionFalloff"));
    onionFalloff->setRange(0, 100); onionFalloff->setValue(qRound(m_onionSkin.falloff * 100)); onionFalloff->setMaximumWidth(90);
    auto* previousTint = new QToolButton(timeline);
    previousTint->setObjectName(QStringLiteral("timelineOnionPreviousTint"));
    previousTint->setText(QStringLiteral("Prev tint"));
    auto* nextTint = new QToolButton(timeline);
    nextTint->setObjectName(QStringLiteral("timelineOnionNextTint"));
    nextTint->setText(QStringLiteral("Next tint"));
    auto tintColor = [](quint32 rgb) { return QColor((rgb >> 16) & 0xff, (rgb >> 8) & 0xff, rgb & 0xff); };
    auto tintButtonStyle = [tintColor](QToolButton* button, quint32 rgb) {
        button->setStyleSheet(QStringLiteral("QToolButton { border: 1px solid #555; border-radius: 3px; background: %1; color: white; padding: 3px 7px; }")
                                  .arg(tintColor(rgb).name()));
    };
    tintButtonStyle(previousTint, m_onionSkin.previousTint);
    tintButtonStyle(nextTint, m_onionSkin.nextTint);
    onionRow->addWidget(onionEnabled); onionRow->addWidget(m_loopToggle); onionRow->addWidget(fpsLabel); onionRow->addWidget(m_playbackFps);
    onionRow->addWidget(onionBefore); onionRow->addWidget(onionAfter);
    onionRow->addWidget(onionKeys); onionRow->addWidget(new QLabel(QStringLiteral("α"), timeline)); onionRow->addWidget(onionOpacity);
    onionRow->addWidget(new QLabel(QStringLiteral("Falloff"), timeline)); onionRow->addWidget(onionFalloff);
    onionRow->addWidget(previousTint); onionRow->addWidget(nextTint);
    onionRow->addStretch(1); timelineLayout->addLayout(onionRow);
    m_timeline.addTrack(QStringLiteral("Layer 1"), m_canvas->layerStack().activeLayerId(), false);
    m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
    m_timelineGrid = new QTableWidget(timeline);
    m_timelineGrid->setSelectionMode(QAbstractItemView::ExtendedSelection);
    m_timelineGrid->setSelectionBehavior(QAbstractItemView::SelectItems);
    m_timelineGrid->horizontalHeader()->setDefaultSectionSize(54);
    m_timelineGrid->horizontalHeader()->setFixedHeight(22);
    m_timelineGrid->horizontalHeader()->setSectionResizeMode(QHeaderView::Fixed);
    m_timelineGrid->verticalHeader()->setDefaultSectionSize(44);
    m_timelineGrid->verticalHeader()->setFixedWidth(156);
    m_timelineGrid->verticalHeader()->setSectionResizeMode(QHeaderView::Fixed);
    m_timelineGrid->setIconSize(QSize(48, 36));
    m_timelineGrid->setItemDelegate(new TimelineCelDelegate(m_timelineGrid));
    m_celResizePreview = new TimelineResizePreview(m_timelineGrid->viewport());
    m_celResizePreview->setGeometry(m_timelineGrid->viewport()->rect());
    m_timelineGrid->setStyleSheet(QStringLiteral("QTableWidget { gridline-color: #1A1A1A; } QTableWidget::item:selected { background: #3A545C; color: #DCDCDC; }"));
    m_timelineGrid->viewport()->installEventFilter(this);
    m_timelineGrid->setMinimumHeight(72);
    timelineLayout->addWidget(m_timelineGrid, 1);
    auto syncTimeline = [this, play] {
        refreshTimelineSummary();
        play->setText(play->isChecked() ? QStringLiteral("Ⅱ") : QStringLiteral("▶"));
        rebuildTimelineGrid();
        updateLayerDiagnostics();
    };
    auto activeTrackForLayer = [this] {
        const int layerId = m_canvas->layerStack().activeLayerId();
        const auto track = std::find_if(m_timeline.tracks().begin(), m_timeline.tracks().end(),
            [layerId](const vt::TimelineModel::Track& item) { return item.layerId == layerId; });
        return track == m_timeline.tracks().end() ? -1 : track->id;
    };
    addCelButton->setToolTip(QStringLiteral("Add a drawing cel to the selected layer at the playhead"));
    connect(addCelButton, &QToolButton::clicked, this, [this, syncTimeline, activeTrackForLayer] {
        const int trackId = activeTrackForLayer();
        const int layerId = m_canvas->layerStack().activeLayerId();
        if (!m_canvas->strokeRunning() && trackId > 0 && m_timeline.addCel(trackId)) {
            const int celId = m_timeline.celIdAt(trackId, m_timeline.activeFrame());
            if (celId > 0) m_canvas->layerStack().ensureCelSurface(layerId, celId);
            recordTimelineEdit();
            m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        }
        syncTimeline();
    });
    duplicateCelButton->setToolTip(QStringLiteral("Duplicate the active cel drawing"));
    connect(duplicateCelButton, &QToolButton::clicked, this, [this, syncTimeline, activeTrackForLayer] {
        const int trackId = activeTrackForLayer();
        const int layerId = m_canvas->layerStack().activeLayerId();
        const int sourceCel = trackId > 0 ? m_timeline.celIdAt(trackId, m_timeline.activeFrame()) : 0;
        if (!m_canvas->strokeRunning() && sourceCel > 0 && m_timeline.duplicateCel(trackId)) {
            const int duplicate = m_timeline.celIdAt(trackId, m_timeline.activeFrame());
            if (duplicate > 0) m_canvas->layerStack().copyCelSurface(layerId, sourceCel, duplicate);
            recordTimelineEdit();
            m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        }
        syncTimeline();
    });
    extendCelButton->setToolTip(QStringLiteral("Extend the active cel by one frame"));
    connect(extendCelButton, &QToolButton::clicked, this, [this, syncTimeline, activeTrackForLayer] {
        const int trackId = activeTrackForLayer();
        const bool changed = !m_canvas->strokeRunning() && trackId > 0 && (m_timeline.extendCel(trackId) ||
            (m_timeline.activeFrame() == m_timeline.frameCount() - 1 && m_timeline.holdFrame()));
        if (changed) {
            recordTimelineEdit();
            m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        }
        syncTimeline();
    });
    shortenCelButton->setToolTip(QStringLiteral("Shorten the active cel exposure by one frame"));
    connect(shortenCelButton, &QToolButton::clicked, this, [this, syncTimeline, activeTrackForLayer] {
        const int trackId = activeTrackForLayer();
        if (!m_canvas->strokeRunning() && trackId > 0 && m_timeline.shortenCel(trackId)) {
            recordTimelineEdit();
            m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        }
        syncTimeline();
    });
    deleteCelButton->setToolTip(QStringLiteral("Delete the active cel exposure"));
    connect(deleteCelButton, &QToolButton::clicked, this, [this, syncTimeline, activeTrackForLayer] {
        const int trackId = activeTrackForLayer();
        if (!m_canvas->strokeRunning() && trackId > 0 && m_timeline.deleteCel(trackId)) {
            recordTimelineEdit();
            m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        }
        syncTimeline();
    });
    connect(m_timelineGrid->horizontalHeader(), &QHeaderView::sectionClicked, this, [this, syncTimeline](int frame) {
        if (m_canvas->strokeRunning() || frame < 0 || frame >= m_timeline.frameCount()) return;
        if (m_timeline.selectFrameRange(frame, frame, frame)) {
            m_canvas->setTimelineFrame(&m_timeline, frame);
            syncTimeline();
        }
    });
    connect(m_timelineGrid, &QTableWidget::itemSelectionChanged, this, [this, syncTimeline] {
        if (!m_timelineGrid || m_canvas->strokeRunning()) return;
        const auto selected = m_timelineGrid->selectionModel()->selectedIndexes();
        if (selected.isEmpty()) return;
        int first = m_timeline.frameCount(), last = -1;
        for (const QModelIndex& index : selected) {
            first = qMin(first, index.column());
            last = qMax(last, index.column());
        }
        const int currentColumn = m_timelineGrid->currentColumn();
        if (last >= first && m_timeline.selectFrameRange(first, last, currentColumn)) {
            const int currentRow = m_timelineGrid->currentRow();
            if (currentRow >= 0 && currentRow < m_timelineRows.size() && !m_timelineRows[currentRow].group) {
                m_canvas->layerStack().setActiveLayer(m_timelineRows[currentRow].layerId);
                rebuildLayerTree();
            }
            m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
            syncTimeline();
        }
    });
    connect(m_timelineGrid, &QTableWidget::currentCellChanged, this,
            [this](int row, int, int, int) {
        if (!m_timelineGrid || row < 0 || row >= m_timelineRows.size() || m_timelineRows[row].group) return;
        if (m_canvas->layerStack().setActiveLayer(m_timelineRows[row].layerId)) rebuildLayerTree();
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
        m_timeline.addTrack(QStringLiteral("Layer %1").arg(id), id, false);
        m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame()); syncTimeline(); rebuildLayerTree();
    });
    m_playbackTimer = new QTimer(this); m_playbackTimer->setInterval(1000 / m_playbackFps->value());
    connect(m_loopToggle, &QCheckBox::toggled, this, [this](bool enabled) { m_loopPlayback = enabled; });
    connect(m_playbackFps, qOverload<int>(&QSpinBox::valueChanged), this, [this](int fps) {
        if (m_playbackTimer) m_playbackTimer->setInterval(qMax(1, 1000 / fps));
    });
    connect(play, &QToolButton::toggled, this, [this, syncTimeline](bool playing) {
        if (playing) m_playbackTimer->start(); else m_playbackTimer->stop(); syncTimeline();
    });
    connect(m_playbackTimer, &QTimer::timeout, this, [this, play, syncTimeline] {
        if (m_canvas->strokeRunning()) return;
        if (!m_timeline.advancePlayback(m_loopPlayback)) play->setChecked(false);
        else m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        syncTimeline();
    });
    auto* holdShortcut = new QShortcut(QKeySequence(Qt::Key_F5), this);
    connect(holdShortcut, &QShortcut::activated, hold, &QToolButton::click);
    auto updateOnion = [this, onionEnabled, onionBefore, onionAfter, onionOpacity, onionFalloff, onionKeys] {
        m_onionSkin.enabled = onionEnabled->isChecked();
        m_onionSkin.before = onionBefore->value(); m_onionSkin.after = onionAfter->value();
        m_onionSkin.opacity = onionOpacity->value() / 100.0f;
        m_onionSkin.falloff = onionFalloff->value() / 100.0f;
        m_onionSkin.keyframesOnly = onionKeys->isChecked();
        m_canvas->setOnionSkinSettings(m_onionSkin);
    };
    connect(onionEnabled, &QCheckBox::toggled, this, updateOnion);
    connect(onionKeys, &QCheckBox::toggled, this, updateOnion);
    connect(onionBefore, qOverload<int>(&QSpinBox::valueChanged), this, updateOnion);
    connect(onionAfter, qOverload<int>(&QSpinBox::valueChanged), this, updateOnion);
    connect(onionOpacity, &QSlider::valueChanged, this, updateOnion);
    connect(onionFalloff, &QSlider::valueChanged, this, updateOnion);
    connect(previousTint, &QToolButton::clicked, this, [this, previousTint, tintColor, tintButtonStyle, updateOnion] {
        const QColor chosen = QColorDialog::getColor(tintColor(m_onionSkin.previousTint), this,
            QStringLiteral("Previous-frame onion tint"));
        if (!chosen.isValid()) return;
        m_onionSkin.previousTint = chosen.rgb() & 0x00ffffff;
        tintButtonStyle(previousTint, m_onionSkin.previousTint);
        updateOnion();
    });
    connect(nextTint, &QToolButton::clicked, this, [this, nextTint, tintColor, tintButtonStyle, updateOnion] {
        const QColor chosen = QColorDialog::getColor(tintColor(m_onionSkin.nextTint), this,
            QStringLiteral("Next-frame onion tint"));
        if (!chosen.isValid()) return;
        m_onionSkin.nextTint = chosen.rgb() & 0x00ffffff;
        tintButtonStyle(nextTint, m_onionSkin.nextTint);
        updateOnion();
    });
    syncTimeline(); updateOnion();
    m_timelineDock = new QDockWidget(QStringLiteral("Timeline"), this);
    m_timelineDock->setObjectName(QStringLiteral("timelineDock"));
    m_timelineDock->setWidget(timeline);
    m_timelineDock->setFeatures(QDockWidget::DockWidgetMovable | QDockWidget::DockWidgetFloatable |
                                QDockWidget::DockWidgetClosable);
    m_timelineDock->setMinimumHeight(135);
    addDockWidget(Qt::BottomDockWidgetArea, m_timelineDock);

    m_layersDock->raise();
    m_brushesDock->hide();
    resizeDocks({m_toolboxDock, m_layersDock}, {270, 270}, Qt::Horizontal);
    resizeDocks({m_timelineDock}, {190}, Qt::Vertical);
    rebuildLayerTree();
}

void MainWindow::rebuildLayerTree() {
    if (!m_layerTree || !m_canvas) return;
    const int previousCurrentId = m_layerTree->currentItem()
        ? m_layerTree->currentItem()->data(0, Qt::UserRole).toInt() : -1;
    const QSignalBlocker blocker(m_layerTree);
    m_layerTree->clear();
    auto& layers = m_canvas->layerStack();
    QHash<int, QTreeWidgetItem*> itemsById;
    std::function<void(QTreeWidgetItem*, int)> addChildren = [&](QTreeWidgetItem* parentItem, int parentId) {
        QVector<int> children = layers.childrenOf(parentId);
        for (auto it = children.crbegin(); it != children.crend(); ++it) {
            const auto* layer = layers.layerById(*it);
            if (!layer) continue;
            auto* item = parentItem ? new QTreeWidgetItem(parentItem) : new QTreeWidgetItem(m_layerTree);
            item->setText(0, (layer->group ? (layer->expanded ? QStringLiteral("▾  ") : QStringLiteral("▸  ")) : QString()) + layer->name);
            item->setText(1, QString());
            item->setText(2, QString());
            item->setText(3, layer->id == layers.activeLayerId() ? QStringLiteral("Active") : (layer->group ? QStringLiteral("Group") : QString()));
            item->setData(0, Qt::UserRole, layer->id);
            itemsById.insert(layer->id, item);
            item->setFlags(item->flags() | Qt::ItemIsUserCheckable | Qt::ItemIsSelectable | Qt::ItemIsEnabled);
            item->setCheckState(1, layer->visible ? Qt::Checked : Qt::Unchecked);
            item->setCheckState(2, layer->locked ? Qt::Checked : Qt::Unchecked);
            if (layer->group) {
                addChildren(item, layer->id);
                item->setExpanded(layer->expanded);
            }
        }
    };
    addChildren(nullptr, -1);
    QTreeWidgetItem* selected = itemsById.value(previousCurrentId, nullptr);
    if (!selected) selected = itemsById.value(layers.activeLayerId(), nullptr);
    if (selected) m_layerTree->setCurrentItem(selected);
    updateLayerDiagnostics();
}

void MainWindow::refreshTimelineSummary() {
    if (m_timelineScrubber) {
        const QSignalBlocker blocker(m_timelineScrubber);
        m_timelineScrubber->setRange(0, m_timeline.frameCount() - 1);
        m_timelineScrubber->setValue(m_timeline.activeFrame());
    }
    if (m_timelineInfo) {
        m_timelineInfo->setText(QStringLiteral("Frame %1/%2 · In %3 · Out %4 · %5 tracks")
            .arg(m_timeline.activeFrame() + 1).arg(m_timeline.frameCount())
            .arg(m_timeline.inFrame() + 1).arg(m_timeline.outFrame() + 1).arg(m_timeline.tracks().size()));
    }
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
    m_timelineGrid->clearSpans();
    const int frames = m_timeline.frameCount();
    const auto& layers = m_canvas->layerStack();
    m_timelineRows.clear();
    std::function<void(int, int)> appendRows = [&](int parentId, int depth) {
        QVector<int> children = layers.childrenOf(parentId);
        for (auto it = children.crbegin(); it != children.crend(); ++it) {
            const auto* layer = layers.layerById(*it);
            if (!layer) continue;
            if (layer->group) {
                TimelineRow groupRow;
                groupRow.layerId = layer->id;
                groupRow.group = true;
                groupRow.depth = depth;
                QVector<int> descendantIds;
                std::function<void(int)> collect = [&](int groupId) {
                    for (int childId : layers.childrenOf(groupId)) {
                        if (layers.isGroup(childId)) collect(childId);
                        else descendantIds.push_back(childId);
                    }
                };
                collect(layer->id);
                for (const auto& track : m_timeline.tracks()) {
                    if (!descendantIds.contains(track.layerId)) continue;
                    for (const auto& cel : track.cels) {
                        groupRow.start = groupRow.start < 0 ? cel.start : qMin(groupRow.start, cel.start);
                        groupRow.end = qMax(groupRow.end, cel.start + cel.length);
                    }
                }
                m_timelineRows.push_back(groupRow);
                if (layer->expanded) appendRows(layer->id, depth + 1);
            } else {
                const auto track = std::find_if(m_timeline.tracks().begin(), m_timeline.tracks().end(),
                    [layer](const vt::TimelineModel::Track& candidate) { return candidate.layerId == layer->id; });
                m_timelineRows.push_back({layer->id, track == m_timeline.tracks().end() ? -1 : track->id,
                                          false, depth, -1, -1});
            }
        }
    };
    appendRows(-1, 0);

    m_timelineGrid->setRowCount(m_timelineRows.size());
    m_timelineGrid->setColumnCount(frames);
    QStringList headers;
    headers.reserve(frames);
    for (int frame = 0; frame < frames; ++frame) headers << QString::number(frame + 1);
    m_timelineGrid->setHorizontalHeaderLabels(headers);
    m_timelineGrid->horizontalHeader()->setHighlightSections(false);
    for (int frame = 0; frame < frames; ++frame) {
        auto* header = m_timelineGrid->horizontalHeaderItem(frame);
        if (!header) continue;
        if (frame == m_timeline.activeFrame()) {
            header->setBackground(QColor(QStringLiteral("#6CB4C8")));
            header->setForeground(QColor(QStringLiteral("#1E1E1E")));
            QFont font = header->font(); font.setWeight(QFont::DemiBold); header->setFont(font);
        } else if (m_timeline.selection().contains(frame)) {
            header->setBackground(QColor(QStringLiteral("#3A545C")));
        } else if (frame == m_timeline.inFrame() || frame == m_timeline.outFrame()) {
            header->setBackground(QColor(QStringLiteral("#383838")));
        }
    }
    QStringList rowLabels;
    rowLabels.reserve(m_timelineRows.size());
    for (const TimelineRow& row : m_timelineRows) {
        const QString indent(row.depth * 2, QLatin1Char(' '));
        const auto* layer = layers.layerById(row.layerId);
        const QString marker = row.group && layer ? (layer->expanded ? QStringLiteral("▾ ") : QStringLiteral("▸ ")) : QString();
        rowLabels << indent + marker + layers.name(row.layerId);
    }
    m_timelineGrid->setVerticalHeaderLabels(rowLabels);
    for (int row = 0; row < m_timelineRows.size(); ++row) {
        const TimelineRow& rowInfo = m_timelineRows[row];
        if (auto* header = m_timelineGrid->verticalHeaderItem(row)) {
            const bool selected = rowInfo.group
                ? (m_layerTree->currentItem() && m_layerTree->currentItem()->data(0, Qt::UserRole).toInt() == rowInfo.layerId)
                : rowInfo.layerId == layers.activeLayerId();
            header->setBackground(QColor(selected ? QStringLiteral("#3A545C") : (rowInfo.group ? QStringLiteral("#292F31") : QStringLiteral("#313131"))));
            header->setForeground(QColor(selected ? QStringLiteral("#DCDCDC") : QStringLiteral("#9A9A9A")));
            if (rowInfo.group) { QFont font = header->font(); font.setWeight(QFont::DemiBold); header->setFont(font); }
        }
    }

    for (int row = 0; row < m_timelineRows.size(); ++row) {
        const TimelineRow& rowInfo = m_timelineRows[row];
        if (rowInfo.group) {
            const int start = rowInfo.start;
            const int end = rowInfo.end;
            for (int frame = 0; frame < frames; ++frame) {
                auto* item = new QTableWidgetItem;
                item->setFlags(Qt::ItemIsEnabled | Qt::ItemIsSelectable);
                item->setData(Qt::UserRole, -1);
                item->setData(Qt::UserRole + 6, rowInfo.layerId);
                item->setData(Qt::UserRole + 7, start);
                item->setData(Qt::UserRole + 8, end);
                const bool inRange = start >= 0 && frame >= start && frame < end;
                item->setBackground(QColor(inRange ? QStringLiteral("#35464A") : QStringLiteral("#202020")));
                item->setSelected(m_timeline.selection().contains(frame));
                if (inRange) item->setToolTip(QStringLiteral("%1 · group range %2–%3 · drag to shift all descendant cels")
                    .arg(layers.name(rowInfo.layerId)).arg(start + 1).arg(end));
                m_timelineGrid->setItem(row, frame, item);
            }
            if (start >= 0 && start < frames && end > start) {
                const int spanLength = qMin(end, frames) - start;
                if (auto* item = m_timelineGrid->item(row, start)) {
                    item->setText(QStringLiteral("▤  %1").arg(layers.name(rowInfo.layerId)));
                    item->setTextAlignment(Qt::AlignVCenter | Qt::AlignLeft);
                    item->setForeground(QColor(QStringLiteral("#D8D8D8")));
                }
                if (spanLength > 1) m_timelineGrid->setSpan(row, start, 1, spanLength);
            }
            continue;
        }
        const auto trackIt = std::find_if(m_timeline.tracks().begin(), m_timeline.tracks().end(),
            [&rowInfo](const vt::TimelineModel::Track& candidate) { return candidate.id == rowInfo.trackId; });
        if (trackIt == m_timeline.tracks().end()) {
            for (int frame = 0; frame < frames; ++frame) {
                auto* item = new QTableWidgetItem;
                item->setFlags(Qt::ItemIsEnabled | Qt::ItemIsSelectable);
                item->setBackground(QColor(QStringLiteral("#1E1E1E")));
                m_timelineGrid->setItem(row, frame, item);
            }
            continue;
        }
        const auto& track = *trackIt;
        for (int frame = 0; frame < frames; ++frame) {
            auto* item = new QTableWidgetItem;
            int celId = 0;
            bool isStart = false;
            bool isKeyframe = false;
            bool isEnd = false;
            bool activeCel = false;
            int celLength = 0;
            for (const auto& cel : track.cels) {
                if (frame >= cel.start && frame < cel.start + cel.length) {
                    celId = cel.id;
                    isStart = (frame == cel.start);
                    isEnd = (frame == cel.start + cel.length - 1);
                    celLength = cel.length;
                    activeCel = m_timeline.activeFrame() >= cel.start && m_timeline.activeFrame() < cel.start + cel.length;
                    isKeyframe = isStart && cel.keyframe;
                    break;
                }
            }
            item->setText(QString());
            item->setTextAlignment(Qt::AlignCenter);
            item->setData(Qt::UserRole, celId);
            item->setData(Qt::UserRole + 1, isStart);
            item->setData(Qt::UserRole + 2, isEnd);
            item->setData(Qt::UserRole + 3, activeCel);
            item->setData(Qt::UserRole + 5, celLength);
            if (celId > 0 && isStart) {
                const QString cacheKey = QStringLiteral("%1:%2").arg(track.layerId).arg(celId);
                const vt::TileSurface* surface = m_canvas->layerStack().celSurface(track.layerId, celId);
                QImage thumbnail;
                if (surface) {
                    const quint64 revision = surface->revision();
                    const auto cached = m_celThumbnailCache.constFind(cacheKey);
                    if (cached != m_celThumbnailCache.cend() && cached->first == revision) thumbnail = cached->second;
                    if (thumbnail.isNull() && !surface->extent().isEmpty()) {
                        const QImage celImage = surface->toImage(surface->extent());
                        if (!celImage.isNull())
                            thumbnail = celImage.scaled(QSize(48, 34), Qt::KeepAspectRatio, Qt::FastTransformation);
                    }
                    if (!thumbnail.isNull()) {
                        if (m_celThumbnailCache.size() > 128) m_celThumbnailCache.clear();
                        m_celThumbnailCache.insert(cacheKey, qMakePair(revision, thumbnail));
                    }
                }
                item->setData(Qt::UserRole + 4, thumbnail);
            }
            item->setFlags(Qt::ItemIsEnabled | Qt::ItemIsSelectable);
            item->setToolTip(celId == 0 ? QStringLiteral("Empty Exposure")
                : QStringLiteral("%1 · cel %2 · %3 frame(s)%4 · drag either cel edge to resize")
                    .arg(track.name).arg(celId).arg(celLength)
                    .arg(isKeyframe ? QStringLiteral(" · keyframe") : QStringLiteral(" · hold")));
            if (celId != 0) item->setBackground(QColor(QStringLiteral("#383838")));
            else item->setBackground(QColor(QStringLiteral("#1E1E1E")));
            m_timelineGrid->setItem(row, frame, item);
        }
        // Keep every underlying frame item while rendering each cel as one continuous exposure.
        for (const auto& cel : track.cels) {
            if (cel.length > 1) m_timelineGrid->setSpan(row, cel.start, 1, cel.length);
            bool selected = false;
            for (int frame = cel.start; frame < cel.start + cel.length; ++frame)
                selected = selected || m_timeline.selection().contains(frame);
            if (auto* item = m_timelineGrid->item(row, cel.start)) item->setSelected(selected);
        }
        for (int frame = 0; frame < frames; ++frame) {
            if (m_timeline.celIdAt(track.id, frame) == 0) {
                if (auto* item = m_timelineGrid->item(row, frame))
                    item->setSelected(m_timeline.selection().contains(frame));
            }
        }
    }
}

void MainWindow::recordTimelineEdit() {
    m_undoKinds.push_back(EditKind::Timeline);
    m_redoKinds.clear();
}

void MainWindow::recordStrokeEdit() {
    m_undoKinds.push_back(EditKind::Stroke);
    m_redoKinds.clear();
}

void MainWindow::recordStructureEdit() {
    m_undoKinds.push_back(EditKind::LayerStructure);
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
        statusBar()->showMessage(QStringLiteral("Warning: active layer is hidden or transparent; edits will be saved but not visible"), 4500);
    }
}

void MainWindow::resetEditHistoryForLayerChange() {
    m_canvas->clearUndoHistory();
    m_timeline.clearHistory();
    m_canvas->layerStack().clearStructureHistory();
    m_undoKinds.clear();
    m_redoKinds.clear();
    statusBar()->showMessage(QStringLiteral("Layer stack changed · history reset to protect pixel buffers"), 3000);
}

bool MainWindow::undoLastEditorAction() {
    if (m_canvas && m_canvas->strokeRunning()) return m_canvas->cancelCurrentStroke();
    if (m_undoKinds.empty()) return m_canvas && m_canvas->undoLastStroke();
    const EditKind kind = m_undoKinds.back();
    bool ok = false;
    if (kind == EditKind::Timeline) ok = m_timeline.undo();
    else if (kind == EditKind::LayerStructure) ok = m_canvas && m_canvas->layerStack().undoStructure();
    else ok = m_canvas && m_canvas->undoLastStroke();
    if (!ok) return false;
    m_undoKinds.pop_back();
    m_redoKinds.push_back(kind);
    if (kind == EditKind::Timeline) m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
    if (kind == EditKind::LayerStructure) { rebuildLayerTree(); rebuildTimelineGrid(); m_canvas->requestFullFrame(); }
    return true;
}

bool MainWindow::redoLastEditorAction() {
    if (m_canvas && m_canvas->strokeRunning()) return false;
    if (m_redoKinds.empty()) return m_canvas && m_canvas->redoStroke();
    const EditKind kind = m_redoKinds.back();
    bool ok = false;
    if (kind == EditKind::Timeline) ok = m_timeline.redo();
    else if (kind == EditKind::LayerStructure) ok = m_canvas && m_canvas->layerStack().redoStructure();
    else ok = m_canvas && m_canvas->redoStroke();
    if (!ok) return false;
    m_redoKinds.pop_back();
    m_undoKinds.push_back(kind);
    if (kind == EditKind::Timeline) m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
    if (kind == EditKind::LayerStructure) { rebuildLayerTree(); rebuildTimelineGrid(); m_canvas->requestFullFrame(); }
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
    if (active) statusBar()->showMessage(QStringLiteral("Temporary eraser · release E / return pen"), 0);
    else statusBar()->showMessage(QStringLiteral("Tool: %1").arg(m_activeTool.mid(5).toLower()), 2000);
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
        statusBar()->showMessage(QStringLiteral("Temporary eraser · release E / return pen"), 0);
    else
        statusBar()->showMessage(QStringLiteral("Tool: %1").arg(id.mid(5).toLower()), 2000);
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
        statusBar()->showMessage(changed ? QStringLiteral("Selection cleared · Ctrl+Z to undo")
                                         : QStringLiteral("No pixels in selection to clear"), 2500);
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
        statusBar()->showMessage(changed ? QStringLiteral("Fill complete · Ctrl+Z to undo")
                                         : QStringLiteral("Fill did not change pixels"), 2500);
        return true;
    }
    if (id == QLatin1String("SAVE")) return saveProject(false);
    if (id == QLatin1String("SAVE_AS")) return saveProject(true);
    if (id == QLatin1String("NEW_PROJECT")) return newProject();
    if (id == QLatin1String("OPEN_PSD")) return openProject();
    if (id == QLatin1String("SETTINGS")) { showSettingsDialog(); return true; }
    if (id == QLatin1String("HELP")) { showShortcutsDialog(); return true; }
    // Пока это каркас: часть действий уходит в шину команд, остальные честно не выполняются
    // (и об этом сообщается в строке состояния), а не «молча ничего не делают».
    if (id == QLatin1String("CANCEL_TOOL")) {
        if (m_selectionDragging || !m_canvas->selectionMask().isEmpty()) {
            m_selectionDragging = false; m_lassoPoints.clear(); m_canvas->deselect();
            statusBar()->showMessage(QStringLiteral("Selection cleared"), 2000);
            return true;
        }
        // Блок 5: Esc приходит от матчера как команда профиля (CANCEL_TOOL, контекст «холст»)
        // и отменяет открытый штрих через очередь Блок 4 — ровно как в Krita, где Esc
        // останавливает текущий штрих инструмента.
        const bool cancelled = m_canvas && m_canvas->cancelCurrentStroke();
        statusBar()->showMessage(cancelled ? QStringLiteral("Stroke cancelled; its dabs were removed")
                                           : QStringLiteral("Nothing to cancel; no stroke is in progress"),
                                 2500);
        return true;
    }
    if (id == QLatin1String("UNDO")) {
        // Раунд 32: отмена штриха уровня холста. Полного стека undo (KUndo2Command +
        // memento тайлов) в порте пока нет, поэтому «Отменить» снимает последний
        // завершённый штрих, а если его нет — команда уходит в шину (и откладывается).
        if (undoLastEditorAction()) {
            statusBar()->showMessage(QStringLiteral("Last action undone"), 2500);
            return true;
        }
        m_commands->trigger(QStringLiteral("undo"));
        return true;
    }
    if (id == QLatin1String("REDO")) {
        if (redoLastEditorAction()) {
            statusBar()->showMessage(QStringLiteral("Last action redone"), 2500);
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
    statusBar()->showMessage(QStringLiteral("Action “%1” is not yet connected in the Qt shell").arg(id), 3000);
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
    if (m_timelineGrid && watched == m_timelineGrid->viewport()) {
        auto* mouse = event->type() == QEvent::MouseButtonPress || event->type() == QEvent::MouseMove ||
                      event->type() == QEvent::MouseButtonRelease ? static_cast<QMouseEvent*>(event) : nullptr;
        const auto resizeTarget = [this](const QPoint& position) {
            int column = m_timelineGrid->columnAt(position.x());
            if (column < 0) {
                const int sectionWidth = qMax(1, m_timelineGrid->horizontalHeader()->defaultSectionSize());
                if (position.x() < 0) {
                    const int firstVisible = m_timelineGrid->columnAt(0);
                    column = qMax(0, firstVisible - qCeil(-position.x() / qreal(sectionWidth)));
                } else {
                    const int lastVisible = m_timelineGrid->columnAt(m_timelineGrid->viewport()->width() - 1);
                    column = lastVisible + 1 + (position.x() - m_timelineGrid->viewport()->width()) / sectionWidth;
                }
                column = qBound(0, column, 299);
            }
            int start = m_celResizeStart;
            int length = m_celResizeLength;
            if (m_celResizeEdge < 0) {
                int previousEnd = 0;
                const auto track = std::find_if(m_timeline.tracks().begin(), m_timeline.tracks().end(),
                    [this](const vt::TimelineModel::Track& candidate) { return candidate.id == m_celResizeTrackId; });
                if (track != m_timeline.tracks().end()) {
                    for (const auto& other : track->cels) {
                        if (other.id == m_celResizeId && other.start == m_celResizeStart) continue;
                        if (other.start < m_celResizeStart)
                            previousEnd = qMax(previousEnd, other.start + other.length);
                    }
                }
                start = std::clamp(column, previousEnd, m_celResizeStart + m_celResizeLength - 1);
                length = m_celResizeStart + m_celResizeLength - start;
            } else {
                length = std::clamp(column - m_celResizeStart + 1, 1, 300 - m_celResizeStart);
            }
            return qMakePair(start, length);
        };
        if (mouse && m_groupTimelineDragActive) {
            const int sectionWidth = qMax(1, m_timelineGrid->horizontalHeader()->defaultSectionSize());
            const int rawDelta = qRound((mouse->position().x() - m_groupTimelineDragOriginX) / qreal(sectionWidth));
            const int delta = std::clamp(rawDelta, -m_groupTimelineDragStart, 300 - m_groupTimelineDragEnd);
            if (event->type() == QEvent::MouseMove) {
                const QModelIndex startIndex = m_timelineGrid->model()->index(m_groupTimelineDragRow, m_groupTimelineDragStart);
                const QRect oldRect = m_timelineGrid->visualRect(startIndex);
                int width = 0;
                for (int frame = m_groupTimelineDragStart; frame < m_groupTimelineDragEnd; ++frame)
                    width += frame < m_timeline.frameCount() ? m_timelineGrid->columnWidth(frame) : sectionWidth;
                const QRect previewRect = oldRect.translated(delta * sectionWidth, 0).adjusted(0, 0, width - oldRect.width(), 0);
                auto* preview = static_cast<TimelineResizePreview*>(m_celResizePreview);
                preview->setGeometry(m_timelineGrid->viewport()->rect());
                preview->setPreview(oldRect, previewRect, QImage(), 0);
                preview->show(); preview->raise();
                m_timelineGrid->viewport()->setCursor(Qt::SizeAllCursor);
                return true;
            }
            if (event->type() == QEvent::MouseButtonRelease) {
                QVector<int> descendantLayers;
                std::function<void(int)> collect = [&](int groupId) {
                    for (int child : m_canvas->layerStack().childrenOf(groupId)) {
                        if (m_canvas->layerStack().isGroup(child)) collect(child);
                        else descendantLayers.push_back(child);
                    }
                };
                collect(m_groupTimelineDragId);
                QVector<int> trackIds;
                for (const auto& track : m_timeline.tracks())
                    if (descendantLayers.contains(track.layerId)) trackIds.push_back(track.id);
                bool changed = false;
                if (delta != 0 && !m_canvas->strokeRunning() && m_timeline.shiftTracks(trackIds, delta)) {
                    recordTimelineEdit();
                    changed = true;
                } else if (delta == 0 && m_timeline.seek(std::clamp(m_timeline.activeFrame(),
                           m_groupTimelineDragStart, m_groupTimelineDragEnd - 1))) {
                    changed = true;
                }
                if (changed) {
                    m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
                    rebuildTimelineGrid(); refreshTimelineSummary();
                }
                static_cast<TimelineResizePreview*>(m_celResizePreview)->hide();
                m_groupTimelineDragActive = false;
                m_timelineGrid->viewport()->releaseMouse();
                m_timelineGrid->viewport()->unsetCursor();
                return true;
            }
        }
        if (mouse && m_celResizeActive) {
            if (event->type() == QEvent::MouseMove) {
                const auto [start, length] = resizeTarget(mouse->position().toPoint());
                QTableWidgetItem* item = m_timelineGrid->item(m_celResizeRow, m_celResizeStart);
                const QRect oldRect = item ? m_timelineGrid->visualItemRect(item) : QRect();
                int left = m_timelineGrid->columnViewportPosition(start);
                int width = 0;
                const int defaultWidth = m_timelineGrid->horizontalHeader()->defaultSectionSize();
                for (int frame = start; frame < start + length; ++frame)
                    width += frame < m_timeline.frameCount() ? m_timelineGrid->columnWidth(frame) : defaultWidth;
                const QRect previewRect(left, oldRect.top(), width, oldRect.height());
                auto* preview = static_cast<TimelineResizePreview*>(m_celResizePreview);
                preview->setGeometry(m_timelineGrid->viewport()->rect());
                preview->setPreview(oldRect, previewRect,
                    item ? item->data(Qt::UserRole + 4).value<QImage>() : QImage(), length);
                preview->show();
                preview->raise();
                m_timelineGrid->viewport()->setCursor(Qt::SizeHorCursor);
                return true;
            }
            if (event->type() == QEvent::MouseButtonRelease) {
                const auto [start, length] = resizeTarget(mouse->position().toPoint());
                if (!m_canvas->strokeRunning() && m_timeline.resizeCel(m_celResizeTrackId, m_celResizeId,
                        m_celResizeStart, start, length)) {
                    recordTimelineEdit();
                    m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
                    rebuildTimelineGrid();
                    const QSignalBlocker blocker(m_timelineScrubber);
                    m_timelineScrubber->setRange(0, m_timeline.frameCount() - 1);
                    m_timelineScrubber->setValue(m_timeline.activeFrame());
                    updateLayerDiagnostics();
                }
                static_cast<TimelineResizePreview*>(m_celResizePreview)->hide();
                m_celResizeActive = false;
                m_timelineGrid->viewport()->releaseMouse();
                m_timelineGrid->viewport()->unsetCursor();
                return true;
            }
        }
        if (mouse && event->type() == QEvent::MouseButtonPress &&
            mouse->button() == Qt::LeftButton && !m_canvas->strokeRunning()) {
            const QPoint pos = mouse->position().toPoint();
            const QModelIndex index = m_timelineGrid->indexAt(pos);
            if (index.isValid() && index.row() >= 0 && index.row() < m_timelineRows.size()) {
                const TimelineRow& rowInfo = m_timelineRows[index.row()];
                if (rowInfo.group && rowInfo.start >= 0 && rowInfo.end > rowInfo.start) {
                    const int clickedFrame = m_timelineGrid->columnAt(pos.x());
                    if (clickedFrame >= rowInfo.start && clickedFrame < rowInfo.end) {
                        m_groupTimelineDragActive = true;
                        m_groupTimelineDragId = rowInfo.layerId;
                        m_groupTimelineDragStart = rowInfo.start;
                        m_groupTimelineDragEnd = rowInfo.end;
                        m_groupTimelineDragRow = index.row();
                        m_groupTimelineDragOriginX = pos.x();
                        m_timelineGrid->viewport()->grabMouse();
                        m_timelineGrid->viewport()->setCursor(Qt::SizeAllCursor);
                        return true;
                    }
                } else if (!rowInfo.group && rowInfo.trackId > 0) {
                    const auto trackIt = std::find_if(m_timeline.tracks().begin(), m_timeline.tracks().end(),
                        [&rowInfo](const vt::TimelineModel::Track& candidate) { return candidate.id == rowInfo.trackId; });
                    if (trackIt == m_timeline.tracks().end()) return false;
                    const auto& track = *trackIt;
                    const auto cel = std::find_if(track.cels.begin(), track.cels.end(), [this, &track, &index](const vt::TimelineModel::Cel& candidate) {
                        return index.column() >= candidate.start && index.column() < candidate.start + candidate.length &&
                               m_timeline.celIdAt(track.id, index.column()) == candidate.id;
                    });
                    if (cel != track.cels.end()) {
                        const QRect cell = m_timelineGrid->visualRect(index);
                        const int localX = pos.x() - cell.left();
                        const bool leftHandle = localX <= 6;
                        const bool rightHandle = localX >= cell.width() - 7;
                        if (leftHandle || rightHandle) {
                            m_celResizeTrackId = track.id;
                            m_celResizeId = cel->id;
                            m_celResizeStart = cel->start;
                            m_celResizeLength = cel->length;
                            m_celResizeRow = index.row();
                            m_celResizeEdge = leftHandle && rightHandle
                                ? (localX < cell.width() / 2 ? -1 : 1) : leftHandle ? -1 : 1;
                            m_celResizeActive = true;
                            m_timelineGrid->viewport()->grabMouse();
                            m_timelineGrid->viewport()->setCursor(Qt::SizeHorCursor);
                            return true;
                        }
                    }
                }
            }
        }
    }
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
                                                 : QStringLiteral("Fill did not change pixels"), 2500);
                return true;
            }
            if (m_activeTool == QLatin1String("TOOL_ZOOM")) {
                const auto* mouse = static_cast<QMouseEvent*>(event);
                m_canvas->zoomAt(pos, mouse->button() == Qt::RightButton ? -1 : 1);
                return true;
            }
            if (m_activeTool == QLatin1String("TOOL_EYEDROPPER")) {
                const QColor sampled = m_canvas->sampleColorAtScreenPos(pos);
                if (sampled.isValid() && m_applyForegroundColor) m_applyForegroundColor(sampled);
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
                                                 : QStringLiteral("Fill did not change pixels"), 2500);
                return true;
            }
            if (m_activeTool == QLatin1String("TOOL_ZOOM") && event->type() == QEvent::TabletPress) {
                m_canvas->zoomAt(pos, 1);
                return true;
            }
            if (m_activeTool == QLatin1String("TOOL_EYEDROPPER") && event->type() == QEvent::TabletPress) {
                const QColor sampled = m_canvas->sampleColorAtScreenPos(pos);
                if (sampled.isValid() && m_applyForegroundColor) m_applyForegroundColor(sampled);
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
            m_canvas->setStatusText(QStringLiteral("Pan: %1, %2").arg(pos.x()).arg(pos.y()));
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
        statusBar()->showMessage(QStringLiteral("Pan complete"), 1500);
        return;
    }
    statusBar()->showMessage(QStringLiteral("Gesture finished: %1").arg(id), 1500);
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
        path = QFileDialog::getSaveFileName(this, QStringLiteral("Save Project"), path,
                                            QStringLiteral("VibeToon Qt project (*.vtp)"));
        if (path.isEmpty()) return false;
        if (!path.endsWith(QStringLiteral(".vtp"), Qt::CaseInsensitive)) path += QStringLiteral(".vtp");
    }
    QString error;
    if (!vt::ProjectIO::saveProject(path, m_canvas->layerStack(), m_timeline, m_onionSkin, &error)) {
        QMessageBox::warning(this, QStringLiteral("Save Failed"), error);
        return false;
    }
    m_projectPath = path;
    rememberRecentProject(path);
    statusBar()->showMessage(QStringLiteral("Проект сохранён: %1").arg(path), 4000);
    return true;
}

bool MainWindow::openProject() {
    const QString path = QFileDialog::getOpenFileName(this, QStringLiteral("Open Project or PSD"), {},
        QStringLiteral("VibeToon project (*.vtp);;PSD image (*.psd);;All files (*)"));
    return !path.isEmpty() && openProjectPath(path);
}

bool MainWindow::openProjectPath(const QString& path) {
    if (path.isEmpty()) return false;
    if (QFileInfo(path).suffix().compare(QStringLiteral("vtp"), Qt::CaseInsensitive) == 0) {
        resetEditHistoryForLayerChange();
        QString error;
        int activeLayer = -1;
        if (!vt::ProjectIO::loadProject(path, m_canvas->layerStack(), m_timeline, m_onionSkin, &activeLayer, &error)) {
            QMessageBox::warning(this, QStringLiteral("Open Failed"), error);
            return false;
        }
        m_celThumbnailCache.clear();
        m_canvas->layerStack().setActiveLayer(activeLayer);
        m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        m_canvas->setOnionSkinSettings(m_onionSkin);
        auto* onionEnabledUi = findChild<QCheckBox*>(QStringLiteral("timelineOnionEnabled"));
        auto* onionKeysUi = findChild<QCheckBox*>(QStringLiteral("timelineOnionKeyframesOnly"));
        auto* onionBeforeUi = findChild<QSpinBox*>(QStringLiteral("timelineOnionBefore"));
        auto* onionAfterUi = findChild<QSpinBox*>(QStringLiteral("timelineOnionAfter"));
        auto* onionOpacityUi = findChild<QSlider*>(QStringLiteral("timelineOnionOpacity"));
        auto* onionFalloffUi = findChild<QSlider*>(QStringLiteral("timelineOnionFalloff"));
        if (onionEnabledUi && onionKeysUi && onionBeforeUi && onionAfterUi && onionOpacityUi && onionFalloffUi) {
            const QSignalBlocker b1(onionEnabledUi), b2(onionKeysUi), b3(onionBeforeUi), b4(onionAfterUi),
                                 b5(onionOpacityUi), b6(onionFalloffUi);
            onionEnabledUi->setChecked(m_onionSkin.enabled);
            onionKeysUi->setChecked(m_onionSkin.keyframesOnly);
            onionBeforeUi->setValue(m_onionSkin.before);
            onionAfterUi->setValue(m_onionSkin.after);
            onionOpacityUi->setValue(qRound(m_onionSkin.opacity * 100));
            onionFalloffUi->setValue(qRound(m_onionSkin.falloff * 100));
            const QColor previous((m_onionSkin.previousTint >> 16) & 0xff, (m_onionSkin.previousTint >> 8) & 0xff,
                                  m_onionSkin.previousTint & 0xff);
            const QColor next((m_onionSkin.nextTint >> 16) & 0xff, (m_onionSkin.nextTint >> 8) & 0xff,
                              m_onionSkin.nextTint & 0xff);
            if (auto* button = findChild<QToolButton*>(QStringLiteral("timelineOnionPreviousTint")))
                button->setStyleSheet(QStringLiteral("QToolButton { border: 1px solid #555; border-radius: 3px; background: %1; color: white; padding: 3px 7px; }").arg(previous.name()));
            if (auto* button = findChild<QToolButton*>(QStringLiteral("timelineOnionNextTint")))
                button->setStyleSheet(QStringLiteral("QToolButton { border: 1px solid #555; border-radius: 3px; background: %1; color: white; padding: 3px 7px; }").arg(next.name()));
        }
        m_timelineScrubber->setRange(0, m_timeline.frameCount() - 1);
        m_timelineScrubber->setValue(m_timeline.activeFrame());
        m_projectPath = path;
        rememberRecentProject(path);
        rebuildLayerTree();
        rebuildTimelineGrid();
        m_canvas->requestFullFrame();
        showEditorRoute();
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
    rememberRecentProject(path);
    showEditorRoute();
    statusBar()->showMessage(QStringLiteral("PSD loaded as flattened raster (%1×%2); PSD layers, names, opacity and blend modes were not imported")
                                 .arg(image.width()).arg(image.height()), 7000);
    return true;
}

bool MainWindow::newProject() {
    m_celThumbnailCache.clear();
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
    m_timeline.addTrack(QStringLiteral("Layer 1"), layerId, false);
    m_onionSkin = vt::OnionSkinSettings{};
    m_canvas->setTimelineFrame(&m_timeline, 0);
    m_canvas->setOnionSkinSettings(m_onionSkin);
    auto* onionEnabledUi = findChild<QCheckBox*>(QStringLiteral("timelineOnionEnabled"));
    auto* onionKeysUi = findChild<QCheckBox*>(QStringLiteral("timelineOnionKeyframesOnly"));
    auto* onionBeforeUi = findChild<QSpinBox*>(QStringLiteral("timelineOnionBefore"));
    auto* onionAfterUi = findChild<QSpinBox*>(QStringLiteral("timelineOnionAfter"));
    auto* onionOpacityUi = findChild<QSlider*>(QStringLiteral("timelineOnionOpacity"));
    auto* onionFalloffUi = findChild<QSlider*>(QStringLiteral("timelineOnionFalloff"));
    if (onionEnabledUi && onionKeysUi && onionBeforeUi && onionAfterUi && onionOpacityUi && onionFalloffUi) {
        const QSignalBlocker b1(onionEnabledUi), b2(onionKeysUi), b3(onionBeforeUi), b4(onionAfterUi),
                             b5(onionOpacityUi), b6(onionFalloffUi);
        onionEnabledUi->setChecked(m_onionSkin.enabled);
        onionKeysUi->setChecked(m_onionSkin.keyframesOnly);
        onionBeforeUi->setValue(m_onionSkin.before);
        onionAfterUi->setValue(m_onionSkin.after);
        onionOpacityUi->setValue(qRound(m_onionSkin.opacity * 100));
        onionFalloffUi->setValue(qRound(m_onionSkin.falloff * 100));
        const QColor previous((m_onionSkin.previousTint >> 16) & 0xff, (m_onionSkin.previousTint >> 8) & 0xff,
                              m_onionSkin.previousTint & 0xff);
        const QColor next((m_onionSkin.nextTint >> 16) & 0xff, (m_onionSkin.nextTint >> 8) & 0xff,
                          m_onionSkin.nextTint & 0xff);
        if (auto* button = findChild<QToolButton*>(QStringLiteral("timelineOnionPreviousTint")))
            button->setStyleSheet(QStringLiteral("QToolButton { border: 1px solid #555; border-radius: 3px; background: %1; color: white; padding: 3px 7px; }").arg(previous.name()));
        if (auto* button = findChild<QToolButton*>(QStringLiteral("timelineOnionNextTint")))
            button->setStyleSheet(QStringLiteral("QToolButton { border: 1px solid #555; border-radius: 3px; background: %1; color: white; padding: 3px 7px; }").arg(next.name()));
    }
    m_timelineScrubber->setRange(0, 0);
    m_timelineScrubber->setValue(0);
    m_projectPath.clear();
    rebuildLayerTree();
    rebuildTimelineGrid();
    m_canvas->requestFullFrame();
    showEditorRoute();
    statusBar()->showMessage(QStringLiteral("New project created"), 2500);
    return true;
}

bool MainWindow::exportFrames() {
    const QString directory = QFileDialog::getExistingDirectory(this, QStringLiteral("PNG Sequence Folder"));
    if (directory.isEmpty()) return false;
    QString error;
    if (!vt::ProjectIO::exportPngSequence(directory, m_canvas->layerStack(), m_timeline, &error)) {
        QMessageBox::warning(this, QStringLiteral("Export Failed"), error);
        return false;
    }
    statusBar()->showMessage(QStringLiteral("PNG sequence сохранена: %1").arg(directory), 4000);
    return true;
}

bool MainWindow::exportVideoOrGif() {
    const QString path = QFileDialog::getSaveFileName(this, QStringLiteral("Export Video or GIF"), {},
        QStringLiteral("GIF (*.gif);;MP4 video (*.mp4)"));
    if (path.isEmpty()) return false;
    QString error;
    if (!vt::ProjectIO::exportEncoded(path, m_canvas->layerStack(), m_timeline,
                                     m_playbackFps ? m_playbackFps->value() : 12, &error)) {
        QMessageBox::warning(this, QStringLiteral("Encoder Export"), error);
        return false;
    }
    statusBar()->showMessage(QStringLiteral("Animation exported: %1").arg(path), 4000);
    return true;
}

bool MainWindow::saveToolMetadata() {
    const QString path = QFileDialog::getSaveFileName(this, QStringLiteral("Save Tool Metadata"),
        QStringLiteral("tool-metadata.vtm"), QStringLiteral("VibeToon tool metadata (*.vtm)"));
    if (path.isEmpty()) return false;
    QJsonObject object;
    object.insert(QStringLiteral("format"), QStringLiteral("vibetoon.qt-tool-metadata"));
    object.insert(QStringLiteral("version"), 1);
    object.insert(QStringLiteral("tool"), m_activeTool);
    object.insert(QStringLiteral("brushPresetXml"), m_brushPanel->preset().toXml());
    object.insert(QStringLiteral("foreground"), m_canvas->paintColor().name(QColor::HexArgb));
    QSaveFile file(path);
    const QByteArray bytes = QJsonDocument(object).toJson(QJsonDocument::Indented);
    if (!file.open(QIODevice::WriteOnly) || file.write(bytes) != bytes.size() || !file.commit()) {
        QMessageBox::warning(this, QStringLiteral("Metadata Export"), file.errorString());
        return false;
    }
    statusBar()->showMessage(QStringLiteral("Metadata saved: %1").arg(path), 3000);
    return true;
}

bool MainWindow::loadToolMetadata() {
    const QString path = QFileDialog::getOpenFileName(this, QStringLiteral("Load Tool Metadata"), {},
        QStringLiteral("VibeToon tool metadata (*.vtm);;JSON (*.json)"));
    if (path.isEmpty()) return false;
    QFile file(path);
    if (!file.open(QIODevice::ReadOnly)) {
        QMessageBox::warning(this, QStringLiteral("Metadata Import"), file.errorString());
        return false;
    }
    QJsonParseError parseError{};
    const QJsonDocument document = QJsonDocument::fromJson(file.readAll(), &parseError);
    if (parseError.error != QJsonParseError::NoError || !document.isObject()) {
        QMessageBox::warning(this, QStringLiteral("Metadata Import"), parseError.errorString());
        return false;
    }
    const QJsonObject object = document.object();
    if (object.value(QStringLiteral("format")).toString() != QLatin1String("vibetoon.qt-tool-metadata") ||
        object.value(QStringLiteral("version")).toInt() != 1) {
        QMessageBox::warning(this, QStringLiteral("Metadata Import"), QStringLiteral("Unsupported file format."));
        return false;
    }
    vt::BrushPreset preset;
    if (!preset.fromXml(object.value(QStringLiteral("brushPresetXml")).toString())) {
        QMessageBox::warning(this, QStringLiteral("Metadata Import"), QStringLiteral("The brush preset in this file is invalid."));
        return false;
    }
    const QString tool = object.value(QStringLiteral("tool")).toString(QStringLiteral("TOOL_BRUSH"));
    const QColor foreground(object.value(QStringLiteral("foreground")).toString());
    if (tool.startsWith(QStringLiteral("TOOL_"))) setActiveTool(tool);
    m_brushPanel->setPreset(preset);
    m_canvas->setBrushPreset(preset);
    if (foreground.isValid()) {
        if (auto* red = findChild<QSpinBox*>(QStringLiteral("foregroundRed"))) red->setValue(foreground.red());
        if (auto* green = findChild<QSpinBox*>(QStringLiteral("foregroundGreen"))) green->setValue(foreground.green());
        if (auto* blue = findChild<QSpinBox*>(QStringLiteral("foregroundBlue"))) blue->setValue(foreground.blue());
        if (auto* alpha = findChild<QSpinBox*>(QStringLiteral("foregroundAlpha"))) alpha->setValue(foreground.alpha());
        m_canvas->setPaintColor(foreground);
        if (auto* button = findChild<QToolButton*>(QStringLiteral("foregroundColorButton"))) {
            QPixmap swatch(18, 18); swatch.fill(foreground); button->setIcon(QIcon(swatch));
        }
    }
    m_canvas->requestFullFrame();
    statusBar()->showMessage(QStringLiteral("Metadata applied"), 3000);
    return true;
}

void MainWindow::rememberRecentProject(const QString& path) {
    if (path.isEmpty()) return;
    QSettings settings(QStringLiteral("VibeToon"), QStringLiteral("Studio"));
    QStringList recent = settings.value(QStringLiteral("recent/projects")).toStringList();
    const QString normalized = QFileInfo(path).absoluteFilePath();
    recent.removeAll(normalized);
    recent.prepend(normalized);
    while (recent.size() > 12) recent.removeLast();
    settings.setValue(QStringLiteral("recent/projects"), recent);
    rebuildRecentProjectsMenu();
}

void MainWindow::rebuildRecentProjectsMenu() {
    if (!m_recentProjectsMenu) return;
    m_recentProjectsMenu->clear();
    QSettings settings(QStringLiteral("VibeToon"), QStringLiteral("Studio"));
    const QStringList recent = settings.value(QStringLiteral("recent/projects")).toStringList();
    int visibleCount = 0;
    for (const QString& path : recent) {
        if (!QFileInfo::exists(path)) continue;
        auto* action = m_recentProjectsMenu->addAction(QFileInfo(path).fileName());
        action->setToolTip(path);
        action->setData(path);
        connect(action, &QAction::triggered, this, [this, path] { openProjectPath(path); });
        ++visibleCount;
    }
    if (visibleCount == 0) {
        QAction* empty = m_recentProjectsMenu->addAction(QStringLiteral("No recent projects"));
        empty->setEnabled(false);
    }
    m_recentProjectsMenu->addSeparator();
    QAction* clear = m_recentProjectsMenu->addAction(QStringLiteral("Clear List"));
    clear->setEnabled(!recent.isEmpty());
    connect(clear, &QAction::triggered, this, [this] {
        QSettings settings(QStringLiteral("VibeToon"), QStringLiteral("Studio"));
        settings.remove(QStringLiteral("recent/projects"));
        rebuildRecentProjectsMenu();
    });
}

void MainWindow::showWelcomeDialog() {
    if (!m_welcomePage) {
        m_welcomePage = new QWidget(m_centralRoutes);
        m_welcomePage->setObjectName(QStringLiteral("welcomeRoute"));
        m_welcomePage->setStyleSheet(QStringLiteral(
            "#welcomeRoute { background: #282828; }"
            "#welcomeCard { background: #313131; border: 1px solid #1A1A1A; border-radius: 6px; }"
            "#welcomeRoute QPushButton { min-height: 34px; text-align: left; padding: 6px 12px; }"
            "#welcomeRoute QListWidget { background: #1E1E1E; border: 1px solid #1A1A1A; }"));
        auto* root = new QVBoxLayout(m_welcomePage);
        root->setContentsMargins(36, 28, 36, 24);
        root->setSpacing(18);

        auto* brand = new QHBoxLayout;
        auto* icon = new QLabel(m_welcomePage);
        icon->setPixmap(QIcon(QStringLiteral(":/icons/vibetoon_icon.png")).pixmap(56, 56));
        brand->addWidget(icon);
        auto* titleColumn = new QVBoxLayout;
        auto* title = new QLabel(QStringLiteral("VibeToon Studio"), m_welcomePage);
        QFont titleFont = title->font();
        titleFont.setPointSize(22);
        titleFont.setBold(true);
        title->setFont(titleFont);
        titleColumn->addWidget(title);
        auto* subtitle = new QLabel(QStringLiteral("Create, draw, and animate."), m_welcomePage);
        subtitle->setStyleSheet(QStringLiteral("color: #9A9A9A;"));
        titleColumn->addWidget(subtitle);
        brand->addLayout(titleColumn);
        brand->addStretch(1);
        root->addLayout(brand);

        auto* content = new QHBoxLayout;
        content->setSpacing(16);
        auto* actionsCard = new QFrame(m_welcomePage);
        actionsCard->setObjectName(QStringLiteral("welcomeCard"));
        auto* actions = new QVBoxLayout(actionsCard);
        actions->setContentsMargins(18, 18, 18, 18);
        auto* actionsTitle = new QLabel(QStringLiteral("Start"), actionsCard);
        QFont sectionFont = actionsTitle->font();
        sectionFont.setPointSize(12);
        sectionFont.setBold(true);
        actionsTitle->setFont(sectionFont);
        actions->addWidget(actionsTitle);
        actions->addSpacing(8);
        auto* create = new QPushButton(QStringLiteral("＋  New Project"), actionsCard);
        auto* open = new QPushButton(QStringLiteral("Open Project…"), actionsCard);
        auto* image = new QPushButton(QStringLiteral("Open Image / PSD…"), actionsCard);
        actions->addWidget(create);
        actions->addWidget(open);
        actions->addWidget(image);
        actions->addStretch(1);
        auto* support = new QHBoxLayout;
        auto* settings = new QPushButton(QStringLiteral("Settings"), actionsCard);
        auto* shortcuts = new QPushButton(QStringLiteral("Shortcuts"), actionsCard);
        auto* about = new QPushButton(QStringLiteral("About"), actionsCard);
        support->addWidget(settings);
        support->addWidget(shortcuts);
        support->addWidget(about);
        actions->addLayout(support);

        auto* recentCard = new QFrame(m_welcomePage);
        recentCard->setObjectName(QStringLiteral("welcomeCard"));
        auto* recentLayout = new QVBoxLayout(recentCard);
        recentLayout->setContentsMargins(18, 18, 18, 18);
        auto* recentHeading = new QHBoxLayout;
        auto* recentTitle = new QLabel(QStringLiteral("Recent Projects"), recentCard);
        recentTitle->setFont(sectionFont);
        recentHeading->addWidget(recentTitle);
        recentHeading->addStretch(1);
        auto* clear = new QPushButton(QStringLiteral("Clear"), recentCard);
        recentHeading->addWidget(clear);
        recentLayout->addLayout(recentHeading);
        m_welcomeRecent = new QListWidget(recentCard);
        m_welcomeRecent->setObjectName(QStringLiteral("welcomeRecentProjects"));
        m_welcomeRecent->setSpacing(3);
        recentLayout->addWidget(m_welcomeRecent, 1);

        content->addWidget(actionsCard, 1);
        content->addWidget(recentCard, 2);
        root->addLayout(content, 1);
        auto* footer = new QHBoxLayout;
        auto* continueButton = new QPushButton(QStringLiteral("Continue to Studio"), m_welcomePage);
        continueButton->setObjectName(QStringLiteral("welcomeContinue"));
        continueButton->setMinimumWidth(190);
        footer->addStretch(1);
        footer->addWidget(continueButton);
        root->addLayout(footer);

        connect(create, &QPushButton::clicked, this, [this] { newProject(); });
        connect(open, &QPushButton::clicked, this, [this] { openProject(); });
        connect(image, &QPushButton::clicked, this, [this] {
            const QString path = QFileDialog::getOpenFileName(this, QStringLiteral("Open Image or PSD"), {},
                QStringLiteral("Images (*.png *.jpg *.jpeg *.bmp *.tif *.tiff *.psd);;All files (*)"));
            if (!path.isEmpty()) openProjectPath(path);
        });
        connect(clear, &QPushButton::clicked, this, [this] {
            QSettings settings(QStringLiteral("VibeToon"), QStringLiteral("Studio"));
            settings.remove(QStringLiteral("recent/projects"));
            showWelcomeDialog();
        });
        connect(m_welcomeRecent, &QListWidget::itemDoubleClicked, this, [this](QListWidgetItem* item) {
            const QString path = item->data(Qt::UserRole).toString();
            if (!path.isEmpty()) openProjectPath(path);
        });
        connect(continueButton, &QPushButton::clicked, this, &MainWindow::showEditorRoute);
        connect(settings, &QPushButton::clicked, this, &MainWindow::showSettingsDialog);
        connect(shortcuts, &QPushButton::clicked, this, &MainWindow::showShortcutsDialog);
        connect(about, &QPushButton::clicked, this, &MainWindow::showAboutDialog);
        m_centralRoutes->addWidget(m_welcomePage);
    }

    m_welcomeRecent->clear();
    QSettings settings(QStringLiteral("VibeToon"), QStringLiteral("Studio"));
    const QStringList paths = settings.value(QStringLiteral("recent/projects")).toStringList();
    for (const QString& path : paths) {
        if (!QFileInfo::exists(path)) continue;
        auto* item = new QListWidgetItem(QStringLiteral("%1\n%2").arg(QFileInfo(path).fileName(), path), m_welcomeRecent);
        item->setData(Qt::UserRole, path);
        item->setToolTip(path);
    }
    if (m_welcomeRecent->count() == 0) {
        auto* empty = new QListWidgetItem(QStringLiteral("No recent projects yet"), m_welcomeRecent);
        empty->setFlags(empty->flags() & ~Qt::ItemIsEnabled);
    }

    if (!m_welcomeRouteActive) {
        m_menuBarWasVisible = !m_studioMenuBar->isHidden();
        m_statusBarWasVisible = !statusBar()->isHidden();
        statusBar()->hide();
        for (QDockWidget* dock : findChildren<QDockWidget*>()) {
            dock->setProperty("welcomePreviousVisibility", !dock->isHidden());
            dock->hide();
        }
        for (QToolBar* toolbar : findChildren<QToolBar*>()) {
            toolbar->setProperty("welcomePreviousVisibility", !toolbar->isHidden());
            toolbar->hide();
        }
        m_studioMenuBar->hide();
        m_welcomeRouteActive = true;
    }
    m_centralRoutes->setCurrentWidget(m_welcomePage);
}

void MainWindow::showEditorRoute() {
    if (!m_centralRoutes || !m_canvas) return;
    m_centralRoutes->setCurrentWidget(m_canvas);
    if (!m_welcomeRouteActive) return;
    for (QDockWidget* dock : findChildren<QDockWidget*>()) {
        const QVariant previous = dock->property("welcomePreviousVisibility");
        if (previous.isValid()) dock->setVisible(previous.toBool());
        dock->setProperty("welcomePreviousVisibility", QVariant());
    }
    for (QToolBar* toolbar : findChildren<QToolBar*>()) {
        const QVariant previous = toolbar->property("welcomePreviousVisibility");
        if (previous.isValid()) toolbar->setVisible(previous.toBool());
        toolbar->setProperty("welcomePreviousVisibility", QVariant());
    }
    m_studioMenuBar->setVisible(m_menuBarWasVisible);
    statusBar()->setVisible(m_statusBarWasVisible);
    m_welcomeRouteActive = false;
}

void MainWindow::showSettingsDialog() {
    QDialog settingsDialog(this);
    settingsDialog.setWindowTitle(QStringLiteral("VibeToon Settings"));
    auto* layout = new QVBoxLayout(&settingsDialog);
    auto* text = new QLabel(QStringLiteral("Brush, fill and color controls are in the Toolbox on the left.\n"
                                           "Профиль горячих клавиш общий с Compose и хранится в пользовательской папке."), &settingsDialog);
    text->setWordWrap(true);
    layout->addWidget(text);
    auto* profile = new QLabel(vt::ShortcutMap::defaultProfilePath(), &settingsDialog);
    profile->setTextInteractionFlags(Qt::TextSelectableByMouse);
    layout->addWidget(profile);
    auto* close = new QPushButton(QStringLiteral("Close"), &settingsDialog);
    connect(close, &QPushButton::clicked, &settingsDialog, &QDialog::accept);
    layout->addWidget(close);
    settingsDialog.exec();
}

void MainWindow::showShortcutsDialog() {
    QDialog dialog(this);
    dialog.setWindowTitle(QStringLiteral("Keyboard Shortcuts"));
    dialog.resize(760, 560);
    auto* layout = new QVBoxLayout(&dialog);
    auto* hint = new QLabel(QStringLiteral("Double-click an action to assign a key combination. The profile is shared with Compose."), &dialog);
    hint->setWordWrap(true);
    layout->addWidget(hint);
    auto* list = new QListWidget(&dialog);
    auto refreshList = [this, list] {
        list->clear();
        for (const auto& action : m_shortcuts.actions()) {
            QStringList keys;
            for (const auto& chord : m_shortcuts.chords(action.id)) keys << chord.display();
            auto* item = new QListWidgetItem(QStringLiteral("%1  —  %2  [%3]")
                .arg(action.title, keys.isEmpty() ? QStringLiteral("—") : keys.join(QStringLiteral(", ")),
                     vt::contextTitle(action.context)), list);
            item->setData(Qt::UserRole, action.id);
        }
    };
    refreshList();
    layout->addWidget(list, 1);
    auto editSelected = [this, &dialog, list, refreshList] {
        auto* item = list->currentItem();
        if (!item) return;
        const QString id = item->data(Qt::UserRole).toString();
        const auto* action = m_shortcuts.action(id);
        if (!action) return;
        QDialog editor(&dialog);
        editor.setWindowTitle(QStringLiteral("Assign Shortcut"));
        auto* editorLayout = new QVBoxLayout(&editor);
        editorLayout->addWidget(new QLabel(action->title + QStringLiteral("\nНажмите сочетание; пустое поле удалит привязку."), &editor));
        auto* keySequence = new QKeySequenceEdit(&editor);
        const auto current = m_shortcuts.chords(id);
        if (!current.isEmpty()) keySequence->setKeySequence(QKeySequence(current.front().display()));
        editorLayout->addWidget(keySequence);
        auto* editorButtons = new QHBoxLayout;
        auto* apply = new QPushButton(QStringLiteral("Apply"), &editor);
        auto* cancel = new QPushButton(QStringLiteral("Cancel"), &editor);
        editorButtons->addStretch(1); editorButtons->addWidget(cancel); editorButtons->addWidget(apply);
        editorLayout->addLayout(editorButtons);
        connect(apply, &QPushButton::clicked, &editor, &QDialog::accept);
        connect(cancel, &QPushButton::clicked, &editor, &QDialog::reject);
        if (editor.exec() != QDialog::Accepted) return;
        QVector<vt::KeyChord> bindings;
        const QKeySequence sequence = keySequence->keySequence();
        if (sequence.count() > 1) {
            QMessageBox::warning(&dialog, QStringLiteral("Shortcut Sequence Too Long"),
                                 QStringLiteral("This editor supports one key combination, not multi-key sequences.") );
            return;
        }
        if (!sequence.isEmpty()) {
            const QKeyCombination combination = sequence[0];
            const int vk = vt::qtKeyToVk(combination.key());
            if (vk == 0) {
                QMessageBox::warning(&dialog, QStringLiteral("Unsupported Shortcut"),
                                     QStringLiteral("Choose one regular key with optional modifiers."));
                return;
            }
            const auto modifiers = combination.keyboardModifiers();
            bindings.push_back({vk, modifiers.testFlag(Qt::ControlModifier),
                                modifiers.testFlag(Qt::ShiftModifier), modifiers.testFlag(Qt::AltModifier)});
        }
        m_shortcuts.assign(id, bindings);
        m_shortcuts.save(vt::ShortcutMap::defaultProfilePath());
        refreshList();
        statusBar()->showMessage(QStringLiteral("Профиль горячих клавиш обновлён"), 2500);
    };
    connect(list, &QListWidget::itemDoubleClicked, &dialog, [editSelected](QListWidgetItem*) { editSelected(); });
    auto* buttons = new QHBoxLayout;
    auto* edit = new QPushButton(QStringLiteral("Edit…"), &dialog);
    auto* resetSelected = new QPushButton(QStringLiteral("Reset Action"), &dialog);
    auto* resetAll = new QPushButton(QStringLiteral("Reset All"), &dialog);
    auto* importProfile = new QPushButton(QStringLiteral("Import Profile…"), &dialog);
    auto* exportProfile = new QPushButton(QStringLiteral("Export Profile…"), &dialog);
    auto* close = new QPushButton(QStringLiteral("Close"), &dialog);
    buttons->addWidget(edit); buttons->addWidget(resetSelected); buttons->addWidget(resetAll);
    buttons->addWidget(importProfile); buttons->addWidget(exportProfile);
    buttons->addStretch(1); buttons->addWidget(close);
    layout->addLayout(buttons);
    connect(edit, &QPushButton::clicked, &dialog, editSelected);
    connect(resetSelected, &QPushButton::clicked, &dialog, [this, list, refreshList] {
        if (auto* item = list->currentItem()) m_shortcuts.reset(item->data(Qt::UserRole).toString());
        m_shortcuts.save(vt::ShortcutMap::defaultProfilePath());
        refreshList();
    });
    connect(resetAll, &QPushButton::clicked, &dialog, [this, refreshList] {
        m_shortcuts.resetAll();
        m_shortcuts.save(vt::ShortcutMap::defaultProfilePath());
        refreshList();
        statusBar()->showMessage(QStringLiteral("Default shortcuts restored"), 3000);
    });
    connect(importProfile, &QPushButton::clicked, &dialog, [this, &dialog, refreshList] {
        const QString path = QFileDialog::getOpenFileName(&dialog, QStringLiteral("Import Shortcuts"), {},
                                                           QStringLiteral("Shortcut profile (*.json);;All files (*)"));
        if (path.isEmpty()) return;
        const int loaded = m_shortcuts.load(path);
        if (loaded <= 0) {
            QMessageBox::warning(&dialog, QStringLiteral("Import Failed"),
                                 QStringLiteral("Shortcut profile is empty or corrupted."));
            return;
        }
        m_shortcuts.save(vt::ShortcutMap::defaultProfilePath());
        refreshList();
        statusBar()->showMessage(QStringLiteral("Profile loaded (%1 bindings)").arg(loaded), 3000);
    });
    connect(exportProfile, &QPushButton::clicked, &dialog, [this, &dialog] {
        const QString path = QFileDialog::getSaveFileName(&dialog, QStringLiteral("Export Shortcuts"),
            QStringLiteral("shortcuts.json"), QStringLiteral("Shortcut profile (*.json)"));
        if (path.isEmpty()) return;
        if (!m_shortcuts.save(path)) QMessageBox::warning(&dialog, QStringLiteral("Export Failed"), path);
    });
    connect(close, &QPushButton::clicked, &dialog, &QDialog::accept);
    dialog.exec();
}

void MainWindow::showAboutDialog() {
    QMessageBox::about(this, QStringLiteral("About VibeToon"),
        QStringLiteral("VibeToon Studio\nQt 6 desktop port\n\n"
                       "Qt UI uses the Compose Studio graphite theme and shared shortcut profile.\n"
                       "Qt runtime: %1").arg(QString::fromLatin1(qVersion())));
}

void MainWindow::buildMenus() {
    m_studioMenuBar = menuBar();
    m_studioMenuBar->setFixedHeight(30);
    auto* file = m_studioMenuBar->addMenu(QStringLiteral("File"));
    file->addAction(QStringLiteral("New Project"), this, [this] { newProject(); });
    file->addAction(QStringLiteral("Open Project / PSD…"), this, [this] { openProject(); });
    file->addAction(QStringLiteral("Save Project"), this, [this] { saveProject(false); });
    file->addAction(QStringLiteral("Save Project As…"), this, [this] { saveProject(true); });
    file->addSeparator();
    m_recentProjectsMenu = file->addMenu(QStringLiteral("Recent Projects"));
    connect(m_recentProjectsMenu, &QMenu::aboutToShow, this, &MainWindow::rebuildRecentProjectsMenu);
    rebuildRecentProjectsMenu();
    file->addAction(QStringLiteral("Save Tool Metadata…"), this, [this] { saveToolMetadata(); });
    file->addAction(QStringLiteral("Load Tool Metadata…"), this, [this] { loadToolMetadata(); });
    file->addSeparator();
    file->addAction(QStringLiteral("Export PNG Sequence…"), this, [this] { exportFrames(); });
    file->addAction(QStringLiteral("Export Video / GIF via ffmpeg…"), this, [this] { exportVideoOrGif(); });
    file->addSeparator();
    file->addAction(QStringLiteral("Export PSD (unavailable)"), this, [this] {
        QMessageBox::information(this, QStringLiteral("PSD export"),
            QStringLiteral("PSD layer export не подключён: Qt-порт пока не имеет PSD document backend.\n"
                           "Сохраните проект в собственный формат или экспортируйте PNG sequence."));
    });

    // ВАЖНО: пункты меню намеренно не получают `setShortcut`.
    // Горячие клавиши разбирает только реестр (ShortcutMap), иначе Ctrl+Z срабатывал бы
    // мимо профиля: переназначенная комбинация продолжала бы работать по старой схеме,
    // а одна и та же клавиша могла бы выполнить действие дважды.
    auto* edit = m_studioMenuBar->addMenu(QStringLiteral("Edit"));
    auto* undo = edit->addAction(QStringLiteral("Undo"));
    connect(undo, &QAction::triggered, this, [this] { runAction(QStringLiteral("UNDO")); });

    auto* redo = edit->addAction(QStringLiteral("Redo"));
    connect(redo, &QAction::triggered, this, [this] { runAction(QStringLiteral("REDO")); });

    // Блок 4: отмена штриха — операция очереди штрихов, а не стека undo (тот появится
    // вместе с документом). Поэтому она отдельным пунктом, а не вместо «Отменить».
    edit->addSeparator();
    auto* undoBrush = edit->addAction(QStringLiteral("Undo Brush Settings"));
    auto* redoBrush = edit->addAction(QStringLiteral("Redo Brush Settings"));
    undoBrush->setEnabled(m_brushPresetHistory && m_brushPresetHistory->canUndo());
    redoBrush->setEnabled(m_brushPresetHistory && m_brushPresetHistory->canRedo());
    connect(undoBrush, &QAction::triggered, m_brushPresetHistory, &QUndoStack::undo);
    connect(redoBrush, &QAction::triggered, m_brushPresetHistory, &QUndoStack::redo);
    connect(m_brushPresetHistory, &QUndoStack::canUndoChanged, undoBrush, &QAction::setEnabled);
    connect(m_brushPresetHistory, &QUndoStack::canRedoChanged, redoBrush, &QAction::setEnabled);

    auto* cancelStroke = edit->addAction(QStringLiteral("Cancel Current Stroke"));
    connect(cancelStroke, &QAction::triggered, this, [this] {
        const bool cancelled = m_canvas && m_canvas->cancelCurrentStroke();
        statusBar()->showMessage(cancelled ? QStringLiteral("Stroke cancelled; its dabs were removed")
                                           : QStringLiteral("Nothing to cancel; no stroke is in progress"),
                                 2500);
    });

    auto* view = m_studioMenuBar->addMenu(QStringLiteral("View"));
    view->addAction(QStringLiteral("Welcome Screen"), this, &MainWindow::showWelcomeDialog);
    view->addSeparator();
    view->addAction(QStringLiteral("Reset View"), this, [this] { runAction(QStringLiteral("RESET_VIEW")); });
    view->addSeparator();
    auto* animation = m_studioMenuBar->addMenu(QStringLiteral("Animation"));
    auto refreshTimeline = [this] {
        m_canvas->setTimelineFrame(&m_timeline, m_timeline.activeFrame());
        m_timelineScrubber->setRange(0, m_timeline.frameCount() - 1);
        m_timelineScrubber->setValue(m_timeline.activeFrame());
        rebuildTimelineGrid();
        updateLayerDiagnostics();
    };
    animation->addAction(QStringLiteral("Previous Frame"), this, [this, refreshTimeline] {
        if (!m_canvas->strokeRunning() && m_timeline.seek(m_timeline.activeFrame() - 1)) refreshTimeline();
    });
    animation->addAction(QStringLiteral("Next Frame"), this, [this, refreshTimeline] {
        if (!m_canvas->strokeRunning() && m_timeline.seek(m_timeline.activeFrame() + 1)) refreshTimeline();
    });
    animation->addSeparator();
    animation->addAction(QStringLiteral("New Frame"), this, [this, refreshTimeline] {
        if (!m_canvas->strokeRunning() && m_timeline.addBlankFrame()) { recordTimelineEdit(); refreshTimeline(); }
    });
    animation->addAction(QStringLiteral("Duplicate Frame"), this, [this, refreshTimeline] {
        const int sourceFrame = m_timeline.activeFrame();
        if (m_canvas->strokeRunning() || !m_timeline.duplicateFrame()) return;
        for (const auto& track : m_timeline.tracks()) {
            const int source = m_timeline.celIdAt(track.id, sourceFrame);
            const int target = m_timeline.celIdAt(track.id, m_timeline.activeFrame());
            if (source > 0 && target > 0 && source != target)
                m_canvas->layerStack().copyCelSurface(track.layerId, source, target);
        }
        recordTimelineEdit(); refreshTimeline();
    });
    animation->addAction(QStringLiteral("Hold Exposure"), this, [this, refreshTimeline] {
        if (!m_canvas->strokeRunning() && m_timeline.holdFrame()) { recordTimelineEdit(); refreshTimeline(); }
    });
    animation->addAction(QStringLiteral("Ripple Delete Selected Frames"), this, [this, refreshTimeline] {
        if (!m_canvas->strokeRunning() && m_timeline.rippleDeleteSelection()) { recordTimelineEdit(); refreshTimeline(); }
    });
    animation->addAction(QStringLiteral("Add Cel to Active Layer"), this, [this, refreshTimeline] {
        const int layerId = m_canvas->layerStack().activeLayerId();
        for (const auto& track : m_timeline.tracks()) {
            if (track.layerId == layerId && m_timeline.addCel(track.id)) {
                const int celId = m_timeline.celIdAt(track.id, m_timeline.activeFrame());
                if (celId > 0) m_canvas->layerStack().ensureCelSurface(layerId, celId);
                recordTimelineEdit(); refreshTimeline(); return;
            }
        }
    });
    animation->addAction(QStringLiteral("Duplicate Active Cel"), this, [this, refreshTimeline] {
        const int layerId = m_canvas->layerStack().activeLayerId();
        for (const auto& track : m_timeline.tracks()) {
            if (track.layerId != layerId) continue;
            const int source = m_timeline.celIdAt(track.id, m_timeline.activeFrame());
            if (source <= 0 || !m_timeline.duplicateCel(track.id)) return;
            const int duplicate = m_timeline.celIdAt(track.id, m_timeline.activeFrame());
            if (duplicate > 0) m_canvas->layerStack().copyCelSurface(layerId, source, duplicate);
            recordTimelineEdit(); refreshTimeline(); return;
        }
    });
    animation->addAction(QStringLiteral("Extend Active Cel"), this, [this, refreshTimeline] {
        const int layerId = m_canvas->layerStack().activeLayerId();
        for (const auto& track : m_timeline.tracks()) {
            if (track.layerId == layerId && (m_timeline.extendCel(track.id) ||
                (m_timeline.activeFrame() == m_timeline.frameCount() - 1 && m_timeline.holdFrame()))) {
                recordTimelineEdit(); refreshTimeline(); return;
            }
        }
    });
    animation->addAction(QStringLiteral("Delete Active Cel"), this, [this, refreshTimeline] {
        const int layerId = m_canvas->layerStack().activeLayerId();
        for (const auto& track : m_timeline.tracks()) {
            if (track.layerId == layerId && m_timeline.deleteCel(track.id)) {
                recordTimelineEdit(); refreshTimeline(); return;
            }
        }
    });
    animation->addSeparator();
    animation->addAction(QStringLiteral("Play / Pause"), this, [this] {
        if (m_timelinePlay) m_timelinePlay->toggle();
    });
    animation->addAction(QStringLiteral("Loop Playback"), this, [this] {
        if (m_loopToggle) m_loopToggle->toggle();
    });
    animation->addAction(QStringLiteral("Onion skin"), this, [this] {
        if (m_onionToggle) m_onionToggle->toggle();
    });
    animation->addAction(QStringLiteral("Undo timeline / stroke"), this, [this] { undoLastEditorAction(); });
    animation->addAction(QStringLiteral("Redo timeline / stroke"), this, [this] { redoLastEditorAction(); });

    auto* help = m_studioMenuBar->addMenu(QStringLiteral("Help"));
    help->addAction(QStringLiteral("Settings…"), this, &MainWindow::showSettingsDialog);
    help->addAction(QStringLiteral("Keyboard Shortcuts…"), this, &MainWindow::showShortcutsDialog);
    help->addAction(QStringLiteral("About VibeToon"), this, &MainWindow::showAboutDialog);

    auto* window = m_studioMenuBar->addMenu(QStringLiteral("Window"));
    if (m_toolboxDock) window->addAction(m_toolboxDock->toggleViewAction());
    if (m_layersDock) window->addAction(m_layersDock->toggleViewAction());
    if (m_brushesDock) window->addAction(m_brushesDock->toggleViewAction());
    if (m_diagnosticsDock) window->addAction(m_diagnosticsDock->toggleViewAction());
    if (m_timelineDock) window->addAction(m_timelineDock->toggleViewAction());
}

void MainWindow::buildStatusBar() {
    statusBar()->setSizeGripEnabled(false);
    statusBar()->setFixedHeight(24);
    m_statusInfo = new QLabel(this);
    m_statusInfo->setObjectName(QStringLiteral("canvasStatusInfo"));
    m_statusInfo->setMinimumWidth(0);
    statusBar()->addPermanentWidget(m_statusInfo, 1);
    connect(m_canvas, &CanvasHostWidget::statusMessageChanged, this, [this](const QString& message) {
        statusBar()->showMessage(message, 2500);
    });
    updateLayerDiagnostics();
    connect(m_canvas, &CanvasHostWidget::gestureChanged, this, [this](bool active) {
        m_canvas->setStatusText(active ? QStringLiteral("жест: только последний кадр")
                                       : QStringLiteral("жест закончился: полный кадр"));
    });
    connect(m_canvas, &CanvasHostWidget::settledSizeChanged, this, [this](int width, int height) {
        statusBar()->showMessage(QStringLiteral("Размер устоялся: %1x%2 — можно пересоздавать буферы").arg(width).arg(height), 2500);
    });
}

bool MainWindow::nativeEvent(const QByteArray& eventType, void* message, qintptr* result) {
#ifdef Q_OS_WIN
    Q_UNUSED(eventType);
    MSG* msg = static_cast<MSG*>(message);
    if (msg && msg->message == WM_NCHITTEST && !isMaximized() && !isFullScreen()) {
        // WM_NCHITTEST carries the pointer position in screen coordinates; use that event
        // position instead of QCursor::pos(), which can lag on synthetic/native dispatch.
        const POINT screenPoint{GET_X_LPARAM(msg->lParam), GET_Y_LPARAM(msg->lParam)};
        const QPoint local = mapFromGlobal(QPoint(screenPoint.x, screenPoint.y));
        const int edge = qMax(5, style()->pixelMetric(QStyle::PM_DefaultFrameWidth));
        const bool left = local.x() < edge;
        const bool right = local.x() >= width() - edge;
        const bool top = local.y() < edge;
        const bool bottom = local.y() >= height() - edge;
        if (top && left) *result = HTTOPLEFT;
        else if (top && right) *result = HTTOPRIGHT;
        else if (bottom && left) *result = HTBOTTOMLEFT;
        else if (bottom && right) *result = HTBOTTOMRIGHT;
        else if (left) *result = HTLEFT;
        else if (right) *result = HTRIGHT;
        else if (top) *result = HTTOP;
        else if (bottom) *result = HTBOTTOM;
        else return QMainWindow::nativeEvent(eventType, message, result);
        return true;
    }
#else
    Q_UNUSED(eventType);
    Q_UNUSED(message);
    Q_UNUSED(result);
#endif
    return QMainWindow::nativeEvent(eventType, message, result);
}

void MainWindow::closeEvent(QCloseEvent* event) {
    saveStudioSettings();
    // Закрываем жест до разрушения Qt/DXGI HWND и отключаем нативный фильтр до выхода.
    if (m_canvas && m_canvas->strokeRunning()) m_canvas->cancelCurrentStroke();
    if (m_sessionFilter) QApplication::instance()->removeNativeEventFilter(m_sessionFilter);
    QMainWindow::closeEvent(event);
}
