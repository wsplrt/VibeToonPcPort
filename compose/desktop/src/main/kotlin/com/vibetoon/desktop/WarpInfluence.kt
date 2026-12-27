package com.vibetoon.desktop

import kotlin.math.hypot
import kotlin.math.max

/**
 * Спринт 29, блок 2: локальная деформация узлов с радиусом влияния (`Warp`).
 *
 * Формула спада взята из мобильного VibeToon — `app/src/main/java/com/vibetoon/domain/raster/
 * DeformBrush.kt` (0.8.2): «спад — по d²/r² (без hypot)». То есть внутри круга кисти вес
 *
 *     w(d) = 1 − d² / r²      (0 на границе радиуса, 1 в центре)
 *
 * В мобильном это поле смещений по пикселям; в порте та же формула применяется к **узлам сетки**
 * `Mesh`/`Warp` (узел — это точка сцены, а не пиксель), поэтому:
 *
 *  * расстояния считаются в пикселях холста (круг влияния круглый и при неквадратном холсте),
 *  * смещение узла прибавляется к его собственному смещению, уже умноженным на вес,
 *  * результат ограничен [MAX_SHIFT] (канон `DeformBrush.MAX_SHIFT`), чтобы узел не улетал
 *    за холст от одного рывка мыши.
 *
 * Математика сетки не дублируется: результат — обычный [DeformGrid], который уходит в тот же
 * `EditPipeline.commitNode`-путь и в те же ключи `WARP`, что и раньше.
 */
internal object WarpInfluence {

    /** Максимальный сдвиг узла в пикселях холста (канон `DeformBrush.MAX_SHIFT`). */
    const val MAX_SHIFT = 1000f

    /** Минимальный радиус влияния в пикселях: меньше — жест не попадает ни в один узел. */
    const val MIN_RADIUS_PX = 2f

    /** Радиус влияния по умолчанию — четверть короткой стороны холста. */
    fun defaultRadiusPx(canvasWidth: Float, canvasHeight: Float): Float =
        max(MIN_RADIUS_PX, minOf(canvasWidth, canvasHeight) * 0.25f)

    /**
     * Вес узла на расстоянии [distancePx] от центра кисти.
     *
     * Канон `DeformBrush`: `w = 1 − d²/r²`, при `d ≥ r` — 0 (за радиусом ничего не двигается).
     * Сравнение с радиусом идёт по квадратам расстояний, чтобы не считать `hypot` на узел.
     */
    fun weight(distancePx: Float, radiusPx: Float): Float {
        val radius = if (radiusPx.isFinite() && radiusPx > 0f) radiusPx else MIN_RADIUS_PX
        if (!distancePx.isFinite() || distancePx < 0f) return 0f
        val d2 = distancePx * distancePx
        val r2 = radius * radius
        if (d2 >= r2) return 0f
        return (1f - d2 / r2).coerceIn(0f, 1f)
    }

    /**
     * Сдвиг узла, умноженный на вес, с ограничением [MAX_SHIFT].
     *
     * @param dxPx сдвиг курсора по X в пикселях холста
     * @param dyPx сдвиг курсора по Y в пикселях холста
     */
    fun shift(distancePx: Float, radiusPx: Float, dxPx: Float, dyPx: Float, strength: Float = 1f): Pair<Float, Float> {
        val w = weight(distancePx, radiusPx) * strength.coerceIn(0f, 1f)
        if (w <= 0f) return 0f to 0f
        val dx = (dxPx * w).coerceIn(-MAX_SHIFT, MAX_SHIFT)
        val dy = (dyPx * w).coerceIn(-MAX_SHIFT, MAX_SHIFT)
        return dx to dy
    }

    /**
     * Применить локальную деформацию к сетке: узлы в радиусе получают долю сдвига курсора.
     *
     * Координаты — пиксели холста; в модели сетки смещения хранятся в долях холста, поэтому
     * результат переводится обратно делением на размер холста.
     */
    fun apply(
        grid: DeformGrid,
        canvasWidth: Float,
        canvasHeight: Float,
        centerXPx: Float,
        centerYPx: Float,
        radiusPx: Float,
        dragXPx: Float,
        dragYPx: Float,
        strength: Float = 1f,
    ): DeformGrid {
        val w = if (canvasWidth.isFinite() && canvasWidth > 0f) canvasWidth else 1f
        val h = if (canvasHeight.isFinite() && canvasHeight > 0f) canvasHeight else 1f
        val radius = if (radiusPx.isFinite() && radiusPx > 0f) radiusPx else MIN_RADIUS_PX
        var changed = false
        val nodes = ArrayList<DeformNode>(grid.nodes.size)
        for (node in grid.nodes) {
            val base = grid.templatePoint(node.col, node.row)
            val nodeXPx = (base.x + node.dx) * w
            val nodeYPx = (base.y + node.dy) * h
            val distance = hypot(nodeXPx - centerXPx, nodeYPx - centerYPx)
            val (sx, sy) = shift(distance, radius, dragXPx, dragYPx, strength)
            if (sx == 0f && sy == 0f) {
                nodes += node
                continue
            }
            changed = true
            val dx = (node.dx + sx / w).coerceIn(-MAX_SHIFT / w, MAX_SHIFT / w)
            val dy = (node.dy + sy / h).coerceIn(-MAX_SHIFT / h, MAX_SHIFT / h)
            nodes += DeformNode(node.col, node.row, dx, dy)
        }
        return if (changed) DeformGrid(grid.cols, grid.rows, nodes) else grid
    }

    /** Узлы, на которые жест реально подействует — для статуса инструмента и тестов. */
    fun affected(
        grid: DeformGrid,
        canvasWidth: Float,
        canvasHeight: Float,
        centerXPx: Float,
        centerYPx: Float,
        radiusPx: Float,
    ): List<DeformNode> {
        val w = if (canvasWidth.isFinite() && canvasWidth > 0f) canvasWidth else 1f
        val h = if (canvasHeight.isFinite() && canvasHeight > 0f) canvasHeight else 1f
        return grid.nodes.filter { node ->
            val base = grid.templatePoint(node.col, node.row)
            val distance = hypot((base.x + node.dx) * w - centerXPx, (base.y + node.dy) * h - centerYPx)
            weight(distance, radiusPx) > 0f
        }
    }

    /** Поворот сетки целиком (локальная деформация «Вихрь» из канона), угол — радианы. */
    fun twist(
        grid: DeformGrid,
        canvasWidth: Float,
        canvasHeight: Float,
        centerXPx: Float,
        centerYPx: Float,
        radiusPx: Float,
        angleRad: Float,
        strength: Float = 1f,
    ): DeformGrid {
        if (angleRad == 0f) return grid
        val w = if (canvasWidth.isFinite() && canvasWidth > 0f) canvasWidth else 1f
        val h = if (canvasHeight.isFinite() && canvasHeight > 0f) canvasHeight else 1f
        var changed = false
        val nodes = ArrayList<DeformNode>(grid.nodes.size)
        for (node in grid.nodes) {
            val base = grid.templatePoint(node.col, node.row)
            val x = (base.x + node.dx) * w
            val y = (base.y + node.dy) * h
            val distance = hypot(x - centerXPx, y - centerYPx)
            val weight = weight(distance, radiusPx) * strength.coerceIn(0f, 1f)
            if (weight <= 0f) {
                nodes += node
                continue
            }
            val a = angleRad * weight
            val cosA = kotlin.math.cos(a)
            val sinA = kotlin.math.sin(a)
            val relX = x - centerXPx
            val relY = y - centerYPx
            val nx = centerXPx + relX * cosA - relY * sinA
            val ny = centerYPx + relX * sinA + relY * cosA
            changed = true
            nodes += DeformNode(node.col, node.row, (nx / w) - base.x, (ny / h) - base.y)
        }
        return if (changed) DeformGrid(grid.cols, grid.rows, nodes) else grid
    }
}
