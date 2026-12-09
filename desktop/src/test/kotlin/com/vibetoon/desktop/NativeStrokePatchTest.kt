package com.vibetoon.desktop

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NativeStrokePatchTest {
    private val target = StrokePatchHistory.Target("doc", 1, 9, 4, 3)
    private fun record(x: Int, y: Int, w: Int, h: Int, bytes: Int): ByteArray = ByteArray(16 + bytes).also {
        ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(x).putInt(y).putInt(w).putInt(h)
        for (i in 16 until it.size) it[i] = i.toByte()
    }
    @Test fun validRecordIsCopiedAndMatchesHistory() {
        val wire = record(1, 1, 2, 1, 16)
        val (before, after) = decodeNativeStrokePatch(wire, target)
        assertEquals(1, before.x); assertEquals(2, before.width)
        assertContentEquals(wire.copyOfRange(16, 24), before.rgba)
        assertContentEquals(wire.copyOfRange(24, 32), after.rgba)
        wire[16] = 0
        assertEquals(16, before.rgba[0].toInt())
        val history = StrokePatchHistory(); history.reset(target)
        check(history.record(target, before, after))
        check(history.move(target, false) { assertContentEquals(before.rgba, it.rgba); true })
    }
    @Test fun rejectsMalformedOrOversizedBeforeCopy() {
        for (wire in listOf(ByteArray(0), ByteArray(15), record(-1,0,1,1,8), record(0,0,0,1,0),
            record(3,0,2,1,16), record(Int.MAX_VALUE,0,1,1,8), record(0,0,Int.MAX_VALUE,Int.MAX_VALUE,0),
            record(0,0,1,1,7), record(0,0,1,1,9), ByteArray(16 * 1024 * 1024 + 17))) {
            assertFailsWith<IllegalArgumentException> { decodeNativeStrokePatch(wire, target) }
        }
    }
    @Test fun exact16MiBPixelBudgetIsAcceptedAndOneOverRejected() {
        val t = target.copy(width = 2048, height = 1024)
        val payload = 16 * 1024 * 1024
        val wire = record(0,0,2048,1024,payload)
        val (before, after) = decodeNativeStrokePatch(wire, t)
        assertEquals(payload / 2, before.rgba.size); assertEquals(payload / 2, after.rgba.size)
        assertFailsWith<IllegalArgumentException> { decodeNativeStrokePatch(wire + 0, t) }
    }
}
