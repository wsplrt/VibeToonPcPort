package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** HSV picker: the hue chosen on the ring survives every saturation/value edit and grey sample. */
class StudioColorTest {
    private val hue = 212f

    @Test fun saturationAndValueEditsKeepTheChosenHue() {
        val base = StudioColor(hue, 1f, 1f)
        // The square only ever copies saturation/value onto the newest colour state.
        assertEquals(hue, base.copy(saturation = 0f).hue, 1e-4f)
        assertEquals(hue, base.copy(value = 0f).hue, 1e-4f)
        assertEquals(hue, base.copy(saturation = 0f, value = 0f).hue, 1e-4f)
        assertEquals(0f, base.copy(saturation = 0f).saturation, 1e-4f)
        // Round-tripping through RGB is only used for hex/RGB/eyedropper input, never for the square.
        assertEquals(hue, StudioColor.fromRgb(0, 0, 0).withHueFallback(hue).hue, 1e-4f)
        assertEquals(hue, StudioColor.fromRgb(255, 255, 255).withHueFallback(hue).hue, 1e-4f)
    }

    @Test fun achromaticSamplesKeepThePreviousHueAndChromaticOnesWin() {
        val grey = StudioColor.fromArgb(0xFF808080.toInt(), hue)
        assertEquals(hue, grey.hue, 1e-4f)
        assertEquals(0f, grey.saturation, 1e-4f)
        val black = StudioColor.fromArgb(0xFF000000.toInt(), hue)
        assertEquals(hue, black.hue, 1e-4f)
        // A real colour must keep its own hue, not the previous one.
        assertEquals(0f, StudioColor.fromArgb(0xFFFF0000.toInt(), hue).hue, 1e-4f)
        assertTrue(StudioColor.fromArgb(0xFF00FF00.toInt(), hue).hue in 119f..121f)
    }

    @Test fun squareWinsOverTheRingIncludingItsCorners() {
        // 156 px canvas: centre (78, 78), ring radius 78, square half-width 59.28.
        assertEquals(ColorDragMode.SATURATION_VALUE, colorDragModeFor(78f, 78f, 156f, 156f))
        // Square corners lie outside the ring radius; they must still edit saturation/value.
        assertEquals(ColorDragMode.SATURATION_VALUE, colorDragModeFor(137f, 137f, 156f, 156f))
        assertEquals(ColorDragMode.SATURATION_VALUE, colorDragModeFor(19f, 19f, 156f, 156f))
        // Inside the ring band, and outside the square.
        assertEquals(ColorDragMode.HUE, colorDragModeFor(78f, 5f, 156f, 156f))
        assertEquals(ColorDragMode.HUE, colorDragModeFor(143f, 78f, 156f, 156f))
    }

    @Test fun coordinatesMapToTheExpectedSaturationValueAndHue() {
        val left = saturationValueForPoint(18.72f, 78f, 156f, 156f)
        assertEquals(0f, left.first, 0.001f)
        val right = saturationValueForPoint(137.28f, 78f, 156f, 156f)
        assertEquals(1f, right.first, 0.001f)
        val top = saturationValueForPoint(78f, 18.72f, 156f, 156f)
        assertEquals(1f, top.second, 0.001f)
        val bottom = saturationValueForPoint(78f, 137.28f, 156f, 156f)
        assertEquals(0f, bottom.second, 0.001f)
        // Dragging beyond the square clamps instead of producing out-of-range colours.
        val outside = saturationValueForPoint(-500f, 900f, 156f, 156f)
        assertEquals(0f, outside.first, 0.001f)
        assertEquals(0f, outside.second, 0.001f)

        assertEquals(0f, hueForPoint(156f, 78f, 156f, 156f), 0.01f)
        assertEquals(90f, hueForPoint(78f, 156f, 156f, 156f), 0.01f)
        assertEquals(180f, hueForPoint(0f, 78f, 156f, 156f), 0.01f)
        assertEquals(270f, hueForPoint(78f, 0f, 156f, 156f), 0.01f)
        assertTrue(hueForPoint(78f, 0f, 156f, 156f) in 0f..360f)
    }

    @Test fun hexInputKeepsTheHueForGreysAndRejectsGarbage() {
        assertEquals(hue, StudioColor.parseHex("#808080")!!.withHueFallback(hue).hue, 1e-4f)
        assertEquals(212f, StudioColor.parseHex("D4D4D4")!!.withHueFallback(hue).hue, 1e-4f)
        assertEquals(0f, StudioColor.parseHex("#FF0000")!!.withHueFallback(hue).hue, 1e-4f)
        assertNull(StudioColor.parseHex("zzz"))
        assertNull(StudioColor.parseHex("#12"))
        // A chromatic colour round-trips through hex without changing its hue.
        val red = StudioColor(0f, 1f, 1f)
        assertEquals(0f, StudioColor.parseHex(red.toHex())!!.hue, 1e-4f)
    }
}
