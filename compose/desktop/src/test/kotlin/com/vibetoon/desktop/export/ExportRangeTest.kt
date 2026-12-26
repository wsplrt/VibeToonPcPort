package com.vibetoon.desktop.export

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Диапазон кадров для экспорта (sprint 24).
 *
 * Диапазон приходит из диалога, то есть может быть каким угодно: «от 30 до 5», «до 9999»,
 * «отрицательный». Тест фиксирует правило: любая граница зажимается по таймлайну, порядок
 * восстанавливается, а пустого списка кадров не получается — иначе экспорт молча писал бы
 * пустой файл.
 */
internal class ExportRangeTest {

    @Test
    fun defaultsCoverTheWholeClip() {
        assertEquals(ExportFrameRange(0, 30), ExportFrameRange.full(31))
        assertEquals(ExportFrameRange(0, 0), ExportFrameRange.full(0), "пустой ролик — один кадр 0")
        assertEquals(ExportFrameRange(0, 30), ExportFrameRange.resolve(null, 31), "null — весь ролик")
        assertTrue(ExportFrameRange.resolve(null, 31).isFull)
    }

    @Test
    fun outOfBoundsAreClampedNotDropped() {
        assertEquals(ExportFrameRange(9, 9), ExportFrameRange(30, 9999).clampedTo(10))
        assertEquals(ExportFrameRange(0, 9), ExportFrameRange(-5, 9).clampedTo(10))
        assertEquals(ExportFrameRange(4, 4), ExportFrameRange(4, 4).clampedTo(50))
    }

    @Test
    fun reversedRangeIsSwappedInsteadOfBecomingEmpty() {
        val resolved = ExportFrameRange(30, 5).clampedTo(40)
        assertEquals(ExportFrameRange(5, 30), resolved, "границы меняются местами, а не схлопываются")
        assertEquals(26, resolved.count)
        assertTrue(resolved.indices().first() <= resolved.indices().last())
    }

    @Test
    fun steppersKeepTheRangeInsideTheTimeline() {
        val start = ExportFrameRange(3, 7)
        assertEquals(ExportFrameRange(2, 7), start.withFrom(2, 40))
        assertEquals(ExportFrameRange(0, 7), start.withFrom(-10, 40), "«от» не уходит ниже нуля")
        assertEquals(ExportFrameRange(3, 8), start.withTo(8, 40))
        assertEquals(ExportFrameRange(3, 5), start.withTo(5, 40))
        assertEquals(ExportFrameRange(3, 3), start.withTo(0, 40), "«до» не становится меньше «от»")
        assertEquals(ExportFrameRange(3, 39), start.withTo(999, 40), "«до» не выходит за таймлайн")
    }

    @Test
    fun summaryIsHumanReadableAndOneBased() {
        assertEquals("кадры 1–31 (31 из 31)", ExportFrameRange.full(31).summary(31))
        assertEquals("кадры 6–10 (5 из 31)", ExportFrameRange(5, 9).summary(31))
        // За краем таймлайна подпись показывает то, что реально попадёт в файл.
        assertEquals("кадры 1–31 (31 из 31)", ExportFrameRange(0, 900).summary(31))
    }

    @Test
    fun singleFrameRangeIsNotFull() {
        val one = ExportFrameRange(7, 7)
        assertEquals(1, one.count)
        assertFalse(one.isFull)
        assertEquals(listOf(7), one.indices().toList())
    }
}
