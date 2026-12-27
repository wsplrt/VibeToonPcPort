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

    /**
     * Спринт 30: к записи правки может прилагаться снимок пикселей активного слоя.
     *
     * Ключи без пикселей — это `Ctrl+Z`, который «не отменяет картинку». Поэтому запись несёт
     * пару «до/после», и отмена возвращает обе части: параметры (байты) и слой (`LayerPixels`).
     */
    private data class Entry(
        val label: String,
        val before: ByteArray,
        val after: ByteArray,
        var pixelsBefore: LayerDeform.LayerPixelSnapshot? = null,
        var pixelsAfter: LayerDeform.LayerPixelSnapshot? = null,
    ) {
        val isNoop: Boolean get() = before.contentEquals(after) && pixelsBefore == null && pixelsAfter == null
    }

    private val undoStack = ArrayDeque<Entry>()
    private val redoStack = ArrayDeque<Entry>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    val undoDepth: Int get() = undoStack.size
    val redoDepth: Int get() = redoStack.size
    val lastLabel: String? get() = undoStack.lastOrNull()?.label

    /**
     * Снимок слоя, который нужно вернуть после последнего [undo]/[redo].
     *
     * `null` — правка была без пиксельной части (например, только ключ трансформации до sprint 30).
     */
    var pendingPixels: LayerDeform.LayerPixelSnapshot? = null
        private set

    /** Есть ли у последней записи пиксельная часть (нужно ли гонять слой на откате). */
    val lastEntryHasPixels: Boolean get() = undoStack.lastOrNull()?.let {
        it.pixelsBefore != null || it.pixelsAfter != null
    } ?: false

    /**
     * Регистрирует правку. Пустые (состояние не изменилось) не записываются: иначе `Ctrl+Z`
     * «не делает ничего» и пользователь считает историю сломанной.
     *
     * @return true, если правка попала в историю
     */
    fun push(label: String, before: ByteArray, after: ByteArray): Boolean {
        val entry = Entry(label, before.copyOf(), after.copyOf())
        if (entry.isNoop) return false
        pendingPixels = null
        undoStack.addLast(entry)
        while (undoStack.size > limit) undoStack.removeFirst()
        // Новая правка делает «вперёд» недостоверным.
        redoStack.clear()
        return true
    }

    /** Регистрирует правку по состояниям правок (удобно вызывать из UI). */
    fun push(label: String, before: EditPayloads, after: EditPayloads): Boolean =
        push(label, EditPayloadsCodec.encode(before), EditPayloadsCodec.encode(after))

    /**
     * Приложить к последней записи снимок пикселей слоя.
     *
     * Запекание идёт на рабочем потоке, поэтому ключ попадает в историю раньше картинки: запись
     * сначала создаётся без пикселей, а этот вызов «доклеивает» снимок. Если за это время успела
     * появиться новая правка, снимок относится к другой записи — и тогда он не применяется.
     */
    fun attachPixels(
        before: LayerDeform.LayerPixelSnapshot?,
        after: LayerDeform.LayerPixelSnapshot?,
        label: String? = null,
    ): Boolean {
        val entry = undoStack.lastOrNull() ?: return false
        if (label != null && entry.label != label) return false
        if (before != null) entry.pixelsBefore = before
        if (after != null) entry.pixelsAfter = after
        return true
    }

    /** Состояние «до» последней правки; `null` — отменять нечего. */
    fun undo(): ByteArray? {
        val entry = undoStack.removeLastOrNull() ?: return null
        redoStack.addLast(entry)
        pendingPixels = entry.pixelsBefore
        return entry.before.copyOf()
    }

    /** Состояние «после» последней отменённой правки; `null` — повторять нечего. */
    fun redo(): ByteArray? {
        val entry = redoStack.removeLastOrNull() ?: return null
        undoStack.addLast(entry)
        pendingPixels = entry.pixelsAfter
        return entry.after.copyOf()
    }

    /** Восстановление состояния из байтов (или `null`, если байты не наши). */
    fun restore(bytes: ByteArray): EditPayloads? = runCatching { EditPayloadsCodec.decode(bytes) }.getOrNull()

    fun clear() {
        undoStack.clear()
        redoStack.clear()
        pendingPixels = null
    }

    companion object {
        /** Глубина истории: одна правка сетки 9×9 — меньше 700 байт, память не проблема. */
        const val DEFAULT_LIMIT = 128
    }
}
