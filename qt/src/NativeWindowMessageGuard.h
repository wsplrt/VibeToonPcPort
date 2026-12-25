// SPDX-FileCopyrightText: 2026 VibeToon
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstdint>
#include <type_traits>

namespace vt {

namespace detail {
template <typename NativeWindowId>
std::uintptr_t nativeWindowToken(NativeWindowId value) noexcept {
    if constexpr (std::is_pointer_v<NativeWindowId>) {
        return reinterpret_cast<std::uintptr_t>(value);
    } else {
        return static_cast<std::uintptr_t>(value);
    }
}
} // namespace detail

/** Reject Win32 messages for HWNDs other than the one a Qt native-event filter owns. */
template <typename MessageWindowId, typename TargetWindowId>
bool isNativeMessageForWindow(MessageWindowId messageHwnd, TargetWindowId targetHwnd) noexcept {
    const auto target = detail::nativeWindowToken(targetHwnd);
    return target != 0 && detail::nativeWindowToken(messageHwnd) == target;
}

} // namespace vt
