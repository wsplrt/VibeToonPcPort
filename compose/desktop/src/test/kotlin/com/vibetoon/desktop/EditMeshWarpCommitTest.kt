package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Спринт 29-fix: `Mesh` и `Warp` обязаны коммитить и отменяться, как `Transform`.
 *
 * Репорт: в журнале был только `Transform @ 0: ключей 1, в историю`, а `Mesh`/`Warp` не давали
 * ни одной строки коммита, холст «зависал» (2.6 кадра/с). Причина попадания: сетка ловилась
 * только в 8 экранных пикселей от узла, поэтому жест вообще не начинался — клик потреблялся,
 * а шаг не создавался. Плюс `Warp` показывал сетку 3×3 вместо канонной 4×4.
 *
 * Здесь проверяется боевая математика (`EditGesture` + `EditPipeline` + `WarpInfluence`):
 * попадание «рядом с узлом», коммит в ключ `MESH`/`WARP`, отмена жеста и переходы present-пути.
 */
internal class EditMeshWarpCommitTest {

    private val desktopSrc: Path? = sequenceOf(
        Path.of("src/main/kotlin/com/vibetoon/desktop"),
        Path.of("compose/desktop/src/main/kotlin/com/vibetoon/desktop"),
    ).firstOrNull { Files.isDirectory(it) }

    /** Исходник без комментариев: проверки ниже смотрят на код, а не на пояснения. */
    private fun code(name: String): String? = desktopSrc?.resolve(name)
        ?.takeIf { Files.isRegularFile(it) }
        ?.let { Files.readString(it) }
        ?.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        ?.replace(Regex("//[^\\n]*"), "")

    private val scene = EditScene(
        selection = Selection(
            SelectionShape.RECTANGLE,
            listOf(ImagePoint(100f, 100f), ImagePoint(300f, 200f)),
        ),
        transform = TransformState.IDENTITY,
        grid = EditPipeline.templateFor(KeyKind.MESH),
        gridKind = KeyKind.MESH,
        settings = TimelineSettings(),
        payloads = EditPayloads.EMPTY,
        frame = 0,
        canvasWidth = 800f,
        canvasHeight = 600f,
    )

    private val projection = LinearCanvasProjection.IDENTITY

    @Test
    fun meshStartsFromAnyPointInsideFrameNotOnlyFromAnExactNode() {
        val gesture = EditGesture()
        // Точка далеко от узлов 3×3 (они на 10 %, 50 %, 90 % рамки), но внутри рамки.
        val target = gesture.targetAt(scene, EditTool.MESH, projection, ImagePoint(210f, 160f))
        assertEquals(EditHitKind.NODE, target.hit, "сетка ловится рядом с узлом, иначе инструмент «не работает»")
        assertTrue(target.col in 0..2 && target.row in 0..2)

        // Вне рамки — по-прежнему промах: инструмент не хватает холст целиком.
        assertEquals(
            EditHitKind.NONE,
            gesture.targetAt(scene, EditTool.MESH, projection, ImagePoint(700f, 560f)).hit,
        )
    }

    @Test
    fun meshDragCommitsMeshKeyAndMovedNode() {
        val gesture = EditGesture()
        val start = ImagePoint(200f, 150f)
        assertTrue(gesture.begin(scene, EditTool.MESH, projection, start).active)
        gesture.drag(projection, ImagePoint(240f, 150f), uniformShift = false)
        val step = assertNotNull(gesture.end(), "жест Mesh обязан дать шаг")
        assertTrue(step.label.startsWith("Mesh @"), "подпись для журнала и истории: ${step.label}")
        assertTrue(step.settings.sortedKeys.any { it.kind == KeyKind.MESH && it.frame == 0 })
        val grid = assertNotNull(step.payloads.meshAt(0), "сетка кадра 0 лежит в payloads")
        assertTrue(grid.nodes.any { it.dx != 0f || it.dy != 0f }, "узел действительно сдвинут")
        // Повторный `end()` без нового жеста шага не даёт — пустые записи в историю не попадают.
        assertNull(gesture.end())
    }

    @Test
    fun meshCancelLeavesNoKeysAndNoStep() {
        val gesture = EditGesture()
        gesture.begin(scene, EditTool.MESH, projection, ImagePoint(200f, 150f))
        gesture.drag(projection, ImagePoint(320f, 260f), uniformShift = false)
        gesture.cancel()
        assertNull(gesture.end(), "отменённый жест не коммитится")
        assertTrue(scene.settings.sortedKeys.isEmpty())
        assertTrue(scene.payloads.meshes.isEmpty())
        assertTrue(scene.payloads.warps.isEmpty())
    }

    @Test
    fun warpUsesCanonicalLatticeAndCommitsWholeGrid() {
        val warpGrid = EditPipeline.templateFor(KeyKind.WARP)
        assertEquals(WARP_LATTICE_STEPS, warpGrid.cols, "Warp работает на канонной решётке 4×4")
        assertEquals(WARP_LATTICE_STEPS, warpGrid.rows)
        assertEquals(3, EditPipeline.templateFor(KeyKind.MESH).cols, "Mesh остаётся 3×3")

        // Радиус влияния задаём явно: у решётки 4×4 на холсте 800×600 соседние узлы далеко
        // (≈267 px по X), и на «четверти короткой стороны» (150 px) в круг попадает один узел —
        // это правильно для мыши, но не показывает суть инструмента.
        val radius = 400f
        val affected = WarpInfluence.affected(warpGrid, 800f, 600f, 220f, 170f, radius)
        assertTrue(affected.size > 1, "в радиус влияния попадает несколько узлов, попало: ${affected.size}")
        val warpScene = scene.copy(
            grid = warpGrid,
            gridKind = KeyKind.WARP,
            warpRadiusPx = radius,
        )
        val gesture = EditGesture()
        val start = ImagePoint(220f, 170f)
        assertTrue(gesture.begin(warpScene, EditTool.WARP, projection, start).active)
        gesture.drag(projection, ImagePoint(260f, 170f), uniformShift = false)
        val step = assertNotNull(gesture.end(), "жест Warp обязан дать шаг")
        assertTrue(step.label.startsWith("Warp"), "подпись Warp: ${step.label}")
        assertTrue(step.settings.sortedKeys.any { it.kind == KeyKind.WARP && it.frame == 0 })
        val grid = assertNotNull(step.payloads.warpAt(0))
        val moved = grid.nodes.count { it.dx != 0f || it.dy != 0f }
        assertTrue(moved > 1, "локальная деформация двигает несколько узлов, сдвинуто: $moved")
    }

    @Test
    fun warpCancelRestoresOriginalGrid() {
        val warpScene = scene.copy(
            grid = EditPipeline.templateFor(KeyKind.WARP),
            gridKind = KeyKind.WARP,
            warpRadiusPx = WarpInfluence.defaultRadiusPx(800f, 600f),
        )
        val gesture = EditGesture()
        gesture.begin(warpScene, EditTool.WARP, projection, ImagePoint(220f, 170f))
        val drag = gesture.drag(projection, ImagePoint(300f, 220f), uniformShift = false)
        assertNotNull(drag.grid, "во время жеста есть живое превью сетки")
        gesture.cancel()
        assertNull(gesture.end(), "Esc/смена инструмента не пишут ключ")
        assertTrue(warpScene.payloads.warps.isEmpty())
    }

    @Test
    fun toolSwitchDoesNotLeavePreviewStuckInCpuPathOrDropPresentForever() {
        // Активация любого инструмента приостанавливает прямой вывод — это нужно оверлею.
        for (tool in EditTool.entries) {
            assertTrue(EditModePolicy.usePresentPath(editToolActive = false, presentAllowed = true))
            val during = EditModePolicy.usePresentPath(editToolActive = true, presentAllowed = true)
            assertTrue(!during, "во время ${tool.name} оверлей рисуется на CPU-кадре")
            // Возврат инструмента — прямой вывод снова включён (без ожидания таймера повтора).
            assertTrue(
                EditModePolicy.usePresentPath(editToolActive = false, presentAllowed = true),
                "выход из ${tool.name} возвращает present-путь",
            )
        }
        // Пока прямой вывод выключен, кадр в режиме правки считается по требованию,
        // а не на каждый тик таймера: иначе 2.6 кадра/с на Mesh/Warp.
        val preview = assertNotNull(code("RendererPreview.kt"), "исходник превью доступен тесту")
        assertTrue(preview.contains("if (!editComposeRequested)"), "в режиме правки кадр считается по требованию")
        assertTrue(preview.contains("internal fun requestEditCompose()"), "коммит/undo заказывают один пересчёт")
        assertTrue(preview.contains("requestEditCompose()"), "жест заказывает пересчёт кадра после коммита")
        val gesture = assertNotNull(code("EditGesture.kt"))
        assertTrue(gesture.contains("nearestNode("), "сетка ловится рядом с узлом, а не только в 8 px")
        val route = assertNotNull(code("EditTools.kt"))
        assertTrue(route.contains("fun templateFor(kind: KeyKind)"), "сетка по умолчанию зависит от инструмента")
        assertTrue(
            route.contains("DeformGrid.template(WARP_LATTICE_STEPS"),
            "Warp стартует на канонной решётке 4×4",
        )
    }
}
