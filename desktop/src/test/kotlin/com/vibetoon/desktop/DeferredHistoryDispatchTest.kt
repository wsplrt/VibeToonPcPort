package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Отложенные `Undo`/`Redo`: команда обязана либо выполниться сразу, либо дождаться
 * готовности истории и выполниться потом — но не пропасть.
 *
 * Раньше (лог раунда 23) `Ctrl+Z` до готовности документа писал «превью ещё создаётся —
 * команда отложена», очередь никто не разбирал, и отмена не происходила никогда.
 */
internal class DeferredHistoryDispatchTest {
    @Test
    fun executesImmediatelyWhenTargetIsReady() {
        val dispatch = DeferredHistoryDispatch()
        val applied = mutableListOf<ActionId>()
        val outcome = dispatch.submit(ActionId.UNDO) { applied += it; true }

        assertEquals(DeferredHistoryDispatch.Outcome.EXECUTED, outcome)
        assertEquals(listOf(ActionId.UNDO), applied)
        assertEquals(0, dispatch.pending)
    }

    @Test
    fun defersAndAppliesLaterInPressOrder() {
        val dispatch = DeferredHistoryDispatch()
        val applied = mutableListOf<ActionId>()
        var ready = false
        val run: (ActionId) -> Boolean = { if (ready) { applied += it; true } else false }

        assertEquals(DeferredHistoryDispatch.Outcome.DEFERRED, dispatch.submit(ActionId.UNDO, run))
        assertEquals(DeferredHistoryDispatch.Outcome.DEFERRED, dispatch.submit(ActionId.UNDO, run))
        assertEquals(DeferredHistoryDispatch.Outcome.DEFERRED, dispatch.submit(ActionId.REDO, run))
        assertEquals(3, dispatch.pending)
        assertTrue(applied.isEmpty())

        ready = true
        assertEquals(3, dispatch.drain(run))
        assertEquals(listOf(ActionId.UNDO, ActionId.UNDO, ActionId.REDO), applied)
        assertTrue(dispatch.isEmpty)
    }

    @Test
    fun drainKeepsOrderWhenTargetBecomesBusyAgain() {
        val dispatch = DeferredHistoryDispatch()
        val applied = mutableListOf<ActionId>()
        var budget = 0
        val run: (ActionId) -> Boolean = {
            if (budget > 0) { budget--; applied += it; true } else false
        }
        repeat(3) { dispatch.submit(ActionId.UNDO, run) }
        assertEquals(3, dispatch.pending)

        budget = 1
        assertEquals(1, dispatch.drain(run))
        assertEquals(listOf(ActionId.UNDO), applied)
        assertEquals(2, dispatch.pending, "невыполненные команды остаются в очереди, а не теряются")
    }

    @Test
    fun reportsDroppedCommandWhenQueueIsFull() {
        val dispatch = DeferredHistoryDispatch(DeferredActionQueue(limit = 2))
        val never: (ActionId) -> Boolean = { false }
        assertEquals(DeferredHistoryDispatch.Outcome.DEFERRED, dispatch.submit(ActionId.UNDO, never))
        assertEquals(DeferredHistoryDispatch.Outcome.DEFERRED, dispatch.submit(ActionId.UNDO, never))
        assertEquals(DeferredHistoryDispatch.Outcome.DROPPED, dispatch.submit(ActionId.UNDO, never))
        assertEquals(2, dispatch.pending)
    }

    @Test
    fun clearDropsCommandsOfPreviousDocument() {
        val dispatch = DeferredHistoryDispatch()
        dispatch.submit(ActionId.REDO) { false }
        dispatch.clear()
        assertTrue(dispatch.isEmpty)
        assertEquals(0, dispatch.drain { true })
    }
}
