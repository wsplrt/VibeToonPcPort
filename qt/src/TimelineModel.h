// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <QHash>
#include <QJsonObject>
#include <QString>
#include <QVector>

#include <set>
#include <vector>

namespace vt {

struct OnionSkinSettings {
    bool enabled = false;
    int before = 1;
    int after = 1;
    float opacity = 0.38f;
    float falloff = 0.5f;
    quint32 previousTint = 0xE0563C;
    quint32 nextTint = 0x3E8ED8;
    bool keyframesOnly = false;
};

/** UI-independent exposure sheet state. celId addresses a persistent pixel buffer in LayerStack. */
class TimelineModel {
public:
    struct Cel { int id = 0; int start = 0; int length = 1; bool keyframe = true; };
    struct Track { int id = 0; int layerId = 0; QString name; std::vector<Cel> cels; };

    int frameCount() const { return m_frameCount; }
    int activeFrame() const { return m_activeFrame; }
    int inFrame() const { return m_inFrame; }
    int outFrame() const { return m_outFrame; }
    const std::set<int>& selection() const { return m_selection; }
    const std::vector<Track>& tracks() const { return m_tracks; }

    int addTrack(const QString& name, int layerId = 0, bool undoable = true);
    bool setTrackName(int trackId, const QString& name);
    bool removeTrack(int trackId, bool undoable = true);
    bool addCel(int trackId, int frame = -1);
    bool duplicateCel(int trackId, int frame = -1);
    bool deleteCel(int trackId, int frame = -1);
    bool extendCel(int trackId, int frame = -1);
    bool shortenCel(int trackId, int frame = -1);
    bool resizeCel(int trackId, int celId, int originalStart, int start, int length);
    bool shiftTracks(const QVector<int>& trackIds, int delta);
    bool ensureExposure(int trackId, int frame = -1);
    int celIdAt(int trackId, int frame) const;
    QHash<int, int> celBuffersForFrame(int frame) const;
    bool seek(int frame, bool extendSelection = false);
    bool selectFrameRange(int first, int last, int activeFrame = -1);
    bool setInToPlayhead();
    bool setOutToPlayhead();
    bool selectInOutRange();
    bool addBlankFrame();
    bool holdFrame();
    bool duplicateFrame();
    bool rippleDeleteSelection();
    bool advancePlayback(bool loop);
    QVector<int> onionReferences(int before, int after, bool keyframesOnly) const;
    bool undo();
    bool redo();
    bool canUndo() const { return !m_undo.empty(); }
    bool canRedo() const { return !m_redo.empty(); }
    void clearHistory() { m_undo.clear(); m_redo.clear(); }
    QJsonObject toJson() const;
    bool fromJson(const QJsonObject& json);

private:
    struct State {
        int frameCount = 1, activeFrame = 0, inFrame = 0, outFrame = 0, anchor = 0;
        std::set<int> selection{0};
        std::vector<Track> tracks;
    };
    int m_frameCount = 1;
    int m_activeFrame = 0;
    int m_inFrame = 0;
    int m_outFrame = 0;
    int m_nextTrackId = 1;
    int m_nextCelId = 1;
    int m_selectionAnchor = 0;
    std::set<int> m_selection{0};
    std::vector<Track> m_tracks;
    std::vector<State> m_undo, m_redo;

    State snapshot() const;
    void restore(State state);
    void recordUndo();
    bool insertColumnAfterPlayhead(bool holdExposures, bool saveHistory = true);
};

} // namespace vt
