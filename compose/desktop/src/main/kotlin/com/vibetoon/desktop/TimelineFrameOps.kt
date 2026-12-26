package com.vibetoon.desktop

/**
 * Быстрые операции с кадрами таймлайна (sprint 23).
 *
 * Операции двух разных природ:
 *  - **правки структуры** ([DUPLICATE], [INSERT_EMPTY], [CLEAR_LAYER]) пишут снимок в историю
 *    таймлайна, поэтому `Ctrl+Z` возвращает и структуру, и пиксели кадра;
 *  - **навигация** ([NEXT_KEY], [PREV_KEY]) ничего не меняет, поэтому в историю не попадает
 *    и не перезагружает текстуры слоёв — только перерисовывает кальку.
 *
 * Здесь же — чистая политика ключевых кадров: по каким кадрам идёт переход. Она не знает ни
 * про Compose, ни про GPU, поэтому проверяется unit-тестом [TimelineFrameOpsTest].
 */
internal enum class TimelineFrameOp(val label: String, val structural: Boolean) {
    DUPLICATE("Дублировать кадр", true),
    INSERT_EMPTY("Вставить пустой кадр", true),
    CLEAR_LAYER("Очистить слой кадра", true),
    NEXT_KEY("Следующий ключевой кадр", false),
    PREV_KEY("Предыдущий ключевой кадр", false),
}

internal object TimelineFrameOps {

    /**
     * Индексы ключевых кадров дорожки.
     *
     * Ключевой кадр — тот, где начинается cel слоя (рисунок), плюс кадр 0: таймлайн всегда
     * стартует с ключа, даже если слой начинается позже. Дубликаты и выход за длину
     * отбрасываются, порядок — по возрастанию.
     */
    fun keyframeIndices(celStarts: Collection<Int>, frameCount: Int, includeFirst: Boolean = true): List<Int> {
        if (frameCount <= 0) return emptyList()
        val out = sortedSetOf<Int>()
        if (includeFirst) out.add(0)
        for (start in celStarts) {
            if (start in 0 until frameCount) out.add(start)
        }
        return out.toList()
    }

    /**
     * Ближайший ключевой кадр в направлении [direction] (+1 вперёд, −1 назад).
     *
     * @param wrap по достижении края переходить к противоположному ключу (как Play по кругу);
     *   без него возвращается null — «дальше ключей нет», и навигация просто ничего не делает.
     * @return индекс кадра или null, если переходить некуда
     */
    fun nextKey(frames: List<Int>, from: Int, direction: Int, wrap: Boolean = false): Int? {
        if (frames.isEmpty()) return null
        val sorted = frames.distinct().sorted()
        if (direction > 0) {
            sorted.firstOrNull { it > from }?.let { return it }
            return if (wrap) sorted.firstOrNull { it != from } else null
        }
        if (direction < 0) {
            sorted.lastOrNull { it < from }?.let { return it }
            return if (wrap) sorted.lastOrNull { it != from } else null
        }
        return null
    }

    /**
     * Совместима ли операция с текущим состоянием таймлайна.
     *
     * @param frameCount сколько кадров уже есть
     * @param hasSelection выбран ли слой (для [CLEAR_LAYER] и cel-операций)
     * @param celHasArt есть ли что очищать в активном cel'е выбранного слоя
     */
    fun canRun(op: TimelineFrameOp, frameCount: Int, hasSelection: Boolean, celHasArt: Boolean): Boolean =
        when (op) {
            TimelineFrameOp.DUPLICATE, TimelineFrameOp.INSERT_EMPTY ->
                frameCount in 1 until EditableSessionModel.MAX_FRAMES
            TimelineFrameOp.CLEAR_LAYER -> hasSelection && celHasArt
            TimelineFrameOp.NEXT_KEY, TimelineFrameOp.PREV_KEY -> frameCount > 1
        }
}
