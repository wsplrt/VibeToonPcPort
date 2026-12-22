// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
// НАШ файл (не из Krita). Слои холста и их сведение — см. LayerStack.h.
#include "LayerStack.h"

#include "TileSurface.h"

#include "KoColorSpace.h"
#include "KoCompositeOp.h"
#include "KoCompositeOpRegistry.h"
#include "kis_tile_data.h"
#include "kis_tiled_data_manager.h"
#include "kis_tile_data_wrapper.h"

#include <QByteArray>
#include <QSet>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <functional>

namespace vt {

namespace {

int bytesPerPixel() {
    // Пространство слоя всегда RGBA8 (TileSurface, Блок 6): 4 байта на пиксель.
    return 4;
}

}  // namespace

LayerStack::LayerStack() = default;

LayerStack::~LayerStack() = default;

void LayerStack::reset() {
    m_layers.clear();
    m_nextId = 1;
    m_activeId = -1;
    addLayer(QStringLiteral("Слой 1"));
}

LayerStack::StructureState LayerStack::captureStructure() const {
    StructureState state;
    state.reserve(m_layers.size());
    for (const auto& layer : m_layers)
        state.push_back({layer->id, layer->parentId, layer->group, layer->expanded, layer->visible,
                         layer->locked, layer->opacity, layer->blendMode, layer->name});
    return state;
}

void LayerStack::restoreStructure(const StructureState& state) {
    std::unordered_map<int, std::unique_ptr<Layer>> byId;
    byId.reserve(m_layers.size());
    for (auto& layer : m_layers) {
        const int id = layer->id;
        byId.emplace(id, std::move(layer));
    }
    m_layers.clear();
    m_layers.reserve(state.size());
    for (const StructureEntry& entry : state) {
        std::unique_ptr<Layer> layer;
        const auto found = byId.find(entry.id);
        const bool recreated = found == byId.end();
        if (!recreated) {
            layer = std::move(found->second);
            byId.erase(found);
        } else {
            layer = std::make_unique<Layer>();
            layer->id = entry.id;
            layer->name = entry.name;
            layer->visible = entry.visible;
            layer->locked = entry.locked;
            layer->opacity = entry.opacity;
            layer->blendMode = entry.blendMode;
            layer->surface = std::make_unique<TileSurface>();
        }
        layer->parentId = entry.parentId;
        layer->group = entry.group;
        layer->expanded = entry.expanded;
        m_layers.push_back(std::move(layer));
        m_nextId = std::max(m_nextId, entry.id + 1);
    }
    if (!layerById(m_activeId)) {
        m_activeId = -1;
        for (auto it = m_layers.rbegin(); it != m_layers.rend(); ++it)
            if (!(*it)->group) { m_activeId = (*it)->id; break; }
    }
}

void LayerStack::recordStructureUndo() {
    m_structureUndo.push_back(captureStructure());
    if (m_structureUndo.size() > 100) m_structureUndo.erase(m_structureUndo.begin());
    m_structureRedo.clear();
}

void LayerStack::clearStructureHistory() {
    m_structureUndo.clear();
    m_structureRedo.clear();
}

bool LayerStack::undoStructure() {
    if (m_structureUndo.empty()) return false;
    m_structureRedo.push_back(captureStructure());
    StructureState previous = std::move(m_structureUndo.back());
    m_structureUndo.pop_back();
    restoreStructure(previous);
    return true;
}

bool LayerStack::redoStructure() {
    if (m_structureRedo.empty()) return false;
    m_structureUndo.push_back(captureStructure());
    StructureState next = std::move(m_structureRedo.back());
    m_structureRedo.pop_back();
    restoreStructure(next);
    return true;
}

int LayerStack::addLayer(const QString& name, int parentId) {
    if (parentId >= 0 && !isGroup(parentId)) return -1;
    clearStructureHistory();
    auto layer = std::make_unique<Layer>();
    layer->id = m_nextId++;
    layer->name = name.isEmpty() ? QStringLiteral("Слой %1").arg(layer->id) : name;
    layer->visible = true;
    layer->opacity = 1.0;
    layer->blendMode = COMPOSITE_OVER;
    layer->parentId = parentId;
    layer->surface = std::make_unique<TileSurface>();
    const int id = layer->id;
    if (parentId < 0) {
        m_layers.push_back(std::move(layer));
    } else {
        int insertion = indexOf(parentId) + 1;
        while (insertion < int(m_layers.size()) && isDescendantOf(m_layers[size_t(insertion)]->id, parentId)) ++insertion;
        m_layers.insert(m_layers.begin() + insertion, std::move(layer));
    }
    if (m_activeId < 0) m_activeId = id;
    return id;
}

int LayerStack::addGroup(const QString& name, int parentId) {
    if (parentId >= 0 && !isGroup(parentId)) return -1;
    recordStructureUndo();
    auto group = std::make_unique<Layer>();
    group->id = m_nextId++;
    group->name = name.isEmpty() ? QStringLiteral("Group %1").arg(group->id) : name;
    group->group = true;
    group->parentId = parentId;
    group->surface = std::make_unique<TileSurface>();
    const int id = group->id;
    if (parentId < 0) m_layers.push_back(std::move(group));
    else {
        int insertion = indexOf(parentId) + 1;
        while (insertion < int(m_layers.size()) && isDescendantOf(m_layers[size_t(insertion)]->id, parentId)) ++insertion;
        m_layers.insert(m_layers.begin() + insertion, std::move(group));
    }
    return id;
}

int LayerStack::addGroupAbove(int targetId, const QString& name) {
    const Layer* target = layerById(targetId);
    if (!target) return -1;
    recordStructureUndo();
    auto group = std::make_unique<Layer>();
    group->id = m_nextId++;
    group->name = name.isEmpty() ? QStringLiteral("Group %1").arg(group->id) : name;
    group->group = true;
    group->parentId = target->parentId;
    group->surface = std::make_unique<TileSurface>();
    const int id = group->id;
    const int insertion = indexOf(targetId) + subtreeIds(targetId).size();
    m_layers.insert(m_layers.begin() + insertion, std::move(group));
    return id;
}

QVector<int> LayerStack::subtreeIds(int id) const {
    QVector<int> result;
    if (!layerById(id)) return result;
    result.push_back(id);
    for (const auto& layer : m_layers) if (isDescendantOf(layer->id, id)) result.push_back(layer->id);
    return result;
}

bool LayerStack::isDescendantOf(int id, int ancestorId) const {
    const Layer* layer = layerById(id);
    int parent = layer ? layer->parentId : -1;
    while (parent >= 0) {
        if (parent == ancestorId) return true;
        const Layer* parentLayer = layerById(parent);
        if (!parentLayer) return false;
        parent = parentLayer->parentId;
    }
    return false;
}

bool LayerStack::isGroup(int id) const {
    const Layer* layer = layerById(id);
    return layer && layer->group;
}

int LayerStack::parentId(int id) const {
    const Layer* layer = layerById(id);
    return layer ? layer->parentId : -1;
}

QVector<int> LayerStack::childrenOf(int parent) const {
    QVector<int> result;
    for (const auto& layer : m_layers) if (layer->parentId == parent) result.push_back(layer->id);
    return result;
}

bool LayerStack::effectiveVisible(int id) const {
    const Layer* layer = layerById(id);
    while (layer) {
        if (!layer->visible) return false;
        if (layer->parentId < 0) break;
        layer = layerById(layer->parentId);
    }
    return layer != nullptr;
}

bool LayerStack::effectivelyLocked(int id) const {
    const Layer* layer = layerById(id);
    while (layer) {
        if (layer->locked) return true;
        if (layer->parentId < 0) break;
        layer = layerById(layer->parentId);
    }
    return false;
}

qreal LayerStack::effectiveOpacity(int id) const {
    qreal result = 1.0;
    const Layer* layer = layerById(id);
    while (layer) {
        result *= layer->opacity;
        if (layer->parentId < 0) break;
        layer = layerById(layer->parentId);
    }
    return result;
}

bool LayerStack::groupLayers(const QVector<int>& ids, const QString& name) {
    QVector<int> roots;
    for (int id : ids) {
        if (!layerById(id) || roots.contains(id)) continue;
        for (int parent : roots) if (isDescendantOf(id, parent)) return false;
        roots.push_back(id);
    }
    if (roots.empty()) return false;
    const int commonParent = parentId(roots.front());
    for (int id : roots) if (parentId(id) != commonParent) return false;
    recordStructureUndo();
    std::sort(roots.begin(), roots.end(), [this](int a, int b) { return indexOf(a) < indexOf(b); });
    const int firstRootIndex = indexOf(roots.front());
    QSet<int> members;
    for (int root : roots) for (int member : subtreeIds(root)) members.insert(member);
    std::vector<std::unique_ptr<Layer>> moved;
    std::vector<std::unique_ptr<Layer>> remaining;
    int insertion = 0;
    for (int i = 0; i < int(m_layers.size()); ++i) {
        auto& layer = m_layers[size_t(i)];
        if (members.contains(layer->id)) moved.push_back(std::move(layer));
        else {
            if (i < firstRootIndex) ++insertion;
            remaining.push_back(std::move(layer));
        }
    }
    m_layers = std::move(remaining);
    auto group = std::make_unique<Layer>();
    group->id = m_nextId++;
    group->name = name.isEmpty() ? QStringLiteral("Group %1").arg(group->id) : name;
    group->group = true;
    group->parentId = commonParent;
    group->surface = std::make_unique<TileSurface>();
    const int groupId = group->id;
    for (auto& layer : moved) if (roots.contains(layer->id)) layer->parentId = groupId;
    auto position = m_layers.begin() + std::min(insertion, int(m_layers.size()));
    position = m_layers.insert(position, std::move(group));
    ++position;
    for (auto& layer : moved) position = m_layers.insert(position, std::move(layer)) + 1;
    return true;
}

bool LayerStack::ungroupLayer(int groupId) {
    Layer* group = layerById(groupId);
    if (!group || !group->group) return false;
    recordStructureUndo();
    const int parent = group->parentId;
    for (auto& layer : m_layers) if (layer->parentId == groupId) layer->parentId = parent;
    const int index = indexOf(groupId);
    if (m_activeId == groupId) {
        const QVector<int> children = childrenOf(parent);
        m_activeId = children.isEmpty() ? -1 : children.front();
    }
    m_layers.erase(m_layers.begin() + index);
    return true;
}

bool LayerStack::reparentLayer(int id, int parent) {
    Layer* root = layerById(id);
    if (!root || parent == id || (parent >= 0 && !isGroup(parent)) || (parent >= 0 && isDescendantOf(parent, id))) return false;
    if (root->parentId == parent) return false;
    recordStructureUndo();
    const QVector<int> subtree = subtreeIds(id);
    QSet<int> members;
    for (int member : subtree) members.insert(member);
    std::vector<std::unique_ptr<Layer>> moved;
    std::vector<std::unique_ptr<Layer>> remaining;
    for (auto& layer : m_layers) {
        if (members.contains(layer->id)) moved.push_back(std::move(layer));
        else remaining.push_back(std::move(layer));
    }
    m_layers = std::move(remaining);
    auto movingRoot = std::find_if(moved.begin(), moved.end(), [id](const auto& layer) { return layer->id == id; });
    if (movingRoot == moved.end()) return false;
    (*movingRoot)->parentId = parent;
    int insertion = int(m_layers.size());
    if (parent >= 0) {
        insertion = indexOf(parent) + 1;
        while (insertion < int(m_layers.size()) && isDescendantOf(m_layers[size_t(insertion)]->id, parent)) ++insertion;
    }
    auto position = m_layers.begin() + insertion;
    for (auto& layer : moved) position = m_layers.insert(position, std::move(layer)) + 1;
    return true;
}

bool LayerStack::moveLayerRelativeTo(int id, int targetId, bool above) {
    const Layer* root = layerById(id);
    const Layer* target = layerById(targetId);
    if (!root || !target || id == targetId || isDescendantOf(targetId, id)) return false;
    const int destinationParent = target->parentId;
    if (root->parentId == destinationParent) {
        const QVector<int> siblings = childrenOf(destinationParent);
        const int sourcePosition = siblings.indexOf(id);
        const int targetPosition = siblings.indexOf(targetId);
        if ((above && sourcePosition == targetPosition + 1) || (!above && sourcePosition + 1 == targetPosition)) return false;
    }
    const QVector<int> movingSubtree = subtreeIds(id);
    QSet<int> members;
    for (int member : movingSubtree) members.insert(member);
    int targetSubtreeSize = 0;
    for (int member : subtreeIds(targetId)) if (!members.contains(member)) ++targetSubtreeSize;
    // Capture while every entry in m_layers still owns its Layer. The move into the
    // temporary vectors below leaves null unique_ptrs in m_layers until it is replaced.
    recordStructureUndo();
    std::vector<std::unique_ptr<Layer>> moved;
    std::vector<std::unique_ptr<Layer>> remaining;
    moved.reserve(movingSubtree.size());
    remaining.reserve(m_layers.size() - size_t(movingSubtree.size()));
    for (auto& layer : m_layers) {
        if (members.contains(layer->id)) moved.push_back(std::move(layer));
        else remaining.push_back(std::move(layer));
    }
    auto movingRoot = std::find_if(moved.begin(), moved.end(), [id](const auto& layer) { return layer->id == id; });
    if (movingRoot == moved.end()) return false;
    (*movingRoot)->parentId = destinationParent;
    auto targetInRemaining = std::find_if(remaining.begin(), remaining.end(), [targetId](const auto& layer) { return layer->id == targetId; });
    if (targetInRemaining == remaining.end()) return false;
    const int targetIndex = int(std::distance(remaining.begin(), targetInRemaining));
    const int insertion = targetIndex + (above ? targetSubtreeSize : 0);
    m_layers = std::move(remaining);
    auto position = m_layers.begin() + insertion;
    for (auto& layer : moved) position = m_layers.insert(position, std::move(layer)) + 1;
    return true;
}

bool LayerStack::removeLayer(int id) {
    const int index = indexOf(id);
    if (index < 0) return false;
    const QVector<int> subtree = subtreeIds(id);
    QSet<int> removed;
    for (int member : subtree) removed.insert(member);
    int remainingRaster = 0;
    for (const auto& layer : m_layers) if (!removed.contains(layer->id) && !layer->group) ++remainingRaster;
    if (remainingRaster == 0) return false;
    clearStructureHistory();
    const bool activeRemoved = removed.contains(m_activeId);
    m_layers.erase(std::remove_if(m_layers.begin(), m_layers.end(), [&removed](const auto& layer) {
        return removed.contains(layer->id);
    }), m_layers.end());
    if (activeRemoved) {
        m_activeId = -1;
        for (auto it = m_layers.rbegin(); it != m_layers.rend(); ++it) {
            if (!(*it)->group) { m_activeId = (*it)->id; break; }
        }
    }
    return true;
}

bool LayerStack::moveLayer(int id, int delta) {
    if (delta != -1 && delta != 1) return false;
    const Layer* layer = layerById(id);
    if (!layer) return false;
    const int parent = layer->parentId;
    QVector<int> siblings = childrenOf(parent);
    const int siblingIndex = siblings.indexOf(id);
    const int targetSibling = siblingIndex + delta;
    if (targetSibling < 0 || targetSibling >= siblings.size()) return false;
    const int fromStart = indexOf(id);
    const int fromEnd = fromStart + subtreeIds(id).size();
    const int targetStart = indexOf(siblings[targetSibling]);
    const int targetEnd = targetStart + subtreeIds(siblings[targetSibling]).size();
    if (delta > 0) {
        if (fromEnd != targetStart) return false;
        recordStructureUndo();
        std::rotate(m_layers.begin() + fromStart, m_layers.begin() + fromEnd, m_layers.begin() + targetEnd);
    } else {
        if (targetEnd != fromStart) return false;
        recordStructureUndo();
        std::rotate(m_layers.begin() + targetStart, m_layers.begin() + fromStart, m_layers.begin() + fromEnd);
    }
    return true;
}

int LayerStack::indexOf(int id) const {
    for (size_t i = 0; i < m_layers.size(); ++i) {
        if (m_layers[i]->id == id) return int(i);
    }
    return -1;
}

TileSurface& LayerStack::ensureCelSurface(int layerId, int celId) {
    Layer* layer = layerById(layerId);
    Q_ASSERT(layer && !layer->group && celId > 0);
    auto& surface = layer->celSurfaces[celId];
    if (!surface) surface = std::make_unique<TileSurface>();
    return *surface;
}

bool LayerStack::setActiveCel(int layerId, int celId) {
    Layer* layer = layerById(layerId);
    if (!layer || layer->group || celId < -1) return false;
    layer->activeCelId = celId;
    if (celId > 0) ensureCelSurface(layerId, celId);
    return true;
}

int LayerStack::activeCelId(int layerId) const {
    const Layer* layer = layerById(layerId);
    return layer ? layer->activeCelId : -1;
}

TileSurface* LayerStack::activeSurface(int layerId) {
    Layer* layer = layerById(layerId);
    if (!layer || layer->group) return nullptr;
    if (layer->activeCelId < 0) return layer->surface.get();
    if (layer->activeCelId == 0) return nullptr;
    const auto it = layer->celSurfaces.find(layer->activeCelId);
    return it == layer->celSurfaces.end() ? nullptr : it->second.get();
}

const TileSurface* LayerStack::activeSurface(int layerId) const {
    const Layer* layer = layerById(layerId);
    if (!layer || layer->group) return nullptr;
    if (layer->activeCelId < 0) return layer->surface.get();
    if (layer->activeCelId == 0) return nullptr;
    const auto it = layer->celSurfaces.find(layer->activeCelId);
    return it == layer->celSurfaces.end() ? nullptr : it->second.get();
}

const TileSurface* LayerStack::celSurface(int layerId, int celId) const {
    const Layer* layer = layerById(layerId);
    if (!layer || celId <= 0) return nullptr;
    const auto it = layer->celSurfaces.find(celId);
    return it == layer->celSurfaces.end() ? nullptr : it->second.get();
}

bool LayerStack::copyCelSurface(int layerId, int sourceCelId, int destinationCelId) {
    if (sourceCelId <= 0 || destinationCelId <= 0) return false;
    const TileSurface* source = celSurface(layerId, sourceCelId);
    if (!source) return false;
    ensureCelSurface(layerId, destinationCelId).copyPixelsFrom(*source);
    return true;
}

LayerStack::Layer* LayerStack::layerAt(int index) {
    if (index < 0 || index >= int(m_layers.size())) return nullptr;
    return m_layers[size_t(index)].get();
}

const LayerStack::Layer* LayerStack::layerAt(int index) const {
    if (index < 0 || index >= int(m_layers.size())) return nullptr;
    return m_layers[size_t(index)].get();
}

LayerStack::Layer* LayerStack::layerById(int id) {
    const int index = indexOf(id);
    return index < 0 ? nullptr : m_layers[size_t(index)].get();
}

const LayerStack::Layer* LayerStack::layerById(int id) const {
    const int index = indexOf(id);
    return index < 0 ? nullptr : m_layers[size_t(index)].get();
}

bool LayerStack::setActiveLayer(int id) {
    if (indexOf(id) < 0 || isGroup(id)) return false;
    m_activeId = id;
    return true;
}

LayerStack::Layer* LayerStack::activeLayer() {
    return m_activeId < 0 ? nullptr : layerById(m_activeId);
}

const LayerStack::Layer* LayerStack::activeLayer() const {
    return m_activeId < 0 ? nullptr : layerById(m_activeId);
}

QString LayerStack::name(int id) const {
    const Layer* layer = layerById(id);
    return layer ? layer->name : QString();
}

bool LayerStack::setName(int id, const QString& name) {
    Layer* layer = layerById(id);
    if (!layer) return false;
    layer->name = name;
    return true;
}

bool LayerStack::isVisible(int id) const {
    const Layer* layer = layerById(id);
    return layer ? layer->visible : false;
}

bool LayerStack::setVisible(int id, bool visible) {
    Layer* layer = layerById(id);
    if (!layer) return false;
    layer->visible = visible;
    return true;
}

bool LayerStack::isLocked(int id) const {
    const Layer* layer = layerById(id);
    return layer ? layer->locked : false;
}

bool LayerStack::setLocked(int id, bool locked) {
    Layer* layer = layerById(id);
    if (!layer) return false;
    layer->locked = locked;
    return true;
}

qreal LayerStack::opacity(int id) const {
    const Layer* layer = layerById(id);
    return layer ? layer->opacity : 0.0;
}

bool LayerStack::setOpacity(int id, qreal opacity) {
    Layer* layer = layerById(id);
    if (!layer || !std::isfinite(opacity)) return false;
    layer->opacity = qBound<qreal>(0.0, opacity, 1.0);
    return true;
}

QString LayerStack::blendMode(int id) const {
    const Layer* layer = layerById(id);
    return layer ? layer->blendMode : QString();
}

bool LayerStack::setBlendMode(int id, const QString& mode) {
    Layer* layer = layerById(id);
    if (!layer || mode.trimmed().isEmpty()) return false;
    layer->blendMode = mode.trimmed();
    return true;
}

const KoCompositeOp* LayerStack::compositeOpFor(const KoColorSpace* space, const QString& id) {
    // Krita на неизвестный id молча подставляет OVER и пишет предупреждение в лог
    // (`KoColorSpace::compositeOp`). Здесь тот же результат, но без шума: сначала
    // спрашиваем, зарегистрирована ли операция, и только потом берём её.
    if (space && !id.isEmpty() && space->hasCompositeOp(id, nullptr)) {
        return space->compositeOp(id, nullptr);
    }
    return space ? space->compositeOp(COMPOSITE_OVER, nullptr) : nullptr;
}

QImage LayerStack::toImage(const QRect& canvasRect) const {
    return toImage(canvasRect, QHash<int, int>{});
}

QImage LayerStack::toImage(const QRect& canvasRect, const QHash<int, int>& celBuffers) const {
    QImage image(canvasRect.size(), QImage::Format_ARGB32);
    image.fill(Qt::transparent);
    if (canvasRect.isEmpty()) return image;

    std::function<void(QImage&, const Layer&)> paintLayer;
    paintLayer = [this, &canvasRect, &celBuffers, &paintLayer](QImage& destination, const Layer& layer) {
        if (!layer.visible || layer.opacity <= 0.0) return;
        if (layer.group) {
            QImage groupImage(canvasRect.size(), QImage::Format_ARGB32);
            groupImage.fill(Qt::transparent);
            for (const auto& candidate : m_layers)
                if (candidate->parentId == layer.id) paintLayer(groupImage, *candidate);
            const KoColorSpace* space = nullptr;
            for (const auto& candidate : m_layers) {
                if (!candidate->group && isDescendantOf(candidate->id, layer.id) && candidate->surface) {
                    space = candidate->surface->colorSpace();
                    break;
                }
            }
            const KoCompositeOp* op = compositeOpFor(space, layer.blendMode);
            if (!op) return;
            op->composite(destination.bits(), destination.bytesPerLine(),
                          reinterpret_cast<const quint8*>(groupImage.constBits()), groupImage.bytesPerLine(),
                          nullptr, 0, groupImage.height(), groupImage.width(), static_cast<float>(layer.opacity));
            return;
        }
        const TileSurface* pixels = celBuffers.contains(layer.id)
            ? celSurface(layer.id, celBuffers.value(layer.id)) : activeSurface(layer.id);
        if (!pixels || pixels->extent().isEmpty()) return;
        const QRect region = pixels->extent().intersected(canvasRect);
        if (region.isEmpty()) return;
        const int width = region.width();
        const int height = region.height();
        const int stride = width * bytesPerPixel();
        QByteArray bytes(stride * height, 0);
        // readBytes does not create missing tiles, so rendering never changes memento state.
        pixels->dataManager()->readBytes(reinterpret_cast<quint8*>(bytes.data()), region.x(), region.y(),
                                         width, height, stride);
        const KoCompositeOp* op = compositeOpFor(pixels->colorSpace(), layer.blendMode);
        if (!op) return;
        const int offsetX = region.x() - canvasRect.x();
        const int offsetY = region.y() - canvasRect.y();
        op->composite(destination.scanLine(offsetY) + offsetX * bytesPerPixel(), destination.bytesPerLine(),
                      reinterpret_cast<const quint8*>(bytes.constData()), stride, nullptr, 0,
                      height, width, static_cast<float>(layer.opacity));
    };

    // Flatten in stack order, but composite each folder into an isolated transparent image first.
    for (const auto& layer : m_layers) if (layer->parentId < 0) paintLayer(image, *layer);
    return image;
}

int LayerStack::compositeOnto(TileSurface& dst, const QRect& rect) const {
    if (rect.isEmpty() || !dst.dataManager()) return 0;
    const QImage source = toImage(rect);
    if (source.isNull()) return 0;
    const KoColorSpace* dstSpace = dst.colorSpace();
    const KoCompositeOp* over = compositeOpFor(dstSpace, COMPOSITE_OVER);
    if (!over) return 0;

    const int pixelSize = bytesPerPixel();
    const int tileW = int(KisTileData::WIDTH);
    const int tileH = int(KisTileData::HEIGHT);
    const int stride = tileW * pixelSize;
    KisTiledDataManager* dstDm = dst.dataManager();
    const QRect region = rect.intersected(QRect(rect.topLeft(), source.size()));
    const int firstCol = region.left() / tileW;
    const int lastCol = region.right() / tileW;
    const int firstRow = region.top() / tileH;
    const int lastRow = region.bottom() / tileH;
    QByteArray dstBuf(stride * tileH, 0);
    int touchedTiles = 0;
    for (int row = firstRow; row <= lastRow; ++row) {
        for (int col = firstCol; col <= lastCol; ++col) {
            const QRect tileRect(col * tileW, row * tileH, tileW, tileH);
            const QRect clip = tileRect.intersected(region);
            if (clip.isEmpty()) continue;
            dstDm->readBytes(reinterpret_cast<quint8*>(dstBuf.data()), tileRect.x(), tileRect.y(), tileW, tileH, stride);
            const int localX = clip.x() - tileRect.x();
            const int localY = clip.y() - tileRect.y();
            const int sourceX = clip.x() - rect.x();
            const int sourceY = clip.y() - rect.y();
            const int dstOffset = localY * stride + localX * pixelSize;
            const quint8* src = reinterpret_cast<const quint8*>(source.constScanLine(sourceY) + sourceX * pixelSize);
            over->composite(reinterpret_cast<quint8*>(dstBuf.data()) + dstOffset, stride,
                            src, source.bytesPerLine(), nullptr, 0,
                            clip.height(), clip.width(), 1.0f);
            KisTileDataWrapper tw(dstDm, tileRect.x(), tileRect.y(), KisTileDataWrapper::WRITE);
            quint8* out = tw.data();
            for (int tileRow = 0; tileRow < tileH; ++tileRow)
                std::memcpy(out + tileRow * stride, dstBuf.constData() + tileRow * stride, size_t(stride));
            ++touchedTiles;
        }
    }
    return touchedTiles;
}

QRect LayerStack::extent() const {
    QRect result;
    for (const auto& layerPtr : m_layers) {
        const TileSurface* pixels = activeSurface(layerPtr->id);
        if (!pixels) continue;
        const QRect e = pixels->extent();
        if (e.isEmpty()) continue;
        result = result.isNull() ? e : result.united(e);
    }
    return result;
}

QRect LayerStack::dirtyRect() const {
    QRect result;
    for (const auto& layerPtr : m_layers) {
        const TileSurface* pixels = activeSurface(layerPtr->id);
        if (!pixels || !effectiveVisible(layerPtr->id) || effectiveOpacity(layerPtr->id) <= 0.0) continue;
        const QRect e = pixels->extent();
        if (e.isEmpty()) continue;
        result = result.isNull() ? e : result.united(e);
    }
    return result;
}

int LayerStack::totalTiles() const {
    int total = 0;
    for (const auto& layerPtr : m_layers) {
        if (const TileSurface* pixels = activeSurface(layerPtr->id)) total += pixels->tileCount();
    }
    return total;
}

}  // namespace vt
