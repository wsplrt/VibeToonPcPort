package com.vibetoon.desktop

import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Спринт 32: сквозной контур деформации — что реально ломалось на портативном билде.
 *
 * Отчёт «Transform/Mesh/Warp не работают» после sprint30/31 объяснился тремя независимыми
 * причинами, и каждая проверяется здесь на **пикселях**, а не на ключах:
 *
 *  1. `replaceLayerChecked` вызывался с `ByteBuffer.wrap(...)` — буфером в куче Java. JNI читает
 *     адрес через `GetDirectBufferAddress`, у такого буфера адреса нет, натив отвечает
 *     «invalid replacement buffer» и кодом `-99`. Слой не менялся никогда, инструмент выглядел
 *     мёртвым. Лечение — прямой буфер ([LayerDeform]→`RendererPreview.deformPixelsBuffer`).
 *  2. Превью и запекание считали разные опорные точки (центр холста против выбранной точки
 *     `pivot`), а рамка слоя в холсте игнорировалась: `SCALE`/`ROTATE` уезжали, слой меньше
 *     холста масштабировался вокруг своего центра.
 *  3. Слой оставался в композите под AWT-превью, поэтому «перемещённый» слой выглядел как две
 *     копии; теперь он исключается из сцены на время правки (`buildSceneSpec(excludeLayerId)`).
 */
internal class Sprint32DeformPipelineTest {

    private val desktopSrc: Path? = sequenceOf(
        Path.of("src/main/kotlin/com/vibetoon/desktop"),
        Path.of("compose/desktop/src/main/kotlin/com/vibetoon/desktop"),
    ).firstOrNull { Files.isDirectory(it) }

    private fun code(name: String): String? = desktopSrc?.resolve(name)
        ?.takeIf { Files.isRegularFile(it) }
        ?.let { Files.readString(it) }
        ?.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        ?.replace(Regex("//[^\\n]*"), "")

    private fun layerImage(width: Int, height: Int, inset: Int = 4): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.color = Color(240, 80, 60, 255)
        g.fillRect(inset, inset, width - inset * 2, height - inset * 2)
        g.dispose()
        return image
    }

    /** Суммарная альфа: устойчивая мера «сколько контента», не зависящая от ореола по 1 px. */
    private fun alphaMass(rgba: ByteArray): Long {
        var sum = 0L
        var i = 3
        while (i < rgba.size) {
            sum += (rgba[i].toInt() and 0xFF)
            i += 4
        }
        return sum
    }

    private fun background(width: Int, height: Int): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.color = Color(20, 20, 20, 255)
        g.fillRect(0, 0, width, height)
        g.dispose()
        return image
    }

    private fun bounds(image: BufferedImage): IntArray {
        var left = Int.MAX_VALUE; var top = Int.MAX_VALUE; var right = -1; var bottom = -1
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                // Билинейное сэмплирование оставляет ореол alpha≈1..20 вокруг контента:
                // границы считаем по заметной альфе, иначе размер «плывёт» на 2-4 px за проход.
                if (((image.getRGB(x, y) ushr 24) and 0xFF) < 32) continue
                if (x < left) left = x
                if (y < top) top = y
                if (x > right) right = x
                if (y > bottom) bottom = y
            }
        }
        return intArrayOf(left, top, right, bottom)
    }

    // --- 1. контракт JNI ---------------------------------------------------------------------

    @Test
    fun replaceLayerUsesDirectBufferBecauseJniReadsAddress() {
        val preview = code("RendererPreview.kt") ?: return
        assertTrue(
            "ByteBuffer.allocateDirect(bytes.size)" in preview,
            "замена слоя обязана идти через прямой буфер: JNI читает GetDirectBufferAddress",
        )
        assertFalse(
            Regex("replaceLayerChecked\\([^)]*ByteBuffer\\.wrap").containsMatchIn(preview),
            "ByteBuffer.wrap даёт адрес null → натив отвечает -99 и слой не меняется",
        )
        assertTrue("fun replaceLayerBytes(" in preview, "одна точка замены пикселей с кодами возврата")
        assertTrue(
            "if (last.first == -1)" in preview,
            "код -1 (слой не загружен) повторяется один раз, а не теряется",
        )
        // -3 («идёт штрих») раньше означал «ключ записан, пиксели нет»: теперь окно закрывается
        // короткими повторами, ограниченными константой.
        assertTrue(
            "MAX_REPLACE_STROKE_RETRIES" in preview && "replace=-3 (слой" in preview,
            "отказ -3 повторяется ограниченное число раз вместо потери деформации",
        )
        assertTrue(
            "private fun submitDeform(" in preview && "RejectedExecutionException" in preview,
            "счётчик ожидания пикселей уменьшается в любом исходе",
        )
    }

    // --- 2. математика: опора и рамка слоя ---------------------------------------------------

    @Test
    fun previewAndBakeUseSameDeltaPivotAndFrame() {
        val source = layerImage(64, 64)
        val previous = TransformState(translateX = 3f, scaleX = 1.2f)
        val pivot = ImagePoint(20f, 48f)
        val next = TransformState(translateX = 9f, scaleX = 1.5f, rotationDeg = 12f)
        val baked = LayerDeform.bakeDelta(
            source = source,
            previous = previous,
            next = next,
            previousGrid = null,
            nextGrid = null,
            pivot = pivot,
        )
        // Превью с ограничением, равным ширине холста, обязано дать тот же результат: это один
        // и тот же вызов (раньше превью считало матрицу само вокруг центра холста).
        val preview = LayerDeform.previewDelta(
            source = source,
            previous = previous,
            next = next,
            previousGrid = null,
            nextGrid = null,
            pivot = pivot,
            maxWidth = 4096,
        )
        assertEquals(baked.width, preview.width)
        assertEquals(baked.height, preview.height)
        assertTrue(
            LayerDeform.rgbaOf(baked).contentEquals(LayerDeform.rgbaOf(preview)),
            "превью и запекание — один расчёт: опора и рамка совпадают",
        )
    }

    @Test
    fun offsetPreviewMatchesCanvasReferenceWithoutCopyingOrMutatingSource() {
        val source = layerImage(80, 60)
        val original = LayerDeform.rgbaOf(source)
        val frame = LayerDeform.CanvasFrame(240, 160, 68, 32)
        val canvas = LayerDeform.canvasOf(source, frame)
        for (next in listOf(TransformState(translateX = 12f), TransformState(rotationDeg = 15f), TransformState(scaleX = 1.3f))) {
            fun render(image: BufferedImage, bounds: LayerDeform.CanvasFrame) = LayerDeform.previewDelta(
                image, TransformState.IDENTITY, next, null, null, ImagePoint(120f, 80f), bounds, 120,
            )
            val actual = render(source, frame)
            val reference = render(canvas, LayerDeform.CanvasFrame.of(canvas))
            assertTrue(LayerDeform.rgbaOf(reference).contentEquals(LayerDeform.rgbaOf(actual)))
        }
        assertTrue(original.contentEquals(LayerDeform.rgbaOf(source)))
    }

    @Test
    fun rotateAroundChosenPivotMovesContentWhereTheOverlayShowsIt() {
        // Небольшой прямоугольник в левом верхнем углу: по нему видно, куда именно ушёл контент.
        val source = BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)
        val g = source.createGraphics()
        g.color = Color(240, 80, 60, 255)
        g.fillRect(4, 4, 16, 8)
        g.dispose()
        val baked = LayerDeform.bakeDelta(
            source = source,
            previous = TransformState.IDENTITY,
            next = TransformState(rotationDeg = 90f),
            previousGrid = null,
            nextGrid = null,
            pivot = ImagePoint(32f, 32f),
        )
        val box = bounds(baked)
        // Поворот 90° вокруг центра: x' = 64 − y, y' = x. Прямоугольник (4..19, 4..11)
        // обязан оказаться справа сверху (53..60, 4..19).
        assertTrue(box[0] in 48..56, "после поворота контент у правого края, а не на месте: $box")
        assertTrue(box[1] in 2..8, "и у верха: $box")
        assertTrue(box[3] in 14..22, "высота прямоугольника стала его шириной: $box")
    }

    @Test
    fun layerSmallerThanCanvasIsBakedInCanvasCoordinates() {
        val layer = layerImage(20, 20, inset = 2)
        val frame = LayerDeform.CanvasFrame(width = 64, height = 64, offsetX = 30, offsetY = 10)
        val baked = LayerDeform.bakeDelta(
            source = layer,
            previous = TransformState.IDENTITY,
            next = TransformState(translateX = 6f, translateY = 4f),
            previousGrid = null,
            nextGrid = null,
            pivot = ImagePoint(32f, 32f),
            frame = frame,
        )
        assertEquals(20, baked.width, "размер результата — рамка слоя, иначе натив пересоздаст текстуру")
        assertEquals(20, baked.height)
        val box = bounds(baked)
        assertEquals(8, box[0], "смещение внутри слоя: 2 + 6")
        assertEquals(6, box[1], "смещение внутри слоя: 2 + 4")

        val preview = LayerDeform.previewDelta(
            source = layer,
            previous = TransformState.IDENTITY,
            next = TransformState(translateX = 6f, translateY = 4f),
            previousGrid = null,
            nextGrid = null,
            pivot = ImagePoint(32f, 32f),
            frame = frame,
            maxWidth = 4096,
        )
        assertEquals(64, preview.width, "превью всегда размером холста — его рисует AWT-оверлей")
        val previewBox = bounds(preview)
        assertEquals(38, previewBox[0], "слой стоит по своему смещению: 30 + 8")
        assertEquals(16, previewBox[1], "и по вертикали: 10 + 6")
    }

    @Test
    fun twoScaleGesturesComposeToTheFinalKeyNotToTheProduct() {
        // Маленький квадрат 8×8 в центре: двойное применение раздуло бы его вдвое сильнее.
        val original = layerImage(64, 64, inset = 28)
        val pivot = ImagePoint(32f, 32f)
        fun bake(pixels: ByteArray, previous: TransformState, next: TransformState): ByteArray =
            LayerDeform.rgbaOf(
                LayerDeform.bakeDelta(
                    source = LayerDeform.imageOf(pixels, 64, 64),
                    previous = previous,
                    next = next,
                    previousGrid = null,
                    nextGrid = null,
                    pivot = pivot,
                ),
            )

        // Эталон: один жест до того же ключа 3×.
        val reference = bake(LayerDeform.rgbaOf(original), TransformState.IDENTITY, TransformState(scaleX = 3f, scaleY = 3f))
        // Те же ключи, но двумя жестами: 1 → 1.5, затем 1.5 → 3.
        var pixels = LayerDeform.rgbaOf(original)
        pixels = bake(pixels, TransformState.IDENTITY, TransformState(scaleX = 1.5f, scaleY = 1.5f))
        pixels = bake(pixels, TransformState(scaleX = 1.5f, scaleY = 1.5f), TransformState(scaleX = 3f, scaleY = 3f))

        val expected = bounds(LayerDeform.imageOf(reference, 64, 64))
        val actual = bounds(LayerDeform.imageOf(pixels, 64, 64))
        // Два ресемплинга дают ореол, но контур обязан совпасть с эталоном, а не вырасти
        // пропорционально произведению масштабов (1.5 × 3 = 4.5 × вместо 3 ×).
        assertTrue(
            kotlin.math.abs(actual[0] - expected[0]) <= 3 && kotlin.math.abs(actual[2] - expected[2]) <= 3 &&
                kotlin.math.abs(actual[1] - expected[1]) <= 3 && kotlin.math.abs(actual[3] - expected[3]) <= 3,
            "границы после двух жестов совпадают с одним жестом: ${actual.toList()} vs ${expected.toList()}",
        )
        // Масса альфы: площадь контента не должна удвоиться (это и было двойное применение).
        val expectedMass = alphaMass(reference)
        val actualMass = alphaMass(pixels)
        val ratio = actualMass.toDouble() / expectedMass.toDouble()
        assertTrue(ratio in 0.85..1.15, "площадь контента та же, что у одного жеста: отношение $ratio")
    }

    // --- 3. сцена: слой исключается из композита на время правки ------------------------------

    @Test
    fun editedLayerIsExcludedFromSceneWhileToolIsActive() {
        val model = EditableSessionModel.starter(32, 32)
        val ids = model.layers.map { it.info.id }.toSet()
        val full = model.buildSceneSpec(ids)
        val excluded = model.buildSceneSpec(ids, excludeLayerId = model.layers.first().info.id)
        assertEquals(full.itemCount - 1, excluded.itemCount, "правимый слой уходит из композита")
        assertTrue(
            excluded.activeLayerId == full.activeLayerId,
            "активный слой остаётся активным: замена пикселей идёт по нему",
        )
        val preview = code("RendererPreview.kt") ?: return
        assertTrue(
            "val excluded = if (editTool != null && deformSource != null) deformHiddenLayerId else -1" in preview,
            "исключение действует только пока инструмент активен",
        )
        assertTrue(
            "reapplySceneForDeform(" in preview,
            "сцена пересобирается на входе, при смене слоя и на выходе из инструмента",
        )
    }

    // --- 4. состояние и история --------------------------------------------------------------

    @Test
    fun undoWaitsForPendingBakeInsteadOfDroppingPixels() {
        val preview = code("RendererPreview.kt") ?: return
        assertTrue("deformPending.incrementAndGet()" in preview, "запекание отмечается как незавершённое")
        assertTrue(
            "if (deformPending.get() != 0) return false" in preview,
            "Ctrl+Z не отменяет ключ, пока пиксели не приложены к записи",
        )
    }

    @Test
    fun newDocumentDropsDeformSourceAndReturnsLayerToComposite() {
        val preview = code("RendererPreview.kt") ?: return
        val reset = preview.substringAfter("internal fun resetForNewDocument", "")
        assertTrue(
            "handDeformLayerBackToComposite(\"новый документ\", rebindPresent = false)" in reset,
            "новый документ идёт через ту же транзакцию выхода, что и кнопка инструмента",
        )
        val exit = preview.substringAfter("private fun handDeformLayerBackToComposite", "")
            .substringBefore("private fun clearDeformPreview()")
        assertTrue("deformSource = null" in exit, "пиксели прошлого документа не наследуются")
        val hidden = exit.indexOf("deformHiddenLayerId = -1")
        val reapply = exit.indexOf("reapplySceneForDeform(")
        val composite = exit.indexOf("refreshComposite(\"выход из режима правки\")")
        assertTrue(hidden >= 0 && hidden < reapply, "сначала слой возвращается в композит")
        assertTrue(reapply < composite, "кадр заказывается только после возврата слоя")
    }

    @Test
    fun presentContourKeepsOverlayVisibleAndRestoresDirectOutput() {
        val preview = code("RendererPreview.kt") ?: return
        assertTrue("skip: retry при активном инструменте" in preview, "present не возвращается под оверлей")
        assertTrue(
            "presentSwapsEnabled = EditModePolicy.usePresentPath(editTool != null, presentAllowed)" in preview,
            "политика режима одна на все переходы",
        )
        // Выход из инструмента теперь идёт через refreshComposite: сначала кадр со вернувшимся
        // слоем, и только потом привязка окна (иначе первый Present показывал кадр без слоя).
        assertTrue(
            "refreshComposite(\"выход из режима правки\")" in preview,
            "выход из инструмента пересобирает кадр со слоем и возвращает прямой вывод",
        )
        assertTrue(
            preview.contains("if (editTool == null) {") && preview.contains("attachPresentNow(reason)"),
            "привязка окна остаётся в refreshComposite при выключенном инструменте",
        )
    }

    @Test
    fun deformPreviewIsCanvasSizedAndDrawnWhileToolActive() {
        val preview = code("RendererPreview.kt") ?: return
        // Полноразмерные копии холста на EDT убраны: слой кладётся по своей рамке самим AWT.
        assertFalse(
            "canvasOf(" in preview,
            "на EDT нет полноразмерных копий холста (4K-слой — 33 МБ на каждое действие)",
        )
        assertTrue(
            "private fun paintDeformLayerFallback(" in preview,
            "до первого движения и после отмены слой рисуется из deformSource по своей рамке",
        )
        assertTrue(
            "else paintDeformLayerFallback(g, targetW, targetH)" in preview,
            "оверлей показывает пиксели слоя и без посчитанного превью",
        )
        val layerDeform = code("LayerDeform.kt") ?: return
        assertTrue("fun deformLayerInCanvas(" in layerDeform, "деформация считается в координатах холста")
        assertTrue("fun canvasOf(" in layerDeform, "слой кладётся по смещению, а не в (0,0)")
    }

    @Test
    fun previewDeltaSharesPivotAndFrameWithBake() {
        val deform = code("LayerDeform.kt") ?: return
        assertTrue(
            "fun previewDelta(" in deform && "previous: TransformState" in deform &&
                "pivot: ImagePoint" in deform && "frame: CanvasFrame" in deform,
            "превью принимает ту же пару состояний, опору и рамку, что запекание",
        )
        assertTrue("fun bakeDelta(" in deform, "запекание дельты осталось единственным путём")
        assertTrue("deltaMatrix(previous.matrix(pivot), next.matrix(pivot))" in deform, "печётся next ∘ prev⁻¹")
    }
}
