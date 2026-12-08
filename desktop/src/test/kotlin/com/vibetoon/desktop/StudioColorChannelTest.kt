package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Editable RGB / HSV channel fields of the advanced colour selector. */
class StudioColorChannelTest {
    @Test fun channelInputKeepsDigitsOnlyAndClampsToItsRange() {
        assertEquals("12", filterChannelInput("1a2"))
        assertEquals("255", filterChannelInput("2557"))
        assertEquals("", filterChannelInput("abc"))
        assertEquals(255, clampChannelValue(999, RGB_CHANNEL_MAX))
        assertEquals(0, clampChannelValue(-4, RGB_CHANNEL_MAX))
        assertEquals("100", channelText(140, PERCENT_CHANNEL_MAX))
        assertEquals("360", channelText(400, HUE_CHANNEL_MAX))
    }

    @Test fun rgbChannelEditsChangeOnlyThatChannel() {
        val base = StudioColor.fromRgb(10, 20, 30)
        val red = withRgbChannel(base, 0, 200)
        assertEquals(Triple(200, 20, 30), red.rgb)
        val green = withRgbChannel(base, 1, 999)
        assertEquals(Triple(10, 255, 30), green.rgb)
        val blue = withRgbChannel(base, 2, 0)
        assertEquals(Triple(10, 20, 0), blue.rgb)
    }

    @Test fun rgbEditThatTurnsTheColourGreyKeepsThePickerHue() {
        val base = StudioColor.fromRgb(64, 64, 128)
        // Make every channel equal: the result is grey and must keep the ring hue.
        val grey = withRgbChannel(base, 2, 64)
        assertEquals(Triple(64, 64, 64), grey.rgb)
        assertEquals(0f, grey.saturation, 1e-4f)
        assertEquals(base.hue, grey.hue, 1e-4f)
    }

    @Test fun hsvChannelEditsAreDirectAndKeepTheOtherComponents() {
        val base = StudioColor(212f, 0.25f, 0.75f)
        val hue = withHsvChannel(base, 0, 30)
        assertEquals(30f, hue.hue, 1e-4f)
        assertEquals(0.25f, hue.saturation, 1e-4f)
        assertEquals(0.75f, hue.value, 1e-4f)
        // 360 is the same angle as 0 and an overflow clamps first.
        assertEquals(0f, withHsvChannel(base, 0, 360).hue, 1e-4f)
        assertEquals(0f, withHsvChannel(base, 0, 999).hue, 1e-4f)
        // Saturation zero must not reset the hue (no RGB round trip for HSV edits).
        val desaturated = withHsvChannel(base, 1, 0)
        assertEquals(212f, desaturated.hue, 1e-4f)
        assertEquals(0f, desaturated.saturation, 1e-4f)
        assertEquals(1f, withHsvChannel(base, 2, 150).value, 1e-4f)
    }

    @Test fun readOutsRoundAndStayInRange() {
        assertEquals(359, hueChannelValue(StudioColor(359.8f, 1f, 1f)))
        assertEquals(0, hueChannelValue(StudioColor(0f, 1f, 1f)))
        assertEquals(50, percentChannelValue(0.499f))
        assertEquals(100, percentChannelValue(1.2f))
        assertEquals(0, percentChannelValue(-0.1f))
    }

    @Test fun everyToolHasAShortReadableCaption() {
        for (tool in StudioTool.entries) {
            val label = toolShortLabel(tool)
            assertTrue(label.isNotBlank() && label.length <= 7, "caption for $tool: $label")
        }
        assertEquals(StudioTool.entries.size, StudioTool.entries.map(::toolShortLabel).toSet().size)
    }
}
