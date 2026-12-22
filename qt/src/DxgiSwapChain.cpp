// НАШ файл (не из Krita).
// SPDX-FileCopyrightText: 2026 VibeToon
// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "DxgiSwapChain.h"

#include <QDebug>
#include <QPaintEvent>
#include <QResizeEvent>
#include <QtMath>

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <d3d11.h>
#include <dxgi1_3.h>
#include <wrl/client.h>
#endif

namespace vt {

QSize DxgiBufferLayout::physicalPixelSize(const QSize& logicalSize, qreal devicePixelRatio) {
    if (logicalSize.width() <= 0 || logicalSize.height() <= 0 || devicePixelRatio <= 0.0)
        return QSize();
    return QSize(qRound(logicalSize.width() * devicePixelRatio),
                 qRound(logicalSize.height() * devicePixelRatio));
}

struct DxgiSwapChain::Private {
#ifdef _WIN32
    HWND hwnd = nullptr;
    Microsoft::WRL::ComPtr<ID3D11Device> device;
    Microsoft::WRL::ComPtr<ID3D11DeviceContext> context;
    Microsoft::WRL::ComPtr<IDXGISwapChain1> swapChain;
    bool firstPresentDiagnosticLogged = false;
#endif
};

DxgiSwapChain::DxgiSwapChain() : d(std::make_unique<Private>()) {}
DxgiSwapChain::~DxgiSwapChain() = default;

bool DxgiSwapChain::initialize(void* nativeWindow, int width, int height, QString* error) {
    qInfo() << "Startup stage: DxgiSwapChain::initialize; HWND=" << nativeWindow << "size=" << width << 'x' << height;
    reset();
#ifdef _WIN32
    const HWND targetHwnd = static_cast<HWND>(nativeWindow);
    if (!targetHwnd || !IsWindow(targetHwnd) || width <= 0 || height <= 0) {
        if (error) *error = QStringLiteral("Invalid HWND or swap-chain dimensions");
        return false;
    }
    d->hwnd = targetHwnd;
    const D3D_FEATURE_LEVEL levels[] = {D3D_FEATURE_LEVEL_11_1, D3D_FEATURE_LEVEL_11_0};
    D3D_FEATURE_LEVEL selected{};
    HRESULT hr = D3D11CreateDevice(nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr,
                                   D3D11_CREATE_DEVICE_BGRA_SUPPORT, levels, ARRAYSIZE(levels),
                                   D3D11_SDK_VERSION, &d->device, &selected, &d->context);
    if (FAILED(hr)) {
        d->device.Reset(); d->context.Reset();
        hr = D3D11CreateDevice(nullptr, D3D_DRIVER_TYPE_WARP, nullptr,
                               D3D11_CREATE_DEVICE_BGRA_SUPPORT, levels, ARRAYSIZE(levels),
                               D3D11_SDK_VERSION, &d->device, &selected, &d->context);
    }
    if (FAILED(hr)) {
        if (error) *error = QStringLiteral("D3D11CreateDevice failed (0x%1)").arg(QString::number(static_cast<quint32>(hr), 16).rightJustified(8, QLatin1Char('0')));
        qWarning().noquote() << "DXGI startup: hardware and WARP device creation failed:" << (error ? *error : QString());
        reset(); return false;
    }
    Microsoft::WRL::ComPtr<IDXGIDevice> dxgiDevice;
    Microsoft::WRL::ComPtr<IDXGIAdapter> adapter;
    Microsoft::WRL::ComPtr<IDXGIFactory2> factory;
    hr = d->device.As(&dxgiDevice);
    if (SUCCEEDED(hr)) hr = dxgiDevice->GetAdapter(&adapter);
    if (SUCCEEDED(hr)) hr = adapter->GetParent(IID_PPV_ARGS(&factory));
    if (SUCCEEDED(hr)) {
        DXGI_SWAP_CHAIN_DESC1 desc{};
        desc.Width = UINT(width); desc.Height = UINT(height);
        desc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
        desc.SampleDesc.Count = 1;
        desc.BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT;
        desc.BufferCount = 2;
        desc.Scaling = DXGI_SCALING_STRETCH;
        desc.SwapEffect = DXGI_SWAP_EFFECT_FLIP_DISCARD;
        desc.AlphaMode = DXGI_ALPHA_MODE_IGNORE;
        qInfo() << "DXGI operation: CreateSwapChainForHwnd begin; HWND=" << static_cast<void*>(d->hwnd)
                << "size=" << width << 'x' << height;
        hr = factory->CreateSwapChainForHwnd(d->device.Get(), d->hwnd, &desc, nullptr, nullptr, &d->swapChain);
    }
    if (FAILED(hr)) {
        if (error) *error = QStringLiteral("DXGI swap-chain creation failed (0x%1)").arg(QString::number(static_cast<quint32>(hr), 16).rightJustified(8, QLatin1Char('0')));
        qWarning().noquote() << "DXGI startup: CreateSwapChainForHwnd failed:" << (error ? *error : QString());
        reset(); return false;
    }
    qInfo() << "DXGI operation: MakeWindowAssociation begin; HWND=" << static_cast<void*>(d->hwnd);
    factory->MakeWindowAssociation(d->hwnd, DXGI_MWA_NO_ALT_ENTER);
    qInfo() << "Startup stage: DXGI swap chain initialized successfully; size=" << width << 'x' << height;
    return true;
#else
    Q_UNUSED(nativeWindow); Q_UNUSED(width); Q_UNUSED(height);
    if (error) *error = QStringLiteral("DXGI is only available on Windows");
    return false;
#endif
}

bool DxgiSwapChain::resize(int width, int height, QString* error) {
#ifdef _WIN32
    if (!isValid() || !IsWindow(d->hwnd) || width <= 0 || height <= 0) return false;
    d->context->OMSetRenderTargets(0, nullptr, nullptr);
    d->context->Flush();
    qInfo() << "DXGI operation: IDXGISwapChain::ResizeBuffers begin; HWND=" << static_cast<void*>(d->hwnd)
            << "size=" << width << 'x' << height;
    HRESULT hr = d->swapChain->ResizeBuffers(0, UINT(width), UINT(height), DXGI_FORMAT_UNKNOWN, 0);
    if (FAILED(hr)) {
        if (error) *error = QStringLiteral("IDXGISwapChain::ResizeBuffers failed (0x%1)").arg(QString::number(static_cast<quint32>(hr), 16).rightJustified(8, QLatin1Char('0')));
        qWarning().noquote() << "DXGI operation: ResizeBuffers failed; HRESULT=0x"
                             << QString::number(static_cast<quint32>(hr), 16).rightJustified(8, QLatin1Char('0'));
        return false;
    }
    qInfo() << "DXGI operation: ResizeBuffers returned successfully; size=" << width << 'x' << height;
    return true;
#else
    Q_UNUSED(width); Q_UNUSED(height); Q_UNUSED(error); return false;
#endif
}

bool DxgiSwapChain::present(const QImage& source, QString* error) {
#ifdef _WIN32
    if (!isValid() || !IsWindow(d->hwnd) || source.isNull()) return false;
    QImage frame = source.convertToFormat(QImage::Format_ARGB32);
    if (frame.isNull() || frame.bytesPerLine() <= 0) {
        if (error) *error = QStringLiteral("Could not prepare a valid DXGI frame");
        return false;
    }
    const bool traceFirstPresent = !d->firstPresentDiagnosticLogged;
    d->firstPresentDiagnosticLogged = true;
    if (traceFirstPresent)
        qInfo() << "DXGI first-frame operation: GetBuffer begin; HWND=" << static_cast<void*>(d->hwnd)
                << "frame=" << frame.size() << "stride=" << frame.bytesPerLine();
    Microsoft::WRL::ComPtr<ID3D11Texture2D> backBuffer;
    HRESULT hr = d->swapChain->GetBuffer(0, IID_PPV_ARGS(&backBuffer));
    if (SUCCEEDED(hr)) {
        D3D11_TEXTURE2D_DESC desc{}; backBuffer->GetDesc(&desc);
        const DxgiBufferLayout layout{QSize(int(desc.Width), int(desc.Height))};
        if (!layout.acceptsFrame(frame.size())) {
            if (error) *error = QStringLiteral("Frame size does not match swap-chain size");
            return false;
        }
        Microsoft::WRL::ComPtr<ID3D11RenderTargetView> rtv;
        if (traceFirstPresent) qInfo() << "DXGI first-frame operation: CreateRenderTargetView begin";
        hr = d->device->CreateRenderTargetView(backBuffer.Get(), nullptr, &rtv);
        if (SUCCEEDED(hr)) {
            const QRect pixelViewport = layout.viewport();
            D3D11_VIEWPORT viewport{};
            viewport.TopLeftX = static_cast<float>(pixelViewport.x());
            viewport.TopLeftY = static_cast<float>(pixelViewport.y());
            viewport.Width = static_cast<float>(pixelViewport.width());
            viewport.Height = static_cast<float>(pixelViewport.height());
            viewport.MinDepth = 0.0f; viewport.MaxDepth = 1.0f;
            d->context->RSSetViewports(1, &viewport);
            D3D11_RECT scissor{pixelViewport.left(), pixelViewport.top(), pixelViewport.right() + 1, pixelViewport.bottom() + 1};
            d->context->RSSetScissorRects(1, &scissor);
            ID3D11RenderTargetView* target = rtv.Get();
            d->context->OMSetRenderTargets(1, &target, nullptr);
            const float clearColor[4] = {0.090f, 0.102f, 0.122f, 1.0f};
            if (traceFirstPresent) qInfo() << "DXGI first-frame operation: ClearRenderTargetView begin";
            d->context->ClearRenderTargetView(rtv.Get(), clearColor);
            d->context->OMSetRenderTargets(0, nullptr, nullptr);
            // The full CPU composite is uploaded every frame; clear first so a partially
            // invalidated/resized buffer can never expose stale backbuffer pixels.
            if (traceFirstPresent) qInfo() << "DXGI first-frame operation: UpdateSubresource begin";
            d->context->UpdateSubresource(backBuffer.Get(), 0, nullptr, frame.constBits(), UINT(frame.bytesPerLine()), 0);
            if (traceFirstPresent) qInfo() << "DXGI first-frame operation: IDXGISwapChain::Present begin";
            hr = d->swapChain->Present(0, 0);
            if (traceFirstPresent)
                qInfo() << "DXGI first-frame operation: IDXGISwapChain::Present returned HRESULT=0x"
                        << QString::number(static_cast<quint32>(hr), 16).rightJustified(8, QLatin1Char('0'));
            d->context->OMSetRenderTargets(0, nullptr, nullptr);
        }
    }
    if (FAILED(hr)) {
        if (error) *error = QStringLiteral("DXGI Present failed (0x%1)").arg(QString::number(static_cast<quint32>(hr), 16).rightJustified(8, QLatin1Char('0')));
        return false;
    }
    return true;
#else
    Q_UNUSED(source); Q_UNUSED(error); return false;
#endif
}

bool DxgiSwapChain::isValid() const {
#ifdef _WIN32
    return d && d->device && d->context && d->swapChain;
#else
    return false;
#endif
}

void DxgiSwapChain::reset() {
#ifdef _WIN32
    if (!d) return;
    if (d->context) d->context->ClearState();
    d->swapChain.Reset(); d->context.Reset(); d->device.Reset(); d->hwnd = nullptr;
    d->firstPresentDiagnosticLogged = false;
#endif
}

DxgiCanvasWidget::DxgiCanvasWidget(QWidget* parent) : QWidget(parent) {
#ifdef _WIN32
    setAttribute(Qt::WA_NativeWindow, true);
    setAttribute(Qt::WA_PaintOnScreen, true);
    setAttribute(Qt::WA_OpaquePaintEvent, true);
    setAttribute(Qt::WA_NoSystemBackground, true);
    setAttribute(Qt::WA_TransparentForMouseEvents, true);
    setFocusPolicy(Qt::NoFocus);
#endif
}

DxgiCanvasWidget::~DxgiCanvasWidget() {
    m_initializationGuard.beginDestroy();
    m_swapChain.reset();
    m_childWindowId = 0;
}

void DxgiCanvasWidget::disableDxgi(const QString& reason) {
    if (m_initializationGuard.isDisabled()) return;
    m_initializationGuard.disable();
    m_swapChain.reset();
    m_chainSize = QSize();
    qWarning().noquote() << "DXGI disabled; retaining the QPainter fallback:" << reason;
    if (isVisible()) hide();
    if (parentWidget()) parentWidget()->update();
}

void DxgiCanvasWidget::setFrame(const QImage& frame, bool deferResize) {
    m_frame = frame;
    m_deferResize = deferResize;
    // WA_PaintOnScreen excludes this native child from the parent's backing-store flush.
    // Explicitly invalidate the HWND so its paint cycle always submits the newest frame.
    if (isVisible() && !m_frame.isNull()) update();
}

bool DxgiCanvasWidget::presentFrame(const QImage& frame, bool deferResize) {
#ifdef _WIN32
    if (m_initializationGuard.isDisabled() || m_initializationGuard.isInitializing()) return false;
    const QSize requestedBufferSize = DxgiBufferLayout::physicalPixelSize(size(), devicePixelRatioF());
    if (frame.isNull() || width() <= 0 || height() <= 0 || !requestedBufferSize.isValid()) return false;
    if (!m_swapChain.isValid()) {
        if (!m_initializationGuard.beginInitialization()) return false;

        // The child is shown by CanvasHostWidget's normal show lifecycle. Only inspect
        // internalWinId here: winId() could synchronously create/reparent windows from paintEvent.
        QWidget* hostWidget = parentWidget();
        const WId hostWindowId = hostWidget ? hostWidget->internalWinId() : WId(0);
        if (!hostWindowId || !IsWindow(reinterpret_cast<HWND>(hostWindowId))) {
            m_initializationGuard.finishInitialization();
            return false; // wait for Qt to finish realizing the native canvas host
        }
        m_childWindowId = internalWinId();
        HWND childHwnd = reinterpret_cast<HWND>(m_childWindowId);
        if (!m_childWindowId || !IsWindow(childHwnd)) {
            m_initializationGuard.finishInitialization();
            return false; // no forced HWND creation here; the queued paint can retry
        }
        if (GetParent(childHwnd) != reinterpret_cast<HWND>(hostWindowId)) {
            disableDxgi(QStringLiteral("Qt child HWND is not parented to the native canvas host"));
            return false;
        }
        qInfo() << "Startup stage: initializing DXGI on Qt-owned child HWND; client size=" << size()
                << "HWND=" << static_cast<void*>(childHwnd);
        qInfo() << "Startup stage: DXGI child HWND created:" << static_cast<void*>(childHwnd);
        QString error;
        if (!m_swapChain.initialize(static_cast<void*>(childHwnd), requestedBufferSize.width(),
                                    requestedBufferSize.height(), &error)) {
            disableDxgi(error.isEmpty() ? QStringLiteral("swap-chain initialization failed") : error);
            return false;
        }
        m_chainSize = requestedBufferSize;
        m_initializationGuard.finishInitialization();
    } else if (!m_childWindowId || !IsWindow(reinterpret_cast<HWND>(m_childWindowId))) {
        disableDxgi(QStringLiteral("the child HWND became invalid"));
        return false;
    } else if (m_initializationGuard.needsResize(m_chainSize, requestedBufferSize)) {
        // Keep ResizeBuffers out of the interactive splitter/window drag, but still upload
        // and present a complete frame in the current backbuffer. It is stretched until the
        // trailing-edge resize event submits the final physical-pixel dimensions.
        if (deferResize) {
            const QImage interim = frame.scaled(m_chainSize, Qt::IgnoreAspectRatio, Qt::SmoothTransformation);
            QString error;
            if (m_swapChain.present(interim, &error)) return true;
            disableDxgi(error.isEmpty() ? QStringLiteral("interim frame presentation failed") : error);
            return false;
        }
        QString error;
        if (!m_swapChain.resize(requestedBufferSize.width(), requestedBufferSize.height(), &error)) {
            disableDxgi(error.isEmpty() ? QStringLiteral("swap-chain resize failed") : error);
            return false;
        }
        m_chainSize = requestedBufferSize;
    }
    const QImage bufferFrame = frame.size() == m_chainSize
        ? frame : frame.scaled(m_chainSize, Qt::IgnoreAspectRatio, Qt::SmoothTransformation);
    QString error;
    if (!m_swapChain.present(bufferFrame, &error)) {
        disableDxgi(error.isEmpty() ? QStringLiteral("frame presentation failed") : error);
        return false;
    }
    return true;
#else
    Q_UNUSED(frame);
    Q_UNUSED(deferResize);
    return false;
#endif
}

void DxgiCanvasWidget::paintEvent(QPaintEvent* event) {
    Q_UNUSED(event)
    // Native child HWNDs are not part of the parent's Qt backing-store flush. Re-present
    // on every expose/update so uncovering the canvas cannot reveal an obsolete front buffer.
    if (!m_frame.isNull()) presentFrame(m_frame, m_deferResize);
}

void DxgiCanvasWidget::resizeEvent(QResizeEvent* event) {
    // Defer ResizeBuffers to the queued child paint cycle; the host supplies deferResize
    // during interactive moves and a full resize after its settle timer.
    QWidget::resizeEvent(event);
    update();
}

} // namespace vt
