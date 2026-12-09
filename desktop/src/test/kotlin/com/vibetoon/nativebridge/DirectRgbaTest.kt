package com.vibetoon.nativebridge

import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DirectRgbaTest {
    @Test fun remainingIsBoundedSlice() {
        val buffer = ByteBuffer.allocateDirect(50)
        buffer.position(4); buffer.limit(24)
        val image = DirectRgba.fromRemaining(buffer, 2, 2, 12)
        assertTrue(image.pixels.isDirect)
        assertEquals(20, image.pixels.capacity())
        assertEquals(4, buffer.position())
    }
    @Test fun rejectsInvalidBounds() {
        assertFailsWith<IllegalArgumentException> { DirectRgba.fromRemaining(ByteBuffer.allocate(20), 2, 2, 12) }
        assertFailsWith<IllegalArgumentException> { DirectRgba.fromRemaining(ByteBuffer.allocateDirect(19), 2, 2, 12) }
        assertFailsWith<IllegalArgumentException> { DirectRgba.fromRemaining(ByteBuffer.allocateDirect(20), 2, 2, 7) }
        assertFailsWith<IllegalArgumentException> { DirectRgba.fromRemaining(ByteBuffer.allocateDirect(20), Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE) }
    }
}
