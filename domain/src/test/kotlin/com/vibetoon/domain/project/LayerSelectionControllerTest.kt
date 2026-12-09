package com.vibetoon.domain.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LayerSelectionControllerTest {
    private fun opened(c: LayerSelectionController) = assertIs<ProjectSelection.Open>(c.selection)

    @Test fun openSelectReplaceAndClose() {
        val c = LayerSelectionController()
        assertIs<ProjectSelection.Closed>(c.selection)
        val layers = mutableListOf(LayerSummary(42, "Слой 🎨"), LayerSummary(99, "Фон"))
        assertTrue(c.open("project-a", layers)); layers.clear()
        assertEquals(2, opened(c).layers.size); assertNull(opened(c).selectedLayer)
        assertTrue(c.select(99)); assertEquals(LayerSummary(99, "Фон"), opened(c).selectedLayer)
        assertTrue(c.select(42)); assertEquals(42, opened(c).selectedLayerId)
        assertTrue(c.select(null)); assertNull(opened(c).selectedLayer)
        assertTrue(c.open("project-b", emptyList())); assertEquals("project-b", opened(c).projectId)
        assertNull(opened(c).selectedLayer); c.close(); c.close()
        assertIs<ProjectSelection.Closed>(c.selection); assertNull(c.error)
    }

    @Test fun refreshRetainsSelectionOrClearsMissing() {
        val c = LayerSelectionController()
        assertTrue(c.open("p", listOf(LayerSummary(1, "a"), LayerSummary(2, "b"))))
        assertTrue(c.select(2))
        val before = opened(c)
        assertTrue(c.updateLayers(listOf(LayerSummary(2, "renamed"), LayerSummary(3, "c"))))
        assertEquals(LayerSummary(2, "renamed"), opened(c).selectedLayer)
        assertEquals(LayerSummary(2, "b"), before.selectedLayer)
        assertTrue(c.updateLayers(listOf(LayerSummary(3, "c"))))
        assertNull(opened(c).selectedLayer)
    }

    @Test fun failuresPreserveSnapshotAndSuccessfulActionClearsError() {
        val c = LayerSelectionController()
        assertFalse(c.select(1)); assertEquals(LayerSelectionController.Error.NO_OPEN_PROJECT, c.error)
        assertFalse(c.updateLayers(emptyList())); assertIs<ProjectSelection.Closed>(c.selection)
        assertTrue(c.open("p", listOf(LayerSummary(1, "a")))); assertNull(c.error)
        assertTrue(c.select(1)); val prior = c.selection
        assertFalse(c.select(7)); assertEquals(LayerSelectionController.Error.UNKNOWN_LAYER, c.error); assertSame(prior, c.selection)
        assertFalse(c.open(" ", emptyList())); assertEquals(LayerSelectionController.Error.INVALID_PROJECT, c.error); assertSame(prior, c.selection)
        val duplicate = listOf(LayerSummary(2, "a"), LayerSummary(2, "b"))
        assertFalse(c.open("other", duplicate)); assertEquals(LayerSelectionController.Error.DUPLICATE_LAYERS, c.error); assertSame(prior, c.selection)
        assertFalse(c.updateLayers(duplicate)); assertSame(prior, c.selection)
        c.clearError(); assertNull(c.error); assertSame(prior, c.selection)
        assertFalse(c.select(9)); assertTrue(c.updateLayers(listOf(LayerSummary(1, "a"))))
        assertNull(c.error); assertEquals(1, opened(c).selectedLayerId)
    }

    @Test fun independentControllersDoNotShareSelection() {
        val a = LayerSelectionController(); val b = LayerSelectionController()
        assertTrue(a.open("p", listOf(LayerSummary(1, "a"))))
        assertTrue(b.open("p", listOf(LayerSummary(1, "a"))))
        assertTrue(a.select(1)); assertNull(opened(b).selectedLayerId)
        a.close(); assertEquals("p", opened(b).projectId)
    }
}
