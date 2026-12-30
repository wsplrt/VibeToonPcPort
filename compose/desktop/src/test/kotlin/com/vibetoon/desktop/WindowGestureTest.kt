package com.vibetoon.desktop

import java.awt.Point
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Спринт 20, п.1: стартовый экран не должен упираться в Skia-Present на EDT во время жеста.
 *
 * Две части механизма проверяются здесь: признак «идёт жест окна» и ограничитель частоты
 * записей геометрии окна (каждая запись — relayout Compose и Present на EDT).
 */
class WindowGestureTest {
    @Test fun geometryBurstKeepsLastPositionAndBoundsTheNumberOfWrites() {
        for (interval in listOf(WINDOW_GEOMETRY_MIN_INTERVAL_NANOS, START_GEOMETRY_INTERVAL_NANOS)) {
            var now = 0L
            var latest = -1
            var scheduled: (() -> Unit)? = null
            val throttle = WindowGeometryThrottle(
                apply = { location, _ -> latest = checkNotNull(location).x },
                minIntervalNanos = interval, clock = { now },
                schedule = { _, callback -> scheduled = callback },
            )
            repeat(1000) { i ->
                now = i * 1_000_000L
                throttle.submit(location = Point(i, 0))
            }
            throttle.flush()
            scheduled?.invoke()
            assertEquals(999, latest)
            assertTrue(throttle.applied <= if (interval == START_GEOMETRY_INTERVAL_NANOS) 33 else 64)
        }
    }

    @Test fun gestureStateTogglesAndResets() {
        WindowGestureState.resetForTest()
        assertFalse(WindowGestureState.active)
        WindowGestureState.begin(1)
        assertTrue(WindowGestureState.active)
        assertEquals(1, WindowGestureState.lastKind)
        WindowGestureState.end()
        assertFalse(WindowGestureState.active)
        WindowGestureState.begin(2)
        assertEquals(2, WindowGestureState.lastKind)
        WindowGestureState.resetForTest()
        assertFalse(WindowGestureState.active)
        assertEquals(0, WindowGestureState.lastKind)
    }

    @Test fun geometryIsDueOnlyAfterTheFrameInterval() {
        assertFalse(windowGeometryDue(0, 8_000_000))
        assertFalse(windowGeometryDue(7_999_999, 8_000_000))
        assertTrue(windowGeometryDue(8_000_000, 8_000_000))
        assertTrue(windowGeometryDue(50_000_000, 8_000_000))
        // Часы ушли назад — не залипаем навсегда в ожидании.
        assertTrue(windowGeometryDue(-1, 8_000_000))
        // Отключённый интервал (тесты/диагностика) — применяем сразу.
        assertTrue(windowGeometryDue(0, 0))
    }

    @Test fun retryDelayRoundsUpAndStaysBounded() {
        assertEquals(0, windowGeometryRetryMillis(8_000_000, 8_000_000))
        assertEquals(0, windowGeometryRetryMillis(9_000_000, 8_000_000))
        assertEquals(1, windowGeometryRetryMillis(7_999_999, 8_000_000))
        assertEquals(4, windowGeometryRetryMillis(4_000_000, 8_000_000))
        // Никогда не просим больше 50 мс: жест не должен «отставать» от курсора.
        assertEquals(50, windowGeometryRetryMillis(0, 5_000_000_000))
    }

    @Test fun throttleAppliesFirstAndCoalescesTheRest() {
        var now = 0L
        val applied = mutableListOf<String>()
        val scheduled = mutableListOf<Pair<Int, () -> Unit>>()
        val throttle = WindowGeometryThrottle(
            apply = { location, bounds ->
                applied += if (bounds != null) "b:${bounds.x},${bounds.y}" else "l:${location?.x},${location?.y}"
            },
            minIntervalNanos = 8_000_000,
            clock = { now },
            schedule = { delay, action -> scheduled += delay to action },
        )
        // Первое событие применяется сразу: окно обязано сдвинуться без задержки.
        throttle.submit(location = Point(10, 20))
        assertEquals(listOf("l:10,20"), applied)
        assertEquals(1, throttle.applied)

        // Внутри интервала — только отложенное значение и один таймер.
        now = 2_000_000
        throttle.submit(location = Point(11, 21))
        throttle.submit(location = Point(12, 22))
        assertEquals(1, applied.size)
        assertEquals(2, throttle.coalesced)
        assertEquals(1, scheduled.size)
        assertEquals(6, scheduled.single().first)

        // Таймер срабатывает — применяется последнее значение, а не первое отложенное.
        now = 8_000_000
        scheduled.single().second()
        assertEquals(listOf("l:10,20", "l:12,22"), applied)
        assertEquals(2, throttle.applied)
    }

    @Test fun flushAppliesPendingImmediatelyAndKeepsBoundsShape() {
        var now = 0L
        val applied = mutableListOf<String>()
        val throttle = WindowGeometryThrottle(
            apply = { location, bounds ->
                applied += if (bounds != null) "b:${bounds.width}x${bounds.height}" else "l:${location?.x}"
            },
            minIntervalNanos = 8_000_000,
            clock = { now },
            schedule = { _, _ -> /* таймер не нужен: конец жеста вызывает flush */ },
        )
        throttle.submit(bounds = Rectangle(0, 0, 1024, 720))
        now = 1_000_000
        throttle.submit(bounds = Rectangle(0, 0, 1100, 730))
        throttle.submit(bounds = Rectangle(0, 0, 1200, 740))
        throttle.flush()
        assertEquals(listOf("b:1024x720", "b:1200x740"), applied)
        // После flush отложенного не остаётся — повторный вызов ничего не пишет.
        throttle.flush()
        assertEquals(2, applied.size)
    }
}
