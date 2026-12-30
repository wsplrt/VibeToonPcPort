package com.vibetoon.desktop

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Спринт 29, блоки 2 и 4: три инструмента правки, опорная точка, локальная деформация `Warp`
 * с радиусом влияния, авто-ключи деформации и адаптивная верхняя панель.
 *
 * Заимствования из мобильного VibeToon проверяются по существу:
 *  * `WarpMath.POINTS = 16` (4×4) — шаблон сетки `Warp` в панели инструментов;
 *  * `DeformBrush` — спад `1 − d²/r²` и ограничение сдвига;
 *  * `DeformAutoKey` — ключ исходной формы на кадре 0 при первой правке на кадре > 0.
 */
internal class EditToolsSprint29Test {

    private fun scene(
        tool: EditTool,
        grid: DeformGrid = DeformGrid.template(WARP_LATTICE_STEPS, WARP_LATTICE_STEPS),
        pivot: ImagePoint? = null,
        warpRadiusPx: Float = 0f,
        frame: Int = 0,
        settings: TimelineSettings = TimelineSettings(),
        payloads: EditPayloads = EditPayloads.EMPTY,
    ): EditScene = EditScene(
        selection = Selection(
            SelectionShape.RECTANGLE,
            listOf(ImagePoint(80f, 60f), ImagePoint(720f, 540f)),
        ),
        transform = TransformState.IDENTITY,
        grid = grid,
        gridKind = if (tool == EditTool.WARP) KeyKind.WARP else KeyKind.MESH,
        settings = settings,
        payloads = payloads,
        frame = frame,
        canvasWidth = 800f,
        canvasHeight = 600f,
        pivot = pivot,
        warpRadiusPx = warpRadiusPx,
    )

    @Test
    fun threeToolsAreMutuallyExclusiveAndEscapeResets() {
        // Клик по инструменту включает его, повторный — выключает (как Esc).
        assertEquals(EditTool.MOVE, EditToolRack.toggle(null, EditToolSlot.TRANSFORM))
        assertNull(EditToolRack.toggle(EditTool.MOVE, EditToolSlot.TRANSFORM))
        // Переключение между инструментами: активен ровно один.
        assertEquals(EditTool.MESH, EditToolRack.toggle(EditTool.MOVE, EditToolSlot.MESH))
        assertEquals(EditTool.WARP, EditToolRack.toggle(EditTool.MESH, EditToolSlot.WARP))
        assertEquals(EditTool.MOVE, EditToolRack.toggle(EditTool.WARP, EditToolSlot.TRANSFORM))
        // Подрежимы Transform не выключают инструмент.
        assertEquals(EditTool.ROTATE, EditToolRack.subMode(EditTool.MOVE, EditTool.ROTATE))
        assertEquals(EditTool.MOVE, EditToolRack.subMode(null, EditTool.MOVE))
        assertEquals(EditTool.MESH, EditToolRack.subMode(EditTool.MESH, EditTool.ROTATE), "подрежим не крадёт чужой инструмент")
        assertNull(EditToolRack.escape(EditTool.WARP))
        // Слоты: трансформация — это MOVE/SCALE/ROTATE, а не отдельный «инструмент-кнопка».
        assertEquals(EditToolSlot.TRANSFORM, EditToolSlot.of(EditTool.SCALE))
        assertEquals(EditToolSlot.WARP, EditToolSlot.of(EditTool.WARP))
        assertNull(EditToolSlot.of(EditTool.SELECT_LASSO))
        // Хоткеи: V/G/F/X/R — те же буквы, что у EditTool.fromLetter.
        assertEquals(EditTool.MOVE, EditToolRack.forLetter('v'))
        assertEquals(EditTool.MESH, EditToolRack.forLetter('g'))
        assertEquals(EditTool.WARP, EditToolRack.forLetter('f'))
        assertNull(EditToolRack.forLetter('b'), "хоткей кисти не должен включать инструмент правки")
    }

    @Test
    fun warpTemplateFollowsMobileCanonAndStatusNamesTheKey() {
        // WarpMath: 4×4 контрольных точек = 3×3 ячейки.
        val warp = EditToolRack.templateFor(EditTool.WARP)
        assertEquals(WARP_LATTICE_STEPS, warp.cols)
        assertEquals(WARP_LATTICE_STEPS, warp.rows)
        assertEquals(16, warp.nodes.size, "WarpMath.POINTS")
        assertTrue(warp.isIdentity, "новый шаблон — тождественный")
        // Сетка Mesh — обычный шаблон порта (3×3): у Mesh топология задаётся вершинами.
        assertEquals(DeformGrid.DEFAULT_STEPS, EditToolRack.templateFor(EditTool.MESH).cols)
        val status = EditToolRack.status(EditTool.WARP, TransformPivot.CENTER, frame = 7)
        assertTrue(status.contains("WARP") && status.contains("7"), "статус говорит, куда уйдёт ключ: $status")
        val transform = EditToolRack.status(EditTool.ROTATE, TransformPivot.TOP_LEFT, frame = 3)
        // Подписи инструмента и опоры — из самих перечислений, а не из перевода на английский.
        assertTrue(
            transform.contains(EditTool.ROTATE.label) && transform.contains(TransformPivot.TOP_LEFT.label),
            "статус трансформа: $transform",
        )
        assertTrue(transform.contains("TRANSFORM") && transform.contains("3"), "статус трансформа называет ключ и кадр: $transform")
        assertTrue(EditToolRack.status(null, TransformPivot.CENTER, 0).contains("V / G / F"), "выключенные инструменты подсказывают хоткеи")
        // Курсор инструмента — через общую политику (та же, что у кистей).
        assertNotNull(EditToolRack.cursor(EditTool.WARP))
        assertNull(EditToolRack.cursor(null))
    }

    @Test
    fun pivotBakesIntoTranslationSoTheKeyStaysFiveNumbers() {
        val bounds = SelectionBounds(100f, 50f, 500f, 350f)
        val topLeft = TransformPivotPolicy.pivotOf(TransformPivot.TOP_LEFT, bounds)
        assertEquals(100f, topLeft.x)
        assertEquals(50f, topLeft.y)
        val bottomRight = TransformPivotPolicy.pivotOf(TransformPivot.BOTTOM_RIGHT, bounds)
        assertEquals(500f, bottomRight.x)
        assertEquals(350f, bottomRight.y)
        // Матрица вокруг выбранной точки и матрица запечённого состояния вокруг центра совпадают.
        val rotated = TransformState(rotationDeg = 33f, scaleX = 1.2f, scaleY = 0.9f)
        val baked = TransformPivotPolicy.bake(rotated, topLeft, bounds.center)
        val a = rotated.matrix(topLeft)
        val b = baked.matrix(bounds.center)
        for (i in 0..5) assertTrue(abs(a[i] - b[i]) < 1e-2f, "элемент $i матрицы совпал: ${a[i]} vs ${b[i]}")
        // Центр рамки ничего не запекает: состояние не меняется.
        val untouched = TransformPivotPolicy.bakeIfNeeded(rotated, TransformPivot.CENTER, bounds)
        assertEquals(rotated, untouched)
        assertEquals(TransformPivot.TOP_LEFT, TransformPivot.CENTER.next())
        assertEquals(TransformPivot.CENTER, TransformPivot.BOTTOM_RIGHT.next(), "цикл опорных точек замкнут")
        // Оверлей получает маркер опоры из сцены.
        val scene = scene(EditTool.MOVE, pivot = topLeft)
        val overlay = EditOverlayBuilder.build(scene, EditTool.MOVE, LinearCanvasProjection.IDENTITY)
        assertEquals(topLeft, overlay.pivot, "маркер опоры проецируется из сцены правки")
    }

    @Test
    fun warpFalloffMatchesMobileDeformBrushFormula() {
        // DeformBrush: w = 1 − d²/r², за радиусом — ноль.
        assertEquals(1f, WarpInfluence.weight(0f, 200f))
        assertTrue(abs(WarpInfluence.weight(100f, 200f) - 0.75f) < 1e-5f, "полрадиуса — вес 0.75")
        assertEquals(0f, WarpInfluence.weight(200f, 200f), "граница радиуса — вес 0")
        assertEquals(0f, WarpInfluence.weight(260f, 200f), "за радиусом узел не двигается")
        assertEquals(0f, WarpInfluence.weight(50f, 0f), "нулевой радиус — нет влияния")
        // Сдвиг ограничен канонным MAX_SHIFT.
        val (dx, _) = WarpInfluence.shift(0f, 200f, 5000f, 0f)
        assertTrue(abs(dx) <= WarpInfluence.MAX_SHIFT, "сдвиг ограничен: $dx")
    }

    @Test
    fun warpMovesOnlyNodesInsideRadiusAndKeepsOtherNodes() {
        val grid = DeformGrid.template(WARP_LATTICE_STEPS, WARP_LATTICE_STEPS)
        // Узел (1,1) шаблона 4×4: u = v = 1/3 → (266.67, 200) на холсте 800×600.
        val centerX = 800f / 3f
        val centerY = 600f / 3f
        val warped = WarpInfluence.apply(
            grid = grid,
            canvasWidth = 800f,
            canvasHeight = 600f,
            centerXPx = centerX,
            centerYPx = centerY,
            radiusPx = 120f,
            dragXPx = 80f,
            dragYPx = 0f,
        )
        val center = warped.node(1, 1)
        assertTrue(abs(center.dx - 80f / 800f) < 1e-4f, "центральный узел получает полный сдвиг: ${center.dx}")
        assertEquals(0f, center.dy)
        // Сосед в 266 px — за радиусом 120 px, не двигается.
        val neighbour = warped.node(2, 1)
        assertEquals(0f, neighbour.dx)
        assertEquals(0f, neighbour.dy)
        assertEquals(16, warped.nodes.size, "топология не меняется: узел не добавляется и не теряется")
        // Радиус охватывает несколько узлов — смещаются только они.
        val affected = WarpInfluence.affected(grid, 800f, 600f, centerX, centerY, radiusPx = 400f)
        assertTrue(affected.size >= 4, "широкий радиус задевает несколько узлов: ${affected.size}")
        // Тождественная сетка без сдвига остаётся собой (никаких «пустых» ключей).
        val same = WarpInfluence.apply(grid, 800f, 600f, centerX, centerY, 120f, 0f, 0f)
        assertTrue(same === grid, "нулевой сдвиг не создаёт новую сетку")
    }

    @Test
    fun warpGestureCommitsWholeGridToTheFrameKey() {
        val grid = DeformGrid.template(WARP_LATTICE_STEPS, WARP_LATTICE_STEPS)
        val scene = scene(EditTool.WARP, grid = grid, warpRadiusPx = 200f, frame = 4)
        val gesture = EditGesture()
        val grab = ImagePoint(800f / 3f, 600f / 3f)
        val target = gesture.begin(scene, EditTool.WARP, LinearCanvasProjection.IDENTITY, grab)
        assertTrue(target.active, "узел сетки под курсором берётся в жест")
        gesture.drag(LinearCanvasProjection.IDENTITY, ImagePoint(grab.x + 60f, grab.y), uniformShift = false)
        val step = assertNotNull(gesture.end(), "жест без изменений не коммитится")
        // Ключ WARP на кадре создан, данные содержат сдвинутый узел.
        assertTrue(step.settings.keys.contains(TimelineKey(4, KeyKind.WARP)), "ключ WARP @ 4 записан")
        val committed = assertNotNull(step.payloads.warps[4], "сетка кадра записана")
        assertTrue(abs(committed.node(1, 1).dx - 60f / 800f) < 1e-4f, "сдвиг узла дошёл до ключа")
        assertEquals(4, step.frame, "шаг помнит свой кадр — это нужно авто-ключам")
    }

    @Test
    fun autoKeyPlacesTheOriginalFormOnFrameZero() {
        val settings = TimelineSettings(mode = TimelineMode.KEYFRAMES)
        val grid = DeformGrid.template(WARP_LATTICE_STEPS, WARP_LATTICE_STEPS).withNode(1, 1, 0.1f, 0f)
        val result = DeformAutoKeyPolicy.key(settings, EditPayloads.EMPTY, KeyKind.WARP, frame = 6, edited = grid)
        assertTrue(result.baselineAtZero, "первая правка на кадре 6 ставит исходную форму на кадр 0")
        assertTrue(result.settings.keys.contains(TimelineKey(0, KeyKind.WARP)), "ключ кадра 0 добавлен")
        val baseline = assertNotNull(result.payloads.warps[0])
        assertTrue(baseline.isIdentity, "форма на кадре 0 — недеформированная")
        assertEquals(1, result.payloads.warps.count { it.key == 6 }, "правка на своём кадре")
        assertEquals(setOf(0, 6), result.payloads.warps.keys)
        // На кадре 0 правки базовой формы не появляется: анимация начинается «как есть».
        val atZero = DeformAutoKeyPolicy.key(settings, EditPayloads.EMPTY, KeyKind.WARP, frame = 0, edited = grid)
        assertTrue(!atZero.baselineAtZero)
        assertEquals(setOf(0), atZero.payloads.warps.keys)
        // Повторная правка анимированного деформера кадр 0 не переставляет.
        val second = DeformAutoKeyPolicy.key(result.settings, result.payloads, KeyKind.WARP, frame = 9, edited = grid)
        assertTrue(!second.baselineAtZero)
        assertEquals(setOf(0, 6, 9), second.payloads.warps.keys)
    }

    @Test
    fun autoKeyAlignsGridToExistingKeyDimensions() {
        // Существующий ключ — 4×4 (канон Warp); правка приходит с шаблоном 3×3.
        val existing = DeformGrid.template(WARP_LATTICE_STEPS, WARP_LATTICE_STEPS).withNode(1, 1, 0.2f, 0.1f)
        val settings = TimelineSettings(keys = listOf(TimelineKey(0, KeyKind.WARP)))
        val payloads = EditPayloads(warps = mapOf(0 to existing))
        // Правка приходит сеткой 3×3 (шаблон порта) со своим сдвигом — он должен выжить.
        val edited = DeformGrid.template().withNode(1, 1, 0.3f, -0.2f)
        val result = DeformAutoKeyPolicy.key(settings, payloads, KeyKind.WARP, frame = 5, edited = edited)
        assertTrue(result.dimensionsAdjusted, "сетка выровнена под существующий ключ")
        val written = assertNotNull(result.payloads.warps[5])
        assertEquals(WARP_LATTICE_STEPS, written.cols, "новая сетка той же размерности — иначе blend её не смешает")
        assertEquals(WARP_LATTICE_STEPS, written.rows)
        // Форма правки сохранена: значения берутся из редактированной сетки в узлах шаблона новой
        // (тот же `DeformGrid.warp`, что показывает превью), поэтому сдвиг не «испаряется».
        val target44 = DeformGrid.template(WARP_LATTICE_STEPS, WARP_LATTICE_STEPS)
        for (node in written.nodes) {
            val base = target44.templatePoint(node.col, node.row)
            val moved = edited.warp(base.x, base.y)
            assertTrue(
                abs(node.dx - (moved.x - base.x)) < 1e-4f && abs(node.dy - (moved.y - base.y)) < 1e-4f,
                "узел (${node.col},${node.row}) перенесён из правки: ${node.dx}, ${node.dy}",
            )
        }
        assertTrue(written.nodes.any { abs(it.dx) > 1e-4f }, "сдвиг не потерян при выравнивании")
        // Существующий ключ кадра 0 не переписывается авто-ключами.
        assertEquals(existing, result.payloads.warps[0], "прежний ключ остаётся байт-в-байт")
        // Тождественная сетка выравнивается в тождественную: ключ не появляется «из воздуха».
        assertTrue(DeformAutoKeyPolicy.alignTo(DeformGrid.template(), WARP_LATTICE_STEPS, WARP_LATTICE_STEPS).isIdentity)
        // Выравнивание идентичной сетки — без копии.
        val same = DeformAutoKeyPolicy.alignTo(existing, WARP_LATTICE_STEPS, WARP_LATTICE_STEPS)
        assertTrue(same === existing, "совпадающая размерность не пересобирает сетку")
        // Кадры деформера и «лечение» битого sidecar: ключ есть, данных нет.
        val healed = DeformAutoKeyPolicy.key(
            settings = TimelineSettings(keys = listOf(TimelineKey(0, KeyKind.MESH))),
            payloads = EditPayloads.EMPTY,
            kind = KeyKind.MESH,
            frame = 3,
            edited = DeformGrid.template(),
        )
        assertTrue(3 in healed.payloads.meshes.keys)
        assertTrue(0 in healed.payloads.meshes.keys, "кадр с ключом без данных получает данные")
        assertEquals(setOf(0, 3), DeformAutoKeyPolicy.plannedFrames(healed.settings, EditPayloads.EMPTY, KeyKind.MESH, 3).filter { it >= 0 }.toSet())
    }

    @Test
    fun adaptiveHeaderKeepsKeyButtonsReachableAtAnyWidth() {
        val wide = AdaptiveHeader.layout(1600f)
        assertTrue(!wide.compact && !wide.scrollRequired, "на широком доке — полные подписи без прокрутки")
        assertEquals(HeaderItemId.PLAY, wide.order.first(), "Play всегда первый")
        assertEquals("Play", AdaptiveHeader.labelOf(wide, HeaderItemId.PLAY))
        val narrow = AdaptiveHeader.layout(700f)
        assertTrue(narrow.compact, "на узком доке подписи сжимаются")
        assertEquals("100%", AdaptiveHeader.labelOf(narrow, HeaderItemId.RESOLUTION))
        assertEquals("◆", AdaptiveHeader.labelOf(narrow, HeaderItemId.KEYS))
        val tiny = AdaptiveHeader.layout(260f)
        assertTrue(tiny.scrollRequired, "на минимальной ширине включается прокрутка, а не пропажа кнопок")
        assertEquals(listOf(HeaderItemId.PLAY, HeaderItemId.RESOLUTION, HeaderItemId.CELS), tiny.order.take(3), "приоритет сохранён")
        for (id in listOf(HeaderItemId.PLAY, HeaderItemId.RESOLUTION, HeaderItemId.CELS, HeaderItemId.CURVE)) {
            assertTrue(AdaptiveHeader.accessible(260f, id), "кнопка $id достижима при минимальной ширине")
        }
        // Ширина меньше нуля/NaN не ломает раскладку.
        assertTrue(AdaptiveHeader.layout(-10f).scrollRequired)
        assertTrue(AdaptiveHeader.layout(Float.NaN).compact)
    }
}
