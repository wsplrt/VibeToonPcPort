package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Частота пере-презентации кольца кисти.
 *
 * Каждое движение пера заказывало `redrawCursorRing()`, а задача рабочего потока крутила до
 * 64 Present'ов подряд: рабочий поток был занят кольцом, оттиски штриха ждали — «кисть
 * отстаёт от пера». Теперь кольцо презентуется не чаще интервала, а пропущенный кадр
 * дожидается таймером.
 */
class CursorRingPolicyTest {
    @Test
    fun presentAllowedOnlyAfterTheInterval() {
        assertFalse(ringPresentAllowed(0))
        assertFalse(ringPresentAllowed(RING_MIN_PRESENT_NANOS - 1))
        assertTrue(ringPresentAllowed(RING_MIN_PRESENT_NANOS))
        assertTrue(ringPresentAllowed(RING_MIN_PRESENT_NANOS * 4))
    }

    @Test
    fun clockJumpBackwardsDoesNotFreezeTheRing() {
        assertTrue(ringPresentAllowed(-1))
        assertEquals(0, ringRetryDelayMillis(-1))
    }

    @Test
    fun zeroIntervalAlwaysAllowsPresent() {
        assertTrue(ringPresentAllowed(0, minIntervalNanos = 0))
        assertEquals(0, ringRetryDelayMillis(0, minIntervalNanos = 0))
    }

    @Test
    fun retryDelayCoversTheRemainingInterval() {
        // Сразу после Present ждём почти весь интервал.
        assertEquals(8, ringRetryDelayMillis(0))
        assertEquals(4, ringRetryDelayMillis(4_000_000))
        // Ровно интервал — повторять не нужно.
        assertEquals(0, ringRetryDelayMillis(RING_MIN_PRESENT_NANOS))
        // Задержка всегда в разумных пределах таймера (1..50 мс).
        assertEquals(1, ringRetryDelayMillis(RING_MIN_PRESENT_NANOS - 1))
        assertEquals(50, ringRetryDelayMillis(0, minIntervalNanos = 900_000_000))
    }

    @Test
    fun presentsPerTaskIsSmall() {
        // Ограничение задачи существует, чтобы кольцо не занимало рабочий поток целиком.
        assertTrue(RING_PRESENTS_PER_TASK in 1..8)
    }
}
