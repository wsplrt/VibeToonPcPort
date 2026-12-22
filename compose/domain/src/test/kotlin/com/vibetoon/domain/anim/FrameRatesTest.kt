package com.vibetoon.domain.anim

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** MVP JVM subset of the e867fff6 FrameRatesTest; no playback or export integration claimed. */
class FrameRatesTest {
    @Test fun limitsAndParsing() {
        assertEquals(TimeFormat.MAX_FPS, FrameRates.MAX)
        assertEquals(1, FrameRates.clamp(-5)); assertEquals(120, FrameRates.clamp(500))
        assertEquals(37, FrameRates.clamp(37))
        assertEquals(1, FrameRates.parse("1")); assertEquals(120, FrameRates.parse(" 120 "))
        listOf("0", "121", "", "2x").forEach { assertNull(FrameRates.parse(it)) }
    }

    @Test fun presetsAndOptions() {
        assertTrue((FrameRates.PROJECT_PRESETS + FrameRates.EXPORT_PRESETS).all { it in 1..120 })
        assertEquals(FrameRates.PROJECT_PRESETS.sorted(), FrameRates.PROJECT_PRESETS)
        assertEquals(FrameRates.EXPORT_PRESETS.sorted(), FrameRates.EXPORT_PRESETS)
        val options = FrameRates.exportOptions(7)
        assertTrue(7 in options); assertEquals(options.distinct().sorted(), options)
        assertEquals(FrameRates.EXPORT_PRESETS, FrameRates.exportOptions(24))
        assertTrue(120 in FrameRates.exportOptions(500))
        assertTrue(FrameRates.gifOptions(60).all { it <= 50 })
        assertTrue(7 in FrameRates.gifOptions(7)); assertFalse(120 in FrameRates.gifOptions(120))
        assertEquals(50, FrameRates.defaultExport(120, gif = true))
    }

    @Test fun gifDelaysDoNotDriftForWholeSeconds() {
        for (fps in listOf(1, 7, 12, 15, 24, 25, 30, 33, 48, 50)) {
            assertEquals(100, (0 until fps).sumOf { FrameRates.gifDelayCs(it, fps) }, "fps $fps")
            assertTrue((0 until fps).all { FrameRates.gifDelayCs(it, fps) >= 2 })
        }
        assertEquals(listOf(4, 4, 5, 4, 4, 4), (0 until 6).map { FrameRates.gifDelayCs(it, 24) })
        assertEquals(2, FrameRates.gifDelayCs(0, 120))
    }

    @Test fun displayBounds() {
        assertTrue(FrameRates.exceedsDisplay(120, 60f))
        assertFalse(FrameRates.exceedsDisplay(120, 120f))
        assertEquals(90, FrameRates.shownPerSecond(120, 90f))
        assertEquals(60, FrameRates.shownPerSecond(120, Float.NaN))
    }

    @Test fun timeFormatBoundaries() {
        assertEquals(72_000, TimeFormat.MAX_DURATION_FRAMES)
        assertEquals(600, TimeFormat.maxSeconds(120))
        assertEquals("01:00:05", TimeFormat.format(1445, 24))
        assertEquals(1445, TimeFormat.parseDuration("01:00:05", 24))
        assertNull(TimeFormat.parseDuration("01:60:00", 24))
        assertNull(TimeFormat.parseDuration("01:00:24", 24))
        assertEquals(240, TimeFormat.reframe(120, 12, 24))
        assertEquals(72_000, TimeFormat.reframe(72_000, 1, 120))
    }

    @Test fun timelineMathDoesNotWrapBeforeClamping() {
        assertEquals(TimeFormat.MAX_DURATION_FRAMES, TimeFormat.reframe(Int.MAX_VALUE, 1, Int.MAX_VALUE))
        assertEquals(TimeFormat.MAX_DURATION_FRAMES, TimeFormat.reframe(72_000, 1, Int.MAX_VALUE))
        assertEquals(1, TimeFormat.reframe(Int.MIN_VALUE, 1, Int.MAX_VALUE))
        assertEquals(Int.MAX_VALUE, TimeFormat.parseDigits("995999", Int.MAX_VALUE))
        assertEquals(30, TimeFormat.parseDigits("106", 24))
        assertNull(TimeFormat.parseDuration("99999:59:59", Int.MAX_VALUE))
    }
}
