package com.vibetoon.desktop

import kotlin.math.floor

/**
 * Сетка деформации `Mesh`/`Warp` (sprint 27).
 *
 * Модель хранит **смещения** контрольных узлов от их мест в шаблоне, а не абсолютные позиции:
 *  * шаблон всегда покрывает холст целиком, поэтому сетка не «отвязывается» при смене размера
 *    холста или при загрузке старых данных;
 *  * тождественная сетка — это все смещения 0, её легко проверить и не хранить в файле;
 *  * интерполяция между ключами — линейная смесь смещений, без второй математики.
 *
 * `Mesh` и `Warp` отличаются только смыслом: `Mesh` задаёт регулярную сетку (смещения узлов),
 * `Warp` — ту же сетку как свободную деформацию контура. Хранилище и математика общие, а типы
 * ключей остаются разными (`KeyKind.MESH`/`KeyKind.WARP`) — их и различает таймлайн.
 */
internal data class DeformNode(
    val col: Int,
    val row: Int,
    val dx: Float = 0f,
    val dy: Float = 0f,
)

internal data class DeformGrid(
    val cols: Int = DEFAULT_STEPS,
    val rows: Int = DEFAULT_STEPS,
    val nodes: List<DeformNode> = templateNodes(DEFAULT_STEPS, DEFAULT_STEPS),
) {
    init {
        require(cols in 2..MAX_STEPS) { "колонок сетки: 2..$MAX_STEPS" }
        require(rows in 2..MAX_STEPS) { "строк сетки: 2..$MAX_STEPS" }
        require(nodes.size == cols * rows) { "узлов должно быть cols×rows" }
    }

    val isIdentity: Boolean get() = nodes.all { it.dx == 0f && it.dy == 0f }

    fun node(col: Int, row: Int): DeformNode = nodes[row * cols + col]

    /** Узел под курсором (в нормализованных координатах холста) — для перетаскивания. */
    fun nodeNear(u: Float, v: Float, tolerance: Float = 0.05f): DeformNode? =
        nodes.minByOrNull { node ->
            val base = templatePoint(node.col, node.row)
            val x = base.x + node.dx
            val y = base.y + node.dy
            (x - u) * (x - u) + (y - v) * (y - v)
        }?.takeIf { node ->
            val base = templatePoint(node.col, node.row)
            val x = base.x + node.dx
            val y = base.y + node.dy
            kotlin.math.abs(x - u) <= tolerance && kotlin.math.abs(y - v) <= tolerance
        }

    /** Сдвиг узла; координаты — нормализованные (0..1 по холсту). */
    fun withNode(col: Int, row: Int, dx: Float, dy: Float): DeformGrid {
        if (col !in 0 until cols || row !in 0 until rows) return this
        val index = row * cols + col
        val updated = nodes.toMutableList()
        updated[index] = DeformNode(col, row, dx, dy)
        return copy(nodes = updated)
    }

    fun reset(): DeformGrid = copy(nodes = templateNodes(cols, rows))

    /**
     * Куда попадает точка (u, v) после деформации: билинейная интерполяция смещений внутри
     * ячейки. Этого достаточно для превью и предсказуемо для пользователя; сглаживание выше
     * первого порядка меняло бы форму под руками.
     */
    fun warp(u: Float, v: Float): ImagePoint {
        val cellCol = (u * (cols - 1)).coerceIn(0f, (cols - 1).toFloat())
        val cellRow = (v * (rows - 1)).coerceIn(0f, (rows - 1).toFloat())
        val c0 = floor(cellCol).toInt().coerceIn(0, cols - 2)
        val r0 = floor(cellRow).toInt().coerceIn(0, rows - 2)
        val fx = cellCol - c0
        val fy = cellRow - r0
        val a = node(c0, r0)
        val b = node(c0 + 1, r0)
        val c = node(c0, r0 + 1)
        val d = node(c0 + 1, r0 + 1)
        val topDx = a.dx + (b.dx - a.dx) * fx
        val topDy = a.dy + (b.dy - a.dy) * fx
        val bottomDx = c.dx + (d.dx - c.dx) * fx
        val bottomDy = c.dy + (d.dy - c.dy) * fx
        val dx = topDx + (bottomDx - topDx) * fy
        val dy = topDy + (bottomDy - topDy) * fy
        return ImagePoint(u + dx, v + dy)
    }

    /** Смесь двух сеток: интерполяция между ключами `MESH`/`WARP`. */
    fun blend(other: DeformGrid, t: Float): DeformGrid {
        if (other.cols != cols || other.rows != rows) return this // разные шаблоны не смешиваем
        val k = t.coerceIn(0f, 1f)
        if (k <= 0f) return this
        if (k >= 1f) return other
        val blended = nodes.mapIndexed { index, node ->
            val target = other.nodes[index]
            DeformNode(node.col, node.row, node.dx + (target.dx - node.dx) * k, node.dy + (target.dy - node.dy) * k)
        }
        return copy(nodes = blended)
    }

    /** Точка шаблона (0..1) — до деформации. */
    fun templatePoint(col: Int, row: Int): ImagePoint =
        ImagePoint(col.toFloat() / (cols - 1).coerceAtLeast(1), row.toFloat() / (rows - 1).coerceAtLeast(1))

    companion object {
        /** Сторона регулярной сетки по умолчанию: 3×3 — девять узлов, читаемо и достаточно. */
        const val DEFAULT_STEPS = 3
        const val MAX_STEPS = 9

        fun templateNodes(cols: Int, rows: Int): List<DeformNode> = buildList(cols * rows) {
            for (row in 0 until rows) for (col in 0 until cols) add(DeformNode(col, row))
        }

        fun template(cols: Int = DEFAULT_STEPS, rows: Int = DEFAULT_STEPS): DeformGrid =
            DeformGrid(cols, rows, templateNodes(cols, rows))

        /** Сетка из «сырых» смещений (десериализация): размеры валидируются в конструкторе. */
        fun fromDeltas(cols: Int, rows: Int, deltas: FloatArray): DeformGrid {
            require(deltas.size == cols * rows * 2) { "ожидалось cols×rows×2 значений" }
            val nodes = ArrayList<DeformNode>(cols * rows)
            for (row in 0 until rows) {
                for (col in 0 until cols) {
                    val index = (row * cols + col) * 2
                    nodes.add(DeformNode(col, row, deltas[index], deltas[index + 1]))
                }
            }
            return DeformGrid(cols, rows, nodes)
        }
    }
}

/**
 * Правка сетки (для истории и привязки к ключам).
 *
 * `Undo`/`Redo` работают с **байтами** состояния: одинаковая правка обязана давать одинаковые
 * байты, иначе «отменил — вернулось не то». Поэтому здесь нет ни Float-сравнений с допуском,
 * ни округлений: байты сравниваются точно.
 */
internal data class DeformEdit(
    val frame: Int,
    val kind: KeyKind,
    val before: DeformGrid,
    val after: DeformGrid,
) {
    init {
        require(kind == KeyKind.MESH || kind == KeyKind.WARP) { "правка сетки только для MESH/WARP" }
    }
}
