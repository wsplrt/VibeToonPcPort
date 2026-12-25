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
import kotlin.test.assertNull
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

    @Test fun timelineBlankDuplicateAllFpsPresetsAndNoOverwriteExport() {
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

            // No-overwrite hard-link guarantee: second export to existing path fails and preserves original bytes
            val originalBytes = Files.readAllBytes(singlePng)
            val overwriteAttempt = FrameExporter.export(session.renderAllExportFrames(singleActiveOnly = true), 10, ExportFormat.PNG, singlePng)
            assertTrue(overwriteAttempt is ExportResult.Failure)
            assertTrue(originalBytes.contentEquals(Files.readAllBytes(singlePng)))

            // All 5 interactive FPS presets (2, 5, 10, 20, 25) divide 100 and export cleanly across ZIP, GIF, and MOV
            val frames = session.renderAllExportFrames(singleActiveOnly = false)
            for (fps in INTERACTIVE_FPS_PRESETS) {
                for (format in listOf(ExportFormat.ZIP, ExportFormat.GIF, ExportFormat.MOV)) {
                    val out = dir.resolve("anim_${fps}fps.${format.name.lowercase()}")
                    val res = FrameExporter.export(frames, fps, format, out)
                    assertTrue(res is ExportResult.Success && res.frameCount == 3, "Failed $format @ $fps fps: $res")
                    assertTrue(Files.size(out) > 0)
                }
            }
            ZipFile(dir.resolve("anim_10fps.zip").toFile()).use { zip ->
                assertEquals(3, zip.size())
            }
        } finally {
            Files.walk(dir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }

    @Test fun workingPixelBudgetAndPatchHistoryBudgetEnforceBoundaries() {
        // 1. Working pixel budget (MAX_WORKING_PIXEL_BYTES):
        // One 2048x2048 RGBA8 buffer is 16 MiB. Starter(2048, 2048) — два слоя по одному буферу:
        // base и cel первого кадра делят один массив (иначе слой большого PSD весил вдвое больше).
        // Явно маленький бюджет: иначе на машине с большим объёмом RAM цикл ниже
        // дублировал бы кадры гигабайтами.
        val big = EditableSessionModel.starter(2048, 2048, EditableSessionModel.MAX_WORKING_PIXEL_BYTES)
        assertEquals(32L * 1024 * 1024, big.workingBytesUsed())
        // Duplicating the frame adds 2 * 16 MiB = 32 MiB. Доводим модель ровно до границы бюджета,
        // чтобы проверка не зависела от конкретного размера лимита.
        var expectedFrames = 1
        while (big.workingBytesUsed() + 32L * 1024 * 1024 <= big.workingPixelBudget) {
            assertTrue(big.duplicateActiveFrame())
            expectedFrames++
        }
        assertEquals(big.workingPixelBudget, big.workingBytesUsed())
        // One more frame (blank or duplicate) would exceed the budget -> rejected cleanly.
        assertFalse(big.addBlankFrame())
        assertFalse(big.duplicateActiveFrame())
        assertEquals(expectedFrames, big.frameCount)
        assertEquals(big.workingPixelBudget, big.workingBytesUsed())

        // 2. Patch undo/redo budget (32 MiB / 128 entries) and caller-buffer mutation isolation:
        val small = EditableSessionModel.starter(64, 64)
        val mutableBefore = solidPatch(0, 0, 2, 2, 0, 0, 0, 0)
        val mutableAfter = solidPatch(0, 0, 2, 2, 100, 150, 200, 255)
        assertTrue(small.recordStroke(1, mutableBefore, mutableAfter))
        // Mutate caller arrays after recordStroke -> retained history must remain unaffected
        mutableBefore.rgba.fill(99)
        mutableAfter.rgba.fill(11)
        small.undoEdit()
        assertEquals(0, (small.renderExportFrame(0).getRGB(0, 0) ushr 24) and 255)
        small.redoEdit()
        assertEquals(200, small.renderExportFrame(0).getRGB(0, 0) and 255)

        // Push 135 strokes -> capped at MAX_HISTORY_ENTRIES (128), accounting stays exact
        for (i in 0 until 135) {
            val c = (i % 250) + 1
            assertTrue(small.recordStroke(1, solidPatch(0, 0, 1, 1, 0, 0, 0, 255), solidPatch(0, 0, 1, 1, c, 0, 0, 255)))
        }
        var undoneCount = 0
        while (small.undoEdit() != null) undoneCount++
        assertEquals(EditableSessionModel.MAX_HISTORY_ENTRIES, undoneCount)

        // Large patch eviction under 32 MiB cap: each 1024x1024 stroke pair = 8 MiB (4 MiB before + 4 MiB after)
        val medium = EditableSessionModel.starter(1024, 1024)
        val pZero = StrokePatchHistory.Patch(0, 0, 1024, 1024, ByteArray(4 * 1024 * 1024))
        val pOne = StrokePatchHistory.Patch(0, 0, 1024, 1024, ByteArray(4 * 1024 * 1024) { 255.toByte() })
        for (k in 0 until 5) {
            assertTrue(medium.recordStroke(1, pZero, pOne))
            assertTrue(medium.retainedPatchBytes <= EditableSessionModel.MAX_PATCH_HISTORY_BYTES)
        }
        assertEquals(EditableSessionModel.MAX_PATCH_HISTORY_BYTES, medium.retainedPatchBytes)
        // Oversize patch (>32 MiB pair: 2048x2048 pair = 32 MiB exact, 2048x2049 > 32 MiB)
        val oversizeSession = EditableSessionModel(
            "doc", 2048, 2050, true,
            listOf(EditableSessionModel.LayerEntry(LayerInfo(1, "L", 0, 0, 2048, 2050, 1f, true, 0, -1, "norm", false, true))),
        )
        val overPatch = StrokePatchHistory.Patch(0, 0, 2048, 2049, ByteArray(2048 * 2049 * 4))
        assertFalse(oversizeSession.recordStroke(1, overPatch, overPatch))
    }

    @Test fun editUndoSkipsDeletedFrameCleanlyAndTimelineUndoRestoresFrame() {
        val session = EditableSessionModel.starter(16, 16)
        // Stroke A on Frame 1
        assertTrue(session.recordStroke(1, solidPatch(0, 0, 2, 2, 0, 0, 0, 0), solidPatch(0, 0, 2, 2, 255, 0, 0, 255)))
        // Add Blank Frame 2 and draw Stroke B on Frame 2
        assertTrue(session.addBlankFrame())
        assertEquals(1, session.activeFramePosition)
        assertTrue(session.recordStroke(1, solidPatch(2, 2, 2, 2, 0, 0, 0, 0), solidPatch(2, 2, 2, 2, 0, 255, 0, 255)))
        // Delete Frame 2 -> active returns to Frame 1
        assertTrue(session.deleteActiveFrame())
        assertEquals(1, session.frameCount)
        assertEquals(0, session.activeFramePosition)

        // Calling undoEdit() now skips orphaned Stroke B on deleted Frame 2 and directly undoes Stroke A on Frame 1!
        val applied = session.undoEdit()
        assertTrue(applied != null && applied.action is EditableSessionModel.EditAction.Stroke)
        assertEquals(0, (session.renderExportFrame(0).getRGB(0, 0) ushr 24) and 255)
        assertNull(session.undoEdit())

        // Timeline undo restores Frame 2 with its green pixel intact; timeline redo removes it again
        assertTrue(session.undoTimeline())
        assertEquals(2, session.frameCount)
        assertEquals(255, (session.renderExportFrame(1).getRGB(2, 2) ushr 8) and 255)
        assertTrue(session.redoTimeline())
        assertEquals(1, session.frameCount)
    }

    @Test fun exportRespectsLayerOffsetsMultiplyBlendAndClippingMask() {
        // Base layer at offset (4, 6), 8x8, solid white (255, 255, 255, 255) with transparent border outside (4..11, 6..13)
        val baseInfo = LayerInfo(10, "base", 4, 6, 8, 8, 1f, true, 0, -1, "norm", false, true)
        // Clipped Multiply layer covering (0, 0) 16x16 with solid half-red (128, 0, 0, 255)
        val clipMulInfo = LayerInfo(20, "clipMul", 0, 0, 16, 16, 1f, true, 0, -1, "mul ", true, true)
        val session = EditableSessionModel(
            documentId = "psd-blend-clip",
            canvasWidth = 16,
            canvasHeight = 16,
            compositeCanvas = true,
            initialLayers = listOf(
                EditableSessionModel.LayerEntry(baseInfo, visible = true, previewable = true),
                EditableSessionModel.LayerEntry(clipMulInfo, visible = true, previewable = true),
            ),
        )
        assertTrue(session.putInitialLayerPixels(10, solidPatch(0, 0, 8, 8, 255, 255, 255, 255).rgba))
        assertTrue(session.putInitialLayerPixels(20, solidPatch(0, 0, 16, 16, 128, 0, 0, 255).rgba))
        session.selectLayerById(20)

        val spec = session.buildSceneSpec(setOf(10, 20))
        assertEquals(2, spec.itemCount)
        assertEquals(20, spec.activeLayerId)
        assertEquals(1, spec.ops[4 + 2]) // mul -> kMultiply (1)
        assertEquals(1, spec.ops[4 + 3]) // clipped flag
        assertEquals(4f, spec.params[4])
        assertEquals(6f, spec.params[5])

        val exported = session.renderExportFrame(0)
        // Outside base layer at (1, 1): clipped layer must be masked out -> alpha 0!
        assertEquals(0, (exported.getRGB(1, 1) ushr 24) and 255)
        // Inside base layer at (6, 8): white * (128, 0, 0) = (128, 0, 0, 255)
        val inside = exported.getRGB(6, 8)
        assertEquals(255, (inside ushr 24) and 255)
        assertEquals(128, (inside ushr 16) and 255)
        assertEquals(0, (inside ushr 8) and 255)
        assertEquals(0, inside and 255)

        // Hide base layer -> clipped layer has no visible base, so entire frame becomes transparent
        assertTrue(session.toggleVisibility(0))
        assertFalse(session.layers[0].visible)
        val hiddenBaseExport = session.renderExportFrame(0)
        assertEquals(0, (hiddenBaseExport.getRGB(6, 8) ushr 24) and 255)
    }

    @Test fun holdFrameExtendsExposureWithoutCopyingCelPixels() {
        val session = EditableSessionModel.starter(8, 8)
        assertTrue(session.recordStroke(1, solidPatch(1, 1, 2, 2, 0, 0, 0, 0), solidPatch(1, 1, 2, 2, 200, 0, 0, 255)))
        val bytesBefore = session.workingBytesUsed()
        val frameZero = session.renderExportFrame(0)

        // Hold Frame adds one frame that shows the same drawing: exposure grows, no new pixel buffer appears.
        assertTrue(session.holdFrame())
        assertEquals(2, session.frameCount)
        assertEquals(1, session.activeFramePosition)
        assertEquals(bytesBefore, session.workingBytesUsed())
        assertEquals(0, session.celStartFrame(1, 1))
        assertEquals(2, session.celExposure(1, 1))
        assertTrue(session.celHasArt(1, 1))
        val spans = session.timelineSnapshot().cels.getValue(1)
        assertEquals(1, spans.size)
        assertEquals(0, spans[0].start)
        assertEquals(2, spans[0].length)
        assertEquals(frameZero.getRGB(2, 2), session.renderExportFrame(1).getRGB(2, 2))
        assertEquals(255, (session.renderExportFrame(1).getRGB(2, 2) ushr 24) and 255)

        // A hold is one shared cel, not two drawings: strokes applied while the held frame is active edit it.
        assertEquals(0, session.celStartFrame(1, 1))
        assertTrue(session.recordStroke(1, solidPatch(4, 4, 2, 2, 0, 0, 0, 0), solidPatch(4, 4, 2, 2, 0, 0, 200, 255)))
        assertEquals(0, session.celStartFrame(1, 1))
        assertEquals(255, (session.renderExportFrame(0).getRGB(4, 4) ushr 24) and 255)

        // Undo restores the single-frame timeline, including exposure and playhead.
        assertTrue(session.undoTimeline())
        assertEquals(1, session.frameCount)
        assertEquals(0, session.activeFramePosition)
        assertEquals(1, session.celExposure(1, 0))
    }

    @Test fun holdFrameKeepsLaterCelsInPlaceAndStopsAtFrameCap() {
        val session = EditableSessionModel.starter(8, 8)
        assertTrue(session.recordStroke(1, solidPatch(1, 1, 2, 2, 0, 0, 0, 0), solidPatch(1, 1, 2, 2, 200, 0, 0, 255)))
        // Frame 2 already owns its own cels for both layers.
        assertTrue(session.addBlankFrame())
        assertEquals(1, session.activeFramePosition)
        assertTrue(session.selectLayerById(2))
        assertTrue(session.recordStroke(2, solidPatch(2, 2, 2, 2, 0, 0, 0, 0), solidPatch(2, 2, 2, 2, 0, 0, 200, 255)))

        // Holding frame 1 holds what was visible there and lets the later cels shift one frame right.
        assertTrue(session.seekFrame(0))
        assertTrue(session.holdFrame())
        assertEquals(3, session.frameCount)
        assertEquals(1, session.activeFramePosition)
        assertEquals(0, session.celStartFrame(1, 1))
        assertEquals(2, session.celExposure(1, 1))
        assertEquals(0, session.celStartFrame(2, 1))
        assertEquals(2, session.celExposure(2, 1))
        assertEquals(2, session.celStartFrame(2, 2))
        assertEquals(1, session.celExposure(2, 2))
        // The held frame shows frame 1's composite, not frame 2's: layer 2's blue cel starts later.
        assertEquals(0, session.renderExportFrame(1).getRGB(2, 2) and 255)
        assertEquals(200, session.renderExportFrame(2).getRGB(2, 2) and 255)
        assertEquals(200, (session.renderExportFrame(1).getRGB(1, 1) ushr 16) and 255)

        // Frame cap: a full timeline rejects a hold cleanly without touching the model.
        val capped = EditableSessionModel.starter(1, 1)
        while (capped.frameCount < EditableSessionModel.MAX_FRAMES) assertTrue(capped.addBlankFrame())
        assertFalse(capped.holdFrame())
        assertEquals(EditableSessionModel.MAX_FRAMES, capped.frameCount)
    }
    @Test fun batchRippleDeleteIsAtomicAcrossTracksAndProtectsLastFrame() {
        val session = EditableSessionModel.starter(8, 8)
        assertFalse(session.rippleDeleteFrames(emptySet()))
        assertTrue(session.addBlankFrame())
        assertTrue(session.addBlankFrame())
        assertEquals(3, session.frameCount)
        assertTrue(session.seekFrame(1))
        assertTrue(session.rippleDeleteFrames(setOf(0, 1)))
        assertEquals(1, session.frameCount)
        assertEquals(0, session.activeFramePosition)
        assertFalse(session.rippleDeleteFrames(setOf(0)))
        assertTrue(session.undoTimeline())
        assertEquals(3, session.frameCount)
        assertEquals(1, session.activeFramePosition)
        assertTrue(session.redoTimeline())
        assertEquals(1, session.frameCount)
    }

    @Test fun inOutPlaybackStopsOrWrapsWithinInclusiveRange() {
        val session = EditableSessionModel.starter(8, 8)
        repeat(4) { assertTrue(session.addBlankFrame()) }
        assertTrue(session.seekFrame(0))
        assertTrue(session.stepFrameInRange(1, 3, false))
        assertEquals(1, session.activeFramePosition)
        assertTrue(session.stepFrameInRange(1, 3, false))
        assertEquals(2, session.activeFramePosition)
        assertTrue(session.stepFrameInRange(1, 3, false))
        assertEquals(3, session.activeFramePosition)
        assertFalse(session.stepFrameInRange(1, 3, false))
        assertTrue(session.stepFrameInRange(1, 3, true))
        assertEquals(1, session.activeFramePosition)
        assertFalse(session.stepFrameInRange(4, 2, true))
        assertTrue(session.seekFrame(0))
        assertTrue(session.stepFrameInRange(1, 3, true))
        assertEquals(1, session.activeFramePosition)
    }

}
