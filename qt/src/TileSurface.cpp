// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "TileSurface.h"

#include "KoColor.h"
#include "KoColorModelStandardIds.h"
#include "KoColorSpace.h"
#include "KoColorSpaceRegistry.h"

// [Блок 8, наш файл] ICC-слой на lcms2: конверсия цвета кисти в пространство слоя
// идёт через него, если он собран; иначе — «простой» движок Krita.
#include "vt_dither.h"
#include "vt_icc.h"
#include "KoCompositeOp.h"
#include "KoCompositeOpRegistry.h"
#include "kis_tile_data.h"
#include "kis_tiled_data_manager.h"

#include <QByteArray>
#include <QPainter>
#include <QPainterPath>
#include <QSize>
#include <QVector>

#include <algorithm>
#include <cmath>
#include <cstring>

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
QByteArray makeDabMask(const QRect& patch, const QPointF& center, qreal radius, qreal hardness) {
    QByteArray mask(patch.width() * patch.height(), 0);
    const qreal radiusSquared = radius * radius;
    hardness = qBound<qreal>(0.0, hardness, 1.0);
    const qreal innerRadius = radius * hardness;

    for (int row = 0; row < patch.height(); ++row) {
        for (int col = 0; col < patch.width(); ++col) {
            const qreal dx = patch.x() + col + 0.5 - center.x();
            const qreal dy = patch.y() + row + 0.5 - center.y();
            const qreal distanceSquared = dx * dx + dy * dy;
            if (distanceSquared > radiusSquared) continue;

            // Hardness controls the radial falloff; retain one-pixel antialiasing at the edge.
            const qreal distance = std::sqrt(distanceSquared);
            const qreal falloff = qMax<qreal>(1.0, radius - innerRadius);
            const qreal coverage = qBound<qreal>(0.0, (radius - distance) / falloff, 1.0);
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
    // [Блок 9] дайзеринг Krita при переводе цвета из 16 бит в 8 бит.
    const KoColorSpace* rgb16 = nullptr;
    bool dithering = false;
    vt::DitherKind ditherKind = vt::DitherKind::Bayer;
    int lastPatches = 0;
    int totalPatches = 0;
    quint64 revision = 0;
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

    // Пространство RGBA16 из того же реестра: нужно как источник для dither-операций
    // Krita (16 бит → 8 бит). Оно уже создано реестром при инициализации.
    d->rgb16 = KoColorSpaceRegistry::instance()->rgb16();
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
    ++d->revision;
}

void TileSurface::clearAll() {
    d->manager->clear();
    d->lastPatches = 0;
    d->totalPatches = 0;
    ++d->revision;
}

bool TileSurface::loadImage(const QImage& source, const QPoint& origin) {
    if (source.isNull() || source.width() <= 0 || source.height() <= 0) return false;
    const QImage image = source.convertToFormat(QImage::Format_ARGB32);
    clearAll();
    return writeImage(image, origin, image.rect());
}

bool TileSurface::writeImage(const QImage& source, const QPoint& origin, const QRect& imageRect) {
    if (source.isNull() || imageRect.isEmpty() || !source.rect().contains(imageRect)) return false;
    const QImage image = source.format() == QImage::Format_ARGB32
        ? source : source.convertToFormat(QImage::Format_ARGB32);
    const int stride = imageRect.width() * 4;
    for (int row = 0; row < imageRect.height(); ++row) {
        d->manager->writeBytes(image.constScanLine(imageRect.y() + row) + imageRect.x() * 4,
                               origin.x() + imageRect.x(), origin.y() + imageRect.y() + row,
                               imageRect.width(), 1, stride);
    }
    ++d->revision;
    return true;
}

void TileSurface::copyPixelsFrom(const TileSurface& source) {
    clearAll();
    const QRect extent = source.extent();
    if (!extent.isEmpty()) {
        const int stride = extent.width() * 4;
        QByteArray bytes(stride * extent.height(), 0);
        source.dataManager()->readBytes(reinterpret_cast<quint8*>(bytes.data()), extent.x(), extent.y(),
                                        extent.width(), extent.height(), stride);
        d->manager->writeBytes(reinterpret_cast<const quint8*>(bytes.constData()), extent.x(), extent.y(),
                                extent.width(), extent.height(), stride);
    }
    d->dithering = source.ditheringEnabled();
    d->ditherKind = source.ditherKind();
    setCompositeOp(source.compositeOpId());
    ++d->revision;
}

int TileSurface::stampDab(const QPointF& pos, qreal radius, const QColor& color, qreal opacity, qreal hardness,
                           const QImage* clipMask, const QPoint& clipMaskOrigin, bool alphaLock) {
    return stampDab(pos, radius, KoColor(color, d->colorSpace), opacity, hardness, clipMask, clipMaskOrigin, alphaLock);
}

int TileSurface::stampDab(const QPointF& pos, qreal radius, const KoColor& color, qreal opacity, qreal hardness,
                           const QImage* clipMask, const QPoint& clipMaskOrigin, bool alphaLock) {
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

    // [Блок 9] Дайзеринг Krita. Работает только когда цвет пришёл из 16-битного
    // пространства: тогда у перевода в 8 бит есть дробная часть, которую и раскладывает
    // маска `KisDitherMaths`. Для 8-битного источника значения представимы точно, и
    // операция Krita DITHER_NONE/BAYER их не меняет (это её штатное свойство).
    const bool useDithering = d->dithering && d->rgb16
        && color.colorSpace()
        && color.colorSpace()->colorDepthId() == Integer16BitsColorDepthID;

    KoColor color16(d->rgb16 ? d->rgb16 : d->colorSpace);
    if (useDithering) {
        // Цвет оттиска в RGBA16 — источник для dither-операции.
        color16 = KoColor(color, d->rgb16);
    }

    int touched = 0;

    for (const QRect& patch : patches) {
        QByteArray mask = makeDabMask(patch, pos, radius, hardness);
        if (clipMask && !clipMask->isNull()) {
            for (int row = 0; row < patch.height(); ++row) {
                auto* coverage = reinterpret_cast<quint8*>(mask.data()) + row * patch.width();
                const int canvasY = patch.y() + row;
                for (int col = 0; col < patch.width(); ++col) {
                    const int canvasX = patch.x() + col;
                    const int mx = canvasX - clipMaskOrigin.x();
                    const int my = canvasY - clipMaskOrigin.y();
                    int selected = 0;
                    if (mx >= 0 && my >= 0 && mx < clipMask->width() && my < clipMask->height()) {
                        selected = clipMask->format() == QImage::Format_Grayscale8
                            ? clipMask->constScanLine(my)[mx] : qAlpha(clipMask->pixel(mx, my));
                    }
                    coverage[col] = static_cast<quint8>((coverage[col] * selected + 127) / 255);
                }
            }
        }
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

        // Источник — цвет патча (с дайзерингом — построчно), маску даёт круг оттиска.
        QByteArray src(stride * height, 0);
        bool dithered = false;
        if (useDithering) {
            QByteArray src16Row(width * 8, 0);
            for (int col = 0; col < width; ++col) {
                std::memcpy(src16Row.data() + col * 8, color16.data(), 8);
            }
            dithered = true;
            for (int row = 0; row < height; ++row) {
                if (!vt::ditherRowRgba16ToRgba8(d->rgb16, reinterpret_cast<const quint8*>(src16Row.constData()),
                                                width * 8, reinterpret_cast<quint8*>(src.data()) + row * stride,
                                                stride, patch.x(), patch.y() + row, width, d->ditherKind)) {
                    dithered = false;
                    break;
                }
            }
        }
        if (!dithered) {
            for (int row = 0; row < height; ++row) {
                for (int col = 0; col < width; ++col) {
                    std::memcpy(src.data() + row * stride + col * 4, pixel, 4);
                }
            }
        }

        const QByteArray originalDst = alphaLock ? dst : QByteArray();
        d->op->composite(reinterpret_cast<quint8*>(dst.data()), stride,
                             reinterpret_cast<const quint8*>(src.constData()), stride,
                             reinterpret_cast<const quint8*>(mask.constData()), width,
                             height, width,
                             static_cast<float>(opacity));
        if (alphaLock) {
            // Keep the composite's color result but restore prior coverage through the color-space
            // codec (not guessed byte channels); transparent pixels stay empty as in Compose.
            auto* output = reinterpret_cast<quint8*>(dst.data());
            const auto* before = reinterpret_cast<const quint8*>(originalDst.constData());
            const int pixelCount = width * height;
            for (int index = 0; index < pixelCount; ++index) {
                QColor beforeColor, outputColor;
                d->colorSpace->toQColor(before + index * 4, &beforeColor);
                if (beforeColor.alpha() == 0) {
                    std::memset(output + index * 4, 0, 4);
                    continue;
                }
                d->colorSpace->toQColor(output + index * 4, &outputColor);
                outputColor.setAlpha(beforeColor.alpha());
                d->colorSpace->fromQColor(outputColor, output + index * 4);
            }
        }

        d->manager->writeBytes(reinterpret_cast<const quint8*>(dst.constData()), patch.x(), patch.y(),
                               width, height, stride);
        ++touched;
    }

    d->lastPatches = touched;
    d->totalPatches += touched;
    if (touched > 0) ++d->revision;
    return touched;
}

int TileSurface::smudgeDab(const QPointF& fromPos, const QPointF& toPos, qreal radius, qreal strength,
                           qreal length) {
    if (!std::isfinite(strength) || strength <= 0.0 || (toPos - fromPos).isNull()) return 0;
    strength = qBound<qreal>(0.0, strength, 1.0);
    length = std::clamp(std::isfinite(length) ? length : qreal(1.0), qreal(0.1), qreal(5.0));
    if (radius <= 0.0) radius = 1.0;
    const QPointF delta = (toPos - fromPos) * length;
    const QPointF sourcePos = toPos - delta;
    const QRect sourceRect = dabRect(sourcePos, radius);
    const QRect targetRect = dabRect(toPos, radius);
    const QRect bounds = sourceRect.united(targetRect);
    if (bounds.isEmpty() || qint64(bounds.width()) * bounds.height() > 4 * 1024 * 1024) return 0;

    // Snapshot first: each destination sample reads the cel as it was before this dab, not
    // pixels already overwritten earlier in the same loop. This keeps smearing deterministic.
    const QImage before = toImage(bounds);
    QImage after = before.copy();
    QPainter painter(&after);
    painter.setRenderHint(QPainter::Antialiasing, true);
    painter.setOpacity(strength);
    painter.setCompositionMode(QPainter::CompositionMode_SourceOver);
    QPainterPath footprint;
    const QPointF localTarget = toPos - QPointF(bounds.topLeft());
    footprint.addEllipse(localTarget, radius, radius);
    painter.setClipPath(footprint);
    painter.drawImage(delta, before);
    painter.end();

    const QRect localTargetRect = targetRect.translated(-bounds.topLeft()).intersected(after.rect());
    if (localTargetRect.isEmpty() || !writeImage(after, bounds.topLeft(), localTargetRect)) return 0;
    d->lastPatches = splitRectIntoPatches(targetRect, QSize(KisTileData::WIDTH, KisTileData::HEIGHT)).size();
    d->totalPatches += d->lastPatches;
    return 1;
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

void TileSurface::setDitheringEnabled(bool enabled) {
    d->dithering = enabled;
    if (enabled && d->rgb16) {
        // Регистрируем стандартные dither-операции Krita на 16-битном пространстве —
        // ровно то, что делает addStandardDitherOps<KoBgrU16Traits>() в Krita.
        vt::ensureDitherOps(d->rgb16);
    }
}

bool TileSurface::ditheringEnabled() const {
    return d->dithering;
}

void TileSurface::setDitherKind(vt::DitherKind kind) {
    d->ditherKind = kind;
}

vt::DitherKind TileSurface::ditherKind() const {
    return d->ditherKind;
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

quint64 TileSurface::revision() const { return d->revision; }
void TileSurface::touch() { ++d->revision; }

}  // namespace vt
