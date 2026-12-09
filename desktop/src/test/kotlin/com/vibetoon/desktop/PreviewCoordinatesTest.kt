package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.math.abs

class PreviewCoordinatesTest {
    @Test fun fitsAndScalesActualFrame() {
        val center = previewLayerPoint(100f, 75f, 200, 150, 400, 300, 100, 100)!!
        assertTrue(abs(center.first - 50f) < .001f && abs(center.second - 50f) < .001f)
        val topLeft = previewLayerPoint(28.75f, 3.75f, 200, 150, 400, 300, 100, 100)!!
        assertTrue(abs(topLeft.first) < .001f && abs(topLeft.second) < .001f)
        assertEquals(previewLayerPoint(100f, 75f, 200, 150, 400, 300, 100, 100),
            previewLayerPoint(200f, 150f, 400, 300, 400, 300, 100, 100))
    }
    @Test fun extremeCoordinatesNeverProduceNonFiniteLayerPoints() {
        assertNull(previewLayerPoint(Float.MAX_VALUE, 0f, 1, 1, Int.MAX_VALUE, 1, Int.MAX_VALUE, 1))
        val point = previewLayerPoint(Float.MAX_VALUE, 1f, 1, 1, 1, 1, 1, 1)
        assertTrue(point == null || (point.first.isFinite() && point.second.isFinite()))
    }
    @Test fun aspectRatioAndExtremeFinitePositionsNeverProduceNonFiniteResults() {
        for (x in listOf(-Float.MAX_VALUE, -1_000_000f, 0f, 1_000_000f, Float.MAX_VALUE)) {
            for ((w, h) in listOf(1 to Int.MAX_VALUE, Int.MAX_VALUE to 1, 4096 to 4096)) {
                val point = previewLayerPoint(x, -x, 37, 53, 800, 600, w, h)
                assertTrue(point == null || (point.first.isFinite() && point.second.isFinite()))
            }
        }
        assertNull(previewLayerPoint(Float.POSITIVE_INFINITY, 1f, 1, 1, 1, 1, 1, 1))
        assertNull(previewLayerPoint(1f, Float.NEGATIVE_INFINITY, 1, 1, 1, 1, 1, 1))
    }
    @Test fun invalidSizesAndNanRejected() {
        assertNull(previewLayerPoint(0f, 0f, 0, 1, 1, 1, 1, 1))
        assertNull(previewLayerPoint(Float.NaN, 0f, 1, 1, 1, 1, 1, 1))
    }
    @Test fun canvasOffsetLayerPointMapsDocumentToLayerPixels() {
        // Canvas 100x100 fitted into 400x300 -> fit = 2.85, ox = 57.5, oy = 7.5
        // Component 200x150 center (100, 75) -> canvas (50, 50); layer at (10, 20) -> layer-local (40, 30)
        val point = previewCanvasLayerPoint(100f, 75f, 200, 150, 400, 300, 100, 100, 10, 20)!!
        assertTrue(abs(point.first - 40f) < .001f && abs(point.second - 30f) < .001f)
    }
}
