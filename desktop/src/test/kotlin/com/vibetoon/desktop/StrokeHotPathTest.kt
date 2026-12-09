package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Горячий путь штриха: буферы должны переиспользоваться, а не пересоздаваться на каждый мазок.
 * Тест фиксирует именно идентичность буферов — «нет аллокаций» проверяется без таймингов,
 * поэтому результат стабилен на любом раннере CI.
 */
internal class StrokeHotPathTest {
    @Test
    fun engineReusesItsSampleBufferAcrossStrokes() {
        val engine = StrokeEngine()
        val buffer = engine.samples
        engine.begin(0f, 0f, 1f)
        engine.move(10f, 10f, 1f)
        engine.end(20f, 10f, 1f)
        engine.begin(1f, 1f, 1f)
        engine.move(5f, 5f, 1f)
        engine.end(9f, 9f, 1f)
        assertSame(buffer, engine.samples, "движок не должен пересоздавать буфер сэмплов")
    }

    @Test
    fun batchBufferKeepsCapacityAndReusesArray() {
        val batch = StrokeBatchBuffer(capacity = 200)
        val data = batch.data
        repeat(200) { batch.add(it.toFloat(), it.toFloat(), 1f, 2f) }
        assertTrue(batch.isFull, "буфер из 200 сэмплов должен заполниться")
        batch.reset()
        assertEquals(0, batch.count)
        assertSame(data, batch.data)
        repeat(10) { batch.add(0f, 0f, 1f, 1f) }
        assertEquals(10, batch.count)
    }

    @Test
    fun queueDoesNotGrowAndKeepsOrder() {
        val queue = StrokeSampleQueue(capacity = 8)
        repeat(8) { index -> assertTrue(queue.offer(PenPhase.MOVE, index.toFloat(), 0f, 1f)) }
        assertTrue(queue.isFull)
        assertTrue(!queue.offer(PenPhase.MOVE, 99f, 0f, 1f), "переполнение должно сообщаться")
        val out = FloatArray(StrokeSampleQueue.WIDTH)
        for (index in 0 until 8) {
            val wire = queue.poll(out)
            assertEquals(PenPhase.MOVE.wire, wire)
            assertEquals(index.toFloat(), out[0])
        }
        assertTrue(queue.isEmpty)
    }

    @Test
    fun taperStaysWithinRadiusBoundsOnWholeStroke() {
        val engine = StrokeEngine()
        engine.brushRadius = 9f
        engine.taper = StrokeTaper(enabled = true, entryLength = 20f, exitLength = 20f, strength = 0.8f)
        engine.begin(0f, 0f, 1f)
        for (step in 1..120) engine.move(step * 2f, 0f, 1f)
        engine.end(240f, 0f, 1f)
        var i = 0
        var minRadius = Float.MAX_VALUE
        while (i < engine.count * StrokeEngine.STRIDE) {
            val radius = engine.samples[i + 3]
            val alpha = engine.samples[i + 2]
            assertTrue(radius.isFinite() && radius > 0f, "радиус должен быть положительным: $radius")
            assertTrue(alpha in 0f..1f, "альфа вне 0..1: $alpha")
            minRadius = minOf(minRadius, radius)
            i += StrokeEngine.STRIDE
        }
        assertTrue(minRadius < 9f, "Taper должен сужать мазок: минимум $minRadius")
        assertTrue(minRadius >= 0.35f, "радиус не должен схлопываться в ноль: $minRadius")
    }

    @Test
    fun interpolationModesProduceIncreasingSampleCounts() {
        fun countFor(mode: StrokeInterpolation): Int {
            val engine = StrokeEngine()
            engine.interpolation = mode
            engine.taper = StrokeTaper(enabled = false)
            engine.begin(0f, 0f, 1f)
            var total = engine.count
            for (step in 1..60) {
                engine.move(step * 3f, 0f, 1f)
                total += engine.count
            }
            engine.end(180f, 0f, 1f)
            return total + engine.count
        }
        val off = countFor(StrokeInterpolation.OFF)
        val soft = countFor(StrokeInterpolation.SOFT)
        val strong = countFor(StrokeInterpolation.STRONG)
        assertTrue(soft > off, "Soft добавляет дуги: $soft против $off")
        assertTrue(strong > soft, "Strong даёт две цепочки: $strong против $soft")
    }
}
