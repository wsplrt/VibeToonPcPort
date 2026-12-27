package com.vibetoon.desktop

/**
 * История правок выделения/трансформации/сетки (sprint 27).
 *
 * **Почему байты, а не объекты.** Требование приёмки — byte-for-byte `Undo`/`Redo`: после
 * «Отменить» состояние обязано стать ровно таким, каким было (вплоть до последнего бита
 * `Float`), иначе повторное «Повторить» даёт чуть другие числа и цепочка ключей «плывёт».
 * Поэтому команда хранит две сериализованные копии состояния ([EditPayloadsCodec]) и
 * возвращает именно байты; сравнение в тестах — побайтовое.
 *
 * История независима от нативной истории штрихов: рисунок отменяет `StrokePatchHistory`
 * (пиксельные патчи), а параметры ключей отменяются здесь. Обе стопки ведёт UI, порядок
 * команд общий — пользователь видит один `Ctrl+Z`.
 */
internal class EditHistory(private val limit: Int = DEFAULT_LIMIT) {

    private data class Entry(val label: String, val before: ByteArray, val after: ByteArray) {
        val isNoop: Boolean get() = before.contentEquals(after)
    }

    private val undoStack = ArrayDeque<Entry>()
    private val redoStack = ArrayDeque<Entry>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    val undoDepth: Int get() = undoStack.size
    val redoDepth: Int get() = redoStack.size
    val lastLabel: String? get() = undoStack.lastOrNull()?.label

    /**
     * Регистрирует правку. Пустые (состояние не изменилось) не записываются: иначе `Ctrl+Z`
     * «не делает ничего» и пользователь считает историю сломанной.
     *
     * @return true, если правка попала в историю
     */
    fun push(label: String, before: ByteArray, after: ByteArray): Boolean {
        val entry = Entry(label, before.copyOf(), after.copyOf())
        if (entry.isNoop) return false
        undoStack.addLast(entry)
        while (undoStack.size > limit) undoStack.removeFirst()
        // Новая правка делает «вперёд» недостоверным.
        redoStack.clear()
        return true
    }

    /** Регистрирует правку по состояниям правок (удобно вызывать из UI). */
    fun push(label: String, before: EditPayloads, after: EditPayloads): Boolean =
        push(label, EditPayloadsCodec.encode(before), EditPayloadsCodec.encode(after))

    /** Состояние «до» последней правки; `null` — отменять нечего. */
    fun undo(): ByteArray? {
        val entry = undoStack.removeLastOrNull() ?: return null
        redoStack.addLast(entry)
        return entry.before.copyOf()
    }

    /** Состояние «после» последней отменённой правки; `null` — повторять нечего. */
    fun redo(): ByteArray? {
        val entry = redoStack.removeLastOrNull() ?: return null
        undoStack.addLast(entry)
        return entry.after.copyOf()
    }

    /** Восстановление состояния из байтов (или `null`, если байты не наши). */
    fun restore(bytes: ByteArray): EditPayloads? = runCatching { EditPayloadsCodec.decode(bytes) }.getOrNull()

    fun clear() {
        undoStack.clear()
        redoStack.clear()
    }

    companion object {
        /** Глубина истории: одна правка сетки 9×9 — меньше 700 байт, память не проблема. */
        const val DEFAULT_LIMIT = 128
    }
}
