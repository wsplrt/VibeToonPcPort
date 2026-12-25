package com.vibetoon.desktop

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Backpressure горячего пути штриха на **production-пайплайне** ([StrokeInputPipeline]),
 * а не на «модельной» очереди.
 *
 * Регрессия, которую этот тест закрывает: при быстром ведении кистью кольцевая очередь
 * переполнялась, и штрих **отменялся**. В логе это выглядело как «очередь ввода переполнена
 * … штрих отменяется», на холсте — как «линия из точечек», FPS падал со 166 до 0.2.
 * Теперь переполнение коалесирует промежуточные точки: путь мазка остаётся непрерывным,
 * штрих не отменяется, память не растёт.
 */
class StrokeInputPipelineTest {
    private val out = FloatArray(StrokeSampleQueue.WIDTH)

    @Test
    fun overflowCoalescesInsteadOfCancellingTheStroke() {
        val pipeline = StrokeInputPipeline(StrokeSampleQueue(capacity = 8))
        repeat(8) { index -> assertTrue(pipeline.push(PenPhase.MOVE, index.toFloat(), 0f, 1f)) }
        assertTrue(pipeline.isFull)

        // Девятый сэмпл не отменяет штрих: очередь вытесняет промежуточные точки.
        assertTrue(pipeline.push(PenPhase.MOVE, 8f, 0f, 1f), "переполнение не должно отменять штрих")
        assertEquals(1L, pipeline.overflowEvents)
        assertTrue(pipeline.coalesced > 0, "коалесинг должен был вытеснить точки")
        assertEquals(0L, pipeline.forcedDrops, "принудительное вытеснение — только последний рубеж")
        assertTrue(pipeline.backlog <= pipeline.capacity, "очередь ограничена ёмкостью")

        // Самая новая точка и все фазы на месте: UP доходит до воркера.
        assertTrue(pipeline.push(PenPhase.UP, 9f, 0f, 1f))
        val seen = ArrayList<Int>()
        val xs = ArrayList<Float>()
        while (true) {
            val phase = pipeline.poll(out)
            if (phase < 0) break
            seen += phase
            xs += out[0]
        }
        assertEquals(PenPhase.MOVE.wire, seen.first())
        assertEquals(PenPhase.UP.wire, seen.last(), "UP обязан дойти до воркера")
        assertTrue(xs.contains(9f), "самая новая точка пера не должна теряться")
        // Порядок сохраняется: X монотонно растёт.
        assertTrue(xs.zipWithNext().all { (a, b) -> b >= a }, "порядок сэмплов сохраняется: $xs")
    }

    @Test
    fun phasesSurviveCoalescingAndNeverGetDropped() {
        val pipeline = StrokeInputPipeline(StrokeSampleQueue(capacity = 6))
        assertTrue(pipeline.push(PenPhase.DOWN, 0f, 0f, 1f))
        repeat(12) { index -> pipeline.push(PenPhase.MOVE, (index + 1).toFloat(), 0f, 1f) }
        assertTrue(pipeline.push(PenPhase.UP, 99f, 0f, 1f))
        val phases = ArrayList<Int>()
        while (true) {
            val phase = pipeline.poll(out)
            if (phase < 0) break
            phases += phase
        }
        assertEquals(PenPhase.DOWN.wire, phases.first(), "DOWN не вытесняется никогда")
        assertEquals(PenPhase.UP.wire, phases.last(), "UP не вытесняется никогда")
    }

    @Test
    fun inFlightDrainsAreBounded() {
        val pipeline = StrokeInputPipeline(StrokeSampleQueue(capacity = 4))
        assertTrue(pipeline.tryAcquireDrain(), "первый слот дренажа свободен")
        assertTrue(pipeline.tryAcquireDrain(), "второй слот допустим (1–2 кадра в полёте)")
        assertFalse(pipeline.tryAcquireDrain(), "третий слот запрещён: запаздывание ограничено")
        pipeline.releaseDrain()
        assertTrue(pipeline.tryAcquireDrain())
        pipeline.releaseDrain()
        pipeline.releaseDrain()
        assertEquals(0, pipeline.inFlightDrains, "счётчик слотов не уходит в минус")
        pipeline.releaseDrain()
        assertEquals(0, pipeline.inFlightDrains)
    }

    /**
     * 20 000 точек зигзага через реальный пайплайн: медленный потребитель (как воркер,
     * занятый кадром) заставляет очередь переполняться, и раньше именно здесь штрих рвался.
     */
    @Test
    fun twentyThousandZigzagPointsGoThroughTheProductionPipeline() {
        val pipeline = StrokeInputPipeline(StrokeSampleQueue(capacity = 256))
        val total = 20_000
        val down = CountDownLatch(1)
        val producerDone = java.util.concurrent.atomic.AtomicBoolean(false)
        var lastPushedX = 0f
        val consumerPhases = ArrayList<Int>(256)
        val consumerXs = ArrayList<Float>(256)

        val consumer = Thread {
            down.await(5, TimeUnit.SECONDS)
            var drained = 0
            while (true) {
                val phase = pipeline.poll(out)
                if (phase < 0) {
                    // Выходим только когда производитель закончил и очередь пуста:
                    // коалесинг уменьшает число сэмплов, поэтому «счёт до total» не годится.
                    if (producerDone.get() && pipeline.backlog == 0) return@Thread
                    Thread.yield()
                    continue
                }
                drained++
                consumerPhases += phase
                consumerXs += out[0]
                // Медленный потребитель: каждые 64 сэмпла «кадр» занимает время,
                // и очередь обязана коалесировать, а не отменять штрих.
                if (drained % 64 == 0) Thread.sleep(0, 200_000)
            }
        }
        consumer.isDaemon = true
        consumer.start()

        assertTrue(pipeline.push(PenPhase.DOWN, 0f, 0f, 1f), "DOWN принят")
        down.countDown()
        for (index in 1..total) {
            val x = if ((index and 1) == 0) index.toFloat() else -index.toFloat()
            lastPushedX = x
            assertTrue(
                pipeline.push(PenPhase.MOVE, x, -x, (index % 101) / 100f),
                "сэмпл $index должен быть принят (backpressure, не отмена)",
            )
            // Лимит «в полёте» соблюдается всё время штриха.
            assertTrue(pipeline.inFlightDrains <= StrokeInputPipeline.MAX_IN_FLIGHT_DRAINS)
            assertTrue(pipeline.backlog <= pipeline.capacity, "очередь не растёт: ${pipeline.backlog}")
        }
        assertTrue(pipeline.push(PenPhase.UP, lastPushedX, -lastPushedX, 1f), "UP принят")
        producerDone.set(true)

        consumer.join(10_000)
        assertFalse(consumer.isAlive, "медленный потребитель обязан доесть очередь")

        // Штрих цел: начало и конец дошли, промежуточные точки коалесированы.
        assertTrue(pipeline.coalesced > 0, "быстрый зигзаг должен был вызвать коалесинг")
        assertEquals(0L, pipeline.forcedDrops, "коалесинга достаточно: принудительных потерь нет")
        assertEquals(PenPhase.DOWN.wire, consumerPhases.first())
        assertEquals(PenPhase.UP.wire, consumerPhases.last())
        assertTrue(consumerPhases.count { it == PenPhase.DOWN.wire } == 1, "ровно один DOWN")
        assertTrue(consumerPhases.count { it == PenPhase.UP.wire } == 1, "ровно один UP")
        // Дошедшие X — подпоследовательность отправленных, без перестановок и «скачков назад».
        var previousIndex = 0
        for (x in consumerXs.drop(1).dropLast(1)) {
            val index = abs(x).toInt()
            assertTrue(index >= previousIndex, "порядок точек нарушен: $index после $previousIndex")
            previousIndex = index
        }
        assertTrue(consumerXs.last() == lastPushedX, "UP несёт последнюю точку пера")
        assertTrue(pipeline.accepted == (total + 2).toLong())
    }

    @Test
    fun queueCoalescingKeepsNewestMoveAndAllPhases() {
        val queue = StrokeSampleQueue(capacity = 6)
        assertTrue(queue.offer(PenPhase.DOWN, 0f, 0f, 1f))
        // Пять MOVE + DOWN ровно заполняют очередь ёмкостью 6.
        for (index in 1..5) assertTrue(queue.offer(PenPhase.MOVE, index.toFloat(), 0f, 1f))
        assertTrue(queue.isFull)
        val dropped = queue.coalesceMoves()
        assertTrue(dropped > 0, "коалесинг обязан освободить место")
        assertEquals(dropped.toLong(), queue.coalescedSamples)
        assertTrue(queue.size < 6)
        val phases = ArrayList<Int>()
        val xs = ArrayList<Float>()
        while (true) {
            val phase = queue.poll(out)
            if (phase < 0) break
            phases += phase
            xs += out[0]
        }
        assertEquals(PenPhase.DOWN.wire, phases.first())
        assertTrue(xs.contains(5f), "самый новый MOVE обязан остаться")
        assertTrue(xs.zipWithNext().all { (a, b) -> b >= a }, "порядок сохраняется")
    }

    @Test
    fun dropOldestKeepsTheQueueBoundedWhenCoalescingIsNotEnough() {
        val queue = StrokeSampleQueue(capacity = 2)
        // Очередь из одних «фазовых» сэмплов: коалесингу нечего вытеснять.
        assertTrue(queue.offer(PenPhase.DOWN, 1f, 0f, 1f))
        assertTrue(queue.offer(PenPhase.UP, 2f, 0f, 1f))
        assertTrue(queue.isFull)
        assertEquals(0, queue.coalesceMoves())
        assertEquals(1, queue.dropOldest())
        assertEquals(1, queue.size)
        assertTrue(queue.offer(PenPhase.MOVE, 3f, 0f, 1f))
        assertEquals(queue.poll(out), PenPhase.UP.wire)
    }
}
