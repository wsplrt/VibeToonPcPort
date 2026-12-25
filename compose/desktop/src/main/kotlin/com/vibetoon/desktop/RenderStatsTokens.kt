package com.vibetoon.desktop

/**
 * Разбор строки диагностики нативного хоста (`NativeSmoke.renderStats`).
 *
 * Строка — единственный канал, по которому счётчики кадра попадают в Kotlin: формат живёт в
 * `DesktopRenderHost::frameStats`, поэтому разбор вынесен в чистую функцию с тестами, чтобы
 * переименование токена падало в тесте, а не «молча» в смоуке.
 */
internal object RenderStatsTokens {
    /**
     * Число после токена `key=`. Пробелы и `+` перед цифрами допускаются.
     *
     * Возвращает `null`, если токена нет: «нет данных» и «ноль» — разные вещи.
     */
    fun long(text: String, key: String): Long? {
        if (key.isEmpty()) return null
        var from = 0
        while (true) {
            val at = text.indexOf(key, from)
            if (at < 0) return null
            var cursor = at + key.length
            if (cursor < text.length && text[cursor] != '=') {
                // Токен оказался частью другого слова (например, `калька` внутри `калька-вывод=`).
                from = at + key.length
                continue
            }
            cursor++ // '='
            while (cursor < text.length && (text[cursor] == ' ' || text[cursor] == '+')) cursor++
            var end = cursor
            while (end < text.length && text[end].isDigit()) end++
            if (end == cursor) return null
            return text.substring(cursor, end).toLongOrNull()
        }
    }

    /** Признак «регион перерисован полностью» в строке диагностики. */
    fun fullRedraw(text: String): Boolean = text.contains("(полностью)")
}
