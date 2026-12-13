// Тест Krita-блока 4: очередь штрихов.
//
// Проверяется:
//   * типы Krita как есть: KisStrokeJobData (Sequentiality/Exclusivity), KisStrokeJob,
//     KisStrokeStrategy (флаги, подзадачи), KisStroke (init → dab → finish, отмена),
//     KUndo2MagicString (имя штриха для будущей истории правок);
//   * наша очередь vt::StrokeQueue: FIFO штрихов, порядок джобов внутри штриха, «открытый»
//     штрих держит очередь (barrier), завершение, отмена до/после старта, отмена уже
//     завершённого штриха, двойной endStroke(), addJob() для неизвестного/закрытого штриха,
//     пустая очередь, метрика нагрузки, эксклюзивность, уничтожение с открытым штрихом;
//   * подзадачи (addMutatedJob) попадают в очередь перед следующим «своим» джобом;
//   * интеграция с реальным движком оттисков: vt::PaintStrokeStrategy + vt::StrokeStepper
//     ставят оттиски через очередь, а отмена снимает оттиски только этого штриха.
//
// ВАЖНО: стратегию штриха (KisStrokeStrategy) удаляет сам KisStroke — так же, как в Krita
// (QScopedPointer<KisStrokeStrategy> m_strokeStrategy в kis_stroke.h). Поэтому в тестах
// стратегии создаются через new и никогда не удаляются вызывающим кодом.

#include <QPointF>
#include <QString>
#include <QStringList>
#include <QtGlobal>

#include <cstdio>
#include <memory>

#include "BrushPreset.h"
#include "PaintStrokeStrategy.h"
#include "StrokeQueue.h"
#include "StrokeStepper.h"
#include "kis_stroke_job_strategy.h"
#include "kis_stroke_strategy.h"
#include "kundo2magicstring.h"

namespace {

int g_failures = 0;

void check(bool ok, const char* what) {
    if (!ok) {
        std::printf("FAIL: %s\n", what);
        ++g_failures;
    }
}

/** Сравнение журналов: при расхождении печатает фактический порядок (иначе не видно, что не так). */
void checkText(const QString& actual, const QString& expected, const char* what) {
    if (actual != expected) {
        std::printf("FAIL: %s\n  получено: \"%s\"\n  ожидалось: \"%s\"\n", what,
                    actual.toUtf8().constData(), expected.toUtf8().constData());
        ++g_failures;
    }
}

// ---------------------------------------------------------------------------------------
// Вспомогательные типы: штрих, который пишет журнал вместо рисования.
// ---------------------------------------------------------------------------------------

class LogJobData : public KisStrokeJobData {
public:
    explicit LogJobData(const QString& tag, Sequentiality sequentiality = SEQUENTIAL)
        : KisStrokeJobData(sequentiality, NORMAL)
        , m_tag(tag) {
    }
    QString tag() const { return m_tag; }

private:
    QString m_tag;
};

/** Данные, считающие своё время жизни: addJob() обязан удалять их, а не течь. */
class TrackedJobData : public KisStrokeJobData {
public:
    TrackedJobData() { ++alive; }
    ~TrackedJobData() override { --alive; }
    static int alive;
};

int TrackedJobData::alive = 0;

class RecStrategy;

class RecJobStrategy : public KisStrokeJobStrategy {
public:
    explicit RecJobStrategy(RecStrategy* owner, const QString& debugId)
        : m_owner(owner)
        , m_debugId(debugId) {
    }
    void run(KisStrokeJobData* data) override;
    QString debugId() const override { return m_debugId; }

private:
    RecStrategy* m_owner;
    QString m_debugId;
};

/** Штрих-журнал: каждая фаза пишет строку, чтобы порядок джобов был виден в тесте. */
class RecStrategy : public KisStrokeStrategy {
public:
    RecStrategy(const QString& name, QStringList* log, bool withInitJob = true, bool exclusive = false)
        : KisStrokeStrategy(QLatin1String("RecStroke"), kundo2_noi18n(name))
        , m_name(name)
        , m_log(log)
        , m_withInitJob(withInitJob) {
        setExclusive(exclusive);
    }

    KisStrokeJobStrategy* createInitStrategy() override {
        return m_withInitJob ? new RecJobStrategy(this, m_name + QStringLiteral(":init")) : nullptr;
    }
    KisStrokeJobStrategy* createDabStrategy() override {
        return new RecJobStrategy(this, m_name + QStringLiteral(":dab"));
    }
    KisStrokeJobStrategy* createFinishStrategy() override {
        return new RecJobStrategy(this, m_name + QStringLiteral(":finish"));
    }
    KisStrokeJobStrategy* createCancelStrategy() override {
        return new RecJobStrategy(this, m_name + QStringLiteral(":cancel"));
    }

    KisStrokeJobData* createInitData() override { return m_withInitJob ? new LogJobData(m_name + QStringLiteral(":init")) : nullptr; }
    KisStrokeJobData* createFinishData() override { return new LogJobData(m_name + QStringLiteral(":finish")); }
    KisStrokeJobData* createCancelData() override { return new LogJobData(m_name + QStringLiteral(":cancel")); }

    LogJobData* dabData(int index) const { return new LogJobData(m_name + QStringLiteral(":dab%1").arg(index)); }

    /** Подзадача изнутри выполняемого джоба — как в paintop'ах Krita. */
    void addMutated(const QString& tag) { addMutatedJob(new LogJobData(tag)); }

    void append(const QString& tag) { m_log->append(tag); }

    QString strokeName() const { return m_name; }

private:
    QString m_name;
    QStringList* m_log;
    bool m_withInitJob;
};

void RecJobStrategy::run(KisStrokeJobData* data) {
    auto* logData = dynamic_cast<LogJobData*>(data);
    if (m_owner && logData) m_owner->append(logData->tag());
}

QString joined(const QStringList& list) { return list.join(QStringLiteral(" ")); }

// ---------------------------------------------------------------------------------------
// 1. Порядок джобов внутри одного штриха и корректное завершение
// ---------------------------------------------------------------------------------------
void testJobOrderWithinStroke() {
    QStringList log;
    vt::StrokeQueue queue;
    auto* strategy = new RecStrategy(QStringLiteral("A"), &log);

    const KisStrokeId id = queue.startStroke(strategy);
    check(!queue.isEmpty(), "после startStroke() очередь не пуста");
    check(queue.hasOpenedStrokes(), "штрих считается открытым");
    check(queue.openedStrokes() == 1, "счётчик открытых штрихов = 1");
    check(queue.currentStrokeName() == QStringLiteral("A"), "имя головного штриха берётся из стратегии");

    queue.addJob(id, strategy->dabData(1));
    queue.addJob(id, strategy->dabData(2));
    queue.addJob(id, strategy->dabData(3));
    queue.endStroke(id);
    check(!queue.hasOpenedStrokes(), "endStroke() закрывает штрих");

    const int executed = queue.runAll();
    check(executed == 5, "выполнены init + 3 dab + finish");
    checkText(joined(log), QStringLiteral("A:init A:dab1 A:dab2 A:dab3 A:finish"),
              "порядок джобов: init → dab… → finish");
    check(queue.executedJobs() == 5, "счётчик выполненных джобов совпадает");
    check(queue.isEmpty(), "после завершения очередь пуста");
    check(queue.sizeMetric() == 0, "метрика нагрузки пустой очереди = 0");
    check(!queue.needsExclusiveAccess(), "обычный штрих не требует эксклюзивного доступа");
}

// ---------------------------------------------------------------------------------------
// 2. Штрихи идут в порядке открытия (FIFO), а не в порядке закрытия
// ---------------------------------------------------------------------------------------
void testStrokesAreFifo() {
    QStringList log;
    vt::StrokeQueue queue;
    auto* a = new RecStrategy(QStringLiteral("A"), &log);
    auto* b = new RecStrategy(QStringLiteral("B"), &log);

    const KisStrokeId idA = queue.startStroke(a);
    const KisStrokeId idB = queue.startStroke(b);
    check(queue.strokeCount() == 2, "в очереди два штриха");
    check(queue.sizeMetric() == 2, "метрика: 1 джоб головного штриха × 2 штриха");

    queue.addJob(idA, a->dabData(1));
    queue.addJob(idB, b->dabData(1));
    // B закрывается раньше A — очередь всё равно обязана закончить A первой.
    queue.endStroke(idB);

    queue.addJob(idA, a->dabData(2));
    queue.endStroke(idA);
    queue.runAll();

    checkText(joined(log), QStringLiteral("A:init A:dab1 A:dab2 A:finish B:init B:dab1 B:finish"),
              "штрихи выполняются в порядке открытия, каждый — целиком");
    check(queue.isEmpty() && !queue.hasOpenedStrokes(), "очередь пуста, открытых штрихов нет");
}

// ---------------------------------------------------------------------------------------
// 3. Открытый штрих без джобов держит очередь (barrier), а не пропускает следующий
// ---------------------------------------------------------------------------------------
void testOpenStrokeHoldsQueue() {
    QStringList log;
    vt::StrokeQueue queue;
    // Стратегия без init-джоба: штрих сразу «инициализирован» и может висеть без работы.
    auto* a = new RecStrategy(QStringLiteral("A"), &log, /*withInitJob=*/false);
    auto* b = new RecStrategy(QStringLiteral("B"), &log);

    const KisStrokeId idA = queue.startStroke(a);
    queue.addJob(idA, a->dabData(1));
    check(queue.processQueue(), "джоб открытого штриха выполняется");
    checkText(joined(log), QStringLiteral("A:dab1"), "выполнен только джоб A");

    const KisStrokeId idB = queue.startStroke(b);
    queue.addJob(idB, b->dabData(1));
    queue.endStroke(idB);

    check(!queue.processQueue(), "пока A открыт, джобы B не выполняются");
    checkText(joined(log), QStringLiteral("A:dab1"), "журнал не изменился: B ждёт A");

    queue.endStroke(idA);
    queue.runAll();
    checkText(joined(log), QStringLiteral("A:dab1 A:finish B:init B:dab1 B:finish"),
              "после закрытия A очередь доделывает A и только потом B");
    check(queue.isEmpty(), "зависших штрихов не осталось");
}

// ---------------------------------------------------------------------------------------
// 4. Отмена до старта: джобы выбрасываются, cancel-джоб не нужен
// ---------------------------------------------------------------------------------------
void testCancelBeforeStart() {
    QStringList log;
    vt::StrokeQueue queue;
    auto* a = new RecStrategy(QStringLiteral("A"), &log);

    const KisStrokeId id = queue.startStroke(a);
    queue.addJob(id, a->dabData(1));
    check(queue.cancelStroke(id), "отмена существующего штриха возвращает true");
    check(!queue.hasOpenedStrokes(), "отмена закрывает штрих");

    queue.runAll();
    check(log.isEmpty(), "неинициализированный штрих не выполняет ни одного джоба");
    check(queue.isEmpty(), "очередь пуста: отменённый штрих убран");
}

// ---------------------------------------------------------------------------------------
// 5. Отмена идущего штриха: выполняется cancel, остальные джобы не выполняются
// ---------------------------------------------------------------------------------------
void testCancelRunningStroke() {
    QStringList log;
    vt::StrokeQueue queue;
    auto* a = new RecStrategy(QStringLiteral("A"), &log);
    auto* b = new RecStrategy(QStringLiteral("B"), &log);

    const KisStrokeId idA = queue.startStroke(a);
    queue.processQueue();  // выполнился init → штрих инициализирован
    queue.addJob(idA, a->dabData(1));
    queue.processQueue();

    const KisStrokeId idB = queue.startStroke(b);
    queue.addJob(idB, b->dabData(1));

    check(queue.cancelStroke(idA), "отмена идущего штриха");
    queue.cancelStroke(idA);  // повторная отмена того же id: допустима и ничего не делает
    check(queue.openedStrokes() == 1, "счётчик открытых штрихов уменьшился ровно один раз");
    queue.runAll();

    const QStringList expected = QStringList() << QStringLiteral("A:init") << QStringLiteral("A:dab1")
                                               << QStringLiteral("A:cancel") << QStringLiteral("B:init")
                                               << QStringLiteral("B:dab1");
    checkText(joined(log), expected.join(QStringLiteral(" ")),
              "после отмены A выполняется cancel, а B идёт следом");
    // A убран из очереди, но B в ней остался — очередь не пуста.
    check(queue.strokeCount() == 1, "отменённый штрих убран из очереди, B остался");
    check(queue.openedStrokes() == 1, "B всё ещё открыт");
    queue.cancelStroke(idB);
    queue.runAll();
    check(queue.isEmpty() && !queue.hasOpenedStrokes(), "после отмены B очередь пуста");
}

// ---------------------------------------------------------------------------------------
// 6. Граничные случаи идентификаторов: пустой, неизвестный, уже завершённый
// ---------------------------------------------------------------------------------------
void testInvalidIds() {
    QStringList log;
    vt::StrokeQueue queue;

    // Пустой id (штрих никогда не создавался).
    const KisStrokeId empty;
    check(!queue.cancelStroke(empty), "отмена пустого id → false");
    queue.endStroke(empty);                      // не должно падать и не должно трогать счётчики
    queue.addJob(empty, new LogJobData(QStringLiteral("orphan")));
    check(!queue.hasOpenedStrokes(), "счётчик открытых штрихов не ушёл в минус");
    check(queue.executedJobs() == 0, "джоб неизвестного штриха не выполняется");

    // Завершённый штрих: id больше не разрешается, очередь не застревает.
    auto* a = new RecStrategy(QStringLiteral("A"), &log);
    const KisStrokeId id = queue.startStroke(a);
    queue.endStroke(id);
    queue.runAll();
    check(!queue.cancelStroke(id), "отмена уже убранного штриха → false");
    check(queue.isEmpty() && !queue.hasOpenedStrokes(), "очередь не застряла");

    queue.addJob(id, new LogJobData(QStringLiteral("late")));
    queue.runAll();
    checkText(joined(log), QStringLiteral("A:init A:finish"), "поздний addJob() игнорируется");
}

// ---------------------------------------------------------------------------------------
// 7. Двойной endStroke() и addJob() после закрытия: без зависших состояний и без утечек
// ---------------------------------------------------------------------------------------
void testDoubleEndAndLateAdd() {
    QStringList log;
    vt::StrokeQueue queue;
    auto* a = new RecStrategy(QStringLiteral("A"), &log);

    const KisStrokeId id = queue.startStroke(a);
    queue.endStroke(id);
    queue.endStroke(id);  // двойное закрытие
    check(queue.openedStrokes() == 0, "двойной endStroke() не уводит счётчик в минус");

    TrackedJobData::alive = 0;
    queue.addJob(id, new TrackedJobData());  // данные после закрытия
    check(TrackedJobData::alive == 0, "addJob() после endStroke() удаляет данные, а не течёт");

    queue.addJob(id, nullptr);
    queue.runAll();
    checkText(joined(log), QStringLiteral("A:init A:finish"), "закрытый штрих не получает новых джобов");
    check(queue.executedJobs() == 2, "выполнены только init и finish");
}

// ---------------------------------------------------------------------------------------
// 8. tryCancelCurrentStrokeAsync(): только закрытые штрихи, как в Krita
// ---------------------------------------------------------------------------------------
void testTryCancelCurrentStrokeAsync() {
    QStringList log;
    vt::StrokeQueue queue;
    check(!queue.tryCancelCurrentStrokeAsync(), "пустая очередь: отменять нечего");

    // Штрих, который уже начался (init выполнен): отмена обязана выполнить cancel-джоб,
    // но не выполнять ни одного dab-джоба.
    auto* a = new RecStrategy(QStringLiteral("A"), &log);
    const KisStrokeId id = queue.startStroke(a);
    queue.processQueue();  // выполнился init
    queue.addJob(id, a->dabData(1));
    check(!queue.tryCancelCurrentStrokeAsync(), "открытый штрих асинхронно не отменяется");

    queue.endStroke(id);
    check(queue.tryCancelCurrentStrokeAsync(), "закрытый, но не выполненный штрих отменяется");
    check(!queue.tryCancelCurrentStrokeAsync(), "повторная отмена: отменять уже нечего");

    queue.runAll();
    checkText(joined(log), QStringLiteral("A:init A:cancel"),
              "из закрытого штриха выполняется cancel, а незавершённая работа отброшена");
    check(queue.isEmpty(), "очередь пуста после отмены");
}

// ---------------------------------------------------------------------------------------
// 9. tryUndoLastStrokeAsync(): UndoResult и отмена последнего штриха
// ---------------------------------------------------------------------------------------
void testTryUndoLastStroke() {
    QStringList log;
    vt::StrokeQueue queue;
    check(queue.tryUndoLastStrokeAsync() == UNDO_FAIL, "пустая очередь: UNDO_FAIL");

    auto* a = new RecStrategy(QStringLiteral("A"), &log);
    auto* b = new RecStrategy(QStringLiteral("B"), &log);

    // Штрих начался и закрыт: откатывать можно — очередь отменит его cancel-джобом.
    const KisStrokeId idA = queue.startStroke(a);
    queue.processQueue();  // init выполнен, штрих «инициализирован»
    queue.endStroke(idA);

    check(queue.tryUndoLastStrokeAsync() == UNDO_OK, "последний закрытый штрих отменяется");
    check(queue.tryUndoLastStrokeAsync() == UNDO_FAIL, "повторный undo не находит, что отменять");
    queue.runAll();
    checkText(joined(log), QStringLiteral("A:init A:cancel"), "отменённый штрих выполнил только cancel");

    // Открытый штрих отменой undo не трогаем: он принадлежит пользователю.
    const KisStrokeId idB = queue.startStroke(b);
    check(queue.tryUndoLastStrokeAsync() == UNDO_FAIL, "открытый штрих не отменяется undo-путём");
    check(queue.hasOpenedStrokes(), "B остался открытым");
    queue.cancelStroke(idB);
    queue.runAll();
    check(queue.isEmpty(), "очередь пуста");
}

// ---------------------------------------------------------------------------------------
// 10. Подзадачи (addMutatedJob) встают перед следующим «своим» джобом
// ---------------------------------------------------------------------------------------
namespace {

class MutatingStrategy;

/** dab-джоб, который на первом выполнении добавляет подзадачу (как paintop Krita). */
class MutatingJobStrategy : public KisStrokeJobStrategy {
public:
    explicit MutatingJobStrategy(MutatingStrategy* owner)
        : m_owner(owner) {
    }
    void run(KisStrokeJobData* data) override;
    QString debugId() const override { return QStringLiteral("mutating-dab"); }

private:
    MutatingStrategy* m_owner;
};

class MutatingStrategy : public RecStrategy {
public:
    using RecStrategy::RecStrategy;

    KisStrokeJobStrategy* createDabStrategy() override { return new MutatingJobStrategy(this); }

    int dabSeen = 0;
};

void MutatingJobStrategy::run(KisStrokeJobData* data) {
    auto* logData = dynamic_cast<LogJobData*>(data);
    if (!m_owner || !logData) return;
    m_owner->append(logData->tag());
    if (++m_owner->dabSeen == 1) m_owner->addMutated(QStringLiteral("A:mutated"));
}

}  // namespace

void testMutatedJobs() {
    QStringList log;
    vt::StrokeQueue queue;
    auto* strategy = new MutatingStrategy(QStringLiteral("A"), &log);

    const KisStrokeId id = queue.startStroke(strategy);
    queue.addJob(id, strategy->dabData(1));
    queue.addJob(id, strategy->dabData(2));
    queue.endStroke(id);
    queue.runAll();

    checkText(joined(log), QStringLiteral("A:init A:dab1 A:mutated A:dab2 A:finish"),
              "подзадача выполняется до следующего «своего» джоба (как в KisStrokesQueue)");
    check(queue.isEmpty(), "очередь пуста: подзадачи не застряли");
}

// ---------------------------------------------------------------------------------------
// 11. Эксклюзивный штрих сообщает об этом очереди
// ---------------------------------------------------------------------------------------
void testExclusiveStroke() {
    QStringList log;
    vt::StrokeQueue queue;
    auto* exclusive = new RecStrategy(QStringLiteral("X"), &log, true, /*exclusive=*/true);

    const KisStrokeId id = queue.startStroke(exclusive);
    queue.processQueue();  // загрузка головного штриха
    check(queue.needsExclusiveAccess(), "эксклюзивный штрих выставил needsExclusiveAccess()");

    queue.endStroke(id);
    queue.runAll();
    check(!queue.needsExclusiveAccess(), "после завершения флаг снят");
    check(queue.isEmpty(), "очередь пуста");
}

// ---------------------------------------------------------------------------------------
// 12. Интеграция: реальный движок оттисков рисует через очередь, отмена откатывает штрих
// ---------------------------------------------------------------------------------------
void testPaintStrokeIntegration() {
    const vt::BrushPreset preset = vt::BrushPreset::defaultPreset();
    vt::StrokeStepper stepper{preset};
    QVector<vt::KritaDab> dabs;
    vt::StrokeQueue queue;

    // Стратегия создаётся в куче: владельцем становится KisStroke (как в Krita), поэтому
    // стековый объект дал бы двойное удаление. Итоги читаем из PaintStrokeResult — он живёт
    // дольше стратегии.
    vt::PaintStrokeResult firstResult;
    auto* first = new vt::PaintStrokeStrategy(&stepper, &dabs, &firstResult, QPointF(0, 0), 0.0);
    const KisStrokeId firstId = queue.startStroke(first);
    queue.processQueue();  // init-джоб: оттиск в точке касания
    check(!dabs.isEmpty(), "init-джоб поставил первый оттиск");

    for (int i = 1; i <= 20; ++i) {
        queue.addJob(firstId, first->createDabData(QPointF(i * 3.0, 0.0), i * 1.0));
    }
    queue.endStroke(firstId);
    queue.runAll();

    check(firstResult.finished, "finish-джоб выполнен: штрих закрыт");
    check(firstResult.dabCount == 20, "каждый dab-джоб выполнился ровно один раз");
    check(!dabs.isEmpty(), "штрих оставил оттиски");
    check(queue.isEmpty() && !queue.hasOpenedStrokes(), "после завершения очередь пуста");
    const int firstStrokeDabs = int(dabs.size());

    // Второй штрих отменяем: его оттиски должны исчезнуть, а оттиски первого — остаться.
    vt::PaintStrokeResult secondResult;
    auto* second = new vt::PaintStrokeStrategy(&stepper, &dabs, &secondResult, QPointF(0, 50), 30.0);
    const KisStrokeId secondId = queue.startStroke(second);
    queue.processQueue();
    queue.addJob(secondId, second->createDabData(QPointF(30, 50), 31.0));
    queue.addJob(secondId, second->createDabData(QPointF(60, 50), 32.0));
    queue.runAll();
    check(int(dabs.size()) > firstStrokeDabs, "второй штрих поставил оттиски");
    check(!secondResult.finished, "отменяемый штрих не дошёл до finish");

    check(queue.cancelStroke(secondId), "отмена второго штриха");
    queue.runAll();
    check(secondResult.cancelledDabs > 0, "cancel-джоб снял оттиски второго штриха");
    check(int(dabs.size()) == firstStrokeDabs, "оттиски первого штриха не тронуты");
    check(queue.isEmpty() && !queue.hasOpenedStrokes(), "после отмены очередь пуста");

    // Третий штрих: два события пера и нормальное завершение.
    vt::PaintStrokeResult thirdResult;
    auto* third = new vt::PaintStrokeStrategy(&stepper, &dabs, &thirdResult, QPointF(0, 100), 40.0);
    const KisStrokeId thirdId = queue.startStroke(third);
    queue.addJob(thirdId, third->createDabData(QPointF(40, 100), 41.0));
    queue.endStroke(thirdId);
    queue.runAll();
    check(thirdResult.finished && thirdResult.cancelledDabs == 0, "третий штрих завершён без отмены");
    check(int(dabs.size()) > firstStrokeDabs, "оттиски третьего штриха на месте");

    // Пустая очередь: новых джобов нет, отменять нечего.
    check(!queue.cancelStroke(firstId), "id завершённого штриха больше не действует");
    check(!queue.processQueue(), "на пустой очереди процессор ничего не делает");
}

// ---------------------------------------------------------------------------------------
// 13. Уничтожение очереди с открытым штрихом не оставляет зависших состояний
// ---------------------------------------------------------------------------------------
void testDestroyWithOpenStroke() {
    QStringList log;
    auto* a = new RecStrategy(QStringLiteral("A"), &log);

    {
        auto queue = std::make_unique<vt::StrokeQueue>();
        const KisStrokeId id = queue->startStroke(a);
        queue->processQueue();
        queue->addJob(id, a->dabData(1));
        // Штрих не закрыт — очередь уничтожается как есть.
    }
    checkText(joined(log), QStringLiteral("A:init"), "незакрытый штрих не выполнял dab-джоб");
}

}  // namespace

int main() {
    testJobOrderWithinStroke();
    testStrokesAreFifo();
    testOpenStrokeHoldsQueue();
    testCancelBeforeStart();
    testCancelRunningStroke();
    testInvalidIds();
    testDoubleEndAndLateAdd();
    testTryCancelCurrentStrokeAsync();
    testTryUndoLastStroke();
    testMutatedJobs();
    testExclusiveStroke();
    testPaintStrokeIntegration();
    testDestroyWithOpenStroke();

    if (g_failures == 0) {
        std::printf("OK: Krita-блок 4 (очередь штрихов) пройден\n");
    }
    return g_failures == 0 ? 0 : 1;
}
