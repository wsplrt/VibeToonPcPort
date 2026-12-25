package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class PenEventTest {
    private fun event(x: Float = 1f, pressure: Float = .5f, tilt: Float = 0f, radius: Float = 2f, id: Int = 4) =
        PenEvent(PenPhase.DOWN, id, PointerKind.PEN, StrokeTool.BRUSH, x, 2f, pressure, tilt, 0f, radius)
    @Test fun acceptsBoundariesAndWireCodes() {
        event(-1_000_000f, 0f, -90f, 2048f, 0); event(1_000_000f, 1f, 90f)
        assertEquals(listOf(0,1,2,3), PenPhase.entries.map { it.wire })
        assertEquals(listOf(0,1,2), PointerKind.entries.map { it.wire })
        // Проводной контракт с нативным хостом: 0 кисть, 1 ластик, 2 маркер, 3 смоук.
        assertEquals(listOf(0,1,2,3), StrokeTool.entries.map { it.wire })
    }
    @Test fun nativeCallbackValidationRejectsMalformedSamplesBeforeStrokeStateChanges() {
        assertTrue(validPointerSample(0, 0, 0f, -90f, 90f))
        assertTrue(validPointerSample(3, Int.MAX_VALUE, 1f, 0f, 0f))
        assertFalse(validPointerSample(4, 1, 1f, 0f, 0f))
        assertFalse(validPointerSample(0, -1, 1f, 0f, 0f))
        assertFalse(validPointerSample(1, 1, Float.NaN, 0f, 0f))
        assertFalse(validPointerSample(1, 1, 1.01f, 0f, 0f))
        assertFalse(validPointerSample(1, 1, 1f, Float.NEGATIVE_INFINITY, 0f))
        assertFalse(validPointerSample(1, 1, 1f, 0f, 91f))
        assertTrue(validPointerSample(0, 1, 1f, 0f, 0f, 1))
        assertFalse(validPointerSample(1, 1, 1f, 0f, 0f, -1))
        assertFalse(validPointerSample(1, 1, 1f, 0f, 0f, 2))
    }
    @Test fun malformedPointerCancelsOnlyMatchingActiveStroke() {
        assertTrue(shouldCancelMalformedPointer(true, 7, PointerKind.PEN, 7, PointerKind.PEN))
        assertFalse(shouldCancelMalformedPointer(false, 7, PointerKind.PEN, 7, PointerKind.PEN))
        assertFalse(shouldCancelMalformedPointer(true, 7, PointerKind.PEN, 8, PointerKind.PEN))
        assertFalse(shouldCancelMalformedPointer(true, 7, PointerKind.PEN, 7, PointerKind.TOUCH))
        assertFalse(shouldCancelMalformedPointer(true, 0, PointerKind.MOUSE, 0, PointerKind.PEN))
    }
    @Test fun adapterLossCancelsOnlyNativePointerTransaction() {
        for (kind in PointerKind.entries) {
            assertFalse(shouldCancelOnPointerAdapterLoss(false, kind))
            assertEquals(kind != PointerKind.MOUSE, shouldCancelOnPointerAdapterLoss(true, kind))
        }
    }
    @Test fun pointerMatchingAndExtremeSampleValuesAreFailClosed() {
        for (kind in PointerKind.entries) for (other in PointerKind.entries) {
            assertEquals(kind == other, shouldCancelMalformedPointer(true, 17, kind, 17, other))
            assertFalse(shouldCancelMalformedPointer(true, 17, kind, 18, other))
            assertFalse(shouldCancelMalformedPointer(false, 17, kind, 17, other))
        }
        for (phase in 0..3) for (eraser in 0..1) {
            assertTrue(validPointerSample(phase, Int.MAX_VALUE, 0f, -90f, 90f, eraser))
            assertTrue(validPointerSample(phase, 0, 1f, 90f, -90f, eraser))
        }
        assertFalse(validPointerSample(Int.MIN_VALUE, 0, 1f, 0f, 0f, 0))
        assertFalse(validPointerSample(1, 0, Float.POSITIVE_INFINITY, 0f, 0f, 0))
        assertFalse(validPointerSample(1, 0, 1f, Float.NaN, 0f, 0))
    }

    @Test fun rejectsOutOfRangeAndNonFinite() {
        for (x in listOf(Float.NaN, Float.POSITIVE_INFINITY, 1_000_001f)) assertFailsWith<IllegalArgumentException> { event(x = x) }
        for (pressure in listOf(-.1f, 1.1f, Float.NaN)) assertFailsWith<IllegalArgumentException> { event(pressure = pressure) }
        for (tilt in listOf(-91f, 91f, Float.NaN)) assertFailsWith<IllegalArgumentException> { event(tilt = tilt) }
        for (radius in listOf(0f, 2049f, Float.POSITIVE_INFINITY)) assertFailsWith<IllegalArgumentException> { event(radius = radius) }
        assertFailsWith<IllegalArgumentException> { event(id = -1) }
    }
}
