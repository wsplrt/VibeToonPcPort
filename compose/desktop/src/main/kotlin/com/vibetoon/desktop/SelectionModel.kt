package com.vibetoon.desktop

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Выделение на холсте (sprint 27): прямоугольник и лассо.
 *
 * Слой намеренно «чистый»: ни Compose, ни нативного рендерера. Он считает геометрию, которую
 * показывают и рамка трансформации, и превью, и будущий нативный оверлей — одна математика на
 * всех, поэтому «выделил одно, трансформировал другое» невозможно по построению.
 *
 * Координаты — пиксели холста (не экрана): зум и панорама применяются снаружи, до входа сюда,
 * иначе при смене зума выделение «уезжало» бы относительно рисунка.
 */
internal data class ImagePoint(val x: Float, val y: Float)

/** Как выделяли: рамкой или обводкой (лассо). */
internal enum class SelectionShape { RECTANGLE, LASSO }

/** Прямоугольник выделения в пикселях холста. */
internal data class SelectionBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val center: ImagePoint get() = ImagePoint((left + right) * 0.5f, (top + bottom) * 0.5f)

    /** Выделение меньше пикселя — это клик, а не выделение. */
    val isEmpty: Boolean get() = width < 1f || height < 1f

    fun contains(point: ImagePoint): Boolean =
        point.x >= left && point.x <= right && point.y >= top && point.y <= bottom

    /** Рамка трансформации всегда выровнена по осям: так её ручки остаются прямоугольными. */
    fun shrunk(padding: Float): SelectionBounds = SelectionBounds(
        left + padding,
        top + padding,
        right - padding,
        bottom - padding,
    )

    companion object {
        fun of(shape: SelectionShape, points: List<ImagePoint>): SelectionBounds? {
            if (points.isEmpty()) return null
            if (shape == SelectionShape.RECTANGLE) {
                val a = points.first()
                val b = points.last()
                return SelectionBounds(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))
            }
            var left = Float.MAX_VALUE
            var top = Float.MAX_VALUE
            var right = -Float.MAX_VALUE
            var bottom = -Float.MAX_VALUE
            for (point in points) {
                left = min(left, point.x)
                top = min(top, point.y)
                right = max(right, point.x)
                bottom = max(bottom, point.y)
            }
            return SelectionBounds(left, top, right, bottom)
        }
    }
}

/**
 * Готовое выделение.
 *
 * @param points контур: у прямоугольника это две противоположные вершины, у лассо — весь путь
 */
internal data class Selection(
    val shape: SelectionShape,
    val points: List<ImagePoint>,
) {
    val bounds: SelectionBounds? get() = SelectionBounds.of(shape, points)

    /** Выделение «работает», если его можно трансформировать: контур не вырожден. */
    val isActive: Boolean
        get() {
            val box = bounds ?: return false
            if (box.isEmpty) return false
            return shape == SelectionShape.RECTANGLE || points.size >= 3
        }

    /** Попадание точки: для лассо — правило чётности луча, для рамки — прямоугольник. */
    fun contains(point: ImagePoint): Boolean {
        val box = bounds ?: return false
        if (shape == SelectionShape.RECTANGLE) return box.contains(point)
        if (!box.contains(point)) return false // быстрый отсев, дальше — только внутри рамки
        var inside = false
        var j = points.size - 1
        for (i in points.indices) {
            val a = points[i]
            val b = points[j]
            val crosses = (a.y > point.y) != (b.y > point.y)
            if (crosses) {
                val x = (b.x - a.x) * (point.y - a.y) / ((b.y - a.y).takeIf { abs(it) > 1e-6f } ?: 1e-6f) + a.x
                if (point.x < x) inside = !inside
            }
            j = i
        }
        return inside
    }

    companion object {
        /** Пустое выделение: с него начинается любой инструмент и к нему возвращает сброс. */
        val NONE: Selection = Selection(SelectionShape.RECTANGLE, emptyList())
    }
}

/**
 * Черновик во время протяжки — то, что рисуется как «живое превью».
 *
 * Для рамки хранится начало и текущая точка, для лассо — весь путь: так превью совпадает с
 * тем, что попадёт в [commit], и промежуточные кадры не «прыгают».
 */
internal data class SelectionDraft(
    val shape: SelectionShape,
    val origin: ImagePoint,
    val path: List<ImagePoint> = listOf(origin),
) {
    /** Продлевает протяжку. У лассо путь растёт, у рамки просто двигается вторая вершина. */
    fun extend(point: ImagePoint): SelectionDraft = when (shape) {
        SelectionShape.RECTANGLE -> copy(path = listOf(origin, point))
        SelectionShape.LASSO -> copy(path = path + point)
    }

    /** То, что видно на экране прямо сейчас (без коммита в историю). */
    val preview: Selection get() = Selection(shape, path)

    /**
     * Коммит протяжки. Слишком короткое движение — это клик, а не выделение: возвращаем `null`,
     * чтобы вызывающая сторона не создавала пустую рамку трансформации.
     */
    fun commit(minDragPx: Float = 2f): Selection? {
        val selection = preview
        val box = selection.bounds ?: return null
        val moved = box.width >= minDragPx && box.height >= minDragPx
        if (!moved) return null
        return selection.takeIf { it.isActive }
    }
}

/** Правила сброса и уточнения выделения. */
internal object SelectionPolicy {

    /**
     * Клик по холсту.
     *
     * * внутри выделения — оставляем (чтобы можно было начать трансформацию);
     * * вне и без Shift — **сбрасываем** выделение (то самое «прозрачное» снятие: ничего не
     *   остаётся ни в модели, ни в рамке, ни в статусе);
     * * вне и с Shift — оставляем (Shift готовит добавление к выделению).
     */
    fun afterClick(current: Selection, point: ImagePoint, additive: Boolean): Selection {
        if (!current.isActive) return Selection.NONE
        if (additive && !current.contains(point)) return current
        return if (current.contains(point)) current else Selection.NONE
    }

    /** Выделение всей области холста — стандартный «Ctrl+A» (рамка по размеру холста). */
    fun wholeCanvas(width: Int, height: Int): Selection = Selection(
        SelectionShape.RECTANGLE,
        listOf(ImagePoint(0f, 0f), ImagePoint(width.toFloat(), height.toFloat())),
    )

    /** Сброс по Esc / смене инструмента: рамка исчезает вместе с ручками. */
    fun cleared(): Selection = Selection.NONE

    /** Простая длинная операция: сохранить точки в компактном виде (для журнала и тестов). */
    fun describe(selection: Selection): String {
        val box = selection.bounds ?: return "нет выделения"
        val shape = if (selection.shape == SelectionShape.RECTANGLE) "рамка" else "лассо"
        return "$shape ${box.width.toInt()}×${box.height.toInt()} @ ${box.left.toInt()},${box.top.toInt()}"
    }
}
