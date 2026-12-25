package com.vibetoon.desktop

import java.util.concurrent.atomic.AtomicInteger

/**
 * Production-путь ввода штриха: EDT -> кольцевая очередь -> рабочий поток рендера.
 *
 * Раньше «жёсткое переполнение» очереди отменяло штрих: в логе появлялось
 * «очередь ввода переполнена... штрих отменяется», мазок обрывался на середине, а на холсте
 * оставалась «линия из точечек». Отмена была не нужна: быстрый зигзаг 20 000 точек надо не
 * выбрасывать, а **коалесировать** — очередь вытесняет промежуточные MOVE-сэмплы, сохраняя
 * начало и конец штриха и самую новую точку пера.
 *
 * Инварианты (проверяются тестом [StrokeInputPipelineTest]):
 * 1. [push] никогда не отменяет штрих: DOWN/UP/CANCEL доходят до воркера всегда;
 * 2. размер очереди ограничен ёмкостью — роста памяти нет;
 * 3. в полёте не больше [MAX_IN_FLIGHT_DRAINS] задач дренажа (1–2 «кадра» запаздывания);
 * 4. если коалесинга не хватило, вытесняется самый старый сэмпл, а не весь штрих.
 */
internal class StrokeInputPipeline(
    val queue: StrokeSampleQueue = StrokeSampleQueue(),
) {
    /** Сколько сэмплов принято очередью. */
    var accepted: Long = 0L
        private set

    /** Сколько сэмплов вытеснено коалесингом (диагностика, не потери штриха). */
    var coalesced: Long = 0L
        private set

    /** Сколько раз очередь была полна при постановке сэмпла. */
    var overflowEvents: Long = 0L
        private set

    /** Сколько сэмплов вытеснено принудительно (последний рубеж, в норме — ноль). */
    var forcedDrops: Long = 0L
        private set

    private val inFlight = AtomicInteger(0)

    /** Задач дренажа «в полёте»: столько кадров запаздывания допускает пайплайн. */
    val inFlightDrains: Int get() = inFlight.get()

    val backlog: Int get() = queue.size
    val isEmpty: Boolean get() = queue.isEmpty
    val isFull: Boolean get() = queue.isFull
    val capacity: Int get() = queue.capacityLimit

    /**
     * Кладёт сэмпл, никогда не отменяя штрих.
     *
     * @return true — сэмпл принят (возможно, после вытеснения промежуточных точек).
     */
    fun push(
        phase: PenPhase,
        x: Float,
        y: Float,
        pressure: Float,
        tiltX: Float = 0f,
        tiltY: Float = 0f,
        radius: Float = 0f,
    ): Boolean {
        if (queue.offer(phase, x, y, pressure, tiltX, tiltY, radius)) {
            accepted++
            return true
        }
        overflowEvents++
        // Backpressure: сначала вытесняем промежуточные MOVE (дорога мазка важнее
        // промежуточной плотности), и только потом думаем о принудительном вытеснении.
        val dropped = queue.coalesceMoves()
        coalesced += dropped
        if (queue.offer(phase, x, y, pressure, tiltX, tiltY, radius)) {
            accepted++
            return true
        }
        // Очередь состоит только из DOWN/UP/CANCEL — вытесняем самый старый сэмпл.
        forcedDrops += queue.dropOldest()
        val ok = queue.offer(phase, x, y, pressure, tiltX, tiltY, radius)
        if (ok) accepted++
        return ok
    }

    /** Воркер: забирает сэмпл (проводная фаза или -1). */
    fun poll(out: FloatArray): Int = queue.poll(out)

    /** Любая причина завершения штриха: очередь больше не нужна. */
    fun clear() {
        queue.clear()
    }

    /**
     * Пытается занять «слот дренажа». false — задача уже в полёте (или их предельное число):
     * новая не ставится, сэмплы продолжают копиться в очереди и уйдут следующей задачей.
     */
    fun tryAcquireDrain(limit: Int = MAX_IN_FLIGHT_DRAINS): Boolean {
        while (true) {
            val current = inFlight.get()
            if (current >= limit) return false
            if (inFlight.compareAndSet(current, current + 1)) return true
        }
    }

    /** Воркер: задача дренажа закончилась. */
    fun releaseDrain() {
        inFlight.updateAndGet { if (it > 0) it - 1 else 0 }
    }

    companion object {
        /**
         * Один дренаж в полёте = максимум один «кадр» запаздывания очереди. Второй слот
         * оставлен намеренно: пачка MOVE уходит одним нативным вызовом, и воркер успевает
         * ставить следующую задачу, пока предыдущая ещё не вернулась из рендера.
         */
        const val MAX_IN_FLIGHT_DRAINS = 2
    }
}
