#pragma once

namespace vt::desktop {
enum class ViewportAction { IgnoreMinimized, Resize, Reject };

// Zero-sized client areas are a normal minimized/initial-layout state; never pass them to DXGI.
inline ViewportAction viewportAction(int width, int height, int maxSide = 8192) {
    if (width <= 0 || height <= 0) return ViewportAction::IgnoreMinimized;
    if (width > maxSide || height > maxSide) return ViewportAction::Reject;
    return ViewportAction::Resize;
}
}  // namespace vt::desktop
