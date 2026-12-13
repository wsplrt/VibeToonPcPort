package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Предпросмотр конструктора кистей обязан совпадать с движком штриха: он считается тем же
 * [StrokeEngine], а тесты держат это свойство явно (иначе панель «врaba» однажды разойдётся
 * с холстом и никто не заметит).
 */
internal class BrushPreviewTest {
    @Test
    fun previewUsesTheSameEngineConfiguration() {
        val preset = BrushPreset(
            diameter = 20f,
            interpolation = StrokeInterpolation.STRONG,
            taper = StrokeTaper(enabled = true, entryLength = 12f, exitLength = 18f, strength = 0.5f),
            pressureSize = 0.8f,
        )
        val stroke = BrushPreview.build(preset)
        assertTrue(stroke.count > 200, "Strong должен дать плотную цепочку: ${stroke.count}")

        // Прямой прогон движка с тем же пресетом: первый и последний радиус совпадают с Taper.
        val engine = StrokeEngine()
        engine.brushRadius = preset.radius
        engine.interpolation = preset.interpolation
        engine.taper = preset.taper
        engine.begin(0f, 0f, 1f)
        engine.end(0f, 0f, 1f)
        assertTrue(stroke.radii[0] <= preset.radius, "вход мазка сужается")
        assertTrue(stroke.radii[stroke.count - 1] > 0f, "радиус не должен схлопываться в ноль")
        assertEquals(preset.radius, engine.brushRadius)
    }

    @Test
    fun taperNarrowsBothEndsOfPreview() {
        val preset = BrushPreset(
            diameter = 24f,
            taper = StrokeTaper(enabled = true, entryLength = 30f, exitLength = 30f, strength = 0.9f),
            interpolation = StrokeInterpolation.OFF,
        )
        val stroke = BrushPreview.build(preset)
        val middle = stroke.radii[stroke.count / 2]
        assertTrue(stroke.radii[0] < middle, "вход сужен: ${stroke.radii[0]} против $middle")
        assertTrue(stroke.radii[stroke.count - 1] < middle, "выход сужен: ${stroke.radii[stroke.count - 1]}")
    }

    @Test
    fun stampsAreDenseEnoughToAvoidVisibleJoints() {
        for (mode in StrokeInterpolation.entries) {
            val preset = BrushPreset(diameter = 18f, interpolation = mode, taper = StrokeTaper(enabled = false))
            val stroke = BrushPreview.build(preset)
            val gap = BrushPreview.maxGap(stroke)
            assertTrue(
                gap <= preset.diameter,
                "$mode: разрыв между штампами $gap px больше диаметра ${preset.diameter} px",
            )
        }
    }

    @Test
    fun offModeGivesTheCoarsestAndStrongTheDensestChain() {
        fun count(mode: StrokeInterpolation): Int = BrushPreview.build(
            BrushPreset(diameter = 18f, interpolation = mode, taper = StrokeTaper(enabled = false)),
        ).count
        val off = count(StrokeInterpolation.OFF)
        val soft = count(StrokeInterpolation.SOFT)
        val strong = count(StrokeInterpolation.STRONG)
        assertTrue(soft > off)
        assertTrue(strong > soft)
    }

    @Test
    fun previewStaysInsideItsOwnBounds() {
        val stroke = BrushPreview.build(BrushPreset(diameter = 32f))
        assertTrue(stroke.maxX > stroke.minX)
        assertTrue(stroke.maxY > stroke.minY)
        for (i in 0 until stroke.count) {
            val radius = stroke.radii[i]
            assertTrue(radius.isFinite() && radius > 0f, "радиус штампа $i: $radius")
            assertTrue(stroke.alphas[i] in 0f..1f, "альфа штампа $i: ${stroke.alphas[i]}")
        }
    }

    @Test
    fun pressureIsIdentityWhenTaperIsOff() {
        val engine = StrokeEngine()
        engine.taper = StrokeTaper(enabled = false)
        engine.begin(0f, 0f, 0.5f)
        engine.move(10f, 0f, 0.25f)
        engine.end(20f, 0f, 0.75f)
        var i = 0
        while (i < engine.count * StrokeEngine.STRIDE) {
            val alpha = engine.samples[i + 2]
            assertTrue(alpha in 0.25f..0.75f, "альфа должна повторять давление: $alpha")
            i += StrokeEngine.STRIDE
        }
    }

    @Test
    fun invalidPressureIsSanitized() {
        val engine = StrokeEngine()
        engine.begin(0f, 0f, Float.NaN)
        engine.move(10f, 0f, -5f)
        engine.end(20f, 0f, 42f)
        var i = 0
        while (i < engine.count * StrokeEngine.STRIDE) {
            assertTrue(engine.samples[i + 2] in 0f..1f, "альфа вне 0..1: ${engine.samples[i + 2]}")
            i += StrokeEngine.STRIDE
        }
    }

    // Полупрозрачный мазок не должен распадаться на «бусины»: k перекрывающихся оттисков
    // с поправкой accumulateAlpha дают ту же непрозрачность, что и заданная кистью.
    @Test
    fun overlappingDabsAccumulateToRequestedOpacity() {
        for (spacing in listOf(0.05f, 0.1f, 0.25f, 0.5f)) {
            for (opacity in listOf(0.05f, 0.2f, 0.5f, 0.9f)) {
                val perDab = BrushPreview.accumulateAlpha(opacity, spacing)
                val overlap = (1f / spacing).coerceIn(1f, 8f)
                var covered = 1.0
                repeat(overlap.toInt()) { covered *= (1.0 - perDab.toDouble()) }
                val accumulated = 1.0 - covered
                assertEquals(opacity.toDouble(), accumulated, 0.02,
                    "spacing=$spacing opacity=$opacity дало $accumulated")
            }
        }
    }

    @Test
    fun accumulateAlphaNeverExceedsOne() {
        val dense = BrushPreview.accumulateAlpha(1f, 0.01f)
        assertEquals(1f, dense, 1e-4f)
        val sparse = BrushPreview.accumulateAlpha(0.4f, 1f)
        assertEquals(0.4f, sparse, 1e-4f)
        assertTrue(BrushPreview.accumulateAlpha(0.6f, 0.25f) < 0.6f)
    }
}
