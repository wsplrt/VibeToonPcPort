package com.vibetoon.desktop

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Движок штриха: интерполяция Soft/Strong/Off, Taper на входе/выходе и стабилизатор
 * с первого касания. Тесты чистые — никакого JNI, нативный рендер не нужен.
 */
class StrokeEngineTest {
    private class Point(val x: Float, val y: Float, val pressure: Float, val radius: Float)

    private fun StrokeEngine.drain(): List<Point> {
        val out = ArrayList<Point>(count)
        var i = 0
        // count — число сэмплов, samples — плоский массив: индекс float = сэмпл * STRIDE.
        while (i < count * StrokeEngine.STRIDE) {
            out.add(Point(samples[i], samples[i + 1], samples[i + 2], samples[i + 3]))
            i += StrokeEngine.STRIDE
        }
        return out
    }

    @Test fun offModePassesPointsThroughUnchanged() {
        val engine = StrokeEngine()
        engine.interpolation = StrokeInterpolation.OFF
        engine.taper = StrokeTaper(enabled = false)
        val points = ArrayList<Point>()
        engine.begin(0f, 0f, 1f)
        points += engine.drain()
        engine.move(10f, 0f, 1f)
        points += engine.drain()
        engine.move(10f, 10f, 0.5f)
        points += engine.drain()
        // UP в той же точке не добавляет дубликат оттиска.
        engine.end(10f, 10f, 0.5f)
        points += engine.drain()
        assertEquals(3, points.size, "Off должен отдавать ровно входные точки")
        assertEquals(0f, points[0].x)
        assertEquals(10f, points[1].x)
        assertEquals(10f, points[2].x)
        assertEquals(10f, points[2].y)
        assertEquals(0.5f, points[2].pressure)
        assertEquals(8f, points[2].radius) // taper выключен — радиус кисти как есть
    }

    @Test fun softInterpolationDensifiesTheStroke() {
        val engine = StrokeEngine()
        engine.interpolation = StrokeInterpolation.SOFT
        engine.taper = StrokeTaper(enabled = false)
        val points = ArrayList<Point>()
        engine.begin(0f, 0f, 1f)
        points += engine.drain()
        engine.move(40f, 0f, 1f)
        points += engine.drain()
        engine.move(40f, 40f, 1f)
        points += engine.drain()
        engine.end(40f, 40f, 1f)
        points += engine.drain()
        assertTrue(points.size > 40, "Soft достраивает сэмплы между событиями пера: ${points.size}")
        // Точки идут по порядку и не выходят за пределы входа (квадрат 0..40).
        assertTrue(points.all { it.x in -0.01f..40.01f && it.y in -0.01f..40.01f })
        assertEquals(0f, points.first().x)
        assertEquals(40f, points.last().x, 0.5f)
        assertEquals(40f, points.last().y, 0.5f)
    }

    @Test fun strongInterpolationIsDenserAndSmootherThanSoft() {
        fun collect(mode: StrokeInterpolation): List<Point> {
            val engine = StrokeEngine()
            engine.interpolation = mode
            engine.taper = StrokeTaper(enabled = false)
            val points = ArrayList<Point>()
            engine.begin(0f, 0f, 1f)
            points += engine.drain()
            engine.move(60f, 0f, 1f)
            points += engine.drain()
            engine.move(60f, 60f, 1f)
            points += engine.drain()
            engine.end(60f, 60f, 1f)
            points += engine.drain()
            return points
        }
        // Самый резкий поворот на шаг: чем меньше, тем мягче сглажена кривая.
        fun maxTurn(points: List<Point>): Float {
            var worst = 0f
            for (i in 1 until points.size - 1) {
                val ax = points[i].x - points[i - 1].x
                val ay = points[i].y - points[i - 1].y
                val bx = points[i + 1].x - points[i].x
                val by = points[i + 1].y - points[i].y
                val na = hypot(ax, ay)
                val nb = hypot(bx, by)
                if (na < 1e-4f || nb < 1e-4f) continue
                val cos = ((ax * bx + ay * by) / (na * nb)).coerceIn(-1f, 1f)
                worst = maxOf(worst, Math.toDegrees(acos(cos).toDouble()).toFloat())
            }
            return worst
        }
        val soft = collect(StrokeInterpolation.SOFT)
        val strong = collect(StrokeInterpolation.STRONG)
        assertTrue(strong.size > soft.size, "Strong плотнее: ${strong.size} против ${soft.size}")
        assertTrue(maxTurn(strong) < maxTurn(soft), "Strong мягче поворот: ${maxTurn(strong)} против ${maxTurn(soft)}")
        // Штрих доходит ровно до пера и не выходит за выпуклую оболочку входа.
        assertEquals(60f, strong.last().x, 0.5f)
        assertEquals(60f, strong.last().y, 0.5f)
        assertTrue(soft.all { it.x in -0.01f..60.01f && it.y in -0.01f..60.01f })
    }

    @Test fun entryTaperGrowsFromTheFirstTouch() {
        val engine = StrokeEngine()
        engine.interpolation = StrokeInterpolation.OFF
        engine.brushRadius = 10f
        engine.taper = StrokeTaper(enabled = true, entryLength = 20f, exitLength = 0f, strength = 1f)
        val points = ArrayList<Point>()
        engine.begin(0f, 0f, 1f)
        points += engine.drain()
        var x = 0f
        repeat(8) {
            x += 5f
            engine.move(x, 0f, 1f)
            points += engine.drain()
        }
        engine.end(x, 0f, 1f)
        points += engine.drain()
        // Первый оттиск — минимальный радиус (10 * 0.12), дальше рост до полного.
        assertTrue(points.first().radius < 2f, "касание сужено: ${points.first().radius}")
        assertTrue(points.last().radius == 10f, "к 20 px радиус вернулся: ${points.last().radius}")
        assertTrue(points.zipWithNext().all { (a, b) -> b.radius >= a.radius - 0.001f }, "вход растёт монотонно")
        // Радиус и альфа уходят в пачку штампов вместе: на кончике тусклее.
        assertTrue(points.first().pressure < points.last().pressure)
    }

    @Test fun exitTaperShrinksTheTailWhenTheStrokeEnds() {
        val engine = StrokeEngine()
        engine.interpolation = StrokeInterpolation.OFF
        engine.brushRadius = 10f
        engine.taper = StrokeTaper(enabled = true, entryLength = 0f, exitLength = 20f, strength = 1f)
        val points = ArrayList<Point>()
        engine.begin(0f, 0f, 1f)
        points += engine.drain()
        var x = 0f
        repeat(10) {
            x += 5f
            engine.move(x, 0f, 1f)
            points += engine.drain()
        }
        // Хвост придержан: кончик мазка отстаёт ровно на длину выхода.
        assertTrue(engine.retainedLength > 10f, "хвост придержан: ${engine.retainedLength}")
        engine.end(x, 0f, 1f)
        points += engine.drain()
        assertEquals(0f, engine.retainedLength)
        assertTrue(points.last().radius < 2f, "кончик мазка сужен: ${points.last().radius}")
        assertTrue(points.size > 10)
    }

    @Test fun taperOffKeepsBrushRadiusAndNoLag() {
        val engine = StrokeEngine()
        engine.interpolation = StrokeInterpolation.OFF
        engine.brushRadius = 7.5f
        engine.taper = StrokeTaper(enabled = false)
        val points = ArrayList<Point>()
        engine.begin(1f, 1f, 1f)
        points += engine.drain()
        engine.move(30f, 1f, 1f)
        points += engine.drain()
        assertEquals(0f, engine.retainedLength, "без Taper хвост не придерживается")
        assertTrue(points.all { it.radius == 7.5f })
        assertTrue(points.all { it.pressure == 1f })
    }

    @Test fun engineIsReusableAcrossStrokes() {
        val engine = StrokeEngine()
        engine.interpolation = StrokeInterpolation.OFF
        engine.taper = StrokeTaper(enabled = false)
        engine.begin(0f, 0f, 1f)
        engine.move(10f, 0f, 1f)
        engine.end(10f, 0f, 1f)
        assertFalse(engine.active)
        engine.begin(100f, 100f, 1f)
        val points = engine.drain()
        assertEquals(1, points.size)
        assertEquals(100f, points[0].x)
        assertTrue(engine.active)
        // Невалидная точка не ломает состояние движка.
        engine.move(Float.NaN, 0f, 1f)
        assertEquals(0, engine.count)
    }

    @Test fun stabilizerStartsWithoutLagAndConverges() {
        val stabilizer = StrokeStabilizer()
        stabilizer.beginPoint(0f, 0f)
        assertEquals(0f, stabilizer.outX) // касание проходит без фильтра
        stabilizer.filterPoint(100f, 0f, enabled = true, strength = 0.9f)
        val first = stabilizer.outX
        stabilizer.filterPoint(100f, 0f, enabled = true, strength = 0.9f)
        val second = stabilizer.outX
        // Разгон: первый шаг уже проходит большую часть пути к перу. Установившийся вес
        // фильтра при strength 0.9 даёт лишь ~10 %, поэтому старт не «залипает».
        assertTrue(first > 30f, "первый шаг близко к перу: $first")
        assertTrue(second > first && second < 100f, "фильтр догоняет перо: $second")
        repeat(40) { stabilizer.filterPoint(100f, 0f, enabled = true, strength = 0.9f) }
        assertTrue(abs(stabilizer.outX - 100f) < 0.5f, "фильтр сходится к перу")
        stabilizer.reset()
        stabilizer.beginPoint(5f, 6f)
        assertEquals(5f, stabilizer.outX)
        assertEquals(6f, stabilizer.outY)
    }

    /**
     * Хвост стабилизированного штриха обязан доходить до пера: раньше завершение делало один
     * мягкий шаг EMA, и на быстром мазке мазок заканчивался заметно раньше отпускания пера.
     */
    @Test fun stabilizedTailReachesThePenAtStrokeEnd() {
        val stabilizer = StrokeStabilizer()
        stabilizer.beginPoint(0f, 0f)
        stabilizer.filterPoint(400f, 0f, enabled = true, strength = 0.9f)
        val lag = 400f - stabilizer.outX
        assertTrue(lag > 60f, "фильтр отстаёт от пера на быстром движении: $lag")
        stabilizer.finishPoint(400f, 0f, enabled = true, strength = 0.9f)
        assertTrue(abs(stabilizer.outX - 400f) < 2f, "хвост дотягивается до пера: ${stabilizer.outX}")

        // Отключённый стабилизатор завершает штрих ровно там, где отпустили перо.
        stabilizer.beginPoint(0f, 0f)
        stabilizer.filterPoint(10f, 0f, enabled = false)
        stabilizer.finishPoint(10f, 0f, enabled = false)
        assertEquals(10f, stabilizer.outX)
    }
}
