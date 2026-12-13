#include "TileSurface.h"

#include "KoColor.h"
#include "KoColorSpace.h"
#include "KoColorSpaceRegistry.h"

// [Блок 8, наш файл] ICC-слой на lcms2: конверсия цвета кисти в пространство слоя
// идёт через него, если он собран; иначе — «простой» движок Krita.
#include "vt_icc.h"
#include "KoCompositeOp.h"
#include "KoCompositeOpRegistry.h"
#include "kis_tile_data.h"
#include "kis_tiled_data_manager.h"

#include <QByteArray>
#include <QSize>
#include <QVector>

#include <cmath>

namespace {

/**
 * Нарезка прямоугольника на патчи (замена `KritaUtils::splitRectIntoPatches`).
 *
 * [Блок 6, наше отклонение от upstream] `krita_utils.cpp` в порт не копировался: его
 * замыкание — половина `libs/global` (KisRegion, KisBezierUtils, работа с регионами
 * выделения и т.п.). Нужна из него ровно одна функция — нарезка на патчи, поэтому она
 * повторена здесь дословно по смыслу: сетка с шагом `patchSize`, последние патчи
 * обрезаются по границе прямоугольника.
 */
QVector<QRect> splitRectIntoPatches(const QRect& rect, const QSize& patchSize) {
    QVector<QRect> patches;
    if (rect.isEmpty() || patchSize.isEmpty()) return patches;

    // Сетка патчей привязана к началу координат (как у Krita): иначе патч, начатый от угла
    // прямоугольника, не совпал бы с границей тайла и «нарезки по тайлам» не было бы.
    const int patchWidth = patchSize.width();
    const int patchHeight = patchSize.height();
    const auto floorTo = [](int value, int step) {
        const int remainder = value % step;
        return value - (remainder < 0 ? remainder + step : remainder);
    };

    const int startX = floorTo(rect.left(), patchWidth);
    const int startY = floorTo(rect.top(), patchHeight);

    for (int y = startY; y <= rect.bottom(); y += patchHeight) {
        for (int x = startX; x <= rect.right(); x += patchWidth) {
            patches.append(QRect(x, y, patchWidth, patchHeight).intersected(rect));
        }
    }
    return patches;
}

/** Маска круга: значение 0..255 для каждого пикселя патча (наша функция). */
QByteArray makeDabMask(const QRect& patch, const QPointF& center, qreal radius) {
    QByteArray mask(patch.width() * patch.height(), 0);
    const qreal radiusSquared = radius * radius;

    for (int row = 0; row < patch.height(); ++row) {
        for (int col = 0; col < patch.width(); ++col) {
            const qreal dx = patch.x() + col + 0.5 - center.x();
            const qreal dy = patch.y() + row + 0.5 - center.y();
            const qreal distanceSquared = dx * dx + dy * dy;
            if (distanceSquared > radiusSquared) continue;

            // Мягкий край в один пиксель, как у круглого оттиска Krita.
            const qreal edge = radius - std::sqrt(distanceSquared);
            const qreal coverage = qBound<qreal>(0.0, edge, 1.0);
            mask[row * patch.width() + col] = static_cast<char>(qRound(coverage * 255.0));
        }
    }
    return mask;
}

}  // namespace

namespace vt {

struct TileSurface::Private {
    // Пространство принадлежит реестру Krita — слой его не удаляет и не меняет.
    const KoColorSpace* colorSpace = nullptr;
    const KoCompositeOp* op = nullptr;
    // id операции OVER в Krita — "normal" (KoCompositeOpRegistry::COMPOSITE_OVER).
    QString opId = COMPOSITE_OVER;
    KisTiledDataManager* manager = nullptr;
    int lastPatches = 0;
    int totalPatches = 0;
};

TileSurface::TileSurface()
    : d(new Private) {
    // Блок 7: цветовое пространство берём из настоящего реестра Krita — RGBA8 («RGB (8-bit
    // integer/channel, unmanaged)»). Пространства и профили создаёт и держит реестр;
    // операция OVER у пространства уже зарегистрирована (vtAddBasicCompositeOps).
    d->colorSpace = KoColorSpaceRegistry::instance()->rgb8();
    Q_ASSERT(d->colorSpace);
    d->op = d->colorSpace->compositeOp(COMPOSITE_OVER);
    Q_ASSERT(d->op);

    // Тайлы Krita: менеджер данных хранит пиксели в тайлах 64×64 с copy-on-write.
    const quint8 transparent[4] = {0, 0, 0, 0};
    d->manager = new KisTiledDataManager(4, transparent);
}

TileSurface::~TileSurface() {
    delete d->manager;
    // Пространство и его операции принадлежат реестру — удалять их нельзя.
}

const KoColorSpace* TileSurface::colorSpace() const {
    return d->colorSpace;
}

KisTiledDataManager* TileSurface::dataManager() const {
    return d->manager;
}

QRect TileSurface::extent() const {
    return d->manager->extent();
}

int TileSurface::tileCount() const {
    // У KisTiledDataManager нет публичного счётчика тайлов (в Krita его спрашивает
    // только отладочный дамп), поэтому считаем по extent: столько тайлов покрывают слой.
    const QRect rc = d->manager->extent();
    if (rc.isEmpty()) return 0;
    const int tilesX = (rc.width() + KisTileData::WIDTH - 1) / KisTileData::WIDTH;
    const int tilesY = (rc.height() + KisTileData::HEIGHT - 1) / KisTileData::HEIGHT;
    return tilesX * tilesY;
}

qint64 TileSurface::paintedPixels() const {
    const QRect rc = d->manager->extent();
    return rc.isEmpty() ? 0 : static_cast<qint64>(rc.width()) * rc.height();
}

void TileSurface::clear(const QRect& rect, const QColor& color) {
    quint8 pixel[4] = {0, 0, 0, 0};
    if (color.alpha() > 0) d->colorSpace->fromQColor(color, pixel);
    d->manager->clear(rect, pixel);
}

void TileSurface::clearAll() {
    d->manager->clear();
    d->lastPatches = 0;
    d->totalPatches = 0;
}

int TileSurface::stampDab(const QPointF& pos, qreal radius, const QColor& color, qreal opacity) {
    return stampDab(pos, radius, KoColor(color, d->colorSpace), opacity);
}

int TileSurface::stampDab(const QPointF& pos, qreal radius, const KoColor& color, qreal opacity) {
    if (radius <= 0.0) radius = 1.0;
    opacity = qBound<qreal>(0.0, opacity, 1.0);
    if (opacity <= 0.0) return 0;

    // Тот же прямоугольник, что отдаёт TileSurface::dabRect(): по нему холст знает,
    // какую область экрана перерисовать после оттиска.
    const QRect dabBounds = TileSurface::dabRect(pos, radius);

    // Оттиск режется на патчи размером с тайл — ровно как Krita режет работу по патчам
    // (kis_paintop_utils: splitAndFilterDabRect), чтобы работать с одним тайлом за раз.
    const QVector<QRect> patches =
        splitRectIntoPatches(dabBounds, QSize(KisTileData::WIDTH, KisTileData::HEIGHT));

    // Цвет приходит из любого пространства Krita (Блок 7): приводим его к пространству
    // слоя. Для совпадающего пространства это копирование пикселя; иначе сначала
    // пробуем ICC-слой (lcms2, Блок 8) — он точнее для Lab↔RGB, — и только если пара
    // пространств им не поддержана, откатываемся на систему конверсий Krita.
    KoColor surfaceColor(d->colorSpace);
    if (color.colorSpace() != d->colorSpace) {
        bool converted = false;
        if (vt::iccSupports(color.colorSpace(), d->colorSpace)) {
            converted = vt::iccConvertPixelsTo(color.colorSpace(), color.data(),
                                               d->colorSpace, surfaceColor.data(), 1);
        }
        if (!converted) {
            surfaceColor = color;
            surfaceColor.convertTo(d->colorSpace);
        }
    } else {
        surfaceColor = color;
    }

    const quint8* pixel = surfaceColor.data();

    int touched = 0;

    for (const QRect& patch : patches) {
        QByteArray mask = makeDabMask(patch, pos, radius);
        bool emptyMask = true;
        for (char value : mask) {
            if (value != 0) { emptyMask = false; break; }
        }
        if (emptyMask) continue;

        const int width = patch.width();
        const int height = patch.height();
        const int stride = width * 4;

        QByteArray dst(stride * height, 0);
        d->manager->readBytes(reinterpret_cast<quint8*>(dst.data()), patch.x(), patch.y(), width, height, stride);

        // Источник — сплошной цвет патча; маску даёт круг оттиска.
        QByteArray src(stride * height, 0);
        for (int row = 0; row < height; ++row) {
            for (int col = 0; col < width; ++col) {
                std::memcpy(src.data() + row * stride + col * 4, pixel, 4);
            }
        }

        d->op->composite(reinterpret_cast<quint8*>(dst.data()), stride,
                             reinterpret_cast<const quint8*>(src.constData()), stride,
                             reinterpret_cast<const quint8*>(mask.constData()), width,
                             height, width,
                             static_cast<float>(opacity));

        d->manager->writeBytes(reinterpret_cast<const quint8*>(dst.constData()), patch.x(), patch.y(),
                               width, height, stride);
        ++touched;
    }

    d->lastPatches = touched;
    d->totalPatches += touched;
    return touched;
}

QRect TileSurface::dabRect(const QPointF& pos, qreal radius) {
    if (radius <= 0.0) radius = 1.0;
    const int diameter = static_cast<int>(std::ceil(radius)) * 2 + 1;
    return QRect(static_cast<int>(std::floor(pos.x())) - diameter / 2,
                 static_cast<int>(std::floor(pos.y())) - diameter / 2, diameter, diameter);
}

QImage TileSurface::toImage(const QRect& canvasRect) const {
    QImage image(canvasRect.size(), QImage::Format_ARGB32);
    image.fill(Qt::transparent);
    const QRect clipped = canvasRect.intersected(d->manager->extent());
    if (clipped.isEmpty()) return image;

    const int width = clipped.width();
    const int height = clipped.height();
    const int stride = width * 4;
    QByteArray bytes(stride * height, 0);
    d->manager->readBytes(reinterpret_cast<quint8*>(bytes.data()), clipped.x(), clipped.y(),
                          width, height, stride);

    const int offsetX = clipped.x() - canvasRect.x();
    const int offsetY = clipped.y() - canvasRect.y();
    for (int row = 0; row < height; ++row) {
        std::memcpy(image.scanLine(offsetY + row) + offsetX * 4,
                    bytes.constData() + row * stride, static_cast<size_t>(stride));
    }
    return image;
}

bool TileSurface::setCompositeOp(const QString& id) {
    const KoCompositeOp* op = d->colorSpace->compositeOp(id);
    // Неизвестный id Krita подменяет на OVER («Asking for nonexistent composite operation»),
    // поэтому сверяем ещё и id операции — иначе опечатка молча включала бы OVER.
    if (!op || op->id() != id) return false;
    d->op = op;
    d->opId = id;
    return true;
}

QString TileSurface::compositeOpId() const {
    return d->opId;
}

QColor TileSurface::pixelAt(int x, int y) const {
    // Вне extent() тайлов нет: `readBytes` туда не пишет, поэтому отвечаем прозрачным.
    if (!d->manager->extent().contains(x, y)) return QColor(0, 0, 0, 0);
    quint8 pixel[4] = {0, 0, 0, 0};
    d->manager->readBytes(pixel, x, y, 1, 1, 4);

    QColor color;
    d->colorSpace->toQColor(pixel, &color);
    return color;
}

QString TileSurface::summary() const {
    const QRect rc = d->manager->extent();
    return QStringLiteral("тайлы %1×%2: %3 шт., extent %4×%5, патчей за штрих %6")
        .arg(KisTileData::WIDTH)
        .arg(KisTileData::HEIGHT)
        .arg(tileCount())
        .arg(rc.width())
        .arg(rc.height())
        .arg(d->totalPatches);
}

int TileSurface::lastDabPatches() const {
    return d->lastPatches;
}

}  // namespace vt
