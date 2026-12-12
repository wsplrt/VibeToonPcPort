package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Очередь отложенных `Ctrl+Z` / `Ctrl+Y`: нажатия не теряются, пока занят обработчик
 * истории, и выполняются ровно в порядке нажатия (FIFO).
 */
internal class HistoryCommandQueueTest {
    @Test
    fun keepsOrderOfUndoAndRedoPresses() {
        val queue = HistoryCommandQueue()
        assertTrue(queue.push(redo = false))
        assertTrue(queue.push(redo = false))
        assertTrue(queue.push(redo = true))

        assertEquals(3, queue.size)
        assertEquals(false, queue.poll()?.redo)
        assertEquals(false, queue.poll()?.redo)
        assertEquals(true, queue.poll()?.redo)
        assertNull(queue.poll())
        assertTrue(queue.isEmpty)
    }

    @Test
    fun refusesMoreThanLimitAndKeepsEarlierPresses() {
        val queue = HistoryCommandQueue(limit = 2)
        assertTrue(queue.push(redo = false))
        assertTrue(queue.push(redo = true))
        assertFalse(queue.push(redo = false), "третье нажатие сверх предела не принимается")

        assertEquals(2, queue.size)
        assertEquals(false, queue.poll()?.redo)
        assertEquals(true, queue.poll()?.redo)
    }

    @Test
    fun clearDropsPendingPresses() {
        val queue = HistoryCommandQueue()
        queue.push(redo = false)
        queue.push(redo = false)
        queue.clear()

        assertTrue(queue.isEmpty)
        assertNull(queue.poll())
    }

    @Test
    fun canBeReusedAfterBeingDrained() {
        val queue = HistoryCommandQueue(limit = 1)
        assertTrue(queue.push(redo = false))
        assertEquals(false, queue.poll()?.redo)
        // После разбора очередь снова принимает нажатия: она живёт весь сеанс превью.
        assertTrue(queue.push(redo = true))
        assertEquals(true, queue.poll()?.redo)
    }
}
