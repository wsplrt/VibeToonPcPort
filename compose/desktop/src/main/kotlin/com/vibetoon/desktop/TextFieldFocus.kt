package com.vibetoon.desktop

/**
 * Учёт полей, в которых сейчас идёт ввод, по их идентификаторам.
 *
 * Зачем не один флаг. Приложение получает сигнал о фокусе из нескольких независимых мест
 * (док инструментов, поля диалога нового проекта), а порядок событий фокуса не гарантирован:
 * поле, теряющее фокус, может сообщить об этом **после** того, как новое поле сообщило о его
 * получении. С одним булевым флагом это давало `textEditing = false` при активном вводе, и
 * буквенные хоткеи (`B`, `M`, `E`, `H`, `I`) срабатывали вместо набора текста — «буквы
 * включают кисть в имени проекта».
 *
 * Здесь хранится множество идентификаторов: потеря фокуса одним полем не гасит ввод в другом,
 * а повторный `true` от того же поля ничего не ломает.
 */
internal class TextFieldFocusTracker {
    private val focused = HashSet<String>(4)

    /** true — сейчас есть хотя бы одно поле с фокусом ввода. */
    var editing: Boolean = false
        private set

    /** Сколько полей держат фокус (для лога: видно, что «залипло», если больше одного). */
    val focusedCount: Int get() = focused.size

    /** Обновляет состояние поля. Возвращает true, если агрегат «идёт ввод» изменился. */
    fun set(id: String, focused: Boolean): Boolean {
        if (id.isEmpty()) return false
        val before = editing
        if (focused) this.focused.add(id) else this.focused.remove(id)
        editing = this.focused.isNotEmpty()
        return editing != before
    }

    /**
     * Сбрасывает всё: окно потеряло фокус, диалог закрылся. Возвращает true, если ввод
     * действительно считался активным (то есть сброс что-то изменил).
     */
    fun clear(): Boolean {
        val before = editing
        focused.clear()
        editing = false
        return before
    }

    /**
     * Сбрасывает только поля с заданным префиксом — например `np.`, когда окно нового проекта
     * закрыли, не дождавшись события о потере фокуса. Закрытие окна не всегда присылает
     * `onFocusChanged(false)`, и без этого «залипший» ввод глушил бы хоткеи.
     */
    fun clearPrefix(prefix: String): Boolean {
        if (prefix.isEmpty()) return clear()
        val before = editing
        focused.removeAll { it.startsWith(prefix) }
        editing = focused.isNotEmpty()
        return editing != before
    }
}
