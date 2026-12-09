package com.vibetoon.domain.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class LayerSelectionSnapshotTest {
    @Test fun encodeDecodeUnicodeAndBounds() {
        val state = ProjectSelection.Open.create("проект", listOf(LayerSummary(4, "🎨"))).select(4)
        val value = assertNotNull(LayerSelectionSnapshot.decode(LayerSelectionSnapshot.encode(state)))
        assertEquals("проект", value.projectId); assertEquals(LayerSelectionSnapshot.Selected(4, "🎨"), value.selected)
        assertNull(LayerSelectionSnapshot.decode(byteArrayOf()))
        assertFailsWith<IllegalArgumentException> { LayerSelectionSnapshot.encode(ProjectSelection.Open.create("a".repeat(1801), emptyList())) }
    }
}
