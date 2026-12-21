/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 10, наш файл] Реализация `vt::StrokeStabilizer` — см. StrokeStabilizer.h.
 *
 *  Соответствие upstream (Krita 3e209ff6, `libs/ui/tool/kis_tool_freehand_helper.cpp`):
 *    * `stabilizerStart()`       → `start()`;
 *    * `stabilizerPollAndPaint()`→ `tick()`;
 *    * `stabilizerEnd()`         → `flush()`;
 *    * `getStabilizedPaintInfo()`→ `stabilizedInfo()`.
 */
#include "StrokeStabilizer.h"

#include <QElapsedTimer>

#include <algorithm>
#include <tuple>
#include <utility>

namespace vt {

StrokeStabilizer::StrokeStabilizer()
    : m_sampler(std::make_unique<KisStabilizedEventsSampler>(m_sampleTime))
    , m_delayedHelper(std::make_unique<KisStabilizerDelayedPaintHelper>()) {
    // Колбэк помощника: он выдаёт готовые линии по таймеру (в GUI) или по нашим вызовам
    // `paintSome()` (в конвейере/тестах). Считаем их отдельно от «мгновенных».
    m_delayedHelper->setPaintLineCallback(
        [this](const KisPaintInformation& from, const KisPaintInformation& to) {
            ++m_delayedLines;
            ++m_paintedLines;
            m_lastPaintedInfo = to;
            m_hasPaintedInfo = true;
            if (m_paintLine) m_paintLine(from, to);
        });
    m_delayedHelper->setUpdateOutlineCallback([this] {
        if (m_updateOutline) m_updateOutline();
    });
}

StrokeStabilizer::~StrokeStabilizer() = default;

void StrokeStabilizer::setEnabled(bool enabled) {
    if (!enabled) {
        setMode(StrokeSmoothingMode::Off);
    } else if (m_mode == StrokeSmoothingMode::Off) {
        setMode(StrokeSmoothingMode::Stabilizer);
    } else {
        m_enabled = true;
    }
}

void StrokeStabilizer::setMode(StrokeSmoothingMode mode) {
    if (m_mode == mode && m_enabled == (mode != StrokeSmoothingMode::Off)) return;
    if (m_running) cancel();
    m_mode = mode;
    m_enabled = mode != StrokeSmoothingMode::Off;
}

void StrokeStabilizer::setSmoothingStrength(qreal strength) {
    m_smoothingStrength = std::clamp(std::isfinite(strength) ? strength : qreal(0.5), qreal(0.0), qreal(1.0));
}

void StrokeStabilizer::setDelayedPaintEnabled(bool enabled) {
    if (m_delayedPaintEnabled == enabled) return;
    m_delayedPaintEnabled = enabled;
    // Переключение посреди штриха: накопленное в отложенной очереди дорисовываем, как
    // `stabilizerDelayedPaintHelper.end()` при смене режима в Krita.
    if (m_running && !enabled) m_delayedHelper->end();
}

void StrokeStabilizer::setSampleTime(int ms) {
    const int safe = ms > 0 ? ms : 1;
    if (safe == m_sampleTime && m_sampler) return;
    m_sampleTime = safe;
    // Сэмплер хранит интервал в конструкторе (в Krita он тоже создаётся один раз), поэтому
    // при смене настройки создаём новый — начатый штрих при этом бросаем.
    if (m_running) cancel();
    m_sampler = std::make_unique<KisStabilizedEventsSampler>(m_sampleTime);
}

void StrokeStabilizer::setSmoothingWindow(int size) {
    m_smoothingWindow = std::max(1, size);
    while (m_deque.size() > m_smoothingWindow) m_deque.dequeue();
}

void StrokeStabilizer::setStabilizeSensors(bool on) {
    m_stabilizeSensors = on;
}

void StrokeStabilizer::setFinishStabilizedCurve(bool on) {
    m_finishStabilizedCurve = on;
}

void StrokeStabilizer::setPaintLineCallback(
    std::function<void(const KisPaintInformation&, const KisPaintInformation&)> callback) {
    m_paintLine = std::move(callback);
}

void StrokeStabilizer::setUpdateOutlineCallback(std::function<void()> callback) {
    m_updateOutline = std::move(callback);
}

void StrokeStabilizer::start(const KisPaintInformation& info) {
    if (!m_enabled) return;

    if (m_mode == StrokeSmoothingMode::Basic || m_mode == StrokeSmoothingMode::Weighted) {
        m_deque.clear();
        m_deque.enqueue(info);
        m_lastPaintedInfo = info;
        m_hasPaintedInfo = true;
        m_paintedLines = 0;
        m_delayedLines = 0;
        m_pendingEvents = 0;
        m_running = true;
        return;
    }

    // Окно усреднения стартует заполненным копиями первой точки — как `stabilizerStart()`
    // в Krita (`while (m_d->stabilizerDeque.size() < size) enqueue(firstPaintInfo)`).
    m_deque.clear();
    for (int i = 0; i < m_smoothingWindow; ++i) m_deque.enqueue(info);

    // Точка касания считается «уже нарисованной»: первая линия пойдёт от неё к первому
    // сглаженному сэмплу, как `previousPaintInformation` в Krita.
    m_lastPaintedInfo = info;
    m_hasPaintedInfo = true;
    m_paintedLines = 0;
    m_delayedLines = 0;
    m_pendingEvents = 0;
    m_running = true;

    m_sampler->clear();
    m_sampler->addEvent(info);
    m_tickClock.start();
    m_finishingSamples = 0;

    if (m_delayedPaintEnabled) m_delayedHelper->start(info);
}

void StrokeStabilizer::addEvent(const KisPaintInformation& info) {
    if (!m_enabled || !m_running) return;

    if (m_mode == StrokeSmoothingMode::Basic || m_mode == StrokeSmoothingMode::Weighted) {
        qreal weightedX = 0.0;
        qreal weightedY = 0.0;
        qreal totalWeight = 0.0;
        for (int i = 0; i < m_deque.size(); ++i) {
            const qreal weight = m_mode == StrokeSmoothingMode::Weighted ? qreal(i + 1) : 1.0;
            weightedX += m_deque.at(i).pos().x() * weight;
            weightedY += m_deque.at(i).pos().y() * weight;
            totalWeight += weight;
        }
        QPointF target = info.pos();
        if (totalWeight > 0.0) {
            const QPointF average(weightedX / totalWeight, weightedY / totalWeight);
            target = info.pos() * (1.0 - m_smoothingStrength) + average * m_smoothingStrength;
        }
        KisPaintInformation smoothed = info;
        smoothed.setPos(target);
        if (m_paintLine) {
            m_paintLine(m_lastPaintedInfo, smoothed);
            ++m_paintedLines;
        }
        m_lastPaintedInfo = smoothed;
        m_hasPaintedInfo = true;
        m_deque.enqueue(info);
        while (m_deque.size() > m_smoothingWindow) m_deque.dequeue();
        return;
    }

    m_sampler->addEvent(info);
    ++m_pendingEvents;

    // Отложенная очередь: точки выйдут по таймеру 20 мс — это и есть задержка
    // стабилизатора. Без неё отдаём сразу, чтобы штрих шёл под пером.
    if (!m_delayedPaintEnabled) tick();
}

KisPaintInformation StrokeStabilizer::stabilizedInfo(const KisPaintInformation& sampled) const {
    // upstream `getStabilizedPaintInfo()`: результат строится из «сырой» точки и смешивается
    // со всеми точками окна, кроме первой, с коэффициентом (i-1)/i — «бегущее среднее».
    KisPaintInformation result(sampled.pos(), sampled.pressure(), sampled.xTilt(), sampled.yTilt(),
                               sampled.rotation(), sampled.tangentialPressure(),
                               sampled.perspective(), sampled.currentTime(),
                               sampled.drawingSpeed());
    result.setCanvasRotation(sampled.canvasRotation());
    result.setCanvasMirroredH(sampled.canvasMirroredH());
    result.setCanvasMirroredV(sampled.canvasMirroredV());

    if (m_deque.size() > 1) {
        auto it = m_deque.constBegin();
        const auto end = m_deque.constEnd();
        ++it;  // первая точка перекрывается текущим событием — её пропускаем
        int i = 2;

        for (; it != end; ++it, ++i) {
            const qreal k = qreal(i - 1) / i;
            if (m_stabilizeSensors) {
                result.mixOtherWithoutTime(k, *it);
            } else {
                result.mixOtherOnlyPosition(k, *it);
            }
        }
    }

    return result;
}

void StrokeStabilizer::emitPoint(const KisPaintInformation& point,
                                 QVector<KisPaintInformation>* delayed) {
    if (m_delayedPaintEnabled && delayed) {
        delayed->append(point);
    } else if (m_paintLine) {
        const KisPaintInformation from = m_hasPaintedInfo ? m_lastPaintedInfo : point;
        m_paintLine(from, point);
        ++m_paintedLines;
    }

    m_lastPaintedInfo = point;
    m_hasPaintedInfo = true;
}

int StrokeStabilizer::tick() {
    if (!m_enabled || !m_running) return 0;

    // Опрос имеет смысл только когда прошёл хотя бы один тик: `range()` с нулевым elapsed
    // делит на ноль и читает точки по мусорному индексу (см. m_tickClock). В Krita опрос
    // всегда идёт по таймеру, у нас его дёргает ещё и обработчик события пера.
    const bool finishingPending = m_finishingSamples > 0;
    if (!finishingPending && m_tickClock.elapsed() < m_sampleTime) return 0;

    QVector<KisPaintInformation> delayed;

    // `range()` отдаёт столько точек, сколько «тиков» прошло с прошлого вызова, и обнуляет
    // накопленное время — поэтому вызываем ровно один раз за тик.
    KisStabilizedEventsSampler::iterator it;
    KisStabilizedEventsSampler::iterator end;
    std::tie(it, end) = m_sampler->range();
    m_tickClock.restart();

    int produced = 0;
    for (; it != end; ++it) {
        ++produced;
        emitPoint(stabilizedInfo(*it), &delayed);

        // Окно усреднения сдвигается ровно как upstream: старая точка уходит, новая входит.
        if (!m_deque.isEmpty()) m_deque.dequeue();
        m_deque.enqueue(*it);
    }

    m_sampler->clear();
    m_pendingEvents = 0;

    if (!delayed.isEmpty()) {
        // Помощник Krita выдаёт точки по своему таймеру (20 мс) и сам держит «голову»
        // очереди. Пока штрих идёт, `paintSome()` вызывать нельзя: он выдал бы всё, что
        // уже «созрело», и очередь мгновенно опустела бы — задержки бы не было. Поэтому
        // точки копятся в помощнике, а его таймер (в GUI) или `flush()`/`cancel()`
        // (в конвейере и тестах) добирают их позже. Плюс это не роняет порядок линий:
        // `paintSome()` в upstream вызывается из таймера, а не из опроса.
        m_delayedHelper->update(delayed);
    }

    return produced;
}

int StrokeStabilizer::flush() {
    if (!m_enabled) return 0;
    if (!m_running) return 0;

    const int before = m_paintedLines;
    if (m_mode == StrokeSmoothingMode::Basic || m_mode == StrokeSmoothingMode::Weighted) {
        m_deque.clear();
        m_running = false;
        m_pendingEvents = 0;
        return 0;
    }

    if (m_finishStabilizedCurve) {
        // upstream `stabilizerEnd()`: сначала последний опрос, затем `addFinishingEvent()` —
        // последняя точка размножается по числу точек окна, — и **второй** опрос, который
        // проводит «хвост» через то же усреднение по окну (`getStabilizedPaintInfo`).
        // Без второго опроса хвост шёл бы «сырым» и обрывался бы рывком.
        //
        // Первый опрос — обычный, «по таймеру»; если тик ещё не прошёл, точки и так
        // останутся внутри `addFinishingEvent()` и уйдут вторым опросом.
        tick();

        const int sampleCount =
            m_deque.isEmpty() ? std::max(1, m_smoothingWindow) : int(m_deque.size());
        // Хвост должен дать хотя бы один тик: `range()` делит `elapsedTimeOverride` на
        // `sampleTime`, а длина окна (10 по умолчанию) меньше интервала выборки (20 мс).
        // В Krita эти числа совпадают по построению (окно = smoothnessDistanceMax = 50,
        // интервал = stabilizerSampleSize = 50 на Windows), поэтому там хак работает как есть.
        const int finishingOverride = std::max(sampleCount, m_sampleTime);
        m_sampler->addFinishingEvent(finishingOverride);
        // `addFinishingEvent()` сам выбрасывает накопленное (он вызывает `clear()`), поэтому
        // просим у него нужное число тиков и не ждём настоящего времени.
        m_finishingSamples = finishingOverride;
        tick();
        m_finishingSamples = 0;
    }

    // Остаток отложенной очереди дорисовывается целиком и **в исходном порядке**: точки
    // копились в помощнике, а `end()` выдаёт их по очереди (как `stabilizerDelayedPaintHelper.end()`
    // в upstream). Дорисовка «хвоста» напрямую, минуя очередь, переставила бы линии.
    if (m_delayedPaintEnabled) m_delayedHelper->end();

    m_delayedHelper->cancel();
    m_sampler->clear();
    m_deque.clear();
    m_running = false;
    m_pendingEvents = 0;
    m_finishingSamples = 0;

    return m_paintedLines - before;
}

bool StrokeStabilizer::delayedPaintRunning() const {
    return m_delayedHelper && m_delayedHelper->running();
}

int StrokeStabilizer::pumpDelayed() {
    if (!m_delayedHelper || !m_delayedHelper->running()) return 0;

    const int before = m_delayedLines;
    // «В голове очереди всегда остаётся точка» — иначе следующая линия не с чего начнётся;
    // это же правило гарантирует сам `KisStabilizerDelayedPaintHelper::paintSome()`.
    m_delayedHelper->paintSome();
    const int drawn = m_delayedLines - before;

    // Контур кисти перерисовывается вне обработчика ввода (в Krita это делает сам помощник
    // по таймеру); здесь просто сообщаем наружу, что появились новые линии.
    if (drawn > 0 && m_updateOutline) m_updateOutline();

    return drawn;
}

void StrokeStabilizer::cancel() {
    if (m_delayedHelper) m_delayedHelper->cancel();
    if (m_sampler) m_sampler->clear();
    m_deque.clear();
    m_running = false;
    m_pendingEvents = 0;
    m_finishingSamples = 0;
}

}  // namespace vt
