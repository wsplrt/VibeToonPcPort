#include "desktop/ViewportPolicy.h"
#include <cassert>

int main() {
    using vt::desktop::ViewportAction;
    assert(vt::desktop::viewportAction(0, 0) == ViewportAction::IgnoreMinimized);
    assert(vt::desktop::viewportAction(800, 0) == ViewportAction::IgnoreMinimized);
    assert(vt::desktop::viewportAction(-1, 400) == ViewportAction::IgnoreMinimized);
    assert(vt::desktop::viewportAction(1, 1) == ViewportAction::Resize);
    assert(vt::desktop::viewportAction(8192, 8192) == ViewportAction::Resize);
    assert(vt::desktop::viewportAction(8193, 100) == ViewportAction::Reject);
}
