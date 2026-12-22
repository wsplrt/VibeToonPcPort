// НАШ файл (не из Krita).
// SPDX-FileCopyrightText: 2026 VibeToon
// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <QImage>
#include <QPoint>
#include <QRect>
#include <QSize>
#include <QString>
#include <memory>
#include <QWidget>
#include <QtMath>

class QPaintEngine;
class QPaintEvent;
class QResizeEvent;

namespace vt {

/** Small platform-independent state gate for the native DXGI widget. */
class DxgiInitializationGuard {
public:
    bool beginInitialization() noexcept {
        if (m_initializingDxgi || m_destroyingDxgi || m_failedDxgi) return false;
        m_initializingDxgi = true;
        return true;
    }
    void finishInitialization() noexcept { m_initializingDxgi = false; }
    void disable() noexcept { m_initializingDxgi = false; m_failedDxgi = true; }
    void beginDestroy() noexcept { m_initializingDxgi = false; m_destroyingDxgi = true; }
    bool isInitializing() const noexcept { return m_initializingDxgi; }
    bool isDisabled() const noexcept { return m_failedDxgi || m_destroyingDxgi; }
    bool needsResize(const QSize& current, const QSize& requested) const noexcept {
        return !isDisabled() && current.width() > 0 && current.height() > 0 &&
               requested.width() > 0 && requested.height() > 0 && current != requested;
    }

private:
    bool m_initializingDxgi = false;
    bool m_destroyingDxgi = false;
    bool m_failedDxgi = false;
};

/** Pixel-sized backbuffer contract shared by ResizeBuffers, viewport setup and headless tests. */
struct DxgiBufferLayout {
    QSize size;
    static QSize physicalPixelSize(const QSize& logicalSize, qreal devicePixelRatio) {
        if (logicalSize.width() <= 0 || logicalSize.height() <= 0 || devicePixelRatio <= 0.0)
            return QSize();
        return QSize(qRound(logicalSize.width() * devicePixelRatio),
                     qRound(logicalSize.height() * devicePixelRatio));
    }
    bool isValid() const { return size.width() > 0 && size.height() > 0; }
    bool acceptsFrame(const QSize& frameSize) const { return isValid() && frameSize == size; }
    QRect viewport() const { return isValid() ? QRect(QPoint(0, 0), size) : QRect(); }
};

/** Минимальный DXGI flip-model presenter для HWND; на других платформах доступен fallback. */
class DxgiSwapChain {
public:
    DxgiSwapChain();
    ~DxgiSwapChain();
    DxgiSwapChain(const DxgiSwapChain&) = delete;
    DxgiSwapChain& operator=(const DxgiSwapChain&) = delete;

    bool initialize(void* hwnd, int width, int height, QString* error = nullptr);
    bool resize(int width, int height, QString* error = nullptr);
    bool present(const QImage& frame, QString* error = nullptr);
    bool isValid() const;
    void reset();

private:
    struct Private;
    std::unique_ptr<Private> d;
};

/** Windows child HWND whose frames are presented directly by DXGI; QPainter fallback is external. */
class DxgiCanvasWidget final : public QWidget {
public:
    explicit DxgiCanvasWidget(QWidget* parent = nullptr);
    ~DxgiCanvasWidget() override;
    /** Queue a complete CPU-composited frame for the native child paint cycle. */
    void setFrame(const QImage& frame, bool deferResize = false);
    /** During a live window resize, keep the last swap-chain buffers and defer ResizeBuffers. */
    bool presentFrame(const QImage& frame, bool deferResize = false);

protected:
    QPaintEngine* paintEngine() const override { return nullptr; }
    void paintEvent(QPaintEvent* event) override;
    void resizeEvent(QResizeEvent* event) override;

private:
    void disableDxgi(const QString& reason);

    DxgiSwapChain m_swapChain;
    DxgiInitializationGuard m_initializationGuard;
    // Qt-created native child HWND; never created/reparented manually by DXGI code.
    WId m_childWindowId = 0;
    // Swap-chain dimensions are physical pixels; widget/frame geometry stays Qt logical pixels.
    QSize m_chainSize;
    QImage m_frame;
    bool m_deferResize = false;
};

} // namespace vt
