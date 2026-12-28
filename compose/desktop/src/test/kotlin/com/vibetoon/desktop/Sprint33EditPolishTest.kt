package com.vibetoon.desktop

import com.vibetoon.nativebridge.LayerInfo
import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Спринт 33: доводка инструментов правки и окон.
 *
 * Четыре требования, каждое проверяется либо на чистых моделях (без окна и GPU), либо по
 * исходникам — там, где поведение живёт в нативном вызове или в compose-разметке:
 *
 *  1. ручки `Transform` хватаются там же, где нарисованы, а база дельты описывает **пиксели**
 *     слоя (иначе после `Mesh`/`Warp` прошлый масштаб применялся второй раз);
 *  2. окно перемещает система (`WM_NCLBUTTONDOWN/HTCAPTION`), а фоновые обновления стартового
 *     экрана и холста на время жеста приостановлены;
 *  3. у `Transform`/`Mesh`/`Warp` — стандартный системный курсор;
 *  4. пиксели за рамкой слоя не обрезаются: живут в `LayerDeform.Overscan`, отменяются вместе с
 *     правкой и сохраняются в проекте.
 */
internal class Sprint33EditPolishTest {

    // --- 1. Transform: hit-test в геометрии оверлея -----------------------------------------

    private fun scene(transform: TransformState, pivot: ImagePoint? = null) = EditScene(
        selection = Selection(
            SelectionShape.RECTANGLE,
            listOf(ImagePoint(100f, 100f), ImagePoint(300f, 220f)),
        ),
        transform = transform,
        canvasWidth = 1024f,
        canvasHeight = 768f,
        pivot = pivot,
    )

    @Test
    fun inverseTransformRoundTripsAndReportsScale() {
        val pivot = ImagePoint(200f, 160f)
        val transform = TransformState(translateX = 40f, translateY = -15f, scaleX = 2f, scaleY = 2f, rotationDeg = 30f)
        val point = ImagePoint(137f, 218f)
        val moved = transform.transform(point, pivot)
        val back = transform.inverseTransform(moved, pivot)
        assertNotNull(back)
        assertEquals(point.x, back.x, 0.01f)
        assertEquals(point.y, back.y, 0.01f)
        assertEquals(2f, transform.scaleFactor(pivot), 0.001f)
        assertEquals(1f, TransformState.IDENTITY.scaleFactor(pivot), 0.001f)
    }

    @Test
    fun handlesAreHitWhereTheOverlayDrawsThem() {
        val projection = LinearCanvasProjection(scale = 1f, offsetX = 0f, offsetY = 0f)
        val shifted = TransformState(translateX = 120f, translateY = 60f)
        val live = scene(shifted)
        // Оверлей рисует ручки после трансформации — по ним и должно считаться попадание.
        val overlay = EditOverlayBuilder.build(live, EditTool.MOVE, projection)
        val gesture = EditGesture()
        for ((handle, point) in overlay.handles) {
            val target = gesture.targetAt(live, EditTool.MOVE, projection, point)
            assertEquals(EditHitKind.HANDLE, target.hit, "ручка $handle должна ловиться в своей точке")
            assertEquals(handle, target.handle, "под курсором именно нарисованная ручка $handle")
        }
        // Тело рамки тоже считается по сдвинутой геометрии: центр исходной рамки — уже не тело.
        val stale = gesture.targetAt(live, EditTool.MOVE, projection, ImagePoint(200f, 160f))
        assertEquals(EditHitKind.NONE, stale.hit, "по старой геометрии промах, а не чужая ручка")
        val movedBody = gesture.targetAt(live, EditTool.MOVE, projection, ImagePoint(320f, 220f))
        assertEquals(EditHitKind.BODY, movedBody.hit, "тело ловится там, где рамка нарисована")
    }

    @Test
    fun hitTestOfIdentityTransformIsUnchanged() {
        val projection = LinearCanvasProjection(scale = 2f, offsetX = 10f, offsetY = 20f)
        val live = scene(TransformState.IDENTITY)
        val gesture = EditGesture()
        val corner = projection.canvasToScreen(ImagePoint(100f, 100f))
        val target = gesture.targetAt(live, EditTool.MOVE, projection, corner)
        assertEquals(EditHitKind.HANDLE, target.hit)
        assertEquals(TransformHandle.NW, target.handle)
    }

    // --- 4. Пиксели за рамкой слоя -----------------------------------------------------------

    private fun redDotLayer(size: Int, x: Int, y: Int): BufferedImage {
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        for (dy in 0 until 4) for (dx in 0 until 4) image.setRGB(x + dx, y + dy, 0xFFFF0000.toInt())
        return image
    }

    private fun alphaAt(image: BufferedImage, x: Int, y: Int): Int =
        if (x !in 0 until image.width || y !in 0 until image.height) 0
        else (image.getRGB(x, y) ushr 24) and 0xFF

    @Test
    fun overscanKeepsPixelsOutsideLayerRect() {
        val canvas = BufferedImage(200, 120, BufferedImage.TYPE_INT_ARGB)
        canvas.setRGB(10, 10, 0xFF00FF00.toInt())
        canvas.setRGB(150, 100, 0xFF0000FF.toInt())
        val over = LayerDeform.Overscan.of(canvas, java.awt.Rectangle(0, 0, 100, 100))
        assertTrue(!over.isEmpty, "пиксели справа от рамки слоя попали в буфер")
        // Зелёная точка внутри рамки в буфер не попадает, синяя справа — попадает.
        assertEquals(150, over.left)
        assertEquals(100, over.top)
        assertEquals(1, over.width)
        assertEquals(1, over.height)
        val image = over.image()
        assertTrue(alphaAt(image, 0, 0) > 200, "синий пиксель сохранён")
        assertTrue(LayerDeform.Overscan.of(canvas, java.awt.Rectangle(0, 0, 200, 120)).isEmpty, "внутри рамки ничего нет")
    }

    @Test
    fun translateBeyondLayerEdgeDoesNotLosePixels() {
        // Слой 100×100 стоит в холсте 200×200 со смещением (50, 50): рамка слоя меньше холста.
        val layer = redDotLayer(100, 10, 10)
        val frame = LayerDeform.CanvasFrame(width = 200, height = 200, offsetX = 50, offsetY = 50)
        val pivot = ImagePoint(100f, 100f)
        val moved = LayerDeform.bakeDeltaWithOverscan(
            source = layer,
            previous = TransformState.IDENTITY,
            next = TransformState(translateX = 95f),
            previousGrid = null,
            nextGrid = null,
            pivot = pivot,
            frame = frame,
        )
        assertTrue(!moved.overscan.isEmpty, "сдвиг за правую границу слоя уходит в буфер, а не в корзину")
        assertTrue(alphaAt(moved.layer, 10, 10) < 40, "в самом слое пиксель уже уехал")
        // Второй жест возвращает всё на место: буфер участвует в холсте как источник.
        val back = LayerDeform.bakeDeltaWithOverscan(
            source = moved.layer,
            previous = TransformState(translateX = 95f),
            next = TransformState.IDENTITY,
            previousGrid = null,
            nextGrid = null,
            pivot = pivot,
            frame = frame,
            previousOverscan = moved.overscan,
        )
        assertTrue(alphaAt(back.layer, 10, 10) > 200, "пиксель вернулся в слой после обратного переноса")
    }

    @Test
    fun undoRestoresOverscanTogetherWithLayerPixels() {
        val history = EditHistory()
        val before = LayerDeform.LayerPixelSnapshot(7, 4, 4, ByteArray(64) { 1 })
        val after = LayerDeform.LayerPixelSnapshot(7, 4, 4, ByteArray(64) { 2 })
        val overBefore = LayerDeform.Overscan(160, 60, 2, 2, ByteArray(16) { 3 })
        val overAfter = LayerDeform.Overscan(170, 62, 2, 2, ByteArray(16) { 4 })
        history.push("Transform @ 0", ByteArray(1) { 7 }, ByteArray(1) { 9 })
        assertTrue(
            history.attachPixels(
                before = before,
                after = after,
                overscanBefore = overBefore,
                overscanAfter = overAfter,
            ),
        )
        assertNotNull(history.undo())
        assertEquals(overBefore, history.pendingOverscan, "Undo возвращает буфер «до»")
        assertNotNull(history.redo())
        assertEquals(overAfter, history.pendingOverscan, "Redo возвращает буфер «после»")
    }

    @Test
    fun projectFileStoresOutOfBoundsPixels() {
        val model = EditableSessionModel(
            documentId = "sprint33",
            canvasWidth = 1024,
            canvasHeight = 768,
            compositeCanvas = false,
            initialLayers = listOf(
                EditableSessionModel.LayerEntry(LayerInfo(1, "Layer 1", 0, 0, 1024, 768, 1f, true, 0, -1, "norm", false)),
            ),
        )
        val over = LayerDeform.Overscan(1000, 700, 3, 2, ByteArray(24) { 9 })
        model.setOverscan(1, over)
        assertEquals(over, model.overscanFor(1))
        assertEquals(1, model.overscanLayerCount())
        // Буфер переживает сохранение и переоткрытие: он лежит в манифесте и отдельной записи zip.
        val file = java.nio.file.Files.createTempFile("sprint33", ".vtproj")
        try {
            model.saveProject(file)
            val reopened = EditableSessionModel.loadProject(file, documentId = "sprint33-reopened")
            assertEquals(over, reopened.overscanFor(1), "пиксели за рамкой слоя вернулись из проекта")
        } finally {
            java.nio.file.Files.deleteIfExists(file)
        }
        model.setOverscan(1, null)
        assertEquals(0, model.overscanLayerCount(), "пустой буфер не копится в модели")
    }

    @Test
    fun projectFormatKeepsBackwardCompatibility() {
        val model = code("EditableSessionModel.kt") ?: return
        assertTrue("const val PROJECT_VERSION = 2" in model, "версия формата поднята для записей overscan")
        assertTrue(
            "require(version in PROJECT_MIN_VERSION..PROJECT_VERSION)" in model,
            "проекты версии 1 читаются как раньше",
        )
        assertTrue("\"overscan \"" in model, "манифест содержит записи overscan")
        assertTrue("\"overscan_\$layerId\"" in model, "пиксели за рамкой лежат отдельной записью архива")
    }

    // --- 3. Системный курсор ----------------------------------------------------------------

    @Test
    fun editToolsUseTheSystemCursor() {
        for (tool in EditTool.entries) {
            val cursor = EditToolCursors.cursor(tool)
            assertEquals(
                java.awt.Cursor.DEFAULT_CURSOR,
                cursor.type,
                "у ${tool.name} стандартный системный курсор, а не нарисованный",
            )
        }
        val policy = EditCursorPolicy.cursorFor(
            EditTool.MESH,
            EditTarget(EditHitKind.NODE, col = 1, row = 1),
            zoom = 2f,
            dpiScale = 1.5f,
        )
        assertEquals(java.awt.Cursor.DEFAULT_CURSOR, policy.type)
        // Форма действия по-прежнему выводится из цели — журнал и тесты опираются на неё.
        assertEquals(CursorGlyph.NODE, EditCursorPolicy.glyphFor(EditTool.MESH, EditTarget(EditHitKind.NODE, col = 0, row = 0)))
    }

    // --- 2. Окно: системное перемещение и пауза фона ----------------------------------------

    private val desktopSrc: java.nio.file.Path? = sequenceOf(
        java.nio.file.Path.of("src/main/kotlin/com/vibetoon/desktop"),
        java.nio.file.Path.of("compose/desktop/src/main/kotlin/com/vibetoon/desktop"),
    ).firstOrNull { java.nio.file.Files.isDirectory(it) }

    private fun code(name: String): String? = desktopSrc?.resolve(name)
        ?.takeIf { java.nio.file.Files.isRegularFile(it) }
        ?.let { java.nio.file.Files.readString(it) }
        ?.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        ?.replace(Regex("//[^\\n]*"), "")

    private fun nativeCode(name: String): String? = sequenceOf(
        java.nio.file.Path.of("../app/src/main/cpp/desktop"),
        java.nio.file.Path.of("compose/app/src/main/cpp/desktop"),
        java.nio.file.Path.of("app/src/main/cpp/desktop"),
        java.nio.file.Path.of("src/main/cpp/desktop"),
    ).map { it.resolve(name) }.firstOrNull { java.nio.file.Files.isRegularFile(it) }
        ?.let { java.nio.file.Files.readString(it) }

    @Test
    fun windowIsMovedByTheSystem() {
        val native = nativeCode("DesktopBridge.cpp") ?: return
        assertTrue(
            "Java_com_vibetoon_desktop_NativeSmoke_beginWindowMove" in native,
            "нативная точка старта системного перемещения объявлена",
        )
        assertTrue("WM_NCLBUTTONDOWN" in native && "HTCAPTION" in native, "жест отдан Windows")
        assertTrue("GetAncestor(window, GA_ROOT)" in native, "ищется верхнеуровневое окно, а не холст")
        // Спринт 34: жест отправляется синхронно — с `PostMessageW` он терялся и окно не двигалось.
        assertTrue("SendMessageW(window, WM_NCLBUTTONDOWN" in native, "жест уходит в систему синхронно")
        val smoke = code("NativeSmoke.kt") ?: return
        assertTrue("external fun beginWindowMove(hwnd: Long): Boolean" in smoke, "JNI-объявление на месте")
        val chrome = code("StudioChrome.kt") ?: return
        assertTrue("fun beginSystemWindowMove(" in chrome, "шапка зовёт системное перемещение")
        assertTrue("if (beginSystemWindowMove(window)) return@detectDragGestures" in chrome, "ручной перенос — только фолбэк")
        assertTrue("WindowGestureState.begin(1)" in chrome, "начало жеста видно интерфейсу сразу")
    }

    @Test
    fun backgroundUpdatesPauseDuringTheGesture() {
        // Политика паузы: вне жеста ничего не откладывается.
        WindowGestureState.resetForTest()
        WindowDragPause.resetForTest()
        assertTrue(!WindowDragPause.shouldDefer(), "без жеста обновления идут как обычно")
        WindowGestureState.begin(1)
        try {
            assertTrue(WindowDragPause.shouldDefer(), "во время жеста обновление откладывается")
            assertEquals(1L, WindowDragPause.deferred)
            assertTrue("отложено обновлений=1" in WindowDragPause.describe())
        } finally {
            WindowGestureState.end()
            WindowDragPause.resetForTest()
        }
        assertTrue(!WindowDragPause.shouldDefer(), "конец жеста возвращает обновления")

        val preview = code("RendererPreview.kt") ?: return
        assertTrue(
            "if (WindowGestureState.active) {" in preview && "frameDeferredDuringWindowGesture = true" in preview,
            "холст не считает кадры, пока окно двигают",
        )
        assertTrue(
            "frameDeferredDuringWindowGesture = false" in preview,
            "отложенный кадр заказывается один раз после жеста",
        )
        val screen = code("StartScreen.kt") ?: return
        assertTrue("dragPaused: Boolean = false" in screen, "стартовый экран умеет паузу")
        assertTrue("StartScreenThumbnails.bitmap(entry, paused)" in screen, "эскизы карточек берутся из кэша при паузе")
        assertTrue("WindowDragPause.shouldDefer()" in screen, "новая работа по эскизам откладывается")
        val main = code("Main.kt") ?: return
        assertTrue("WindowGestureState.active" in main, "интерфейс узнаёт о жесте окна")
        assertTrue("dragPaused = windowDragging" in main, "пауза доходит до стартового экрана")
    }
}
