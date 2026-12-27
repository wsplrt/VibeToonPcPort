package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Прямое взаимодействие с холстом (sprint 28).
 *
 * Проверяется то, что нельзя увидеть глазами в CI: попадание в ручки и узлы при разном зуме и
 * DPI, пересчёт от начала жеста, коммит в ключи `TRANSFORM`/`MESH`/`WARP` и «пустой жест не
 * попадает в историю». Математика берётся боевая — `TransformPolicy`/`DeformGrid`/`EditPipeline`.
 */
internal class EditGestureTest {

    private val scene = EditScene(
        selection = Selection(
            SelectionShape.RECTANGLE,
            listOf(ImagePoint(100f, 100f), ImagePoint(300f, 200f)),
        ),
        transform = TransformState.IDENTITY,
        grid = DeformGrid.template(),
        settings = TimelineSettings(),
        payloads = EditPayloads.EMPTY,
        frame = 0,
        canvasWidth = 800f,
        canvasHeight = 600f,
    )

    private fun screenPoint(x: Float, y: Float) = ImagePoint(x, y)

    @Test
    fun projectionRoundTripsIncludingZoom() {
        val projection = LinearCanvasProjection(scale = 2.5f, offsetX = 40f, offsetY = 15f)
        val canvas = ImagePoint(123f, 77f)
        val screen = projection.canvasToScreen(canvas)
        val back = projection.screenToCanvas(screen)
        assertEquals(canvas.x, back.x, 0.001f)
        assertEquals(canvas.y, back.y, 0.001f)
        assertEquals(0.4f, projection.canvasPxPerScreenPx(), 0.0001f)
    }

    @Test
    fun scaleHandleIsHitInCanvasSpaceAtAnyZoom() {
        val projection = LinearCanvasProjection(scale = 4f, offsetX = 0f, offsetY = 0f)
        val gesture = EditGesture()
        // Угол рамки (300, 200) в экранных координатах — это (1200, 800).
        val target = gesture.targetAt(scene, EditTool.SCALE, projection, screenPoint(1201f, 799f))
        assertEquals(EditHitKind.HANDLE, target.hit)
        assertEquals(TransformHandle.SE, target.handle)

        // Допуск считается в ЭКРАННЫХ пикселях и переводится в пиксели холста: на сильном
        // приближении он крошечный, на отдалении — шире. Клик в 20 пикселях холста от угла:
        // при зуме ×4 это мимо, при зуме ×0.25 — попадание (5 экранных пикселей от ручки).
        val nearMiss = gesture.targetAt(scene, EditTool.SCALE, projection, screenPoint(1280f, 800f))
        assertEquals(EditHitKind.NONE, nearMiss.hit)
        val zoomedOut = LinearCanvasProjection(scale = 0.25f, offsetX = 0f, offsetY = 0f)
        val sameCanvasOffset = gesture.targetAt(scene, EditTool.SCALE, zoomedOut, screenPoint(80f, 50f))
        assertEquals(EditHitKind.HANDLE, sameCanvasOffset.hit)
        assertEquals(TransformHandle.SE, sameCanvasOffset.handle)
    }

    @Test
    fun bodyDragOnlyForMoveTool() {
        val projection = LinearCanvasProjection.IDENTITY
        val gesture = EditGesture()
        val inside = screenPoint(200f, 150f)
        assertEquals(EditHitKind.BODY, gesture.targetAt(scene, EditTool.MOVE, projection, inside).hit)
        assertEquals(EditHitKind.NONE, gesture.targetAt(scene, EditTool.SCALE, projection, inside).hit)
    }

    @Test
    fun moveGestureCommitsTransformKey() {
        val projection = LinearCanvasProjection.IDENTITY
        val gesture = EditGesture()
        val start = screenPoint(200f, 150f)
        assertTrue(gesture.begin(scene, EditTool.MOVE, projection, start).active)
        gesture.drag(projection, screenPoint(240f, 170f), uniformShift = false)
        val drag = gesture.drag(projection, screenPoint(250f, 180f), uniformShift = false)
        assertEquals(50f, drag.transform.translateX, 0.5f)
        assertEquals(30f, drag.transform.translateY, 0.5f)

        val step = assertNotNull(gesture.end())
        assertEquals(50f, step.transform.translateX, 0.5f)
        // Ключ TRANSFORM появился на кадре, данные лежат в payloads.
        assertTrue(step.settings.sortedKeys.any { it.frame == 0 && it.kind == KeyKind.TRANSFORM })
        assertEquals(50f, assertNotNull(step.payloads.transformAt(0)).translateX, 0.5f)
        assertNull(gesture.end())
    }

    @Test
    fun scaleGestureIsSymmetricFromGestureStart() {
        val projection = LinearCanvasProjection.IDENTITY
        val gesture = EditGesture()
        // Берём правый нижний угол и тянем наружу, затем возвращаем назад: возврат обязан дать
        // ровно исходное состояние (пересчёт от начала жеста, а не накопление шагов).
        gesture.begin(scene, EditTool.SCALE, projection, screenPoint(300f, 200f))
        val out = gesture.drag(projection, screenPoint(400f, 300f), uniformShift = false)
        assertTrue(out.transform.scaleX > 1f && out.transform.scaleY > 1f)
        val back = gesture.drag(projection, screenPoint(300f, 200f), uniformShift = false)
        assertEquals(1f, back.transform.scaleX, 0.001f)
        assertEquals(1f, back.transform.scaleY, 0.001f)
        assertNull(gesture.end())
    }

    @Test
    fun rotateGestureSnapsWithShift() {
        val projection = LinearCanvasProjection.IDENTITY
        val gesture = EditGesture()
        val bounds = assertNotNull(scene.bounds)
        val start = ImagePoint(bounds.center.x, bounds.top - 18f)
        gesture.begin(scene, EditTool.ROTATE, projection, start)
        val snapped = gesture.drag(projection, screenPoint(20f, 170f), uniformShift = true)
        assertEquals(0f, snapped.transform.rotationDeg % TransformPolicy.SNAP_DEGREES, 0.001f)
    }

    @Test
    fun meshNodeDragCommitsNodeKey() {
        val projection = LinearCanvasProjection.IDENTITY
        val gesture = EditGesture()
        val grid = DeformGrid.template()
        val meshScene = scene.copy(grid = grid, gridKind = KeyKind.MESH, settings = TimelineSettings(), payloads = EditPayloads.EMPTY)
        // Узел сетки 1×1 — центр холста (400, 300) при 800×600. Берём его с промахом 4 px:
        // допуск попадания — 8 ЭКРАННЫХ пикселей, дальше уже «мимо узла».
        val target = gesture.begin(meshScene, EditTool.MESH, projection, screenPoint(404f, 300f))
        assertEquals(EditHitKind.NODE, target.hit)
        assertEquals(1, target.col)
        assertEquals(1, target.row)
        val drag = gesture.drag(projection, screenPoint(484f, 300f), uniformShift = false)
        val moved = assertNotNull(drag.grid).node(target.col, target.row)
        // 80 пикселей экрана — это 0.1 ширины холста.
        assertEquals(0.1f, moved.dx, 0.002f)

        val step = assertNotNull(gesture.end())
        assertTrue(step.settings.sortedKeys.any { it.kind == KeyKind.MESH })
        assertEquals(0.1f, assertNotNull(step.payloads.meshAt(0)).node(target.col, target.row).dx, 0.002f)
    }

    @Test
    fun emptyGestureProducesNoHistoryEntry() {
        val projection = LinearCanvasProjection.IDENTITY
        val gesture = EditGesture()
        gesture.begin(scene, EditTool.MOVE, projection, screenPoint(200f, 150f))
        gesture.drag(projection, screenPoint(200f, 150f), uniformShift = false)
        assertNull(gesture.end())
    }

    @Test
    fun overlayFollowsTransformAndGrid() {
        val projection = LinearCanvasProjection(scale = 2f, offsetX = 10f, offsetY = 20f)
        val moved = scene.copy(transform = TransformState(translateX = 20f, translateY = 10f))
        val overlay = EditOverlayBuilder.build(moved, EditTool.MOVE, projection)
        assertTrue(overlay.active)
        assertEquals(4, overlay.frame.size)
        assertEquals(9, overlay.handles.size)
        // Левый верхний угол рамки: холст (100,100) + сдвиг (20,10) → экран (10+240, 20+220).
        assertEquals(250f, overlay.frame[0].x, 0.5f)
        assertEquals(240f, overlay.frame[0].y, 0.5f)

        val gridOverlay = EditOverlayBuilder.build(moved, EditTool.MESH, projection)
        assertTrue(gridOverlay.gridLines.isNotEmpty())
        assertTrue(gridOverlay.nodes.isNotEmpty())
    }

    @Test
    fun cursorFollowsHoveredTarget() {
        val handle = EditTarget(EditHitKind.HANDLE, TransformHandle.ROTATE)
        assertEquals(CursorGlyph.ROTATE, EditCursorPolicy.glyphFor(EditTool.MOVE, handle))
        assertEquals(CursorGlyph.SCALE, EditCursorPolicy.glyphFor(EditTool.MOVE, EditTarget(EditHitKind.HANDLE, TransformHandle.NE)))
        assertEquals(CursorGlyph.MOVE, EditCursorPolicy.glyphFor(EditTool.MOVE, EditTarget(EditHitKind.BODY)))
        assertEquals(CursorGlyph.NODE, EditCursorPolicy.glyphFor(EditTool.MESH, EditTarget(EditHitKind.NODE, col = 0, row = 0)))
        assertEquals(CursorGlyph.MARQUEE, EditCursorPolicy.glyphFor(EditTool.SELECT_RECT, EditTarget.NONE))
    }
}
