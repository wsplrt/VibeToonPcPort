#include "PaintStrokeStrategy.h"

namespace vt {

PaintStrokeJobData::PaintStrokeJobData(Type type, const QPointF& pos, qreal timeMs, qreal pressure,
                                       Sequentiality sequentiality)
    : KisStrokeJobData(sequentiality, NORMAL)
    , m_type(type)
    , m_pos(pos)
    , m_timeMs(timeMs)
    , m_pressure(pressure) {
}

KisStrokeJobData* PaintStrokeJobData::createLodClone(int levelOfDetail) {
    Q_UNUSED(levelOfDetail)
    return nullptr;
}

PaintStrokeJobStrategy::PaintStrokeJobStrategy(PaintStrokeStrategy* owner, const QString& debugId)
    : m_owner(owner)
    , m_debugId(debugId) {
}

void PaintStrokeJobStrategy::run(KisStrokeJobData* data) {
    auto* paintData = dynamic_cast<PaintStrokeJobData*>(data);
    if (!m_owner || !paintData) return;
    m_owner->runJob(paintData);
}

QString PaintStrokeJobStrategy::debugId() const {
    return m_debugId;
}

PaintStrokeStrategy::PaintStrokeStrategy(StrokeStepper* stepper, QVector<KritaDab>* dabs, PaintStrokeResult* result,
                                         const QPointF& pressPos, qreal timeMs, qreal pressure, const QString& name)
    // kundo2_noi18n(), а не kundo2_i18n(): имя штриха уже наше, локализовано здесь, а каталогов
    // переводов KDE у нас нет. Формат строки тот же, что у undo-истории Krita.
    : KisStrokeStrategy(QLatin1String("PaintStroke"), kundo2_noi18n(name))
    , m_stepper(stepper)
    , m_dabs(dabs)
    , m_result(result)
    , m_pressPos(pressPos)
    , m_timeMs(timeMs)
    , m_pressure(pressure) {
    if (m_result) m_result->reset();
}

KisStrokeJobStrategy* PaintStrokeStrategy::createInitStrategy() {
    return new PaintStrokeJobStrategy(this, QStringLiteral("init"));
}

KisStrokeJobStrategy* PaintStrokeStrategy::createDabStrategy() {
    return new PaintStrokeJobStrategy(this, QStringLiteral("dab"));
}

KisStrokeJobStrategy* PaintStrokeStrategy::createFinishStrategy() {
    return new PaintStrokeJobStrategy(this, QStringLiteral("finish"));
}

KisStrokeJobStrategy* PaintStrokeStrategy::createCancelStrategy() {
    return new PaintStrokeJobStrategy(this, QStringLiteral("cancel"));
}

KisStrokeJobData* PaintStrokeStrategy::createInitData() {
    return new PaintStrokeJobData(PaintStrokeJobData::InitJob, m_pressPos, m_timeMs, m_pressure);
}

KisStrokeJobData* PaintStrokeStrategy::createFinishData() {
    return new PaintStrokeJobData(PaintStrokeJobData::FinishJob);
}

KisStrokeJobData* PaintStrokeStrategy::createCancelData() {
    return new PaintStrokeJobData(PaintStrokeJobData::CancelJob);
}

PaintStrokeJobData* PaintStrokeStrategy::createDabData(const QPointF& pos, qreal timeMs, qreal pressure) const {
    return new PaintStrokeJobData(PaintStrokeJobData::DabJob, pos, timeMs, pressure);
}

void PaintStrokeStrategy::runJob(PaintStrokeJobData* data) {
    if (!data || !m_stepper || !m_dabs) return;

    switch (data->type()) {
        case PaintStrokeJobData::InitJob:
            // Первый оттиск в точке касания — как в paintop'е Krita.
            m_firstDabIndex = int(m_dabs->size());
            *m_dabs += m_stepper->begin(data->pos(), data->timeMs(), data->pressure());
            break;
        case PaintStrokeJobData::DabJob:
            *m_dabs += m_stepper->stepTo(data->pos(), data->timeMs(), data->pressure());
            if (m_result) ++m_result->dabCount;
            break;
        case PaintStrokeJobData::FinishJob:
            if (m_result) m_result->finished = true;
            break;
        case PaintStrokeJobData::CancelJob: {
            // Откат штриха: снимаем только те оттиски, которые поставил он сам.
            const int cancelled = int(m_dabs->size()) - m_firstDabIndex;
            if (cancelled > 0) m_dabs->resize(m_firstDabIndex);
            if (m_result) m_result->cancelledDabs = qMax(0, cancelled);
            break;
        }
    }
}

}  // namespace vt
