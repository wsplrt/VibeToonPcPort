package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P0 «коалесинг ввода»: очередь сэмплов указателя держит порядок, не теряет фазы и не
 * аллоцирует память на сэмпл, а батч-буфер склеивает MOVE-сэмплы в один нативный вызов.
 */
class StrokeSampleQueueTest {
    private val out = FloatArray(StrokeSampleQueue.WIDTH)

    @Test fun coalescedMovesKeepQueueTimeAndTerminalEvent() {
        val queue = StrokeSampleQueue(8)
        repeat(5) { queue.offer(PenPhase.MOVE, it.toFloat(), 0f, 1f) }
        val beforeUp = System.nanoTime()
        queue.offer(PenPhase.UP, 6f, 0f, 1f)
        assertTrue(queue.coalesceMoves() > 0)
        while (queue.size > 1) assertEquals(PenPhase.MOVE.wire, queue.poll(out))
        assertEquals(PenPhase.UP.wire, queue.poll(out))
        assertTrue(queue.lastPolledAtNanos >= beforeUp)
    }

    @Test fun samplesComeBackInOrder() {
        val queue = StrokeSampleQueue(capacity = 8)
        assertTrue(queue.offer(PenPhase.DOWN, 1f, 2f, 0.5f, 3f, 4f))
        assertTrue(queue.offer(PenPhase.MOVE, 5f, 6f, 0.6f))
        assertTrue(queue.offer(PenPhase.UP, 7f, 8f, 0.7f))
        assertEquals(3, queue.size)

        assertEquals(PenPhase.DOWN.wire, queue.poll(out))
        assertEquals(1f, out[0]); assertEquals(2f, out[1]); assertEquals(0.5f, out[2])
        assertEquals(3f, out[3]); assertEquals(4f, out[4])

        assertEquals(PenPhase.MOVE.wire, queue.poll(out))
        assertEquals(5f, out[0]); assertEquals(0.6f, out[2])

        assertEquals(PenPhase.UP.wire, queue.poll(out))
        assertEquals(7f, out[0])

        assertEquals(-1, queue.poll(out), "пустая очередь отдаёт -1")
        assertTrue(queue.isEmpty)
    }

    @Test fun capacityIsHardLimitAndWrapKeepsOrder() {
        val queue = StrokeSampleQueue(capacity = 4)
        repeat(4) { i -> assertTrue(queue.offer(PenPhase.MOVE, i.toFloat(), 0f, 1f)) }
        assertFalse(queue.offer(PenPhase.MOVE, 99f, 0f, 1f), "переполнение не молчит")
        assertTrue(queue.isFull)

        // Дренаж половины и дозапись: кольцо должно сохранять порядок через границу буфера.
        repeat(2) { queue.poll(out) }
        assertTrue(queue.offer(PenPhase.MOVE, 10f, 0f, 1f))
        assertTrue(queue.offer(PenPhase.MOVE, 11f, 0f, 1f))
        val seen = ArrayList<Float>()
        while (true) {
            val phase = queue.poll(out)
            if (phase < 0) break
            seen.add(out[0])
        }
        assertEquals(listOf(2f, 3f, 10f, 11f), seen)
    }

    @Test fun clearDropsPendingSamples() {
        val queue = StrokeSampleQueue(capacity = 4)
        queue.offer(PenPhase.DOWN, 1f, 1f, 1f)
        queue.offer(PenPhase.MOVE, 2f, 2f, 1f)
        assertEquals(2, queue.clear())
        assertTrue(queue.isEmpty)
        assertEquals(-1, queue.poll(out))
    }

    @Test fun batchBufferAccumulatesQuadsAndStopsAtCapacity() {
        val batch = StrokeBatchBuffer(capacity = 2)
        assertTrue(batch.isEmpty)
        batch.add(1f, 2f, 0.1f, 5f)
        batch.add(3f, 4f, 0.2f, 6f)
        assertTrue(batch.isFull)
        batch.add(5f, 6f, 0.3f, 7f) // сверх ёмкости игнорируется, буфер не растёт
        assertEquals(2, batch.count)
        assertEquals(listOf(1f, 2f, 0.1f, 5f, 3f, 4f, 0.2f, 6f), batch.data.take(8))
        batch.reset()
        assertTrue(batch.isEmpty)
        assertEquals(0, batch.count)
    }

    @Test fun queueCarriesTheTaperedRadius() {
        val queue = StrokeSampleQueue(capacity = 2)
        val out = FloatArray(StrokeSampleQueue.WIDTH)
        assertTrue(queue.offer(PenPhase.MOVE, 3f, 4f, 0.5f, radius = 2.25f))
        assertEquals(PenPhase.MOVE.wire, queue.poll(out))
        assertEquals(3f, out[0])
        assertEquals(4f, out[1])
        assertEquals(0.5f, out[2])
        assertEquals(2.25f, out[5])
    }

    @Test fun singleSampleQueueStillDrains() {
        val queue = StrokeSampleQueue(capacity = 1)
        assertTrue(queue.offer(PenPhase.DOWN, 0.25f, 0.75f, 0.5f))
        assertEquals(PenPhase.DOWN.wire, queue.poll(out))
        assertEquals(0.25f, out[0]); assertEquals(0.75f, out[1]); assertEquals(0.5f, out[2])
            ; assertEquals(-1, queue.poll(out))
    }

    @Test fun rapidZigzagKeepsEveryPointAcrossBoundedQueueBackpressure() {
        val queue = StrokeSampleQueue() // production capacity, with no lossy soft watermark
        val total = 20_000
        val producer = Thread {
            for (index in 0 until total) {
                val x = if ((index and 1) == 0) index.toFloat() else -index.toFloat()
                // Model a bounded producer under backpressure: retry instead of dropping samples.
                while (!queue.offer(PenPhase.MOVE, x, -x, (index % 101) / 100f)) Thread.yield()
            }
        }
        producer.start()
        for (index in 0 until total) {
            var phase: Int
            do {
                phase = queue.poll(out)
                if (phase < 0) Thread.yield()
            } while (phase < 0)
            val expectedX = if ((index and 1) == 0) index.toFloat() else -index.toFloat()
            assertEquals(PenPhase.MOVE.wire, phase)
            assertEquals(expectedX, out[0], "zigzag sample $index must stay in sequence")
            assertEquals(-expectedX, out[1])
            assertEquals((index % 101) / 100f, out[2])
        }
        producer.join(5_000)
        assertFalse(producer.isAlive, "bounded producer should finish after the drain catches up")
        assertTrue(queue.isEmpty)
    }
}
