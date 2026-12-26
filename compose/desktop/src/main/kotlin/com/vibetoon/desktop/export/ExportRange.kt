package com.vibetoon.desktop.export

/**
 * Диапазон кадров для экспорта (sprint 24).
 *
 * Раньше экспорт всегда брал весь ролик: «отдать только кусок» было нельзя, хотя таймлайн
 * уже умеет `Loop In/Out` для воспроизведения. Диапазон описывается индексами (включительно)
 * и **всегда** зажимается по реальным границам таймлайна: диалог может показать любые числа,
 * но на выходе получится корректный непустой отрезок, а не пустой файл.
 */
internal data class ExportFrameRange(val from: Int, val to: Int) {

    /** Сколько кадров попадёт в файл (минимум 1 после [clampedTo]). */
    val count: Int get() = to - from + 1

    /** Индексы кадров по порядку. */
    fun indices(): IntRange = from..to

    /** Зажимает диапазон по `0 until frameCount`, сохраняя порядок границ. */
    fun clampedTo(frameCount: Int): ExportFrameRange {
        val last = (frameCount - 1).coerceAtLeast(0)
        val a = from.coerceIn(0, last)
        val b = to.coerceIn(0, last)
        return if (a <= b) ExportFrameRange(a, b) else ExportFrameRange(b, a)
    }

    /** Сдвиг диапазона стрелками в диалоге: граница не выходит за `0 until frameCount`. */
    fun withFrom(index: Int, frameCount: Int): ExportFrameRange =
        ExportFrameRange(index.coerceIn(0, to.coerceAtLeast(0)), to).clampedTo(frameCount)

    fun withTo(index: Int, frameCount: Int): ExportFrameRange =
        ExportFrameRange(from, index.coerceAtLeast(from)).clampedTo(frameCount)

    /** Подпись для диалога и журнала: «кадры 3–28 (26 из 31)». */
    fun summary(frameCount: Int): String {
        val clamped = clampedTo(frameCount)
        return "кадры ${clamped.from + 1}–${clamped.to + 1} (${clamped.count} из $frameCount)"
    }

    val isFull: Boolean get() = from <= 0

    companion object {
        /** Весь ролик: `0 until frameCount`. */
        fun full(frameCount: Int): ExportFrameRange = ExportFrameRange(0, (frameCount - 1).coerceAtLeast(0))

        /**
         * Диапазон для запроса: если пользователь ничего не выбрал (null) — весь ролик,
         * иначе — зажатый по таймлайну. Одна точка правды и для UI, и для экспорта.
         */
        fun resolve(requested: ExportFrameRange?, frameCount: Int): ExportFrameRange =
            (requested ?: full(frameCount)).clampedTo(frameCount)
    }
}
