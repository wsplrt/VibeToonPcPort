package com.vibetoon.desktop.export

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import org.jcodec.common.io.NIOUtils
import org.jcodec.containers.mp4.demuxer.MP4Demuxer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ExportEdgeTest {
    private fun frame(color: Int, w: Int = 2, h: Int = 2) = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB).apply {
        for (y in 0 until h) for (x in 0 until w) setRGB(x, y, color)
    }
    @Test fun invalidArgumentsAndOutputs() {
        val dir = Files.createTempDirectory("export-edge")
        try {
            val f = frame(0xff000000.toInt())
            val cases = listOf(
                Triple(emptyList(), 10, dir.resolve("empty.zip")),
                Triple(listOf(f), 0, dir.resolve("zero.zip")),
                Triple(listOf(f), 61, dir.resolve("fast.zip")),
                Triple(listOf(f, frame(0, 3)), 10, dir.resolve("sizes.zip")),
                Triple(List(301) { f }, 10, dir.resolve("many.zip")),
                Triple(listOf(frame(0, 4097, 1)), 10, dir.resolve("wide.zip")),
                Triple(listOf(f), 10, dir.resolve("wrong.png")),
                Triple(listOf(f), 10, dir.resolve("absent/out.zip")),
                Triple(listOf(f), 10, dir.resolve("directory.zip"))
            )
            Files.createDirectory(dir.resolve("directory.zip"))
            for ((frames, fps, target) in cases) assertIs<ExportResult.Failure>(FrameExporter.export(frames, fps, ExportFormat.ZIP, target), target.toString())
            val parentFile = dir.resolve("parent"); Files.writeString(parentFile, "keep")
            assertIs<ExportResult.Failure>(FrameExporter.export(listOf(f), 10, ExportFormat.PNG, parentFile.resolve("out.png")))
            assertEquals("keep", Files.readString(parentFile))
            assertTrue(Files.list(dir).use { stream -> stream.noneMatch { it.fileName.toString().startsWith(".vibetoon-export-") } })
            assertEquals(2, exportCli(arrayOf("--export-isolated=png", "--psd=x", "--layer=-5", "--out=y.png")))
            assertEquals(2, exportCli(arrayOf("--export-isolated=mp4", "--psd=x", "--layer=first", "--out=y.mp4")))
            assertEquals(2, exportCli(arrayOf("--export-isolated=png", "--psd=x", "--layer=first")))
        } finally { dir.toFile().deleteRecursively() }
    }
    @Test fun encoderDisposeDoesNotMaskPrimaryOrDuplicateCleanup() {
        val primary = java.io.IOException("write failed")
        val close = java.io.IOException("stream close failed")
        val dispose = IllegalStateException("writer dispose failed")
        var count = 0
        val error = assertFailsWith<java.io.IOException> {
            withEncoderCleanup({ count++; throw dispose }) {
                primary.addSuppressed(close)
                throw primary
            }
        }
        assertSame(primary, error); assertEquals(1, count)
        assertEquals(listOf(close, dispose), error.suppressed.toList())
        val report = exportFailure(error) {}
        assertTrue(report.message.contains("write failed"))
        assertTrue(report.details.any { it.contains("stream close failed") })
        assertTrue(report.details.any { it.contains("writer dispose failed") })
        val only = assertFailsWith<IllegalStateException> { withEncoderCleanup({ throw dispose }) { 7 } }
        assertSame(dispose, only)
        val same = IllegalStateException("same")
        assertSame(same, assertFailsWith<IllegalStateException> { withEncoderCleanup({ throw same }) { throw same } })
        assertTrue(same.suppressed.isEmpty())
        assertEquals(7, withEncoderCleanup({ count++ }) { 7 }); assertEquals(2, count)
    }

    private class NoSuppressionException(message: String) : Exception(message, null, false, true)

    @Test fun nestedCleanupRetainsDisabledSuppressionPrimaryAndBothFailures() {
        val primary = NoSuppressionException("encode failed")
        val close = java.io.IOException("close failed")
        val dispose = IllegalStateException("dispose failed")
        var closes = 0; var disposes = 0
        val error = assertFailsWith<EncoderCleanupException> {
            withEncoderCleanup({ disposes++; throw dispose }) {
                withEncoderCleanup({ closes++; throw close }) { throw primary }
            }
        }
        assertSame(primary, error.cause); assertEquals(1, closes); assertEquals(1, disposes)
        assertEquals(listOf(close, dispose), error.suppressed.toList())
        val report = exportFailure(error) { }
        assertTrue(report.message.contains("encode failed"))
        assertTrue(report.details.any { it.contains("close failed") })
        assertTrue(report.details.any { it.contains("dispose failed") })
        assertSame(primary, error.cause)
        val same = NoSuppressionException("same")
        assertSame(same, assertFailsWith<NoSuppressionException> { withEncoderCleanup({ throw same }) { throw same } })
    }

    @Test fun exportFailureKeepsPrimaryAndReportsTemporaryCleanupFailure() {
        val primary = IllegalStateException("encode\nfailed")
        primary.addSuppressed(IllegalArgumentException("stream\u2028close"))
        var attempts = 0
        val result = exportFailure(primary) { attempts++; throw IllegalStateException("delete failed") }
        assertEquals(1, attempts)
        assertEquals("Export failed: encode\\nfailed", result.message)
        assertTrue(result.details.any { it.contains("stream?close") })
        assertTrue(result.details.any { it.contains("Temporary export cleanup failed; file may remain") && it.contains("delete failed") })
        assertEquals(1, primary.suppressed.size)
        assertEquals(emptyList(), exportFailure(IllegalStateException("only")) {}.details)
    }

    @Test fun concurrentTargetCreationCannotReplaceExistingFile() {
        val dir = Files.createTempDirectory("export publication race with spaces ")
        try {
            for (format in ExportFormat.entries) {
                val target = dir.resolve("race.${format.name.lowercase()}")
                val sentinel = byteArrayOf(4, 2, 19, 87)
                val files = ExportFileOperations(createTemp = { parent ->
                    val temp = Files.createTempFile(parent, ".vibetoon-export-", ".tmp")
                    // Deterministically create a competitor after preflight and before publication.
                    Files.write(target, sentinel)
                    temp
                })
                val result = FrameExporter.exportWithFileOperations(listOf(frame(0xff4488cc.toInt())), 10, format, target, files)
                assertIs<ExportResult.Failure>(result)
                assertContentEquals(sentinel, Files.readAllBytes(target))
                assertEquals(1L, Files.list(dir).use { it.count() })
                Files.delete(target)
            }
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun simultaneousWritersPublishAtMostOneCompleteFile() {
        val dir = Files.createTempDirectory("export concurrent writers ")
        val executor = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            for (format in ExportFormat.entries) {
                val target = dir.resolve("race.${format.name.lowercase()}")
                val gate = java.util.concurrent.CyclicBarrier(2)
                val files = ExportFileOperations(createTemp = { parent ->
                    val temp = Files.createTempFile(parent, ".vibetoon-export-", ".tmp")
                    gate.await(10, java.util.concurrent.TimeUnit.SECONDS)
                    temp
                })
                val tasks = listOf(0xffff0000.toInt(), 0xff00ff00.toInt()).map { color ->
                    executor.submit<ExportResult> { FrameExporter.exportWithFileOperations(listOf(frame(color)), 10, format, target, files) }
                }
                val results = tasks.map { it.get(30, java.util.concurrent.TimeUnit.SECONDS) }
                assertEquals(1, results.count { it is ExportResult.Success })
                assertEquals(1, results.count { it is ExportResult.Failure })
                assertTrue(Files.size(target) > 0)
                val decoded = when (format) {
                    ExportFormat.PNG, ExportFormat.GIF -> ImageIO.read(target.toFile())
                    ExportFormat.ZIP -> java.util.zip.ZipFile(target.toFile()).use { zip ->
                        ImageIO.read(zip.getInputStream(zip.getEntry("frame-000000.png")))
                    }
                    ExportFormat.MOV -> NIOUtils.readableChannel(target.toFile()).use { channel ->
                        val track = assertNotNull(MP4Demuxer.createMP4Demuxer(channel).videoTrack)
                        val data = assertNotNull(track.nextFrame()).data
                        val bytes = ByteArray(data.remaining()); data.get(bytes)
                        ImageIO.read(ByteArrayInputStream(bytes))
                    }
                }
                assertTrue(assertNotNull(decoded).getRGB(0, 0) in listOf(0xffff0000.toInt(), 0xff00ff00.toInt()))
                assertEquals(1L, Files.list(dir).use { it.count() })
                Files.delete(target)
            }
        } finally { executor.shutdownNow(); dir.toFile().deleteRecursively() }
    }

    @Test fun unlinkFailureAfterPublicationReportsThatTargetMayExist() {
        val dir = Files.createTempDirectory("export post-publication unlink ")
        try {
            val temp = dir.resolve("encoded.tmp"); val target = dir.resolve("output.png")
            val bytes = byteArrayOf(11, 22, 33); Files.write(temp, bytes)
            val failure = java.io.IOException("simulated unlink error")
            val caught = assertFailsWith<java.io.IOException> {
                publishNewExport(temp, target) { throw failure }
            }
            assertSame(failure, caught.cause)
            assertTrue(caught.message!!.contains("target may exist"))
            assertContentEquals(bytes, Files.readAllBytes(target))
            assertContentEquals(bytes, Files.readAllBytes(temp))
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun simulatedMoveAndDeleteFailuresRetainEncodedTempForEveryFormat() {
        val dir = Files.createTempDirectory("vibetoon export failure with spaces ")
        try {
            for (format in ExportFormat.entries) {
                val path = dir.resolve("result.${format.name.lowercase()}")
                var deleteCalls = 0
                val files = ExportFileOperations(
                    move = { _, _ -> throw java.io.IOException("simulated move failure") },
                    delete = { deleteCalls++; throw java.io.IOException("simulated delete failure") },
                )
                val result = assertIs<ExportResult.Failure>(FrameExporter.exportWithFileOperations(listOf(frame(0xff4488cc.toInt())), 10, format, path, files))
                assertEquals(1, deleteCalls)
                assertTrue(result.message.contains("simulated move failure"))
                assertTrue(result.details.any { it.contains("file may remain") && it.contains("simulated delete failure") })
                assertTrue(Files.notExists(path))
                val remaining = Files.list(dir).use { stream -> stream.filter { it.fileName.toString().startsWith(".vibetoon-export-") }.toList() }
                assertEquals(1, remaining.size); assertTrue(Files.size(remaining.single()) > 0)
                Files.delete(remaining.single())
            }
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun simulatedPartialWriteAndCloseFailuresForEveryFormat() {
        val dir = Files.createTempDirectory("vibetoon partial write with spaces ")
        try {
            for (format in ExportFormat.entries) for (failDelete in listOf(false, true)) {
                val path = dir.resolve("result.${format.name.lowercase()}")
                var temp: java.nio.file.Path? = null
                var deletes = 0
                val files = ExportFileOperations(delete = {
                    deletes++
                    if (failDelete) throw java.io.IOException("simulated delete failure")
                    Files.delete(it)
                })
                val result = assertIs<ExportResult.Failure>(FrameExporter.exportWithFileOperations(
                    listOf(frame(0xff4488cc.toInt())), 10, format, path, files,
                    encode = { _, output, _, _ ->
                        temp = output
                        Files.write(output, byteArrayOf(1, 2, 3))
                        throw java.io.IOException("simulated write failure").also {
                            it.addSuppressed(java.io.IOException("simulated stream close failure"))
                        }
                    }))
                assertEquals(1, deletes); assertTrue(Files.notExists(path))
                assertTrue(result.message.contains("simulated write failure"))
                assertTrue(result.details.any { it.contains("simulated stream close failure") })
                assertEquals(failDelete, result.details.any { it.contains("simulated delete failure") })
                val tmp = requireNotNull(temp)
                assertEquals(failDelete, Files.exists(tmp))
                if (failDelete) { assertEquals(3L, Files.size(tmp)); Files.delete(tmp) }
            }
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun gifTransparencyAndTiming() {
        val dir = Files.createTempDirectory("gif-edge")
        try {
            val frame = frame(0xffff0000.toInt()); frame.setRGB(0, 0, 0x00000000)
            frame.setRGB(0, 1, 0x7fff0000); frame.setRGB(1, 0, 0x80ff0000.toInt())
            val out = dir.resolve("alpha.gif")
            assertIs<ExportResult.Success>(FrameExporter.export(listOf(frame, frame), 20, ExportFormat.GIF, out))
            ImageIO.createImageInputStream(out.toFile()).use { input ->
                val reader = ImageIO.getImageReadersByFormatName("gif").next()
                try {
                    reader.input = input
                    assertEquals(0, reader.read(0).getRGB(0, 0) ushr 24)
                    assertEquals(255, reader.read(0).getRGB(1, 1) ushr 24)
                    assertEquals(0, reader.read(0).getRGB(0, 1) ushr 24)
                    assertEquals(0xffff0000.toInt(), reader.read(0).getRGB(1, 0))
                    for (i in 0..1) {
                        val tree = reader.getImageMetadata(i).getAsTree("javax_imageio_gif_image_1.0")
                        val node = (0 until tree.childNodes.length).map { tree.childNodes.item(it) }.first { it.nodeName == "GraphicControlExtension" }
                        assertEquals("5", node.attributes.getNamedItem("delayTime").nodeValue)
                        assertEquals("TRUE", node.attributes.getNamedItem("transparentColorFlag").nodeValue)
                    }
                } finally { reader.dispose() }
            }
            // Sprint 24: одиночный GIF на 3/24/60 FPS — уже не ошибка (снят запрет
            // «GIF FPS must divide 100»). Кадр пишется с квантованной задержкой, поэтому
            // проверяем успех и корректную задержку, а не отказ.
            for ((fps, expectedCs) in listOf(3 to "33", 24 to "4", 60 to "2")) {
                val single = dir.resolve("single-$fps.gif")
                val result = FrameExporter.export(listOf(frame), fps, ExportFormat.GIF, single)
                assertIs<ExportResult.Success>(result, "$fps FPS должен экспортироваться")
                ImageIO.createImageInputStream(single.toFile()).use { input ->
                    val reader = ImageIO.getImageReadersByFormatName("gif").next()
                    try {
                        reader.input = input
                        val tree = reader.getImageMetadata(0).getAsTree("javax_imageio_gif_image_1.0")
                        val node = (0 until tree.childNodes.length).map { tree.childNodes.item(it) }
                            .first { it.nodeName == "GraphicControlExtension" }
                        assertEquals(expectedCs, node.attributes.getNamedItem("delayTime").nodeValue, "$fps fps")
                    } finally { reader.dispose() }
                }
            }
            // Настоящая ошибка осталась одна: FPS вне диапазона 1..60.
            assertIs<ExportResult.Failure>(FrameExporter.export(listOf(frame), 61, ExportFormat.GIF, dir.resolve("invalid-61.gif")))
        } finally { dir.toFile().deleteRecursively() }
    }
    @Test fun gifPalettePreservesAllCubeColorsAndTransparentIndexOnOnePixelRow() {
        val dir = Files.createTempDirectory("gif-palette")
        try {
            val image = BufferedImage(217, 1, BufferedImage.TYPE_INT_ARGB)
            image.setRGB(0, 0, 0)
            for (r in 0..5) for (g in 0..5) for (b in 0..5) {
                val index = 1 + r * 36 + g * 6 + b
                image.setRGB(index, 0, (0xff shl 24) or (r * 51 shl 16) or (g * 51 shl 8) or (b * 51))
            }
            val out = dir.resolve("cube.gif")
            assertIs<ExportResult.Success>(FrameExporter.export(listOf(image), 10, ExportFormat.GIF, out))
            val decoded = assertNotNull(ImageIO.read(out.toFile()))
            assertEquals(217, decoded.width); assertEquals(1, decoded.height)
            for (x in 0 until image.width) assertEquals(image.getRGB(x, 0), decoded.getRGB(x, 0), "x=$x")
        } finally { dir.toFile().deleteRecursively() }
    }
    @Test fun movBlackMatteAndTwentyFourFps() {
        val dir = Files.createTempDirectory("mov-edge")
        try {
            val f = frame(0x80ff0000.toInt()); f.setRGB(0, 0, 0)
            val path = dir.resolve("alpha.mov")
            assertIs<ExportResult.Success>(FrameExporter.export(listOf(f, f), 24, ExportFormat.MOV, path))
            NIOUtils.readableChannel(path.toFile()).use { channel ->
                val track = assertNotNull(MP4Demuxer.createMP4Demuxer(channel).videoTrack)
                for (i in 0..1) {
                    val packet = assertNotNull(track.nextFrame())
                    assertEquals(24, packet.timescale); assertEquals(1L, packet.duration); assertEquals(i.toLong(), packet.pts)
                    val data = ByteArray(packet.data.remaining()); packet.data.get(data)
                    val decoded = assertNotNull(ImageIO.read(ByteArrayInputStream(data)))
                    assertEquals(0xff000000.toInt(), decoded.getRGB(0, 0))
                    val red = decoded.getRGB(1, 1)
                    assertEquals(255, red ushr 24); assertTrue((red ushr 16 and 255) in 127..128)
                    assertEquals(0, red and 0xffff)
                }
            }
        } finally { dir.toFile().deleteRecursively() }
    }
}
