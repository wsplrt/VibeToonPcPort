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
    check(timeline.holdFrame() && timeline.frameCount() == 2, "F5 inserts a held exposure column");
    check(timeline.tracks()[0].cels[0].length == 2, "held cel extends through inserted frame");
    check(timeline.addBlankFrame() && timeline.frameCount() == 3, "blank frame insertion works");
    check(timeline.seek(0) && timeline.setInToPlayhead(), "In marker follows playhead");
    check(timeline.seek(2) && timeline.setOutToPlayhead(), "Out marker follows playhead");
    check(timeline.selectInOutRange() && timeline.selection().size() == 3, "In-Out range can be selected");
    check(timeline.rippleDeleteSelection() && timeline.frameCount() == 1, "multi-track ripple removes selected columns");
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
    std::cout << "TimelineModel test passed\n";
    return 0;
}
