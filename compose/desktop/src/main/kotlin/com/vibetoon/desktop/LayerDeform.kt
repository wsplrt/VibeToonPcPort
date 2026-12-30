package com.vibetoon.desktop

import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Спринт 30, блок P0: **деформация пикселей активного слоя**.
 *
 * До этого спринта ключи `TRANSFORM`/`MESH`/`WARP` писались в `TimelineSettings`/`EditPayloads`
 * и историю, но путь «ключ деформации → пиксели холста» отсутствовал: инструменты двигали
 * только рамку и сетку. Здесь появляется единственная реализация этого пути — CPU-растеризация
 * на **одном слое**, без переписывания композитора и без полного readback документа.
 *
 * Математика намеренно не дублирует канон:
 *
 *  * трансформация берёт готовую матрицу [TransformState.matrix] (тот же порядок `a b c d e f`,
 *    что у `AffineTransform`; опорная точка — `TransformPivotPolicy`/центр рамки);
 *  * сетка — это [DeformGrid] из `Mesh` (3×3) и `Warp` (4×4): узлы хранят смещения в долях
 *    холста, поэтому и прямой, и обратный проход идут в пикселях холста;
 *  * отображение сетки — попиксельно точное **обратное** преобразование по треугольникам
 *    ячейки (билинейная ячейка разбивается на два треугольника). Это даёт полноценную картинку
 *    без дыр и без «растянутых» краёв, которые появляются при прямом сплаттинге.
 *
 * Качество и скорость: сэмплирование билинейное, альфа не премультиплицируется (так же, как в
 * остальном порте), размер результата равен размеру холста. Для живого превью тот же код
 * вызывается с уменьшением ([preview]) — маленький буфер считается за единицы миллисекунд,
 * поэтому движение мыши не упирается в полный кадр.
 */
internal object LayerDeform {

    /** Пиксели слоя в формате nativa: RGBA, 4 байта на пиксель, построчно. */
    internal data class LayerPixelSnapshot(
        val layerId: Int,
        val width: Int,
        val height: Int,
        val rgba: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean =
            other is LayerPixelSnapshot && other.layerId == layerId && other.width == width &&
                other.height == height && other.rgba.contentEquals(rgba)

        override fun hashCode(): Int = ((layerId * 31 + width) * 31 + height) * 31 + rgba.contentHashCode()
    }

    /** Результат запекания: что было до и что стало после — для `Undo`/`Redo`. */
    internal data class BakeResult(
        val before: LayerPixelSnapshot,
        val after: LayerPixelSnapshot,
        /**
         * Спринт 33: пиксели, оказавшиеся за границей слоя, до и после жеста.
         *
         * Живут рядом с обычным снимком слоя: `Ctrl+Z` обязан вернуть не только буфер слоя, но и
         * то, что ушло за его рамку, иначе «перенос за холст» съедался бы отменой наполовину.
         */
        val overscanBefore: Overscan? = null,
        val overscanAfter: Overscan? = null,
    )

    /**
     * Спринт 33: пиксели за границей слоя.
     *
     * Слой в нативе имеет фиксированную рамку (`x, y, width, height`). Деформация считается на
     * холсте, поэтому сдвиг/масштаб выносит часть картинки **за** эту рамку — раньше такие
     * пиксели обрезались при возврате буфера в слой и терялись навсегда (в том числе после
     * `Undo`). Теперь они складываются в отдельный буфер в координатах холста и рисуются поверх
     * кадра, а проект сохраняет его вместе с пикселями слоя.
     *
     * Буфер обрезан по плотной рамке непрозрачных пикселей: пустые области не занимают память.
     */
    internal data class Overscan(
        /** Левый край в пикселях холста. */
        val left: Int,
        /** Верхний край в пикселях холста. */
        val top: Int,
        val width: Int,
        val height: Int,
        /** RGBA построчно: 4 байта на пиксель, порядок как у натива. */
        val rgba: ByteArray,
    ) {
        val isEmpty: Boolean get() = width <= 0 || height <= 0 || rgba.size.toLong() < width.toLong() * height * 4L

        /** Размер данных, который занимает буфер (для журнала и бюджета памяти). */
        val bytes: Int get() = if (isEmpty) 0 else width * height * 4

        override fun equals(other: Any?): Boolean {
            if (other !is Overscan) return false
            return left == other.left && top == other.top && width == other.width &&
                height == other.height && rgba.contentEquals(other.rgba)
        }

        override fun hashCode(): Int = (((left * 31 + top) * 31 + width) * 31 + height) * 31 + rgba.contentHashCode()

        /** Картинка для AWT-слоя: рисование идёт по координатам холста. */
        fun image(): BufferedImage {
            val w = width.coerceAtLeast(1)
            val h = height.coerceAtLeast(1)
            val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            if (isEmpty) return out
            val pixels = IntArray(w * h)
            for (i in 0 until w * h) {
                val o = i * 4
                val r = rgba[o].toInt() and 0xFF
                val g = rgba[o + 1].toInt() and 0xFF
                val b = rgba[o + 2].toInt() and 0xFF
                val a = rgba[o + 3].toInt() and 0xFF
                pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            out.setRGB(0, 0, w, h, pixels, 0, w)
            return out
        }

        companion object {
            val EMPTY = Overscan(0, 0, 0, 0, ByteArray(0))

            /**
             * Пиксели [image], которые лежат **вне** прямоугольника слоя [rect].
             *
             * Прямоугольник задан в координатах изображения: `image` — буфер холста, `rect` —
             * рамка слоя внутри него. Возвращается плотная вырезка по непрозрачным пикселям,
             * пустая — если за рамкой ничего не осталось.
             */
            fun of(image: BufferedImage, rect: java.awt.Rectangle): Overscan {
                val w = image.width
                val h = image.height
                if (w <= 0 || h <= 0) return EMPTY
                val full = rect.width >= w && rect.height >= h && rect.x <= 0 && rect.y <= 0
                if (full) return EMPTY
                val pixels = IntArray(w * h)
                image.getRGB(0, 0, w, h, pixels, 0, w)
                var minX = Int.MAX_VALUE
                var minY = Int.MAX_VALUE
                var maxX = -1
                var maxY = -1
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        if (rect.contains(x, y)) continue
                        val argb = pixels[y * w + x]
                        if ((argb ushr 24) and 0xFF == 0) continue
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
                if (maxX < minX || maxY < minY) return EMPTY
                val outW = maxX - minX + 1
                val outH = maxY - minY + 1
                val rgba = ByteArray(outW * outH * 4)
                var o = 0
                for (y in minY..maxY) {
                    for (x in minX..maxX) {
                        val argb = if (rect.contains(x, y)) 0 else pixels[y * w + x]
                        rgba[o] = ((argb ushr 16) and 0xFF).toByte()
                        rgba[o + 1] = ((argb ushr 8) and 0xFF).toByte()
                        rgba[o + 2] = (argb and 0xFF).toByte()
                        rgba[o + 3] = ((argb ushr 24) and 0xFF).toByte()
                        o += 4
                    }
                }
                return Overscan(minX, minY, outW, outH, rgba)
            }
        }
    }

    /** Запекание дельты вместе с пикселями за рамкой слоя. */
    internal data class DeformResult(
        val layer: BufferedImage,
        val overscan: Overscan,
    )

    /**
     * Рамка слоя внутри холста: размер холста и смещение буфера слоя.
     *
     * Ключи `TRANSFORM`/`MESH`/`WARP` живут в **координатах холста**: матрица строится вокруг
     * опорной точки холста, а узлы сетки — доли холста. Буфер слоя может быть меньше холста и
     * стоять со смещением (PSD-слой 800×600 на холсте 1920×1080 в точке 100, 50). Поэтому
     * деформация всегда считается на холсте, а обратно в слой отдаётся его собственный
     * прямоугольник — иначе слой масштабировался вокруг своего центра и «уезжал».
     */
    internal data class CanvasFrame(
        val width: Int,
        val height: Int,
        val offsetX: Int = 0,
        val offsetY: Int = 0,
    ) {
        /** Слой занимает весь холст без смещения — самый частый случай (стартовый холст). */
        fun matchesLayer(layerWidth: Int, layerHeight: Int): Boolean =
            offsetX == 0 && offsetY == 0 && width == layerWidth && height == layerHeight

        /**
         * Рамка, покрывающая и холст, и сам слой.
         *
         * Слой не обязан быть внутри холста (PSD-слой больше холста или с отрицательным
         * смещением). Запекание по «только холсту» обрезало бы его содержимое навсегда,
         * поэтому рабочий буфер расширяется до объединения двух прямоугольников, а обратно
         * отдаётся ровно рамка слоя.
         */
        fun expandedFor(layerWidth: Int, layerHeight: Int): CanvasFrame {
            val left = minOf(0, offsetX)
            val top = minOf(0, offsetY)
            val right = maxOf(width, offsetX + layerWidth)
            val bottom = maxOf(height, offsetY + layerHeight)
            return CanvasFrame(
                width = (right - left).coerceAtLeast(1),
                height = (bottom - top).coerceAtLeast(1),
                offsetX = offsetX - left,
                offsetY = offsetY - top,
            )
        }

        /**
         * Спринт 33: расширить буфер так, чтобы в него попал прямоугольник [left, top, right, bottom]
         * (координаты текущего буфера). Нужно для возврата ранее ушедших за рамку пикселей.
         */
        fun expandedTo(left: Int, top: Int, right: Int, bottom: Int): CanvasFrame {
            val l = minOf(0, offsetX, left)
            val t = minOf(0, offsetY, top)
            val r = maxOf(width, offsetX, right)
            val b = maxOf(height, offsetY, bottom)
            return CanvasFrame(
                width = (r - l).coerceAtLeast(1),
                height = (b - t).coerceAtLeast(1),
                offsetX = offsetX - l,
                offsetY = offsetY - t,
            )
        }

        companion object {
            fun of(image: BufferedImage): CanvasFrame =
                CanvasFrame(image.width, image.height, 0, 0)
        }
    }

    /** Нужно ли вообще что-то печь: тождественная правка пиксели не трогает. */
    fun isIdentity(transform: TransformState, grid: DeformGrid?): Boolean =
        transform.isIdentity && (grid == null || grid.isIdentity)

    /**
     * Запекание в полном размере холста: трансформация, затем сетка.
     *
     * Порядок фиксирован (`TRANSFORM` → `MESH`/`WARP`) и совпадает с тем, как ключи читает
     * композитор: сначала рамка, потом локальная деформация внутри рамки.
     */
    fun bake(
        source: BufferedImage,
        transform: TransformState,
        grid: DeformGrid?,
        pivot: ImagePoint,
    ): BufferedImage = deformLayerInCanvas(
        source = source,
        matrix = transform.matrix(pivot),
        grid = grid,
        frame = CanvasFrame.of(source),
        scale = 1f,
    ).layer

    /**
     * Запекание **дельты** между двумя состояниями ключа (спринт 32-фикс).
     *
     * Ключи `TRANSFORM`/`MESH`/`WARP` абсолютные: `TransformPolicy.drag` и `DeformGrid.withNode`
     * пересчитывают значение от состояния на начало жеста. Пиксели же меняются накопительно —
     * поэтому печь надо не «новое состояние», а разницу `next ∘ prev⁻¹`, иначе второй жест
     * сдвигал картинку дважды (ключ 20 px, а слой уезжал на 30 px).
     */
    fun bakeDelta(
        source: BufferedImage,
        previous: TransformState,
        next: TransformState,
        previousGrid: DeformGrid?,
        nextGrid: DeformGrid?,
        pivot: ImagePoint,
        frame: CanvasFrame = CanvasFrame.of(source),
    ): BufferedImage =
        deformLayerInCanvas(
            source = source,
            matrix = deltaMatrix(previous.matrix(pivot), next.matrix(pivot)),
            grid = deltaGrid(previousGrid, nextGrid),
            previousGrid = previousGrid,
            nextGrid = nextGrid,
            frame = frame,
            scale = 1f,
        ).layer

    /**
     * Спринт 33: запекание дельты с сохранением пикселей за границей слоя.
     *
     * Отличие от [bakeDelta] только в судьбе картинки вне рамки слоя: раньше она обрезалась,
     * теперь возвращается в [DeformResult.overscan]. [previous] возвращается в холст до
     * деформации — иначе второй жест «отрезал» бы то, что уже ушло за рамку в первом.
     */
    fun bakeDeltaWithOverscan(
        source: BufferedImage,
        previous: TransformState,
        next: TransformState,
        previousGrid: DeformGrid?,
        nextGrid: DeformGrid?,
        pivot: ImagePoint,
        frame: CanvasFrame = CanvasFrame.of(source),
        previousOverscan: Overscan? = null,
    ): DeformResult = deformLayerInCanvas(
        source = source,
        matrix = deltaMatrix(previous.matrix(pivot), next.matrix(pivot)),
        grid = deltaGrid(previousGrid, nextGrid),
        previousGrid = previousGrid,
        nextGrid = nextGrid,
        frame = frame,
        scale = 1f,
        keepOverscan = true,
        previousOverscan = previousOverscan,
    )

    /**
     * Превью дельты тем же кодом, что и запекание, но на уменьшенном буфере.
     *
     * Параметры совпадают с [bakeDelta] один в один — опорная точка, рамка холста и дельта.
     * Раньше превью считало матрицу само (и вокруг центра холста), поэтому для `SCALE`/`ROTATE`
     * с выбранной опорной точкой картинка под курсором и запечённый слой расходились.
     */
    fun previewDelta(
        source: BufferedImage,
        previous: TransformState,
        next: TransformState,
        previousGrid: DeformGrid?,
        nextGrid: DeformGrid?,
        pivot: ImagePoint,
        frame: CanvasFrame = CanvasFrame.of(source),
        maxWidth: Int = PREVIEW_MAX_WIDTH,
    ): BufferedImage {
        val preview = previewDelta(source, previous, next, previousGrid, nextGrid, pivot, frame, maxWidth, null)
        val work = preview.bounds
        val sx = preview.image.width.toFloat() / work.width
        val sy = preview.image.height.toFloat() / work.height
        return cropExact(preview.image, (-work.offsetX * sx).roundToInt(), (-work.offsetY * sy).roundToInt(),
            (frame.width * sx).roundToInt().coerceAtLeast(1), (frame.height * sy).roundToInt().coerceAtLeast(1))
    }

    /** The reduced raster covers the entire work rectangle, including negative canvas coordinates. */
    data class PlacedPreview(val image: BufferedImage, val bounds: CanvasFrame)

    fun previewDelta(
        source: BufferedImage,
        previous: TransformState,
        next: TransformState,
        previousGrid: DeformGrid?,
        nextGrid: DeformGrid?,
        pivot: ImagePoint,
        frame: CanvasFrame = CanvasFrame.of(source),
        maxWidth: Int = PREVIEW_MAX_WIDTH,
        previousOverscan: Overscan?,
    ): PlacedPreview {
        val delta = deltaMatrix(previous.matrix(pivot), next.matrix(pivot))
        val grid = deltaGrid(previousGrid, nextGrid)
        val over = previousOverscan?.takeUnless { it.isEmpty }
        val work = workFrame(source, frame, over, delta, if (grid != null) nextGrid else null)
        val image = deformInSpace(bufferOf(source, frame, work, over), delta, grid, work,
            frame.width, frame.height, scaleFor(work, maxWidth), previousGrid, nextGrid)
        return PlacedPreview(image, work)
    }

    /**
     * Прямоугольник рабочего буфера: холст ∪ слой ∪ ранее ушедшие за рамку пиксели.
     *
     * Спринт 34: именно этот прямоугольник (а не размер холста) определяет буфер, но **не**
     * геометрию сетки и матрицы — они всегда в координатах холста. Раньше размер буфера
     * подменял размер холста, и сетка «растягивалась» вместе с расширением.
     */
    private fun workFrame(
        source: BufferedImage,
        frame: CanvasFrame,
        previous: Overscan?,
        matrix: FloatArray? = null,
        destination: DeformGrid? = null,
    ): CanvasFrame {
        val canvasW = frame.width.coerceAtLeast(1)
        val canvasH = frame.height.coerceAtLeast(1)
        val layerRight = frame.offsetX + source.width
        val layerBottom = frame.offsetY + source.height
        var left = minOf(0, frame.offsetX, previous?.left ?: 0)
        var top = minOf(0, frame.offsetY, previous?.top ?: 0)
        var right = maxOf(canvasW, layerRight, previous?.let { it.left + it.width } ?: 0)
        var bottom = maxOf(canvasH, layerBottom, previous?.let { it.top + it.height } ?: 0)
        if (matrix != null) {
            // Include the transformed layer and previous overscan, even outside the canvas.
            // Запас ограничен одним холстом в каждую сторону, чтобы масштаб ×100 не съел память.
            val limit = maxOf(canvasW, canvasH)
            val box = transformedBounds(matrix, left, top, right - left, bottom - top)
            left = minOf(left, box.x.coerceAtLeast(-limit))
            top = minOf(top, box.y.coerceAtLeast(-limit))
            right = maxOf(right, (box.x + box.width).coerceAtMost(canvasW + limit))
            bottom = maxOf(bottom, (box.y + box.height).coerceAtMost(canvasH + limit))
        }
        destination?.nodes?.forEach { node ->
            val base = destination.templatePoint(node.col, node.row)
            val x = (base.x + node.dx.coerceIn(-1f, 1f)) * canvasW
            val y = (base.y + node.dy.coerceIn(-1f, 1f)) * canvasH
            left = minOf(left, floor(x).toInt())
            top = minOf(top, floor(y).toInt())
            right = maxOf(right, ceil(x).toInt())
            bottom = maxOf(bottom, ceil(y).toInt())
        }
        return CanvasFrame((right - left).coerceAtLeast(1), (bottom - top).coerceAtLeast(1), left, top)
    }

    /** Рамка образа прямоугольника [x], [y], [width], [height] под матрицей (координаты холста). */
    private fun transformedBounds(matrix: FloatArray, x: Int, y: Int, width: Int, height: Int): java.awt.Rectangle {
        val right = x + width.toFloat()
        val bottom = y + height.toFloat()
        val xs = floatArrayOf(x.toFloat(), right, right, x.toFloat())
        val ys = floatArrayOf(y.toFloat(), y.toFloat(), bottom, bottom)
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (i in 0 until 4) {
            val px = matrix[0] * xs[i] + matrix[2] * ys[i] + matrix[4]
            val py = matrix[1] * xs[i] + matrix[3] * ys[i] + matrix[5]
            if (!px.isFinite() || !py.isFinite()) return java.awt.Rectangle(x, y, width, height)
            if (px < minX) minX = px
            if (px > maxX) maxX = px
            if (py < minY) minY = py
            if (py > maxY) maxY = py
        }
        val l = floor(minX).toInt()
        val t = floor(minY).toInt()
        val r = ceil(maxX).toInt().coerceAtLeast(l + 1)
        val b = ceil(maxY).toInt().coerceAtLeast(t + 1)
        return java.awt.Rectangle(l, t, r - l, b - t)
    }

    /**
     * Буфер в координатах холста: слой на своём месте, поверх — ранее ушедшие за рамку пиксели.
     *
     * Если слой занимает весь холст и возвращать нечего, копии не делается — отдаётся [source]
     * (так запекание обычного слоя остаётся байт-в-байт без премультипликации `drawImage`).
     */
    private fun bufferOf(source: BufferedImage, frame: CanvasFrame, work: CanvasFrame, previous: Overscan?): BufferedImage {
        // Рамка слоя внутри рабочего буфера: слой стоит на своём смещении в холсте, а буфер
        // может начинаться левее/выше нуля холста.
        val layerFrame = CanvasFrame(
            width = work.width,
            height = work.height,
            offsetX = frame.offsetX - work.offsetX,
            offsetY = frame.offsetY - work.offsetY,
        )
        // Возвращать за рамку нечего — это ровно [canvasOf], включая быстрый путь без копии.
        if (previous == null) return canvasOf(source, layerFrame)
        val buffer = BufferedImage(work.width, work.height, BufferedImage.TYPE_INT_ARGB)
        val g = buffer.createGraphics()
        try {
            // Пиксели, ушедшие за рамку в прошлых жестах, лежат под слоем: в самой рамке они
            // обнулены (`Overscan.of`), поэтому порядок на результат не влияет.
            g.drawImage(previous.image(), previous.left - work.offsetX, previous.top - work.offsetY, null)
            if (source.width > 0 && source.height > 0) {
                g.drawImage(source, layerFrame.offsetX, layerFrame.offsetY, null)
            }
        } finally {
            g.dispose()
        }
        return buffer
    }

    /**
     * Слой, положенный в буфер холста по своему смещению.
     *
     * Если слой занимает весь холст, копии не делается — возвращается тот же объект.
     */
    fun canvasOf(source: BufferedImage, frame: CanvasFrame = CanvasFrame.of(source)): BufferedImage {
        if (frame.matchesLayer(source.width, source.height)) return source
        val canvasW = frame.width.coerceAtLeast(1)
        val canvasH = frame.height.coerceAtLeast(1)
        val canvas = BufferedImage(canvasW, canvasH, BufferedImage.TYPE_INT_ARGB)
        val g = canvas.createGraphics()
        try {
            g.drawImage(source, frame.offsetX, frame.offsetY, null)
        } finally {
            g.dispose()
        }
        return canvas
    }

    /** Масштаб маленького буфера: ограничение по ширине холста, не по ширине слоя. */
    private fun scaleFor(frame: CanvasFrame, maxWidth: Int): Float =
        if (maxWidth > 0 && frame.width > maxWidth) maxWidth.toFloat() / frame.width else 1f

    /**
     * Деформация слоя в координатах холста: слой кладётся по смещению, деформируется целиком
     * и обрезается обратно по своей рамке. Размер результата всегда равен размеру слоя —
     * именно его ждёт `replaceLayerChecked` (иначе натив пересоздаёт текстуру).
     */
    fun deformLayerInCanvas(
        source: BufferedImage,
        matrix: FloatArray,
        grid: DeformGrid?,
        frame: CanvasFrame,
        scale: Float,
        keepOverscan: Boolean = false,
        previousOverscan: Overscan? = null,
        previousGrid: DeformGrid? = null,
        nextGrid: DeformGrid? = grid,
    ): DeformResult {
        val safeScale = if (scale.isFinite() && scale > 0f) scale else 1f
        val previous = if (keepOverscan && safeScale == 1f) previousOverscan?.takeUnless { it.isEmpty } else null
        val canvasW = frame.width.coerceAtLeast(1)
        val canvasH = frame.height.coerceAtLeast(1)
        val work = workFrame(source, frame, previous, matrix, if (grid != null) nextGrid else null)
        val base = bufferOf(source, frame, work, previous)
        val deformed = deformInSpace(base, matrix, grid, work, canvasW, canvasH, safeScale, previousGrid, nextGrid)
        // Обратно в слой отдаётся ровно его прямоугольник: `replaceLayerChecked` ждёт размер слоя.
        val srcX = ((frame.offsetX - work.offsetX) * safeScale).roundToInt()
        val srcY = ((frame.offsetY - work.offsetY) * safeScale).roundToInt()
        val outW = (source.width * safeScale).roundToInt().coerceAtLeast(1)
        val outH = (source.height * safeScale).roundToInt().coerceAtLeast(1)
        val out = cropExact(deformed, srcX, srcY, outW, outH)
        if (keepOverscan && safeScale == 1f) {
            // Пиксели вне рамки слоя (в том числе за границей холста) не теряются, а живут
            // в отдельном буфере в координатах холста.
            val found = Overscan.of(deformed, java.awt.Rectangle(srcX, srcY, outW, outH))
            if (!found.isEmpty) {
                return DeformResult(
                    out,
                    found.copy(left = found.left + work.offsetX, top = found.top + work.offsetY),
                )
            }
        }
        return DeformResult(out, Overscan.EMPTY)
    }

    /**
     * Матрица перехода из [previousMatrix] в [nextMatrix]: `next ∘ previous⁻¹`.
     *
     * Обе матрицы — `a b c d e f` в порядке `AffineTransform` (точка умножается слева).
     */
    fun deltaMatrix(previousMatrix: FloatArray, nextMatrix: FloatArray): FloatArray {
        if (previousMatrix.contentEquals(nextMatrix)) return floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
        val inverse = invert(previousMatrix) ?: return nextMatrix
        // next ∘ inverse: композиция двух аффинных преобразований 2×3.
        val a = nextMatrix[0] * inverse[0] + nextMatrix[2] * inverse[1]
        val b = nextMatrix[1] * inverse[0] + nextMatrix[3] * inverse[1]
        val c = nextMatrix[0] * inverse[2] + nextMatrix[2] * inverse[3]
        val d = nextMatrix[1] * inverse[2] + nextMatrix[3] * inverse[3]
        val e = nextMatrix[0] * inverse[4] + nextMatrix[2] * inverse[5] + nextMatrix[4]
        val f = nextMatrix[1] * inverse[4] + nextMatrix[3] * inverse[5] + nextMatrix[5]
        return floatArrayOf(a, b, c, d, e, f)
    }

    /** Разница сеток: узел сдвигается на `next − previous` (шаблон общий — проверяется). */
    fun deltaGrid(previous: DeformGrid?, next: DeformGrid?): DeformGrid? {
        if (next == null) return null
        if (previous == null) return next.takeUnless { it.isIdentity }
        if (previous.cols != next.cols || previous.rows != next.rows) return next
        val nodes = next.nodes.map { node ->
            val before = previous.node(node.col, node.row)
            DeformNode(
                node.col,
                node.row,
                node.dx - (before?.dx ?: 0f),
                node.dy - (before?.dy ?: 0f),
            )
        }
        val delta = DeformGrid(next.cols, next.rows, nodes)
        return if (delta.isIdentity) null else delta
    }

    private fun invert(m: FloatArray): FloatArray? {
        val det = m[0] * m[3] - m[1] * m[2]
        if (abs(det) < 1e-6f) return null
        val a = m[3] / det
        val b = -m[1] / det
        val c = -m[2] / det
        val d = m[0] / det
        val e = -(a * m[4] + c * m[5])
        val f = -(b * m[4] + d * m[5])
        return floatArrayOf(a, b, c, d, e, f)
    }

    /**
     * Живое превью: тот же расчёт, но на уменьшенном буфере (не шире [maxWidth]).
     *
     * Результат растягивается при отрисовке — при движении мыши это неотличимо от полного
     * кадра, зато считается в разы быстрее.
     */
    fun preview(
        source: BufferedImage,
        transform: TransformState,
        grid: DeformGrid?,
        pivot: ImagePoint,
        maxWidth: Int = PREVIEW_MAX_WIDTH,
    ): BufferedImage {
        val scale = if (source.width > maxWidth && maxWidth > 0) maxWidth.toFloat() / source.width else 1f
        val work = CanvasFrame.of(source)
        return deformInSpace(source, transform.matrix(pivot), grid, work, work.width, work.height, scale)
    }

    /**
     * Деформация буфера, который покрывает прямоугольник [work] в координатах холста.
     *
     * Спринт 34: геометрия задаётся **двумя** фактами — где буфер лежит в холсте ([work]) и
     * какого размера сам холст ([canvasWidth]×[canvasHeight]). Раньше размер буфера считался
     * размером холста: как только рабочий буфер расширялся (слой больше холста, пиксели за
     * рамкой слоя), сетка и аффинная матрица растягивались на весь буфер, и картинка после
     * отпускания кнопки резко вырастала — каждый следующий жест усиливал эффект.
     */
    private fun deformInSpace(
        base: BufferedImage,
        matrix: FloatArray,
        grid: DeformGrid?,
        work: CanvasFrame,
        canvasWidth: Int,
        canvasHeight: Int,
        scale: Float,
        previousGrid: DeformGrid? = null,
        nextGrid: DeformGrid? = grid,
    ): BufferedImage {
        val safeScale = if (scale.isFinite() && scale > 0f) scale else 1f
        if (work.width <= 0 || work.height <= 0) return BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)
        val destW = (work.width * safeScale).roundToInt().coerceAtLeast(1)
        val destH = (work.height * safeScale).roundToInt().coerceAtLeast(1)
        val identity = matrix[0] == 1f && matrix[1] == 0f && matrix[2] == 0f && matrix[3] == 1f &&
            matrix[4] == 0f && matrix[5] == 0f
        val gridToApply = grid?.takeIf { !it.isIdentity }
        if (identity && gridToApply == null) return copyOf(base, destW, destH)
        // Обратная выборка сразу из буфера: для превью не нужен полноразмерный буфер холста.
        var pixels = argbFrom(base)
        if (!identity || destW != base.width || destH != base.height) {
            pixels = affine(pixels, base.width, base.height, matrix, destW, destH, work)
        }
        if (gridToApply != null) {
            pixels = warp(pixels, destW, destH, nextGrid ?: gridToApply, canvasWidth, canvasHeight, work, previousGrid)
        }
        return imageOf(pixels, destW, destH)
    }

    /**
     * Аффинный проход: для каждого пикселя результата берём пиксель источника по обратной
     * матрице. Обратный проход, а не прямой сплаттинг — иначе при увеличении появляются дыры.
     *
     * Координаты матрицы — **холст**: индекс буфера переводится в холст через [work].
     */
    private fun affine(
        src: IntArray,
        srcW: Int,
        srcH: Int,
        matrix: FloatArray,
        destW: Int,
        destH: Int,
        work: CanvasFrame,
    ): IntArray {
        val a = matrix[0]; val b = matrix[1]; val c = matrix[2]
        val d = matrix[3]; val e = matrix[4]; val f = matrix[5]
        val det = a * d - b * c
        if (abs(det) < 1e-6f) return IntArray(destW * destH)
        val ia = d / det
        val ib = -b / det
        val ic = -c / det
        val id = a / det
        val ie = -(ia * e + ic * f)
        val iF = -(ib * e + id * f)
        val scaleX = destW.toFloat() / work.width
        val scaleY = destH.toFloat() / work.height
        val srcScaleX = srcW.toFloat() / work.width
        val srcScaleY = srcH.toFloat() / work.height
        val out = IntArray(destW * destH)
        for (y in 0 until destH) {
            val cy = work.offsetY + (y + 0.5f) / scaleY
            var index = y * destW
            for (x in 0 until destW) {
                val cx = work.offsetX + (x + 0.5f) / scaleX
                val sx = ia * cx + ic * cy + ie
                val sy = ib * cx + id * cy + iF
                out[index++] = sample(
                    src,
                    srcW,
                    srcH,
                    (sx - work.offsetX) * srcScaleX - 0.5f,
                    (sy - work.offsetY) * srcScaleY - 0.5f,
                )
            }
        }
        return out
    }

    /**
     * Проход сетки: билинейная ячейка источника превращается в четырёхугольник результата.
     *
     * Для каждого пикселя внутри четырёхугольника берутся барицентрические координаты в одном
     * из двух треугольников и по ним считается точка источника. Обход ограничен bbox ячейки,
     * поэтому каждый пиксель проверяется один-два раза, а не «каждый на каждую ячейку».
     *
     * Узлы сетки нормированы по **холсту** ([canvasWidth]×[canvasHeight]), буфер результата
     * смещён на [work] и может быть масштабирован — индекс = (координата холста − смещение) × масштаб.
     */
    private fun warp(
        src: IntArray,
        destW: Int,
        destH: Int,
        grid: DeformGrid,
        canvasW: Int,
        canvasH: Int,
        work: CanvasFrame,
        previousGrid: DeformGrid?,
    ): IntArray {
        // Baked pixels already occupy the previous triangles. Clear only their footprint,
        // keeping unrelated layer pixels beyond the lattice intact.
        val before = previousGrid?.takeIf { it.cols == grid.cols && it.rows == grid.rows }
        val out = src.copyOf()
        if (before == null || before.isIdentity) {
            val x0 = (-work.offsetX.toDouble() * destW / work.width).roundToInt()
            val x1 = ((canvasW - work.offsetX).toDouble() * destW / work.width).roundToInt()
            val y0 = (-work.offsetY.toDouble() * destH / work.height).roundToInt()
            val y1 = ((canvasH - work.offsetY).toDouble() * destH / work.height).roundToInt()
            for (y in y0 until y1) out.fill(0, y * destW + x0, y * destW + x1)
        } else {
            rasterGrid(src, out, destW, destH, before, canvasW, canvasH, work, null, clear = true)
        }
        rasterGrid(src, out, destW, destH, grid, canvasW, canvasH, work, before, clear = false)
        return out
    }

    private fun rasterGrid(
        src: IntArray, out: IntArray, destW: Int, destH: Int, grid: DeformGrid,
        canvasW: Int, canvasH: Int, work: CanvasFrame, before: DeformGrid?, clear: Boolean,
    ) {
        val scaleX = destW.toFloat() / work.width
        val scaleY = destH.toFloat() / work.height
        val cols = grid.cols
        val rows = grid.rows
        for (row in 0 until rows - 1) {
            for (col in 0 until cols - 1) {
                val n00 = grid.node(col, row)
                val n10 = grid.node(col + 1, row)
                val n11 = grid.node(col + 1, row + 1)
                val n01 = grid.node(col, row + 1)
                val s00 = grid.templatePoint(col, row)
                val s10 = grid.templatePoint(col + 1, row)
                val s11 = grid.templatePoint(col + 1, row + 1)
                val s01 = grid.templatePoint(col, row + 1)
                // Источник: где узел был (пиксели холста).
                val old00 = before?.node(n00.col, n00.row)
                val srcX00 = (s00.x + (old00?.dx ?: 0f)) * canvasW
                val srcY00 = (s00.y + (old00?.dy ?: 0f)) * canvasH
                val old10 = before?.node(n10.col, n10.row)
                val srcX10 = (s10.x + (old10?.dx ?: 0f)) * canvasW
                val srcY10 = (s10.y + (old10?.dy ?: 0f)) * canvasH
                val old11 = before?.node(n11.col, n11.row)
                val srcX11 = (s11.x + (old11?.dx ?: 0f)) * canvasW
                val srcY11 = (s11.y + (old11?.dy ?: 0f)) * canvasH
                val old01 = before?.node(n01.col, n01.row)
                val srcX01 = (s01.x + (old01?.dx ?: 0f)) * canvasW
                val srcY01 = (s01.y + (old01?.dy ?: 0f)) * canvasH
                // Результат: куда он уехал (смещения узлов — в долях холста).
                val dX00 = (s00.x + n00.dx) * canvasW
                val dY00 = (s00.y + n00.dy) * canvasH
                val dX10 = (s10.x + n10.dx) * canvasW
                val dY10 = (s10.y + n10.dy) * canvasH
                val dX11 = (s11.x + n11.dx) * canvasW
                val dY11 = (s11.y + n11.dy) * canvasH
                val dX01 = (s01.x + n01.dx) * canvasW
                val dY01 = (s01.y + n01.dy) * canvasH
                val minX = floor((minOf(dX00, dX10, dX11, dX01) - work.offsetX) * scaleX).toInt().coerceAtLeast(0)
                val maxX = ceil((maxOf(dX00, dX10, dX11, dX01) - work.offsetX) * scaleX).toInt().coerceAtMost(destW - 1)
                val minY = floor((minOf(dY00, dY10, dY11, dY01) - work.offsetY) * scaleY).toInt().coerceAtLeast(0)
                val maxY = ceil((maxOf(dY00, dY10, dY11, dY01) - work.offsetY) * scaleY).toInt().coerceAtMost(destH - 1)
                if (minX > maxX || minY > maxY) continue
                for (y in minY..maxY) {
                    val canvasY = work.offsetY + (y + 0.5f) / scaleY
                    val index = y * destW
                    for (x in minX..maxX) {
                        val canvasX = work.offsetX + (x + 0.5f) / scaleX
                        val source = locateInside(
                            canvasX, canvasY,
                            dX00, dY00, dX10, dY10, dX11, dY11,
                            srcX00, srcY00, srcX10, srcY10, srcX11, srcY11,
                        ) ?: locateInside(
                            canvasX, canvasY,
                            dX00, dY00, dX11, dY11, dX01, dY01,
                            srcX00, srcY00, srcX11, srcY11, srcX01, srcY01,
                        )
                        if (source != null) {
                            if (clear) {
                                out[index + x] = 0
                                continue
                            }
                            // Координата холста → координата буфера источника.
                            val sx = (source.first - work.offsetX) * scaleX - 0.5f
                            val sy = (source.second - work.offsetY) * scaleY - 0.5f
                            out[index + x] = sample(src, destW, destH, sx, sy)
                        }
                    }
                }
            }
        }
    }

    /**
     * Точка результата внутри треугольника → точка источника.
     *
     * Возвращает `null`, если точка вне треугольника. Барицентрические координаты — в пикселях
     * холста, поэтому результат сразу в тех же единицах.
     */
    private fun locateInside(
        px: Float, py: Float,
        x0: Float, y0: Float,
        x1: Float, y1: Float,
        x2: Float, y2: Float,
        sx0: Float, sy0: Float,
        sx1: Float, sy1: Float,
        sx2: Float, sy2: Float,
    ): Pair<Float, Float>? {
        val area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
        if (abs(area) < 1e-6f) return null
        val w0 = ((x1 - px) * (y2 - py) - (x2 - px) * (y1 - py)) / area
        val w1 = ((x2 - px) * (y0 - py) - (x0 - px) * (y2 - py)) / area
        val w2 = 1f - w0 - w1
        val eps = -0.0005f
        if (w0 < eps || w1 < eps || w2 < eps) return null
        val sx = w0 * sx0 + w1 * sx1 + w2 * sx2
        val sy = w0 * sy0 + w1 * sy1 + w2 * sy2
        return sx to sy
    }

    /** Билинейное сэмплирование; вне источника — прозрачно. */
    private fun sample(src: IntArray, width: Int, height: Int, x: Float, y: Float): Int {
        if (width <= 0 || height <= 0) return 0
        if (x < -1f || y < -1f || x > width.toFloat() || y > height.toFloat()) return 0
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val fx = x - x0
        val fy = y - y0
        val p00 = pixelAt(src, width, height, x0, y0)
        val p10 = pixelAt(src, width, height, x0 + 1, y0)
        val p01 = pixelAt(src, width, height, x0, y0 + 1)
        val p11 = pixelAt(src, width, height, x0 + 1, y0 + 1)
        if (p00 == 0 && p10 == 0 && p01 == 0 && p11 == 0) return 0
        val a00 = (p00 ushr 24) and 0xFF
        val a10 = (p10 ushr 24) and 0xFF
        val a01 = (p01 ushr 24) and 0xFF
        val a11 = (p11 ushr 24) and 0xFF
        val alpha = bilinear(a00, a10, a01, a11, fx, fy).roundToInt().coerceIn(0, 255)
        if (alpha <= 0) return 0
        // Цвет взвешивается по альфе: иначе полупрозрачные края темнеют (обычный артефакт
        // наивного билинейного сэмплирования без премультипликации).
        fun channel(shift: Int): Int {
            val c00 = (p00 ushr shift) and 0xFF
            val c10 = (p10 ushr shift) and 0xFF
            val c01 = (p01 ushr shift) and 0xFF
            val c11 = (p11 ushr shift) and 0xFF
            val weighted =
                c00 * a00 * (1 - fx) * (1 - fy) + c10 * a10 * fx * (1 - fy) +
                    c01 * a01 * (1 - fx) * fy + c11 * a11 * fx * fy
            val weight = a00 * (1 - fx) * (1 - fy) + a10 * fx * (1 - fy) + a01 * (1 - fx) * fy + a11 * fx * fy
            return if (weight <= 0f) 0 else (weighted / weight).roundToInt().coerceIn(0, 255)
        }
        val r = channel(16)
        val g = channel(8)
        val b = channel(0)
        return (alpha shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun bilinear(c00: Int, c10: Int, c01: Int, c11: Int, fx: Float, fy: Float): Float =
        c00 * (1 - fx) * (1 - fy) + c10 * fx * (1 - fy) + c01 * (1 - fx) * fy + c11 * fx * fy

    private fun pixelAt(src: IntArray, width: Int, height: Int, x: Int, y: Int): Int {
        if (x < 0 || y < 0 || x >= width || y >= height) return 0
        return src[y * width + x]
    }

    // --- преобразования форматов -------------------------------------------------------------

    /** RGBA-байты слоя (нативный формат) → ARGB-пиксели для растеризации. */
    fun argbFromRgba(rgba: ByteArray, width: Int, height: Int): IntArray {
        val count = (width.toLong() * height).coerceAtMost((rgba.size / 4).toLong()).toInt()
        val out = IntArray(width * height)
        for (i in 0 until count) {
            val o = i * 4
            val r = rgba[o].toInt() and 0xFF
            val g = rgba[o + 1].toInt() and 0xFF
            val b = rgba[o + 2].toInt() and 0xFF
            val a = rgba[o + 3].toInt() and 0xFF
            out[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        return out
    }

    /** ARGB-пиксели → RGBA-байты слоя. */
    fun rgbaFromArgb(pixels: IntArray, width: Int, height: Int): ByteArray {
        val out = ByteArray(width * height * 4)
        val count = minOf(pixels.size, width * height)
        for (i in 0 until count) {
            val p = pixels[i]
            val o = i * 4
            out[o] = ((p ushr 16) and 0xFF).toByte()
            out[o + 1] = ((p ushr 8) and 0xFF).toByte()
            out[o + 2] = (p and 0xFF).toByte()
            out[o + 3] = ((p ushr 24) and 0xFF).toByte()
        }
        return out
    }

    fun imageOf(rgba: ByteArray, width: Int, height: Int): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val target = (image.raster.dataBuffer as DataBufferInt).data
        val pixels = argbFromRgba(rgba, width, height)
        System.arraycopy(pixels, 0, target, 0, minOf(pixels.size, target.size))
        return image
    }

    fun rgbaOf(image: BufferedImage): ByteArray =
        rgbaFromArgb(argbFrom(image), image.width, image.height)

    private fun argbFrom(image: BufferedImage): IntArray {
        val width = image.width
        val height = image.height
        // Все проходы только читают исходник. Для подизображений сохраняем учёт stride и offset.
        val raster = image.raster
        if (image.type == BufferedImage.TYPE_INT_ARGB && raster.parent == null &&
            raster.dataBuffer.offset == 0 && raster.dataBuffer.size == width * height &&
            (raster.sampleModel as? java.awt.image.SinglePixelPackedSampleModel)?.scanlineStride == width
        ) return (raster.dataBuffer as DataBufferInt).data
        val out = IntArray(width * height)
        image.getRGB(0, 0, width, height, out, 0, width)
        return out
    }

    private fun imageOf(pixels: IntArray, width: Int, height: Int): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val target = (image.raster.dataBuffer as DataBufferInt).data
        System.arraycopy(pixels, 0, target, 0, minOf(pixels.size, target.size))
        return image
    }

    /** Точная вырезка прямоугольника: без `drawImage`, чтобы не портить полупрозрачные пиксели. */
    private fun cropExact(source: BufferedImage, x: Int, y: Int, width: Int, height: Int): BufferedImage {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val target = (out.raster.dataBuffer as DataBufferInt).data
        val pixels = argbFrom(source)
        val sw = source.width
        val sh = source.height
        for (row in 0 until h) {
            val sy = y + row
            for (col in 0 until w) {
                val sx = x + col
                target[row * w + col] = if (sx in 0 until sw && sy in 0 until sh) pixels[sy * sw + sx] else 0
            }
        }
        return out
    }

    /**
     * Копия буфера (с масштабом, если он нужен).
     *
     * Спринт 34: при совпадении размера — побайтовая копия через `IntArray`, без `drawImage`:
     * премультипликация и обратное деление округляют полупрозрачные пиксели, и превью перестаёт
     * совпадать с запеканием. Это же делает быстрый путь деформации байт-в-байт.
     */
    private fun copyOf(source: BufferedImage, destW: Int, destH: Int): BufferedImage {
        if (destW == source.width && destH == source.height) {
            val exact = imageOf(argbFrom(source), destW, destH)
            return exact
        }
        val out = BufferedImage(destW, destH, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            g.setRenderingHint(
                java.awt.RenderingHints.KEY_INTERPOLATION,
                java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR,
            )
            g.drawImage(source, 0, 0, destW, destH, null)
        } finally {
            g.dispose()
        }
        return out
    }

    /**
     * Композит двух слоёв (нижний + верхний) с честной альфой.
     *
     * Спринт 31: нужен, чтобы проверить крайние случаи — полупрозрачные края, полностью
     * прозрачный верхний слой и обрезку по границе холста — до подключения GPU-композитора.
     */
    fun compositeOver(base: BufferedImage, top: BufferedImage): BufferedImage {
        val width = base.width
        val height = base.height
        if (width <= 0 || height <= 0) return base
        val out = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val target = (out.raster.dataBuffer as java.awt.image.DataBufferInt).data
        val basePixels = IntArray(width * height)
        base.getRGB(0, 0, width, height, basePixels, 0, width)
        val topPixels = IntArray(maxOf(0, top.width * top.height))
        if (top.width > 0 && top.height > 0) {
            top.getRGB(0, 0, top.width, top.height, topPixels, 0, top.width)
        }
        for (y in 0 until height) {
            for (x in 0 until width) {
                val index = y * width + x
                val s = if (x < top.width && y < top.height) topPixels[y * top.width + x] else 0
                val sa = (s ushr 24) and 0xFF
                if (sa == 0) {
                    target[index] = basePixels[index]
                    continue
                }
                val d = basePixels[index]
                val da = (d ushr 24) and 0xFF
                if (sa == 255) {
                    target[index] = s
                    continue
                }
                val saf = sa / 255f
                val daf = da / 255f
                val outA = saf + daf * (1f - saf)
                if (outA <= 0f) {
                    target[index] = 0
                    continue
                }
                fun channel(shift: Int): Int {
                    val sc = (s ushr shift) and 0xFF
                    val dc = (d ushr shift) and 0xFF
                    val value = (sc * saf + dc * daf * (1f - saf)) / outA
                    return value.roundToInt().coerceIn(0, 255)
                }
                target[index] = ((outA * 255f).roundToInt().coerceIn(0, 255) shl 24) or
                    (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
            }
        }
        return out
    }

    /** Сколько узлов сетки реально сдвинуто — для журнала и тестов. */
    fun movedNodes(grid: DeformGrid): Int = grid.nodes.count { it.dx != 0f || it.dy != 0f }

    /** Максимальное смещение узла в пикселях холста — журнал «насколько ушла сетка». */
    fun maxShiftPx(grid: DeformGrid, canvasWidth: Int, canvasHeight: Int): Float =
        grid.nodes.maxOfOrNull { hypot(it.dx * canvasWidth, it.dy * canvasHeight) } ?: 0f

    /** Ширина буфера живого превью: маленькая настолько, чтобы не блокировать EDT. */
    const val PREVIEW_MAX_WIDTH = 320
}
