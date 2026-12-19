// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "ProjectIO.h"

#include <QBuffer>
#include <QDir>
#include <QDataStream>
#include <QFile>
#include <QFileInfo>
#include <QImage>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QProcess>
#include <QSaveFile>
#include <QStandardPaths>
#include <QTemporaryDir>
#include <QSet>

#include <algorithm>
#include <cmath>
#include <limits>
#include <unordered_map>

#include "TileSurface.h"

namespace vt {
namespace {

void fail(QString* error, const QString& text) { if (error) *error = text; }

quint32 zipCrc32(const QByteArray& bytes) {
    quint32 crc = 0xffffffffu;
    for (const unsigned char byte : bytes) {
        crc ^= byte;
        for (int bit = 0; bit < 8; ++bit)
            crc = (crc >> 1) ^ (0xedb88320u & quint32(-qint32(crc & 1u)));
    }
    return crc ^ 0xffffffffu;
}

QJsonObject encodeSurface(const TileSurface& surface) {
    QJsonObject object;
    const QRect extent = surface.extent();
    if (extent.isEmpty()) return object;
    QByteArray png;
    QBuffer buffer(&png);
    buffer.open(QIODevice::WriteOnly);
    if (!surface.toImage(extent).save(&buffer, "PNG")) return object;
    object.insert(QStringLiteral("x"), extent.x());
    object.insert(QStringLiteral("y"), extent.y());
    object.insert(QStringLiteral("png"), QString::fromLatin1(png.toBase64()));
    return object;
}

struct DecodedSurface {
    bool present = false;
    QPoint origin;
    QImage image;
};

bool decodeSurface(const QJsonObject& object, DecodedSurface& out) {
    if (object.isEmpty()) return true;
    const QByteArray bytes = QByteArray::fromBase64(object.value(QStringLiteral("png")).toString().toLatin1());
    if (bytes.isEmpty() || !out.image.loadFromData(bytes, "PNG")) return false;
    out.origin = QPoint(object.value(QStringLiteral("x")).toInt(), object.value(QStringLiteral("y")).toInt());
    out.present = true;
    return true;
}

QRect projectExtent(const LayerStack& layers) {
    QRect bounds;
    for (int i = 0; i < layers.layerCount(); ++i) {
        const LayerStack::Layer* layer = layers.layerAt(i);
        if (!layer) continue;
        if (!layer->surface->extent().isEmpty()) bounds = bounds.isNull() ? layer->surface->extent() : bounds.united(layer->surface->extent());
        for (const auto& entry : layer->celSurfaces) {
            const QRect extent = entry.second->extent();
            if (!extent.isEmpty()) bounds = bounds.isNull() ? extent : bounds.united(extent);
        }
    }
    return bounds.isNull() ? QRect(0, 0, 1, 1) : bounds;
}

} // namespace

bool ProjectIO::saveProject(const QString& path, const LayerStack& layers,
                            const TimelineModel& timeline, const OnionSkinSettings& onion,
                            QString* error, const BrushPreset* brushPreset,
                            const QColor* paintColor) {
    if (layers.layerCount() < 1) { fail(error, QStringLiteral("Нельзя сохранить проект без слоёв")); return false; }
    QJsonObject root;
    root.insert(QStringLiteral("format"), QStringLiteral("vibetoon.qt-project"));
    root.insert(QStringLiteral("version"), 1);
    root.insert(QStringLiteral("activeLayerId"), layers.activeLayerId());
    QJsonArray layerArray;
    for (int i = 0; i < layers.layerCount(); ++i) {
        const LayerStack::Layer* layer = layers.layerAt(i);
        QJsonObject object;
        object.insert(QStringLiteral("id"), layer->id);
        object.insert(QStringLiteral("name"), layer->name);
        object.insert(QStringLiteral("visible"), layer->visible);
        object.insert(QStringLiteral("opacity"), layer->opacity);
        object.insert(QStringLiteral("blendMode"), layer->blendMode);
        object.insert(QStringLiteral("activeCelId"), layer->activeCelId);
        object.insert(QStringLiteral("surface"), encodeSurface(*layer->surface));
        QJsonArray cels;
        for (const auto& entry : layer->celSurfaces) {
            QJsonObject cel;
            cel.insert(QStringLiteral("id"), entry.first);
            cel.insert(QStringLiteral("surface"), encodeSurface(*entry.second));
            cels.append(cel);
        }
        object.insert(QStringLiteral("cels"), cels);
        layerArray.append(object);
    }
    root.insert(QStringLiteral("layers"), layerArray);
    root.insert(QStringLiteral("timeline"), timeline.toJson());
    QJsonObject onionObject;
    onionObject.insert(QStringLiteral("enabled"), onion.enabled);
    onionObject.insert(QStringLiteral("before"), onion.before);
    onionObject.insert(QStringLiteral("after"), onion.after);
    onionObject.insert(QStringLiteral("opacity"), onion.opacity);
    onionObject.insert(QStringLiteral("falloff"), onion.falloff);
    onionObject.insert(QStringLiteral("previousTint"), static_cast<qint64>(onion.previousTint));
    onionObject.insert(QStringLiteral("nextTint"), static_cast<qint64>(onion.nextTint));
    onionObject.insert(QStringLiteral("keyframesOnly"), onion.keyframesOnly);
    root.insert(QStringLiteral("onionSkin"), onionObject);
    if (brushPreset) root.insert(QStringLiteral("brushPresetXml"), brushPreset->toXml());
    if (paintColor) root.insert(QStringLiteral("paintColor"), paintColor->name(QColor::HexArgb));

    QSaveFile file(path);
    if (!file.open(QIODevice::WriteOnly)) { fail(error, file.errorString()); return false; }
    const QByteArray data = QJsonDocument(root).toJson(QJsonDocument::Indented);
    if (file.write(data) != data.size() || !file.commit()) { fail(error, file.errorString()); return false; }
    return true;
}

bool ProjectIO::loadProject(const QString& path, LayerStack& layers, TimelineModel& timeline,
                            OnionSkinSettings& onion, int* activeLayerId, QString* error,
                            BrushPreset* brushPreset, QColor* paintColor) {
    QFile file(path);
    if (!file.open(QIODevice::ReadOnly)) { fail(error, file.errorString()); return false; }
    QJsonParseError parseError;
    const QJsonDocument document = QJsonDocument::fromJson(file.readAll(), &parseError);
    if (parseError.error != QJsonParseError::NoError || !document.isObject()) {
        fail(error, QStringLiteral("Файл проекта повреждён: %1").arg(parseError.errorString())); return false;
    }
    const QJsonObject root = document.object();
    if (root.value(QStringLiteral("format")).toString() != QLatin1String("vibetoon.qt-project") ||
        root.value(QStringLiteral("version")).toInt() != 1 || !root.value(QStringLiteral("layers")).isArray()) {
        fail(error, QStringLiteral("Неподдерживаемый формат проекта")); return false;
    }
    const bool hasBrushPreset = root.contains(QStringLiteral("brushPresetXml"));
    BrushPreset parsedBrush;
    if (hasBrushPreset && (!root.value(QStringLiteral("brushPresetXml")).isString() ||
                           !parsedBrush.fromXml(root.value(QStringLiteral("brushPresetXml")).toString()))) {
        fail(error, QStringLiteral("Некорректные настройки кисти в проекте")); return false;
    }
    const bool hasPaintColor = root.contains(QStringLiteral("paintColor"));
    const QColor parsedPaintColor(root.value(QStringLiteral("paintColor")).toString());
    if (hasPaintColor && (!root.value(QStringLiteral("paintColor")).isString() || !parsedPaintColor.isValid())) {
        fail(error, QStringLiteral("Некорректный цвет кисти в проекте")); return false;
    }

    struct LoadedLayer {
        int oldId = 0, activeCel = -1;
        QString name, blend;
        bool visible = true;
        qreal opacity = 1.0;
        DecodedSurface base;
        std::vector<std::pair<int, DecodedSurface>> cels;
    };
    std::vector<LoadedLayer> loaded;
    QHash<int, int> remap;
    QSet<int> seenLayerIds;
    const QJsonArray layerArray = root.value(QStringLiteral("layers")).toArray();
    if (layerArray.isEmpty()) { fail(error, QStringLiteral("В проекте нет слоёв")); return false; }
    for (const QJsonValue& value : layerArray) {
        if (!value.isObject()) { fail(error, QStringLiteral("Некорректное описание слоя")); return false; }
        const QJsonObject object = value.toObject();
        LoadedLayer layer;
        layer.oldId = object.value(QStringLiteral("id")).toInt(0);
        if (layer.oldId <= 0 || layer.oldId == std::numeric_limits<int>::max() || seenLayerIds.contains(layer.oldId)) {
            fail(error, QStringLiteral("Повторный или неверный ID слоя")); return false;
        }
        seenLayerIds.insert(layer.oldId);
        remap.insert(layer.oldId, layer.oldId);
        layer.name = object.value(QStringLiteral("name")).toString();
        layer.visible = object.value(QStringLiteral("visible")).toBool(true);
        layer.opacity = object.value(QStringLiteral("opacity")).toDouble(1.0);
        layer.blend = object.value(QStringLiteral("blendMode")).toString(QStringLiteral("normal"));
        layer.activeCel = object.value(QStringLiteral("activeCelId")).toInt(-1);
        if (!std::isfinite(layer.opacity) || layer.opacity < 0.0 || layer.opacity > 1.0 || layer.activeCel < -1 ||
            !decodeSurface(object.value(QStringLiteral("surface")).toObject(), layer.base)) {
            fail(error, QStringLiteral("Некорректные свойства или пиксели слоя")); return false;
        }
        QSet<int> celIds;
        for (const QJsonValue& celValue : object.value(QStringLiteral("cels")).toArray()) {
            if (!celValue.isObject()) { fail(error, QStringLiteral("Некорректный cel")); return false; }
            const QJsonObject celObject = celValue.toObject();
            const int id = celObject.value(QStringLiteral("id")).toInt(0);
            DecodedSurface surface;
            if (id <= 0 || celIds.contains(id) || !decodeSurface(celObject.value(QStringLiteral("surface")).toObject(), surface)) {
                fail(error, QStringLiteral("Некорректный cel или PNG")); return false;
            }
            celIds.insert(id);
            layer.cels.emplace_back(id, std::move(surface));
        }
        loaded.push_back(std::move(layer));
    }

    QJsonObject timelineObject = root.value(QStringLiteral("timeline")).toObject();
    QJsonArray tracks = timelineObject.value(QStringLiteral("tracks")).toArray();
    for (int i = 0; i < tracks.size(); ++i) {
        QJsonObject track = tracks[i].toObject();
        const int oldLayer = track.value(QStringLiteral("layerId")).toInt(0);
        if (!remap.contains(oldLayer)) { fail(error, QStringLiteral("Дорожка указывает на отсутствующий слой")); return false; }
        track.insert(QStringLiteral("layerId"), remap.value(oldLayer));
        tracks[i] = track;
    }
    timelineObject.insert(QStringLiteral("tracks"), tracks);
    TimelineModel parsedTimeline;
    if (!parsedTimeline.fromJson(timelineObject)) { fail(error, QStringLiteral("Некорректная структура таймлайна")); return false; }

    OnionSkinSettings parsedOnion;
    const QJsonObject onionObject = root.value(QStringLiteral("onionSkin")).toObject();
    parsedOnion.enabled = onionObject.value(QStringLiteral("enabled")).toBool(false);
    parsedOnion.before = std::clamp(onionObject.value(QStringLiteral("before")).toInt(1), 0, 5);
    parsedOnion.after = std::clamp(onionObject.value(QStringLiteral("after")).toInt(1), 0, 5);
    parsedOnion.opacity = std::clamp(float(onionObject.value(QStringLiteral("opacity")).toDouble(0.38)), 0.0f, 1.0f);
    parsedOnion.falloff = std::clamp(float(onionObject.value(QStringLiteral("falloff")).toDouble(0.5)), 0.0f, 1.0f);
    parsedOnion.previousTint = static_cast<quint32>(onionObject.value(QStringLiteral("previousTint")).toInteger(0xE0563C));
    parsedOnion.nextTint = static_cast<quint32>(onionObject.value(QStringLiteral("nextTint")).toInteger(0x3E8ED8));
    parsedOnion.keyframesOnly = onionObject.value(QStringLiteral("keyframesOnly")).toBool(false);
    const int requestedActive = root.value(QStringLiteral("activeLayerId")).toInt(loaded.front().oldId);
    if (!remap.contains(requestedActive)) { fail(error, QStringLiteral("Активный слой не найден")); return false; }

    layers.resetEmpty();
    for (size_t i = 0; i < loaded.size(); ++i) {
        const int id = layers.addLayerWithId(loaded[i].oldId, loaded[i].name);
        if (id < 0) { fail(error, QStringLiteral("Не удалось восстановить ID слоя")); return false; }
        LayerStack::Layer* layer = layers.layerById(id);
        layer->name = loaded[i].name;
        layer->visible = loaded[i].visible;
        layer->opacity = loaded[i].opacity;
        layer->blendMode = loaded[i].blend;
        if (loaded[i].base.present && !layer->surface->loadImage(loaded[i].base.image, loaded[i].base.origin)) {
            fail(error, QStringLiteral("Не удалось восстановить пиксели слоя")); return false;
        }
        for (const auto& cel : loaded[i].cels) {
            TileSurface& destination = layers.ensureCelSurface(id, cel.first);
            if (cel.second.present && !destination.loadImage(cel.second.image, cel.second.origin)) {
                fail(error, QStringLiteral("Не удалось восстановить cel")); return false;
            }
        }
        layers.setActiveCel(id, loaded[i].activeCel);
    }
    layers.setActiveLayer(remap.value(requestedActive));
    timeline = parsedTimeline;
    onion = parsedOnion;
    if (activeLayerId) *activeLayerId = remap.value(requestedActive);
    if (brushPreset && hasBrushPreset) *brushPreset = parsedBrush;
    if (paintColor && hasPaintColor) *paintColor = parsedPaintColor;
    return true;
}

bool ProjectIO::exportPngSequence(const QString& directory, const LayerStack& layers,
                                  const TimelineModel& timeline, QString* error) {
    if (!QDir().mkpath(directory)) { fail(error, QStringLiteral("Не удалось создать каталог экспорта")); return false; }
    const QRect bounds = projectExtent(layers);
    for (int frame = 0; frame < timeline.frameCount(); ++frame) {
        const QImage image = layers.toImage(bounds, timeline.celBuffersForFrame(frame));
        const QString path = QDir(directory).filePath(QStringLiteral("frame_%1.png").arg(frame + 1, 4, 10, QLatin1Char('0')));
        if (!image.save(path, "PNG")) { fail(error, QStringLiteral("Не удалось записать %1").arg(path)); return false; }
    }
    return true;
}

bool ProjectIO::exportPngZip(const QString& path, const LayerStack& layers,
                             const TimelineModel& timeline, QString* error) {
    const int frameCount = timeline.frameCount();
    if (frameCount < 1 || frameCount > 0xffff) {
        fail(error, QStringLiteral("ZIP export поддерживает от 1 до 65535 кадров"));
        return false;
    }
    QSaveFile file(path);
    if (!file.open(QIODevice::WriteOnly)) {
        fail(error, QStringLiteral("Не удалось создать ZIP: %1").arg(file.errorString()));
        return false;
    }
    QDataStream out(&file);
    out.setByteOrder(QDataStream::LittleEndian);
    struct CentralEntry {
        QByteArray name;
        quint32 crc = 0;
        quint32 size = 0;
        quint32 localOffset = 0;
    };
    QVector<CentralEntry> entries;
    entries.reserve(frameCount);
    const QRect bounds = projectExtent(layers);
    auto writeRaw = [&out](const QByteArray& bytes) {
        return out.writeRawData(bytes.constData(), bytes.size()) == bytes.size();
    };
    for (int frame = 0; frame < frameCount; ++frame) {
        const QImage image = layers.toImage(bounds, timeline.celBuffersForFrame(frame));
        QByteArray png;
        QBuffer buffer(&png);
        if (!buffer.open(QIODevice::WriteOnly) || !image.save(&buffer, "PNG") ||
            png.size() > std::numeric_limits<quint32>::max() || file.pos() < 0 ||
            quint64(file.pos()) > std::numeric_limits<quint32>::max()) {
            file.cancelWriting();
            fail(error, QStringLiteral("Не удалось создать PNG кадра %1 для ZIP" ).arg(frame + 1));
            return false;
        }
        CentralEntry entry;
        entry.name = QStringLiteral("frame-%1.png").arg(frame, 6, 10, QLatin1Char('0')).toUtf8();
        entry.crc = zipCrc32(png);
        entry.size = quint32(png.size());
        entry.localOffset = quint32(file.pos());
        out << quint32(0x04034b50) << quint16(20) << quint16(0x0800) << quint16(0)
            << quint16(0) << quint16(0x0021) << entry.crc << entry.size << entry.size
            << quint16(entry.name.size()) << quint16(0);
        if (out.status() != QDataStream::Ok || !writeRaw(entry.name) || !writeRaw(png)) {
            file.cancelWriting();
            fail(error, QStringLiteral("Ошибка записи ZIP-кадра %1").arg(frame + 1));
            return false;
        }
        entries.append(entry);
    }

    const qint64 centralOffset64 = file.pos();
    if (centralOffset64 < 0 || quint64(centralOffset64) > std::numeric_limits<quint32>::max()) {
        file.cancelWriting();
        fail(error, QStringLiteral("ZIP превысил лимит классического формата 4 GiB"));
        return false;
    }
    for (const CentralEntry& entry : entries) {
        out << quint32(0x02014b50) << quint16(20) << quint16(20) << quint16(0x0800)
            << quint16(0) << quint16(0) << quint16(0x0021) << entry.crc << entry.size << entry.size
            << quint16(entry.name.size()) << quint16(0) << quint16(0) << quint16(0)
            << quint16(0) << quint32(0) << entry.localOffset;
        if (out.status() != QDataStream::Ok || !writeRaw(entry.name)) {
            file.cancelWriting();
            fail(error, QStringLiteral("Ошибка записи центрального каталога ZIP"));
            return false;
        }
    }
    const qint64 centralSize64 = file.pos() - centralOffset64;
    if (centralSize64 < 0 || quint64(centralSize64) > std::numeric_limits<quint32>::max() ||
        quint64(centralOffset64) + quint64(centralSize64) + 22u > std::numeric_limits<quint32>::max()) {
        file.cancelWriting();
        fail(error, QStringLiteral("Центральный каталог ZIP превышает лимит формата"));
        return false;
    }
    out << quint32(0x06054b50) << quint16(0) << quint16(0)
        << quint16(entries.size()) << quint16(entries.size())
        << quint32(centralSize64) << quint32(centralOffset64) << quint16(0);
    if (out.status() != QDataStream::Ok || !file.commit()) {
        fail(error, QStringLiteral("Не удалось завершить ZIP: %1").arg(file.errorString()));
        return false;
    }
    return true;
}

bool ProjectIO::exportEncoded(const QString& path, const LayerStack& layers,
                              const TimelineModel& timeline, int framesPerSecond, QString* error) {
    const QString suffix = QFileInfo(path).suffix().toLower();
    const bool gif = suffix == QLatin1String("gif");
    if (!gif && suffix != QLatin1String("mp4") && suffix != QLatin1String("mov")) {
        fail(error, QStringLiteral("Поддерживаются только GIF, MP4 и MOV"));
        return false;
    }
    const QString ffmpeg = QStandardPaths::findExecutable(QStringLiteral("ffmpeg"));
    if (ffmpeg.isEmpty()) { fail(error, QStringLiteral("Для видео/GIF экспорта нужен ffmpeg; PNG sequence доступна без него")); return false; }
    QTemporaryDir temp;
    if (!temp.isValid() || !exportPngSequence(temp.path(), layers, timeline, error)) return false;
    QProcess process;
    QStringList args{QStringLiteral("-y"), QStringLiteral("-framerate"), QString::number(qBound(1, framesPerSecond, 60)),
                     QStringLiteral("-i"), QDir(temp.path()).filePath(QStringLiteral("frame_%04d.png"))};
    if (gif) {
        // Build one palette for the sequence rather than quantizing every frame independently.
        args << QStringLiteral("-filter_complex")
             << QStringLiteral("[0:v]split[frames][palette];[palette]palettegen=stats_mode=diff[p];[frames][p]paletteuse=dither=bayer")
             << QStringLiteral("-loop") << QStringLiteral("0");
    } else {
        // H.264/yuv420p requires even dimensions; pad instead of stretching or dropping a row/column.
        args << QStringLiteral("-vf") << QStringLiteral("pad=ceil(iw/2)*2:ceil(ih/2)*2")
             << QStringLiteral("-c:v") << QStringLiteral("libx264")
             << QStringLiteral("-pix_fmt") << QStringLiteral("yuv420p");
        if (suffix == QLatin1String("mp4")) args << QStringLiteral("-movflags") << QStringLiteral("+faststart");
    }
    args << path;
    process.start(ffmpeg, args);
    if (!process.waitForStarted() || !process.waitForFinished(-1) || process.exitStatus() != QProcess::NormalExit || process.exitCode() != 0) {
        fail(error, QStringLiteral("ffmpeg не смог создать файл: %1").arg(QString::fromLocal8Bit(process.readAllStandardError())));
        return false;
    }
    return true;
}

} // namespace vt
