#include "render/PaintUndoBudget.h"
#include <cassert>
#include <limits>
int main() {
    size_t bytes = 123;
    const size_t limit = 16u * 1024u * 1024u + 16u;
    assert(vt::paintUndoBudget(2048, 1024, limit, bytes) && bytes == 8u * 1024u * 1024u);
    assert(!vt::paintUndoBudget(2049, 1024, limit, bytes) && bytes == 0);
    assert(!vt::paintUndoBudget(0, 1, limit, bytes));
    assert(!vt::paintUndoBudget(-1, 1, limit, bytes));
    assert(!vt::paintUndoBudget(1, 1, 23, bytes));
    assert(vt::paintUndoBudget(1, 1, 24, bytes) && bytes == 4);
    assert(!vt::paintUndoBudget(std::numeric_limits<int>::max(), std::numeric_limits<int>::max(), limit, bytes));
    assert(!vt::paintUndoBudget(std::numeric_limits<int>::max(), std::numeric_limits<int>::max(), std::numeric_limits<size_t>::max(), bytes));
}
