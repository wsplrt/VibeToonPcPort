package com.vibetoon.desktop

import com.vibetoon.nativebridge.LayerInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Sprint 8 model coverage: per-layer cels with real exposure, layer creation/grouping/deletion with
 * undo, editable layer opacity and the pass-through flag that must stay outside the LayerInfo ABI.
 */
class EditableCelsTest {
    private fun solidPatch(x: Int, y: Int, w: Int, h: Int, r: Int, g: Int, b: Int, a: Int): StrokePatchHistory.Patch =
        StrokePatchHistory.Patch(
            x, y, w, h,
            ByteArray(w * h * 4).also { rgba ->
                for (i in rgba.indices step 4) {
                    rgba[i] = r.toByte()
                    rgba[i + 1] = g.toByte()
                    rgba[i + 2] = b.toByte()
                    rgba[i + 3] = a.toByte()
                }
            },
        )

    private fun red(image: java.awt.image.BufferedImage, x: Int, y: Int): Int = (image.getRGB(x, y) ushr 16) and 255
    private fun green(image: java.awt.image.BufferedImage, x: Int, y: Int): Int = (image.getRGB(x, y) ushr 8) and 255
    private fun alpha(image: java.awt.image.BufferedImage, x: Int, y: Int): Int = (image.getRGB(x, y) ushr 24) and 255

    @Test fun perLayerCelsExposeIndependentlyAndHoldAcrossFrames() {
        val model = EditableSessionModel.starter(16, 16)
        assertEquals(2, model.layers.size)
        assertTrue(model.hasLayerPixels(1, 0))
        assertTrue(model.hasLayerPixels(2, 0))
        assertEquals(1, model.celExposure(1, 0))

        // A blank frame gives every layer its own empty drawing instead of duplicating the previous one.
        assertTrue(model.addBlankFrame())
        assertEquals(1, model.activeFramePosition)
        assertTrue(model.hasLayerPixels(1, 1))
        assertFalse(model.celHasArt(1, 1))
        assertFalse(model.celHasArt(2, 1))

        // Drawing on layer 1 must not fill layer 2's cel on the same frame.
        assertTrue(model.recordStroke(1, solidPatch(0, 0, 2, 2, 0, 0, 0, 0), solidPatch(0, 0, 2, 2, 255, 0, 0, 255)))
        assertTrue(model.celHasArt(1, 1))
        assertFalse(model.celHasArt(2, 1))
        assertEquals(255, red(model.renderExportFrame(1), 0, 0))
        assertEquals(0, red(model.renderExportFrame(0), 0, 0))

        // Third frame, then drop layer 1's cel there so the frame-2 drawing can be held onto it.
        assertTrue(model.addBlankFrame())
        assertEquals(2, model.activeFramePosition)
        assertTrue(model.deleteCel(1, 2))
        assertFalse(model.hasLayerPixels(1, 2))
        assertTrue(model.extendCel(1, 1))
        assertEquals(2, model.celExposure(1, 1))
        assertTrue(model.hasLayerPixels(1, 2))
        assertFalse(model.celHasArt(2, 2))
        // The held drawing is exported on the frame it is held on; the untouched track stays empty.
        assertEquals(255, red(model.renderExportFrame(2), 0, 0))

        val spans = model.timelineSnapshot().cels.getValue(1)
        assertTrue(spans.any { it.start == 1 && it.length == 2 && it.hasArt })
        // Timeline undo removes the hold again but keeps the deleted cel deleted.
        assertTrue(model.undoTimeline())
        assertEquals(1, model.celExposure(1, 1))
        assertFalse(model.hasLayerPixels(1, 2))
    }

    @Test fun onionCacheOnlyDependsOnActiveCelWhenAnAdjacentFrameExposesIt() {
        val model = EditableSessionModel.starter(16, 16)
        assertFalse(model.activeCelIsSharedWithOnionNeighbor(1))
        assertTrue(model.addBlankFrame())
        assertFalse(model.activeCelIsSharedWithOnionNeighbor(1))
        assertTrue(model.deleteCel(1, 1))
        assertTrue(model.extendCel(1, 0))
        assertTrue(model.activeCelIsSharedWithOnionNeighbor(1))
        assertFalse(model.activeCelIsSharedWithOnionNeighbor(2))
        assertTrue(model.seekFrame(0))
        assertTrue(model.activeCelIsSharedWithOnionNeighbor(1))
    }

    @Test fun addCelDuplicateCelAndDeleteCelKeepOtherTracksUntouched() {
        val model = EditableSessionModel.starter(16, 16)
        assertTrue(model.addBlankFrame())
        assertTrue(model.deleteCel(2, 1))
        assertFalse(model.hasLayerPixels(2, 1))
        // A new drawing for layer 2 only.
        assertTrue(model.addCel(2, 1))
        assertTrue(model.hasLayerPixels(2, 1))
        assertFalse(model.celHasArt(2, 1))
        assertFalse(model.addCel(2, 1)) // a cel already starts here
        // Duplicating a cel appends a frame when the timeline ends.
        assertTrue(model.recordStroke(2, solidPatch(1, 1, 2, 2, 0, 0, 0, 0), solidPatch(1, 1, 2, 2, 0, 255, 0, 255)))
        assertTrue(model.duplicateCel(2, 1))
        assertEquals(3, model.frameCount)
        assertEquals(2, model.activeFramePosition)
        assertEquals(255, green(model.renderExportFrame(2), 1, 1))
        assertEquals(0, green(model.renderExportFrame(2), 6, 6))
    }

    @Test fun layerCreationGroupingAndDeletionAreUndoable() {
        val model = EditableSessionModel.starter(16, 16)
        assertEquals(2, model.layers.size)
        assertTrue(model.addLayer())
        assertEquals(3, model.layers.size)
        val newLayer = assertNotNull(model.selectedEntry)
        assertEquals(3, newLayer.info.id)
        assertTrue(newLayer.previewable)
        assertTrue(model.recordStroke(3, solidPatch(0, 0, 2, 2, 0, 0, 0, 0), solidPatch(0, 0, 2, 2, 0, 255, 0, 255)))
        assertEquals(255, green(model.renderExportFrame(0), 0, 0))

        // Undo the stroke, then the layer itself; redo restores both.
        assertTrue(model.undoEdit()?.action is EditableSessionModel.EditAction.Stroke)
        assertTrue(model.undoEdit()?.action is EditableSessionModel.EditAction.LayerStructure)
        assertEquals(2, model.layers.size)
        assertTrue(model.redoEdit() != null)
        assertEquals(3, model.layers.size)
        assertTrue(model.redoEdit() != null)
        assertEquals(255, green(model.renderExportFrame(0), 0, 0))

        // Deleting a layer removes its pixels but keeps them for undo.
        assertTrue(model.deleteLayer(model.layers.indexOfFirst { it.info.id == 3 }))
        assertEquals(2, model.layers.size)
        assertEquals(0, green(model.renderExportFrame(0), 0, 0))
        assertTrue(model.undoEdit() != null)
        assertEquals(3, model.layers.size)
        assertEquals(255, green(model.renderExportFrame(0), 0, 0))
    }

    @Test fun groupsKeepHierarchyAndSelectionStaysOnDrawableLayers() {
        val model = EditableSessionModel.starter(16, 16)
        assertTrue(model.selectLayerIndex(1))
        assertTrue(model.groupSelectedLayer())
        assertEquals(3, model.layers.size)
        val group = assertNotNull(model.layers.firstOrNull { it.info.kindCode == EditableSessionModel.GROUP_KIND })
        assertEquals(EditableSessionModel.GROUP_KIND, group.info.kindCode)
        assertFalse(group.previewable)
        val child = model.layers.first { it.info.id == 2 }
        assertEquals(group.info.id, child.info.parentId)
        // Selecting a folder is refused, so input keeps targeting a raster layer.
        assertEquals(2, model.selectedEntry?.info?.id)

        val rows = flattenLayerRows(model.currentLayerInfos, emptySet())
        assertEquals(1, rows.count { it.isGroup })
        assertEquals(1, rows.count { it.depth > 0 })

        // Undo restores the one-level hierarchy.
        assertTrue(model.undoEdit() != null)
        assertEquals(2, model.layers.size)
        assertTrue(model.layers.none { it.info.kindCode == EditableSessionModel.GROUP_KIND })
        assertEquals(-1, model.layers.first { it.info.id == 2 }.info.parentId)
    }

    @Test fun addGroupCreatesEmptyFolderAboveSelection() {
        val model = EditableSessionModel.starter(16, 16)
        assertEquals(1, model.selectedEntry?.info?.id)
        assertTrue(model.addGroup("Rig"))
        assertEquals(3, model.layers.size)
        val groupIndex = model.layers.indexOfFirst { it.info.kindCode == EditableSessionModel.GROUP_KIND }
        val group = assertNotNull(model.layers.getOrNull(groupIndex))
        assertEquals("Rig", group.info.name)
        // The selection stays on the drawable layer so painting is not silently disabled.
        assertEquals(1, model.selectedEntry?.info?.id)

        // A raster layer can be created directly inside the folder.
        assertTrue(model.addLayer(name = "inside", parentId = group.info.id))
        assertEquals(4, model.layers.size)
        val inside = assertNotNull(model.layers.firstOrNull { it.info.name == "inside" })
        assertEquals(group.info.id, inside.info.parentId)

        // Deleting the folder removes its children; undo restores all of it.
        val folderIndex = model.layers.indexOfFirst { it.info.id == group.info.id }
        assertTrue(model.deleteLayer(folderIndex))
        assertEquals(2, model.layers.size)
        assertTrue(model.undoEdit() != null)
        assertEquals(4, model.layers.size)
        assertEquals(group.info.id, model.layers.first { it.info.name == "inside" }.info.parentId)
    }

    @Test fun layerOpacityIsEditableComposedAndUndoable() {
        val model = EditableSessionModel.starter(16, 16)
        assertTrue(model.recordStroke(1, solidPatch(0, 0, 4, 4, 0, 0, 0, 0), solidPatch(0, 0, 4, 4, 200, 0, 0, 255)))
        assertTrue(model.toggleVisibility(1))
        assertEquals(200, red(model.renderExportFrame(0), 2, 2))
        assertEquals(255, alpha(model.renderExportFrame(0), 2, 2))
        assertTrue(model.setLayerOpacity(0, 0.5f))
        assertEquals(0.5f, model.layers[0].info.opacity, 0.0001f)
        // Exported frames are premultiplied, so half opacity halves coverage and keeps the colour.
        val dimmedAlpha = alpha(model.renderExportFrame(0), 2, 2)
        assertTrue(dimmedAlpha in 120..135, "expected roughly half of 255 coverage, got $dimmedAlpha")
        assertTrue(red(model.renderExportFrame(0), 2, 2) in 190..205, "colour must survive opacity")
        assertTrue(model.undoEdit() != null)
        assertEquals(1f, model.layers[0].info.opacity, 0.0001f)
        assertEquals(255, alpha(model.renderExportFrame(0), 2, 2))
    }

    @Test fun passThroughFlagStaysOutsideLayerInfo() {
        val model = EditableSessionModel(
            documentId = "doc", canvasWidth = 8, canvasHeight = 8, compositeCanvas = true,
            initialLayers = listOf(
                EditableSessionModel.LayerEntry(LayerInfo(1, "Group", 0, 0, 0, 0, 1f, true, 1, -1, "pass", false, false)),
                EditableSessionModel.LayerEntry(LayerInfo(2, "Art", 0, 0, 8, 8, 1f, true, 0, 1, "norm", false, true)),
            ),
            passThroughLayers = setOf(1),
        )
        assertEquals(setOf(1), model.passThroughLayers())
        assertEquals(setOf(1), model.currentLayerPanelState().passThrough)
        model.markPassThroughLayers(setOf(2))
        assertEquals(setOf(2), model.passThroughLayers())
        assertEquals(setOf(2), model.currentLayerPanelState().passThrough)
    }
}
