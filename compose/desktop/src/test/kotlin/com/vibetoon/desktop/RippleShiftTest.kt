package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Шаг 1 «Группы рисунков»: план автоподтяжки (ripple shift) следующих кадров дорожки при
 * изменении длительности группы и атомарность операции на модели (один шаг Undo на длину + сдвиги).
 */
class RippleShiftTest {
    private fun span(start: Int, length: Int) = EditableSessionModel.CelSpan(1, start, length, true)

    @Test fun growingFirstGroupPullsFollowingCelsRight() {
        // Дорожка: [0..1] = 2 кадра, [2..3] = 2 кадра. Удлиняем первую группу до 4 кадров.
        val spans = listOf(span(0, 2), span(2, 2))
        val plan = assertNotNull(RippleShift.plan(spans, 0, 4, frameCount = 4))
        assertEquals(4, plan.newLength)
        assertEquals(1, plan.moves.size, "сдвигается только вторая группа")
        assertEquals(2, plan.moves.first().from)
        assertEquals(4, plan.moves.first().to)
        // Таймлайн должен вырасти: 4 кадра первой группы + 2 кадра второй.
        assertEquals(2, plan.framesToAppend)
        assertEquals(6, plan.lastCelEnd)
        assertEquals(0, plan.framesToTrim)
    }

    @Test fun shrinkingGroupPullsFollowingCelsLeft() {
        val spans = listOf(span(0, 4), span(4, 2))
        val plan = assertNotNull(RippleShift.plan(spans, 0, 2, frameCount = 6))
        assertEquals(1, plan.moves.size)
        assertEquals(4, plan.moves.first().from)
        assertEquals(2, plan.moves.first().to)
        assertEquals(0, plan.framesToAppend)
        assertEquals(4, plan.lastCelEnd, "после укорочения последний рисунок заканчивается на кадре 4")
        assertEquals(2, plan.framesToTrim, "пустой хвост 6-4 кадра подрезается")
    }

    @Test fun gapIsShrunkNotRemoved() {
        // Разрыв между рисунками не схлопывается полностью: сосед сдвигается ровно на delta.
        val spans = listOf(span(0, 1), span(5, 1))
        val plan = assertNotNull(RippleShift.plan(spans, 0, 2, frameCount = 8))
        assertEquals(6, plan.moves.first().to)
        assertEquals(0, plan.framesToAppend)
    }

    @Test fun movingRightAppliesMovesFromTheEndAndLeftFromTheStart() {
        val spans = listOf(span(0, 2), span(2, 1), span(3, 1), span(4, 1))
        val grow = assertNotNull(RippleShift.plan(spans, 0, 4, frameCount = 5))
        // При удлинении двигаем от дальнего к ближнему, чтобы не перетереть соседа.
        assertEquals(listOf(4, 3, 2), RippleShift.orderedMoves(grow).map { it.from })
        val shrink = assertNotNull(RippleShift.plan(spans, 0, 1, frameCount = 5))
        // При укорочении — от ближнего к дальнему, иначе кадр 2 затёр бы кадр 3.
        assertEquals(listOf(2, 3, 4), RippleShift.orderedMoves(shrink).map { it.from })
    }

    @Test fun lastGroupCanGrowWithoutMoves() {
        val spans = listOf(span(0, 1), span(1, 2))
        val plan = assertNotNull(RippleShift.plan(spans, 1, 3, frameCount = 3))
        assertTrue(plan.moves.isEmpty())
        assertEquals(4, plan.lastCelEnd)
        assertEquals(1, plan.framesToAppend)
    }

    @Test fun lengthIsClampedToOneFrameAndMaxFrames() {
        val spans = listOf(span(0, 2))
        // Меньше кадра длительность не бывает: запрос 0 → план на 1 кадр.
        assertEquals(1, assertNotNull(RippleShift.plan(spans, 0, 0, frameCount = 2)).newLength)
        // Больше MAX_FRAMES — тоже клампится.
        assertEquals(
            EditableSessionModel.MAX_FRAMES,
            assertNotNull(RippleShift.plan(spans, 0, EditableSessionModel.MAX_FRAMES + 500, frameCount = 2)).newLength,
        )
        assertNull(RippleShift.plan(emptyList(), 0, 2, frameCount = 2), "пустая дорожка")
        assertNull(RippleShift.plan(spans, 3, 2, frameCount = 2), "кадра 3 нет в дорожке")
    }

    @Test fun unchangedLengthProducesNoPlan() {
        val spans = listOf(span(0, 2), span(2, 1))
        assertNull(RippleShift.plan(spans, 0, 2, frameCount = 3), "длительность не менялась — операции нет")
    }

    @Test fun resizeIsOneUndoStepForLengthAndShifts() {
        val model = EditableSessionModel.starter(8, 8)
        // Два рисунка по одному кадру на первой дорожке: кадры 0 и 1.
        assertTrue(model.addBlankFrame())
        val before = model.timelineSnapshot()
        val layoutBefore = before.cels.getValue(1).map { it.start to it.length }
        assertEquals(listOf(0 to 1, 1 to 1), layoutBefore)

        assertTrue(model.resizeCelGroup(1, 0, 2))
        val grown = model.timelineSnapshot()
        // Длительность выросла, а следующий рисунок уехал с кадра 1 на кадр 2 без разрыва.
        assertEquals(listOf(0 to 2, 2 to 1), grown.cels.getValue(1).map { it.start to it.length })
        assertEquals(3, grown.frameCount)

        // Один Ctrl+Z возвращает и длину, и позиции сдвинутых кадров.
        assertTrue(model.undoTimeline())
        val restored = model.timelineSnapshot()
        assertEquals(layoutBefore, restored.cels.getValue(1).map { it.start to it.length })
        assertEquals(before.frameCount, restored.frameCount)
    }

    @Test fun stepCelLengthIsSingleFrameAndClampedAtOne() {
        val model = EditableSessionModel.starter(8, 8)
        assertTrue(model.stepCelGroupLength(1, 0, 1))
        assertEquals(2, model.celExposure(1, 0))
        assertTrue(model.stepCelGroupLength(1, 0, -1))
        assertEquals(1, model.celExposure(1, 0))
    }

    @Test fun shrinkingBelowOneFrameIsRefused() {
        val model = EditableSessionModel.starter(8, 8)
        // Длительность уже 1 кадр: дальнейшее укорочение — не операция, история не растёт.
        assertFalse(model.resizeCelGroup(1, 0, 0))
        assertFalse(model.stepCelGroupLength(1, 0, -1))
        assertEquals(1, model.celExposure(1, 0))
    }

    @Test fun undoRedoReproducesTheShiftedLayout() {
        val model = EditableSessionModel.starter(8, 8)
        assertTrue(model.addBlankFrame())
        val before = model.timelineSnapshot().cels.getValue(1).map { it.start to it.length }
        assertTrue(model.resizeCelGroup(1, 0, 3))
        val after = model.timelineSnapshot().cels.getValue(1).map { it.start to it.length }
        assertTrue(model.undoTimeline())
        assertTrue(model.redoTimeline())
        assertEquals(after, model.timelineSnapshot().cels.getValue(1).map { it.start to it.length })
        assertTrue(model.undoTimeline())
        assertEquals(before, model.timelineSnapshot().cels.getValue(1).map { it.start to it.length })
    }
}
