#pragma once

#include <QHash>
#include <QObject>
#include <QString>
#include <QStringList>

#include <functional>

/**
 * Реестр именованных команд (Блок 1 каркаса Qt-порта).
 *
 * Паттерн тот же, что в текущем Kotlin-редакторе (Godot `InputMap` / ImGui command
 * routing): действие — это имя, а не разбросанный `if (key == ...)`. Команда умеет
 * «не теряться», если адресат ещё не готов: такие вызовы складываются в очередь и
 * выполняются, когда адресат появился. Ровно этой логики не хватало в старом UI —
 * оттуда и бралось «undo: превью ещё не создано».
 */
class CommandBus : public QObject {
    Q_OBJECT

public:
    explicit CommandBus(QObject* parent = nullptr);

    /** Зарегистрировать обработчик команды (например, "undo"). */
    void registerHandler(const QString& name, std::function<bool()> handler);

    /** Есть ли адресат (обработчик) для команды. */
    bool isReady(const QString& name) const;

    /**
     * Выполнить команду. Если обработчика ещё нет, команда ставится в очередь и
     * возвращается false (это не ошибка — это отложенное выполнение).
     */
    bool trigger(const QString& name);

    /** Выполнить всё отложенное, что уже имеет адресата. Возвращает число выполненных. */
    int flushDeferred();

    /** Сколько команд ждёт адресата. */
    int deferredCount() const { return m_deferred.size(); }

    /** Очередь отложенных команд — только для диагностики/тестов. */
    QStringList deferredCommands() const { return m_deferred; }

signals:
    /** Команда не выполнена и отложена (UI может показать «ждём документ»). */
    void commandDeferred(const QString& name);

    /** Отложенная команда выполнена после готовности адресата. */
    void deferredCommandRan(const QString& name);

private:
    static constexpr int kDeferredLimit = 8;

    QHash<QString, std::function<bool()>> m_handlers;
    QStringList m_deferred;
};
