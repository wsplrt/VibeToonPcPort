package com.vibetoon.domain.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StaticPreviewTimelineTest {
    @Test fun markerFollowsSelectionAndClearsWithoutOwningTimelineOrDocument() {
        val controller = LayerSelectionController()
        fun marker() = StaticPreviewTimelineMarker.from(controller.selection)
        assertNull(marker())
        assertTrue(controller.open("project", listOf(LayerSummary(17, "first"), LayerSummary(3, "second"))))
        assertNull(marker())
        assertTrue(controller.select(3))
        assertEquals(StaticPreviewTimelineMarker(3, "second"), marker())
        assertEquals(0, marker()!!.markerIndex)
        assertFalse(controller.select(999))
        assertEquals(StaticPreviewTimelineMarker(3, "second"), marker())
        assertFalse(controller.updateLayers(listOf(LayerSummary(3, "a"), LayerSummary(3, "b"))))
        assertEquals(StaticPreviewTimelineMarker(3, "second"), marker())
        assertTrue(controller.updateLayers(listOf(LayerSummary(3, "renamed"), LayerSummary(17, "first"))))
        assertEquals(StaticPreviewTimelineMarker(3, "renamed"), marker())
        assertTrue(controller.updateLayers(listOf(LayerSummary(17, "first"))))
        assertNull(marker())
        assertTrue(controller.select(17))
        assertTrue(controller.select(null)); assertNull(marker())
        controller.close(); assertNull(marker())
    }
}
