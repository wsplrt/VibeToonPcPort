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

    /**
     * Причина полного кадра из блока `полных-причин=force:N/новый:M/кадр:K/область:L`.
     *
     * `force` — кадра не было вовсе, `новый` — сменился холст, `кадр` — структура сцены
     * (markFrame), `область` — грязная область накрыла весь холст. Разложение по причинам
     * нужно, чтобы скачок «полных=» объяснялся по журналу, а не угадывался.
     */
    fun fullRedrawCause(text: String, cause: String): Long? {
        if (cause.isEmpty()) return null
        val marker = FULL_REDRAW_CAUSES
        val start = text.indexOf(marker)
        if (start < 0) return null
        val end = text.indexOf(' ', start + marker.length).let { if (it < 0) text.length else it }
        for (part in text.substring(start + marker.length, end).split('/')) {
            val separator = part.indexOf(':')
            if (separator <= 0) continue
            if (part.substring(0, separator).trim() != cause) continue
            return part.substring(separator + 1).trim().toLongOrNull()
        }
        return null
    }

    /** Префикс блока причин полного кадра в строке `frameStats`. */
    const val FULL_REDRAW_CAUSES = "полных-причин="

    /** Признак «регион перерисован полностью» в строке диагностики. */
    fun fullRedraw(text: String): Boolean = text.contains("(полностью)")
}
