#include "StrokeQueue.h"

#include "kis_stroke.h"
#include "kis_stroke_job.h"
#include "kis_stroke_strategy.h"
#include "kundo2magicstring.h"

namespace vt {

StrokeQueue::StrokeQueue() = default;

StrokeQueue::~StrokeQueue() {
    // Инвариант KisStroke (Q_ASSERT в деструкторе): штрих удаляется только завершённым и без
    // джобов. Поэтому очередь не бросает открытые штрихи, а аккуратно закрывает их.
    clear();
}

KisStrokeId StrokeQueue::startStroke(KisStrokeStrategy *strategy) {
    if (!strategy) return KisStrokeId();

    // Все наши штрихи — LEGACY (LOD0/LODN требуют тайлов и проекции, Блок 6).
    KisStrokeSP stroke(new KisStroke(strategy, KisStroke::LEGACY, 0));
    KisStrokeId id(stroke);

    // Тот же порядок, что в KisStrokesQueue::startStroke(): интерфейс подзадач получает id
    // уже созданного штриха, чтобы addMutatedJob() из джоба попал в нужную очередь.
    strategy->setMutatedJobsInterface(this, id);

    m_strokes.enqueue(stroke);
    ++m_openedStrokes;
    return id;
}

void StrokeQueue::addJob(KisStrokeId id, KisStrokeJobData *data) {
    if (!data) return;

    KisStrokeSP stroke = id.toStrongRef();
    // Отклонение от upstream: KisStrokesQueue::addJob() на несуществующем штрихе просто
    // возвращается, и data утекает. У нас данные удаляются — это и есть «без зависших состояний».
    if (!stroke || stroke->isEnded()) {
        delete data;
        return;
    }
    stroke->addJob(data);
}

void StrokeQueue::endStroke(KisStrokeId id) {
    KisStrokeSP stroke = id.toStrongRef();
    if (!stroke) return;

    // Двойной endStroke() не должен уводить счётчик открытых штрихов в минус.
    if (stroke->isEnded()) return;

    stroke->endStroke();
    if (m_openedStrokes > 0) --m_openedStrokes;
}

bool StrokeQueue::cancelStroke(KisStrokeId id) {
    KisStrokeSP stroke = id.toStrongRef();
    if (!stroke) return false;

    if (!stroke->isEnded()) {
        stroke->cancelStroke();
        if (m_openedStrokes > 0) --m_openedStrokes;
    }
    return true;
}

bool StrokeQueue::tryCancelCurrentStrokeAsync() {
    if (m_strokes.isEmpty()) return false;

    // Как в Krita: асинхронно отменяем только уже закрытые штрихи, иначе владелец id может
    // остаться с висячим указателем. Открытые штрихи отменяет их владелец (cancelStroke()).
    for (const KisStrokeSP &stroke : m_strokes) {
        if (stroke && !stroke->isEnded()) return false;
    }

    // Не отменяем непрерываемый «хвост»: такой штрих — стена для всех, кто стоит раньше.
    const int count = int(m_strokes.size());
    int firstToCancel = count;
    for (int i = count - 1; i >= 0; --i) {
        if (!m_strokes.at(i) || !m_strokes.at(i)->isAsynchronouslyCancellable()) break;
        firstToCancel = i;
    }

    bool anythingCancelled = false;
    for (int i = firstToCancel; i < count; ++i) {
        KisStrokeSP stroke = m_strokes.at(i);
        if (!stroke || stroke->isCancelled()) continue;
        stroke->cancelStroke();
        anythingCancelled = true;
    }
    return anythingCancelled;
}

UndoResult StrokeQueue::tryUndoLastStrokeAsync() {
    KisStrokeSP last;
    const int count = int(m_strokes.size());
    for (int i = count - 1; i >= 0; --i) {
        KisStrokeSP stroke = m_strokes.at(i);
        if (!stroke) continue;
        if (stroke->isCancelled()) continue;
        last = stroke;
        break;
    }

    if (!last) return UNDO_FAIL;
    // Незакрытый штрих ещё принадлежит пользователю: отменять его «отменой» нельзя.
    if (!last->isEnded()) return UNDO_FAIL;
    // Джоб уже выполняется (у нас — выполнен синхронно) — откатить нечем, ждём.
    if (!last->canCancel()) return UNDO_WAIT;

    last->cancelStroke();
    return UNDO_OK;
}

bool StrokeQueue::processQueue() {
    bool processed = false;
    while (processOneJob()) processed = true;
    return processed;
}

int StrokeQueue::runAll() {
    const qint32 before = m_executedJobs;
    processQueue();
    return m_executedJobs - before;
}

bool StrokeQueue::processOneJob() {
    if (m_strokes.isEmpty()) return false;

    KisStrokeSP stroke = m_strokes.head();
    if (!stroke) {
        m_strokes.dequeue();
        return true;
    }

    // Аналог KisStrokesQueue::Private::loadStroke(): эксклюзивность определяет головной штрих.
    m_needsExclusiveAccess = stroke->isExclusive();

    if (stroke->hasJobs()) {
        KisStrokeJob *job = stroke->popOneJob();
        if (!job) return false;
        job->run();
        delete job;
        ++m_executedJobs;
        return true;
    }

    // Джобов нет. Закрытый штрих уходит из очереди — ровно как checkStrokeState() в Krita.
    // Открытый штрих без джобов держит очередь (он ещё может получить addJob()), и это
    // не зависание: владелец обязан позвать addJob()/endStroke()/cancelStroke().
    if (stroke->isEnded()) {
        m_strokes.dequeue();
        m_needsExclusiveAccess = false;
        return true;
    }
    return false;
}

qint32 StrokeQueue::sizeMetric() const {
    if (m_strokes.isEmpty()) return 0;
    // Та же «грубая» формула, что в KisStrokesQueue::sizeMetric().
    return qMax<qint32>(1, m_strokes.head()->numJobs()) * qint32(m_strokes.size());
}

QString StrokeQueue::currentStrokeName() const {
    return m_strokes.isEmpty() ? QString() : m_strokes.head()->name().toString();
}

void StrokeQueue::clear() {
    while (!m_strokes.isEmpty()) {
        KisStrokeSP stroke = m_strokes.dequeue();
        if (!stroke) continue;

        if (!stroke->isEnded()) {
            // Закрываем штрих без выполнения cancel-джоба: он нам не нужен при остановке.
            stroke->cancelStroke();
        }
        // KisStroke::~KisStroke() требует пустую очередь джобов.
        while (KisStrokeJob *job = stroke->popOneJob()) {
            delete job;
        }
    }
    m_openedStrokes = 0;
    m_needsExclusiveAccess = false;
}

void StrokeQueue::addMutatedJobs(KisStrokeId strokeId, const QVector<KisStrokeJobData *> list) {
    KisStrokeSP stroke = strokeId.toStrongRef();
    // Штрих мог уже уйти из очереди (его джобы выполнились) — тогда добавлять некуда.
    if (!stroke) {
        qDeleteAll(list);
        return;
    }

    // ЗАКРЫТЫЙ, но ещё не выполненный штрих — не повод отбрасывать подзадачу: именно так и
    // работает upstream (KisStrokesQueue::addMutatedJobs() не смотрит на isEnded()). Джоб
    // встанет перед первым «своим» джобом, то есть перед finish, и успеет выполниться.
    // Это отличие от addJob(): там закрытый штрих новых джобов не принимает (наша защита от
    // утечек), а подзадачи — часть контракта addMutatedJobs() из kis_stroke_strategy.h.
    stroke->addMutatedJobs(list);
}

KisLodPreferences StrokeQueue::lodPreferences() const {
    // LOD выключен: у нас нет ни проекции, ни тайлов, поэтому и предпочтений нет.
    return KisLodPreferences();
}

}  // namespace vt
