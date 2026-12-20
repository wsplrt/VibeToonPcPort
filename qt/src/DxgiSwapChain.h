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

class QPaintEngine;
class QPaintEvent;
class QResizeEvent;

namespace vt {

/** Pixel-sized backbuffer contract shared by ResizeBuffers, viewport setup and headless tests. */
struct DxgiBufferLayout {
    QSize size;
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
    /** During a live window resize, keep the last swap-chain buffers and defer ResizeBuffers. */
    bool presentFrame(const QImage& frame, bool deferResize = false);

protected:
    QPaintEngine* paintEngine() const override { return nullptr; }
    void paintEvent(QPaintEvent* event) override;
    void resizeEvent(QResizeEvent* event) override;

private:
    DxgiSwapChain m_swapChain;
    QSize m_chainSize;
};

} // namespace vt
