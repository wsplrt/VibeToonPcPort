// SPDX-FileCopyrightText: 2026 VibeToon
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

namespace vt {

/** Reject Win32 messages for HWNDs other than the one a Qt native-event filter owns. */
template <typename NativeWindowId>
constexpr bool isNativeMessageForWindow(NativeWindowId messageHwnd, NativeWindowId targetHwnd) noexcept {
    return targetHwnd != NativeWindowId{} && messageHwnd == targetHwnd;
}

} // namespace vt
