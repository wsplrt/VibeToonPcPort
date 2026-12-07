package com.vibetoon.desktop.export

import com.vibetoon.domain.project.LayerFrameTimeline
import com.vibetoon.nativebridge.LayerInfo
import java.nio.ByteBuffer
import java.nio.file.Path
import java.nio.file.Files
import java.io.ByteArrayInputStream
import java.util.zip.ZipFile
import javax.imageio.ImageIO
import org.jcodec.common.io.NIOUtils
import org.jcodec.containers.mp4.demuxer.MP4Demuxer
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TimelineExportTest {
    private fun layer(id: Int, w: Int = 2, h: Int = 2) = LayerInfo(id, "layer$id", 0, 0, w, h, 1f, true, 0, -1, "norm", false)
    private class Fake(var records: List<LayerInfo>) : IsolatedPsdReader {
        var opens = 0; var closes = 0; var decodes = 0; var changeOnDecode = false; var alphaPixel = false; var invalidPixel = false; var closeFailure = false
        override fun open(path: String): Long { opens++; return 1 }
        override fun count(handle: Long) = records.size
        override fun info(handle: Long, index: Int) = records[index]
        override fun decode(handle: Long, index: Int, pixels: ByteBuffer, stride: Int): Int {
            decodes++
            for (i in 0 until pixels.capacity() step 4) {
                pixels.put(i, if (index == 0) 255.toByte() else 0)
                pixels.put(i + 1, if (index == 1) 255.toByte() else 0)
                pixels.put(i + 2, 0); pixels.put(i + 3, 255.toByte())
            }
            if (alphaPixel) { pixels.put(0, 64); pixels.put(1, 0); pixels.put(2, 0); pixels.put(3, 128.toByte()) }
            if (invalidPixel) { pixels.put(0, 255.toByte()); pixels.put(3, 1) }
            if (changeOnDecode) records = records.map { it.copy(name = "changed") }
            return stride
        }
        override fun close(handle: Long) { closes++; if (closeFailure) error("close failed") }
    }
    @Test fun selectedFramesDecodeInOrderAndBlankIsTransparent() {
        val records = listOf(layer(4), layer(9)); val reader = Fake(records)
        val timeline = LayerFrameTimeline(listOf(4, 9), 4)
        timeline.insertAfter(true); timeline.expose(9); timeline.insertAfter(false)
        val frames = timelinePsdFrames(Path.of("path with spaces.psd"), records, timeline.snapshot(), reader)
        assertEquals(3, frames.size); assertEquals(0xffff0000.toInt(), frames[0].getRGB(0, 0))
        assertEquals(0xff00ff00.toInt(), frames[1].getRGB(0, 0)); assertEquals(0, frames[2].getRGB(0, 0))
        assertEquals(2, reader.decodes); assertEquals(1, reader.opens); assertEquals(1, reader.closes)
    }
    @Test fun incompatibleLayersBudgetAndUnknownIdFailBeforeOpening() {
        val timeline = LayerFrameTimeline(listOf(4, 9), 4); timeline.insertAfter(true); timeline.expose(9)
        val mismatch = listOf(layer(4), layer(9, 3)); val reader = Fake(mismatch)
        assertFailsWith<IllegalArgumentException> { timelinePsdFrames(Path.of("a"), mismatch, timeline.snapshot(), reader) }
        assertEquals(0, reader.opens)
        val big = listOf(layer(4, 4096, 4096), layer(9, 4096, 4096))
        assertFailsWith<IllegalArgumentException> { timelinePsdFrames(Path.of("a"), big, timeline.snapshot(), reader) }
        assertEquals(0, reader.opens)
        assertFailsWith<IllegalArgumentException> { timelinePsdFrames(Path.of("a"), listOf(layer(4)), timeline.snapshot(), reader) }
        assertEquals(0, reader.opens)
    }
    @Test fun changedMetadataRejectsFramesAndClosesDocument() {
        val records = listOf(layer(4), layer(9)); val reader = Fake(records); reader.changeOnDecode = true
        val timeline = LayerFrameTimeline(listOf(4, 9), 4)
        assertFailsWith<IllegalArgumentException> { timelinePsdFrames(Path.of("a"), records, timeline.snapshot(), reader) }
        assertEquals(1, reader.closes); assertTrue(reader.decodes > 0)
    }
    @Test fun fakePsdTimelineRunsRealMultiFrameEncodersInExposureOrder() {
        val records = listOf(layer(4), layer(9)); val timeline = LayerFrameTimeline(listOf(4, 9), 4)
        timeline.insertAfter(true); timeline.expose(9)
        val dir = Files.createTempDirectory("timeline encoder ")
        try {
            for (format in listOf(ExportFormat.ZIP, ExportFormat.GIF, ExportFormat.MOV)) {
                val path = dir.resolve("frames.${format.name.lowercase()}")
                val reader = Fake(records)
                assertIs<ExportResult.Success>(exportTimeline(Path.of("a"), records, timeline.snapshot(), format, path, reader))
                assertEquals(2, reader.decodes); assertEquals(1, reader.closes)
                val pixels = when (format) {
                    ExportFormat.ZIP -> ZipFile(path.toFile()).use { zip ->
                        (0..1).map { i -> ImageIO.read(zip.getInputStream(zip.getEntry("frame-${i.toString().padStart(6, '0')}.png"))).getRGB(0, 0) }
                    }
                    ExportFormat.GIF -> ImageIO.createImageInputStream(path.toFile()).use { input ->
                        val reader = ImageIO.getImageReadersByFormatName("gif").next()
                        try { reader.input = input; assertEquals(2, reader.getNumImages(true)); (0..1).map { reader.read(it).getRGB(0, 0) } }
                        finally { reader.dispose() }
                    }
                    ExportFormat.MOV -> NIOUtils.readableChannel(path.toFile()).use { channel ->
                        val track = assertNotNull(MP4Demuxer.createMP4Demuxer(channel).videoTrack)
                        (0..1).map {
                            val packet = assertNotNull(track.nextFrame()); assertEquals(10, packet.timescale); assertEquals(1L, packet.duration)
                            val bytes = ByteArray(packet.data.remaining()); packet.data.get(bytes)
                            ImageIO.read(ByteArrayInputStream(bytes)).getRGB(0, 0)
                        }
                    }
                    else -> error("Unexpected format")
                }
                assertEquals(listOf(0xffff0000.toInt(), 0xff00ff00.toInt()), pixels)
                assertIs<ExportResult.Failure>(exportTimeline(Path.of("a"), records, timeline.snapshot(), format, path, Fake(records)))
            }
        } finally { dir.toFile().deleteRecursively() }
    }
    @Test fun changedSourceDoesNotPublishTarget() {
        val records = listOf(layer(4)); val timeline = LayerFrameTimeline(listOf(4), 4)
        val reader = Fake(records).apply { changeOnDecode = true }
        val dir = Files.createTempDirectory("timeline failed export ")
        try {
            val path = dir.resolve("out.zip")
            assertFailsWith<IllegalArgumentException> { exportTimeline(Path.of("source.psd"), records, timeline.snapshot(), ExportFormat.ZIP, path, reader) }
            assertTrue(Files.notExists(path)); assertEquals(1, reader.closes)
            assertFailsWith<IllegalArgumentException> { exportTimeline(Path.of("source.psd"), records, timeline.snapshot(), ExportFormat.PNG, dir.resolve("out.png"), Fake(records)) }
        } finally { dir.toFile().deleteRecursively() }
    }
    @Test fun premultipliedAlphaAndCleanupFailureAreNotHidden() {
        val records = listOf(layer(4)); val timeline = LayerFrameTimeline(listOf(4), 4)
        val reader = Fake(records); reader.alphaPixel = true
        val pixel = timelinePsdFrames(Path.of("a"), records, timeline.snapshot(), reader).single().getRGB(0, 0)
        assertEquals(128, pixel ushr 24); assertEquals(128, (pixel ushr 16) and 255)
        reader.invalidPixel = true; reader.closeFailure = true
        val failure = assertFailsWith<IllegalArgumentException> { timelinePsdFrames(Path.of("a"), records, timeline.snapshot(), reader) }
        assertTrue(failure.suppressed.any { it.message == "close failed" })
        assertEquals(2, reader.closes)
    }
}
