// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "SelectionMask.h"
#include "ShortcutMap.h"
#include "TemporaryEraser.h"

#include <QApplication>
#include <QLineEdit>
#include <QSpinBox>
#include <cstdio>

namespace {
int failures = 0;
void check(bool ok, const char* message) {
    if (!ok) { std::printf("FAIL: %s\n", message); ++failures; }
}
}

int main(int argc, char** argv) {
    QApplication app(argc, argv);
    vt::SelectionMask mask;
    mask.setCanvasBounds(QRect(0, 0, 20, 20));
    mask.setRect(QRect(2, 3, 5, 4));
    check(!mask.isEmpty() && mask.image().format() == QImage::Format_Grayscale8,
          "marquee stores an 8-bit grayscale mask");
    check(mask.contains(2, 3) && mask.contains(6, 6) && !mask.contains(7, 6),
          "marquee rectangle includes its inside pixels only");
    check(!mask.boundarySegments().isEmpty(), "mask exposes contour segments for marching ants");

    mask.setRect(QRect(10, 3, 3, 4), vt::SelectionCombineMode::Add);
    check(mask.contains(2, 3) && mask.contains(11, 4), "Add unions a second marquee");
    mask.setRect(QRect(3, 4, 2, 2), vt::SelectionCombineMode::Subtract);
    check(!mask.contains(3, 4) && mask.contains(2, 3) && mask.contains(11, 4),
          "Subtract removes only its rectangle");

    QPolygonF lasso{QPointF(2, 10), QPointF(9, 10), QPointF(6, 17), QPointF(2, 10)};
    mask.setPolygon(lasso);
    check(mask.contains(4, 12) && !mask.contains(9, 16), "lasso polygon rasterizes to a bounded mask");
    check(mask.image().format() == QImage::Format_Grayscale8, "lasso retains 8-bit antialiased coverage");

    mask.selectAll();
    check(mask.bounds() == QRect(0, 0, 20, 20) && mask.coverageAt(19, 19) == 255,
          "selectAll covers the configured canvas bounds");
    mask.invert();
    check(mask.isEmpty(), "invert of select-all is empty");
    mask.setRect(QRect(4, 4, 3, 3));
    mask.invert();
    check(!mask.contains(5, 5) && mask.contains(0, 0) && mask.contains(19, 19),
          "invert complements within canvas bounds");
    mask.clear();
    check(mask.isEmpty() && !mask.contains(0, 0), "clear releases the sparse mask");
    mask.setRect(QRect(1, 1, 2, 2), vt::SelectionCombineMode::Subtract);
    check(mask.isEmpty(), "Subtract from empty remains empty");

    vt::ShortcutMap shortcuts;
    QLineEdit lineEdit;
    lineEdit.show(); lineEdit.setFocus(); app.processEvents();
    const bool lineFocused = vt::isTextInputWidget(QApplication::focusWidget());
    check(lineFocused, "text focus guard detects QLineEdit input");
    auto chord = [](int key, bool ctrl = false) {
        vt::KeyChord value; value.key = key; value.ctrl = ctrl; return value;
    };
    check(shortcuts.actionFor(chord(77), lineFocused, false, true).isEmpty(), "M is ignored in QLineEdit");
    check(shortcuts.actionFor(chord(76), lineFocused, false, true).isEmpty(), "L is ignored in QLineEdit");
    check(shortcuts.actionFor(chord(46), lineFocused, false, true).isEmpty(), "Delete is ignored in QLineEdit");
    check(shortcuts.actionFor(chord(65, true), lineFocused, false, true).isEmpty(), "Ctrl+A is ignored in QLineEdit");
    check(shortcuts.actionFor(chord(68, true), lineFocused, false, true).isEmpty(), "Ctrl+D is ignored in QLineEdit");
    QSpinBox spinBox;
    spinBox.show(); spinBox.setFocus(); app.processEvents();
    const bool spinFocused = vt::isTextInputWidget(QApplication::focusWidget());
    check(spinFocused && shortcuts.actionFor(chord(77), spinFocused, false, true).isEmpty(),
          "selection shortcut does not steal key input from QSpinBox");

    if (!failures) std::puts("OK: SelectionMask marquee/lasso/combine/invert/clear passed");
    return failures ? 1 : 0;
}
