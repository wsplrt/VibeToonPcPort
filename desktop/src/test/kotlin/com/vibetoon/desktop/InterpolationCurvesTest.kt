package com.vibetoon.desktop

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Шаг 3 «Кривые интерполяции»: математика Безье, пресеты, пользовательские касательные и Loop Curve
 * (повтор, пинг-понг, смещение цикла по времени) — всё без UI, чтобы проверялось в CI.
 */
class InterpolationCurvesTest {
    private fun twoKeys(preset: CurvePreset = CurvePreset.LINEAR, loop: CurveLoop = CurveLoop.NONE) =
        AnimationCurve(keys = listOf(CurveKey(0, 0f), CurveKey(10, 1f)), preset = preset, loop = loop)

    private fun close(a: Float, b: Float, eps: Float = 1e-3f) = abs(a - b) <= eps

    @Test fun bezierHitsEndpointsAndIsMonotonic() {
        assertEquals(0f, CurveMath.bezierEase(0f, 0.42f, 0f, 0.58f, 1f))
        assertEquals(1f, CurveMath.bezierEase(1f, 0.42f, 0f, 0.58f, 1f))
        var previous = 0f
        for (step in 0..100) {
            val y = CurveMath.bezierEase(step / 100f, 0.42f, 0f, 0.58f, 1f)
            assertTrue(y >= previous - 1e-4f, "ease in-out должен быть неубывающим")
            previous = y
        }
    }

    @Test fun linearPresetIsTheIdentity() {
        for (step in 0..10) {
            val t = step / 10f
            assertTrue(close(CurveMath.bezierEase(t, 0f, 0f, 1f, 1f), t), "linear(x) == x")
        }
    }

    @Test fun presetsHaveTheirOwnShape() {
        // Ease In медленнее на старте, Ease Out — быстрее; линейная — ровно посередине.
        val mid = 0.5f
        val easeIn = CurveMath.bezierEase(mid, 0.42f, 0f, 1f, 1f)
        val easeOut = CurveMath.bezierEase(mid, 0f, 0f, 0.58f, 1f)
        assertTrue(easeIn < mid, "Ease In отстаёт на середине")
        assertTrue(easeOut > mid, "Ease Out обгоняет на середине")
        assertEquals(floatArrayOf(0f, 0f, 1f, 1f).toList(), CurveMath.controlPoints(CurvePreset.LINEAR).toList())
    }

    @Test fun sampleInterpolatesBetweenKeys() {
        val curve = twoKeys()
        assertEquals(0f, CurveMath.sample(curve, 0))
        assertTrue(close(CurveMath.sample(curve, 5), 0.5f))
        assertEquals(1f, CurveMath.sample(curve, 10))
        // За последним ключом значение удерживается (без зацикливания).
        assertEquals(1f, CurveMath.sample(curve, 42))
        // И до первого: значение удерживается на первом ключе, а не обнуляется.
        assertEquals(0.25f, CurveMath.sample(AnimationCurve(keys = listOf(CurveKey(3, 0.25f), CurveKey(6, 0.75f))), 0))
    }

    @Test fun customPresetUsesKeyTangents() {
        val sharp = AnimationCurve(
            keys = listOf(CurveKey(0, 0f, outTangent = 1f), CurveKey(10, 1f, inTangent = 1f)),
            preset = CurvePreset.CUSTOM,
        )
        val soft = sharp.copy(keys = listOf(CurveKey(0, 0f, outTangent = 0f), CurveKey(10, 1f, inTangent = 0f)))
        // Касательные реально меняют форму сегмента: «резкая» кривая уходит вверх раньше
        // и поэтому отстаёт на второй половине сегмента.
        assertTrue(CurveMath.sample(sharp, 2) > CurveMath.sample(soft, 2) + 0.05f)
        assertTrue(CurveMath.sample(sharp, 8) < CurveMath.sample(soft, 8) - 0.05f)
    }

    @Test fun loopRepeatReplaysTheSameShape() {
        val curve = twoKeys(loop = CurveLoop.REPEAT)
        assertTrue(curve.isLooping)
        assertTrue(close(CurveMath.sample(curve, 12), CurveMath.sample(curve, 2)))
        assertTrue(close(CurveMath.sample(curve, 21), CurveMath.sample(curve, 1)))
    }

    @Test fun loopPingPongMirrorsTheSecondCycle() {
        val curve = twoKeys(loop = CurveLoop.PING_PONG)
        // Второй проход идёт в обратную сторону: кадр 12 зеркален кадру 8.
        assertTrue(close(CurveMath.sample(curve, 12), CurveMath.sample(curve, 8), 2e-2f))
        assertTrue(close(CurveMath.sample(curve, 19), CurveMath.sample(curve, 1), 2e-2f))
    }

    @Test fun loopOffsetAddsPerCycleOffset() {
        val curve = twoKeys(loop = CurveLoop.OFFSET).copy(loopOffset = 0.25f)
        val first = CurveMath.sample(curve, 2)
        val second = CurveMath.sample(curve, 12)
        assertTrue(close(second - first, 0.25f, 2e-2f), "смещение цикла прибавляет loopOffset за цикл")
        assertTrue(CurveMath.sample(curve, 22) > second)
    }

    @Test fun keysCanBeAddedReplacedAndRemoved() {
        val curve = twoKeys()
        val withMiddle = CurveMath.withKey(curve, CurveKey(5, 0.9f))
        assertEquals(3, withMiddle.keys.size)
        // Ключ на существующем кадре заменяется, а не дублируется.
        val replaced = CurveMath.withKey(withMiddle, CurveKey(5, 0.1f))
        assertEquals(3, replaced.keys.size)
        assertEquals(0.1f, replaced.keys.first { it.frame == 5 }.value)
        // Удаление ключа; последние ключи удалить нельзя (кривая без ключей бессмысленна).
        val trimmed = CurveMath.withoutKey(replaced, 5)
        assertEquals(2, trimmed.keys.size)
        val single = CurveMath.withoutKey(trimmed, 0)
        assertEquals(1, single.keys.size)
        // Последний ключ удалить нельзя: кривая без ключей бессмысленна.
        assertEquals(single, CurveMath.withoutKey(single, 10))
    }

    @Test fun nearestKeyFindsTheClosestFrame() {
        val curve = AnimationCurve(keys = listOf(CurveKey(0, 0f), CurveKey(6, 0.5f), CurveKey(12, 1f)))
        assertEquals(6, assertNotNull(CurveMath.nearestKey(curve, 7)).frame)
        assertEquals(12, assertNotNull(CurveMath.nearestKey(curve, 40)).frame)
        assertNull(CurveMath.nearestKey(AnimationCurve(), 3))
    }

    @Test fun modelStoresTheCurveInOneUndoStep() {
        val model = EditableSessionModel.starter(8, 8)
        assertNull(model.layerCurve(1))
        // По умолчанию непрозрачность слоя постоянная.
        assertEquals(1f, model.curveOpacity(1, 0))

        val curve = CurveMath.defaultCurve(0, 3, 0.5f)
        assertTrue(model.setLayerCurve(1, curve))
        assertEquals(curve, model.layerCurve(1))
        assertEquals(0.5f, model.curveOpacity(1, 2), 1e-3f)
        // Кривая попадает в снимок таймлайна (из него её читает панель редактора).
        assertEquals(curve, model.timelineSnapshot().curves[1])

        // Одна запись Undo на правку: Ctrl+Z снимает кривую целиком, Ctrl+Y возвращает.
        assertTrue(model.undoEdit()?.action is EditableSessionModel.EditAction.LayerCurve)
        assertNull(model.layerCurve(1))
        assertTrue(model.redoEdit() != null)
        assertEquals(curve, model.layerCurve(1))

        // Пустая кривая снимает анимацию слоя.
        assertTrue(model.setLayerCurve(1, null))
        assertNull(model.layerCurve(1))
        assertFalse(model.setLayerCurve(1, null), "повторное снятие — не операция")
        assertFalse(model.setLayerCurve(99, curve), "у несуществующего слоя кривой нет")
    }

    @Test fun defaultCurveStartsFlatAndRemembersTheRange() {
        val curve = CurveMath.defaultCurve(0, 24, 1f)
        assertEquals(2, curve.keys.size)
        assertEquals(24, curve.frameRange.last)
        assertEquals(1f..1f, curve.valueRange)
        assertEquals(1f, CurveMath.sample(curve, 12))
        // Слишком короткий диапазон растягивается хотя бы на один сегмент.
        assertEquals(2, CurveMath.defaultCurve(5, 5).keys.size)
    }
}
