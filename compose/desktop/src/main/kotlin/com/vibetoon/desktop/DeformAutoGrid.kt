package com.vibetoon.desktop

/**
 * Авто-сетка `Mesh`/`Warp` — порт мобильного VibeToon (спринт 34).
 *
 * Источник (github.com/hochykvasik/VibeToon_app): `app/src/main/java/com/vibetoon/domain/anim/
 * MeshMath.kt` — константы `MAX_VERTS`/`ALPHA_CELL_MIN`, функции `gridSize` и `fromAlpha`, и
 * `docs/architecture/DEFORMERS_ARCHITECTURE.md` — там зафиксировано, что `Warp` — это 4×4
 * контрольных точки (3×3 ячейки), а у авто-сетки есть пресеты `Standard`/`High` по плотности.
 *
 * Отличие от канона продиктовано нашей моделью: `DeformGrid` — **регулярная** сетка `cols × rows`
 * узлов без треугольников и Cut, поэтому из мобильной `fromAlpha` берётся не выбор отдельных
 * ячеек, а плотность и привязка к содержимому:
 *
 *  * число ячеек по длинной стороне считается каноническим [gridSize] (шаг + предел вершин);
 *  * `Warp` получает ровно канонную решётку [WARP_LATTICE_STEPS]×[WARP_LATTICE_STEPS] — 16
 *    контрольных точек мобильного `Warp` (та же константа, что у инструмента в [EditToolRack]);
 *  * `Mesh` получает плотность `Standard` (4 ячейки по длинной стороне), уменьшенную
 *    пропорционально доле непрозрачного содержимого: мелкая деталь на большом холсте не
 *    требует густой сетки, полноэкранная картинка — требует;
 *  * полностью прозрачный слой даёт `null` — вызывающая сторона остаётся на шаблоне.
 *
 * fitted() stores the layer rectangle in canvas-normalized node offsets.
 * The same nodes are used for hit testing, overlay and source sampling.
 */
internal object DeformAutoGrid {

    /** Канон `MeshMath.MAX_VERTS`: предел числа вершин сетки. */
    const val MAX_VERTS = 1024

    /** Канон `MeshMath.ALPHA_CELL_MIN`: пиксель считается содержимым, если альфа больше. */
    const val ALPHA_CELL_MIN = 2

    /** Пресет `Standard` мобильного авто-генератора: 4 ячейки по длинной стороне. */
    const val MESH_DENSITY = 4

    /**
     * Канонический расчёт числа **ячеек** сетки: около [density] по длинной стороне,
     * вершин не больше [MAX_VERTS]. Порт `MeshMath.gridSize` один в один.
     */
    fun gridSize(width: Int, height: Int, density: Int): Pair<Int, Int> {
        val ww = width.coerceAtLeast(1).toFloat()
        val hh = height.coerceAtLeast(1).toFloat()
        var n = density.coerceAtLeast(1)
        while (true) {
            val step = maxOf(ww, hh) / n
            val cols = Math.round(ww / step).coerceAtLeast(1)
            val rows = Math.round(hh / step).coerceAtLeast(1)
            if ((cols + 1) * (rows + 1) <= MAX_VERTS || n == 1) return cols to rows
            n--
        }
    }

    /** Рамка непрозрачного содержимого слоя (в пикселях слоя); `null` — слой пуст. */
    fun alphaBounds(width: Int, height: Int, rgba: ByteArray): java.awt.Rectangle? {
        if (width <= 0 || height <= 0) return null
        if (rgba.size < width.toLong() * height * 4L) return null
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var maxX = -1
        var maxY = -1
        var y = 0
        while (y < height) {
            var x = 0
            val row = y * width
            while (x < width) {
                val alpha = rgba[(row + x) * 4 + 3].toInt() and 0xFF
                if (alpha > ALPHA_CELL_MIN) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
                x++
            }
            y++
        }
        if (maxX < minX || maxY < minY) return null
        return java.awt.Rectangle(minX, minY, maxX - minX + 1, maxY - minY + 1)
    }

    /**
     * Сетка для слоя [width]×[height] по его пикселям ([rgba] — формат натива, 4 байта на пиксель).
     *
     * `null` — слой пуст (сетку задаёт шаблон) или размеры невалидны.
     */
    fun fromAlpha(width: Int, height: Int, rgba: ByteArray, kind: KeyKind): DeformGrid? {
        val content = alphaBounds(width, height, rgba) ?: return null
        return template(width, height, content, kind)
    }

    fun fitted(frame: LayerDeform.CanvasFrame, content: java.awt.Rectangle, kind: KeyKind): DeformGrid {
        val grid = template(frame.width, frame.height, content, kind)
        return grid.copy(nodes = grid.nodes.map { node ->
            val base = grid.templatePoint(node.col, node.row)
            node.copy(
                dx = (frame.offsetX + content.x + base.x * content.width) / frame.width - base.x,
                dy = (frame.offsetY + content.y + base.y * content.height) / frame.height - base.y,
            )
        })
    }

    private fun template(width: Int, height: Int, content: java.awt.Rectangle, kind: KeyKind): DeformGrid {
        if (kind == KeyKind.WARP) {
            // Канон: у Warp всегда 4×4 контрольных точки — они и есть узлы нашей сетки.
            return DeformGrid.template(WARP_LATTICE_STEPS, WARP_LATTICE_STEPS)
        }
        val share = maxOf(
            content.width.toFloat() / width.coerceAtLeast(1),
            content.height.toFloat() / height.coerceAtLeast(1),
        ).coerceIn(0.05f, 1f)
        val density = Math.round(MESH_DENSITY * share)
            .coerceIn(1, DeformGrid.MAX_STEPS - 1)
        val (cellsX, cellsY) = gridSize(content.width, content.height, density)
        val cols = (cellsX + 1).coerceIn(2, DeformGrid.MAX_STEPS)
        val rows = (cellsY + 1).coerceIn(2, DeformGrid.MAX_STEPS)
        return DeformGrid.template(cols, rows)
    }

    /** Подпись для журнала: размер сетки и причина выбора. */
    fun describe(grid: DeformGrid): String = "${grid.cols}×${grid.rows} узлов"
}
