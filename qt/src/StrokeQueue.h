#pragma once

#include <QQueue>
#include <QSharedPointer>
#include <QString>
#include <QVector>
#include <QWeakPointer>

#include "KisLodPreferences.h"
#include "KisStrokesQueueMutatedJobInterface.h"
#include "kis_shared_ptr.h"
#include "kis_strokes_queue_undo_result.h"
#include "kis_types.h"

class KisStrokeJobData;
class KisStrokeStrategy;

namespace vt {

/**
 * Очередь штрихов — наш слой над типами Krita-блока 4.
 *
 * Из Krita взяты как есть `KisStroke`, `KisStrokeJob`, `KisStrokeJobData`,
 * `KisStrokeJobStrategy`, `KisStrokeStrategy`, `KisLodPreferences`,
 * `KisStrokesQueueMutatedJobInterface` и `UndoResult`. А вот сама
 * `KisStrokesQueue` (`libs/image/kis_strokes_queue.{h,cpp}`) не переносится: её замыкание —
 * 92 файла, из них 38 pigment, плюс paint device, слои, PSD и `KisUpdaterContext` (78 файлов).
 * Поэтому здесь повторена **семантика** её публичного API, но без пула потоков и без
 * тайлов/документа (они приезжают в Блоке 6):
 *
 *   * штрихи живут в FIFO, джобы головного штриха выполняются строго по одному;
 *   * порядок «как в Krita»: init → dab… → finish; отмена ставит cancel-джоб в конец;
 *   * `SEQUENTIAL`/`BARRIER` держат очередь до завершения предыдущего джоба — у нас это
 *     выполняется автоматически, потому что обработчик один и тот же поток;
 *   * эксклюзивные штрихи сообщают об этом через `needsExclusiveAccess()`.
 *
 * Чего здесь нет и почему (см. docs/qt/krita-blocks.md, §4):
 *   * LOD-штрихов и пары «buddy»: LOD включается в Krita на больших изображениях, у нас
 *     нет ни тайлов, ни проекции (Блок 6), поэтому все штрихи — `KisStroke::LEGACY`;
 *   * mutex'ов: джобы выполняются в GUI-потоке, а не в пуле `KisUpdaterContext`;
 *   * `KisUpdaterContext`-снимков (merge/external jobs): у нас нет update-джобов вовсе.
 *
 * Отличия от upstream, которые сделаны сознательно (иначе возможны зависшие состояния):
 *   * `endStroke()` дважды не уменьшает счётчик открытых штрихов;
 *   * `cancelStroke()` после завершения штриха не считается ошибкой, но и счётчик не трогает;
 *   * `addJob()` для завершённого/неизвестного штриха не течёт: данные удаляются
 *     (в `KisStrokesQueue::addJob()` они бы остались висеть);
 *   * `addMutatedJobs()` принимает подзадачу и для закрытого, но ещё не выполненного штриха —
 *     ровно как `KisStrokesQueue` (иначе `addMutatedJob()` из последнего джоба штриха теряется);
 *   * `tryUndoLastStrokeAsync()` отменяет последний завершённый штрих и класса LEGACY:
 *     в Krita отмена законченного штриха идёт через стек undo (Блоки 5+), которого у нас пока нет.
 */
class StrokeQueue : public KisStrokesQueueMutatedJobInterface {
public:
    StrokeQueue();
    ~StrokeQueue() override;

    /** Открыть штрих: стратегия становится владельцем его джобов (объект не забирается). */
    KisStrokeId startStroke(KisStrokeStrategy *strategy);

    /** Добавить джоб в открытый штрих; данные (data) забирает штрих. */
    void addJob(KisStrokeId id, KisStrokeJobData *data);

    /** Закрыть штрих: в очередь встанет finish-джоб. */
    void endStroke(KisStrokeId id);

    /** Отменить штрих (Esc). true — штрих ещё существовал, false — он уже убран из очереди. */
    bool cancelStroke(KisStrokeId id);

    /** Отменить все завершённые, но ещё не выполненные штрихи (как Krita на Esc). */
    bool tryCancelCurrentStrokeAsync();

    /** Отменить последний завершённый штрих; UNDO_WAIT — он ещё выполняется. */
    UndoResult tryUndoLastStrokeAsync();

    /** Выполнить все готовые джобы. true — что-то выполнилось. */
    bool processQueue();

    /** Выполнить очередь до пустоты; возвращает число выполненных джобов. */
    int runAll();

    bool isEmpty() const { return m_strokes.isEmpty(); }
    bool isIdle() const { return m_strokes.isEmpty(); }
    bool hasOpenedStrokes() const { return m_openedStrokes > 0; }
    qint32 openedStrokes() const { return m_openedStrokes; }
    qint32 strokeCount() const { return qint32(m_strokes.size()); }
    qint32 executedJobs() const { return m_executedJobs; }
    bool needsExclusiveAccess() const { return m_needsExclusiveAccess; }

    /** Метрика нагрузки — та же формула, что у KisStrokesQueue::sizeMetric(). */
    qint32 sizeMetric() const;

    QString currentStrokeName() const;

    /** Отменить и выбросить всё (остановка приложения, смена документа). */
    void clear();

    // KisStrokesQueueMutatedJobInterface: подзадачи из выполняемого джоба.
    void addMutatedJobs(KisStrokeId strokeId, const QVector<KisStrokeJobData *> list) override;
    KisLodPreferences lodPreferences() const override;

private:
    /** Один шаг обработчика: ровно как processOneJob() в KisStrokesQueue. */
    bool processOneJob();

    QQueue<KisStrokeSP> m_strokes;
    qint32 m_openedStrokes = 0;
    qint32 m_executedJobs = 0;
    bool m_needsExclusiveAccess = false;
};

}  // namespace vt
