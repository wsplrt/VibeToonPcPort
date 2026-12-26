package com.vibetoon.desktop.export

/**
 * Задержки кадров GIF для произвольного FPS (sprint 24).
 *
 * **Первопричина бага sprint 23.** `FrameExporter` требовал, чтобы FPS нацело делил 100:
 * `require(100 % fps == 0)`. Это прямое следствие того, что задержка кадра в GIF измеряется
 * в сантисекундах, а писалось целочисленное `100 / fps`. Для 10/20/25/50 FPS выражение
 * точное, для 12/24/30/48/60 — нет, поэтому экспорт таких роликов **отказывал** целиком,
 * хотя GIF умеет квантовать задержку не хуже любого другого формата.
 *
 * **Что делаем вместо отказа.** Делим общую длительность ролика на сантисекунды и
 * раскладываем её по кадрам максимально ровно:
 *
 * ```
 * total = round(frameCount * 100 / fps)
 * delay[i] = floor((i + 1) * total / frameCount) − floor(i * total / frameCount)
 * ```
 *
 * Сумма задержек равна `total`, поэтому **средний** FPS ролика совпадает с заданным
 * (в пределах 0.5 сантисекунды на весь ролик), а остаток размазан по кадрам, а не свален
 * в конец: 30 FPS — это `3,3,4,3,3,4…` сантисекунды, а не `3,3,3,…,4`. Ни одна задержка
 * не меньше 1 сантисекунды (иначе кадр «схлопывается»), поэтому очень высокий FPS
 * ограничен сверху — это честное ограничение формата, а не запрет экспорта.
 */
internal object GifTiming {

    /** Максимальный FPS, который вообще имеет смысл в GIF (1 сантисекунда на кадр = 100 FPS). */
    const val MAX_USEFUL_FPS = 100

    /** Минимальная задержка кадра в GIF: 1 сантисекунда. */
    const val MIN_DELAY_CS = 1

    /** Делит ли FPS 100 нацело — то есть точна ли задержка без распределения остатка. */
    fun isExact(fps: Int): Boolean = fps > 0 && 100 % fps == 0

    /**
     * Задержки кадров в сантисекундах, суммарно дающие средний FPS ≈ [fps].
     *
     * @param frameCount число кадров ролика (1..)
     * @param fps целевой FPS (1..60 по ограничению экспорта, но функция шире)
     */
    fun delaysCs(frameCount: Int, fps: Int): IntArray {
        require(frameCount >= 1) { "frameCount must be >= 1" }
        require(fps >= 1) { "fps must be >= 1" }
        val exact = frameCount.toLong() * 100L
        // Общая длительность в сантисекундах. Берём не «просто округление», а лучший из двух
        // соседних вариантов: при коротком ролике целые сантисекунды не выражают FPS точно
        // (48 fps — это 2.08 cs), и ближайшая сумма даёт минимальную ошибку среднего.
        val low = (exact / fps).coerceAtLeast(1L)
        var total = listOf(low, low + 1L).minBy { candidate ->
            kotlin.math.abs(frameCount.toDouble() * 100.0 / candidate.toDouble() - fps)
        }
        // Кадр не может быть короче 1 сантисекунды: сумма обязана быть не меньше числа кадров.
        if (total < frameCount.toLong()) total = frameCount.toLong()
        val delays = IntArray(frameCount)
        var previous = 0L
        for (i in 0 until frameCount) {
            val edge = ((i + 1).toLong() * total) / frameCount
            delays[i] = (edge - previous).toInt().coerceAtLeast(MIN_DELAY_CS)
            previous = edge
        }
        return delays
    }

    /** Средний FPS, который реально получится у ролика с такими задержками. */
    fun averageFps(delaysCs: IntArray): Double {
        if (delaysCs.isEmpty()) return 0.0
        val total = delaysCs.sumOf { it.toLong() }
        if (total <= 0L) return 0.0
        return delaysCs.size.toDouble() * 100.0 / total.toDouble()
    }

    /** Отличается ли итоговый средний FPS от заданного больше чем на 0.05 — то есть нужна пометка. */
    fun isApproximate(frameCount: Int, fps: Int): Boolean =
        kotlin.math.abs(averageFps(delaysCs(frameCount, fps)) - fps) > 0.05

    /**
     * Пометка об аппроксимации для лога и диалога экспорта.
     *
     * `null` — задержка точная (10/20/25/50 FPS), пометка не нужна. Иначе — строка,
     * которую видно и в журнале, и в подсказке диалога: экспорт при этом **не блокируется**.
     */
    fun note(frameCount: Int, fps: Int): String? {
        if (frameCount < 1 || fps < 1) return null
        val delays = delaysCs(frameCount, fps)
        val average = averageFps(delays)
        if (isExact(fps) && kotlin.math.abs(average - fps) <= 0.05) return null
        val spread = delays.distinct().sorted().joinToString("/")
        return "GIF: $fps FPS ≈ $spread cs на кадр (средний %.2f fps) — задержка квантована".format(average)
    }
}
