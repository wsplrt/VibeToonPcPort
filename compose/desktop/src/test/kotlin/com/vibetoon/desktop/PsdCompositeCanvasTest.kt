package com.vibetoon.desktop

import com.vibetoon.nativebridge.LayerInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Regression coverage for large PSD canvases: the live view must stay a real composite of the whole
 * canvas instead of falling back to the selected-layer-only (scattered pieces) view, and a hidden
 * parent folder must hide its children in both the scene and the CPU export.
 */
class PsdCompositeCanvasTest {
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

    @Test fun canvasesAbovePreviewPixelLimitStillComposite() {
        // 5000x5000 = 25M px: above the 4096/16M-px preview limits that used to force the fallback view.
        assertTrue(canCompositePsdCanvas(5000, 5000))
        assertTrue(canCompositePsdCanvas(4097, 10))
        assertTrue(canCompositePsdCanvas(MAX_COMPOSITE_CANVAS_SIDE, 1))
        assertFalse(canCompositePsdCanvas(0, 10))
        assertFalse(canCompositePsdCanvas(MAX_COMPOSITE_CANVAS_SIDE + 1, 10))
    }

    @Test fun visibleLayersArePrioritizedAheadOfHiddenLargeLayers() {
        val records = listOf(
            LayerInfo(10, "hidden-large", 0, 0, 3000, 3000, 1f, false, 0, -1, "norm", false, true),
            LayerInfo(11, "visible-large", 0, 0, 2500, 2500, 1f, true, 0, -1, "norm", false, true),
            LayerInfo(12, "hidden-small", 0, 0, 8, 8, 1f, false, 0, -1, "norm", false, true),
            LayerInfo(13, "visible-small", 0, 0, 8, 8, 1f, true, 0, -1, "norm", false, true),
            LayerInfo(14, "folder", 0, 0, 0, 0, 1f, true, EditableSessionModel.GROUP_KIND, -1, "norm", false, false),
        )
        // Even when the requested layer is hidden, visible art must consume the working-set budget first.
        assertEquals(listOf(1, 3, 2), prioritizedPsdLayerIndices(records, initialIndex = 0) { it == 1 || it == 3 })
    }

    @Test fun largeCanvasSceneKeepsItsOwnDimensionsAndLayerOffsets() {
        val canvasW = 5000
        val canvasH = 5000
        // Small layer placed at an offset: the scene must be the logical canvas, not the layer rectangle.
        val info = LayerInfo(7, "art", 1200, 900, 300, 200, 1f, true, 0, -1, "norm", false, true)
        val model = EditableSessionModel(
            documentId = "big-psd",
            canvasWidth = canvasW,
            canvasHeight = canvasH,
            compositeCanvas = canCompositePsdCanvas(canvasW, canvasH),
            initialLayers = listOf(EditableSessionModel.LayerEntry(info, visible = true, previewable = true)),
        )
        assertTrue(model.putInitialLayerPixels(7, solidPatch(0, 0, 300, 200, 255, 0, 0, 255).rgba))
        assertTrue(model.selectLayerById(7))

        val spec = model.buildSceneSpec(setOf(7))
        assertEquals(canvasW, spec.canvasWidth)
        assertEquals(canvasH, spec.canvasHeight)
        assertEquals(1, spec.itemCount)
        assertEquals(1200f, spec.params[4])
        assertEquals(900f, spec.params[5])
        assertEquals(7, spec.activeLayerId)
        assertEquals(300, spec.activeWidth)
        assertEquals(200, spec.activeHeight)
    }

    @Test fun hiddenParentFolderHidesChildrenInSceneAndExport() {
        val group = LayerInfo(1, "Group", 0, 0, 0, 0, 1f, false, EditableSessionModel.GROUP_KIND, -1, "pass", false, false)
        val art = LayerInfo(2, "art", 0, 0, 8, 8, 1f, true, 0, 1, "norm", false, true)
        val model = EditableSessionModel(
            documentId = "grouped",
            canvasWidth = 8,
            canvasHeight = 8,
            compositeCanvas = true,
            initialLayers = listOf(
                EditableSessionModel.LayerEntry(group, visible = false, previewable = false),
                EditableSessionModel.LayerEntry(art, visible = true, previewable = true),
            ),
        )
        assertTrue(model.putInitialLayerPixels(2, solidPatch(0, 0, 8, 8, 200, 0, 0, 255).rgba))
        assertTrue(model.selectLayerById(2))
        assertTrue(model.layers[1].visible)
        assertFalse(model.isEffectivelyVisible(2))
        // The child is visible itself, but its folder is not: nothing may reach the GPU scene or the export.
        assertEquals(0, model.buildSceneSpec(setOf(2)).itemCount)
        assertEquals(0, (model.renderExportFrame(0).getRGB(2, 2) ushr 24) and 255)

        // Re-enabling the folder brings the child back everywhere: begin, layer, end.
        assertTrue(model.toggleVisibility(0))
        assertTrue(model.isEffectivelyVisible(2))
        val reopened = model.buildSceneSpec(setOf(2))
        assertEquals(3, reopened.itemCount)
        assertEquals(EditableSessionModel.GROUP_BEGIN, reopened.ops[0])
        assertEquals(EditableSessionModel.GROUP_END, reopened.ops[8])
        assertEquals(255, (model.renderExportFrame(0).getRGB(2, 2) ushr 24) and 255)
    }

    @Test fun foldersReachTheGpuSceneAsBeginEndMarkers() {
        // Папка уходит в поток сцены маркерами beginGroup/endGroup: когда у группы появится
        // маска, рендерер применит её к общему результату, а не к каждому слою по отдельности.
        val folder = LayerInfo(1, "Folder", 0, 0, 0, 0, 1f, true, EditableSessionModel.GROUP_KIND, -1, "mul ", false, false)
        val lower = LayerInfo(2, "lower", 0, 0, 8, 8, 1f, true, 0, 1, "norm", false, true)
        val upper = LayerInfo(3, "upper", 0, 0, 8, 8, 1f, true, 0, 1, "norm", false, true)
        val top = LayerInfo(4, "top", 0, 0, 8, 8, 1f, true, 0, -1, "norm", false, true)
        val model = EditableSessionModel(
            documentId = "folders",
            canvasWidth = 8,
            canvasHeight = 8,
            compositeCanvas = true,
            // Записи снизу вверх, дети папки лежат ниже самой папки.
            initialLayers = listOf(
                EditableSessionModel.LayerEntry(lower, visible = true, previewable = true),
                EditableSessionModel.LayerEntry(upper, visible = true, previewable = true),
                EditableSessionModel.LayerEntry(folder, visible = true, previewable = false),
                EditableSessionModel.LayerEntry(top, visible = true, previewable = true),
            ),
        )
        listOf(2, 3, 4).forEach { assertTrue(model.putInitialLayerPixels(it, solidPatch(0, 0, 8, 8, 10, 20, 30, 255).rgba)) }
        assertTrue(model.selectLayerById(3))

        val spec = model.buildSceneSpec(setOf(2, 3, 4))
        assertEquals(5, spec.itemCount)   // begin, lower, upper, end, top
        assertEquals(EditableSessionModel.GROUP_BEGIN, spec.ops[0])
        assertEquals(1, spec.ops[1])                       // id папки
        assertEquals(EditableSessionModel.GROUP_PASS, spec.ops[2])   // папка пробрасывает содержимое
        assertEquals(1f, spec.params[6])                   // непрозрачность уже в слоях
        assertEquals(listOf(2, 3), listOf(spec.ops[5], spec.ops[9]))   // порядок снизу вверх
        assertEquals(EditableSessionModel.GROUP_END, spec.ops[12])
        assertEquals(4, spec.ops[17])                      // слой вне папки остаётся сверху
    }

    @Test fun emptyAndHiddenFoldersStayOutOfTheScene() {
        val folder = LayerInfo(1, "Folder", 0, 0, 0, 0, 1f, true, EditableSessionModel.GROUP_KIND, -1, "pass", false, false)
        val art = LayerInfo(2, "art", 0, 0, 8, 8, 1f, true, 0, -1, "norm", false, true)
        val model = EditableSessionModel(
            documentId = "empty-folder",
            canvasWidth = 8,
            canvasHeight = 8,
            compositeCanvas = true,
            initialLayers = listOf(
                EditableSessionModel.LayerEntry(folder, visible = true, previewable = false),
                EditableSessionModel.LayerEntry(art, visible = true, previewable = true),
            ),
        )
        assertTrue(model.putInitialLayerPixels(2, solidPatch(0, 0, 8, 8, 5, 5, 5, 255).rgba))
        assertTrue(model.selectLayerById(2))
        // Папка без детей не даёт маркеров.
        val spec = model.buildSceneSpec(setOf(2))
        assertEquals(1, spec.itemCount)
        assertEquals(0, spec.ops[0])
    }

    @Test fun clippedLayersKeepTheirFlagInTheGpuScene() {
        // Клиппинг отдаётся в Direct3D 11 флагом ops[i*4+3]: основание без флага,
        // клиппированный слой с флагом — рендерер ограничивает его альфой основания.
        val base = LayerInfo(20, "base", 0, 0, 8, 8, 1f, true, 0, -1, "norm", false, true)
        val clipped = LayerInfo(21, "clipped", 0, 0, 8, 8, 1f, true, 0, -1, "norm", true, true)
        val model = EditableSessionModel(
            documentId = "clipped",
            canvasWidth = 8,
            canvasHeight = 8,
            compositeCanvas = true,
            // Порядок массива — снизу вверх: основание первое, клиппированный слой над ним.
            initialLayers = listOf(
                EditableSessionModel.LayerEntry(base, visible = true, previewable = true),
                EditableSessionModel.LayerEntry(clipped, visible = true, previewable = true),
            ),
        )
        assertTrue(model.putInitialLayerPixels(20, solidPatch(0, 0, 8, 8, 0, 0, 0, 255).rgba))
        assertTrue(model.putInitialLayerPixels(21, solidPatch(0, 0, 8, 8, 255, 0, 0, 255).rgba))
        assertTrue(model.selectLayerById(21))

        val spec = model.buildSceneSpec(setOf(20, 21))
        assertEquals(2, spec.itemCount)
        // Сцена идёт снизу вверх: первым должен быть слой-основание без клиппинга.
        val baseIndex = (0 until spec.itemCount).first { spec.ops[it * 4 + 1] == 20 }
        val clippedIndex = (0 until spec.itemCount).first { spec.ops[it * 4 + 1] == 21 }
        assertTrue(clippedIndex > baseIndex)
        assertEquals(0, spec.ops[baseIndex * 4 + 3])
        assertEquals(1, spec.ops[clippedIndex * 4 + 3])
    }
}
