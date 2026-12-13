package com.vibetoon.desktop

/**
 * Очередь команд, нажатых до готовности превью (JNI ещё грузится, окно редактора не создано,
 * документ открывается).
 *
 * Раньше такие нажатия заканчивались сообщением «undo: превью ещё не создано» и просто
 * терялись: пользователь жал `Ctrl+Z` сразу после открытия проекта и не получал ни отмены,
 * ни внятного объяснения. Паттерн взят из движковых систем ввода (Godot `InputMap` →
 * очередь действий, ImGui command routing): команда запоминается и выполняется, как только
 * появляется адресат, а не отбрасывается из-за гонки жизненного цикла окна и модели.
 *
 * Класс не знает ни про AWT, ни про Compose — поведение целиком покрыто unit-тестами.
 */
/**
 * Сколько ждать готовности истории, прежде чем честно сказать в лог, что отложенная
 * команда не выполнена. Большой PSD открывается секундами, поэтому запас солидный;
 * бесконечно держать очередь нельзя — иначе `Ctrl+Z` «повиснет» навсегда.
 */
internal const val DEFERRED_HISTORY_TIMEOUT_MS = 20_000

internal class DeferredActionQueue(private val limit: Int = DEFAULT_LIMIT) {
    private val queue = ArrayDeque<ActionId>()

    val size: Int get() = queue.size

    val isEmpty: Boolean get() = queue.isEmpty()

    /** Ставит команду в очередь. `false` — очередь переполнена (больше [limit] не держим). */
    fun push(action: ActionId): Boolean {
        if (queue.size >= limit) return false
        queue.addLast(action)
        return true
    }

    /** Следующая команда или `null`, если ничего не отложено. */
    fun poll(): ActionId? = queue.removeFirstOrNull()

    /** Сброс: команды относятся к конкретному превью и не должны переезжать в следующее. */
    fun clear() {
        queue.clear()
    }

    companion object {
        /**
         * Отложенных нажатий больше десятка не бывает: это гонка старта, а не рабочий сценарий.
         * Ограничение нужно, чтобы очередь не росла от «залипшей» клавиши.
         */
        const val DEFAULT_LIMIT = 8
    }
}

/**
 * «Отмена/повтор сейчас или как только будет можно».
 *
 * Объединяет две части, которые раньше были размазаны по главному окну: попытку выполнить
 * команду немедленно и очередь для тех команд, которым адресат ещё не готов (нет превью,
 * грузится документ, штрих в полёте). Итог попытки возвращается явно, поэтому вызывающему
 * не нужно угадывать по логу, что произошло.
 *
 * Паттерн — Krita `KisUndoStore`/`KisInputManager`: команда либо выполняется, либо встаёт
 * в очередь до готовности получателя, но **никогда не отбрасывается молча**.
 *
 * В `run` передаётся функция выполнения: она возвращает `false`, если прямо сейчас
 * выполнить нельзя (нет документа, идёт штрих, занята история).
 */
internal class DeferredHistoryDispatch(private val queue: DeferredActionQueue = DeferredActionQueue()) {
    enum class Outcome { EXECUTED, DEFERRED, DROPPED }

    /** Сколько команд ждёт в очереди. */
    val pending: Int get() = queue.size

    val isEmpty: Boolean get() = queue.isEmpty

    /** Пытается выполнить команду сразу; иначе ставит её в очередь. */
    fun submit(action: ActionId, run: (ActionId) -> Boolean): Outcome {
        if (run(action)) return Outcome.EXECUTED
        return if (queue.push(action)) Outcome.DEFERRED else Outcome.DROPPED
    }

    /**
     * Разбирает очередь по порядку. Останавливается на первой команде, которую выполнить
     * нельзя, и оставляет её (и все следующие) в очереди — порядок отмен не нарушается.
     *
     * @return сколько команд выполнено.
     */
    fun drain(run: (ActionId) -> Boolean): Int {
        var applied = 0
        while (true) {
            val action = queue.poll() ?: break
            if (!run(action)) {
                queue.push(action)
                break
            }
            applied++
        }
        return applied
    }

    /** Сброс: команды относятся к конкретному документу и не должны переезжать в следующий. */
    fun clear() = queue.clear()
}
