package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

internal class DpiViewportTest {
    @Test
    fun convertsLogicalSizeAtCommonDpiScales() {
        assertEquals(640, DpiViewport.physicalPixels(640, 1.0))
        assertEquals(960, DpiViewport.physicalPixels(640, 1.5))
        assertEquals(1280, DpiViewport.physicalPixels(640, 2.0))
    }

    @Test
    fun emptyExtentStaysEmptyAndDoesNotBecomeOnePixelViewport() {
        assertEquals(0, DpiViewport.physicalPixels(0, 2.0))
        assertEquals(0, DpiViewport.physicalPixels(-20, 1.5))
    }

    @Test
    fun invalidScaleFallsBackAndLargeExtentIsBounded() {
        assertEquals(20, DpiViewport.physicalPixels(20, Double.NaN))
        assertEquals(DpiViewport.MAX_SIDE, DpiViewport.physicalPixels(20_000, 2.0))
    }
}
