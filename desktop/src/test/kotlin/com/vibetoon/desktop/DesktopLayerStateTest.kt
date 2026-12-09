package com.vibetoon.desktop

import com.vibetoon.nativebridge.LayerInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopLayerStateTest {
    private fun layer(id: Int, name: String) = LayerInfo(id, name, 0, 0, 16, 12, 1f, true, 0, -1, "norm", false)

    @Test fun physicalIndexIsNotAssumedToEqualId() {
        val state = DesktopLayerState()
        val input = mutableListOf(layer(42, "Слой 🎨"), layer(7, "фон"))
        assertTrue(state.open("project", input)); input.clear()
        assertEquals(2, state.layers.size)
        assertTrue(state.selectPhysicalIndex(1)); assertEquals(7, state.selectedLayer?.id); assertEquals(1, state.selectedIndex)
        assertTrue(state.selectPhysicalIndex(0)); assertEquals(42, state.selectedLayer?.id); assertEquals(0, state.selectedIndex)
        assertFailsWith<UnsupportedOperationException> { (state.layers as MutableList).clear() }
        assertTrue(state.selectPhysicalIndex(null)); assertNull(state.selectedLayer)
    }

    @Test fun selectionPreservesPhysicalOrderAndMetadata() {
        val state = DesktopLayerState()
        val hidden = layer(12, "hidden").copy(x = -3, y = 5, opacity = 0.5f, isVisible = false,
            blendMode = "mul ", isClipped = true, hasAlphaChannel = true)
        val opaque = layer(8, "opaque").copy(hasAlphaChannel = false)
        assertTrue(state.open("p", listOf(hidden, opaque)))
        assertEquals(listOf(12, 8), state.layers.map { it.id })
        assertTrue(state.selectPhysicalIndex(1)); assertEquals(opaque, state.selectedLayer)
        assertTrue(state.selectPhysicalIndex(0)); assertEquals(hidden, state.selectedLayer)
        assertEquals(listOf(hidden, opaque), state.layers)
    }

    @Test fun failuresKeepSnapshotAndCloseClearsIt() {
        val state = DesktopLayerState()
        assertFalse(state.selectPhysicalIndex(0)); assertEquals(DesktopLayerState.Error.NO_OPEN_PROJECT, state.error)
        assertTrue(state.open("p", listOf(layer(4, "a")))); assertTrue(state.selectPhysicalIndex(0))
        assertFalse(state.selectPhysicalIndex(-1)); assertEquals(DesktopLayerState.Error.UNKNOWN_INDEX, state.error)
        assertEquals(4, state.selectedLayer?.id)
        assertFalse(state.open(" ", emptyList())); assertEquals(DesktopLayerState.Error.INVALID_PROJECT, state.error)
        assertFalse(state.open("other", listOf(layer(1, "a"), layer(1, "b"))))
        assertEquals(DesktopLayerState.Error.DUPLICATE_IDS, state.error); assertEquals(4, state.selectedLayer?.id)
        assertTrue(state.open("new", listOf(layer(9, "new")))); assertNull(state.selectedLayer)
        assertNull(state.error); state.close(); assertTrue(state.layers.isEmpty()); assertNull(state.selectedLayer)
        assertFalse(state.selectPhysicalIndex(null)); assertEquals(DesktopLayerState.Error.NO_OPEN_PROJECT, state.error)
    }
}
