// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "TimelineModel.h"

#include <QCoreApplication>
#include <cstdlib>
#include <iostream>

namespace {
void check(bool condition, const char* message) {
    if (!condition) { std::cerr << "FAIL: " << message << '\n'; std::exit(1); }
}
}

int main(int argc, char** argv) {
    QCoreApplication app(argc, argv);
    vt::TimelineModel timeline;
    const int trackA = timeline.addTrack(QStringLiteral("Ink"));
    const int trackB = timeline.addTrack(QStringLiteral("Color"));
    check(trackA > 0 && trackB > 0, "tracks receive stable IDs");
    check(timeline.tracks()[0].layerId == 0 && timeline.celIdAt(trackA, 0) > 0, "timeline track resolves a stable cel buffer identity");
    check(timeline.holdFrame() && timeline.frameCount() == 2, "F5 inserts a held exposure column");
    check(timeline.tracks()[0].cels[0].length == 2, "held cel extends through inserted frame");
    check(timeline.addBlankFrame() && timeline.frameCount() == 3, "blank frame insertion works");
    check(timeline.seek(0) && timeline.setInToPlayhead(), "In marker follows playhead");
    check(timeline.seek(2) && timeline.setOutToPlayhead(), "Out marker follows playhead");
    check(timeline.selectInOutRange() && timeline.selection().size() == 3, "In-Out range can be selected");
    check(timeline.selectFrameRange(0, 2, 2) && timeline.selection().size() == 3 && timeline.activeFrame() == 2,
          "exposure sheet selects a contiguous range and keeps the clicked frame as playhead");
    check(timeline.rippleDeleteSelection() && timeline.frameCount() == 1, "multi-track ripple removes selected columns");
    check(timeline.activeFrame() == 0, "ripple retains one editable playhead frame");
    check(!timeline.rippleDeleteSelection(), "ripple cannot delete the final frame");

    vt::TimelineModel playback;
    playback.addTrack(QStringLiteral("A"));
    playback.addBlankFrame(); playback.addBlankFrame();
    playback.seek(0); playback.setInToPlayhead();
    playback.seek(1); playback.setOutToPlayhead();
    playback.seek(0);
    check(playback.advancePlayback(false) && playback.activeFrame() == 1, "playback advances to Out");
    check(!playback.advancePlayback(false) && playback.activeFrame() == 1, "non-loop playback stops at Out");
    check(playback.advancePlayback(true) && playback.activeFrame() == 0, "loop playback wraps to In");
    check(playback.onionReferences(2, 2, false).size() == 2, "onion references cover previous and next frames");

    vt::TimelineModel celEdits;
    const int editTrack = celEdits.addTrack(QStringLiteral("Ink"), 7);
    celEdits.addBlankFrame();
    check(celEdits.addCel(editTrack, 1), "new drawing cel can be added to an empty exposure");
    const int sourceCel = celEdits.celIdAt(editTrack, 1);
    check(celEdits.duplicateCel(editTrack, 1) && celEdits.celIdAt(editTrack, 1) != sourceCel,
          "duplicating a cel creates a distinct exposure identity without inserting a frame");
    const int duplicateCel = celEdits.celIdAt(editTrack, 1);
    check(celEdits.undo() && celEdits.celIdAt(editTrack, 1) == sourceCel,
          "cel duplication participates in timeline undo");
    check(celEdits.redo() && celEdits.celIdAt(editTrack, 1) == duplicateCel,
          "cel duplication redo restores the same cel identity");
    celEdits.seek(1);
    celEdits.addBlankFrame();
    check(celEdits.extendCel(editTrack, 1) && celEdits.celIdAt(editTrack, 2) == celEdits.celIdAt(editTrack, 1),
          "cel exposure extends into the following blank frame");
    check(celEdits.shortenCel(editTrack, 1) && celEdits.celIdAt(editTrack, 2) == 0,
          "cel exposure can be shortened by one frame");
    check(celEdits.undo() && celEdits.celIdAt(editTrack, 2) == celEdits.celIdAt(editTrack, 1),
          "cel shortening participates in undo");
    check(celEdits.shortenCel(editTrack, 1), "fixture shortens the cel again to make a blank neighbor");
    celEdits.addBlankFrame();
    const int resizedId = celEdits.celIdAt(editTrack, 1);
    check(celEdits.addCel(editTrack, 2), "a following cel can be placed after a blank frame");
    const int followingCel = celEdits.celIdAt(editTrack, 2);
    check(celEdits.extendCel(editTrack, 1) && celEdits.celIdAt(editTrack, 3) == followingCel,
          "the direct Extend Cel action ripples a following cel");
    check(celEdits.undo() && celEdits.celIdAt(editTrack, 2) == followingCel,
          "direct Extend Cel ripple is undoable");
    check(celEdits.resizeCel(editTrack, resizedId, 1, 1, 2) && celEdits.celIdAt(editTrack, 2) == resizedId &&
          celEdits.celIdAt(editTrack, 3) == followingCel && celEdits.frameCount() == 4,
          "right-edge drag-resize ripples following cels and grows the timeline");
    check(celEdits.undo() && celEdits.celIdAt(editTrack, 2) == followingCel && celEdits.frameCount() == 3,
          "cel ripple resize is undone atomically");
    check(celEdits.deleteCel(editTrack, 2), "following cel can be removed for the left-edge test");

    vt::TimelineModel leftResize;
    const int leftTrack = leftResize.addTrack(QStringLiteral("Left edge"));
    leftResize.addBlankFrame();
    check(leftResize.addCel(leftTrack, 1), "left-edge fixture creates a second cel after a blank");
    const int leftCel = leftResize.celIdAt(leftTrack, 1);
    check(leftResize.deleteCel(leftTrack, 0), "left-edge fixture clears the previous cel");
    check(leftResize.resizeCel(leftTrack, leftCel, 1, 0, 2) && leftResize.celIdAt(leftTrack, 0) == leftCel,
          "left-edge drag-resize keeps the cel end fixed while moving it into blank frames");
    check(leftResize.undo() && leftResize.celIdAt(leftTrack, 1) == leftCel,
          "left-edge resize participates in undo");
    check(celEdits.deleteCel(editTrack, 1) && celEdits.celIdAt(editTrack, 1) == 0 &&
          celEdits.celIdAt(editTrack, 2) == 0, "deleting a cel removes its exposure span");

    vt::TimelineModel linked;
    const int linkedTrack = linked.addTrack(QStringLiteral("Cel track"), 27);
    const int originalCel = linked.celIdAt(linkedTrack, 0);
    check(linked.celBuffersForFrame(0).value(27) == originalCel, "frame exposure maps to its LayerStack layer ID");
    check(linked.duplicateFrame(), "frame duplication succeeds");
    const int linkedDuplicateCel = linked.celIdAt(linkedTrack, linked.activeFrame());
    check(linkedDuplicateCel > 0 && linkedDuplicateCel != originalCel, "duplicate gets independent cel buffer ID");
    check(linked.undo() && linked.frameCount() == 1, "timeline Undo removes duplicated frame");
    check(linked.redo() && linked.celIdAt(linkedTrack, linked.activeFrame()) == linkedDuplicateCel,
          "timeline Redo restores same cel identity for retained buffer");
    check(linked.setTrackName(linkedTrack, QStringLiteral("Renamed cel"))
          && linked.tracks().front().name == QStringLiteral("Renamed cel"), "renaming a layer track updates timeline label");
    check(linked.undo() && linked.tracks().front().name == QStringLiteral("Cel track"), "track rename participates in timeline undo");

    vt::TimelineModel groupShift;
    const int groupTrackA = groupShift.addTrack(QStringLiteral("Group child A"), 41);
    const int groupTrackB = groupShift.addTrack(QStringLiteral("Group child B"), 42);
    const int groupCelA = groupShift.celIdAt(groupTrackA, 0);
    const int groupCelB = groupShift.celIdAt(groupTrackB, 0);
    check(groupShift.shiftTracks({groupTrackA, groupTrackB}, 1) && groupShift.frameCount() == 2 &&
          groupShift.celIdAt(groupTrackA, 1) == groupCelA && groupShift.celIdAt(groupTrackB, 1) == groupCelB,
          "group shift moves every child track as one operation and grows the timeline");
    check(groupShift.undo() && groupShift.celIdAt(groupTrackA, 0) == groupCelA &&
          groupShift.celIdAt(groupTrackB, 0) == groupCelB, "group timeline shift is atomic under undo");
    check(groupShift.redo() && groupShift.celIdAt(groupTrackA, 1) == groupCelA &&
          groupShift.celIdAt(groupTrackB, 1) == groupCelB, "redo restores the same group exposure identities");
    check(!groupShift.shiftTracks({groupTrackA, groupTrackB}, -2) &&
          groupShift.celIdAt(groupTrackA, 1) == groupCelA, "out-of-bounds group shifts are rejected without partial edits");
    std::cout << "TimelineModel test passed\n";
    return 0;
}
