// SPDX-FileCopyrightText: 2026 hochykvasik and wsplrt
// SPDX-License-Identifier: GPL-2.0-or-later
#include "TimelineModel.h"

#include <algorithm>

namespace vt {

int TimelineModel::addTrack(const QString& name) {
    Track track;
    track.id = m_nextTrackId++;
    track.name = name.isEmpty() ? QStringLiteral("Дорожка %1").arg(track.id) : name;
    track.cels.push_back({m_nextCelId++, m_activeFrame, 1});
    m_tracks.push_back(std::move(track));
    return m_tracks.back().id;
}

bool TimelineModel::removeTrack(int trackId) {
    const auto it = std::find_if(m_tracks.begin(), m_tracks.end(), [trackId](const Track& track) {
        return track.id == trackId;
    });
    if (it == m_tracks.end()) return false;
    m_tracks.erase(it);
    return true;
}

bool TimelineModel::addCel(int trackId, int frame) {
    auto it = std::find_if(m_tracks.begin(), m_tracks.end(), [trackId](const Track& track) {
        return track.id == trackId;
    });
    if (it == m_tracks.end()) return false;
    const int at = frame < 0 ? m_activeFrame : frame;
    if (at < 0 || at >= m_frameCount) return false;
    if (std::any_of(it->cels.begin(), it->cels.end(), [at](const Cel& cel) {
            return at >= cel.start && at < cel.start + cel.length;
        })) return false;
    it->cels.push_back({m_nextCelId++, at, 1});
    std::sort(it->cels.begin(), it->cels.end(), [](const Cel& a, const Cel& b) { return a.start < b.start; });
    return true;
}

bool TimelineModel::seek(int frame, bool extendSelection) {
    if (frame < 0 || frame >= m_frameCount || frame == m_activeFrame) {
        if (!extendSelection || frame < 0 || frame >= m_frameCount) return false;
    }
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

bool TimelineModel::setInToPlayhead() {
    m_inFrame = m_activeFrame;
    return true;
}

bool TimelineModel::setOutToPlayhead() {
    m_outFrame = m_activeFrame;
    return true;
}

bool TimelineModel::selectInOutRange() {
    if (m_inFrame > m_outFrame) return false;
    m_selection.clear();
    for (int frame = m_inFrame; frame <= m_outFrame; ++frame) m_selection.insert(frame);
    m_selectionAnchor = m_inFrame;
    return !m_selection.empty();
}

bool TimelineModel::insertColumnAfterPlayhead(bool holdExposures) {
    if (m_frameCount >= 300) return false;
    const int inserted = m_activeFrame + 1;
    for (Track& track : m_tracks) {
        const size_t originalCels = track.cels.size();
        for (size_t celIndex = 0; celIndex < originalCels; ++celIndex) {
            Cel& cel = track.cels[celIndex];
            if (holdExposures && cel.start <= m_activeFrame && m_activeFrame < cel.start + cel.length) {
                ++cel.length;
            } else if (cel.start >= inserted) {
                ++cel.start;
            } else if (!holdExposures && cel.start <= m_activeFrame && cel.start + cel.length > inserted) {
                const int oldEnd = cel.start + cel.length;
                const int rightLength = oldEnd - inserted;
                cel.length = inserted - cel.start;
                track.cels.push_back({m_nextCelId++, inserted + 1, rightLength});
            }
        }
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

bool TimelineModel::rippleDeleteSelection() {
    if (m_selection.empty() || int(m_selection.size()) >= m_frameCount) return false;
    const std::set<int> removed = m_selection;
    const auto mapFrame = [&removed](int frame) {
        return frame - int(std::distance(removed.begin(), removed.lower_bound(frame)));
    };
    const int oldActive = m_activeFrame;
    const int oldIn = m_inFrame;
    const int oldOut = m_outFrame;
    for (Track& track : m_tracks) {
        for (Cel& cel : track.cels) {
            const int oldStart = cel.start;
            const int oldEnd = cel.start + cel.length;
            int firstKept = -1;
            int kept = 0;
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
    if (next == m_activeFrame) return false;
    return seek(next);
}

QVector<int> TimelineModel::onionReferences(int before, int after, bool keyframesOnly) const {
    QVector<int> result;
    const int back = std::clamp(before, 0, 5);
    const int forward = std::clamp(after, 0, 5);
    const auto isKeyframe = [this](int frame) {
        return std::any_of(m_tracks.begin(), m_tracks.end(), [frame](const Track& track) {
            return std::any_of(track.cels.begin(), track.cels.end(), [frame](const Cel& cel) { return cel.start == frame; });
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

} // namespace vt
