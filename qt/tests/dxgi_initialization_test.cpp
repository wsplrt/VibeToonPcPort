// SPDX-FileCopyrightText: 2026 VibeToon
// SPDX-License-Identifier: GPL-3.0-or-later
#include "DxgiSwapChain.h"
#include "NativeWindowMessageGuard.h"

#include <cstdio>

namespace {
int failures = 0;
void check(bool condition, const char* message) {
    if (!condition) {
        std::printf("FAIL: %s\n", message);
        ++failures;
    }
}
}

int main() {
    struct FakeNativeWindow {};
    FakeNativeWindow targetWindow;
    FakeNativeWindow foreignWindow;
    check(vt::isNativeMessageForWindow(&targetWindow, &targetWindow), "native filter accepts a matching handle type");
    check(!vt::isNativeMessageForWindow(&foreignWindow, &targetWindow), "native filter rejects a foreign handle");
    check(!vt::isNativeMessageForWindow(static_cast<FakeNativeWindow*>(nullptr), &targetWindow), "native filter rejects a null handle");

    check(vt::isNativeMessageForWindow(0x100, 0x100), "native filter accepts its target HWND");
    check(!vt::isNativeMessageForWindow(0x200, 0x100), "native filter ignores foreign HWND messages");
    check(!vt::isNativeMessageForWindow(0, 0x100), "native filter ignores null message HWND");
    check(!vt::isNativeMessageForWindow(0x100, 0), "native filter ignores an unrealized target HWND");

    vt::DxgiInitializationGuard guard;
    check(guard.beginInitialization(), "first DXGI initialization attempt enters");
    check(!guard.beginInitialization(), "reentrant HWND initialization is rejected");
    guard.finishInitialization();
    check(guard.beginInitialization(), "a deferred attempt is allowed after parent HWND becomes ready");
    guard.finishInitialization();
    check(!guard.needsResize(QSize(320, 200), QSize(320, 200)), "unchanged client size does not resize DXGI buffers");
    check(guard.needsResize(QSize(320, 200), QSize(640, 360)), "changed positive client size requests one buffer resize");
    check(!guard.needsResize(QSize(320, 200), QSize(0, 0)), "zero-size/minimized client never resizes DXGI buffers");
    guard.disable();
    check(guard.isDisabled(), "initialization/resize failure latches QPainter fallback");
    check(!guard.beginInitialization(), "failed HWND/swap-chain setup is never retried on paint");
    check(!guard.needsResize(QSize(320, 200), QSize(640, 360)), "disabled DXGI never repeats resize attempts");
    guard.beginDestroy();
    check(!guard.beginInitialization(), "destroying child rejects reentrant creation");
    return failures == 0 ? 0 : 1;
}
