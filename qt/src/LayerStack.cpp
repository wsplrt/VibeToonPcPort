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

#include <algorithm>
#include <cmath>
#include <cstring>

namespace vt {

namespace {

int bytesPerPixel() {
    // Пространство слоя всегда RGBA8 (TileSurface, Блок 6): 4 байта на пиксель.
    return 4;
}

}  // namespace

LayerStack::LayerStack() = default;

LayerStack::~LayerStack() = default;

int LayerStack::addLayer(const QString& name) {
    auto layer = std::make_unique<Layer>();
    layer->id = m_nextId++;
    layer->name = name.isEmpty() ? QStringLiteral("Слой %1").arg(layer->id) : name;
    layer->visible = true;
    layer->opacity = 1.0;
    layer->blendMode = COMPOSITE_OVER;
    layer->surface = std::make_unique<TileSurface>();
    const int id = layer->id;
    m_layers.push_back(std::move(layer));
    if (m_activeId < 0) m_activeId = id;
    return id;
}

bool LayerStack::removeLayer(int id) {
    if (m_layers.size() <= 1) return false; // стек холста всегда сохраняет хотя бы один слой
    const int index = indexOf(id);
    if (index < 0) return false;
    const bool wasActive = (m_activeId == id);
    m_layers.erase(m_layers.begin() + index);
    if (wasActive) {
        m_activeId = m_layers.empty() ? -1 : m_layers.back()->id;
    }
    return true;
}

bool LayerStack::moveLayer(int id, int delta) {
    const int index = indexOf(id);
    if (index < 0 || (delta != -1 && delta != 1)) return false;
    const int target = index + delta;
    if (target < 0 || target >= int(m_layers.size())) return false;
    std::swap(m_layers[size_t(index)], m_layers[size_t(target)]);
    return true;
}

int LayerStack::indexOf(int id) const {
    for (size_t i = 0; i < m_layers.size(); ++i) {
        if (m_layers[i]->id == id) return int(i);
    }
    return -1;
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
    if (indexOf(id) < 0) return false;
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
    QImage image(canvasRect.size(), QImage::Format_ARGB32);
    image.fill(Qt::transparent);
    if (canvasRect.isEmpty()) return image;

    for (const auto& layerPtr : m_layers) {
        const Layer& layer = *layerPtr;
        if (!layer.visible || layer.opacity <= 0.0 || !layer.surface) continue;
        if (layer.surface->extent().isEmpty()) continue;

        const QRect region = layer.surface->extent().intersected(canvasRect);
        if (region.isEmpty()) continue;

        const int width = region.width();
        const int height = region.height();
        const int stride = width * bytesPerPixel();
        QByteArray bytes(stride * height, 0);
        // readBytes не создаёт отсутствующих тайлов (getReadOnlyTileLazy), поэтому чтение
        // слоя не меняет ни его extent, ни историю memento.
        layer.surface->dataManager()->readBytes(reinterpret_cast<quint8*>(bytes.data()), region.x(),
                                                region.y(), width, height, stride);

        const KoColorSpace* space = layer.surface->colorSpace();
        const KoCompositeOp* op = compositeOpFor(space, layer.blendMode);
        if (!op) continue;

        const int offsetX = region.x() - canvasRect.x();
        const int offsetY = region.y() - canvasRect.y();
        // Формат ARGB32 на little-endian — это байты B, G, R, A, ровно как RGBA8 Krita;
        // поэтому источник ложится на строки изображения без пересчёта каналов.
        op->composite(image.scanLine(offsetY) + offsetX * bytesPerPixel(), image.bytesPerLine(),
                      reinterpret_cast<const quint8*>(bytes.constData()), stride,
                      nullptr, 0,
                      height, width,
                      static_cast<float>(layer.opacity));
    }
    return image;
}

int LayerStack::compositeOnto(TileSurface& dst, const QRect& rect) const {
    if (rect.isEmpty() || !dst.dataManager()) return 0;

    const int pixelSize = bytesPerPixel();
    const int tileW = int(KisTileData::WIDTH);
    const int tileH = int(KisTileData::HEIGHT);
    const int stride = tileW * pixelSize;
    const KoColorSpace* dstSpace = dst.colorSpace();
    if (!dstSpace) return 0;

    int touchedTiles = 0;

    for (const auto& layerPtr : m_layers) {
        const Layer& layer = *layerPtr;
        if (!layer.visible || layer.opacity <= 0.0 || !layer.surface) continue;
        const QRect region = layer.surface->extent().intersected(rect);
        if (region.isEmpty()) continue;

        const KoCompositeOp* op = compositeOpFor(dstSpace, layer.blendMode);
        if (!op) continue;

        KisTiledDataManager* srcDm = layer.surface->dataManager();
        KisTiledDataManager* dstDm = dst.dataManager();

        // Обходим тайлы сеткой 64×64, как это делает композитор Krita: каждый приёмник
        // пишется одним куском (KisTileDataWrapper WRITE), без склейки через границы тайлов.
        const int firstCol = region.left() / tileW;
        const int lastCol = (region.right()) / tileW;
        const int firstRow = region.top() / tileH;
        const int lastRow = (region.bottom()) / tileH;

        QByteArray dstBuf(stride * tileH, 0);
        QByteArray srcBuf(stride * tileH, 0);
        for (int row = firstRow; row <= lastRow; ++row) {
            for (int col = firstCol; col <= lastCol; ++col) {
                const QRect tileRect(col * tileW, row * tileH, tileW, tileH);
                const QRect clip = tileRect.intersected(region);
                if (clip.isEmpty()) continue;

                // Источник читается целиком по тайлу: отсутствующие тайлы дают прозрачный
                // пиксель по умолчанию и в хеш-таблицу не вставляются.
                srcDm->readBytes(reinterpret_cast<quint8*>(srcBuf.data()), tileRect.x(), tileRect.y(),
                                 tileW, tileH, stride);
                dstDm->readBytes(reinterpret_cast<quint8*>(dstBuf.data()), tileRect.x(), tileRect.y(),
                                 tileW, tileH, stride);

                const int localX = clip.x() - tileRect.x();
                const int localY = clip.y() - tileRect.y();
                const int dstOffset = localY * stride + localX * pixelSize;
                op->composite(reinterpret_cast<quint8*>(dstBuf.data()) + dstOffset, stride,
                              reinterpret_cast<const quint8*>(srcBuf.constData()) + dstOffset, stride,
                              nullptr, 0,
                              clip.height(), clip.width(),
                              static_cast<float>(layer.opacity));

                // Запись целого тайла через обёртку Krita: WRITE включает copy-on-write и
                // регистрирует изменение в memento-менеджере приёмника.
                KisTileDataWrapper tw(dstDm, tileRect.x(), tileRect.y(), KisTileDataWrapper::WRITE);
                quint8* out = tw.data();
                for (int tileRow = 0; tileRow < tileH; ++tileRow) {
                    std::memcpy(out + tileRow * stride, dstBuf.constData() + tileRow * stride,
                                size_t(stride));
                }
                ++touchedTiles;
            }
        }
    }
    return touchedTiles;
}

QRect LayerStack::extent() const {
    QRect result;
    for (const auto& layerPtr : m_layers) {
        if (!layerPtr->surface) continue;
        const QRect e = layerPtr->surface->extent();
        if (e.isEmpty()) continue;
        result = result.isNull() ? e : result.united(e);
    }
    return result;
}

QRect LayerStack::dirtyRect() const {
    QRect result;
    for (const auto& layerPtr : m_layers) {
        if (!layerPtr->surface || !layerPtr->visible || layerPtr->opacity <= 0.0) continue;
        const QRect e = layerPtr->surface->extent();
        if (e.isEmpty()) continue;
        result = result.isNull() ? e : result.united(e);
    }
    return result;
}

int LayerStack::totalTiles() const {
    int total = 0;
    for (const auto& layerPtr : m_layers) {
        if (layerPtr->surface) total += layerPtr->surface->tileCount();
    }
    return total;
}

}  // namespace vt
