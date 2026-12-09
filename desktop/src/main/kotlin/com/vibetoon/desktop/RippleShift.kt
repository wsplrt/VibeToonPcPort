package com.vibetoon.desktop

/**
 * Автоподтяжка (ripple shift) одной дорожки таймлайна.
 *
 * Когда длительность группы рисунков (cel) меняется, следующие рисунки этой же дорожки
 * подтягиваются к ней: освободившееся место закрывается без разрывов, а выросшая группа
 * раздвигает дорожку вправо. Существующие «пустые» промежутки при этом только сокращаются
 * на сдвиг, а не схлопываются целиком, чтобы автоподтяжка не перетасовывала чужую раскладку.
 *
 * План считается чистой функцией: модель применяет его одной записью Undo, а тесты проверяют
 * саму математику без пиксельных буферов.
 */
internal object RippleShift {
    /** Переезд одного рисунка: [from] — старое начало, [to] — новое, [length] — длительность. */
    data class Move(val from: Int, val to: Int, val length: Int)

    data class Plan(
        val targetStart: Int,
        val oldLength: Int,
        val newLength: Int,
        val moves: List<Move>,
        /** Сколько кадров нужно добавить в конец, чтобы выросшая группа никого не срезала. */
        val framesToAppend: Int,
        /** Сколько пустых кадров в хвосте можно подрезать после укорочения. */
        val framesToTrim: Int,
        /** Последний занятый кадр дорожки после операции (исключающая граница). */
        val lastCelEnd: Int,
    ) {
        val delta: Int get() = newLength - oldLength
        val changed: Boolean get() = delta != 0 || moves.isNotEmpty()
    }

    /**
     * План изменения длительности рисунка, начинающегося в [targetStart].
     * [spans] — рисунки одной дорожки (порядок не важен), [frameCount] — текущая длина таймлайна.
     * Возвращает null, если рисунка нет или длительность не меняется.
     */
    fun plan(spans: List<CelSpan>, targetStart: Int, requestedLength: Int, frameCount: Int): Plan? {
        if (frameCount <= 0) return null
        val sorted = spans.sortedBy { it.start }
        val target = sorted.firstOrNull { it.start == targetStart } ?: return null
        val newLength = requestedLength.coerceIn(1, EditableSessionModel.MAX_FRAMES)
        val delta = newLength - target.length

        var previousEnd = targetStart + newLength
        var lastEnd = previousEnd
        val moves = ArrayList<Move>(sorted.size)
        for (span in sorted) {
            if (span.start <= targetStart) continue
            // Сосед едет на сдвиг, но не может уехать левее конца предыдущего рисунка:
            // разрыв сокращается ровно на сдвиг, а не исчезает целиком.
            val to = maxOf(span.start + delta, previousEnd).coerceAtLeast(0)
            if (to != span.start) moves.add(Move(span.start, to, span.length))
            previousEnd = to + span.length
            lastEnd = maxOf(lastEnd, previousEnd)
        }
        if (delta == 0 && moves.isEmpty()) return null

        val framesToAppend = (lastEnd - frameCount).coerceAtLeast(0)
        // Укорочение освобождает хвост; сколько именно кадров можно снять, решает модель
        // (она видит остальные дорожки и не срезает чужое содержимое).
        val framesToTrim = if (delta < 0) (frameCount - lastEnd).coerceAtLeast(0) else 0
        return Plan(
            targetStart = targetStart,
            oldLength = target.length,
            newLength = newLength,
            moves = moves,
            framesToAppend = framesToAppend,
            framesToTrim = framesToTrim,
            lastCelEnd = lastEnd,
        )
    }

    /** Порядок применения переездов: вправо — от дальнего к ближнему, влево — наоборот. */
    fun orderedMoves(plan: Plan): List<Move> =
        if (plan.delta >= 0) plan.moves.sortedByDescending { it.from } else plan.moves.sortedBy { it.from }
}

/** Псевдоним для читаемости: план работает со спанами, объявленными в модели. */
internal typealias CelSpan = EditableSessionModel.CelSpan
