package com.vibetoon.desktop

/**
 * Прямое взаимодействие с холстом для правок (sprint 28).
 *
 * До этого спринта рамку и сетку можно было менять только панелью дока: значения считались
 * правильно, но «взять ручку мышью» было нельзя. Здесь появляется ровно то, чего не хватало:
 *
 *  * [CanvasProjection] — единственный переход «экран ↔ холст» (зная зум, панораму, поворот и
 *    DPI, он отдаёт те же координаты, что видит человек);
 *  * [EditGesture] — состояние жеста: что под курсором, что тянем, что получилось;
 *  * [EditOverlay] — геометрия оверлея в экранных пикселях (рамка, ручки, сетка), чтобы
 *    отрисовка была тупой и её можно было проверить тестами без окна.
 *
 * Математика трансформации и сетки **не дублируется**: жест зовёт [TransformPolicy.drag] и
 * [DeformGrid.withNode], а коммит идёт через [EditPipeline]. Именно поэтому превью и результат
 * не могут разойтись, а ключи `TRANSFORM`/`MESH`/`WARP` пишутся тем же upsert, что и из панели.
 */
internal interface CanvasProjection {
    /** Пиксели холста → пиксели компонента (экран). */
    fun canvasToScreen(point: ImagePoint): ImagePoint

    /** Пиксели компонента (экран) → пиксели холста. */
    fun screenToCanvas(point: ImagePoint): ImagePoint

    /** Сколько пикселей холста в одном экранном пикселе: масштаб ручек и допусков. */
    fun canvasPxPerScreenPx(): Float
}

/** Простейшая проекция «сдвиг + масштаб»: нужна в тестах и как запасной вариант. */
internal data class LinearCanvasProjection(
    val scale: Float,
    val offsetX: Float,
    val offsetY: Float,
) : CanvasProjection {

    private val safeScale: Float get() = if (scale.isFinite() && scale > 0f) scale else 1f

    override fun canvasToScreen(point: ImagePoint): ImagePoint =
        ImagePoint(offsetX + point.x * safeScale, offsetY + point.y * safeScale)

    override fun screenToCanvas(point: ImagePoint): ImagePoint =
        ImagePoint((point.x - offsetX) / safeScale, (point.y - offsetY) / safeScale)

    override fun canvasPxPerScreenPx(): Float = 1f / safeScale

    companion object {
        val IDENTITY = LinearCanvasProjection(1f, 0f, 0f)
    }
}

/**
 * Сцена правки на текущем кадре: то, что видно пользователю и то, что уйдёт в ключ.
 *
 * Один объект на кадр вместо россыпи параметров: вызывающая сторона собирает его из состояния
 * приложения (`timelineSettings`, `editPayloads`), а жест только читает.
 */
internal data class EditScene(
    val selection: Selection = Selection.NONE,
    val transform: TransformState = TransformState.IDENTITY,
    val grid: DeformGrid = DeformGrid.template(),
    val gridKind: KeyKind = KeyKind.MESH,
    val settings: TimelineSettings = TimelineSettings(),
    val payloads: EditPayloads = EditPayloads.EMPTY,
    val frame: Int = 0,
    val canvasWidth: Float = 1f,
    val canvasHeight: Float = 1f,
    /**
     * Спринт 29: опорная точка трансформации в пикселях холста.
     *
     * `null` — центр рамки (поведение sprint 28 без изменений). Выбранная точка приходит из
     * `TransformPivotPolicy.pivotOf` и **запекается** в сдвиг при коммите, поэтому ключ остаётся
     * теми же пятью числами (`translate/scale/rotation`), а файл проекта — совместимым.
     */
    val pivot: ImagePoint? = null,
    /**
     * Спринт 29: радиус влияния инструмента `Warp` в пикселях холста.
     *
     * `0` — узел тянется один (поведение `Mesh` и sprint 28); `> 0` — жест применяет локальную
     * деформацию с весом `1 − d²/r²` (`WarpInfluence`, канон мобильного `DeformBrush`),
     * то есть двигаются все узлы в радиусе, а не только взятый.
     */
    val warpRadiusPx: Float = 0f,
) {
    val bounds: SelectionBounds? get() = selection.bounds

    /** Есть ли что тянуть: без выделения рамки нет. */
    val hasFrame: Boolean get() = bounds?.isEmpty == false
}

/** Что под курсором: тело рамки, ручка масштаба/поворота или узел сетки. */
internal enum class EditHitKind { NONE, BODY, HANDLE, NODE }

internal data class EditTarget(
    val hit: EditHitKind = EditHitKind.NONE,
    val handle: TransformHandle = TransformHandle.NONE,
    val col: Int = -1,
    val row: Int = -1,
) {
    val active: Boolean get() = hit != EditHitKind.NONE

    /** Режим трансформации, которым тянется цель; null — узел сетки или пустое место. */
    val mode: TransformMode?
        get() = when {
            hit == EditHitKind.BODY -> TransformMode.MOVE
            handle == TransformHandle.ROTATE -> TransformMode.ROTATE
            hit == EditHitKind.HANDLE -> TransformMode.SCALE
            else -> null
        }

    companion object {
        val NONE = EditTarget()
    }
}

/** Результат промежуточного шага жеста — то, что показывается как живое превью. */
internal data class EditDrag(
    val active: Boolean,
    val transform: TransformState = TransformState.IDENTITY,
    val grid: DeformGrid? = null,
    val label: String = "",
)

/**
 * Жест правки: «взял — тянул — отпустил».
 *
 * Состояние не интегрируется по шагам: каждый шаг пересчитывается от состояния **на начало**
 * жеста (это делает [TransformPolicy.drag] и [DeformGrid.withNode]), поэтому дрожание мыши и
 * лишние события не накапливают ошибку, а отмена жеста возвращает ровно исходное состояние.
 */
internal class EditGesture {

    private var scene: EditScene? = null
    val activeScene: EditScene? get() = scene.takeIf { active }
    var startProjection: CanvasProjection? = null
        private set
    private var target: EditTarget = EditTarget.NONE
    private var startCanvas = ImagePoint(0f, 0f)
    private var startTransform = TransformState.IDENTITY
    private var startNodeDx = 0f
    private var startNodeDy = 0f
    private var previewTransform = TransformState.IDENTITY
    private var previewGrid: DeformGrid? = null
    private var active = false

    val isDragging: Boolean get() = active

    val currentTarget: EditTarget get() = target

    /** Живое превью: то, что рисуется до отпускания кнопки. */
    val drag: EditDrag
        get() = EditDrag(active, previewTransform, previewGrid, if (target.hit == EditHitKind.NODE) "узел" else "рамка")

    /**
     * Что находится под точкой [screenPoint].
     *
     * Порядок важен и совпадает с ожиданиями человека: сначала узлы сетки (они мельче и внутри
     * рамки), затем ручки рамки, затем тело. Допуск переводится из экранных пикселей в пиксели
     * холста через [CanvasProjection]: при сильном зуме ручки не «съедают» пол-рамки.
     */
    fun targetAt(scene: EditScene, tool: EditTool, projection: CanvasProjection, screenPoint: ImagePoint): EditTarget {
        if (!scene.hasFrame) return EditTarget.NONE
        val canvasPoint = projection.screenToCanvas(screenPoint)
        val bounds = scene.bounds ?: return EditTarget.NONE
        val pivot = bounds.center
        // Спринт 33: ручки рисуются **после** трансформации (см. [EditOverlayBuilder.build]),
        // поэтому и попадание считается в той же геометрии: точка экрана переводится обратным
        // преобразованием в координаты рамки. Раньше hit-test брал исходную рамку — при
        // сдвинутом/повёрнутом слое ручки были в одном месте, а хватались в другом.
        val localPoint = scene.transform.inverseTransform(canvasPoint, pivot) ?: canvasPoint
        val scale = scene.transform.scaleFactor(pivot)
        val tolerance = TransformHandles.HANDLE_PX * projection.canvasPxPerScreenPx() / scale

        if (tool.keyKind == KeyKind.MESH || tool.keyKind == KeyKind.WARP) {
            val node = nodeAt(scene, projection, screenPoint)
            if (node != null) return EditTarget(EditHitKind.NODE, TransformHandle.NONE, node.col, node.row)
            // Sprint 29-fix: сетка ловится и «рядом». Раньше жест начинался только при попадании
            // в 8 экранных пикселей от узла — на сетке 3×3 человек почти никогда не попадал, и
            // `Mesh`/`Warp` молча не работали: клик потреблялся, коммита не было.
            // Теперь внутри рамки берётся ближайший узел (для `Warp` точка клика — центр
            // влияния, поэтому узел нужен только как «ручка» коммита).
            if (!bounds.contains(localPoint)) return EditTarget.NONE
            val nearest = nearestNode(scene, projection, screenPoint) ?: return EditTarget.NONE
            return EditTarget(EditHitKind.NODE, TransformHandle.NONE, nearest.col, nearest.row)
        }

        val handle = TransformHandles.at(bounds, localPoint, tolerance)
        if (handle == TransformHandle.NONE) return EditTarget.NONE
        if (handle == TransformHandle.MOVE) {
            // Тело рамки тянется только инструментом перемещения: у Scale/Rotate клик внутри
            // рамки не должен неожиданно двигать содержимое.
            return if (tool.mode == TransformMode.MOVE || tool.mode == null) EditTarget(EditHitKind.BODY) else EditTarget.NONE
        }
        return EditTarget(EditHitKind.HANDLE, handle)
    }

    /** Ближайший узел сетки без ограничения допуском: берётся, когда клик внутри рамки. */
    private fun nearestNode(scene: EditScene, projection: CanvasProjection, screenPoint: ImagePoint): DeformNode? =
        nearestNodeDistance(scene, projection, screenPoint)?.first

    private fun nearestNodeDistance(
        scene: EditScene,
        projection: CanvasProjection,
        screenPoint: ImagePoint,
    ): Pair<DeformNode, Float>? {
        var best: DeformNode? = null
        var bestDistance = Float.MAX_VALUE
        for (node in scene.grid.nodes) {
            val base = scene.grid.templatePoint(node.col, node.row)
            val screen = projection.canvasToScreen(
                ImagePoint((base.x + node.dx) * scene.canvasWidth, (base.y + node.dy) * scene.canvasHeight),
            )
            val dx = screen.x - screenPoint.x
            val dy = screen.y - screenPoint.y
            val distance = kotlin.math.sqrt(dx * dx + dy * dy)
            if (distance < bestDistance) {
                best = node
                bestDistance = distance
            }
        }
        val node = best ?: return null
        return node to bestDistance
    }

    private fun nodeAt(scene: EditScene, projection: CanvasProjection, screenPoint: ImagePoint): DeformNode? {
        val tolerance = NODE_HIT_PX
        var best: DeformNode? = null
        var bestDistance = Float.MAX_VALUE
        for (node in scene.grid.nodes) {
            val base = scene.grid.templatePoint(node.col, node.row)
            val u = base.x + node.dx
            val v = base.y + node.dy
            val screen = projection.canvasToScreen(
                ImagePoint(u * scene.canvasWidth, v * scene.canvasHeight),
            )
            val dx = screen.x - screenPoint.x
            val dy = screen.y - screenPoint.y
            val distance = kotlin.math.sqrt(dx * dx + dy * dy)
            if (distance <= tolerance && distance < bestDistance) {
                best = node
                bestDistance = distance
            }
        }
        return best
    }

    /** Начать жест. Возвращает цель: если пусто — жест не начинается, клик идёт дальше. */
    fun begin(scene: EditScene, tool: EditTool, projection: CanvasProjection, screenPoint: ImagePoint): EditTarget {
        val found = targetAt(scene, tool, projection, screenPoint)
        if (!found.active) return EditTarget.NONE
        this.scene = scene
        startProjection = projection
        target = found
        active = true
        startCanvas = projection.screenToCanvas(screenPoint)
        startTransform = scene.transform
        previewTransform = scene.transform
        previewGrid = scene.grid
        if (found.hit == EditHitKind.NODE) {
            val node = scene.grid.node(found.col, found.row)
            startNodeDx = node.dx
            startNodeDy = node.dy
        }
        return found
    }

    /** Продолжить жест: [uniformShift] — зажатый Shift (равномерный масштаб / шаг поворота). */
    fun drag(projection: CanvasProjection, screenPoint: ImagePoint, uniformShift: Boolean): EditDrag {
        if (!active) return EditDrag(false)
        val scene = this.scene ?: return EditDrag(false)
        val current = (startProjection ?: projection).screenToCanvas(screenPoint)
        if (target.hit == EditHitKind.NODE) {
            val grid = scene.grid
            val canvasDx = current.x - startCanvas.x
            val canvasDy = current.y - startCanvas.y
            val width = scene.canvasWidth.takeIf { it > 0f } ?: 1f
            val height = scene.canvasHeight.takeIf { it > 0f } ?: 1f
            // Sprint 29, блок 2: `Warp` — локальная деформация с радиусом влияния.
            // Формула веса и ограничение сдвига взяты из канона (`WarpInfluence`), математика
            // сетки остаётся общей: на выходе обычная `DeformGrid`, которая уходит в ключ WARP.
            if (scene.warpRadiusPx > 0f) {
                previewGrid = WarpInfluence.apply(
                    grid = grid,
                    canvasWidth = width,
                    canvasHeight = height,
                    centerXPx = startCanvas.x,
                    centerYPx = startCanvas.y,
                    radiusPx = scene.warpRadiusPx,
                    dragXPx = canvasDx,
                    dragYPx = canvasDy,
                )
                return EditDrag(true, previewTransform, previewGrid, "локально")
            }
            val dx = (startNodeDx + canvasDx / width).coerceIn(-1f, 1f)
            val dy = (startNodeDy + canvasDy / height).coerceIn(-1f, 1f)
            previewGrid = grid.withNode(target.col, target.row, dx, dy)
            return EditDrag(true, previewTransform, previewGrid, "узел")
        }
        val mode = target.mode ?: TransformMode.MOVE
        val bounds = scene.bounds ?: return EditDrag(false)
        // Sprint 29: опорная точка. Поворот считается вокруг выбранной точки, а результат
        // запекается в сдвиг относительно центра рамки — ключ остаётся теми же пятью числами,
        // и оверлей (он проецирует рамку вокруг центра) показывает ровно то, что уйдёт в ключ.
        val pivot = scene.pivot
        val raw = if (mode == TransformMode.ROTATE && pivot != null) {
            TransformPolicy.rotate(
                original = startTransform,
                pivot = pivot,
                start = startCanvas,
                current = current,
                snap = uniformShift,
            )
        } else {
            TransformPolicy.drag(
                original = startTransform,
                mode = mode,
                handle = if (mode == TransformMode.SCALE) target.handle else TransformHandle.MOVE,
                start = startCanvas,
                current = current,
                bounds = bounds,
                uniformShift = uniformShift,
                // Та же опора, вокруг которой рисуется оверлей и считается запекание.
                pivot = pivot ?: bounds.center,
            )
        }
        // Ключ хранится вокруг центра рамки (`TransformState.matrix(bounds.center)`): жест,
        // посчитанный вокруг выбранной пользователем опоры, запекается в сдвиг. Спринт 34:
        // это касается не только поворота — масштаб за ручку тоже считается в опорных
        // координатах (закреплённый угол), иначе после коммита слой «прыгал» бы на разнице опор.
        val customPivot = pivot != null && (mode == TransformMode.ROTATE || mode == TransformMode.SCALE)
        previewTransform = if (customPivot) {
            TransformPivotPolicy.bake(raw, pivot!!, bounds.center)
        } else {
            raw
        }
        return EditDrag(true, previewTransform, null, mode.label)
    }

    /**
     * Отпустить кнопку: единственный путь коммита.
     *
     * Возвращает шаг правки (ключ + данные + выделение) или `null`, если жест ничего не изменил —
     * пустые шаги в историю не попадают, иначе `Ctrl+Z` «не работает» из-за записей-пустышек.
     */
    fun end(): EditStep? {
        val scene = this.scene
        val finished = target
        active = false
        target = EditTarget.NONE
        this.scene = null
        startProjection = null
        if (scene == null) return null
        return when (finished.hit) {
            EditHitKind.NODE -> {
                val grid = previewGrid ?: return null
                // Sprint 29: `Warp` меняет несколько узлов сразу (радиус влияния), поэтому
                // коммитится **вся** сетка кадра, а не только взятый узел — иначе от жеста
                // остался бы один узел, а остальные «прыгнули» бы обратно.
                if (scene.warpRadiusPx > 0f) {
                    if (grid.nodes == scene.grid.nodes) return null
                    return EditPipeline.commitGrid(
                        settings = scene.settings,
                        payloads = scene.payloads,
                        frame = scene.frame,
                        kind = scene.gridKind,
                        grid = grid,
                        selection = scene.selection,
                    ).copy(transform = scene.transform)
                }
                val node = grid.node(finished.col, finished.row)
                val before = scene.grid.node(finished.col, finished.row)
                if (node.dx == before.dx && node.dy == before.dy) return null
                EditPipeline.commitNode(
                    settings = scene.settings,
                    payloads = scene.payloads,
                    frame = scene.frame,
                    kind = scene.gridKind,
                    grid = scene.grid,
                    col = finished.col,
                    row = finished.row,
                    dx = node.dx,
                    dy = node.dy,
                    selection = scene.selection,
                ).copy(transform = scene.transform)
            }
            EditHitKind.BODY, EditHitKind.HANDLE -> {
                if (previewTransform == scene.transform) return null
                EditPipeline.commitTransform(
                    settings = scene.settings,
                    payloads = scene.payloads,
                    frame = scene.frame,
                    state = previewTransform,
                    selection = scene.selection,
                )
            }
            EditHitKind.NONE -> null
        }
    }

    /** Отмена жеста (Esc, потеря фокуса, смена инструмента): состояние возвращается к исходному. */
    fun cancel() {
        active = false
        target = EditTarget.NONE
        scene = null
        startProjection = null
        previewTransform = startTransform
        previewGrid = null
    }

    companion object {
        /** Радиус попадания в узел сетки в экранных пикселях: узлы мелкие, но попадать надо. */
        const val NODE_HIT_PX = 8f
    }
}

/**
 * Геометрия оверлея в экранных координатах.
 *
 * Ничего не рисует и ничего не решает — только считает точки, поэтому проверяется тестами без
 * окна и без GPU. Отрисовка (в `RendererPreview`) остаётся тупой: линии, квадраты, точки.
 */
internal data class EditOverlay(
    val active: Boolean,
    val selectionOutline: List<ImagePoint> = emptyList(),
    val frame: List<ImagePoint> = emptyList(),
    val handles: Map<TransformHandle, ImagePoint> = emptyMap(),
    val gridLines: List<Pair<ImagePoint, ImagePoint>> = emptyList(),
    val nodes: List<NodeMark> = emptyList(),
    /** Спринт 29: экранная точка опоры трансформации (маркер «пивот»); `null` — центр рамки. */
    val pivot: ImagePoint? = null,
) {
    internal data class NodeMark(val point: ImagePoint, val moved: Boolean)
}

internal object EditOverlayBuilder {

    /**
     * Собрать оверлей для сцены.
     *
     * Рамка показывается **с учётом** текущего состояния трансформации (в том числе живого
     * превью жеста): ручки едут за поворотом и масштабом, иначе «тянул за угол, а он в другом
     * месте» — как раз то, из-за чего инструменты трансформации раздражают.
     */
    fun build(
        scene: EditScene,
        tool: EditTool?,
        projection: CanvasProjection,
        liveTransform: TransformState = scene.transform,
        liveGrid: DeformGrid = scene.grid,
        pivotOverride: ImagePoint? = scene.pivot,
    ): EditOverlay {
        if (tool == null) return EditOverlay(active = false)
        val bounds = scene.bounds ?: return EditOverlay(active = false)
        if (!scene.hasFrame) return EditOverlay(active = false)
        val pivot = bounds.center
        val outline = scene.selection.points.map { projection.canvasToScreen(liveTransform.transform(it, pivot)) }
        val corners = listOf(
            ImagePoint(bounds.left, bounds.top),
            ImagePoint(bounds.right, bounds.top),
            ImagePoint(bounds.right, bounds.bottom),
            ImagePoint(bounds.left, bounds.bottom),
        ).map { projection.canvasToScreen(liveTransform.transform(it, pivot)) }
        val handles = TransformHandles.positions(bounds)
            .mapValues { (_, point) -> projection.canvasToScreen(liveTransform.transform(point, pivot)) }
        val showGrid = tool.keyKind == KeyKind.MESH || tool.keyKind == KeyKind.WARP
        val gridLines = mutableListOf<Pair<ImagePoint, ImagePoint>>()
        val nodes = mutableListOf<EditOverlay.NodeMark>()
        if (showGrid) {
            fun position(col: Int, row: Int): ImagePoint {
                val base = liveGrid.templatePoint(col, row)
                val node = liveGrid.node(col, row)
                val u = base.x + node.dx
                val v = base.y + node.dy
                return projection.canvasToScreen(ImagePoint(u * scene.canvasWidth, v * scene.canvasHeight))
            }
            for (row in 0 until liveGrid.rows) {
                for (col in 0 until liveGrid.cols - 1) {
                    gridLines += position(col, row) to position(col + 1, row)
                }
            }
            for (col in 0 until liveGrid.cols) {
                for (row in 0 until liveGrid.rows - 1) {
                    gridLines += position(col, row) to position(col, row + 1)
                }
            }
            for (node in liveGrid.nodes) {
                nodes += EditOverlay.NodeMark(
                    point = position(node.col, node.row),
                    moved = node.dx != 0f || node.dy != 0f,
                )
            }
        }
        return EditOverlay(
            active = true,
            pivot = pivotOverride?.let { projection.canvasToScreen(it) },
            selectionOutline = outline,
            frame = corners,
            handles = handles,
            gridLines = gridLines,
            nodes = nodes,
        )
    }
}

/**
 * Курсор под текущей целью.
 *
 * Спринт 33: у `Transform`/`Mesh`/`Warp` остаётся **стандартный системный курсор**. Раньше здесь
 * рисовались собственные картинки (четырёхсторонняя стрелка, диагональ с квадратом, круговая
 * стрелка, ромб узла): они закрывали саму ручку/узел под курсором, на HiDPI выглядели
 * «наклейкой» и мешали понять, что тянется именно элемент рамки. Форму действия теперь читает
 * оверлей (ручка, кольцо поворота, узел сетки), а указатель — системный.
 *
 * [glyphFor] остаётся: по нему журнал и тесты понимают, что под курсором, но в AWT-курсор он
 * больше не превращается.
 */
internal object EditCursorPolicy {

    /** Глиф для цели: тело — перемещение, ручки — масштаб/поворот, узлы — узел сетки. */
    fun glyphFor(tool: EditTool, target: EditTarget): CursorGlyph = when {
        target.hit == EditHitKind.NODE -> CursorGlyph.NODE
        target.hit == EditHitKind.BODY -> CursorGlyph.MOVE
        target.handle == TransformHandle.ROTATE -> CursorGlyph.ROTATE
        target.hit == EditHitKind.HANDLE -> CursorGlyph.SCALE
        else -> tool.glyph
    }

    /** Системный курсор: единая точка правды для всех инструментов правки. */
    fun systemCursor(): java.awt.Cursor = java.awt.Cursor.getDefaultCursor()

    /**
     * Курсор для инструмента правки — всегда системная стрелка.
     *
     * Параметры оставлены в сигнатуре: вызывающая сторона (наведение и перетаскивание) передаёт
     * цель, зум и DPI, а решение «какой курсор» принимается здесь — поэтому возврат к
     * саморисованным курсорам не потребует правок в рендерере.
     */
    fun cursorFor(@Suppress("UNUSED_PARAMETER") tool: EditTool, @Suppress("UNUSED_PARAMETER") target: EditTarget,
                  @Suppress("UNUSED_PARAMETER") zoom: Float, @Suppress("UNUSED_PARAMETER") dpiScale: Float): java.awt.Cursor =
        systemCursor()
}


/** EDT only. Keep the latest pointer sample until the display tick or release. */
internal class DeformDragSamples {
    private var x = 0
    private var y = 0
    private var pending = false

    fun reset(x: Int, y: Int) {
        this.x = x
        this.y = y
        pending = false
    }

    fun offer(x: Int, y: Int) {
        if (this.x == x && this.y == y) return
        this.x = x
        this.y = y
        pending = true
    }

    inline fun drain(render: (Int, Int) -> Unit) {
        if (!pending) return
        pending = false
        render(x, y)
    }
}
