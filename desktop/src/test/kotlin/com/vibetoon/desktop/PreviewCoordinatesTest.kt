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
    @Test fun invalidSizesAndNanRejected() {
        assertNull(previewLayerPoint(0f, 0f, 0, 1, 1, 1, 1, 1))
        assertNull(previewLayerPoint(Float.NaN, 0f, 1, 1, 1, 1, 1, 1))
    }
}
