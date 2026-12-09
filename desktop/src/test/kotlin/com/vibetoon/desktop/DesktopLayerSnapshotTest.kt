package com.vibetoon.desktop

import com.vibetoon.nativebridge.LayerInfo
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopLayerSnapshotTest {
    private fun layer(id: Int, name: String) = LayerInfo(id, name, 0, 0, 16, 12, 1f, true, 0, -1, "norm", false)

    @Test fun roundTripAndNoSelection() {
        val s = DesktopLayerState(); assertNull(s.snapshot())
        assertTrue(s.open("проект 🎨", listOf(layer(90, "Слой 🎨"), layer(7, "фон"))))
        val empty = assertNotNull(s.snapshot())
        assertTrue(s.selectPhysicalIndex(0)); val selected = assertNotNull(s.snapshot())
        assertContentEquals(selected, assertNotNull(s.snapshot()))
        assertTrue(s.selectPhysicalIndex(1)); assertTrue(s.restore(selected))
        assertEquals(90, s.selectedLayer?.id); assertEquals(0, s.selectedIndex)
        assertTrue(s.restore(empty)); assertNull(s.selectedLayer)
        s.close(); assertFalse(s.restore(selected)); assertNull(s.snapshot())
    }

    @Test fun invalidOrIncompatibleBytesDoNotChangeState() {
        val s = DesktopLayerState()
        assertTrue(s.open("project", listOf(layer(90, "A"), layer(7, "B"))))
        assertTrue(s.selectPhysicalIndex(0)); val saved = assertNotNull(s.snapshot())
        assertTrue(s.selectPhysicalIndex(1)); val before = assertNotNull(s.snapshot())
        val badVersion = saved.clone().also { it[7] = 2 }
        val badUtf8 = saved.clone().also { it[12] = 0xff.toByte() }
        val badFlag = saved.clone().also { it[19] = 3 } // 8-byte header + 4-byte length + 7-byte project
        for (bad in listOf(byteArrayOf(), saved.copyOf(saved.size - 1), saved + byteArrayOf(0), badVersion, badUtf8, badFlag, ByteArray(4097))) {
            assertFalse(s.restore(bad)); assertContentEquals(before, assertNotNull(s.snapshot()))
        }
        assertFalse(s.selectPhysicalIndex(-1))
        assertEquals(DesktopLayerState.Error.UNKNOWN_INDEX, s.error)
        assertFalse(s.restore(byteArrayOf()))
        assertEquals(DesktopLayerState.Error.UNKNOWN_INDEX, s.error)
        assertContentEquals(before, assertNotNull(s.snapshot()))
        val other = DesktopLayerState(); assertTrue(other.open("other", listOf(layer(90, "A"))))
        assertFalse(other.restore(saved)); assertNull(other.selectedLayer)
        val renamed = DesktopLayerState(); assertTrue(renamed.open("project", listOf(layer(90, "changed"))))
        assertFalse(renamed.restore(saved)); assertNull(renamed.selectedLayer)
        val missing = DesktopLayerState(); assertTrue(missing.open("project", listOf(layer(7, "B"))))
        assertFalse(missing.restore(saved)); assertNull(missing.selectedLayer)
    }
}
