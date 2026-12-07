package com.vibetoon.desktop

import com.vibetoon.desktop.export.ExportFormat
import com.vibetoon.desktop.export.ExportResult
import com.vibetoon.desktop.export.FrameExporter
import com.vibetoon.nativebridge.LayerInfo
import java.nio.file.Files
import java.util.zip.ZipFile
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class EditableSessionModelTest {
    private fun solidPatch(x: Int, y: Int, w: Int, h: Int, r: Int, g: Int, b: Int, a: Int): StrokePatchHistory.Patch {
        val bytes = ByteArray(w * h * 4)
        for (i in 0 until w * h) {
            bytes[i * 4] = r.toByte()
            bytes[i * 4 + 1] = g.toByte()
            bytes[i * 4 + 2] = b.toByte()
            bytes[i * 4 + 3] = a.toByte()
        }
        return StrokePatchHistory.Patch(x, y, w, h, bytes)
    }

    @Test fun starterCanvasRetainsStrokesAcrossLayersAndSupportsVisibilityAndReorderUndo() {
        val session = EditableSessionModel.starter(16, 16)
        assertEquals(2, session.layers.size)
        assertEquals(0, session.selectedIndex)

        // Draw red patch on Layer 1 at (2, 2)
        val beforeL1 = solidPatch(2, 2, 4, 4, 0, 0, 0, 0)
        val afterL1 = solidPatch(2, 2, 4, 4, 200, 0, 0, 255)
        assertTrue(session.recordStroke(1, beforeL1, afterL1))

        // Switch to Layer 2 and draw blue patch overlapping at (2, 2)
        assertTrue(session.selectLayerIndex(1))
        assertEquals(1, session.selectedIndex)
        val beforeL2 = solidPatch(2, 2, 4, 4, 0, 0, 0, 0)
        val afterL2 = solidPatch(2, 2, 4, 4, 0, 0, 200, 255)
        assertTrue(session.recordStroke(2, beforeL2, afterL2))

        // Layer 2 is on top -> exported pixel at (3,3) is blue
        val topBlue = session.renderExportFrame(0).getRGB(3, 3)
        assertEquals(0, (topBlue ushr 16) and 255)
        assertEquals(200, topBlue and 255)

        // Hide Layer 2 -> Layer 1's red stroke is preserved underneath!
        assertTrue(session.toggleVisibility(1))
        val revealedRed = session.renderExportFrame(0).getRGB(3, 3)
        assertEquals(200, (revealedRed ushr 16) and 255)
        assertEquals(0, revealedRed and 255)

        // Unhide Layer 2 via undo, then reorder Layer 2 below Layer 1 -> red is now on top!
        assertEquals(false, session.undoEdit()?.redo)
        assertEquals(topBlue, session.renderExportFrame(0).getRGB(3, 3))
        assertTrue(session.moveLayer(1, -1))
        assertEquals(listOf(2, 1), session.layers.map { it.info.id })
        assertEquals(revealedRed, session.renderExportFrame(0).getRGB(3, 3))

        // Undo reorder -> blue on top again; undo Layer 2 stroke -> red visible; redo Layer 2 stroke -> blue on top
        session.undoEdit()
        assertEquals(topBlue, session.renderExportFrame(0).getRGB(3, 3))
        session.undoEdit()
        assertEquals(revealedRed, session.renderExportFrame(0).getRGB(3, 3))
        session.redoEdit()
        assertEquals(topBlue, session.renderExportFrame(0).getRGB(3, 3))
    }

    @Test fun timelineBlankDuplicateAndFourFormatExportIncludeWorkingStrokes() {
        val session = EditableSessionModel.starter(12, 12)
        val blank = solidPatch(4, 4, 2, 2, 0, 0, 0, 0)
        val green = solidPatch(4, 4, 2, 2, 0, 255, 0, 255)
        assertTrue(session.recordStroke(1, blank, green))

        // Duplicate Frame 1 -> Frame 2 starts with the green stroke
        assertTrue(session.duplicateActiveFrame())
        assertEquals(2, session.frameCount)
        assertEquals(1, session.activeFramePosition)
        assertNotEquals(0, (session.renderExportFrame(1).getRGB(4, 4) ushr 24) and 255)

        // Add blank Frame 3 -> clean transparent frame
        assertTrue(session.addBlankFrame())
        assertEquals(3, session.frameCount)
        assertEquals(2, session.activeFramePosition)
        assertEquals(0, (session.renderExportFrame(2).getRGB(4, 4) ushr 24) and 255)

        // Draw red on Frame 3
        val red = solidPatch(1, 1, 2, 2, 255, 0, 0, 255)
        assertTrue(session.recordStroke(1, solidPatch(1, 1, 2, 2, 0, 0, 0, 0), red))

        val dir = Files.createTempDirectory("vibetoon editable export test ")
        try {
            val singlePng = dir.resolve("active.png")
            val pngRes = FrameExporter.export(session.renderAllExportFrames(singleActiveOnly = true), 10, ExportFormat.PNG, singlePng)
            assertTrue(pngRes is ExportResult.Success && pngRes.frameCount == 1)
            val readPng = ImageIO.read(singlePng.toFile())
            assertEquals(255, (readPng.getRGB(1, 1) ushr 16) and 255)

            for (format in listOf(ExportFormat.ZIP, ExportFormat.GIF, ExportFormat.MOV)) {
                val out = dir.resolve("anim.${format.name.lowercase()}")
                val res = FrameExporter.export(session.renderAllExportFrames(singleActiveOnly = false), 10, format, out)
                assertTrue(res is ExportResult.Success && res.frameCount == 3, "Failed $format: $res")
                assertTrue(Files.size(out) > 0)
            }
            ZipFile(dir.resolve("anim.zip").toFile()).use { zip ->
                assertEquals(3, zip.size())
            }
        } finally {
            Files.walk(dir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }

    @Test fun sceneSpecRespectsVisibilityOffsetAndBlendModes() {
        val l1 = LayerInfo(10, "bg", 5, 7, 20, 30, 0.5f, true, 0, -1, "norm", false, true)
        val l2 = LayerInfo(20, "mul", 0, 0, 20, 30, 1f, true, 0, -1, "mul ", true, true)
        val session = EditableSessionModel(
            documentId = "psd",
            canvasWidth = 64,
            canvasHeight = 64,
            compositeCanvas = true,
            initialLayers = listOf(
                EditableSessionModel.LayerEntry(l1, visible = true, previewable = true),
                EditableSessionModel.LayerEntry(l2, visible = true, previewable = true),
            ),
        )
        session.selectLayerById(20)
        val spec = session.buildSceneSpec(setOf(10, 20))
        assertEquals(2, spec.itemCount)
        assertEquals(20, spec.activeLayerId)
        assertEquals(1, spec.ops[4 + 2]) // mul -> kMultiply (1)
        assertEquals(1, spec.ops[4 + 3]) // clipped flag
        assertEquals(5f, spec.params[4])
        assertEquals(7f, spec.params[5])

        // Hide layer 10 -> only 1 item in scene
        session.toggleVisibility(0)
        val afterHide = session.buildSceneSpec(setOf(10, 20))
        assertEquals(1, afterHide.itemCount)
        assertEquals(20, afterHide.ops[1])
        assertFalse(session.layers[0].visible)
    }
}
