package com.vibetoon.desktop

import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Спринт 34: ночной багфикс после ручного теста на GTX 1650 (Windows 11, сборка `45eb2c4`).
 *
 * Четыре подтверждённых бага:
 *  1. окно не перетаскивается вообще (`PostMessage` терял жест) — проверяется по исходникам
 *     натива/шапки: синхронный `WM_NCLBUTTONDOWN` после `ReleaseCapture`;
 *  2. `Mesh`/`Warp` резко увеличивают рисунок при отпускании и эффект копится — геометрия
 *     деформации задаётся двумя фактами (рамка буфера + размер холста), превью и запекание
 *     считаются одним кодом;
 *  3. авто-сетка `Mesh`/`Warp` — порт `MeshMath` из мобильного VibeToon;
 *  4. все 8 ручек `Transform` работают, закреплённая сторона не двигается.
 */
internal class Sprint34DeformFixTest {

    // --- 2. Mesh/Warp: рисунок не растёт ------------------------------------------------

    private fun canvas(width: Int, height: Int, contentLeft: Int, contentTop: Int, contentW: Int, contentH: Int): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        for (y in contentTop until (contentTop + contentH).coerceAtMost(height)) {
            for (x in contentLeft until (contentLeft + contentW).coerceAtMost(width)) {
                image.setRGB(x, y, 0xFF3366CC.toInt())
            }
        }
        return image
    }

    private fun opaqueBox(image: BufferedImage, offsetX: Int = 0, offsetY: Int = 0): java.awt.Rectangle? {
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var maxX = -1
        var maxY = -1
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                if (((image.getRGB(x, y) ushr 24) and 0xFF) <= 8) continue
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        if (maxX < minX) return null
        return java.awt.Rectangle(minX + offsetX, minY + offsetY, maxX - minX + 1, maxY - minY + 1)
    }

    /**
     * Слой меньше холста и частично выходит за его границу: именно этот случай расширяет рабочий
     * буфер, и раньше размер буфера подменял размер холста — сетка растягивалась, рисунок
     * «прыгал» вверх при каждом отпускании.
     */
    @Test
    fun previewAndBakeAgreeWhenTheLayerSticksOutOfTheCanvas() {
        val layer = canvas(120, 90, 8, 6, 60, 50)
        val frame = LayerDeform.CanvasFrame(width = 200, height = 150, offsetX = 130, offsetY = 90)
        val pivot = ImagePoint(60f, 45f)
        val previous = TransformState.IDENTITY
        val next = TransformState(translateX = -4f, translateY = -3f)
        val grid = DeformGrid.template().withNode(1, 1, 0.03f, 0.02f)

        val baked = LayerDeform.bakeDeltaWithOverscan(
            source = layer,
            previous = previous,
            next = next,
            previousGrid = null,
            nextGrid = grid,
            pivot = pivot,
            frame = frame,
        )
        val preview = LayerDeform.previewDelta(
            source = layer,
            previous = previous,
            next = next,
            previousGrid = null,
            nextGrid = grid,
            pivot = pivot,
            frame = frame,
            maxWidth = 0,
        )
        val bakedBox = assertNotNull(opaqueBox(baked.layer, frame.offsetX, frame.offsetY), "запечённый слой пуст")
        val previewBox = assertNotNull(opaqueBox(preview), "превью пустое")
        // Превью — холст, запекание — рамка слоя; в координатах холста рамки обязаны совпасть.
        assertTrue(
            kotlin.math.abs(bakedBox.width - previewBox.width) <= 2 &&
                kotlin.math.abs(bakedBox.height - previewBox.height) <= 2,
            "превью и запекание разошлись: превью ${previewBox.width}×${previewBox.height}, " +
                "запекание ${bakedBox.width}×${bakedBox.height}",
        )
        assertTrue(
            kotlin.math.abs(bakedBox.x - previewBox.x) <= 2 && kotlin.math.abs(bakedBox.y - previewBox.y) <= 2,
            "превью и запекание сдвинуты: превью (${previewBox.x},${previewBox.y}), " +
                "запекание (${bakedBox.x},${bakedBox.y})",
        )
    }

    /**
     * [gestures] жестов подряд на одной сетке: накопленная деформация не должна «раздувать»
     * слой. Каждый жест двигает центральный узел на 0.02 — как настоящее перетаскивание.
     */
    private fun assertNoGrowth(kind: KeyKind, gestures: Int) {
        val layerWidth = 120
        val layerHeight = 90
        var layer = canvas(layerWidth, layerHeight, 8, 6, 60, 50)
        val frame = LayerDeform.CanvasFrame(width = 200, height = 150, offsetX = 130, offsetY = 90)
        val pivot = ImagePoint(60f, 45f)
        var baseGrid: DeformGrid? = null
        var grid = if (kind == KeyKind.WARP) {
            DeformGrid.template(WARP_LATTICE_STEPS, WARP_LATTICE_STEPS)
        } else {
            DeformGrid.template()
        }
        var overscan: LayerDeform.Overscan? = null
        val start = assertNotNull(opaqueBox(layer), "стартовый слой пуст")

        repeat(gestures) { step ->
            // Каждый жест двигает центральный узел на 0.02 — как настоящее перетаскивание.
            grid = grid.withNode(1, 1, 0.02f * (step + 1), 0.01f * (step + 1))
            val baked = LayerDeform.bakeDeltaWithOverscan(
                source = layer,
                previous = TransformState.IDENTITY,
                next = TransformState.IDENTITY,
                previousGrid = baseGrid,
                nextGrid = grid,
                pivot = pivot,
                frame = frame,
                previousOverscan = overscan,
            )
            layer = baked.layer
            overscan = baked.overscan.takeUnless { it.isEmpty }
            baseGrid = grid
            assertEquals(layerWidth, layer.width, "размер буфера слоя не меняется")
            assertEquals(layerHeight, layer.height, "размер буфера слоя не меняется")
        }
        val end = assertNotNull(opaqueBox(layer), "рисунок пропал после $gestures жестов")
        // Суммарный сдвиг узла 0.10 по холсту 200 px — это ~20 px растяжения, не 3×.
        assertTrue(
            end.width <= start.width + 36,
            "рисунок раздулся: было ${start.width} px, стало ${end.width} px",
        )
        assertTrue(
            end.height <= start.height + 36,
            "рисунок раздулся по высоте: было ${start.height} px, стало ${end.height} px",
        )
    }

    /** Пять жестов `Mesh` подряд: рисунок остаётся того же размера. */
    @Test
    fun fiveMeshGesturesDoNotGrowTheLayer() = assertNoGrowth(KeyKind.MESH, gestures = 5)

    /** Четыре жеста `Warp` подряд (решётка 4×4): рисунок остаётся того же размера. */
    @Test
    fun fourWarpGesturesDoNotGrowTheLayer() = assertNoGrowth(KeyKind.WARP, gestures = 4)

    /** Запекание не теряет пиксели, ушедшие за рамку слоя, и не рисует их дважды. */
    @Test
    fun overscanDoesNotDoubleDrawTheLayer() {
        val layer = canvas(80, 80, 20, 20, 20, 20)
        val frame = LayerDeform.CanvasFrame(width = 80, height = 80, offsetX = 0, offsetY = 0)
        val before = LayerDeform.rgbaOf(layer).count { (it.toInt() and 0xFF) > 0 }
        val baked = LayerDeform.bakeDeltaWithOverscan(
            source = layer,
            previous = TransformState.IDENTITY,
            next = TransformState(translateX = 45f),
            previousGrid = null,
            nextGrid = null,
            pivot = ImagePoint(40f, 40f),
            frame = frame,
        )
        val after = LayerDeform.rgbaOf(baked.layer).count { (it.toInt() and 0xFF) > 0 }
        assertTrue(after <= before, "перенос за рамку не добавляет пикселей: $before → $after")
        assertTrue(!baked.overscan.isEmpty, "ушедшая часть слоя сохранена в буфере за рамкой")
        // Возврат: пиксели снова внутри слоя, оверскан пуст.
        val back = LayerDeform.bakeDeltaWithOverscan(
            source = baked.layer,
            previous = TransformState(translateX = 45f),
            next = TransformState.IDENTITY,
            previousGrid = null,
            nextGrid = null,
            pivot = ImagePoint(40f, 40f),
            frame = frame,
            previousOverscan = baked.overscan,
        )
        assertEquals(before, LayerDeform.rgbaOf(back.layer).count { (it.toInt() and 0xFF) > 0 }, "пиксели вернулись без потерь")
        assertTrue(back.overscan.isEmpty, "после возврата за рамкой ничего не осталось")
    }

    // --- 4. Все 8 ручек Transform -------------------------------------------------------

    private val bounds = SelectionBounds(100f, 100f, 300f, 220f)

    private fun handlePoint(handle: TransformHandle): ImagePoint = when (handle) {
        TransformHandle.NW -> ImagePoint(bounds.left, bounds.top)
        TransformHandle.N -> ImagePoint(bounds.center.x, bounds.top)
        TransformHandle.NE -> ImagePoint(bounds.right, bounds.top)
        TransformHandle.E -> ImagePoint(bounds.right, bounds.center.y)
        TransformHandle.SE -> ImagePoint(bounds.right, bounds.bottom)
        TransformHandle.S -> ImagePoint(bounds.center.x, bounds.bottom)
        TransformHandle.SW -> ImagePoint(bounds.left, bounds.bottom)
        TransformHandle.W -> ImagePoint(bounds.left, bounds.center.y)
        else -> error("не ручка масштаба: $handle")
    }

    /** Направление «наружу» для каждой ручки: в эту сторону рисунок обязан расти. */
    private fun outward(handle: TransformHandle): ImagePoint = when (handle) {
        TransformHandle.NW -> ImagePoint(-20f, -20f)
        TransformHandle.N -> ImagePoint(0f, -20f)
        TransformHandle.NE -> ImagePoint(20f, -20f)
        TransformHandle.E -> ImagePoint(20f, 0f)
        TransformHandle.SE -> ImagePoint(20f, 20f)
        TransformHandle.S -> ImagePoint(0f, 20f)
        TransformHandle.SW -> ImagePoint(-20f, 20f)
        TransformHandle.W -> ImagePoint(-20f, 0f)
        else -> error("не ручка масштаба: $handle")
    }

    @Test
    fun everyScaleHandleGrowsAndKeepsTheOppositeSideFixed() {
        val handles = listOf(
            TransformHandle.NW, TransformHandle.N, TransformHandle.NE, TransformHandle.E,
            TransformHandle.SE, TransformHandle.S, TransformHandle.SW, TransformHandle.W,
        )
        for (handle in handles) {
            val start = handlePoint(handle)
            val delta = outward(handle)
            val grown = TransformPolicy.drag(
                original = TransformState.IDENTITY,
                mode = TransformMode.SCALE,
                handle = handle,
                start = start,
                current = ImagePoint(start.x + delta.x, start.y + delta.y),
                bounds = bounds,
                uniformShift = false,
            )
            assertTrue(
                grown.scaleX > 1f || grown.scaleY > 1f,
                "$handle наружу обязан увеличивать масштаб: ${grown.scaleX}×${grown.scaleY}",
            )
            assertTrue(
                grown.scaleX >= 1f && grown.scaleY >= 1f,
                "$handle не должен сжимать вторую ось: ${grown.scaleX}×${grown.scaleY}",
            )
            val anchor = assertNotNull(TransformPolicy.anchorFor(handle, bounds), "у $handle нет закреплённой точки")
            val fixed = grown.transform(anchor, bounds.center)
            assertEquals(anchor.x, fixed.x, 0.5f, "$handle: закреплённая сторона съехала по X")
            assertEquals(anchor.y, fixed.y, 0.5f, "$handle: закреплённая сторона съехала по Y")
        }
    }

    @Test
    fun everyScaleHandleShrinksWithoutInvertingTheAxis() {
        val handles = listOf(
            TransformHandle.NW, TransformHandle.N, TransformHandle.NE, TransformHandle.E,
            TransformHandle.SE, TransformHandle.S, TransformHandle.SW, TransformHandle.W,
        )
        for (handle in handles) {
            val start = handlePoint(handle)
            val delta = outward(handle)
            // Тянем внутрь на ту же величину: масштаб обязан уменьшиться, но остаться положительным.
            val shrunk = TransformPolicy.drag(
                original = TransformState.IDENTITY,
                mode = TransformMode.SCALE,
                handle = handle,
                start = start,
                current = ImagePoint(start.x - delta.x, start.y - delta.y),
                bounds = bounds,
                uniformShift = false,
            )
            assertTrue(
                shrunk.scaleX < 1f || shrunk.scaleY < 1f,
                "$handle внутрь обязан уменьшать масштаб: ${shrunk.scaleX}×${shrunk.scaleY}",
            )
            assertTrue(
                shrunk.scaleX > 0f && shrunk.scaleY > 0f,
                "$handle не должен переворачивать ось: ${shrunk.scaleX}×${shrunk.scaleY}",
            )
            val anchor = assertNotNull(TransformPolicy.anchorFor(handle, bounds), "у $handle нет закреплённой точки")
            val fixed = shrunk.transform(anchor, bounds.center)
            assertEquals(anchor.x, fixed.x, 0.5f, "$handle: закреплённая сторона съехала по X")
            assertEquals(anchor.y, fixed.y, 0.5f, "$handle: закреплённая сторона съехала по Y")
        }
    }

    /**
     * Масштаб вокруг выбранной пользователем опоры запекается в центр рамки: ключ остаётся
     * в прежней системе координат, а картинка на экране не сдвигается после коммита.
     */
    @Test
    fun scaleGestureWithCustomPivotIsBakedIntoCenterSpace() {
        val custom = ImagePoint(bounds.left, bounds.top)
        val scene = EditScene(
            selection = Selection(
                SelectionShape.RECTANGLE,
                listOf(ImagePoint(bounds.left, bounds.top), ImagePoint(bounds.right, bounds.bottom)),
            ),
            transform = TransformState.IDENTITY,
            pivot = custom,
            canvasWidth = 1024f,
            canvasHeight = 768f,
        )
        val projection = LinearCanvasProjection(scale = 1f, offsetX = 0f, offsetY = 0f)
        val start = ImagePoint(bounds.right, bounds.bottom)
        val current = ImagePoint(bounds.right + 40f, bounds.bottom + 30f)
        val gesture = EditGesture()
        val grabbed = gesture.begin(scene, EditTool.SCALE, projection, projection.canvasToScreen(start))
        assertEquals(TransformHandle.SE, grabbed.handle, "взяли правый нижний угол")
        val live = gesture.drag(projection, projection.canvasToScreen(current), uniformShift = false)
        val expected = TransformPolicy.drag(
            original = TransformState.IDENTITY,
            mode = TransformMode.SCALE,
            handle = TransformHandle.SE,
            start = start,
            current = current,
            bounds = bounds,
            uniformShift = false,
            pivot = custom,
        )
        val shown = live.transform.matrix(bounds.center)
        val wanted = expected.matrix(custom)
        for (i in 0 until 6) {
            assertEquals(wanted[i], shown[i], 1e-3f, "матрица жеста на экране, элемент $i")
        }
        // Закреплённый угол не двигается: масштаб идёт от противоположного.
        val fixed = live.transform.transform(ImagePoint(bounds.left, bounds.top), bounds.center)
        assertEquals(bounds.left, fixed.x, 0.5f, "левый верхний угол закреплён по X")
        assertEquals(bounds.top, fixed.y, 0.5f, "левый верхний угол закреплён по Y")
    }

    @Test
    fun everyDrawnHandleIsHitAtItsOwnScreenPoint() {
        val scene = EditScene(
            selection = Selection(
                SelectionShape.RECTANGLE,
                listOf(ImagePoint(bounds.left, bounds.top), ImagePoint(bounds.right, bounds.bottom)),
            ),
            transform = TransformState(translateX = 30f, translateY = 12f, scaleX = 1.4f, scaleY = 1.1f),
            canvasWidth = 1024f,
            canvasHeight = 768f,
        )
        val projection = LinearCanvasProjection(scale = 1.75f, offsetX = 24f, offsetY = 18f)
        val overlay = EditOverlayBuilder.build(scene, EditTool.MOVE, projection)
        val gesture = EditGesture()
        for ((handle, point) in overlay.handles) {
            val target = gesture.targetAt(scene, EditTool.MOVE, projection, point)
            assertEquals(EditHitKind.HANDLE, target.hit, "ручка $handle не ловится в своей точке")
            assertEquals(handle, target.handle, "под курсором $point оказалась ${target.handle}, а не $handle")
        }
    }

    // --- 3. Авто-сетка из мобильного VibeToon -------------------------------------------

    @Test
    fun autoGridFollowsTheMobileGridSize() {
        // Канон `MeshMath.gridSize`: около density ячеек по длинной стороне.
        assertEquals(4 to 3, DeformAutoGrid.gridSize(1024, 768, 4))
        assertEquals(4 to 4, DeformAutoGrid.gridSize(500, 500, 4))
        assertEquals(2 to 1, DeformAutoGrid.gridSize(1000, 500, 2))
        // Предел числа вершин соблюдается: 9×9 ячеек не бывает, берётся меньше.
        val (cols, rows) = DeformAutoGrid.gridSize(4000, 4000, 32)
        assertTrue((cols + 1) * (rows + 1) <= DeformAutoGrid.MAX_VERTS, "вершин не больше ${DeformAutoGrid.MAX_VERTS}")
    }

    @Test
    fun autoGridIsBuiltFromLayerAlpha() {
        val rgba = ByteArray(200 * 200 * 4)
        fun fill(left: Int, top: Int, right: Int, bottom: Int, alpha: Int) {
            for (y in top until bottom) for (x in left until right) rgba[(y * 200 + x) * 4 + 3] = alpha.toByte()
        }
        // Полностью прозрачный слой: сетку не навязываем.
        assertEquals(null, DeformAutoGrid.fromAlpha(200, 200, rgba, KeyKind.MESH))
        // Мелкая деталь 20×20 в большом холсте — редкая сетка.
        fill(90, 90, 110, 110, 255)
        val small = assertNotNull(DeformAutoGrid.fromAlpha(200, 200, rgba, KeyKind.MESH))
        assertTrue(small.cols <= 4 && small.rows <= 4, "мелкая деталь не требует густой сетки: ${small.cols}×${small.rows}")
        assertTrue(small.isIdentity, "авто-сетка создаётся без смещений узлов")
        // Полноэкранное содержимое — плотность Standard (4 ячейки по длинной стороне).
        fill(0, 0, 200, 200, 255)
        val full = assertNotNull(DeformAutoGrid.fromAlpha(200, 200, rgba, KeyKind.MESH))
        assertEquals(DeformAutoGrid.MESH_DENSITY + 1, full.cols)
        assertEquals(DeformAutoGrid.MESH_DENSITY + 1, full.rows)
        // Warp — всегда 4×4 контрольных точки, как в мобильном каноне.
        val warp = assertNotNull(DeformAutoGrid.fromAlpha(200, 200, rgba, KeyKind.WARP))
        assertEquals(WARP_LATTICE_STEPS, warp.cols)
        assertEquals(WARP_LATTICE_STEPS, warp.rows)
        // «Почти прозрачный» шум (альфа ≤ ALPHA_CELL_MIN) содержимым не считается.
        val noise = ByteArray(64 * 64 * 4) { 1 }
        assertEquals(null, DeformAutoGrid.fromAlpha(64, 64, noise, KeyKind.MESH))
        // Нестандартный слой: нулевые размеры не ломают сетку.
        assertEquals(null, DeformAutoGrid.fromAlpha(0, 0, ByteArray(0), KeyKind.MESH))
    }

    // --- 1. Окно: системное перемещение -------------------------------------------------

    private val desktopSrc: java.nio.file.Path? = sequenceOf(
        java.nio.file.Path.of("src/main/kotlin/com/vibetoon/desktop"),
        java.nio.file.Path.of("compose/desktop/src/main/kotlin/com/vibetoon/desktop"),
    ).firstOrNull { java.nio.file.Files.isDirectory(it) }

    private fun code(name: String): String? = desktopSrc?.resolve(name)
        ?.takeIf { java.nio.file.Files.isRegularFile(it) }
        ?.let { java.nio.file.Files.readString(it) }
        ?.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        ?.replace(Regex("//[^\\n]*"), "")

    @Test
    fun windowMoveIsSynchronousAndNotDropped() {
        // Тесты Gradle запускает из `compose/desktop`, поэтому натив ищется шагом вверх.
        val native = sequenceOf(
            java.nio.file.Path.of("../app/src/main/cpp/desktop/DesktopBridge.cpp"),
            java.nio.file.Path.of("compose/app/src/main/cpp/desktop/DesktopBridge.cpp"),
            java.nio.file.Path.of("app/src/main/cpp/desktop/DesktopBridge.cpp"),
        ).firstOrNull { java.nio.file.Files.isRegularFile(it) }
            ?.let { java.nio.file.Files.readString(it) }
        assertNotNull(native, "DesktopBridge.cpp не найден")
        val at = native.indexOf("Java_com_vibetoon_desktop_NativeSmoke_beginWindowMove")
        assertTrue(at > 0, "нативная точка старта перемещения не найдена")
        val move = native.substring(at, (at + 2600).coerceAtMost(native.length))
        assertTrue("ReleaseCapture()" in move, "захват мыши снимается до старта перемещения")
        assertTrue("SendMessageW(window, WM_NCLBUTTONDOWN" in move, "жест отдаётся системе синхронно")
        assertTrue("HTCAPTION" in move, "перемещение идёт как за заголовок")
        assertTrue("PostMessageW(" !in move, "PostMessageW терял жест — возврата к нему нет")
        assertTrue("SC_MOVE" in move, "есть фолбэк системной командой, если жест не сдвинул окно")
        assertTrue("IsZoomed(window)" in move, "максимизированное окно не таскаем")

        val chrome = assertNotNull(code("StudioChrome.kt"), "StudioChrome.kt не найден")
        assertTrue(
            "NativeSmoke.beginWindowMove(hwnd)" in chrome,
            "шапка зовёт системное перемещение",
        )
        assertTrue("WindowGestureState.begin(1)" in chrome && "WindowGestureState.end()" in chrome,
            "пауза фоновых обновлений включается и снимается вокруг жеста")
        assertTrue("системное перемещение началось" in chrome && "системное перемещение завершено" in chrome,
            "старт и конец перемещения видны в журнале")
    }

    @Test
    fun repeatedMeshAndWarpReturnOverscanBeforeRelease() {
        for (steps in listOf(2, 4)) {
            val original = canvas(64, 48, 54, 4, 8, 8)
            var layer = original
            var over: LayerDeform.Overscan? = null
            var grid = DeformGrid.template(steps, steps)
            val pivot = ImagePoint(7f, 9f)
            val transform = TransformState(scaleX = 1.4f, scaleY = 0.8f, rotationDeg = 17f)
            for (shift in listOf(16, 24, 0, 16, 0)) {
                val next = grid.copy(nodes = grid.nodes.map { it.copy(dx = shift / 64f) })
                val live = LayerDeform.previewDelta(layer, transform, transform, grid, next, pivot,
                    maxWidth = 0, previousOverscan = over)
                val rect = live.bounds
                assertEquals(java.awt.Rectangle(54 + shift, 4, 8, 8),
                    opaqueBox(live.image, rect.offsetX, rect.offsetY))
                val baked = LayerDeform.bakeDeltaWithOverscan(layer, transform, transform,
                    grid, next, pivot, previousOverscan = over)
                assertEquals(shift == 0, baked.overscan.isEmpty)
                if (shift == 0) {
                    assertTrue(LayerDeform.rgbaOf(original).contentEquals(LayerDeform.rgbaOf(baked.layer)))
                } else {
                    assertEquals(54 + shift, baked.overscan.left)
                    assertEquals(8, baked.overscan.width)
                    assertEquals(null, opaqueBox(baked.layer))
                }
                layer = baked.layer
                over = baked.overscan.takeUnless { it.isEmpty }
                grid = next
            }
        }
    }

    @Test
    fun nodeCommitKeepsTransformAndPressProjection() {
        for (tool in listOf(EditTool.MESH, EditTool.WARP)) {
            val scene = EditScene(
                selection = Selection(SelectionShape.RECTANGLE, listOf(ImagePoint(0f, 0f), ImagePoint(128f, 96f))),
                canvasWidth = 128f, canvasHeight = 96f, pivot = ImagePoint(9f, 7f),
                transform = TransformState(scaleX = 1.6f, scaleY = 1.3f, rotationDeg = 27f),
                gridKind = if (tool == EditTool.MESH) KeyKind.MESH else KeyKind.WARP,
                warpRadiusPx = if (tool == EditTool.WARP) 64f else 0f,
            )
            val gesture = EditGesture()
            val zoom = LinearCanvasProjection(2f, 11f, 8f)
            val start = zoom.canvasToScreen(ImagePoint(128f, 96f))
            assertEquals(EditHitKind.NODE, gesture.begin(scene, tool, zoom, start).hit)
            val end = ImagePoint(start.x + 16f, start.y)
            val live = gesture.drag(zoom, end, false)
            assertEquals(live.grid, gesture.drag(LinearCanvasProjection.IDENTITY, end, false).grid)
            assertEquals(scene.transform, assertNotNull(gesture.end()).transform)
        }
    }

    @Test
    fun reducedPreviewPlacesNegativeCornerInCanvasSpace() {
        val layer = canvas(1024, 768, 4, 4, 40, 40)
        val grid = DeformGrid.template(2, 2)
        val moved = grid.withNode(0, 0, -0.125f, -0.125f)
        val pivot = ImagePoint(11f, 19f)
        val identity = TransformState.IDENTITY
        val live = LayerDeform.previewDelta(layer, identity, identity, grid, moved, pivot,
            previousOverscan = null)
        assertEquals(-128, live.bounds.offsetX)
        assertEquals(-96, live.bounds.offsetY)
        assertEquals(LayerDeform.PREVIEW_MAX_WIDTH, live.image.width)
        val baked = LayerDeform.bakeDeltaWithOverscan(layer, identity, identity, grid, moved, pivot)
        val box = assertNotNull(opaqueBox(live.image))
        val scale = live.bounds.width.toFloat() / live.image.width
        assertEquals(baked.overscan.left.toFloat(), live.bounds.offsetX + box.x * scale, scale)
        assertEquals(baked.overscan.top.toFloat(), live.bounds.offsetY + box.y * scale, scale)
        val back = LayerDeform.previewDelta(baked.layer, identity, identity, moved, grid, pivot,
            previousOverscan = baked.overscan)
        val inside = assertNotNull(opaqueBox(back.image))
        assertEquals(4f, back.bounds.offsetX + inside.x * back.bounds.width.toFloat() / back.image.width, 5f)
        assertEquals(4f, back.bounds.offsetY + inside.y * back.bounds.height.toFloat() / back.image.height, 5f)
    }
}
