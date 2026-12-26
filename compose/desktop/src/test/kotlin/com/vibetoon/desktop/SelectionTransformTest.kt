package com.vibetoon.desktop

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Выделение и рамка трансформации (sprint 27).
 *
 * Проверяется то, что пользователь видит руками: рамка/лассо, сброс кликом вне выделения,
 * `Move`/`Scale`/`Rotate`, привязка Shift и **побайтовый** `Undo`/`Redo`.
 */
internal class SelectionTransformTest {

    private val bounds = SelectionBounds(0f, 0f, 100f, 100f)
    private val pivot = bounds.center

    @Test
    fun rectangleDraftBecomesSelection() {
        val draft = SelectionDraft(SelectionShape.RECTANGLE, ImagePoint(10f, 10f)).extend(ImagePoint(50f, 40f))
        // Живое превью во время протяжки — то же, что попадёт в коммит.
        assertEquals(SelectionBounds(10f, 10f, 50f, 40f), draft.preview.bounds)

        val selection = draft.commit()!!
        assertTrue(selection.isActive)
        assertTrue(selection.contains(ImagePoint(20f, 20f)))
        assertFalse(selection.contains(ImagePoint(5f, 5f)))
        // Протяжка в обратную сторону нормализуется в ту же рамку.
        val reversed = SelectionDraft(SelectionShape.RECTANGLE, ImagePoint(50f, 40f)).extend(ImagePoint(10f, 10f))
        assertEquals(SelectionBounds(10f, 10f, 50f, 40f), reversed.commit()!!.bounds)
        assertEquals("рамка 40×30 @ 10,10", SelectionPolicy.describe(selection))
    }

    @Test
    fun lassoUsesPointInPolygon() {
        val lasso = SelectionDraft(SelectionShape.LASSO, ImagePoint(0f, 0f))
            .extend(ImagePoint(60f, 0f))
            .extend(ImagePoint(60f, 60f))
            .commit()!!
        assertTrue(lasso.isActive, "три точки — это контур, а не клик")
        assertTrue(lasso.contains(ImagePoint(30f, 30f)), "центр треугольника выделен")
        assertFalse(lasso.contains(ImagePoint(20f, 55f)), "за гипотенузой — нет")
        assertFalse(lasso.contains(ImagePoint(-10f, -10f)), "снаружи рамки — нет")

        // Две точки лассо вырождены: трансформировать нечего.
        val twoPoints = SelectionDraft(SelectionShape.LASSO, ImagePoint(0f, 0f)).extend(ImagePoint(30f, 30f))
        assertFalse(twoPoints.preview.isActive)
        assertNull(twoPoints.commit())
    }

    @Test
    fun shortDragIsAClickNotASelection() {
        val tap = SelectionDraft(SelectionShape.RECTANGLE, ImagePoint(10f, 10f)).extend(ImagePoint(11f, 10.5f))
        assertNull(tap.commit(), "клик без протяжки не создаёт рамку")
        assertEquals(Selection.NONE, tap.preview.takeIf { it.isActive } ?: Selection.NONE)
    }

    @Test
    fun clickOutsideClearsSelection() {
        val selection = Selection(SelectionShape.RECTANGLE, listOf(ImagePoint(10f, 10f), ImagePoint(50f, 40f)))
        // Клик вне выделения — прозрачный сброс: ни рамки, ни ручек, ни трансформации.
        assertEquals(Selection.NONE, SelectionPolicy.afterClick(selection, ImagePoint(200f, 200f), additive = false))
        // Клик внутри — выделение остаётся (иначе нельзя начать трансформацию).
        assertEquals(selection, SelectionPolicy.afterClick(selection, ImagePoint(20f, 20f), additive = false))
        // Shift готовит добавление — не сбрасываем.
        assertEquals(selection, SelectionPolicy.afterClick(selection, ImagePoint(200f, 200f), additive = true))
        assertEquals(Selection.NONE, SelectionPolicy.cleared())
        val whole = SelectionPolicy.wholeCanvas(640, 480)
        assertEquals(SelectionBounds(0f, 0f, 640f, 480f), whole.bounds)
    }

    @Test
    fun handlesAreHitTestedBeforeTheBody() {
        assertEquals(TransformHandle.SE, TransformHandles.at(bounds, ImagePoint(100f, 100f)))
        assertEquals(TransformHandle.NW, TransformHandles.at(bounds, ImagePoint(0f, 0f)))
        assertEquals(TransformHandle.MOVE, TransformHandles.at(bounds, ImagePoint(50f, 50f)))
        assertEquals(TransformHandle.NONE, TransformHandles.at(bounds, ImagePoint(400f, 400f)))
        // Кольцо поворота — над рамкой; оно не должно «проигрывать» углу.
        assertEquals(TransformHandle.ROTATE, TransformHandles.at(bounds, ImagePoint(50f, -18f)))
    }

    @Test
    fun moveScaleRotateFollowTheGesture() {
        val moved = TransformPolicy.drag(
            TransformState.IDENTITY, TransformMode.MOVE, TransformHandle.MOVE,
            ImagePoint(10f, 10f), ImagePoint(30f, 25f), bounds, uniformShift = false,
        )
        assertEquals(20f, moved.translateX, 1e-4f)
        assertEquals(15f, moved.translateY, 1e-4f)
        val mapped = moved.transform(pivot, pivot)
        assertEquals(70f, mapped.x, 1e-4f)
        assertEquals(65f, mapped.y, 1e-4f)

        // Тянем правую ручку на 50 px при ширине 100 — масштаб 150 % по X и без изменений по Y.
        val scaled = TransformPolicy.drag(
            TransformState.IDENTITY, TransformMode.SCALE, TransformHandle.E,
            ImagePoint(100f, 50f), ImagePoint(150f, 50f), bounds, uniformShift = false,
        )
        assertEquals(1.5f, scaled.scaleX, 1e-4f)
        assertEquals(1f, scaled.scaleY, 1e-4f)

        // Shift на углу: масштаб равномерный.
        val uniform = TransformPolicy.drag(
            TransformState.IDENTITY, TransformMode.SCALE, TransformHandle.SE,
            ImagePoint(100f, 100f), ImagePoint(150f, 150f), bounds, uniformShift = true,
        )
        assertEquals(uniform.scaleX, uniform.scaleY, 1e-4f)
        assertTrue(uniform.scaleX > 1.4f && uniform.scaleX < 1.6f, "равномерный масштаб: ${uniform.scaleX}")

        // Поворот: ручка над рамкой уходит вправо — это +90°.
        val rotated = TransformPolicy.drag(
            TransformState.IDENTITY, TransformMode.ROTATE, TransformHandle.ROTATE,
            ImagePoint(50f, 50f - 50f), ImagePoint(50f + 50f, 50f), bounds, uniformShift = false,
        )
        assertEquals(90f, rotated.rotationDeg, 1e-3f)
        // Угол нормализуется в (-180, 180].
        assertEquals(-90f, TransformPolicy.normalizeDegrees(270f), 1e-4f)
        assertEquals(0f, TransformPolicy.normalizeDegrees(360f), 1e-4f)
        // Матрица поворота на 90° переводит (1,0) в (0,1) относительно центра.
        val m = TransformState(rotationDeg = 90f).matrix(pivot)
        assertTrue(abs(m[0]) < 1e-4f && abs(m[1] - 1f) < 1e-4f, "cos/sin 90°: ${m.toList()}")
    }

    @Test
    fun undoRedoRestoresExactlyTheSameBytes() {
        val history = EditHistory(limit = 4)
        val before = EditPayloads().withTransform(0, TransformState.IDENTITY)
        val after = before.withTransform(0, TransformState(translateX = 12.5f, rotationDeg = -33.25f))

        assertTrue(history.push("Move @ 0", before, after))
        assertFalse(history.push("пусто", after, after), "правка без изменений не пишется")
        assertEquals(1, history.undoDepth)
        assertEquals("Move @ 0", history.lastLabel)

        val undoBytes = history.undo()!!
        assertContentEquals(EditPayloadsCodec.encode(before), undoBytes, "Undo возвращает ровно прежние байты")
        assertEquals(before, history.restore(undoBytes))
        assertTrue(history.canRedo)

        val redoBytes = history.redo()!!
        assertContentEquals(EditPayloadsCodec.encode(after), redoBytes, "Redo возвращает ровно те же байты")
        assertEquals(after, history.restore(redoBytes))

        // Предел глубины: старые шаги уходят, новые работают.
        repeat(6) { index ->
            history.push(
                "step $index",
                before.withTransform(0, TransformState(translateX = index.toFloat())),
                before.withTransform(0, TransformState(translateX = index + 1f)),
            )
        }
        assertEquals(4, history.undoDepth)
        history.undo()
        assertFalse(history.canRedo.not(), "после Undo есть что повторять")
        history.push("новая", before, after)
        assertFalse(history.canRedo, "новая правка сбрасывает «вперёд»")
    }

    @Test
    fun deformGridWarpAndBlend() {
        val template = DeformGrid.template()
        assertTrue(template.isIdentity)
        val warped = template.withNode(1, 1, 0.2f, -0.1f)
        assertFalse(warped.isIdentity)
        // Центр сетки 3×3 — это как раз узел (1,1): он сместился ровно на своё смещение.
        val center = warped.warp(0.5f, 0.5f)
        assertEquals(0.7f, center.x, 1e-4f)
        assertEquals(0.4f, center.y, 1e-4f)
        // Край сетки не смещается (узлы углов не трогали).
        val corner = warped.warp(0f, 0f)
        assertEquals(0f, corner.x, 1e-4f)

        val halfway = template.blend(warped, 0.5f)
        assertEquals(0.1f, halfway.node(1, 1).dx, 1e-4f)
        assertEquals(warped, template.blend(warped, 1f))
        assertEquals(template, template.blend(warped, 0f))
        // Разные шаблоны не смешиваются: подмена формы сетки не должна «прыгать».
        assertEquals(template, template.blend(DeformGrid.template(4, 4), 0.5f))

        assertEquals(warped.reset(), template)
        val node = warped.nodeNear(0.7f, 0.4f)
        assertEquals(1, node?.col)
        assertEquals(1, node?.row)
        assertNull(warped.nodeNear(0.05f, 0.05f, tolerance = 0.01f))
    }
}
