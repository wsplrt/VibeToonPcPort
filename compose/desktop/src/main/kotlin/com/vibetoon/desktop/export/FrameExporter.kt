package com.vibetoon.desktop.export

import com.vibetoon.desktop.diagnosticDetail
import com.vibetoon.desktop.diagnosticText
import com.vibetoon.desktop.relatedErrorLines

import java.awt.Color
import java.awt.image.BufferedImage
import java.awt.image.IndexColorModel
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.metadata.IIOMetadataNode
import org.jcodec.common.Codec
import org.jcodec.common.VideoCodecMeta
import org.jcodec.common.io.NIOUtils
import org.jcodec.common.model.ColorSpace
import org.jcodec.common.model.Packet
import org.jcodec.common.model.Size
import org.jcodec.containers.mp4.Brand
import org.jcodec.containers.mp4.muxer.MP4Muxer

internal enum class ExportFormat { PNG, ZIP, GIF, MOV }
internal sealed interface ExportResult {
    data class Success(val path: Path, val frameCount: Int, val note: String? = null) : ExportResult
    data class Failure(val message: String, val details: List<String> = emptyList()) : ExportResult
}

/** Exception fallback when JVM suppression is disabled; the primary stays available as cause. */
internal class EncoderCleanupException(primary: Exception, cleanup: Throwable) :
    IllegalStateException(primary.message ?: primary.javaClass.simpleName, primary) {
    init { addSuppressed(cleanup) }
}

/** Dispose exactly once without masking the primary error, including self-suppression. */
internal inline fun <T> withEncoderCleanup(cleanup: () -> Unit, action: () -> T): T {
    var primary: Throwable? = null
    try { return action() } catch (error: Throwable) { primary = error; throw error }
    finally {
        try { cleanup() } catch (error: Throwable) {
            if (primary == null) throw error
            if (primary !== error) {
                primary.addSuppressed(error)
                if (primary is Exception && primary.suppressed.none { it === error })
                    throw EncoderCleanupException(primary, error)
            }
        }
    }
}

/** The original export error remains primary even if temporary-file deletion fails. */
internal fun exportFailure(primary: Exception, deleteTemporary: () -> Unit): ExportResult.Failure {
    val cleanup = try { deleteTemporary(); null } catch (e: Exception) { e }
    val details = relatedErrorLines(primary, "Export accompanying error").toMutableList()
    if (cleanup != null) details.add("Temporary export cleanup failed; file may remain: ${diagnosticDetail(cleanup)}")
    return ExportResult.Failure("Export failed: ${diagnosticText(primary.message, primary.javaClass.simpleName)}", details)
}

/** Publish without replacement, even if a target appears after the initial existence check.
 * Requires hard-link support and a private trusted destination directory. The link and
 * temporary file are in the same directory; publication is not crash-durable. */
internal fun publishNewExport(from: Path, to: Path, unlink: (Path) -> Unit = { Files.delete(it) }) {
    Files.createLink(to, from) // create-new: never replaces an existing target
    try { unlink(from) }
    catch (e: Exception) { throw java.io.IOException("Export published but temporary unlink failed; target may exist", e) }
}

/** Internal file-operation seams; production always uses the defaults below. */
internal class ExportFileOperations(
    val createTemp: (Path) -> Path = { Files.createTempFile(it, ".vibetoon-export-", ".tmp") },
    val move: (Path, Path) -> Unit = { from, to -> publishNewExport(from, to) },
    val delete: (Path) -> Unit = { Files.deleteIfExists(it); Unit },
)

/** Frames are explicit images, not implicitly a project, a timeline or a renderer capture. */
internal object FrameExporter {
    fun export(frames: List<BufferedImage>, fps: Int, format: ExportFormat, destination: Path): ExportResult =
        exportWithFileOperations(frames, fps, format, destination, ExportFileOperations())

    internal fun exportWithFileOperations(frames: List<BufferedImage>, fps: Int, format: ExportFormat, destination: Path,
                                          files: ExportFileOperations,
                                          encode: (ExportFormat, Path, List<BufferedImage>, Int) -> Unit = ::encodeFrames): ExportResult {
        var temp: Path? = null
        return try {
            require(frames.isNotEmpty() && frames.size <= 300) { "Expected 1..300 frames" }
            require(fps in 1..60) { "FPS must be 1..60" }
            val w = frames.first().width; val h = frames.first().height
            require(w in 1..4096 && h in 1..4096 && w.toLong() * h * frames.size <= 32_000_000L) { "Frame budget exceeded" }
            require(frames.all { it.width == w && it.height == h }) { "Frame sizes differ" }
            require(format != ExportFormat.PNG || frames.size == 1) { "PNG accepts exactly one frame" }
            // GIF считает задержку в сантисекундах, но это ограничение формата, а не повод
            // отказывать в экспорте: 12/24/30/48/60 FPS квантуются с распределением остатка
            // по кадрам (см. GifTiming), средний FPS ролика остаётся заданным.
            require(format != ExportFormat.GIF || fps <= GifTiming.MAX_USEFUL_FPS) { "GIF FPS must be 1..100" }
            val target = destination.toAbsolutePath().normalize()
            require(target.fileName.toString().lowercase().endsWith(".${format.name.lowercase()}")) { "Output extension does not match format" }
            require(!Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) { "Output already exists" }
            val parent = requireNotNull(target.parent) { "Missing output directory" }
            temp = files.createTemp(parent)
            encode(format, temp, frames, fps)
            // Create-new hard link refuses even a target created after the preflight.
            files.move(temp, target)
            temp = null
            // Пометка об аппроксимации задержки: экспорт не блокируется, но пользователь
            // (и журнал) видят, что FPS в GIF квантован.
            val note = if (format == ExportFormat.GIF) GifTiming.note(frames.size, fps) else null
            ExportResult.Success(target, frames.size, note)
        } catch (e: Exception) {
            val failedTemp = temp
            temp = null // cleanup is attempted exactly once on this path, and failures are reported
            exportFailure(e) { if (failedTemp != null) files.delete(failedTemp) }
        } finally {
            if (temp != null) try { files.delete(temp) } catch (_: Exception) { }
        }
    }

    private fun encodeFrames(format: ExportFormat, temp: Path, frames: List<BufferedImage>, fps: Int) {
        when (format) {
            ExportFormat.PNG -> Files.newOutputStream(temp).use { check(ImageIO.write(frames.single(), "png", it)) { "PNG encoder unavailable" } }
            ExportFormat.ZIP -> Files.newOutputStream(temp).use { output -> ZipOutputStream(output).use { zip ->
                frames.forEachIndexed { i, image ->
                    val entry = ZipEntry("frame-${i.toString().padStart(6, '0')}.png"); entry.time = 0L
                    zip.putNextEntry(entry)
                    val png = ByteArrayOutputStream().use { output -> check(ImageIO.write(image, "png", output)) { "PNG encoder unavailable" }; output.toByteArray() }
                    zip.write(png); zip.closeEntry()
                }
            } }
            ExportFormat.GIF -> writeGif(temp, frames, fps)
            ExportFormat.MOV -> writeMov(temp, frames, fps)
        }
    }

    private fun writeGif(path: Path, frames: List<BufferedImage>, fps: Int) {
        val writer = ImageIO.getImageWritersByFormatName("gif").asSequence().firstOrNull() ?: error("GIF encoder unavailable")
        // Задержки на каждый кадр: для 10/20/25/50 FPS все одинаковые, для 12/24/30/48/60 —
        // ровно распределённый остаток (было целочисленное 100 / fps с запретом неделимых FPS).
        val delays = GifTiming.delaysCs(frames.size, fps)
        withEncoderCleanup({ writer.dispose() }) {
            val output = checkNotNull(ImageIO.createImageOutputStream(path.toFile()))
            withEncoderCleanup({ output.close() }) {
                writer.output = output; writer.prepareWriteSequence(null)
                for ((index, frame) in frames.withIndex()) {
                    val indexed = gifIndexed(frame)
                    val meta = writer.getDefaultImageMetadata(javax.imageio.ImageTypeSpecifier.createFromRenderedImage(indexed), writer.defaultWriteParam)
                    val name = meta.nativeMetadataFormatName
                    val root = meta.getAsTree(name) as IIOMetadataNode
                    val nodes = (0 until root.length).map { root.item(it) }.filterIsInstance<IIOMetadataNode>()
                    // ImageIO's default GIF metadata may substitute its own 6x6x6
                    // palette, shifting our reserved transparent index. Write the
                    // actual indexed image palette into the metadata explicitly.
                    val palette = indexed.colorModel as IndexColorModel
                    val table = nodes.first { it.nodeName == "LocalColorTable" }
                    for (i in 0 until table.length) {
                        val entry = table.item(i) as IIOMetadataNode
                        val index = entry.getAttribute("index").toInt()
                        entry.setAttribute("red", palette.getRed(index).toString())
                        entry.setAttribute("green", palette.getGreen(index).toString())
                        entry.setAttribute("blue", palette.getBlue(index).toString())
                    }
                    // The JDK GIF reader mishandles tiny interlaced frames; avoid
                    // interlacing for predictable decoding across readers.
                    nodes.first { it.nodeName == "ImageDescriptor" }.setAttribute("interlaceFlag", "FALSE")
                    val gce = nodes.first { it.nodeName == "GraphicControlExtension" }
                    gce.setAttribute("delayTime", delays[index].toString())
                    gce.setAttribute("disposalMethod", "restoreToBackgroundColor")
                    gce.setAttribute("transparentColorFlag", "TRUE")
                    gce.setAttribute("transparentColorIndex", "0")
                    meta.setFromTree(name, root)
                    writer.writeToSequence(IIOImage(indexed, null, meta), writer.defaultWriteParam)
                }
                writer.endWriteSequence()
            }
        }
    }

    // Fixed 6x6x6 RGB palette, reserving index zero for transparency. GIF has
    // binary alpha: values below 128 become transparent, the rest opaque.
    private fun gifIndexed(frame: BufferedImage): BufferedImage {
        val red = ByteArray(256); val green = ByteArray(256); val blue = ByteArray(256)
        for (r in 0..5) for (g in 0..5) for (b in 0..5) {
            val index = 1 + r * 36 + g * 6 + b
            red[index] = (r * 51).toByte(); green[index] = (g * 51).toByte(); blue[index] = (b * 51).toByte()
        }
        val model = IndexColorModel(8, 256, red, green, blue, 0)
        val indexed = BufferedImage(frame.width, frame.height, BufferedImage.TYPE_BYTE_INDEXED, model)
        for (y in 0 until frame.height) for (x in 0 until frame.width) {
            val pixel = frame.getRGB(x, y)
            val index = if (pixel ushr 24 < 128) 0 else {
                fun quantize(shift: Int): Int = (((pixel ushr shift) and 255) * 5 + 127) / 255
                1 + quantize(16) * 36 + quantize(8) * 6 + quantize(0)
            }
            indexed.raster.setSample(x, y, 0, index)
        }
        return indexed
    }

    private fun writeMov(path: Path, frames: List<BufferedImage>, fps: Int) {
        NIOUtils.writableChannel(path.toFile()).use { channel ->
            val muxer = MP4Muxer.createMP4Muxer(channel, Brand.MOV)
            val first = frames.first()
            val track = muxer.addVideoTrack(Codec.PNG, VideoCodecMeta.createSimpleVideoCodecMeta(Size(first.width, first.height), ColorSpace.RGB))
            frames.forEachIndexed { i, image ->
                // MOV PNG sample entry is declared 24-bit by JCodec: make alpha policy explicit.
                val opaque = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
                val g = opaque.createGraphics()
                try { g.color = Color.BLACK; g.fillRect(0, 0, image.width, image.height); g.drawImage(image, 0, 0, null) } finally { g.dispose() }
                val bytes = ByteArrayOutputStream().use { output -> check(ImageIO.write(opaque, "png", output)); output.toByteArray() }
                track.addFrame(Packet.createPacket(ByteBuffer.wrap(bytes), i.toLong(), fps, 1, i.toLong(), Packet.FrameType.KEY, null))
            }
            muxer.finish()
        }
    }
}
