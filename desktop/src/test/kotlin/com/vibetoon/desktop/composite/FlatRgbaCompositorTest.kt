package com.vibetoon.desktop.composite

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FlatRgbaCompositorTest {
    private fun rgba(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    private fun layer(x: Int, y: Int, pixel: ByteArray, opacity: Int = 255, visible: Boolean = true) =
        FlatRgbaCompositor.Layer(x, y, 1, 1, opacity, visible, pixel)
    @Test fun orderedAlphaAndOpacityAreDeterministic() {
        val red = layer(0, 0, rgba(255, 0, 0, 255))
        val blue = layer(0, 0, rgba(0, 0, 128, 128), opacity = 128)
        val result = FlatRgbaCompositor.compose(1, 1, listOf(red, blue))
        assertContentEquals(rgba(191, 0, 64, 255), result)
        assertContentEquals(rgba(255, 0, 0, 255), FlatRgbaCompositor.compose(1, 1, listOf(blue, red)))
        assertContentEquals(result, FlatRgbaCompositor.compose(1, 1, listOf(red, blue)))
    }
    @Test fun geometryClipsAndHiddenLayersDoNotDraw() {
        val pixels = rgba(255, 0, 0, 255, 0, 255, 0, 255)
        val partly = FlatRgbaCompositor.Layer(-1, 1, 2, 1, 255, true, pixels)
        val hidden = layer(0, 0, rgba(0, 0, 255, 255), visible = false)
        val off = layer(Int.MAX_VALUE, Int.MIN_VALUE, rgba(0, 0, 255, 255))
        assertContentEquals(rgba(0, 0, 0, 0, 0, 255, 0, 255), FlatRgbaCompositor.compose(1, 2, listOf(partly, hidden, off)))
    }
    @Test fun validatesLimitsAndPremultiplication() {
        assertFailsWith<IllegalArgumentException> { FlatRgbaCompositor.compose(Int.MAX_VALUE, 1, emptyList()) }
        assertFailsWith<IllegalArgumentException> { FlatRgbaCompositor.compose(1, 1, listOf(layer(0, 0, rgba(0, 0, 0, 0), 256))) }
        assertFailsWith<IllegalArgumentException> { FlatRgbaCompositor.compose(1, 1, listOf(layer(0, 0, rgba(128, 0, 0, 20)))) }
        assertFailsWith<IllegalArgumentException> { FlatRgbaCompositor.compose(1, 1, List(1025) { layer(0, 0, rgba(0, 0, 0, 0)) }) }
        assertTrue(FlatRgbaCompositor.compose(1, 1, emptyList()).contentEquals(ByteArray(4)))
    }
}
