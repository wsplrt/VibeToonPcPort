package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Переполнение очереди событий пера больше не отменяет штрих.
 *
 * Раньше `pointerCallbacks > 128` вызывало `cancelMouseStroke()`: нативный CANCEL возвращал
 * пиксели «до нажатия», и длинная линия исчезала с холста целиком. Теперь промежуточные
 * движения коалесцируются, а границы штриха проходят всегда.
 */
class PointerOverflowPolicyTest {
    @Test
    fun queueBelowLimitDispatchesEverything() {
        for (phase in 0..4) {
            assertEquals(
                PointerOverflowAction.DISPATCH,
                pointerOverflowAction(pending = 0, phase = phase),
                "фаза $phase при пустой очереди",
            )
            assertEquals(
                PointerOverflowAction.DISPATCH,
                pointerOverflowAction(pending = POINTER_PENDING_LIMIT, phase = phase),
                "фаза $phase ровно на пороге",
            )
        }
    }

    @Test
    fun movesAreCoalescedWhenTheQueueIsFull() {
        assertEquals(
            PointerOverflowAction.COALESCE,
            pointerOverflowAction(pending = POINTER_PENDING_LIMIT + 1, phase = POINTER_PHASE_MOVE),
        )
        assertEquals(
            PointerOverflowAction.COALESCE,
            pointerOverflowAction(pending = 4_096, phase = POINTER_PHASE_HOVER),
        )
        // Неизвестная фаза тоже не должна превращаться в отмену штриха.
        assertEquals(
            PointerOverflowAction.COALESCE,
            pointerOverflowAction(pending = 200, phase = 99),
        )
    }

    @Test
    fun strokeBoundariesAlwaysPassThrough() {
        val overflow = POINTER_PENDING_LIMIT * 8
        assertEquals(PointerOverflowAction.FORCE_DISPATCH,
            pointerOverflowAction(pending = overflow, phase = POINTER_PHASE_DOWN))
        assertEquals(PointerOverflowAction.FORCE_DISPATCH,
            pointerOverflowAction(pending = overflow, phase = POINTER_PHASE_UP))
        assertEquals(PointerOverflowAction.FORCE_DISPATCH,
            pointerOverflowAction(pending = overflow, phase = POINTER_PHASE_CANCEL))
    }

    @Test
    fun zeroOrNegativeLimitFallsBackToDefault() {
        // Ошибочный ноль в конфигурации не должен выключать защиту от переполнения.
        assertEquals(
            PointerOverflowAction.FORCE_DISPATCH,
            pointerOverflowAction(pending = POINTER_PENDING_LIMIT + 1, phase = POINTER_PHASE_UP, limit = 0),
        )
        assertEquals(
            PointerOverflowAction.COALESCE,
            pointerOverflowAction(pending = POINTER_PENDING_LIMIT + 1, phase = POINTER_PHASE_MOVE, limit = -5),
        )
    }

    @Test
    fun stuckStrokeIsFinishedRatherThanCancelled() {
        // Пауза «подумать» с зажатым пером: штрих завершается, пиксели остаются.
        assertEquals(StuckStrokeAction.FINISH, stuckStrokeAction(strokeDown = true, idleNanos = STUCK_STROKE_NANOS))
        assertEquals(
            StuckStrokeAction.FINISH,
            stuckStrokeAction(strokeDown = true, idleNanos = STUCK_STROKE_NANOS * 10),
        )
        // Свежие события и отсутствие штриха — делать нечего.
        assertEquals(StuckStrokeAction.NONE, stuckStrokeAction(strokeDown = true, idleNanos = 1_000_000L))
        assertEquals(StuckStrokeAction.NONE, stuckStrokeAction(strokeDown = false, idleNanos = STUCK_STROKE_NANOS * 10))
        // Нулевой лимит трактуется как значение по умолчанию, а не «завершать всегда».
        assertEquals(
            StuckStrokeAction.NONE,
            stuckStrokeAction(strokeDown = true, idleNanos = 1_000_000L, limitNanos = 0),
        )
    }
}
