package com.vibetoon.domain.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

class ProjectSelectionTest {
    @Test fun openSelectClearAndClose() {
        val input = mutableListOf(LayerSummary(1, "Слой 🎨"), LayerSummary(2, "фон"))
        val open = ProjectSelection.Open.create("project", input)
        input.clear()
        assertEquals(2, open.layers.size); assertNull(open.selectedLayerId)
        val selected = open.select(2)
        assertEquals(2, selected.selectedLayerId); assertNull(open.selectedLayerId)
        assertNull(selected.select(null).selectedLayerId)
        assertIs<ProjectSelection.Closed>(selected.close())
        assertFailsWith<IllegalArgumentException> { open.select(99) }
        assertFailsWith<UnsupportedOperationException> { (open.layers as MutableList).clear() }
    }
    @Test fun updateKeepsOrClearsSelection() {
        val original = ProjectSelection.Open.create("p", listOf(LayerSummary(1, "one"), LayerSummary(2, "two"))).select(2)
        val updated = original.updateLayers(listOf(LayerSummary(2, "updated"), LayerSummary(3, "three")))
        assertEquals(LayerSummary(2, "updated"), updated.selectedLayer)
        assertEquals("two", original.selectedLayer?.name)
        assertNull(updated.updateLayers(listOf(LayerSummary(3, "three"))).selectedLayer)
        assertFailsWith<IllegalArgumentException> { updated.updateLayers(listOf(LayerSummary(1, "a"), LayerSummary(1, "b"))) }
    }
    @Test fun rejectsInvalidProjectAndDuplicateIds() {
        assertFailsWith<IllegalArgumentException> { ProjectSelection.Open.create(" ", emptyList()) }
        assertFailsWith<IllegalArgumentException> { ProjectSelection.Open.create("p", listOf(LayerSummary(1, "a"), LayerSummary(1, "b"))) }
    }
}
