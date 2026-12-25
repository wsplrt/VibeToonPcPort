// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
// НАШ файл (не из Krita).
//
// Тайловый слой холста: `KisTiledDataManager` из Krita (Блок 6) + цветовое
// пространство pigment `KoRgbU8ColorSpace` (RGBA8) и композитная операция
// `KoCompositeOpOver` из pigment. В Krita этой связкой управляет `KisPaintDevice`
// (`libs/image/kis_paint_device.h`), но он тянет весь слой изображения Krita
// (ноды, слои, маски, paintop'ы), поэтому здесь — тонкая обёртка только над тем,
// что нужно холсту и штрихам: прямоугольный буфер в тайлах 64×64, оттиск кисти
// и чтение пикселя.
//
// Что делает Krita, а что мы:
//   * тайлы, хеш-таблица, менеджер данных, своп, extent — код Krita как есть;
//   * цветовое пространство RGBA8, композит OVER и конверсии цвета (`KoColor`,
//     реестр пространств, `KoColorConversionSystem`) — код Krita (Блок 7);
//   * нарезка оттиска на патчи, обход патчей и чтение/запись байтов тайлов —
//     наш код: у Krita это делает `KisPainter` + `KisPaintDevice::pixelData()`,
//     которых в порте пока нет.
#pragma once

#include <QColor>
#include <QImage>
#include <QPoint>
#include <QPointF>
#include <QRect>
#include <QString>

#include <memory>

#include "vt_dither.h"

class KoColor;
class KoColorSpace;
class KisTiledDataManager;

namespace vt {

/**
 * Тайловый слой RGBA8: буфер холста в том же виде, в каком его держит Krita
 * (`KisTiledDataManager`: тайлы 64×64, copy-on-write, extent, своп).
 *
 * Координаты — целые пиксели холста, начало координат в левом верхнем углу.
 */
class TileSurface {
public:
    TileSurface();
    ~TileSurface();

    TileSurface(const TileSurface&) = delete;
    TileSurface& operator=(const TileSurface&) = delete;

    /**
     * Цветовое пространство слоя. С Блока 7 это **пространство из реестра Krita**
     * (`KoColorSpaceRegistry::rgb8()`): владеет им реестр, а не слой.
     */
    const KoColorSpace* colorSpace() const;

    /** Менеджер тайлов Krita: прямой доступ для тестов и диагностики. */
    KisTiledDataManager* dataManager() const;

    /** Область, в которой лежат непустые тайлы (`KisTiledDataManager::extent()`). */
    QRect extent() const;

    /**
     * Дайзеринг Krita (Блок 9). Включается для оттисков, цвет которых пришёл из
     * 16-битного пространства: перевод в 8 бит идёт dither-операцией Krita
     * (`KisDitherOpImpl`, Bayer или blue noise), а не простым округлением — иначе
     * на плавных переходах 8-битного холста видны полосы. Для 8-битных источников
     * дайзеринг ничего не меняет (значения уже точно представимы).
     */
    void setDitheringEnabled(bool enabled);
    bool ditheringEnabled() const;
    void setDitherKind(vt::DitherKind kind);
    vt::DitherKind ditherKind() const;

    /** Сколько тайлов сейчас выделено под слой (всего и «грязных»). */
    int tileCount() const;
    /** Заполненные пиксели: ширина × высота extent, без служебных краёв тайлов. */
    qint64 paintedPixels() const;

    /** Залить прямоугольник цветом (по умолчанию — прозрачным). */
    void clear(const QRect& rect, const QColor& color = QColor(0, 0, 0, 0));
    void clearAll();
    /** Copy pixels and layer paint metadata into a persistent cel buffer. */
    void copyPixelsFrom(const TileSurface& source);
    /** Replace pixels with an ARGB image placed at an explicit canvas origin. */
    bool loadImage(const QImage& image, const QPoint& origin = QPoint());
    /** Write an ARGB32 region without clearing other tiles; participates in active mementos. */
    bool writeImage(const QImage& image, const QPoint& origin, const QRect& imageRect);

    /**
     * Оттиск кисти: круг радиусом `radius` в точке `pos`, цвет `color`,
     * непрозрачность `opacity` (0..1). Оттиск режется на патчи размером с тайл
     * (`kis_paintop_utils`), каждый патч композитится операцией OVER pigment.
     *
     * Возвращает число затронутых патчей (0 — оттиск вне слоя).
     */
    int stampDab(const QPointF& pos, qreal radius, const QColor& color, qreal opacity, qreal hardness = 1.0,
                 const QImage* clipMask = nullptr, const QPoint& clipMaskOrigin = QPoint(), bool alphaLock = false);

    /**
     * То же, но цветом `KoColor` из любого пространства Krita: перед композитом цвет
     * конвертируется в пространство слоя (`KoColor::convertTo`, система конверсий Krita).
     * Если пространство цвета совпадает со слоем, конверсии не происходит.
     */
    int stampDab(const QPointF& pos, qreal radius, const KoColor& color, qreal opacity, qreal hardness = 1.0,
                 const QImage* clipMask = nullptr, const QPoint& clipMaskOrigin = QPoint(), bool alphaLock = false);
    /** Smear source pixels from fromPos along toPos inside a circular brush footprint. */
    int smudgeDab(const QPointF& fromPos, const QPointF& toPos, qreal radius, qreal strength,
                  qreal length = 1.0);

    /** Пиксель слоя (для тестов и строки состояния). */
    QColor pixelAt(int x, int y) const;

    /**
     * Кадр для вывода на экран: прямоугольник холста `canvasRect` как изображение.
     * Пиксели читаются из тайлов Krita (`KisTiledDataManager::readBytes`), всё за
     * пределами `extent()` остаётся прозрачным. Формат — `QImage::Format_ARGB32`:
     * у RGBA8 Krita байты идут в порядке B, G, R, A, а это и есть раскладка ARGB32
     * на little-endian (Windows x64), поэтому изображение копируется без пересчёта каналов.
     */
    QImage toImage(const QRect& canvasRect) const;

    /**
     * Режим наложения оттисков по id Krita: `COMPOSITE_OVER` = `"normal"`,
     * `COMPOSITE_MULT` = `"multiply"`, `COMPOSITE_SCREEN` = `"screen"`, … С Блока 8
     * пространство слоя знает весь generic-набор Krita. Неизвестный id — false,
     * режим остаётся прежним (Krita иначе молча подставляет OVER).
     */
    bool setCompositeOp(const QString& id);
    QString compositeOpId() const;

    /** Прямоугольник оттиска в координатах холста — по нему холст перерисовывает только грязь. */
    static QRect dabRect(const QPointF& pos, qreal radius);

    /** Краткая сводка: тайлы, патчи, размер. */
    QString summary() const;

    /** Сколько патчей поставил последний `stampDab()` (диагностика). */
    int lastDabPatches() const;
    /** Monotonic pixel revision used by per-cel render caches, including Undo/Redo. */
    quint64 revision() const;
    void touch();

private:
    struct Private;
    std::unique_ptr<Private> d;
};

}  // namespace vt
