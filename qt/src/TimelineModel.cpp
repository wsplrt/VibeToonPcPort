// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "TimelineModel.h"

#include <algorithm>

#include <QJsonArray>
#include <QJsonObject>
#include <QSet>

namespace vt {

TimelineModel::State TimelineModel::snapshot() const {
    return {m_frameCount, m_activeFrame, m_inFrame, m_outFrame, m_selectionAnchor, m_selection, m_tracks};
}

void TimelineModel::restore(State state) {
    m_frameCount = state.frameCount;
    m_activeFrame = state.activeFrame;
    m_inFrame = state.inFrame;
    m_outFrame = state.outFrame;
    m_selectionAnchor = state.anchor;
    m_selection = std::move(state.selection);
    m_tracks = std::move(state.tracks);
}

void TimelineModel::recordUndo() {
    m_undo.push_back(snapshot());
    m_redo.clear();
}

bool TimelineModel::undo() {
    if (!canUndo()) return false;
    m_redo.push_back(snapshot());
    State state = std::move(m_undo.back());
    m_undo.pop_back();
    restore(std::move(state));
    return true;
}

bool TimelineModel::redo() {
    if (!canRedo()) return false;
    m_undo.push_back(snapshot());
    State state = std::move(m_redo.back());
    m_redo.pop_back();
    restore(std::move(state));
    return true;
}

int TimelineModel::addTrack(const QString& name, int layerId, bool undoable) {
    if (undoable) recordUndo();
    else clearHistory();
    Track track;
    track.id = m_nextTrackId++;
    track.layerId = layerId;
    track.name = name.isEmpty() ? QStringLiteral("Дорожка %1").arg(track.id) : name;
    const int celId = m_nextCelId++;
    track.cels.push_back({celId, m_activeFrame, 1});
    m_tracks.push_back(std::move(track));
    return m_tracks.back().id;
}

bool TimelineModel::setTrackName(int trackId, const QString& name) {
    const auto it = std::find_if(m_tracks.begin(), m_tracks.end(), [trackId](const Track& track) {
        return track.id == trackId;
    });
    const QString normalized = name.trimmed();
    if (it == m_tracks.end() || normalized.isEmpty() || it->name == normalized) return false;
    recordUndo();
    it->name = normalized;
    return true;
}

bool TimelineModel::removeTrack(int trackId, bool undoable) {
    const auto it = std::find_if(m_tracks.begin(), m_tracks.end(), [trackId](const Track& track) {
        return track.id == trackId;
    });
    if (it == m_tracks.end()) return false;
    if (undoable) recordUndo();
    else clearHistory();
    m_tracks.erase(m_tracks.begin() + std::distance(m_tracks.begin(), it));
    return true;
}

bool TimelineModel::addCel(int trackId, int frame) {
    auto it = std::find_if(m_tracks.begin(), m_tracks.end(), [trackId](const Track& track) {
        return track.id == trackId;
    });
    if (it == m_tracks.end()) return false;
    const int at = frame < 0 ? m_activeFrame : frame;
    if (at < 0 || at >= m_frameCount || celIdAt(trackId, at) != 0) return false;
    recordUndo();
    const int id = m_nextCelId++;
    it->cels.push_back({id, at, 1});
    std::sort(it->cels.begin(), it->cels.end(), [](const Cel& a, const Cel& b) { return a.start < b.start; });
    return true;
}

bool TimelineModel::duplicateCel(int trackId, int frame) {
    auto track = std::find_if(m_tracks.begin(), m_tracks.end(), [trackId](const Track& candidate) {
        return candidate.id == trackId;
    });
    const int at = frame < 0 ? m_activeFrame : frame;
    if (track == m_tracks.end() || at < 0 || at >= m_frameCount) return false;
    auto cel = std::find_if(track->cels.begin(), track->cels.end(), [at](const Cel& candidate) {
        return at >= candidate.start && at < candidate.start + candidate.length;
    });
    if (cel == track->cels.end()) return false;
    const int oldEnd = cel->start + cel->length;
    recordUndo();
    if (cel->start == at) track->cels.erase(cel);
    else cel->length = at - cel->start;
    const int id = m_nextCelId++;
    track->cels.push_back({id, at, oldEnd - at, true});
    std::sort(track->cels.begin(), track->cels.end(), [](const Cel& a, const Cel& b) { return a.start < b.start; });
    return true;
}

bool TimelineModel::deleteCel(int trackId, int frame) {
    auto track = std::find_if(m_tracks.begin(), m_tracks.end(), [trackId](const Track& candidate) {
        return candidate.id == trackId;
    });
    const int at = frame < 0 ? m_activeFrame : frame;
    if (track == m_tracks.end() || at < 0 || at >= m_frameCount) return false;
    auto cel = std::find_if(track->cels.begin(), track->cels.end(), [at](const Cel& candidate) {
        return at >= candidate.start && at < candidate.start + candidate.length;
    });
    if (cel == track->cels.end()) return false;
    recordUndo();
    track->cels.erase(cel);
    return true;
}

bool TimelineModel::extendCel(int trackId, int frame) {
    auto track = std::find_if(m_tracks.begin(), m_tracks.end(), [trackId](const Track& candidate) {
        return candidate.id == trackId;
    });
    const int at = frame < 0 ? m_activeFrame : frame;
    if (track == m_tracks.end() || at < 0 || at >= m_frameCount) return false;
    const auto cel = std::find_if(track->cels.begin(), track->cels.end(), [at](const Cel& candidate) {
        return at >= candidate.start && at < candidate.start + candidate.length;
    });
    return cel != track->cels.end() && resizeCel(trackId, cel->id, cel->start, cel->start, cel->length + 1);
}

bool TimelineModel::shortenCel(int trackId, int frame) {
    auto track = std::find_if(m_tracks.begin(), m_tracks.end(), [trackId](const Track& candidate) {
        return candidate.id == trackId;
    });
    const int at = frame < 0 ? m_activeFrame : frame;
    if (track == m_tracks.end() || at < 0 || at >= m_frameCount) return false;
    const auto cel = std::find_if(track->cels.begin(), track->cels.end(), [at](const Cel& candidate) {
        return at >= candidate.start && at < candidate.start + candidate.length;
    });
    return cel != track->cels.end() && cel->length > 1 &&
           resizeCel(trackId, cel->id, cel->start, cel->start, cel->length - 1);
}

bool TimelineModel::resizeCel(int trackId, int celId, int originalStart, int start, int length) {
    auto track = std::find_if(m_tracks.begin(), m_tracks.end(), [trackId](const Track& candidate) {
        return candidate.id == trackId;
    });
    if (track == m_tracks.end() || start < 0 || length < 1) return false;
    auto cel = std::find_if(track->cels.begin(), track->cels.end(), [celId, originalStart](const Cel& candidate) {
        return candidate.id == celId && candidate.start == originalStart;
    });
    if (cel == track->cels.end()) return false;
    const int oldEnd = cel->start + cel->length;
    if (cel->start == start) {
        const int delta = length - cel->length;
        if (delta == 0 || start + length > 300) return false;
        // Right-edge resizing mirrors Compose's exposure ripple: move later cels on this
        // track together, appending timeline columns if the moved content needs them.
        int requiredFrames = std::max(m_frameCount, start + length);
        for (const Cel& other : track->cels) {
            if (&other != &*cel && other.start >= oldEnd)
                requiredFrames = std::max(requiredFrames, other.start + delta + other.length);
        }
        if (requiredFrames > 300) return false;
        recordUndo();
        for (Cel& other : track->cels) {
            if (&other != &*cel && other.start >= oldEnd) other.start += delta;
        }
        cel->length = length;
        m_frameCount = requiredFrames;
        // Compose trims only empty trailing frames after a ripple resize.
        int usedEnd = 1;
        for (const Track& candidateTrack : m_tracks) {
            for (const Cel& candidate : candidateTrack.cels)
                usedEnd = std::max(usedEnd, candidate.start + candidate.length);
        }
        m_frameCount = usedEnd;
        for (auto it = m_selection.begin(); it != m_selection.end();) {
            if (*it >= m_frameCount) it = m_selection.erase(it);
            else ++it;
        }
        m_activeFrame = std::clamp(m_activeFrame, 0, m_frameCount - 1);
        m_selectionAnchor = std::clamp(m_selectionAnchor, 0, m_frameCount - 1);
        if (m_selection.empty()) m_selection.insert(m_activeFrame);
        m_inFrame = std::clamp(m_inFrame, 0, m_frameCount - 1);
        m_outFrame = std::clamp(m_outFrame, 0, m_frameCount - 1);
    } else {
        // Left-edge dragging keeps the right edge fixed. It may only cover blank frames;
        // the UI clamps to the previous cel boundary just like Compose does.
        if (start + length != oldEnd || oldEnd > m_frameCount) return false;
        const int end = start + length;
        for (const Cel& other : track->cels) {
            if (&other != &*cel && start < other.start + other.length && other.start < end) return false;
        }
        if (cel->start == start) return false;
        recordUndo();
        cel->start = start;
        cel->length = length;
    }
    std::sort(track->cels.begin(), track->cels.end(), [](const Cel& a, const Cel& b) { return a.start < b.start; });
    return true;
}

bool TimelineModel::shiftTracks(const QVector<int>& trackIds, int delta) {
    if (delta == 0 || trackIds.isEmpty()) return false;
    QSet<int> moving;
    for (int id : trackIds) {
        if (id <= 0) continue;
        const auto track = std::find_if(m_tracks.begin(), m_tracks.end(), [id](const Track& candidate) { return candidate.id == id; });
        if (track != m_tracks.end()) moving.insert(id);
    }
    if (moving.isEmpty()) return false;
    bool hasCels = false;
    for (const Track& track : m_tracks) {
        if (!moving.contains(track.id)) continue;
        for (const Cel& cel : track.cels) {
            hasCels = true;
            const int newStart = cel.start + delta;
            if (newStart < 0 || newStart + cel.length > 300) return false;
        }
    }
    if (!hasCels) return false;
    recordUndo();
    for (Track& track : m_tracks) {
        if (!moving.contains(track.id)) continue;
        for (Cel& cel : track.cels) cel.start += delta;
        std::sort(track.cels.begin(), track.cels.end(), [](const Cel& a, const Cel& b) { return a.start < b.start; });
    }
    int lastUsedFrame = 1;
    for (const Track& track : m_tracks)
        for (const Cel& cel : track.cels) lastUsedFrame = std::max(lastUsedFrame, cel.start + cel.length);
    m_frameCount = lastUsedFrame;
    m_inFrame = std::clamp(m_inFrame, 0, m_frameCount - 1);
    m_outFrame = std::clamp(m_outFrame, 0, m_frameCount - 1);
    m_activeFrame = std::clamp(m_activeFrame, 0, m_frameCount - 1);
    m_selectionAnchor = std::clamp(m_selectionAnchor, 0, m_frameCount - 1);
    for (auto it = m_selection.begin(); it != m_selection.end();) {
        if (*it >= m_frameCount) it = m_selection.erase(it); else ++it;
    }
    if (m_selection.empty()) m_selection.insert(m_activeFrame);
    return true;
}

bool TimelineModel::ensureExposure(int trackId, int frame) {
    const int at = frame < 0 ? m_activeFrame : frame;
    if (celIdAt(trackId, at) != 0) return false;
    return addCel(trackId, at);
}

int TimelineModel::celIdAt(int trackId, int frame) const {
    const auto track = std::find_if(m_tracks.begin(), m_tracks.end(), [trackId](const Track& candidate) {
        return candidate.id == trackId;
    });
    if (track == m_tracks.end() || frame < 0 || frame >= m_frameCount) return 0;
    const auto cel = std::find_if(track->cels.begin(), track->cels.end(), [frame](const Cel& candidate) {
        return frame >= candidate.start && frame < candidate.start + candidate.length;
    });
    return cel == track->cels.end() ? 0 : cel->id;
}

QHash<int, int> TimelineModel::celBuffersForFrame(int frame) const {
    QHash<int, int> result;
    for (const Track& track : m_tracks) {
        if (track.layerId > 0) result.insert(track.layerId, celIdAt(track.id, frame));
    }
    return result;
}

bool TimelineModel::seek(int frame, bool extendSelection) {
    if (frame < 0 || frame >= m_frameCount || (frame == m_activeFrame && !extendSelection)) return false;
    m_activeFrame = frame;
    if (extendSelection) {
        const int first = std::min(m_selectionAnchor, frame);
        const int last = std::max(m_selectionAnchor, frame);
        m_selection.clear();
        for (int i = first; i <= last; ++i) m_selection.insert(i);
    } else {
        m_selectionAnchor = frame;
        m_selection = {frame};
    }
    return true;
}

bool TimelineModel::selectFrameRange(int first, int last, int activeFrame) {
    if (first < 0 || last < first || last >= m_frameCount) return false;
    if (activeFrame < first || activeFrame > last) activeFrame = first;
    m_activeFrame = activeFrame;
    m_selectionAnchor = first;
    m_selection.clear();
    for (int frame = first; frame <= last; ++frame) m_selection.insert(frame);
    return true;
}

bool TimelineModel::setInToPlayhead() { m_inFrame = m_activeFrame; return true; }
bool TimelineModel::setOutToPlayhead() { m_outFrame = m_activeFrame; return true; }

bool TimelineModel::selectInOutRange() {
    if (m_inFrame > m_outFrame) return false;
    m_selection.clear();
    for (int frame = m_inFrame; frame <= m_outFrame; ++frame) m_selection.insert(frame);
    m_selectionAnchor = m_inFrame;
    return !m_selection.empty();
}

bool TimelineModel::insertColumnAfterPlayhead(bool holdExposures, bool saveHistory) {
    if (m_frameCount >= 300) return false;
    if (saveHistory) recordUndo();
    const int inserted = m_activeFrame + 1;
    for (Track& track : m_tracks) {
        const size_t originalCels = track.cels.size();
        for (size_t i = 0; i < originalCels; ++i) {
            Cel& cel = track.cels[i];
            if (holdExposures && cel.start <= m_activeFrame && m_activeFrame < cel.start + cel.length) {
                ++cel.length;
            } else if (cel.start >= inserted) {
                ++cel.start;
            } else if (!holdExposures && cel.start <= m_activeFrame && cel.start + cel.length > inserted) {
                // The inserted blank is a gap, but both remaining exposures refer to the
                // same pixel buffer. Repeated cel IDs are intentional exposure segments.
                const int oldEnd = cel.start + cel.length;
                const int rightLength = oldEnd - inserted;
                cel.length = inserted - cel.start;
                track.cels.push_back({cel.id, inserted + 1, rightLength, false});
            }
        }
        std::sort(track.cels.begin(), track.cels.end(), [](const Cel& a, const Cel& b) { return a.start < b.start; });
    }
    ++m_frameCount;
    m_activeFrame = inserted;
    if (m_inFrame >= inserted) ++m_inFrame;
    if (m_outFrame >= inserted) ++m_outFrame;
    m_selectionAnchor = inserted;
    m_selection = {inserted};
    return true;
}

bool TimelineModel::addBlankFrame() { return insertColumnAfterPlayhead(false); }
bool TimelineModel::holdFrame() { return insertColumnAfterPlayhead(true); }

bool TimelineModel::duplicateFrame() {
    if (m_frameCount >= 300) return false;
    std::vector<std::pair<int, int>> sources;
    for (const Track& track : m_tracks) sources.emplace_back(track.id, celIdAt(track.id, m_activeFrame));
    recordUndo();
    if (!insertColumnAfterPlayhead(false, false)) return false;
    for (const auto& [trackId, sourceCel] : sources) {
        if (sourceCel == 0) continue;
        auto track = std::find_if(m_tracks.begin(), m_tracks.end(), [trackId](const Track& item) { return item.id == trackId; });
        if (track == m_tracks.end()) continue;
        const int duplicateId = m_nextCelId++;
        track->cels.push_back({duplicateId, m_activeFrame, 1});
        std::sort(track->cels.begin(), track->cels.end(), [](const Cel& a, const Cel& b) { return a.start < b.start; });
    }
    return true;
}

bool TimelineModel::rippleDeleteSelection() {
    if (m_selection.empty()) return false;
    std::set<int> removed = m_selection;
    // A ripple delete may target the whole timeline, but always retain the playhead column
    // so the document remains editable with at least one frame.
    if (int(removed.size()) >= m_frameCount) removed.erase(m_activeFrame);
    if (removed.empty()) return false;
    recordUndo();
    const auto mapFrame = [&removed](int frame) {
        return frame - int(std::distance(removed.begin(), removed.lower_bound(frame)));
    };
    const int oldActive = m_activeFrame, oldIn = m_inFrame, oldOut = m_outFrame;
    for (Track& track : m_tracks) {
        for (Cel& cel : track.cels) {
            const int oldStart = cel.start, oldEnd = cel.start + cel.length;
            int firstKept = -1, kept = 0;
            for (int frame = oldStart; frame < oldEnd; ++frame) {
                if (removed.contains(frame)) continue;
                if (firstKept < 0) firstKept = mapFrame(frame);
                ++kept;
            }
            cel.start = firstKept;
            cel.length = kept;
        }
        std::erase_if(track.cels, [](const Cel& cel) { return cel.length <= 0; });
        std::sort(track.cels.begin(), track.cels.end(), [](const Cel& a, const Cel& b) { return a.start < b.start; });
        std::vector<Cel> merged;
        for (const Cel& cel : track.cels) {
            if (!merged.empty() && merged.back().id == cel.id && merged.back().start + merged.back().length == cel.start)
                merged.back().length += cel.length;
            else merged.push_back(cel);
        }
        track.cels = std::move(merged);
    }
    m_frameCount -= int(removed.size());
    m_activeFrame = std::clamp(mapFrame(oldActive), 0, m_frameCount - 1);
    m_inFrame = std::clamp(mapFrame(oldIn), 0, m_frameCount - 1);
    m_outFrame = std::clamp(mapFrame(oldOut), 0, m_frameCount - 1);
    if (m_inFrame > m_outFrame) std::swap(m_inFrame, m_outFrame);
    m_selectionAnchor = m_activeFrame;
    m_selection = {m_activeFrame};
    return true;
}

bool TimelineModel::advancePlayback(bool loop) {
    if (m_frameCount <= 1 || m_inFrame > m_outFrame) return false;
    const int next = m_activeFrame < m_inFrame ? m_inFrame
        : m_activeFrame >= m_outFrame ? (loop ? m_inFrame : m_activeFrame)
        : m_activeFrame + 1;
    return next != m_activeFrame && seek(next);
}

QVector<int> TimelineModel::onionReferences(int before, int after, bool keyframesOnly) const {
    QVector<int> result;
    const int back = std::clamp(before, 0, 5), forward = std::clamp(after, 0, 5);
    const auto isKeyframe = [this](int frame) {
        return std::any_of(m_tracks.begin(), m_tracks.end(), [frame](const Track& track) {
            return std::any_of(track.cels.begin(), track.cels.end(), [frame](const Cel& cel) { return cel.start == frame && cel.keyframe; });
        });
    };
    for (int distance = 1; distance <= back; ++distance) {
        const int frame = m_activeFrame - distance;
        if (frame >= 0 && (!keyframesOnly || isKeyframe(frame))) result.push_back(frame);
    }
    for (int distance = 1; distance <= forward; ++distance) {
        const int frame = m_activeFrame + distance;
        if (frame < m_frameCount && (!keyframesOnly || isKeyframe(frame))) result.push_back(frame);
    }
    return result;
}


QJsonObject TimelineModel::toJson() const {
    QJsonObject root;
    root.insert(QStringLiteral("frameCount"), m_frameCount);
    root.insert(QStringLiteral("activeFrame"), m_activeFrame);
    root.insert(QStringLiteral("inFrame"), m_inFrame);
    root.insert(QStringLiteral("outFrame"), m_outFrame);
    root.insert(QStringLiteral("selectionAnchor"), m_selectionAnchor);
    QJsonArray selection;
    for (int frame : m_selection) selection.append(frame);
    root.insert(QStringLiteral("selection"), selection);
    QJsonArray tracks;
    for (const Track& track : m_tracks) {
        QJsonObject item;
        item.insert(QStringLiteral("id"), track.id);
        item.insert(QStringLiteral("layerId"), track.layerId);
        item.insert(QStringLiteral("name"), track.name);
        QJsonArray cels;
        for (const Cel& cel : track.cels) {
            QJsonObject exposure;
            exposure.insert(QStringLiteral("id"), cel.id);
            exposure.insert(QStringLiteral("start"), cel.start);
            exposure.insert(QStringLiteral("length"), cel.length);
            exposure.insert(QStringLiteral("keyframe"), cel.keyframe);
            cels.append(exposure);
        }
        item.insert(QStringLiteral("cels"), cels);
        tracks.append(item);
    }
    root.insert(QStringLiteral("tracks"), tracks);
    return root;
}

bool TimelineModel::fromJson(const QJsonObject& root) {
    const int frames = root.value(QStringLiteral("frameCount")).toInt(0);
    const int active = root.value(QStringLiteral("activeFrame")).toInt(-1);
    const int in = root.value(QStringLiteral("inFrame")).toInt(-1);
    const int out = root.value(QStringLiteral("outFrame")).toInt(-1);
    const int anchor = root.value(QStringLiteral("selectionAnchor")).toInt(active);
    if (frames < 1 || frames > 100000 || active < 0 || active >= frames || in < 0 || in >= frames ||
        out < 0 || out >= frames || !root.value(QStringLiteral("tracks")).isArray()) return false;

    std::vector<Track> tracks;
    QSet<int> trackIds, celIds;
    int maxTrack = 0, maxCel = 0;
    for (const QJsonValue& trackValue : root.value(QStringLiteral("tracks")).toArray()) {
        if (!trackValue.isObject()) return false;
        const QJsonObject object = trackValue.toObject();
        Track track;
        track.id = object.value(QStringLiteral("id")).toInt(0);
        track.layerId = object.value(QStringLiteral("layerId")).toInt(0);
        track.name = object.value(QStringLiteral("name")).toString();
        if (track.id <= 0 || track.layerId <= 0 || trackIds.contains(track.id) ||
            !object.value(QStringLiteral("cels")).isArray()) return false;
        trackIds.insert(track.id);
        maxTrack = std::max(maxTrack, track.id);
        for (const QJsonValue& celValue : object.value(QStringLiteral("cels")).toArray()) {
            if (!celValue.isObject()) return false;
            const QJsonObject celObject = celValue.toObject();
            Cel cel;
            cel.id = celObject.value(QStringLiteral("id")).toInt(0);
            cel.start = celObject.value(QStringLiteral("start")).toInt(-1);
            cel.length = celObject.value(QStringLiteral("length")).toInt(0);
            cel.keyframe = celObject.value(QStringLiteral("keyframe")).toBool(true);
            if (cel.id <= 0 || celIds.contains(cel.id) || cel.start < 0 || cel.length <= 0 ||
                cel.start + cel.length > frames) return false;
            celIds.insert(cel.id);
            maxCel = std::max(maxCel, cel.id);
            track.cels.push_back(cel);
        }
        std::sort(track.cels.begin(), track.cels.end(), [](const Cel& a, const Cel& b) { return a.start < b.start; });
        for (size_t i = 1; i < track.cels.size(); ++i) {
            if (track.cels[i - 1].start + track.cels[i - 1].length > track.cels[i].start) return false;
        }
        tracks.push_back(std::move(track));
    }
    std::set<int> selection;
    const QJsonArray selected = root.value(QStringLiteral("selection")).toArray();
    for (const QJsonValue& value : selected) {
        const int frame = value.toInt(-1);
        if (frame < 0 || frame >= frames) return false;
        selection.insert(frame);
    }
    if (selection.empty()) selection.insert(active);
    if (anchor < 0 || anchor >= frames) return false;

    m_frameCount = frames;
    m_activeFrame = active;
    m_inFrame = std::min(in, out);
    m_outFrame = std::max(in, out);
    m_selectionAnchor = anchor;
    m_selection = std::move(selection);
    m_tracks = std::move(tracks);
    m_nextTrackId = maxTrack + 1;
    m_nextCelId = maxCel + 1;
    clearHistory();
    return true;
}

} // namespace vt
