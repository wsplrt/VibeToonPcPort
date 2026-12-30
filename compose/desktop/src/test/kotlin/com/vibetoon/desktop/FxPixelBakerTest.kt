package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

internal class FxPixelBakerTest {
    @Test
    fun emptyStackIsAnIndependentIdentity() {
        val source = byteArrayOf(10, 10, 10, 255.toByte())
        val baked = FxPixelBaker.bake(1, 1, source, emptyList())
        assertContentEquals(source, baked)
        assert(source !== baked)
    }

    @Test
    fun toneIsDeterministicAndKeepsPremultipliedInvariant() {
        val source = byteArrayOf(40, 20, 10, 128.toByte())
        val effect = FxLayerSpec(1, "tone", FxKind.TONE, opacity = 0.5f, colorArgb = 0x80C86432.toInt())
        val first = FxPixelBaker.bake(1, 1, source, listOf(effect))
        val second = FxPixelBaker.bake(1, 1, source, listOf(effect))
        assertContentEquals(first, second)
        val alpha = first[3].toInt() and 255
        assert((first[0].toInt() and 255) <= alpha)
        assert((first[1].toInt() and 255) <= alpha)
        assert((first[2].toInt() and 255) <= alpha)
    }

    @Test
    fun blurAndGlowExpandOnlyFromExistingPixels() {
        val source = ByteArray(3 * 1 * 4)
        source[4] = 255.toByte(); source[5] = 255.toByte(); source[6] = 255.toByte(); source[7] = 255.toByte()
        val blur = FxLayerSpec(1, "blur", FxKind.BLUR, opacity = 1f, radiusPx = 1f)
        val glow = FxLayerSpec(2, "glow", FxKind.GLOW, opacity = 1f, radiusPx = 1f)
        val blurred = FxPixelBaker.bake(3, 1, source, listOf(blur))
        val glowing = FxPixelBaker.bake(3, 1, source, listOf(glow))
        assertEquals(85, blurred[0].toInt() and 255)
        assertEquals(255, glowing[4].toInt() and 255)
        assert((glowing[0].toInt() and 255) > 0)
    }

    @Test
    fun rejectsStraightAlphaInput() {
        assertFailsWith<IllegalArgumentException> {
            FxPixelBaker.bake(1, 1, byteArrayOf(255.toByte(), 0, 0, 10), emptyList())
        }
    }

    @Test
    fun previewAndExportUseIdenticalStackOrder() {
        val session = EditableSessionModel.starter(2, 2)
        val blank = StrokePatchHistory.Patch(0, 0, 2, 2, ByteArray(16))
        val painted = ByteArray(16) { index -> if (index % 4 == 3) 255.toByte() else 80.toByte() }
        assert(session.recordStroke(1, blank, StrokePatchHistory.Patch(0, 0, 2, 2, painted)))
        val baseline = session.renderExportFrame(0)
        val stack = listOf(
            FxLayerSpec(1, "blur", FxKind.BLUR, opacity = 0.75f, radiusPx = 1f),
            FxLayerSpec(2, "tone", FxKind.TONE, opacity = 0.35f, colorArgb = 0x80FF4000.toInt()),
        )
        val input = rgbaBytes(baseline).let { buffer -> ByteArray(buffer.remaining()).also { buffer.get(it) } }
        val expected = FxPixelBaker.bake(2, 2, input, stack)
        session.setFxStack(stack)
        val exported = session.renderExportFrame(0)
        for (i in 0 until 4) {
            val pixel = exported.getRGB(i % 2, i / 2)
            val actual = byteArrayOf(
                ((pixel ushr 16) and 255).toByte(),
                ((pixel ushr 8) and 255).toByte(),
                (pixel and 255).toByte(),
                ((pixel ushr 24) and 255).toByte(),
            )
            assertContentEquals(expected.copyOfRange(i * 4, i * 4 + 4), actual)
        }
    }
}
