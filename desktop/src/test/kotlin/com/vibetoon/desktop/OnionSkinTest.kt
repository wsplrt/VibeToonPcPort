package com.vibetoon.desktop

import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Onion-skin tinting and the reference-frame window; both are display-only and pure. */
class OnionSkinTest {
    private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    private fun alpha(pixel: Int): Int = (pixel ushr 24) and 255
    private fun red(pixel: Int): Int = (pixel ushr 16) and 255
    private fun green(pixel: Int): Int = (pixel ushr 8) and 255
    private fun blue(pixel: Int): Int = pixel and 255

    @Test fun tintScalesAlphaAndKeepsTransparentPixelsEmpty() {
        val source = BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB)
        source.setRGB(0, 0, argb(255, 255, 0, 0))
        source.setRGB(1, 0, argb(0, 0, 0, 0))

        val tinted = tintOnionFrame(source, ONION_PREV_TINT, ONION_ALPHA)
        val solid = tinted.getRGB(0, 0)
        assertEquals(97, alpha(solid), "38% of 255 rounds to 97")
        assertTrue(abs(red(solid) - 0xE0) <= 6, "red=${red(solid)}")
        assertTrue(abs(green(solid) - 0x56) <= 6, "green=${green(solid)}")
        assertTrue(abs(blue(solid) - 0x3C) <= 6, "blue=${blue(solid)}")
        assertEquals(0, alpha(tinted.getRGB(1, 0)))
    }

    @Test fun zeroStrengthAndOversizedCanvasesStayInvisible() {
        val source = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)
        source.setRGB(0, 0, argb(255, 128, 128, 128))
        assertEquals(0, alpha(tintOnionFrame(source, ONION_NEXT_TINT, 0f).getRGB(0, 0)))
        assertTrue(onionFrameFits(1024, 768))
        assertFalse(onionFrameFits(4096, 4096))
        assertFalse(onionFrameFits(0, 768))
    }

    @Test fun referenceFramesFollowTheActiveFrame() {
        val model = EditableSessionModel.starter(8, 8)
        assertTrue(model.onionReferenceFrames().isEmpty(), "a single frame has no neighbours")
        assertTrue(model.addBlankFrame())
        assertTrue(model.addBlankFrame())
        assertEquals(3, model.frameCount)

        assertTrue(model.seekFrame(0))
        assertEquals(listOf(1), model.onionReferenceFrames())
        assertTrue(model.seekFrame(1))
        assertEquals(listOf(0, 2), model.onionReferenceFrames())
        assertTrue(model.seekFrame(2))
        assertEquals(listOf(1), model.onionReferenceFrames())

        // Onion frames are neighbours only: no cel or exposure is created for them.
        assertEquals(1, model.celExposure(1, 0))
        assertFalse(model.celHasArt(1, 1))
    }
    @Test fun keyframeOnlyOnionSkipsHeldExposureFrames() {
        val model = EditableSessionModel.starter(8, 8)
        assertTrue(model.holdFrame()) // frame 1 is still the cel that began at frame 0
        assertTrue(model.holdFrame()) // frame 2 also holds the original cel
        assertEquals(listOf(-2 to 0), model.onionReferenceSlots(before = 2, after = 0, keyframesOnly = true))
        assertEquals(listOf(-1 to 1, -2 to 0), model.onionReferenceSlots(before = 2, after = 0))
    }

}
