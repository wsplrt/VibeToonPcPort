package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Пункт 2 отчёта: режим `Off` стабилизатора обязан быть **честным** — ноль добавленной
 * задержки, ноль лишних буферов, ноль сглаживания поверх [StrokeInputPipeline].
 *
 * Проверяем это без таймингов (они нестабильны на раннере) на трёх уровнях:
 * 1. [StrokeStabilizer] в Off отдаёт точки побитово как есть и не копит разгон;
 * 2. [StrokeEngine] с `interpolation = OFF` и выключенным Taper отдаёт ровно входные точки —
 *    это и есть «нет лишнего буфера»;
 * 3. [StrokeInputSmoothing] показывает бюджет задержки: в Off вклада EMA нет, а остальные
 *    звенья (дуги пресета, придержанный хвост Taper) названы явно, а не спрятаны.
 */
internal class StrokeInputSmoothingTest {

    // ---- 1. Стабилизатор в Off: побитовое совпадение, без состояния ----

    @Test
    fun offModePassesPointsThroughBitForBit() {
        val stabilizer = StrokeStabilizer()
        val points = floatArrayOf(
            12.25f, 40.5f, 13.75f, 41.125f, 500.5f, 0.25f, -3.5f, 77.0625f,
        )
        stabilizer.beginPoint(points[0], points[1])
        assertEquals(points[0], stabilizer.outX)
        assertEquals(points[1], stabilizer.outY)
        var index = 2
        while (index < points.size) {
            stabilizer.passthrough(points[index], points[index + 1])
            assertEquals(points[index], stabilizer.outX, "Off не должен менять X (индекс $index)")
            assertEquals(points[index + 1], stabilizer.outY, "Off не должен менять Y")
            index += 2
        }
        // finishPoint в Off — тоже сырая точка, без «докрутки» хвоста.
        stabilizer.passthrough(points[0], points[1])
        assertEquals(points[0], stabilizer.outX)
        assertEquals(points[1], stabilizer.outY)
    }

    @Test
    fun offModeKeepsFilterPointUnchangedForBackwardCompatibility() {
        // Старый вызов (enabled = false) обязан вести себя так же, как passthrough:
        // пайплайн и тесты прежних спринтов не должны узнать о новом методе.
        val viaFlag = StrokeStabilizer().apply { beginPoint(0f, 0f) }
        val viaPassthrough = StrokeStabilizer().apply { beginPoint(0f, 0f) }
        var x = 3.5f
        while (x < 60f) {
            viaFlag.filterPoint(x, x * 0.5f, enabled = false, strength = 0.9f)
            viaPassthrough.passthrough(x, x * 0.5f)
            assertEquals(viaPassthrough.outX, viaFlag.outX)
            assertEquals(viaPassthrough.outY, viaFlag.outY)
            x += 0.75f
        }
    }

    @Test
    fun offModeDoesNotConsumeWarmupSoEnablingMidStrokeStartsFresh() {
        // Долгая история в Off: разгон не должен копиться, иначе первый же сэмпл после
        // включения получит «полный» вес и дёрнет мазок.
        val offThenOn = StrokeStabilizer()
        offThenOn.beginPoint(0f, 0f)
        repeat(50) { offThenOn.passthrough(it.toFloat(), 0f) }
        offThenOn.filterPoint(50f, 0f, enabled = true, strength = 0.8f)
        val firstEnabledStep = offThenOn.outX

        // Эталон: штрих начинается там же, где перо (49 px), но EMA включается сразу.
        val freshAtPen = StrokeStabilizer()
        freshAtPen.beginPoint(49f, 0f)
        freshAtPen.filterPoint(50f, 0f, enabled = true, strength = 0.8f)
        assertEquals(freshAtPen.outX, firstEnabledStep, "Off не должен съедать или копить разгон")
        assertTrue(firstEnabledStep > 49f, "первый шаг после включения стартует от пера, а не от начала")
        assertTrue(firstEnabledStep < 50f, "и не проскакивает точку пера")
    }

    @Test
    fun disablingResetsAllStabilizerState() {
        val stabilizer = StrokeStabilizer()
        stabilizer.beginPoint(10f, 10f)
        repeat(6) { stabilizer.filterPoint(20f + it, 20f, enabled = true, strength = 0.9f) }
        stabilizer.reset()
        // После сброса первый сэмпл снова идёт как точка касания — без EMA с прошлого штриха.
        stabilizer.passthrough(100f, 100f)
        assertEquals(100f, stabilizer.outX)
        assertEquals(100f, stabilizer.outY)
        stabilizer.filterPoint(101f, 100f, enabled = true, strength = 0.9f)
        assertTrue(stabilizer.outX > 100f, "после сброса EMA стартует от новой точки")
    }

    // ---- 2. Движок штриха без цепочки и хвоста: ровно входные точки ----

    @Test
    fun engineWithRawInputEmitsExactlyThePenPoints() {
        val engine = StrokeEngine()
        engine.interpolation = StrokeInterpolation.OFF
        engine.taper = StrokeTaper(enabled = false)
        engine.brushRadius = 6f
        engine.begin(10f, 10f, 1f)
        val emitted = mutableListOf<Pair<Float, Float>>()
        for (i in 0 until engine.count) {
            emitted += engine.samples[i * StrokeEngine.STRIDE] to engine.samples[i * StrokeEngine.STRIDE + 1]
        }
        assertEquals(listOf(10f to 10f), emitted, "DOWN отдаётся сразу и ровно в точке касания")

        engine.move(14f, 10f, 1f)
        assertEquals(1, engine.count)
        assertEquals(14f, engine.samples[0])
        assertEquals(10f, engine.samples[1])
        assertEquals(0f, engine.retainedLength, "без Taper хвост не придерживается")

        engine.end(20f, 10f, 1f)
        // В сыром режиме за штрих уходит ровно три точки пера: DOWN, MOVE, UP.
        assertEquals(1, engine.count)
        assertEquals(20f, engine.samples[0])
        assertEquals(10f, engine.samples[1])
    }

    @Test
    fun taperRetentionIsTheOnlyBufferingLeftAndItIsVisible() {
        val engine = StrokeEngine()
        engine.interpolation = StrokeInterpolation.OFF
        engine.taper = StrokeTaper(enabled = true, entryLength = 0f, exitLength = 18f, strength = 0.5f)
        engine.brushRadius = 6f
        engine.begin(0f, 0f, 1f)
        for (step in 1..10) engine.move(step * 4f, 0f, 1f)
        assertTrue(engine.retainedLength <= 18.001f, "хвост не может быть длиннее exitLength")
        assertTrue(engine.retainedLength > 0f, "включённый Taper придерживает хвост — это видимая цена")
        // И эта цена обязана быть в бюджете ввода, а не «сюрпризом» для пользователя.
        val plan = StrokeInputSmoothing.resolve(false, 0.65f, StrokeInterpolation.OFF, engine.taper)
        assertEquals(18f, plan.retentionPx)
        assertFalse(plan.raw)
        assertTrue(plan.describe().contains("хвост"))
    }

    // ---- 3. Бюджет входной цепочки ----

    @Test
    fun offModeAddsZeroLatencyWhenPresetIsRaw() {
        val plan = StrokeInputSmoothing.resolve(
            stabilizerEnabled = false,
            strength = 0.9f,
            interpolation = StrokeInterpolation.OFF,
            taper = StrokeTaper(enabled = false),
        )
        assertFalse(plan.ema)
        assertTrue(plan.raw, "Off + дуги Off + Taper Off — это полностью сырой ввод")
        assertEquals(0f, plan.addedLatencyPx)
        assertTrue(plan.describe().contains("raw"))
        assertTrue(plan.stages.isEmpty())
    }

    @Test
    fun strengthBelowThresholdAddsNoLatencyEvenWhenEnabled() {
        // Кнопка включена, но сила почти нулевая: EMA не работает и задержки не добавляет.
        val plan = StrokeInputSmoothing.resolve(true, 0.005f, StrokeInterpolation.OFF, StrokeTaper(enabled = false))
        assertFalse(plan.ema)
        assertEquals(0f, plan.addedLatencyPx)
        assertTrue(plan.raw)
    }

    @Test
    fun enabledStabilizerLatencyGrowsWithStrength() {
        val weak = StrokeInputSmoothing.resolve(true, 0.2f, StrokeInterpolation.OFF, StrokeTaper(enabled = false))
        val strong = StrokeInputSmoothing.resolve(true, 0.9f, StrokeInterpolation.OFF, StrokeTaper(enabled = false))
        assertTrue(weak.ema && strong.ema)
        assertTrue(strong.addedLatencyPx > weak.addedLatencyPx)
        assertTrue(strong.addedLatencyPx <= StrokeInputSmoothing.MAX_EMA_LATENCY_PX + 0.001f)
        assertEquals(listOf(StrokeInputStage.EMA), strong.stages)
    }

    @Test
    fun presetLatencyIsNamedInThePlan() {
        // Пресет по умолчанию: дуги SOFT и включённый Taper. В Off это не «ничего»,
        // и план обязан назвать оба звена, чтобы запаздывание не выглядело загадкой.
        val preset = BrushPreset()
        val plan = StrokeInputSmoothing.resolve(false, 0.65f, preset)
        assertFalse(plan.ema)
        assertFalse(plan.raw)
        assertTrue(plan.stages.contains(StrokeInputStage.INTERPOLATION))
        assertTrue(plan.stages.contains(StrokeInputStage.TAPER_TAIL))
        val text = plan.describe()
        assertTrue(text.contains("дуги"))
        assertTrue(text.contains("хвост"))
        assertTrue(plan.addedLatencyPx > 0f)
    }

    @Test
    fun planIsPureAndSanitizesBadInput() {
        val messy = StrokeInputSmoothing.resolve(
            stabilizerEnabled = true,
            strength = Float.NaN,
            interpolation = StrokeInterpolation.STRONG,
            taper = StrokeTaper(enabled = true, exitLength = Float.NaN, strength = Float.NaN),
        )
        assertFalse(messy.ema, "NaN-сила не включает EMA")
        assertEquals(0f, messy.retentionPx, "NaN-длина хвоста не превращается в задержку")
        assertEquals(StrokeInputSmoothing.STRONG_LATENCY_PX, messy.addedLatencyPx)
        // Отрицательные значения не вычитают из бюджета.
        val negative = StrokeInputSmoothing.resolve(true, -1f, StrokeInterpolation.OFF, StrokeTaper(enabled = true, exitLength = -5f, strength = -1f))
        assertEquals(0f, negative.addedLatencyPx)
        assertTrue(negative.raw)
    }
}
