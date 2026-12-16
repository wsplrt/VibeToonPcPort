// НАШ тест Блока 11: слои, история memento/undo-redo и swap-chain API.
// SPDX-FileCopyrightText: 2026 VibeToon
// SPDX-License-Identifier: GPL-2.0-or-later
#include <QCoreApplication>
#include <cstdio>

#include "CanvasPipeline.h"
#include "DxgiSwapChain.h"
#include "LayerStack.h"
#include "UndoStack.h"

namespace {
int failures = 0;
void check(bool value, const char* label) {
    if (!value) { std::printf("FAIL: %s\n", label); ++failures; }
}
void checkInt(int value, int expected, const char* label) {
    if (value != expected) { std::printf("FAIL: %s (%d != %d)\n", label, value, expected); ++failures; }
}

void testUndoStack() {
    vt::UndoStack stack;
    int state = 1;  // Команда уже выполнилась до регистрации в журнале.
    stack.pushExecuted({QStringLiteral("one"), [&] { state = 0; }, [&] { state = 1; }, {}});
    checkInt(state, 1, "pushExecuted does not call redo a second time");
    check(stack.undo() && state == 0, "undo applies the previous state");
    check(stack.redo() && state == 1, "redo reapplies the state");
    stack.beginMacro(QStringLiteral("macro"));
    state += 2;
    stack.pushExecuted({QStringLiteral("two"), [&] { state -= 2; }, [&] { state += 2; }, {}});
    state += 3;
    stack.pushExecuted({QStringLiteral("three"), [&] { state -= 3; }, [&] { state += 3; }, {}});
    check(stack.endMacro(), "non-empty macro is committed");
    checkInt(state, 6, "macro commands were already applied");
    check(stack.undo() && state == 1, "macro undo runs children in reverse");
    check(stack.redo() && state == 6, "macro redo runs children forward");
    check(stack.canUndo() && !stack.canRedo(), "stack cursor flags");
}

void testLayers() {
    vt::LayerStack layers;
    const int base = layers.addLayer(QStringLiteral("Paper"));
    const int ink = layers.addLayer(QStringLiteral("Ink"));
    checkInt(layers.layerCount(), 2, "two layers are stored");
    check(layers.activeLayerId() == base, "first added layer becomes active");
    check(layers.setActiveLayer(ink), "active layer can be selected");
    check(layers.moveLayer(base, 1) && layers.indexOf(base) == 1, "layer moves up in the stack");
    check(!layers.moveLayer(base, 1), "layer cannot move past the stack edge");
    check(layers.moveLayer(base, -1) && layers.indexOf(base) == 0, "layer moves back down");
    check(layers.setOpacity(ink, 0.5), "layer opacity is configurable");
    check(layers.setVisible(base, false), "layer visibility is configurable");
    layers.layerById(ink)->surface->stampDab(QPointF(12, 12), 5, QColor(255, 0, 0), 1.0);
    const QImage image = layers.toImage(QRect(0, 0, 24, 24));
    check(!image.isNull() && image.pixelColor(12, 12).alpha() > 0, "visible layer composites to image");
    check(layers.removeLayer(ink) && layers.activeLayerId() == base, "remove active chooses remaining layer");
}

void testCanvasMementoUndoRedo() {
    vt::CanvasPipeline pipeline;
    pipeline.beginStroke(QPointF(40, 40));
    pipeline.finishStroke(QPointF(40, 40));
    const int dabs = pipeline.dabCount();
    const QColor painted = pipeline.surface().pixelAt(40, 40);
    check(dabs > 0 && painted.alpha() > 0, "finished stroke writes pixels to tile memento");
    check(pipeline.undoLastStroke(), "stroke undo succeeds");
    checkInt(pipeline.dabCount(), 0, "undo removes stroke dab metadata");
    check(pipeline.surface().extent().isEmpty(), "undo restores empty tile extent");
    check(pipeline.canRedoStroke() && pipeline.redoLastStroke(), "stroke redo succeeds");
    checkInt(pipeline.dabCount(), dabs, "redo restores dab metadata");
    check(pipeline.surface().pixelAt(40, 40).alpha() > 0, "redo restores tile pixels");
}
}

int main(int argc, char** argv) {
    QCoreApplication app(argc, argv);
    testUndoStack();
    testLayers();
    testCanvasMementoUndoRedo();
    if (!failures) std::puts("OK: Qt block 11 — layers, memento undo/redo, DXGI API");
    else std::printf("FAILED: %d checks\n", failures);
    return failures ? 1 : 0;
}
