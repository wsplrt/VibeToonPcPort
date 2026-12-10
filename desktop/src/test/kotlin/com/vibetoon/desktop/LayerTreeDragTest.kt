package com.vibetoon.desktop

import com.vibetoon.nativebridge.LayerInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LayerTreeDragTest {
    private fun model(vararg rows: Triple<Int, Int, Int>): EditableSessionModel = EditableSessionModel(
        documentId = "tree", canvasWidth = 4, canvasHeight = 4, compositeCanvas = true,
        initialLayers = rows.map { (id, parent, kind) ->
            val size = if (kind == 0) 4 else 0
            EditableSessionModel.LayerEntry(LayerInfo(id, "$id", 0, 0, size, size, 1f, true, kind, parent,
                if (kind == 0) "norm" else "pass", false, kind == 0))
        },
    )

    private fun EditableSessionModel.ids() = currentLayerInfos.map { it.id }
    private fun EditableSessionModel.parentOf(id: Int) = currentLayerInfos.first { it.id == id }.parentId
    private fun EditableSessionModel.indexOf(id: Int) = currentLayerInfos.indexOfFirst { it.id == id }
    private fun EditableSessionModel.rows(collapsed: Set<Int> = emptySet()) = flattenLayerRows(currentLayerInfos, collapsed)

    @Test fun siblingMovesCarryBothSubtreesAndUndoKeepsPixelBuffers() {
        // Folder 2 precedes its own children; folder 5 follows them (both PSD layouts occur).
        val session = model(Triple(2, -1, 1), Triple(1, 2, 0), Triple(3, 2, 0),
            Triple(4, 5, 0), Triple(5, -1, 1))
        assertTrue(session.putInitialLayerPixels(1, ByteArray(4 * 4 * 4) { 23 }))
        val pixels = session.layerPixelsForFrame(1)
        assertTrue(session.moveLayer(session.indexOf(2), 1))
        assertEquals(listOf(4, 5, 2, 1, 3), session.ids())
        assertEquals(listOf(2, 3, 1, 5, 4), session.rows().map { it.layer.id })
        assertEquals(2, session.parentOf(1))
        assertEquals(1, session.selectedEntry?.info?.id)
        assertSame(pixels, session.layerPixelsForFrame(1))
        assertEquals(0, session.retainedDetachedBytes)
        assertTrue(session.undoEdit()?.action is EditableSessionModel.EditAction.LayerStructure)
        assertEquals(listOf(2, 1, 3, 4, 5), session.ids())
        assertSame(pixels, session.layerPixelsForFrame(1))
        assertTrue(session.redoEdit() != null)
        assertEquals(listOf(4, 5, 2, 1, 3), session.ids())
        assertSame(pixels, session.layerPixelsForFrame(1))
    }

    @Test fun dropIntoThenBetweenAndMoveOutPreserveHierarchy() {
        val session = model(Triple(1, -1, 0), Triple(2, -1, 2), Triple(3, 2, 0),
            Triple(4, 2, 0), Triple(5, -1, 0))
        assertTrue(session.applyLayerDrop(1, LayerDropTarget.Inside(2)))
        assertEquals(2, session.parentOf(1))
        assertEquals(listOf(5, 2, 1, 4, 3), session.rows().map { it.layer.id })
        assertTrue(session.applyLayerDrop(5, LayerDropTarget.After(4)))
        assertEquals(2, session.parentOf(5))
        assertEquals(listOf(2, 1, 4, 5, 3), session.rows().map { it.layer.id })
        assertTrue(session.moveLayerOutOfGroup(5))
        assertEquals(-1, session.parentOf(5))
        assertEquals(listOf(5, 2, 1, 4, 3), session.rows().map { it.layer.id })
        assertTrue(session.undoEdit() != null)
        assertEquals(2, session.parentOf(5))
        assertTrue(session.undoEdit() != null)
        assertEquals(-1, session.parentOf(5))
        assertTrue(session.undoEdit() != null)
        assertEquals(-1, session.parentOf(1))
    }

    @Test fun cannotReparentIntoOwnSubtreeOrDivider() {
        val session = model(Triple(1, -1, 1), Triple(2, 1, 1), Triple(3, 2, 0),
            Triple(4, -1, 0), Triple(5, -1, 3))
        // Циклы: нельзя уронить папку в собственного потомка, и нельзя «на себя».
        assertFalse(session.applyLayerDrop(1, LayerDropTarget.Inside(2)))
        assertFalse(session.applyLayerDrop(1, LayerDropTarget.Before(3)))
        assertFalse(session.applyLayerDrop(1, LayerDropTarget.After(1)))
        // Разделитель секции родителем быть не может.
        assertFalse(session.applyLayerDrop(4, LayerDropTarget.Inside(5)))
        assertEquals(listOf(1, 2, 3, 4, 5), session.ids())
        assertNull(session.undoEdit())
    }

    @Test fun droppingLayerOntoPlainLayerMakesItTheParent() {
        // Фича из теста: перетащили слой 4 на обычный пиксельный слой 3 — 3 становится
        // родителем 4 (папкой без собственной маски), 4 уходит в его дети.
        val session = model(Triple(1, -1, 0), Triple(2, -1, 0), Triple(3, -1, 0), Triple(4, -1, 0))
        assertTrue(session.applyLayerDrop(4, LayerDropTarget.Inside(3)))
        assertEquals(3, session.parentOf(4))
        assertTrue(session.isFolder(3))
        assertTrue(session.rows().any { it.layer.id == 4 && it.depth == 1 })
        assertTrue(session.moveLayerOutOfGroup(4))
        assertEquals(-1, session.parentOf(4))
    }

    @Test fun groupingFolderAndItsSelectedChildDoesNotFlattenTheSubtree() {
        val session = model(Triple(1, -1, 0), Triple(2, -1, 1), Triple(3, 2, 0),
            Triple(4, 2, 0), Triple(5, -1, 0))
        assertTrue(session.selectLayerById(3))
        assertTrue(session.groupLayers(listOf(3, 2, 5, 2, 999), "Grouped"))
        assertEquals(6, session.parentOf(2))
        assertEquals(6, session.parentOf(5))
        assertEquals(2, session.parentOf(3))
        assertEquals(3, session.selectedEntry?.info?.id)
        assertEquals(listOf(6, 1), session.rows(setOf(6)).map { it.layer.id })
        assertTrue(session.undoEdit() != null)
        assertEquals(listOf(1, 2, 3, 4, 5), session.ids())
        assertEquals(-1, session.parentOf(2))
        assertEquals(2, session.parentOf(3))
    }

    @Test fun folderSeparatorsPaintOutsideTheVisibleBlock() {
        val session = model(Triple(1, -1, 0), Triple(2, -1, 2), Triple(3, 2, 0), Triple(4, 2, 0))
        val expanded = session.rows()
        assertEquals(listOf(2, 4, 3, 1), expanded.map { it.layer.id })
        // Below an expanded folder the separator belongs under its last visible child...
        assertEquals(LayerDropTarget.After(3), resolveDropIndicator(expanded, LayerDropTarget.After(2)))
        // ...while a folded folder keeps the line on its own row, and other kinds pass through.
        assertEquals(LayerDropTarget.After(2), resolveDropIndicator(session.rows(setOf(2)), LayerDropTarget.After(2)))
        assertEquals(LayerDropTarget.Before(4), resolveDropIndicator(expanded, LayerDropTarget.Before(4)))
        assertEquals(LayerDropTarget.Inside(2), resolveDropIndicator(expanded, LayerDropTarget.Inside(2)))
        assertNull(resolveDropIndicator(expanded, null))
        assertEquals(LayerDropTarget.After(9), resolveDropIndicator(expanded, LayerDropTarget.After(9)))
    }

    @Test fun groupingInterleavedLayersLandsOnTheTopmostMember() {
        val session = model(Triple(1, -1, 0), Triple(2, -1, 0), Triple(3, -1, 0), Triple(4, -1, 0))
        assertTrue(session.groupLayers(listOf(2, 4)))
        // The untouched layer 3 keeps its place; the new folder sits where layer 4 was.
        assertEquals(listOf(1, 3, 2, 4, 5), session.ids())
        assertEquals(listOf(5, 4, 2, 3, 1), session.rows().map { it.layer.id })
        assertEquals(-1, session.parentOf(5))
        assertEquals(5, session.parentOf(2))
        assertEquals(5, session.parentOf(4))
        // Grouping unrelated layers must not steal the paint target.
        assertEquals(1, session.selectedEntry?.info?.id)
    }

    @Test fun emptyCollapsedFolderStillHasDistinctDropZones() {
        val session = model(Triple(1, -1, 0), Triple(2, -1, 2))
        val rows = session.rows(setOf(2))
        val folder = rows.first()
        assertTrue(folder.isGroup)
        assertFalse(folder.hasChildren)
        assertFalse(folder.expanded)
        assertEquals(LayerDropTarget.Before(2), resolveLayerDropTarget(folder, 0.1f))
        assertEquals(LayerDropTarget.Inside(2), resolveLayerDropTarget(folder, 0.5f))
        assertEquals(LayerDropTarget.After(2), resolveLayerDropTarget(folder, 0.9f))
        assertEquals(LayerDropTarget.After(1), resolveLayerDropTarget(rows.last(), 0.9f))
        assertTrue(session.applyLayerDrop(1, LayerDropTarget.Inside(2)))
        assertEquals(listOf(2), session.rows(setOf(2)).map { it.layer.id })
    }

    @Test fun folderLockVisibilityAndOpacityAffectDescendantArtWithoutChangingJniDto() {
        val session = model(Triple(1, -1, 1), Triple(2, 1, 0), Triple(3, -1, 0))
        val blank = StrokePatchHistory.Patch(0, 0, 1, 1, ByteArray(4))
        val paint = StrokePatchHistory.Patch(0, 0, 1, 1, byteArrayOf(127, 0, 0, -1))
        assertTrue(session.toggleLayerLock(1))
        assertEquals(setOf(1), session.currentLayerPanelState().locked)
        assertTrue(session.isLayerLockedEffective(2))
        assertFalse(session.isLayerLockedEffective(3))
        assertFalse(session.recordStroke(2, blank, paint))
        assertTrue(session.toggleLayerLock(1))
        assertTrue(session.recordStroke(2, blank, paint))
        assertTrue(session.setLayerOpacity(session.indexOf(1), 0.5f))
        assertEquals(0.5f, session.effectiveLayerOpacity(2))
        assertEquals(128, session.renderExportFrame(0).getRGB(0, 0) ushr 24)
        assertTrue(session.toggleVisibility(session.indexOf(1)))
        assertFalse(session.isEffectivelyVisible(2))
        assertEquals(0, session.renderExportFrame(0).getRGB(0, 0))
    }
}
