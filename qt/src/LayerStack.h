// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
// НАШ файл (не из Krita).
//
// Слои холста Qt-порта: стек тайловых слоёв (`vt::TileSurface` поверх
// `KisTiledDataManager`, Блок 6) со сведением в один кадр.
//
// В Krita за это отвечают `KisImage` + дерево нод (`KisNode`/`KisLayer`) +
// `KisAsyncMerger`/`KisProjectionUpdateFlags`: они тянут весь документ, таймлайн,
// маски и пул потоков. В порте пока нет документа (Блок 2 порта — модель PSD),
// поэтому здесь только то, что уже нужно холсту: линейный стек слоёв с видимостью,
// непрозрачностью и режимом наложения, и сведение их в кадр (`toImage`) или в
// тайловый слой (`compositeOnto`).
//
// Что делает Krita, а что мы:
//   * тайлы, copy-on-write, extent, memento — `KisTiledDataManager` (код Krita,
//     Блок 6) внутри каждого `TileSurface`;
//   * композитная операция режима наложения (OVER, multiply, screen, …) —
//     `KoCompositeOp::composite()` пространства RGB8 (код Krita, Блок 8);
//   * обход тайлов и сведение — наш код: в Krita это `KisCompositionUtils` /
//     `KisAsyncMerger` (их замыкание — весь граф нод).
//
// Чтение тайлов идёт через `getReadOnlyTileLazy()` — отсутствующие тайлы не
// создаются (иначе одного чтения хватает, чтобы слой «разросся» пустыми
// тайлами). Запись в приёмник — через `KisTileDataWrapper` (WRITE), как в
// `KisTiledDataManager::writeBytesBody()`.
#pragma once

#include <QHash>
#include <QImage>
#include <QRect>
#include <QString>

#include <memory>
#include <unordered_map>
#include <vector>

class KoColorSpace;
class KoCompositeOp;
class KisTiledDataManager;

namespace vt {

class TileSurface;

/**
 * Стек слоёв холста. Нижний слой — индекс 0, верхний — последний.
 *
 * Каждый слой владеет своим `TileSurface` (свой `KisTiledDataManager`, значит и
 * своя история memento). `id` слоя уникален в пределах стека и не меняется при
 * смене порядка (порядок пока меняется только добавлением сверху/удалением).
 */
class LayerStack {
public:
    struct Layer {
        int id = 0;
        QString name;
        bool visible = true;
        qreal opacity = 1.0;
        /** id режима наложения Krita (`normal` = OVER, `multiply`, `screen`, …). */
        QString blendMode = QStringLiteral("normal");
        std::unique_ptr<TileSurface> surface;
        /** Persistent per-cel pixel buffers; never erased while undo history may reference them. */
        std::unordered_map<int, std::unique_ptr<TileSurface>> celSurfaces;
        /** -1 selects legacy single-layer pixels, 0 is a blank exposure, >0 is a cel buffer ID. */
        int activeCelId = -1;
    };

    LayerStack();
    ~LayerStack();

    LayerStack(const LayerStack&) = delete;
    LayerStack& operator=(const LayerStack&) = delete;

    // --- состав стека -------------------------------------------------------------------
    /** Добавить слой сверху; возвращает его id (> 0). Первый слой становится активным. */
    int addLayer(const QString& name = QString());
    /** Recreate a persisted layer identity while loading a document snapshot. */
    int addLayerWithId(int id, const QString& name);
    void reset();
    /** Remove all layers without creating the default canvas layer. */
    void resetEmpty();
    /** Удалить слой; если удалён активный — активным становится верхний из оставшихся. */
    bool removeLayer(int id);
    /** Переместить слой на соседнюю позицию; порядок остаётся снизу вверх. */
    bool moveLayer(int id, int delta);
    int layerCount() const { return int(m_layers.size()); }
    bool isEmpty() const { return m_layers.empty(); }
    Layer* layerAt(int index);
    const Layer* layerAt(int index) const;
    Layer* layerById(int id);
    const Layer* layerById(int id) const;
    int indexOf(int id) const;
    TileSurface& ensureCelSurface(int layerId, int celId);
    bool setActiveCel(int layerId, int celId);
    int activeCelId(int layerId) const;
    TileSurface* activeSurface(int layerId);
    const TileSurface* activeSurface(int layerId) const;
    const TileSurface* celSurface(int layerId, int celId) const;
    bool copyCelSurface(int layerId, int sourceCelId, int destinationCelId);

    int activeLayerId() const { return m_activeId; }
    bool setActiveLayer(int id);
    Layer* activeLayer();
    const Layer* activeLayer() const;

    // --- свойства слоя ------------------------------------------------------------------
    QString name(int id) const;
    bool setName(int id, const QString& name);

    bool isVisible(int id) const;
    bool setVisible(int id, bool visible);

    qreal opacity(int id) const;
    /** Непрозрачность 0..1; вне диапазона зажимается, NaN отвергается. */
    bool setOpacity(int id, qreal opacity);

    QString blendMode(int id) const;
    /** id режима наложения Krita; неизвестный id допустим — при сведении он даст OVER. */
    bool setBlendMode(int id, const QString& mode);

    // --- сведение -----------------------------------------------------------------------
    /**
     * Кадр холста: видимые слои снизу вверх накладываются на прозрачное изображение
     * `canvasRect` (формат `QImage::Format_ARGB32`, как `TileSurface::toImage`).
     * Неизвестный режим наложения трактуется как OVER (`normal`).
     */
    QImage toImage(const QRect& canvasRect) const;
    /** Render a specific exposure per layer without mutating the active editing cel. */
    QImage toImage(const QRect& canvasRect, const QHash<int, int>& celBuffers) const;

    /**
     * Свести видимые слои в другой тайловый слой (например, во «сплющенный» слой):
     * результат накладывается OVER поверх того, что уже лежит в `dst`, в пределах `rect`.
     * Возвращает число затронутых тайлов приёмника (0 — нечего было сводить).
     */
    int compositeOnto(TileSurface& dst, const QRect& rect) const;

    /** Объединение extent всех слоёв (область, где вообще есть тайлы). */
    QRect extent() const;
    /** Область, которую надо перерисовать при смене видимости/состава: extent видимых слоёв. */
    QRect dirtyRect() const;
    /** Суммарное число тайлов по всем слоям (диагностика). */
    int totalTiles() const;

private:
    /** Композитная операция по id режима; неизвестный id → OVER, без предупреждений Krita. */
    static const KoCompositeOp* compositeOpFor(const KoColorSpace* space, const QString& id);

    std::vector<std::unique_ptr<Layer>> m_layers;
    int m_nextId = 1;
    int m_activeId = -1;
};

}  // namespace vt
