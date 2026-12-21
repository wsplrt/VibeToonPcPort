// SPDX-FileCopyrightText: 2026 VibeToon
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <QtGlobal>

namespace vt {

/** Reject Win32 messages for HWNDs other than the one a Qt native-event filter owns. */
inline bool isNativeMessageForWindow(quintptr messageHwnd, quintptr targetHwnd) noexcept {
    return targetHwnd != 0 && messageHwnd == targetHwnd;
}

} // namespace vt
