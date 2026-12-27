package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Маршрутизация `Ctrl+Z` / `Ctrl+Y` (sprint 28).
 *
 * Проверяются правила приоритета, граничные случаи фокуса/режима и то, что отмена параметров
 * возвращает **байт-в-байт** прежнее состояние (а не «примерно то же»).
 */
internal class UndoRoutingTest {

    private class Clock(var now: Long = 1_000L) : () -> Long {
        override fun invoke(): Long = now
        fun advance(ms: Long) { now += ms }
    }

    private fun payloadsWithShift(shift: Float) =
        EditPayloads.EMPTY.withTransform(0, TransformState(translateX = shift, translateY = 0f, scaleX = 1f, scaleY = 1f, rotationDeg = 0f))

    @Test
    fun nothingToUndoReturnsNull() {
        val router = UndoRouter()
        assertNull(router.decide(canUndoStroke = false, canUndoParams = false))
        assertTrue(router.describe(null, undo = true).contains(UndoReason.NOTHING.text))
    }

    @Test
    fun paramEditBeatsOlderStroke() {
        val clock = Clock()
        val router = UndoRouter(clock)
        router.noteStrokeCommit()
        clock.advance(100)
        router.noteParamCommit()
        val decision = assertNotNull(router.decide(canUndoStroke = true, canUndoParams = true))
        assertEquals(UndoStack.PARAMS, decision.stack)
        assertEquals(UndoReason.PARAMS_NEWER, decision.reason)
    }

    @Test
    fun strokeAfterParamsIsUndoneFirst() {
        val clock = Clock()
        val router = UndoRouter(clock)
        router.noteParamCommit()
        clock.advance(100)
        router.noteStrokeCommit()
        val decision = assertNotNull(router.decide(canUndoStroke = true, canUndoParams = true))
        assertEquals(UndoStack.STROKE, decision.stack)
        assertEquals(UndoReason.STROKE_NEWER, decision.reason)
    }

    @Test
    fun activeEditToolPrefersParamsEvenAfterStroke() {
        val clock = Clock()
        val router = UndoRouter(clock)
        router.noteStrokeCommit()
        clock.advance(100)
        router.noteEditMode(true)
        val decision = assertNotNull(router.decide(canUndoStroke = true, canUndoParams = true))
        assertEquals(UndoStack.PARAMS, decision.stack)
        assertEquals(UndoReason.EDIT_MODE, decision.reason)
        // Без правок параметров тот же режим отдаёт штрихи: отменять «нечего» нельзя.
        val fallback = assertNotNull(router.decide(canUndoStroke = true, canUndoParams = false))
        assertEquals(UndoStack.STROKE, fallback.stack)
    }

    @Test
    fun paramsOnlyAndStrokeOnlyBothRoute() {
        val router = UndoRouter()
        assertEquals(UndoStack.PARAMS, assertNotNull(router.decide(canUndoStroke = false, canUndoParams = true)).stack)
        assertEquals(UndoStack.STROKE, assertNotNull(router.decide(canUndoStroke = true, canUndoParams = false)).stack)
    }

    @Test
    fun decisionLogIsThrottledButReportsChanges() {
        val clock = Clock()
        val log = UndoDecisionLog(minIntervalMs = 1_000L, clock = clock)
        assertTrue(log.shouldLog("отмена → параметры"))
        clock.advance(100)
        assertTrue(!log.shouldLog("отмена → параметры"), "повтор в пределах интервала не пишется")
        clock.advance(1_000)
        assertTrue(log.shouldLog("отмена → параметры"), "через интервал повтор допустим")
        clock.advance(10)
        assertTrue(log.shouldLog("повтор → штрихи"), "смена решения пишется всегда")
    }

    @Test
    fun paramHistoryRestoresBytesExactly() {
        val history = EditHistory()
        val before = payloadsWithShift(12.5f)
        val after = payloadsWithShift(37.25f)
        assertTrue(history.push("Transform @ 0", before, after))
        assertTrue(history.canUndo)

        val undoBytes = assertNotNull(history.undo())
        assertContentEquals(EditPayloadsCodec.encode(before), undoBytes)
        assertEquals(12.5f, assertNotNull(history.restore(undoBytes)).transformAt(0)?.translateX)

        val redoBytes = assertNotNull(history.redo())
        assertContentEquals(EditPayloadsCodec.encode(after), redoBytes)
        assertEquals(37.25f, assertNotNull(history.restore(redoBytes)).transformAt(0)?.translateX)
        // После отмены и повтора стек снова в исходном положении: счётчики не разъезжаются.
        assertEquals(1, history.undoDepth)
        assertEquals(0, history.redoDepth)
    }

    @Test
    fun identicalPushDoesNotGrowHistory() {
        val history = EditHistory()
        val payloads = payloadsWithShift(5f)
        assertTrue(!history.push("Transform @ 0", payloads, payloads.copy()), "жест без изменений не пишется")
        assertEquals(0, history.undoDepth)
    }
}
