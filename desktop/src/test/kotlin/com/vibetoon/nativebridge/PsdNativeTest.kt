package com.vibetoon.nativebridge

import com.vibetoon.desktop.DesktopLayerState
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PsdNativeTest {
    @Test fun windowsKotlinJni() {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        val fixture = File(System.getProperty("vibetoon.fixture.dir"), "stress-60.psd")
        check(fixture.isFile) { "Missing generated stress fixture: $fixture" }
        val handle = PsdNative.nativeOpen(fixture.absolutePath)
        try {
            assertEquals(64, PsdNative.nativeGetLayerCount(handle))
            val index = (0 until 64).first { PsdNative.nativeGetLayerInfo(handle, it).name == "Слой 00 🎨" }
            val info = PsdNative.nativeGetLayerInfo(handle, index)
            val state = DesktopLayerState()
            val records = (0 until 64).map { PsdNative.nativeGetLayerInfo(handle, it) }
            assertTrue(state.open(fixture.absolutePath, records))
            assertTrue(state.selectPhysicalIndex(index))
            assertEquals(index, state.selectedIndex)
            assertEquals("Слой 00 🎨", state.selectedLayer?.name)
            assertTrue(state.selectPhysicalIndex((0 until 64).first { records[it].name == "Слой 01 🎨" }))
            assertEquals("Слой 01 🎨", state.selectedLayer?.name)
            assertTrue(state.selectPhysicalIndex(index))
            state.close()
            assertEquals("mul ", info.blendMode)
            assertEquals(16, info.width); assertEquals(12, info.height)
            val out = ByteBuffer.allocateDirect(768)
            assertEquals(64, PsdNative.nativeDecodeLayer(handle, index, out, 64))
            val bytes = ByteArray(768); out.get(bytes)
            val hex = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
            assertEquals("1d69b7f7383ef7e3640e9bb908c14f8176b639bfaadf082a8a6360af28dab83f", hex)
            assertTrue(bytes.asSequence().drop(3).filterIndexed { i, _ -> i % 4 == 0 }.any { (it.toInt() and 255) in 1..254 })
        } finally { PsdNative.nativeClose(handle) }
        assertFailsWith<IllegalStateException> { PsdNative.nativeGetLayerCount(handle) }
    }
}
