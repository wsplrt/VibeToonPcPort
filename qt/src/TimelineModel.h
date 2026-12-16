// SPDX-FileCopyrightText: 2026 hochykvasik and wsplrt
// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include <QString>
#include <QVector>

#include <set>
#include <vector>

namespace vt {

/** Compact UI-independent exposure sheet state; pixel payloads remain owned by TileSurface. */
class TimelineModel {
public:
    struct Cel { int id = 0; int start = 0; int length = 1; };
    struct Track { int id = 0; QString name; std::vector<Cel> cels; };

    int frameCount() const { return m_frameCount; }
    int activeFrame() const { return m_activeFrame; }
    int inFrame() const { return m_inFrame; }
    int outFrame() const { return m_outFrame; }
    const std::set<int>& selection() const { return m_selection; }
    const std::vector<Track>& tracks() const { return m_tracks; }

    int addTrack(const QString& name);
    bool removeTrack(int trackId);
    bool addCel(int trackId, int frame = -1);
    bool seek(int frame, bool extendSelection = false);
    bool setInToPlayhead();
    bool setOutToPlayhead();
    bool selectInOutRange();
    bool addBlankFrame();
    /** F5: insert a column after the playhead and extend exposures crossing it. */
    bool holdFrame();
    /** Delete selected frame columns on every track as one multi-track ripple. */
    bool rippleDeleteSelection();
    /** Move playhead one frame inside [In,Out]; wrap only when loop is true. */
    bool advancePlayback(bool loop);
    QVector<int> onionReferences(int before, int after, bool keyframesOnly) const;

private:
    int m_frameCount = 1;
    int m_activeFrame = 0;
    int m_inFrame = 0;
    int m_outFrame = 0;
    int m_nextTrackId = 1;
    int m_nextCelId = 1;
    int m_selectionAnchor = 0;
    std::set<int> m_selection{0};
    std::vector<Track> m_tracks;
    bool insertColumnAfterPlayhead(bool holdExposures);
};

} // namespace vt
