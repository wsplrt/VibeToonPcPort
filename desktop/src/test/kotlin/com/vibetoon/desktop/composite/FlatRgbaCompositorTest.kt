package com.vibetoon.desktop.composite

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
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
    @Test fun malformedHiddenAndOffCanvasPixelsAreRejected() {
        val invalid = rgba(1, 0, 0, 0)
        assertFailsWith<IllegalArgumentException> { FlatRgbaCompositor.compose(1, 1, listOf(layer(0, 0, invalid, visible = false))) }
        assertFailsWith<IllegalArgumentException> { FlatRgbaCompositor.compose(1, 1, listOf(layer(0, 0, invalid, opacity = 0))) }
        assertFailsWith<IllegalArgumentException> { FlatRgbaCompositor.compose(1, 1, listOf(layer(Int.MAX_VALUE, 0, invalid))) }
        val partlyInvalid = FlatRgbaCompositor.Layer(-1, 0, 2, 1, 255, true, rgba(1, 0, 0, 0, 0, 0, 0, 0))
        assertFailsWith<IllegalArgumentException> { FlatRgbaCompositor.compose(1, 1, listOf(partlyInvalid)) }
    }
    @Test fun budgetCountsHiddenLayersAndRepeatedBuffers() {
        val buffer = ByteArray(2048 * 2048 * 4)
        val layer = FlatRgbaCompositor.Layer(0, 0, 2048, 2048, 255, false, buffer)
        // Eight references plus the output exceed 128 MiB; reject before scanning or allocating output.
        assertFailsWith<IllegalArgumentException> { FlatRgbaCompositor.compose(1, 1, List(8) { layer }) }
    }
    @Test fun transparentAndPartialLayersPreserveInputAndPremultipliedBounds() {
        val back = rgba(30, 10, 0, 64)
        val front = rgba(0, 40, 60, 100)
        val result = FlatRgbaCompositor.compose(1, 1, listOf(layer(0, 0, back), layer(0, 0, front)))
        assertContentEquals(rgba(18, 46, 60, 139), result)
        assertContentEquals(rgba(30, 10, 0, 64), back)
        assertContentEquals(rgba(0, 40, 60, 100), front)
        assertTrue((0..2).all { (result[it].toInt() and 255) <= (result[3].toInt() and 255) })
        assertContentEquals(back, FlatRgbaCompositor.compose(1, 1, listOf(layer(0, 0, back), layer(0, 0, rgba(0, 0, 0, 0)))))
    }
    @Test fun budgetExactBoundaryAndFailedAddsLeaveStateUnchanged() {
        val budget = FlatRgbaCompositor.Budget(2048, 2048)
        assertEquals(16L * 1024 * 1024, budget.canvasBytes)
        repeat(7) { assertEquals(16L * 1024 * 1024, budget.addLayer(2048, 2048, 16L * 1024 * 1024, 255)) }
        assertEquals(128L * 1024 * 1024, budget.totalBytes)
        assertFailsWith<IllegalArgumentException> { budget.addLayer(1, 1, 4, 255) }
        assertEquals(128L * 1024 * 1024, budget.totalBytes)
        val small = FlatRgbaCompositor.Budget(1, 1)
        assertFailsWith<IllegalArgumentException> { small.addLayer(Int.MAX_VALUE, 2, 4, 255) }
        assertEquals(4L, small.totalBytes)
        repeat(1024) { small.addLayer(1, 1, 4, 255) }
        assertFailsWith<IllegalArgumentException> { small.addLayer(1, 1, 4, 255) }
        assertEquals(4100L, small.totalBytes)
    }
    @Test fun malformedLengthsAndDimensionsAreRejectedEvenIfInvisible() {
        val invalid = FlatRgbaCompositor.Layer(0, 0, 1, 1, 255, false, ByteArray(3))
        assertFailsWith<IllegalArgumentException> { FlatRgbaCompositor.compose(1, 1, listOf(invalid)) }
        val badWidth = FlatRgbaCompositor.Layer(0, 0, 0, 1, 255, false, ByteArray(0))
        assertFailsWith<IllegalArgumentException> { FlatRgbaCompositor.compose(1, 1, listOf(badWidth)) }
        assertFailsWith<IllegalArgumentException> { FlatRgbaCompositor.compose(4096, 4096, emptyList()) }
    }
    @Test fun preflightFailureDoesNotModifyAliasedBuffers() {
        val invalid = rgba(1, 2, 3, 0)
        val l = layer(0, 0, invalid)
        assertFailsWith<IllegalArgumentException> { FlatRgbaCompositor.compose(1, 1, List(1025) { l }) }
        assertContentEquals(rgba(1, 2, 3, 0), invalid)
    }
    @Test fun budgetRejectsInvalidMetadataAtomicallyAndCanContinue() {
        val budget = FlatRgbaCompositor.Budget(1, 1)
        for (length in listOf(-1L, 0L, 3L, 5L, Long.MAX_VALUE)) {
            assertFailsWith<IllegalArgumentException> { budget.addLayer(1, 1, length, 255) }
            assertEquals(4L, budget.totalBytes)
        }
        for (opacity in listOf(Int.MIN_VALUE, -1, 256, Int.MAX_VALUE)) {
            assertFailsWith<IllegalArgumentException> { budget.addLayer(1, 1, 4, opacity) }
            assertEquals(4L, budget.totalBytes)
        }
        repeat(1024) { budget.addLayer(1, 1, 4, 0) }
        assertEquals(4100L, budget.totalBytes)
        assertFailsWith<IllegalArgumentException> { budget.addLayer(1, 1, 4, 255) }
    }
    @Test fun failuresLeaveAllAliasedAndHiddenBuffersUntouched() {
        val good = rgba(10, 20, 30, 40)
        val bad = rgba(0, 0, 1, 0)
        val visible = layer(0, 0, good)
        val hidden = layer(Int.MIN_VALUE, Int.MAX_VALUE, bad, visible = false)
        assertFailsWith<IllegalArgumentException> { FlatRgbaCompositor.compose(1, 1, listOf(visible, visible, hidden)) }
        assertContentEquals(rgba(10, 20, 30, 40), good)
        assertContentEquals(rgba(0, 0, 1, 0), bad)
    }
}
