package com.vibetoon.desktop.export

import com.vibetoon.nativebridge.PsdNative
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IsolatedPsdFrameTest {
    @Test fun windowsPsdSourceIsPremultipliedAndTopDown() {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        val path = File(System.getProperty("vibetoon.fixture.dir"), "stress-60.psd").toPath()
        val handle = PsdNative.nativeOpen(path.toString())
        try {
            val index = (0 until PsdNative.nativeGetLayerCount(handle)).first { PsdNative.nativeGetLayerInfo(handle, it).name == "Слой 00 🎨" }
            val image = isolatedPsdFrame(path, index)
            assertEquals(16, image.width); assertEquals(12, image.height)
            val rgba = ByteBuffer.allocateDirect(768); assertEquals(64, PsdNative.nativeDecodeLayer(handle, index, rgba, 64))
            for (y in 0 until 12) for (x in 0 until 16) {
                val offset = y * 64 + x * 4; val argb = image.getRGB(x, y); val a = rgba.get(offset + 3).toInt() and 255
                assertEquals(a, argb ushr 24)
                for (channel in 0..2) {
                    val expected = rgba.get(offset + channel).toInt() and 255
                    val straight = (argb ushr (16 - channel * 8)) and 255
                    assertTrue(abs(expected - ((straight * a + 127) / 255)) <= 1)
                }
            }
        } finally { PsdNative.nativeClose(handle) }
    }
}
