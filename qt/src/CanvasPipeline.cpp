// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
// НАШ файл (не из Krita). Сквозное ядро холста — см. CanvasPipeline.h.
#include "CanvasPipeline.h"

#include "BucketFill.h"
#include "KoColorSpace.h"
#include "StrokeStepper.h"
#include "kis_tiled_data_manager.h"

#include <algorithm>
#include <QStringList>
#include <QPainter>
#include <QtMath>
#include <memory>
#include <utility>

#include <cmath>

namespace vt {

struct CanvasPipeline::MementoHolder {
    KisMementoSP value;
};

namespace {

/**
 * Давление пера в [0, 1]. `qBound` с NaN ведёт себя непредсказуемо (сравнения с NaN ложны),
 * поэтому нечисловое давление считается «полным нажатием», как у мыши.
 */
qreal sanitizedPressure(qreal pressure) {
    if (!std::isfinite(pressure)) return 1.0;
    return qBound<qreal>(0.0, pressure, 1.0);
}

}  // namespace

CanvasPipeline::CanvasPipeline()
    : m_stepper(BrushPreset::defaultPreset()) {
    m_layers.addLayer(QStringLiteral("Слой 1"));
    m_paintColor = KoColor(m_paintColorRgba, surface().colorSpace());
    // Цвет по умолчанию — тот же, что был зашит в холсте Блока 6 (тёмно-серый «карандаш»),
    // но теперь это значение `KoColor` в пространстве слоя и его можно сменить.
    // Блок 10: стабилизатор работает «внутри» конвейера — его линии превращаются в оттиски
    // тем же движком, что и раньше, поэтому отмена и «грязь» не меняются.
    connectStabilizer();
}

void CanvasPipeline::connectStabilizer() {
    m_stabilizer.setPaintLineCallback(
        [this](const KisPaintInformation& from, const KisPaintInformation& to) {
            paintStabilizedLine(from, to);
        });
    // Перерисовку контура кисти (курсор-круг в Krita) у нас делает виджет, конвейеру она
    // не нужна: колбэк есть, чтобы помощник Krita не падал на пустом std::function.
    m_stabilizer.setUpdateOutlineCallback([] {});

    // По умолчанию стабилизатор выключен: поведение Блоков 2–9 (точка → оттиск сразу)
    // должно сохраниться, а стабилизация включается явно (в GUI — флажком).
    m_stabilizer.setEnabled(false);
}

void CanvasPipeline::setStabilizerEnabled(bool enabled) {
    if (enabled == m_stabilizer.enabled()) return;

    // Выключили посреди штриха: сначала дорисовываем «хвост» стабилизатора (пока он ещё
    // включён — `StrokeStabilizer::setEnabled(false)` бросает незавершённый штрих), а сам
    // штрих оставляем открытым: остаток жеста дальше идёт прямым путём (`extendInputStroke`
    // → `extendStrokeTo`), иначе линия оборвалась бы на середине.
    if (!enabled && m_inputStrokeActive) {
        m_stabilizer.flush();
    }
    m_stabilizer.setEnabled(enabled);
}

void CanvasPipeline::stabilizerTick() {
    if (!m_stabilizer.running()) return;

    // 1) Опрос сэмплера: точки либо сразу уходят в `paintLine` (мгновенный режим), либо
    //    копятся в очереди помощника (отложенный режим).
    // 2) Выдача «созревших» отложенных точек — это в Krita делает таймер помощника.
    // Колбэк `paintLine` сам ставит оттиски в тайлы, поэтому конвейеру остаётся только
    // пересчитать «грязь» в конце.
    const int before = int(m_dabs.size());
    m_stabilizer.tick();
    m_stabilizer.pumpDelayed();
    if (int(m_dabs.size()) != before) paintNewDabsIntoTiles();
}

void CanvasPipeline::paintStabilizedLine(const KisPaintInformation& from,
                                         const KisPaintInformation& to) {
    if (!m_strategy) return;

    // Одна сглаженная точка = один dab-джоб очереди штрихов: путь остаётся тем же, что в
    // Блоках 2–9 (init → dab… → finish), только точки теперь приходят из стабилизатора.
    m_queue.addJob(m_stroke, m_strategy->createDabData(to.pos(), to.currentTime(), to.pressure()));
    m_queue.processQueue();
    paintNewDabsIntoTiles();
    Q_UNUSED(from);
}

void CanvasPipeline::beginInputStroke(const QPointF& canvasPos, qreal pressure, qreal timeMs) {
    m_strokeClock.start();
    m_lastInputInfo = KisPaintInformation(canvasPos, sanitizedPressure(pressure),
                                          0.0, 0.0, 0.0, 0.0, 1.0, timeMs, 0.0);
    m_hasInputInfo = true;
    m_inputStrokeActive = true;

    if (!m_stabilizer.enabled()) {
        // Старое поведение: точка касания сразу становится первым оттиском.
        beginStroke(canvasPos, pressure);
        return;
    }

    // Со стабилизатором первый оттиск ставит сам штрих в точке касания, а дальше точки
    // приходят из сглаженного потока (как `stabilizerStart()` в Krita).
    beginStroke(canvasPos, pressure);
    m_stabilizer.start(m_lastInputInfo);
}

void CanvasPipeline::extendInputStroke(const QPointF& canvasPos, qreal pressure, qreal timeMs) {
    if (!m_inputStrokeActive) return;

    m_lastInputInfo = KisPaintInformation(canvasPos, sanitizedPressure(pressure),
                                          0.0, 0.0, 0.0, 0.0, 1.0, timeMs, 0.0);
    m_hasInputInfo = true;

    if (!m_stabilizer.enabled()) {
        extendStrokeTo(canvasPos, pressure);
        return;
    }

    m_stabilizer.addEvent(m_lastInputInfo);
    stabilizerTick();
}

void CanvasPipeline::finishInputStroke(const QPointF& canvasPos, qreal pressure, qreal timeMs) {
    if (!m_inputStrokeActive) return;

    m_lastInputInfo = KisPaintInformation(canvasPos, sanitizedPressure(pressure),
                                          0.0, 0.0, 0.0, 0.0, 1.0, timeMs, 0.0);
    m_hasInputInfo = true;

    if (!m_stabilizer.enabled()) {
        finishStroke(canvasPos, true, pressure);
        m_inputStrokeActive = false;
        return;
    }

    // Как `stabilizerEnd()`: последнее событие, затем дорисовка «хвоста», и только после
    // этого штрих закрывается finish-джобом. Отдельный «сырой» оттиск в последней точке
    // не нужен: хвост стабилизатора уже дошёл до неё сглаженным путём.
    m_stabilizer.addEvent(m_lastInputInfo);
    m_stabilizer.flush();
    finishStroke(canvasPos, /*addFinalDab=*/false);
    m_inputStrokeActive = false;
}

CanvasPipeline::~CanvasPipeline() {
    // Сначала откатываем незавершённую транзакцию, затем освобождаем историю при живом менеджере.
    if (m_queue.hasOpenedStrokes()) cancelStroke();
    m_undo.clear();
}

void CanvasPipeline::beginStroke(const QPointF& canvasPos, qreal pressure) {
    // Страховка от потерянного отпускания кнопки: незакрытый штрих стоял бы стеной перед новым.
    if (m_queue.hasOpenedStrokes()) cancelStroke();

    // Блок 4: жест пера — это штрих в очереди (как KisStrokesFacade::startStroke() в Krita).
    m_currentStrokeFirstDab = int(m_dabs.size());
    m_strokeMemento = std::make_shared<MementoHolder>();
    m_strokeMemento->value = surface().dataManager()->getMemento();
    m_strategy = new PaintStrokeStrategy(&m_stepper, &m_dabs, &m_result, canvasPos, 0.0, sanitizedPressure(pressure));
    m_stroke = m_queue.startStroke(m_strategy);
    m_queue.processQueue();
    paintNewDabsIntoTiles();
}

void CanvasPipeline::extendStrokeTo(const QPointF& canvasPos, qreal pressure) {
    // Одно событие пера — один dab-джоб: очередь решает, когда его выполнить.
    if (!m_strategy) return;
    m_queue.addJob(m_stroke, m_strategy->createDabData(canvasPos, 0.0, sanitizedPressure(pressure)));
    m_queue.processQueue();
    paintNewDabsIntoTiles();
}

void CanvasPipeline::finishStroke(const QPointF& canvasPos, bool addFinalDab, qreal pressure) {
    if (!m_strategy) return;
    // Диапазон undo начинается с первого оттиска этого штриха (запомнен в beginStroke).
    const int firstDab = m_currentStrokeFirstDab;
    // Со стабилизатором последняя точка уже дорисована его «хвостом» (усреднённая по окну
    // и поставленная через тот же движок) — отдельный «сырой» оттиск в конце сломал бы
    // сглаженную траекторию рывком к курсору.
    if (addFinalDab) m_queue.addJob(m_stroke, m_strategy->createDabData(canvasPos, 0.0, sanitizedPressure(pressure)));
    m_queue.endStroke(m_stroke);
    m_queue.processQueue();
    paintNewDabsIntoTiles();
    m_strategy = nullptr;  // стратегию удалил сам штрих (QScopedPointer в kis_stroke.h)

    // Завершённая транзакция хранит memento тайлов и список оттисков для диагностики.
    // Первый redo не выполняется при push: операция уже применена штрихом.
    if (m_strokeMemento) {
        if (m_dabs.size() > firstDab) {
            surface().dataManager()->commit();
            const int lastDab = int(m_dabs.size());
            const QVector<KritaDab> strokeDabs = m_dabs.mid(firstDab, lastDab - firstDab);
            const KisMementoSP memento = m_strokeMemento->value;
            TileSurface* const strokeSurface = &surface();
            KisTiledDataManager* const transactionManager = strokeSurface->dataManager();
            m_strokeRanges.append(qMakePair(firstDab, lastDab));
            m_undo.pushExecuted({QStringLiteral("Штрих кистью"),
                [this, memento, firstDab, strokeSurface, transactionManager] {
                    const QRect before = strokeSurface->extent();
                    transactionManager->rollback(memento);
                    strokeSurface->touch();
                    m_dabs.resize(qBound(0, firstDab, int(m_dabs.size())));
                    m_tiledDabs = int(m_dabs.size());
                    if (!m_strokeRanges.isEmpty()) m_strokeRanges.removeLast();
                    --m_completedStrokes;
                    const QRect changed = before.united(strokeSurface->extent());
                    m_dirty = m_dirty.isNull() ? changed : m_dirty.united(changed);
                },
                [this, memento, firstDab, strokeDabs, strokeSurface, transactionManager] {
                    const QRect before = strokeSurface->extent();
                    transactionManager->rollforward(memento);
                    strokeSurface->touch();
                    m_dabs.resize(firstDab);
                    for (const KritaDab& dab : strokeDabs) m_dabs.append(dab);
                    m_tiledDabs = int(m_dabs.size());
                    m_strokeRanges.append(qMakePair(firstDab, int(m_dabs.size())));
                    ++m_completedStrokes;
                    const QRect changed = before.united(strokeSurface->extent());
                    m_dirty = m_dirty.isNull() ? changed : m_dirty.united(changed);
                },
                [transactionManager, memento] { transactionManager->purgeHistory(memento); }});
        } else {
            // Пустой stroke не оставляет скрытую ревизию в менеджере memento.
            surface().dataManager()->rollback(m_strokeMemento->value);
        }
        m_strokeMemento.reset();
    }
    ++m_completedStrokes;
}

bool CanvasPipeline::cancelStroke() {
    // Блок 10: отмена должна убрать и «хвост» стабилизатора, иначе отложенные точки
    // дорисовались бы после отменённого штриха.
    if (m_inputStrokeActive) {
        m_stabilizer.cancel();
        m_inputStrokeActive = false;
    }
    if (!m_queue.hasOpenedStrokes()) return false;
    const QRect before = surface().extent();
    const bool cancelled = m_queue.cancelStroke(m_stroke);
    m_queue.processQueue();
    m_strategy = nullptr;
    if (m_strokeMemento) {
        surface().dataManager()->rollback(m_strokeMemento->value);
        m_strokeMemento.reset();
        m_tiledDabs = int(m_dabs.size());
    } else {
        rebuildTilesFromDabs();
    }
    const QRect changed = before.united(surface().extent());
    m_dirty = m_dirty.isNull() ? changed : m_dirty.united(changed);
    return cancelled;
}

bool CanvasPipeline::fillArea(const QPoint& canvasPos, const QRect& visibleBounds,
                              int tolerance, int grow, qreal opacity) {
    if (m_queue.hasOpenedStrokes() || visibleBounds.isEmpty()) return false;
    TileSurface& targetSurface = surface();
    QRect bounds = visibleBounds.united(targetSurface.extent());
    if (!m_selection.isEmpty()) bounds = bounds.united(m_selection.bounds());
    const int margin = qAbs(qBound(-64, grow, 64));
    if (margin > 0) bounds = bounds.adjusted(-margin, -margin, margin, margin);
    if (!bounds.contains(canvasPos) || qint64(bounds.width()) * bounds.height() > 16LL * 1024 * 1024)
        return false;

    QImage edited = targetSurface.toImage(bounds);
    const QPoint seed = canvasPos - bounds.topLeft();
    const QImage* selectionMask = m_selection.isEmpty() ? nullptr : &m_selection.image();
    const QPoint selectionOffset = selectionMask ? bounds.topLeft() - m_selection.origin() : QPoint();
    const QRect changed = BucketFill::apply(edited, seed, m_paintColorRgba, tolerance, grow, opacity,
                                           selectionMask, selectionOffset);
    if (changed.isEmpty()) return false;

    TileSurface* const surfacePtr = &targetSurface;
    KisTiledDataManager* const manager = targetSurface.dataManager();
    const KisMementoSP memento = manager->getMemento();
    if (!targetSurface.writeImage(edited, bounds.topLeft(), changed)) {
        manager->rollback(memento);
        return false;
    }
    manager->commit();
    targetSurface.touch();
    m_dirty = m_dirty.isNull() ? changed.translated(bounds.topLeft())
                               : m_dirty.united(changed.translated(bounds.topLeft()));
    const QRect changedOnCanvas = changed.translated(bounds.topLeft());
    m_undo.pushExecuted({QStringLiteral("Заливка области"),
        [manager, memento, surfacePtr, this, changedOnCanvas] {
            manager->rollback(memento);
            surfacePtr->touch();
            m_dirty = m_dirty.isNull() ? changedOnCanvas : m_dirty.united(changedOnCanvas);
        },
        [manager, memento, surfacePtr, this, changedOnCanvas] {
            manager->rollforward(memento);
            surfacePtr->touch();
            m_dirty = m_dirty.isNull() ? changedOnCanvas : m_dirty.united(changedOnCanvas);
        },
        [manager, memento] { manager->purgeHistory(memento); }});
    return true;
}

bool CanvasPipeline::clearSelectedPixels() {
    if (m_selection.isEmpty() || m_queue.hasOpenedStrokes()) return false;
    TileSurface& targetSurface = surface();
    const QRect selectionBounds = m_selection.bounds();
    if (selectionBounds.isEmpty() || qint64(selectionBounds.width()) * selectionBounds.height() > 16LL * 1024 * 1024)
        return false;
    QImage edited = targetSurface.toImage(selectionBounds);
    int minX = edited.width(), minY = edited.height(), maxX = -1, maxY = -1;
    for (int y = 0; y < edited.height(); ++y) {
        auto* line = reinterpret_cast<QRgb*>(edited.scanLine(y));
        for (int x = 0; x < edited.width(); ++x) {
            const int coverage = m_selection.coverageAt(selectionBounds.x() + x, selectionBounds.y() + y);
            if (!coverage || qAlpha(line[x]) == 0) continue;
            const int alpha = (qAlpha(line[x]) * (255 - coverage) + 127) / 255;
            if (alpha == qAlpha(line[x])) continue;
            line[x] = qRgba(qRed(line[x]), qGreen(line[x]), qBlue(line[x]), alpha);
            minX = qMin(minX, x); minY = qMin(minY, y); maxX = qMax(maxX, x); maxY = qMax(maxY, y);
        }
    }
    if (maxX < minX) return false;
    const QRect changed(QPoint(minX, minY), QPoint(maxX, maxY));
    KisTiledDataManager* const manager = targetSurface.dataManager();
    const KisMementoSP memento = manager->getMemento();
    if (!targetSurface.writeImage(edited, selectionBounds.topLeft(), changed)) {
        manager->rollback(memento);
        return false;
    }
    manager->commit();
    TileSurface* const surfacePtr = &targetSurface;
    const QRect changedOnCanvas = changed.translated(selectionBounds.topLeft());
    surfacePtr->touch();
    m_dirty = m_dirty.isNull() ? changedOnCanvas : m_dirty.united(changedOnCanvas);
    m_undo.pushExecuted({QStringLiteral("Очистить выделение"),
        [this, manager, memento, surfacePtr, changedOnCanvas] {
            manager->rollback(memento); surfacePtr->touch();
            m_dirty = m_dirty.isNull() ? changedOnCanvas : m_dirty.united(changedOnCanvas);
        },
        [this, manager, memento, surfacePtr, changedOnCanvas] {
            manager->rollforward(memento); surfacePtr->touch();
            m_dirty = m_dirty.isNull() ? changedOnCanvas : m_dirty.united(changedOnCanvas);
        },
        [manager, memento] { manager->purgeHistory(memento); }});
    return true;
}

bool CanvasPipeline::undoLastStroke() {
    if (m_queue.hasOpenedStrokes()) return cancelStroke();
    return m_undo.undo();
}

bool CanvasPipeline::redoLastStroke() {
    return m_undo.redo();
}

void CanvasPipeline::clearUndoHistory() {
    if (m_queue.hasOpenedStrokes()) cancelStroke();
    m_undo.clear();
    m_strokeRanges.clear();
    m_dabs.clear();
    m_tiledDabs = 0;
    m_completedStrokes = 0;
}

void CanvasPipeline::setPaintColor(const QColor& color) {
    if (!color.isValid()) return;
    m_paintColorRgba = color;
    // KoColor конвертирует цвет в пространство слоя системой конверсий Krita
    // (для чужих пространств — ICC-движок lcms2, Блок 8).
    m_paintColor = KoColor(color, surface().colorSpace());
}

bool CanvasPipeline::setBlendMode(const QString& id) {
    return surface().setCompositeOp(id);
}

QStringList CanvasPipeline::availableBlendModes() const {
    QStringList modes;
    const KoColorSpace* space = surface().colorSpace();
    if (!space) return modes;
    // Спрашиваем у пространства только те id, что нам нужны в интерфейсе: у него
    // зарегистрирован весь generic-набор Krita (Блок 8), перечислять сотни id незачем.
    const char* const ids[] = {"normal",   "behind", "multiply", "screen", "overlay",
                               "darken",   "lighten", "erase",   "add"};
    for (const char* id : ids) {
        if (space->compositeOp(QLatin1String(id))) modes << QLatin1String(id);
    }
    return modes;
}

void CanvasPipeline::setBrushPreset(const BrushPreset& preset) {
    if (m_inputStrokeActive) cancelStroke();
    m_stepper.applyPreset(preset);
    const BrushSpacingSettings& settings = preset.settings();
    m_stabilizer.setMode(settings.smoothingMode);
    m_stabilizer.setSmoothingStrength(settings.smoothingStrength);
    m_stabilizer.setSmoothingWindow(qRound(settings.smoothingDistance));
    m_stabilizer.setSampleTime(qMax(1, qRound(settings.stabilizerDelayMs)));
    m_stabilizer.setDelayedPaintEnabled(settings.smoothingMode == StrokeSmoothingMode::Stabilizer &&
                                        settings.stabilizerDelayMs > 0.0);
    m_stabilizer.setFinishStabilizedCurve(settings.finishStabilizedCurve);
}

void CanvasPipeline::setDitheringEnabled(bool enabled) {
    surface().setDitheringEnabled(enabled);
}

bool CanvasPipeline::ditheringEnabled() const {
    return surface().ditheringEnabled();
}

QImage CanvasPipeline::renderImage(const QRect& canvasRect) const {
    return m_layers.toImage(canvasRect);
}

TileSurface& CanvasPipeline::surface() {
    LayerStack::Layer* layer = m_layers.activeLayer();
    Q_ASSERT(layer && layer->surface);
    if (layer->activeCelId > 0) return m_layers.ensureCelSurface(layer->id, layer->activeCelId);
    return *layer->surface;
}

const TileSurface& CanvasPipeline::surface() const {
    const LayerStack::Layer* layer = m_layers.activeLayer();
    Q_ASSERT(layer && layer->surface);
    if (layer->activeCelId > 0) {
        const TileSurface* cel = m_layers.celSurface(layer->id, layer->activeCelId);
        if (cel) return *cel;
    }
    return *layer->surface;
}

bool CanvasPipeline::setTimelineFrame(const TimelineModel& timeline, int frame) {
    if (frame < 0 || frame >= timeline.frameCount() || m_queue.hasOpenedStrokes()) return false;
    for (int i = 0; i < m_layers.layerCount(); ++i) {
        const auto* layer = m_layers.layerAt(i);
        if (layer) m_layers.setActiveCel(layer->id, -1);
    }
    const QHash<int, int> buffers = timeline.celBuffersForFrame(frame);
    for (auto it = buffers.cbegin(); it != buffers.cend(); ++it) {
        if (!m_layers.setActiveCel(it.key(), it.value())) return false;
    }
    markAllDirty();
    return true;
}

QImage CanvasPipeline::renderTimelineImage(const TimelineModel& timeline, int frame, const QRect& canvasRect,
                                           const OnionSkinSettings& requested) const {
    const OnionSkinSettings onion = requested;
    const auto frameKey = [this, &timeline, &canvasRect](int frameIndex) {
        const QHash<int, int> buffers = timeline.celBuffersForFrame(frameIndex);
        QString key = QStringLiteral("%1:%2,%3,%4,%5|").arg(frameIndex).arg(canvasRect.x()).arg(canvasRect.y())
            .arg(canvasRect.width()).arg(canvasRect.height());
        for (int i = 0; i < m_layers.layerCount(); ++i) {
            const auto* layer = m_layers.layerAt(i);
            if (!layer) continue;
            const int celId = buffers.contains(layer->id) ? buffers.value(layer->id) : -1;
            const TileSurface* pixels = celId < 0 ? m_layers.activeSurface(layer->id) : m_layers.celSurface(layer->id, celId);
            key += QStringLiteral("%1/%2/%3/%4/%5/%6;").arg(layer->id).arg(celId)
                .arg(pixels ? pixels->revision() : 0).arg(layer->visible).arg(layer->opacity, 0, 'f', 4).arg(layer->blendMode);
        }
        return qMakePair(key, buffers);
    };
    const auto cachedFrame = [this, &frameKey, &canvasRect](int frameIndex) {
        auto [key, buffers] = frameKey(frameIndex);
        auto found = m_timelineFrameCache.find(key);
        if (found != m_timelineFrameCache.end()) {
            m_timelineCacheLru.removeAll(key);
            m_timelineCacheLru.append(key);
            return found.value();
        }
        QImage image = m_layers.toImage(canvasRect, buffers);
        if (!image.isNull() && image.sizeInBytes() <= 32 * 1024 * 1024) {
            m_timelineFrameCache.insert(key, image);
            m_timelineCacheLru.append(key);
            qint64 cachedBytes = 0;
            for (const QImage& cached : std::as_const(m_timelineFrameCache)) cachedBytes += cached.sizeInBytes();
            while (cachedBytes > 32 * 1024 * 1024 && !m_timelineCacheLru.isEmpty()) {
                const QString evict = m_timelineCacheLru.takeFirst();
                cachedBytes -= m_timelineFrameCache.take(evict).sizeInBytes();
            }
        }
        return image;
    };
    QImage current = cachedFrame(frame);
    if (!onion.enabled || current.isNull() || canvasRect.width() <= 0 || canvasRect.height() <= 0 ||
        qint64(canvasRect.width()) * canvasRect.height() > 4 * 1024 * 1024) return current;

    const QVector<int> references = timeline.onionReferences(onion.before, onion.after, onion.keyframesOnly);
    if (references.isEmpty()) return current;
    QImage result(canvasRect.size(), QImage::Format_ARGB32_Premultiplied);
    result.fill(Qt::transparent);
    QPainter painter(&result);
    auto tintFrame = [&painter](const QImage& source, quint32 tint, qreal alpha) {
        if (source.isNull() || alpha <= 0.0) return;
        QImage tinted(source.size(), QImage::Format_ARGB32);
        const int red = (tint >> 16) & 0xff, green = (tint >> 8) & 0xff, blue = tint & 0xff;
        for (int y = 0; y < source.height(); ++y) {
            const auto* src = reinterpret_cast<const QRgb*>(source.constScanLine(y));
            auto* dst = reinterpret_cast<QRgb*>(tinted.scanLine(y));
            for (int x = 0; x < source.width(); ++x) {
                const int a = qRound(qAlpha(src[x]) * alpha);
                dst[x] = qRgba(red, green, blue, a);
            }
        }
        painter.drawImage(0, 0, tinted);
    };
    // Composite far references first so the nearest exposure remains visually strongest.
    QVector<int> ordered = references;
    std::sort(ordered.begin(), ordered.end(), [frame](int a, int b) { return qAbs(a - frame) > qAbs(b - frame); });
    for (int reference : ordered) {
        const int distance = qAbs(reference - frame);
        qreal alpha = qBound<qreal>(0.0, onion.opacity, 1.0);
        const qreal falloff = qBound<qreal>(0.0, onion.falloff, 1.0);
        for (int step = 1; step < distance; ++step) alpha *= 1.0 - falloff;
        tintFrame(cachedFrame(reference), reference < frame ? onion.previousTint : onion.nextTint, alpha);
    }
    painter.drawImage(0, 0, current);
    painter.end();
    return result;
}

QRect CanvasPipeline::takeDirtyRect() {
    const QRect dirty = m_dirty;
    m_dirty = QRect();
    return dirty;
}

void CanvasPipeline::markAllDirty() {
    const QRect extent = m_layers.dirtyRect();
    if (!extent.isEmpty()) {
        m_dirty = m_dirty.isNull() ? extent : m_dirty.united(extent);
    }
}

void CanvasPipeline::paintNewDabsIntoTiles() {
    // Оттиски считает движок Krita (KisDistanceInformation + paintLine), а ставим их в
    // тайловый слой мы: в Krita это делает KisPainter поверх KisPaintDevice, которого
    // в порте пока нет (Блок 7). Радиус — половина диаметра маски кисти с учётом давления.
    for (; m_tiledDabs < m_dabs.size(); ++m_tiledDabs) {
        const KritaDab& dab = m_dabs.at(m_tiledDabs);
        const qreal diameter = qMax(dab.size.x(), dab.size.y());
        if (diameter <= 0.0) continue;
        const qreal opacity = qBound<qreal>(0.0, dab.pressure * dab.opacity * dab.flow, 1.0);
        int touched = 0;
        if (dab.engineMode == BrushEngineMode::Smudge) {
            touched = surface().smudgeDab(dab.smudgeFrom, dab.pos, diameter / 2.0,
                                          opacity * dab.smudgeStrength, dab.smudgeLength);
        } else {
            const QImage* selectionMask = m_selection.isEmpty() ? nullptr : &m_selection.image();
            const QPoint selectionOrigin = m_selection.isEmpty() ? QPoint() : m_selection.origin();
            const bool alphaLock = m_alphaLock && surface().compositeOpId() != QLatin1String("erase");
            touched = surface().stampDab(dab.pos, diameter / 2.0, m_paintColor, opacity,
                                         dab.hardness, selectionMask, selectionOrigin, alphaLock);
        }
        if (touched > 0) markDirtyForDab(dab);
    }
}

void CanvasPipeline::rebuildTilesFromDabs() {
    surface().clearAll();
    m_tiledDabs = 0;
    m_dirty = QRect();
    paintNewDabsIntoTiles();
}

void CanvasPipeline::markDirtyForDab(const KritaDab& dab) {
    const qreal diameter = qMax(dab.size.x(), dab.size.y());
    if (diameter <= 0.0) return;
    // Ровно та область канвы, которую занял оттиск: холст перерисует только её.
    const QRect dabBounds = TileSurface::dabRect(dab.pos, diameter / 2.0);
    m_dirty = m_dirty.isNull() ? dabBounds : m_dirty.united(dabBounds);
}

QString CanvasPipeline::statusText() const {
    QString text = QStringLiteral("оттисков %1, в тайлах %2, штрихов %3 (отменяемых %4)")
                       .arg(m_dabs.size())
                       .arg(m_tiledDabs)
                       .arg(m_completedStrokes)
                       .arg(m_strokeRanges.size());
    text += QStringLiteral(", очередь: джобов %1, открытых %2")
                .arg(m_queue.executedJobs())
                .arg(m_queue.openedStrokes());
    if (m_result.cancelledDabs > 0) {
        text += QStringLiteral(", отменено оттисков %1").arg(m_result.cancelledDabs);
    }
    return text;
}

}  // namespace vt
