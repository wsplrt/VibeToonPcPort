#include "CommandBus.h"

CommandBus::CommandBus(QObject* parent) : QObject(parent) {}

void CommandBus::registerHandler(const QString& name, std::function<bool()> handler) {
    if (name.isEmpty() || !handler) return;
    m_handlers.insert(name, std::move(handler));
}

bool CommandBus::isReady(const QString& name) const {
    return m_handlers.contains(name);
}

bool CommandBus::trigger(const QString& name) {
    const auto it = m_handlers.constFind(name);
    if (it != m_handlers.constEnd() && it.value()) {
        return it.value()();
    }
    // Адресата нет (документ/холст ещё не создан): команда не теряется.
    if (!m_deferred.contains(name) && m_deferred.size() < kDeferredLimit) {
        m_deferred.append(name);
    }
    emit commandDeferred(name);
    return false;
}

int CommandBus::flushDeferred() {
    int ran = 0;
    QStringList stillWaiting;
    for (const QString& name : m_deferred) {
        const auto it = m_handlers.constFind(name);
        if (it != m_handlers.constEnd() && it.value()) {
            it.value()();
            emit deferredCommandRan(name);
            ++ran;
        } else {
            stillWaiting.append(name);
        }
    }
    m_deferred = stillWaiting;
    return ran;
}
