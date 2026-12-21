package com.vibetoon.desktop.export

import org.jcodec.common.io.NIOUtils
import org.jcodec.containers.mp4.demuxer.MP4Demuxer
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.util.zip.ZipFile
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FrameExporterTest {
    private fun image(color: Int) = BufferedImage(4, 3, BufferedImage.TYPE_INT_ARGB).also { img ->
        for (y in 0 until img.height) for (x in 0 until img.width) img.setRGB(x, y, color)
    }
    @Test fun pngZipGifAndMovRoundTrip() {
        val dir = Files.createTempDirectory("vibetoon-export-test")
        try {
            val red = image(0xffff0000.toInt()); val green = image(0xff00ff00.toInt())
            for (format in ExportFormat.entries) {
                val path = dir.resolve("output.${format.name.lowercase()}")
                val frames = if (format == ExportFormat.PNG) listOf(red) else listOf(red, green)
                assertIs<ExportResult.Success>(FrameExporter.export(frames, 10, format, path))
                when (format) {
                    ExportFormat.PNG -> assertEquals(red.getRGB(1, 1), ImageIO.read(path.toFile()).getRGB(1, 1))
                    ExportFormat.ZIP -> ZipFile(path.toFile()).use { zip ->
                        assertEquals(2, zip.size())
                        assertEquals(red.getRGB(1, 1), ImageIO.read(zip.getInputStream(zip.getEntry("frame-000000.png"))).getRGB(1, 1))
                        assertEquals(green.getRGB(1, 1), ImageIO.read(zip.getInputStream(zip.getEntry("frame-000001.png"))).getRGB(1, 1))
                    }
                    ExportFormat.GIF -> ImageIO.createImageInputStream(path.toFile()).use { input ->
                        val reader = ImageIO.getImageReadersByFormatName("gif").next()
                        try {
                            reader.input = input; assertEquals(2, reader.getNumImages(true))
                            assertEquals(red.getRGB(1, 1), reader.read(0).getRGB(1, 1)); assertEquals(green.getRGB(1, 1), reader.read(1).getRGB(1, 1))
                            val tree = reader.getImageMetadata(0).getAsTree("javax_imageio_gif_image_1.0")
                            val node = (0 until tree.childNodes.length).map { tree.childNodes.item(it) }.first { it.nodeName == "GraphicControlExtension" }
                            assertEquals("10", node.attributes.getNamedItem("delayTime").nodeValue)
                        } finally { reader.dispose() }
                    }
                    ExportFormat.MOV -> NIOUtils.readableChannel(path.toFile()).use { channel ->
                        val header = Files.readAllBytes(path)
                        assertEquals("ftyp", String(header, 4, 4, Charsets.US_ASCII)); assertEquals("qt  ", String(header, 8, 4, Charsets.US_ASCII))
                        val track = assertNotNull(MP4Demuxer.createMP4Demuxer(channel).videoTrack)
                        for (expected in listOf(red, green)) {
                            val packet = assertNotNull(track.nextFrame()); assertEquals(10, packet.timescale); assertEquals(1L, packet.duration)
                            val bytes = ByteArray(packet.data.remaining()); packet.data.get(bytes)
                            assertEquals(expected.getRGB(1, 1), ImageIO.read(ByteArrayInputStream(bytes)).getRGB(1, 1))
                        }
                        assertEquals(null, track.nextFrame())
                    }
                }
            }
        } finally { dir.toFile().deleteRecursively() }
    }
    @Test fun transparentPngAndFailuresDoNotReplaceOutput() {
        val dir = Files.createTempDirectory("vibetoon-export-errors")
        try {
            val path = dir.resolve("result.png"); val img = image(0x40204080)
            assertIs<ExportResult.Success>(FrameExporter.export(listOf(img), 10, ExportFormat.PNG, path))
            assertEquals(img.getRGB(0, 0), ImageIO.read(path.toFile()).getRGB(0, 0))
            val existing = Files.readAllBytes(path)
            assertIs<ExportResult.Failure>(FrameExporter.export(listOf(image(0xff000000.toInt())), 10, ExportFormat.PNG, path))
            assertContentEquals(existing, Files.readAllBytes(path))
            assertIs<ExportResult.Failure>(FrameExporter.export(emptyList(), 10, ExportFormat.ZIP, dir.resolve("bad.zip")))
            assertIs<ExportResult.Failure>(FrameExporter.export(listOf(img, img), 10, ExportFormat.PNG, dir.resolve("two.png")))
            assertIs<ExportResult.Failure>(FrameExporter.export(listOf(img), 24, ExportFormat.GIF, dir.resolve("bad.gif")))
            assertIs<ExportResult.Failure>(FrameExporter.export(listOf(img), 10, ExportFormat.PNG, dir.resolve("missing/file.png")))
            assertTrue(Files.list(dir).use { it.count() } == 1L)
        } finally { dir.toFile().deleteRecursively() }
    }
}
