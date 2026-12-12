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
