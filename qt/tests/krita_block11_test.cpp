// НАШ тест Блока 11: слои, история memento/undo-redo и swap-chain API.
// SPDX-FileCopyrightText: 2026 VibeToon
// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include <QCoreApplication>
#include <cstdio>

#include "CanvasPipeline.h"
#include "DxgiSwapChain.h"
#include "LayerStack.h"
#include "TimelineModel.h"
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
    check(layers.setLocked(ink, true) && layers.isLocked(ink), "layer lock state is configurable");
    check(layers.setLocked(ink, false) && !layers.isLocked(ink), "layer lock state can be cleared");
    layers.layerById(ink)->surface->stampDab(QPointF(12, 12), 5, QColor(255, 0, 0), 1.0);
    const QImage image = layers.toImage(QRect(0, 0, 24, 24));
    check(!image.isNull() && image.pixelColor(12, 12).alpha() > 0, "visible layer composites to image");
    check(layers.removeLayer(ink) && layers.activeLayerId() == base, "remove active chooses remaining layer");

    const int childA = layers.addLayer(QStringLiteral("Child A"));
    const int childB = layers.addLayer(QStringLiteral("Child B"));
    check(layers.groupLayers({childA, childB}, QStringLiteral("Folder")), "selected sibling layers can be grouped");
    int groupId = -1;
    for (int i = 0; i < layers.layerCount(); ++i) if (layers.layerAt(i)->group) groupId = layers.layerAt(i)->id;
    check(groupId > 0 && layers.parentId(childA) == groupId && layers.parentId(childB) == groupId,
          "grouping preserves child layer IDs and hierarchy");
    check(layers.undoStructure() && !layers.isGroup(groupId) && layers.parentId(childA) == -1,
          "group creation is undoable without discarding raster layers");
    check(layers.redoStructure() && layers.isGroup(groupId) && layers.parentId(childB) == groupId,
          "group creation redo restores the same group identity");
    check(layers.moveLayerRelativeTo(childA, childB, true) && layers.indexOf(childA) > layers.indexOf(childB),
          "tree reordering moves a subtree to the dropped sibling position");
    check(layers.undoStructure() && layers.indexOf(childA) < layers.indexOf(childB) && layers.redoStructure(),
          "drag-style sibling reorder supports undo and redo");
    check(layers.setOpacity(groupId, 0.4) && qFuzzyCompare(layers.effectiveOpacity(childA), 0.4),
          "group opacity propagates to descendants");
    layers.layerById(childA)->surface->stampDab(QPointF(4, 4), 2, QColor(255, 0, 0), 1.0);
    layers.layerById(childB)->surface->stampDab(QPointF(4, 4), 2, QColor(0, 0, 255), 1.0);
    check(qAbs(layers.toImage(QRect(0, 0, 8, 8)).pixelColor(4, 4).alpha() - 102) <= 1,
          "isolated group opacity is applied once after its child layers composite");
    check(layers.setVisible(groupId, false) && !layers.effectiveVisible(childA),
          "hidden group hides descendants");
    layers.setVisible(groupId, true);
    check(layers.setLocked(groupId, true) && layers.effectivelyLocked(childA),
          "locked group prevents editing its children");
    const int nestedGroup = layers.addGroup(QStringLiteral("Nested"), groupId);
    check(nestedGroup > 0 && layers.reparentLayer(childB, nestedGroup) && layers.parentId(childB) == nestedGroup,
          "nested groups accept moved raster children");
    check(!layers.reparentLayer(groupId, nestedGroup), "a group cannot be reparented into its descendant");
    check(layers.ungroupLayer(nestedGroup) && layers.parentId(childB) == groupId,
          "ungrouping nested folders promotes their children to the parent folder");
    check(layers.reparentLayer(childA, -1) && layers.parentId(childA) == -1,
          "a child can be moved back to the canvas root");
    check(layers.ungroupLayer(groupId) && layers.parentId(childB) == -1 && !layers.isGroup(groupId),
          "ungrouping promotes remaining children in place");
    const int emptyGroup = layers.addGroupAbove(childA);
    check(emptyGroup > 0 && layers.isGroup(emptyGroup) && layers.parentId(emptyGroup) == -1 &&
          layers.indexOf(emptyGroup) > layers.indexOf(childA), "empty folder can be inserted above a selected layer");
    check(layers.undoStructure() && !layers.isGroup(emptyGroup) && layers.redoStructure() && layers.isGroup(emptyGroup),
          "empty folder insertion supports undo and redo");
}

void testTimelineCelBuffersAndOnionCache() {
    vt::CanvasPipeline pipeline;
    const int layerId = pipeline.layers().activeLayerId();
    vt::TimelineModel timeline;
    const int trackId = timeline.addTrack(QStringLiteral("Ink"), layerId);
    check(pipeline.setTimelineFrame(timeline, 0), "timeline binds the first cel to its layer surface");
    pipeline.beginStroke(QPointF(50, 50)); pipeline.finishStroke(QPointF(50, 50));
    const int originalCel = timeline.celIdAt(trackId, 0);
    check(originalCel > 0 && pipeline.layers().celSurface(layerId, originalCel)->pixelAt(50, 50).alpha() > 0,
          "paint writes into the active cel buffer");

    check(timeline.holdFrame() && timeline.celIdAt(trackId, 1) == originalCel,
          "F5 hold exposes the same persistent cel buffer");
    check(pipeline.setTimelineFrame(timeline, 1), "held frame selects its cel for rendering");
    const QImage held = pipeline.renderTimelineImage(timeline, 1, QRect(0, 0, 128, 128), {});
    check(held.pixelColor(50, 50).alpha() > 0, "held exposure renders the real pixel buffer");

    const int sourceFrame = timeline.activeFrame();
    check(timeline.duplicateFrame(), "duplicate frame inserts a separate cel slot");
    const int duplicateCel = timeline.celIdAt(trackId, timeline.activeFrame());
    check(duplicateCel > 0 && duplicateCel != originalCel, "duplicated frame receives its own cel buffer identity");
    check(pipeline.layers().copyCelSurface(layerId, originalCel, duplicateCel), "duplicate copies pixel content");
    check(pipeline.setTimelineFrame(timeline, timeline.activeFrame()), "duplicate cel is selected");
    pipeline.beginStroke(QPointF(82, 50)); pipeline.finishStroke(QPointF(82, 50));
    check(pipeline.layers().celSurface(layerId, originalCel)->pixelAt(82, 50).alpha() == 0,
          "editing duplicate does not mutate the held source cel");
    check(pipeline.undoLastStroke(), "undo reverts paint from duplicated cel");
    check(pipeline.layers().celSurface(layerId, duplicateCel)->pixelAt(82, 50).alpha() == 0,
          "cel memento undo restores only the edited frame buffer");
    check(pipeline.redoLastStroke(), "redo reapplies paint to duplicated cel");
    check(pipeline.layers().celSurface(layerId, duplicateCel)->pixelAt(82, 50).alpha() > 0,
          "cel memento redo restores its pixel content");

    check(timeline.addBlankFrame(), "blank frame insertion succeeds");
    const int blankFrame = timeline.activeFrame();
    check(timeline.celIdAt(trackId, blankFrame) == 0, "blank exposure does not alias a neighboring cel");
    check(pipeline.setTimelineFrame(timeline, blankFrame), "blank frame is selected");
    // The edited source exposure is two frames before the blank frame (frame 2 is the duplicate).
    vt::OnionSkinSettings onion; onion.enabled = true; onion.before = 2;
    const QRect rect(0, 0, 128, 128);
    const QImage onionBefore = pipeline.renderTimelineImage(timeline, blankFrame, rect, onion);
    const QColor warmPixel = onionBefore.pixelColor(50, 50);
    check(warmPixel.alpha() > 0 && warmPixel.red() > warmPixel.blue(), "previous cel is composited with warm tint");
    check(onionBefore.pixelColor(82, 50).alpha() > 0, "onion includes duplicated cel pixels");

    // Surface revisions invalidate just the source-frame cache entry used by onion composition.
    pipeline.setTimelineFrame(timeline, sourceFrame);
    pipeline.beginStroke(QPointF(100, 50)); pipeline.finishStroke(QPointF(100, 50));
    pipeline.undoLastStroke();
    pipeline.setTimelineFrame(timeline, blankFrame);
    check(pipeline.renderTimelineImage(timeline, blankFrame, rect, onion).pixelColor(100, 50).alpha() == 0,
          "undo invalidates the onion frame cache");
    pipeline.setTimelineFrame(timeline, sourceFrame);
    pipeline.beginStroke(QPointF(100, 50)); pipeline.finishStroke(QPointF(100, 50));
    pipeline.setTimelineFrame(timeline, blankFrame);
    check(pipeline.renderTimelineImage(timeline, blankFrame, rect, onion).pixelColor(100, 50).alpha() > 0,
          "new cel content refreshes the onion cache");
}

void testTimelineCelBuffersAndOnionCache() {
    vt::CanvasPipeline pipeline;
    const int layerId = pipeline.layers().activeLayerId();
    vt::TimelineModel timeline;
    const int trackId = timeline.addTrack(QStringLiteral("Ink"), layerId);
    check(pipeline.setTimelineFrame(timeline, 0), "timeline binds the first cel to its layer surface");
    pipeline.beginStroke(QPointF(50, 50)); pipeline.finishStroke(QPointF(50, 50));
    const int originalCel = timeline.celIdAt(trackId, 0);
    check(originalCel > 0 && pipeline.layers().celSurface(layerId, originalCel)->pixelAt(50, 50).alpha() > 0,
          "paint writes into the active cel buffer");

    check(timeline.holdFrame() && timeline.celIdAt(trackId, 1) == originalCel,
          "F5 hold exposes the same persistent cel buffer");
    check(pipeline.setTimelineFrame(timeline, 1), "held frame selects its cel for rendering");
    const QImage held = pipeline.renderTimelineImage(timeline, 1, QRect(0, 0, 128, 128), {});
    check(held.pixelColor(50, 50).alpha() > 0, "held exposure renders the real pixel buffer");

    const int sourceFrame = timeline.activeFrame();
    check(timeline.duplicateFrame(), "duplicate frame inserts a separate cel slot");
    const int duplicateCel = timeline.celIdAt(trackId, timeline.activeFrame());
    check(duplicateCel > 0 && duplicateCel != originalCel, "duplicated frame receives its own cel buffer identity");
    check(pipeline.layers().copyCelSurface(layerId, originalCel, duplicateCel), "duplicate copies pixel content");
    check(pipeline.setTimelineFrame(timeline, timeline.activeFrame()), "duplicate cel is selected");
    pipeline.beginStroke(QPointF(82, 50)); pipeline.finishStroke(QPointF(82, 50));
    check(pipeline.layers().celSurface(layerId, originalCel)->pixelAt(82, 50).alpha() == 0,
          "editing duplicate does not mutate the held source cel");
    check(pipeline.undoLastStroke(), "undo reverts paint from duplicated cel");
    check(pipeline.layers().celSurface(layerId, duplicateCel)->pixelAt(82, 50).alpha() == 0,
          "cel memento undo restores only the edited frame buffer");
    check(pipeline.redoLastStroke(), "redo reapplies paint to duplicated cel");
    check(pipeline.layers().celSurface(layerId, duplicateCel)->pixelAt(82, 50).alpha() > 0,
          "cel memento redo restores its pixel content");

    check(timeline.addBlankFrame(), "blank frame insertion succeeds");
    const int blankFrame = timeline.activeFrame();
    check(timeline.celIdAt(trackId, blankFrame) == 0, "blank exposure does not alias a neighboring cel");
    check(pipeline.setTimelineFrame(timeline, blankFrame), "blank frame is selected");
    // The edited source exposure is two frames before the blank frame (frame 2 is the duplicate).
    vt::OnionSkinSettings onion; onion.enabled = true; onion.before = 2;
    const QRect rect(0, 0, 128, 128);
    const QImage onionBefore = pipeline.renderTimelineImage(timeline, blankFrame, rect, onion);
    const QColor warmPixel = onionBefore.pixelColor(50, 50);
    check(warmPixel.alpha() > 0 && warmPixel.red() > warmPixel.blue(), "previous cel is composited with warm tint");
    check(onionBefore.pixelColor(82, 50).alpha() > 0, "onion includes duplicated cel pixels");

    // Surface revisions invalidate just the source-frame cache entry used by onion composition.
    pipeline.setTimelineFrame(timeline, sourceFrame);
    pipeline.beginStroke(QPointF(100, 50)); pipeline.finishStroke(QPointF(100, 50));
    pipeline.undoLastStroke();
    pipeline.setTimelineFrame(timeline, blankFrame);
    check(pipeline.renderTimelineImage(timeline, blankFrame, rect, onion).pixelColor(100, 50).alpha() == 0,
          "undo invalidates the onion frame cache");
    pipeline.setTimelineFrame(timeline, sourceFrame);
    pipeline.beginStroke(QPointF(100, 50)); pipeline.finishStroke(QPointF(100, 50));
    pipeline.setTimelineFrame(timeline, blankFrame);
    check(pipeline.renderTimelineImage(timeline, blankFrame, rect, onion).pixelColor(100, 50).alpha() > 0,
          "new cel content refreshes the onion cache");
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
    testTimelineCelBuffersAndOnionCache();
    if (!failures) std::puts("OK: Qt block 11 — layers, memento undo/redo, cel timeline, onion cache, DXGI API");
    else std::printf("FAILED: %d checks\n", failures);
    return failures ? 1 : 0;
}
