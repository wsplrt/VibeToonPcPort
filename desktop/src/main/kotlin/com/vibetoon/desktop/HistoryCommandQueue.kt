package com.vibetoon.desktop

/**
 * Очередь нажатий `Ctrl+Z` / `Ctrl+Y`, пришедших, пока предыдущая отмена ещё применяется.
 *
 * Паттерн взят из систем ввода игровых движков (Godot `InputMap` + очередь действий,
 * ImGui command routing): команда не теряется из-за занятого обработчика, а встаёт в
 * очередь и выполняется в порядке нажатия. Раньше нажатие во время идущей операции
 * истории просто отбрасывалось — на большом холсте одна отмена занимает секунды, и
 * серия `Ctrl+Z` выглядела как «Ctrl+Z не работает».
 *
 * Класс намеренно не знает ни про AWT, ни про сессию: его поведение целиком проверяется
 * unit-тестами (порядок, предел, повторная постановка после разбора).
 */
internal class HistoryCommandQueue(private val limit: Int = DEFAULT_LIMIT) {
    private val queue = ArrayDeque<Command>()

    /** Одна отложенная команда: [redo] = true — `Ctrl+Y`, иначе обычная отмена. */
    data class Command(val redo: Boolean)

    val size: Int get() = queue.size

    val isEmpty: Boolean get() = queue.isEmpty()

    /**
     * Ставит нажатие в очередь. Возвращает `false`, если очередь переполнена: держать
     * больше [limit] нажатий бессмысленно — пользователь уже не помнит, сколько раз жал.
     */
    fun push(redo: Boolean): Boolean {
        if (queue.size >= limit) return false
        queue.addLast(Command(redo))
        return true
    }

    /** Снимает следующую команду или `null`, если нажатий не было. */
    fun poll(): Command? = queue.removeFirstOrNull()

    /** Сбрасывает очередь (закрытие превью, потеря документа, безопасный режим). */
    fun clear() {
        queue.clear()
    }

    companion object {
        /** Больше 32 нажатий подряд не имеет смысла: история всё равно короче. */
        const val DEFAULT_LIMIT = 32
    }
}
