package com.vibetoon.desktop.export

import com.vibetoon.nativebridge.LayerInfo
import java.awt.image.DataBufferInt
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

class FlatPsdFrameTest {
    private fun layer(id: Int, x: Int = 0, y: Int = 0, visible: Boolean = true) =
        LayerInfo(id, "layer$id", x, y, 1, 1, 1f, visible, 0, -1, "norm", false)
    private class Fake : FlatPsdReader {
        var doc = intArrayOf(2, 1, 8, 3)
        var layers = listOf(LayerInfo(0, "red", 0, 0, 1, 1, 1f, true, 0, -1, "norm", false),
            LayerInfo(1, "blue", 0, 0, 1, 1, 1f, true, 0, -1, "norm", false))
        var flags = 0
        var decodes = 0; var closes = 0
        override fun open(path: String) = 1L
        override fun document(handle: Long) = doc
        override fun count(handle: Long) = layers.size
        override fun info(handle: Long, index: Int) = layers[index]
        override fun features(handle: Long, index: Int) = flags
        override fun decode(handle: Long, index: Int, pixels: ByteBuffer, stride: Int): Int {
            decodes++
            val c = if (index == 0) byteArrayOf(255.toByte(), 0, 0, 255.toByte()) else byteArrayOf(0, 0, 128.toByte(), 128.toByte())
            for (i in c.indices) pixels.put(i, c[i])
            return stride
        }
        override fun close(handle: Long) { closes++ }
    }
    @Test fun bottomToTopAlphaAndGeometryThroughReader() {
        val reader = Fake(); val image = flatPsdFrame(Path.of("source with spaces.psd"), reader)
        assertEquals(0xff7f0080.toInt(), (image.raster.dataBuffer as DataBufferInt).data[0])
        assertEquals(0, image.getRGB(1, 0)); assertEquals(2, reader.decodes); assertEquals(1, reader.closes)
        reader.layers = listOf(layer(0, x = 1), layer(1, visible = false))
        val moved = flatPsdFrame(Path.of("x"), reader)
        assertEquals(0, moved.getRGB(0, 0)); assertEquals(0xffff0000.toInt(), moved.getRGB(1, 0)); assertEquals(3, reader.decodes)
    }
    @Test fun rejectsUnsupportedBeforeDecodingAndCloses() {
        val variants = listOf<(Fake) -> Unit>(
            { it.doc = intArrayOf(1, 1, 16, 3) }, { it.doc = intArrayOf(2049, 1, 8, 3) },
            { it.flags = 1 }, { it.flags = 2 }, { it.flags = 4 }, { it.flags = 8 },
            { it.layers = listOf(layer(0).copy(kindCode = 1)) },
            { it.layers = listOf(layer(0).copy(parentId = 2)) },
            { it.layers = listOf(layer(0).copy(isClipped = true)) },
            { it.layers = listOf(layer(0).copy(blendMode = "mul ")) },
            { it.layers = listOf(layer(0).copy(opacity = Float.NaN)) },
            { it.layers = List(129) { n -> layer(n) } },
            { it.layers = List(16) { n -> layer(n).copy(width = 2048, height = 2048) } }
        )
        for (change in variants) {
            val reader = Fake(); change(reader)
            assertFails { flatPsdFrame(Path.of("x"), reader) }
            assertEquals(0, reader.decodes); assertEquals(1, reader.closes)
        }
    }
    @Test fun windowsFixtureAndActualEncoders() {
        if (!System.getProperty("os.name").startsWith("Windows")) return
        val path = File(System.getProperty("vibetoon.fixture.dir"), "flat-composite.psd").toPath()
        val frame = flatPsdFrame(path)
        assertEquals(4, frame.width); assertEquals(4, frame.height)
        assertEquals(0xff7f0080.toInt(), frame.getRGB(0, 0))
        assertEquals(0xffff0000.toInt(), frame.getRGB(1, 0))
        val root = Files.createTempDirectory("flat export with spaces ")
        try {
            for (format in ExportFormat.values()) {
                val target = root.resolve("flat.${format.name.lowercase()}")
                assertTrue(FrameExporter.export(listOf(frame), 10, format, target) is ExportResult.Success)
                assertTrue(Files.size(target) > 0)
            }
        } finally { Files.walk(root).use { it.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) } }
    }
}
