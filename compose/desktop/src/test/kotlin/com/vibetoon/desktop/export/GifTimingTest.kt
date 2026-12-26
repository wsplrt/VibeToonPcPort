package com.vibetoon.desktop.export

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Квантование задержек GIF (sprint 24).
 *
 * Первопричина бага sprint 23: `FrameExporter` отказывал в экспорте, если `100 % fps != 0`
 * («GIF FPS must divide 100»). Тесты ниже фиксируют две вещи: **никакой FPS из рабочего
 * диапазона не падает** и **средний FPS ролика остаётся заданным** — задержка лишь квантуется
 * к сантисекундам.
 */
internal class GifTimingTest {

    @Test
    fun arbitraryFpsNeverThrowsAndKeepsEveryDelayPositive() {
        // 12/24/30/48/60 — ровно те значения из отчёта, на которых экспорт раньше отказывал.
        for (fps in listOf(1, 2, 3, 5, 7, 10, 12, 15, 20, 24, 25, 29, 30, 48, 50, 59, 60)) {
            val delays = GifTiming.delaysCs(24, fps)
            assertEquals(24, delays.size, "$fps fps: по задержке на каждый кадр")
            assertTrue(delays.all { it >= GifTiming.MIN_DELAY_CS }, "$fps fps: задержка не меньше 1 cs")
            // Средний FPS не должен уезжать от заданного больше чем на полкадра на весь ролик.
            val average = GifTiming.averageFps(delays)
            assertTrue(
                kotlin.math.abs(average - fps) <= 0.6,
                "$fps fps: средний получился $average — расхождение больше допустимого",
            )
        }
    }

    @Test
    fun exactDivisorsKeepSingleDelayPerFrame() {
        for (fps in listOf(10, 20, 25, 50)) {
            val delays = GifTiming.delaysCs(30, fps)
            assertEquals(1, delays.distinct().size, "$fps fps: задержка одинаковая на всех кадрах")
            assertEquals(100 / fps, delays.first(), "$fps fps: задержка = 100 / fps")
            assertTrue(GifTiming.isExact(fps))
            assertNull(GifTiming.note(30, fps), "$fps fps: пометка об аппроксимации не нужна")
        }
    }

    @Test
    fun nonDivisorsSpreadTheRemainderInsteadOfClusteringIt() {
        // 30 FPS: 100/30 = 3.33 cs. Раньше — либо отказ, либо «3,3,3,…,4» одним хвостом.
        val delays = GifTiming.delaysCs(10, 30)
        assertEquals(setOf(3, 4), delays.toSet(), "30 fps: чередование 3 и 4 сантисекунд")
        assertEquals(3, delays[0])
        assertEquals(3, delays[1])
        assertEquals(3, delays[2])
        assertEquals(4, delays[3], "четвёрка приходит на четвёртом кадре, а не в хвосте")
        // Остаток не свален в конец: последняя задержка — не единственная «4».
        assertTrue(delays.count { it == 4 } >= 3, "30 fps: четвёрки распределены по ролику")
        // Сумма ровно такая, чтобы средний FPS совпал с заданным.
        assertEquals(33, delays.sum(), "10 кадров при 30 fps — 33 cs")
        assertTrue(kotlin.math.abs(GifTiming.averageFps(delays) - 30.0) < 0.5)
    }

    @Test
    fun sixtyFpsIsTwoCentisecondsPerFrame() {
        val delays = GifTiming.delaysCs(12, 60)
        assertTrue(delays.all { it == 2 }, "60 fps — 2 cs на кадр")
        assertEquals(0.0, kotlin.math.abs(GifTiming.averageFps(delays) - 60.0), 1e-9)
    }

    @Test
    fun noteExplainsApproximationAndMentionsAverageFps() {
        val note = assertNotNull(GifTiming.note(24, 24), "24 fps неделим — пометка обязательна")
        assertTrue(note.contains("24"), "пометка называет запрошенный FPS: $note")
        assertTrue(note.contains("cs"), "пометка объясняет квантование в сантисекундах: $note")
        assertTrue(note.contains("fps"), "пометка называет средний FPS: $note")
        // 12 fps: 8.33 cs — тоже аппроксимация, и она видна в логе.
        assertNotNull(GifTiming.note(24, 12))
    }

    @Test
    fun singleFrameAndTinyFpsStayWellDefined() {
        assertEquals(3, GifTiming.delaysCs(1, 30).single(), "один кадр при 30 fps — 3 cs")
        val slow = GifTiming.delaysCs(3, 1)
        assertTrue(slow.all { it == 100 }, "1 fps — 100 cs на кадр")
        assertTrue(kotlin.math.abs(GifTiming.averageFps(slow) - 1.0) < 1e-9)
    }
}
