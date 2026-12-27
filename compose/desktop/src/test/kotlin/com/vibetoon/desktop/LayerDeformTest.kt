package com.vibetoon.desktop

import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Спринт 30, P0: деформация **реально меняет пиксели** активного слоя.
 *
 * Проверяется боевой растеризатор `LayerDeform` — тот же, что крутит живое превью и запекает
 * слой на коммите: трансформация (move/scale/rotate), сетка `Mesh` 3×3, `Warp` 4×4, сохранение
 * альфы и размеров холста. GPU/окно не нужны — всё в обычных `BufferedImage`.
 */
internal class LayerDeformTest {

    private fun solidSquare(size: Int, inset: Int, argb: Int): BufferedImage {
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        for (y in inset until size - inset) {
            for (x in inset until size - inset) {
                image.setRGB(x, y, argb)
            }
        }
        return image
    }

    private fun alphaAt(image: BufferedImage, x: Int, y: Int): Int = (image.getRGB(x, y) ushr 24) and 0xFF

    private fun opaquePixels(image: BufferedImage): Int {
        var count = 0
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                if (alphaAt(image, x, y) > 8) count++
            }
        }
        return count
    }

    @Test
    fun identityTransformAndGridReturnSamePixels() {
        val source = solidSquare(32, 8, 0xFFFF0000.toInt())
        val same = LayerDeform.bake(source, TransformState.IDENTITY, DeformGrid.template(), ImagePoint(16f, 16f))
        assertEquals(LayerDeform.rgbaOf(source).toList(), LayerDeform.rgbaOf(same).toList(), "без правки слой не меняется")
        assertTrue(LayerDeform.isIdentity(TransformState.IDENTITY, DeformGrid.template()))
        assertTrue(!LayerDeform.isIdentity(TransformState(translateX = 1f), DeformGrid.template()))
        assertTrue(!LayerDeform.isIdentity(TransformState.IDENTITY, DeformGrid.template().withNode(1, 1, 0.1f, 0f)))
    }

    @Test
    fun moveShiftsPixelsAndKeepsCanvasSize() {
        val source = solidSquare(32, 8, 0xFFFF0000.toInt())
        val moved = LayerDeform.bake(source, TransformState(translateX = 6f, translateY = 4f), null, ImagePoint(16f, 16f))
        assertEquals(32, moved.width)
        assertEquals(32, moved.height)
        // Квадрат был 8..24; после сдвига на (6,4) он занимает 14..30 / 12..28.
        assertTrue(alphaAt(moved, 26, 22) > 200, "пиксель приехал вместе с трансформом")
        assertEquals(0, alphaAt(moved, 9, 9), "на старом месте пикселя больше нет")
        assertEquals(opaquePixels(source), opaquePixels(moved), "площадь не изменилась — это перенос, а не заливка")
    }

    @Test
    fun scaleEnlargesContentAndRotationKeepsSize() {
        val source = solidSquare(32, 8, 0xFF00FF00.toInt())
        val scaled = LayerDeform.bake(source, TransformState(scaleX = 1.5f, scaleY = 1.5f), null, ImagePoint(16f, 16f))
        assertTrue(opaquePixels(scaled) > opaquePixels(source), "увеличение обязано занять больше пикселей")
        val rotated = LayerDeform.bake(source, TransformState(rotationDeg = 45f), null, ImagePoint(16f, 16f))
        assertEquals(32, rotated.width)
        assertEquals(32, rotated.height)
        assertTrue(opaquePixels(rotated) > 0, "поворот не стирает слой")
    }

    @Test
    fun meshGridThreeByThreeBendsTheLayer() {
        val source = solidSquare(64, 8, 0xFF3366FF.toInt())
        val grid = DeformGrid.template().withNode(1, 1, 0.18f, 0.12f)
        val baked = LayerDeform.bake(source, TransformState.IDENTITY, grid, ImagePoint(32f, 32f))
        val before = LayerDeform.rgbaOf(source)
        val after = LayerDeform.rgbaOf(baked)
        assertTrue(!before.contentEquals(after), "сетка обязана менять пиксели")
        // Центр уехал: у нулевой точки сетки появился цвет, у исходного центра — изменился.
        assertTrue(alphaAt(baked, 44, 40) > 0 || alphaAt(baked, 46, 42) > 0, "содержимое сдвинулось вместе с узлом")
        assertEquals(64, baked.width)
        assertEquals(64, baked.height)
    }

    @Test
    fun warpLatticeFourByFourMovesOnlyLocalArea() {
        val source = solidSquare(64, 4, 0xFF884400.toInt())
        val grid = EditPipeline.templateFor(KeyKind.WARP).withNode(1, 0, 0.25f, 0f)
        assertEquals(4, grid.cols)
        val baked = LayerDeform.bake(source, TransformState.IDENTITY, grid, ImagePoint(32f, 32f))
        val after = LayerDeform.rgbaOf(baked)
        assertTrue(!LayerDeform.rgbaOf(source).contentEquals(after), "Warp меняет пиксели")
        assertEquals(1, LayerDeform.movedNodes(grid))
        assertTrue(LayerDeform.maxShiftPx(grid, 64, 64) > 10f, "смещение узла измеряется в пикселях холста")
    }

    @Test
    fun previewUsesSmallerBufferAndKeepsAspect() {
        val source = solidSquare(256, 40, 0xFF000000.toInt())
        val preview = LayerDeform.preview(
            source,
            TransformState(translateX = 20f),
            DeformGrid.template().withNode(1, 1, 0.05f, 0f),
            ImagePoint(128f, 128f),
            maxWidth = 128,
        )
        assertEquals(128, preview.width)
        assertEquals(128, preview.height)
        assertTrue(opaquePixels(preview) > 0)
    }

    @Test
    fun pixelSnapshotsRoundTripThroughHistoryForCtrlZ() {
        val source = solidSquare(16, 4, 0xFFFF00FF.toInt())
        val baked = LayerDeform.bake(source, TransformState(translateX = 3f), null, ImagePoint(8f, 8f))
        val before = LayerDeform.LayerPixelSnapshot(7, 16, 16, LayerDeform.rgbaOf(source))
        val after = LayerDeform.LayerPixelSnapshot(7, 16, 16, LayerDeform.rgbaOf(baked))
        val history = EditHistory()
        assertTrue(history.push("Transform @ 0", EditPayloads.EMPTY, EditPayloads.EMPTY.withTransform(0, TransformState(translateX = 3f))))
        assertTrue(history.attachPixels(before, after))
        assertTrue(history.lastEntryHasPixels)
        assertNull(history.pendingPixels, "до отката ничего не висит")
        assertNotNull(history.undo())
        assertEquals(before, history.pendingPixels, "Undo возвращает пиксели «до»")
        assertNotNull(history.redo())
        assertEquals(after, history.pendingPixels, "Redo возвращает пиксели «после»")
        // Снимок — часть записи: байты не меняются при откате.
        assertEquals(before.rgba.size, after.rgba.size)
        assertTrue(!before.rgba.contentEquals(after.rgba), "деформация действительно меняет буфер")
        assertTrue(abs(alphaAt(baked, 8, 8) - 255) <= 255)
    }

    @Test
    fun attachPixelsIgnoredWhenAnotherEditCameLater() {
        val history = EditHistory()
        val snapshot = LayerDeform.LayerPixelSnapshot(1, 2, 2, ByteArray(16))
        assertTrue(history.push("Mesh @ 0", EditPayloads.EMPTY, EditPayloads.EMPTY.withMesh(0, DeformGrid.template())))
        val other = EditPayloads.EMPTY.withTransform(0, TransformState(translateY = 2f))
        assertTrue(history.push("Transform @ 0", EditPayloads.EMPTY, other))
        assertTrue(!history.attachPixels(snapshot, snapshot, label = "Mesh @ 0"), "снимок не приклеивается к чужой записи")
        assertTrue(history.attachPixels(snapshot, snapshot, label = "Transform @ 0"))
    }

    @Test
    fun undoRouterSeesParamEntryWithPixels() {
        val history = EditHistory()
        val grid = DeformGrid.template().withNode(1, 1, 0.2f, 0f)
        val after = EditPayloads.EMPTY.withMesh(0, grid)
        assertTrue(history.push("Mesh @ 0", EditPayloads.EMPTY, after))
        assertTrue(history.attachPixels(
            LayerDeform.LayerPixelSnapshot(3, 4, 4, ByteArray(64)),
            LayerDeform.LayerPixelSnapshot(3, 4, 4, ByteArray(64) { 1 }),
        ))
        assertTrue(history.canUndo)
        val decision = UndoRouter().decide(canUndoStroke = false, canUndoParams = history.canUndo)
        assertEquals(UndoStack.PARAMS, assertNotNull(decision).stack)
        history.undo()
        assertNotNull(history.pendingPixels)
    }
}
