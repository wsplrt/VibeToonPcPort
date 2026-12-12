package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Политика ресайза: во время перетаскивания окна кадр не пересчитывается, а пере-презентуется
 * (DXGI растягивает готовый back buffer); полный путь — когда размер устоялся, но не позже
 * потолка ожидания, чтобы картинка не «замерзала».
 */
internal class ResizeSmoothingTest {
    private val ms = 1_000_000L
    private val now = 10_000 * ms

    private fun decide(
        lastSizeChange: Long,
        gestureStart: Long,
        interactiveUntil: Long,
        presentMode: Boolean = true,
        hasFrame: Boolean = true,
        sizeChanged: Boolean = true,
    ) = ResizeSmoothing.decide(
        nowNanos = now,
        lastSizeChangeNanos = lastSizeChange,
        gestureStartNanos = gestureStart,
        interactiveUntilNanos = interactiveUntil,
        presentMode = presentMode,
        hasFrame = hasFrame,
        sizeChanged = sizeChanged,
    )

    @Test
    fun unchangedSizeWithoutGestureRenders() {
        assertEquals(
            ResizeSmoothing.Action.RENDER,
            decide(lastSizeChange = now, gestureStart = 0L, interactiveUntil = 0L, sizeChanged = false),
        )
    }

    @Test
    fun movingWindowDuringGestureRepresentsInsteadOfFullFrame() {
        // Перетаскивание окна: размер не меняется, но полный кадр всё равно не считается.
        assertEquals(
            ResizeSmoothing.Action.PRESENT_CACHED,
            decide(lastSizeChange = now, gestureStart = now - 100 * ms, interactiveUntil = now + 200 * ms, sizeChanged = false),
        )
        assertEquals(
            ResizeSmoothing.Action.DEFER,
            decide(
                lastSizeChange = now,
                gestureStart = now - 100 * ms,
                interactiveUntil = now + 200 * ms,
                presentMode = false,
                sizeChanged = false,
            ),
        )
    }

    @Test
    fun duringDragWithPresentModeWeOnlyRepresent() {
        assertEquals(
            ResizeSmoothing.Action.PRESENT_CACHED,
            decide(lastSizeChange = now - 10 * ms, gestureStart = now - 200 * ms, interactiveUntil = now + 200 * ms),
        )
    }

    @Test
    fun withoutPresentModeDuringDragWeDefer() {
        assertEquals(
            ResizeSmoothing.Action.DEFER,
            decide(
                lastSizeChange = now - 10 * ms,
                gestureStart = now - 200 * ms,
                interactiveUntil = now + 200 * ms,
                presentMode = false,
            ),
        )
    }

    @Test
    fun dragWithoutFrameFallsBackToDefer() {
        assertEquals(
            ResizeSmoothing.Action.DEFER,
            decide(
                lastSizeChange = now - 10 * ms,
                gestureStart = now - 200 * ms,
                interactiveUntil = now + 200 * ms,
                hasFrame = false,
            ),
        )
    }

    @Test
    fun longGestureBreaksDeferralCeiling() {
        // Жест тянется дольше MAX_DEFER_MILLIS: кадр обязан обновиться полностью.
        assertEquals(
            ResizeSmoothing.Action.RENDER,
            decide(
                lastSizeChange = now - 5 * ms,
                gestureStart = now - (ResizeSmoothing.MAX_DEFER_MILLIS + 50) * ms,
                interactiveUntil = now + 200 * ms,
            ),
        )
    }

    @Test
    fun settledSizeRendersFully() {
        assertEquals(
            ResizeSmoothing.Action.RENDER,
            decide(lastSizeChange = now - 400 * ms, gestureStart = 0L, interactiveUntil = 0L),
        )
    }

    @Test
    fun unknownSizeChangeTimestampCountsAsSettled() {
        // firstSizeChange == 0 (первый кадр): считаем размер устоявшимся, кадр делаем сразу.
        assertEquals(ResizeSmoothing.Action.RENDER, decide(lastSizeChange = 0L, gestureStart = 0L, interactiveUntil = 0L))
    }

    @Test
    fun millisBetweenHandlesZero() {
        assertEquals(Long.MAX_VALUE / 2, ResizeSmoothing.millisBetween(0L, 123L))
        assertEquals(120L, ResizeSmoothing.millisBetween(1_000 * ms, 1_120 * ms))
    }
}
