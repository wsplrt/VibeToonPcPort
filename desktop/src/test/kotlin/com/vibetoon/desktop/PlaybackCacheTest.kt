package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Шаг 2б «Play Resolution»: кэш подготовленных композитных кадров. Ключ включает ревизию
 * содержимого и размер кадра, поэтому правка (или смена качества) не отдаёт устаревший кадр,
 * а повторный проход цикла Play не пересобирает уже посчитанное.
 */
class PlaybackCacheTest {
    private fun cache(bytes: Int = 100, budget: Long = 1_000L) =
        PlaybackFrameCache<String>(maxBytes = budget, bytesOf = { bytes.toLong() })

    @Test fun storesAndReturnsFramesWithinTheSameRevision() {
        val cache = cache()
        cache.put(3, revision = 7L, width = 100, height = 50, value = "frame3")
        assertEquals("frame3", cache.get(3, 7L, 100, 50))
        assertEquals(1, cache.size)
        // Другая ревизия — другой ключ: содержимое менялось, кадр недействителен.
        assertNull(cache.get(3, 8L, 100, 50))
        // Другой размер (смена качества Play) — тоже другой кадр.
        assertNull(cache.get(3, 7L, 50, 25))
    }

    @Test fun evictsLeastRecentlyUsedFrameWhenTheBudgetIsFull() {
        val cache = cache(bytes = 100, budget = 300)
        cache.put(0, 1L, 10, 10, "a")
        cache.put(1, 1L, 10, 10, "b")
        cache.put(2, 1L, 10, 10, "c")
        assertEquals(3, cache.size)
        // Кадр 0 переиспользуется, поэтому при переполнении должен уйти кадр 1.
        assertEquals("a", cache.get(0, 1L, 10, 10))
        cache.put(3, 1L, 10, 10, "d")
        assertEquals(3, cache.size)
        assertEquals("a", cache.get(0, 1L, 10, 10))
        assertNull(cache.get(1, 1L, 10, 10))
        assertEquals("c", cache.get(2, 1L, 10, 10))
        assertEquals("d", cache.get(3, 1L, 10, 10))
    }

    @Test fun frameLargerThanTheBudgetIsNotCached() {
        val cache = PlaybackFrameCache<String>(maxBytes = 150, bytesOf = { 200L })
        cache.put(0, 1L, 10, 10, "huge")
        assertEquals(0, cache.size)
        assertNull(cache.get(0, 1L, 10, 10))
    }

    @Test fun oneEditInvalidatesOnlyThatFrame() {
        val cache = cache()
        cache.put(0, 1L, 10, 10, "a")
        cache.put(1, 1L, 10, 10, "b")
        cache.invalidate(0)
        assertNull(cache.get(0, 1L, 10, 10))
        assertEquals("b", cache.get(1, 1L, 10, 10))
    }

    @Test fun invalidateAllDropsEverythingAndFreesBytes() {
        val cache = cache(bytes = 100, budget = 1_000)
        for (frame in 0 until 4) cache.put(frame, 1L, 10, 10, "f$frame")
        assertTrue(cache.retainedBytes > 0)
        cache.invalidateAll()
        assertEquals(0, cache.size)
        assertEquals(0, cache.retainedBytes)
    }

    @Test fun overwritingTheSameKeyDoesNotGrowTheCache() {
        val cache = cache(bytes = 100, budget = 1_000)
        cache.put(2, 1L, 10, 10, "old")
        cache.put(2, 1L, 10, 10, "new")
        assertEquals(1, cache.size)
        assertEquals("new", cache.get(2, 1L, 10, 10))
        assertEquals(100, cache.retainedBytes)
    }

    @Test fun playResolutionScalesTheHostSize() {
        // Play Resolution — множитель размера кадра хоста: 75 % и 50 % уменьшают буфер.
        assertEquals(1.0f, PlayResolution.AUTO.scale)
        assertEquals(0.75f, PlayResolution.P75.scale)
        assertEquals(0.5f, PlayResolution.P50.scale)
        assertEquals(PlayResolution.P50, PlayResolution.fromLabel("50%"))
        assertEquals(PlayResolution.AUTO, PlayResolution.fromLabel("нет такого"))
        assertEquals(PlayResolution.AUTO, PlayResolution.fromLabel(null))
        assertTrue(PlayResolution.entries.map { it.label }.containsAll(listOf("Auto", "75%", "50%")))
    }
}
