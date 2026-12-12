package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Отложенные команды до готовности превью: `Ctrl+Z`, нажатый до создания окна/модели,
 * не должен пропадать и не должен превращаться в ложное «превью ещё не создано».
 */
internal class DeferredActionQueueTest {
    @Test
    fun keepsPressOrderUntilPreviewIsReady() {
        val queue = DeferredActionQueue()
        assertTrue(queue.push(ActionId.UNDO))
        assertTrue(queue.push(ActionId.UNDO))
        assertTrue(queue.push(ActionId.REDO))

        assertEquals(3, queue.size)
        assertEquals(ActionId.UNDO, queue.poll())
        assertEquals(ActionId.UNDO, queue.poll())
        assertEquals(ActionId.REDO, queue.poll())
        assertNull(queue.poll())
    }

    @Test
    fun limitProtectsFromStuckKey() {
        val queue = DeferredActionQueue(limit = 2)
        assertTrue(queue.push(ActionId.UNDO))
        assertTrue(queue.push(ActionId.UNDO))
        assertFalse(queue.push(ActionId.UNDO))
        assertEquals(2, queue.size)
    }

    @Test
    fun commandsDoNotLeakIntoNextPreview() {
        val queue = DeferredActionQueue()
        queue.push(ActionId.UNDO)
        queue.clear()
        assertTrue(queue.isEmpty)
        assertNull(queue.poll())
    }
}
