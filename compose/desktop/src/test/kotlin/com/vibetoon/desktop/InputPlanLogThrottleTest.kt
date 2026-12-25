package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Журнал режима ввода пишется **по смене режима**, а не по каждому вызову сеттера.
 *
 * Это и есть лечение спама `[input] ... ввод: ...` каждые 4–6 мс на EDT: пока режим тот
 * же, в журнал не уходит ничего; смена режима видна сразу; протяжка слайдера ограничена
 * интервалом, а последнее значение досылается один раз в начале штриха.
 *
 * Часы подставные (наносекунды передаются аргументом), поэтому тест стабилен на любом
 * раннере и не зависит от нагрузки.
 */
internal class InputPlanLogThrottleTest {

    private val interval = InputPlanLogThrottle.DEFAULT_INTERVAL_NANOS

    /** Хвост Taper выключен: ключи режима отличаются только EMA, как в проверке ниже. */
    private val noTaper = StrokeTaper(enabled = false)

    private val raw = StrokeInputSmoothing.resolve(false, 0f, StrokeInterpolation.OFF, noTaper).describe()

    private fun ema(strength: Float): String =
        StrokeInputSmoothing.resolve(true, strength, StrokeInterpolation.OFF, noTaper).describe()

    @Test
    fun repeatedSameModeIsNotLogged() {
        val throttle = InputPlanLogThrottle()
        assertTrue(throttle.submit(raw, 1_000L), "первая строка режима пишется сразу")
        // На каждый сэмпл пера приходит тот же режим — в журнал больше ничего не идёт.
        for (sample in 0 until 500) {
            assertFalse(throttle.submit(raw, 1_000L + sample * 5_000L), "тот же режим не пишется повторно")
        }
        assertEquals(raw, throttle.recorded())
        assertNull(throttle.pending(), "повтор того же режима не откладывается")
    }

    @Test
    fun modeChangeIsLoggedImmediatelyWhenTheIntervalHasPassed() {
        val throttle = InputPlanLogThrottle()
        assertTrue(throttle.submit(raw, 0L))
        assertTrue(throttle.submit(ema(0.65f), interval + 1L), "смена режима видна в журнале сразу")
        assertEquals(ema(0.65f), throttle.recorded())
    }

    @Test
    fun rapidChangesAreCoalescedIntoOnePendingLine() {
        val throttle = InputPlanLogThrottle()
        assertTrue(throttle.submit(raw, 0L))
        // Протяжка слайдера: режим меняется чаще интервала.
        assertFalse(throttle.submit(ema(0.40f), interval / 4))
        assertFalse(throttle.submit(ema(0.55f), interval / 2))
        assertFalse(throttle.submit(ema(0.70f), interval - 1L))
        assertEquals(ema(0.70f), throttle.pending(), "откладывается последний режим, а не очередь строк")
        // Начало штриха досылает ровно одну строку — тот режим, с которым рисуем.
        assertEquals(ema(0.70f), throttle.takePending(interval))
        assertNull(throttle.takePending(interval * 2), "второй раз досылать нечего")
        assertEquals(ema(0.70f), throttle.recorded())
    }

    @Test
    fun modeChangeAfterThePendingFlushIsLoggedAgain() {
        val throttle = InputPlanLogThrottle()
        assertTrue(throttle.submit(raw, 0L))
        assertFalse(throttle.submit(ema(0.5f), 1L))
        assertEquals(ema(0.5f), throttle.takePending(2L))
        assertTrue(throttle.submit(raw, interval * 2), "возврат к Off пишется как обычная смена режима")
        assertEquals(raw, throttle.recorded())
    }

    @Test
    fun rawModeIsOneStableKey() {
        // Off с любыми (даже невалидными) числами — один и тот же ключ: спама из-за Float нет.
        val keys = listOf(0f, -1f, 0.004f, Float.NaN, 0.01f)
            .map { strength ->
                StrokeInputSmoothing.resolve(true, strength, StrokeInterpolation.OFF, noTaper).describe()
            }
        assertEquals(1, keys.toSet().size, "порог MIN_STRENGTH: Off даёт одну и ту же строку режима")
        assertEquals(raw, keys.first(), "Off печатается как «raw»")
    }

    @Test
    fun defaultIntervalIsShortEnoughForAHumanAndLongEnoughForTheLog() {
        assertTrue(interval in 50_000_000L..500_000_000L, "интервал должен быть 50–500 мс, было $interval нс")
    }
}
