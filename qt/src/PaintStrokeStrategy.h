#pragma once

#include <QPointF>
#include <QString>
#include <QVector>

#include "StrokeStepper.h"
#include "kis_stroke_job_strategy.h"
#include "kis_stroke_strategy.h"

namespace vt {

class PaintStrokeStrategy;

/**
 * Данные джоба рисующего штриха — наш аналог `KisDabStrokeJobData` из paintop'ов Krita.
 *
 * В Krita джоб-данные несут точку пера, время и давление, а стратегии init/dab/finish/cancel
 * решают, что с ними делать. Здесь ровно то же самое, только вместо paint device — `StrokeStepper`
 * (движок оттисков Блоков 2–3).
 */
class PaintStrokeJobData : public KisStrokeJobData {
public:
    enum Type {
        InitJob,
        DabJob,
        FinishJob,
        CancelJob
    };

    PaintStrokeJobData(Type type, const QPointF& pos = QPointF(), qreal timeMs = 0.0, qreal pressure = 1.0,
                       Sequentiality sequentiality = SEQUENTIAL);

    Type type() const { return m_type; }
    QPointF pos() const { return m_pos; }
    qreal timeMs() const { return m_timeMs; }
    qreal pressure() const { return m_pressure; }

    /** LOD-клонов у нас нет: все штрихи LEGACY, клонировать нечего. */
    KisStrokeJobData* createLodClone(int levelOfDetail) override;

private:
    Type m_type;
    QPointF m_pos;
    qreal m_timeMs;
    qreal m_pressure;
};

/**
 * Итог штриха, который живёт **вне** стратегии.
 *
 * `KisStroke` владеет стратегией (`QScopedPointer<KisStrokeStrategy>` в `kis_stroke.h`) и
 * удаляет её вместе с собой — ровно как в Krita. Значит, спрашивать «штрих завершён?» у самой
 * стратегии после `processQueue()` нельзя: объекта уже нет. Поэтому итог пишется в структуру,
 * которой владеет вызывающий код (холст или тест), а сама стратегия только заполняет её.
 */
struct PaintStrokeResult {
    int dabCount = 0;
    int cancelledDabs = 0;
    bool finished = false;

    void reset() {
        dabCount = 0;
        cancelledDabs = 0;
        finished = false;
    }
};

/** Стратегия одного вида джобов: делегирует работу владельцу-штриху. */
class PaintStrokeJobStrategy : public KisStrokeJobStrategy {
public:
    PaintStrokeJobStrategy(PaintStrokeStrategy* owner, const QString& debugId);

    void run(KisStrokeJobData* data) override;
    QString debugId() const override;

private:
    PaintStrokeStrategy* m_owner;
    QString m_debugId;
};

/**
 * Стратегия рисующего штриха (`KisStrokeStrategy` из Krita-блока 4 + наш `StrokeStepper`).
 *
 * Жизненный цикл — как у любого paintop-штриха Krita:
 *   * init — оттиск в точке касания (`StrokeStepper::begin()`);
 *   * dab  — по одному на каждое событие пера (`StrokeStepper::stepTo()`);
 *   * finish — штрих закрыт, оттиски остаются на холсте;
 *   * cancel — откат: оттиски этого штриха снимаются с холста.
 *
 * Оттиски складываются в чужой `QVector<KritaDab>` (его ведёт `CanvasHostWidget`), итог — в
 * `PaintStrokeResult`. Поэтому очередь штрихов не владеет ни холстом, ни движком.
 *
 * ВНИМАНИЕ: объект создаётся в куче (`new`) и передаётся в `StrokeQueue::startStroke()`;
 * владельцем становится `KisStroke` и удаляет его сам. Стековый объект здесь — двойное удаление.
 */
class PaintStrokeStrategy : public KisStrokeStrategy {
public:
    PaintStrokeStrategy(StrokeStepper* stepper, QVector<KritaDab>* dabs, PaintStrokeResult* result,
                        const QPointF& pressPos, qreal timeMs, qreal pressure = 1.0,
                        const QString& name = QStringLiteral("Штрих кисти"));

    KisStrokeJobStrategy* createInitStrategy() override;
    KisStrokeJobStrategy* createDabStrategy() override;
    KisStrokeJobStrategy* createFinishStrategy() override;
    KisStrokeJobStrategy* createCancelStrategy() override;

    KisStrokeJobData* createInitData() override;
    KisStrokeJobData* createFinishData() override;
    KisStrokeJobData* createCancelData() override;

    /** Данные одного события пера — владелец штриха отдаёт их в StrokeQueue::addJob(). */
    PaintStrokeJobData* createDabData(const QPointF& pos, qreal timeMs, qreal pressure = 1.0) const;

    /** Выполнение джоба: сюда приходит очередь (через PaintStrokeJobStrategy::run()). */
    void runJob(PaintStrokeJobData* data);

private:
    StrokeStepper* m_stepper;
    QVector<KritaDab>* m_dabs;
    PaintStrokeResult* m_result;
    QPointF m_pressPos;
    qreal m_timeMs;
    qreal m_pressure;

    int m_firstDabIndex = 0;
};

}  // namespace vt
