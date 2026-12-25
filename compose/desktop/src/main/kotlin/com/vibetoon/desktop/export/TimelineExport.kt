package com.vibetoon.desktop.export

import com.vibetoon.desktop.PsdCloseTracker
import com.vibetoon.desktop.matchesPhysicalLayerSnapshot
import com.vibetoon.desktop.withPsdDocument
import com.vibetoon.domain.project.LayerFrameTimeline
import com.vibetoon.nativebridge.LayerInfo
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.nio.ByteBuffer
import java.nio.file.Path

/** Original isolated layers only. No PSD composition, offsets, visibility overrides or GPU edits.
 * All exposed layers must have the same pixel dimensions. The 64 MiB limit is a
 * conservative estimate of explicit pixel copies, not JVM/encoder/SDK memory. */
internal fun timelinePsdFrames(path: Path, expected: List<LayerInfo>, timeline: LayerFrameTimeline.Snapshot,
                               reader: IsolatedPsdReader = JniIsolatedPsdReader): List<BufferedImage> {
    require(timeline.frames.size in 1..LayerFrameTimeline.MAX_FRAMES && timeline.position in timeline.frames.indices)
    require(expected.isNotEmpty() && expected.size <= LayerFrameTimeline.MAX_LAYERS && expected.map { it.id }.toSet().size == expected.size)
    val byId = expected.withIndex().associate { it.value.id to it.index }
    val indices = timeline.frames.map { id -> if (id == null) null else requireNotNull(byId[id]) { "Unknown timeline layer" } }
    val first = indices.firstOrNull { it != null } ?: error("Timeline has no exposed layer")
    val base = expected[first]
    require(base.kindCode == 0 && base.width in 1..4096 && base.height in 1..4096 && base.width.toLong() * base.height <= 16_000_000L)
    for (index in indices.filterNotNull()) {
        val layer = expected[index]
        require(layer.kindCode == 0 && layer.width == base.width && layer.height == base.height) { "Timeline layers must have matching pixel dimensions" }
    }
    val pixelBytes = base.width.toLong() * base.height * 4
    require(pixelBytes * (indices.size + 3L) <= 64L * 1024 * 1024) { "Timeline pixel-copy estimate exceeds 64 MiB" }
    val tracker = PsdCloseTracker()
    try {
        return withPsdDocument({ reader.open(path.toAbsolutePath().toString()) }, { reader.close(it) }, tracker) { doc ->
            fun checkRecords() {
                val count = reader.count(doc)
                require(matchesPhysicalLayerSnapshot(expected, count) { reader.info(doc, it) }) { "PSD metadata changed; reopen preview" }
            }
            checkRecords()
            val stride = Math.multiplyExact(base.width, 4)
            val direct = ByteBuffer.allocateDirect(pixelBytes.toInt())
            val frames = ArrayList<BufferedImage>(indices.size)
            for (index in indices) {
                val image = BufferedImage(base.width, base.height, BufferedImage.TYPE_INT_ARGB_PRE)
                if (index != null) {
                    direct.clear()
                    check(reader.decode(doc, index, direct, stride) == stride) { "Timeline layer decode failed" }
                    val dst = (image.raster.dataBuffer as DataBufferInt).data
                    for (i in dst.indices) {
                        val at = i * 4
                        val r = direct.get(at).toInt() and 255; val g = direct.get(at + 1).toInt() and 255
                        val b = direct.get(at + 2).toInt() and 255; val a = direct.get(at + 3).toInt() and 255
                        require(r <= a && g <= a && b <= a) { "Invalid premultiplied PSD pixels" }
                        dst[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
                frames.add(image)
            }
            checkRecords() // metadata guard, not proof that pixels remained unchanged
            frames
        }
    } catch (e: Throwable) {
        val cleanup = tracker.failure
        if (e is Exception && cleanup != null && cleanup !== e && e.suppressed.none { it === cleanup })
            throw PsdExportCleanupException(e, cleanup)
        throw e
    }
}

internal fun exportTimeline(path: Path, expected: List<LayerInfo>, timeline: LayerFrameTimeline.Snapshot,
                            format: ExportFormat, output: Path,
                            reader: IsolatedPsdReader = JniIsolatedPsdReader): ExportResult {
    require(format != ExportFormat.PNG) { "Timeline export supports ZIP, GIF or MOV" }
    val frames = timelinePsdFrames(path, expected, timeline, reader)
    return FrameExporter.export(frames, 10, format, output)
}
