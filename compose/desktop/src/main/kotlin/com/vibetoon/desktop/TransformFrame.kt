package com.vibetoon.desktop

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.round
import kotlin.math.sin

/**
 * Рамка трансформации выделения (sprint 27): `Move`, `Scale`, `Rotate`.
 *
 * Математика вынесена из UI целиком. Живое превью и коммит в историю считают **одну и ту же**
 * функцию [TransformPolicy.drag] от исходного состояния и текущей дельты курсора, поэтому
 * «превью показало одно, применилось другое» невозможно, а дрожание мыши не накапливает
 * ошибку: состояние не интегрируется по шагам, а пересчитывается от начала жеста.
 *
 * Пиксельная работа (сдвиг/масштаб/поворот слоя) остаётся за нативным композитором: здесь
 * только параметры, которые уходят в ключ `TRANSFORM` и в команду `Undo`/`Redo`.
 */
internal enum class TransformMode(val label: String) {
    MOVE("Move"),
    SCALE("Scale"),
    ROTATE("Rotate"),
}

/** Ручка рамки: стороны/углы масштабирования, поворот и «тело» для перемещения. */
internal enum class TransformHandle {
    NONE,
    MOVE,
    N,
    NE,
    E,
    SE,
    S,
    SW,
    W,
    NW,
    ROTATE,
    ;

    /** Угловые ручки: для них Shift даёт равномерный масштаб по обеим осям. */
    val isCorner: Boolean get() = this == NE || this == SE || this == SW || this == NW

    /** Есть ли у ручки вертикальная составляющая масштаба. */
    val affectsY: Boolean get() = this == N || this == S || this == NE || this == SE || this == SW || this == NW
}

/** Параметры трансформации. Тождественное состояние — `IDENTITY`. */
internal data class TransformState(
    val translateX: Float = 0f,
    val translateY: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val rotationDeg: Float = 0f,
) {
    val isIdentity: Boolean
        get() = abs(translateX) < 1e-4f && abs(translateY) < 1e-4f &&
            abs(scaleX - 1f) < 1e-4f && abs(scaleY - 1f) < 1e-4f && abs(rotationDeg) < 1e-4f

    /** Матрица 2×3 (a, b, c, d, e, f) вокруг [pivot] — тот же порядок, что у `AffineTransform`. */
    fun matrix(pivot: ImagePoint): FloatArray {
        val radians = Math.toRadians(rotationDeg.toDouble())
        val cosR = cos(radians).toFloat()
        val sinR = sin(radians).toFloat()
        val a = cosR * scaleX
        val b = sinR * scaleX
        val c = -sinR * scaleY
        val d = cosR * scaleY
        // x' = a(x - px) + c(y - py) + px + tx
        val e = pivot.x + translateX - (a * pivot.x + c * pivot.y)
        val f = pivot.y + translateY - (b * pivot.x + d * pivot.y)
        return floatArrayOf(a, b, c, d, e, f)
    }

    fun transform(point: ImagePoint, pivot: ImagePoint): ImagePoint {
        val m = matrix(pivot)
        return ImagePoint(m[0] * point.x + m[2] * point.y + m[4], m[1] * point.x + m[3] * point.y + m[5])
    }

    /**
     * Спринт 33: обратное преобразование «экранная точка холста → точка рамки».
     *
     * Нужно hit-test ручек: оверлей рисует их **после** трансформации (см. `EditOverlayBuilder`),
     * поэтому попадание считается не по исходной рамке, а по её же преобразованной геометрии.
     * Вырожденная матрица на слое (масштаб 0) возвращает `null` — вызывающая сторона берёт
     * точку как есть, чтобы жест не «терялся».
     */
    fun inverseTransform(point: ImagePoint, pivot: ImagePoint): ImagePoint? {
        val m = matrix(pivot)
        val det = m[0] * m[3] - m[1] * m[2]
        if (abs(det) < 1e-6f) return null
        val x = point.x - m[4]
        val y = point.y - m[5]
        return ImagePoint((m[3] * x - m[2] * y) / det, (-m[1] * x + m[0] * y) / det)
    }

    /** Средний масштаб трансформации: во столько раз тянутся ручки на экране. */
    fun scaleFactor(pivot: ImagePoint = ImagePoint(0f, 0f)): Float {
        val m = matrix(pivot)
        return kotlin.math.sqrt(abs(m[0] * m[3] - m[1] * m[2])).coerceAtLeast(1e-3f)
    }

    /** Линейная смесь параметров — для интерполяции между ключами (угол остаётся градусами). */
    fun lerp(other: TransformState, t: Float): TransformState {
        val k = t.coerceIn(0f, 1f)
        return TransformState(
            translateX = translateX + (other.translateX - translateX) * k,
            translateY = translateY + (other.translateY - translateY) * k,
            scaleX = scaleX + (other.scaleX - scaleX) * k,
            scaleY = scaleY + (other.scaleY - scaleY) * k,
            rotationDeg = rotationDeg + (other.rotationDeg - rotationDeg) * k,
        )
    }

    companion object {
        val IDENTITY = TransformState()

        /** Минимальный масштаб: дальше изображение вырождается и ручки «слипаются». */
        const val MIN_SCALE = 0.01f
        const val MAX_SCALE = 100f
    }
}

/** Геометрия ручек: где они и какая из них под курсором. */
internal object TransformHandles {

    /** Сторона квадратной ручки в пикселях экрана (не холста): при зуме ручки не «тают». */
    const val HANDLE_PX = 8f

    /** Расстояние от угла до кольца поворота. */
    const val ROTATE_OFFSET_PX = 18f

    /** Позиции ручек масштаба в координатах рамки. */
    fun positions(bounds: SelectionBounds): Map<TransformHandle, ImagePoint> = mapOf(
        TransformHandle.NW to ImagePoint(bounds.left, bounds.top),
        TransformHandle.N to ImagePoint(bounds.center.x, bounds.top),
        TransformHandle.NE to ImagePoint(bounds.right, bounds.top),
        TransformHandle.E to ImagePoint(bounds.right, bounds.center.y),
        TransformHandle.SE to ImagePoint(bounds.right, bounds.bottom),
        TransformHandle.S to ImagePoint(bounds.center.x, bounds.bottom),
        TransformHandle.SW to ImagePoint(bounds.left, bounds.bottom),
        TransformHandle.W to ImagePoint(bounds.left, bounds.center.y),
        TransformHandle.ROTATE to ImagePoint(bounds.center.x, bounds.top - ROTATE_OFFSET_PX),
    )

    /**
     * Что под курсором.
     *
     * Порядок важен: сначала поворот (он вне рамки и не должен «перебивать» углы), затем углы
     * и стороны, затем тело. [tolerance] в пикселях экрана — её увеличивает вызывающая
     * сторона на HiDPI, чтобы ручки оставались удобными.
     */
    fun at(bounds: SelectionBounds, point: ImagePoint, tolerance: Float = HANDLE_PX): TransformHandle {
        var best = TransformHandle.NONE
        var bestDistance = Float.MAX_VALUE
        for ((handle, center) in positions(bounds)) {
            val distance = maxOf(abs(point.x - center.x), abs(point.y - center.y))
            val limit = if (handle == TransformHandle.ROTATE) tolerance * 1.6f else tolerance
            if (distance <= limit && distance < bestDistance) {
                best = handle
                bestDistance = distance
            }
        }
        if (best != TransformHandle.NONE) return best
        return if (bounds.contains(point)) TransformHandle.MOVE else TransformHandle.NONE
    }
}

/** Пересчёт состояния рамки по жесту — единственный источник правды для превью и коммита. */
internal object TransformPolicy {

    /** Шаг привязки поворота с зажатым Shift. */
    const val SNAP_DEGREES = 15f

    /**
     * Новое состояние после жеста от [start] к [current] (пиксели холста).
     *
     * @param original состояние на начало жеста: превью не копит ошибку по шагам, а всегда
     *   пересчитывается от начала — иначе при дрожании мыши рамка «уплывает»
     * @param bounds рамка выделения на начало жеста
     * @param uniformShift Shift: равномерный масштаб и привязка угла (как в графических пакетах)
     */
    fun drag(
        original: TransformState,
        mode: TransformMode,
        handle: TransformHandle,
        start: ImagePoint,
        current: ImagePoint,
        bounds: SelectionBounds,
        uniformShift: Boolean,
        /** Опорная точка матрицы: та же, вокруг которой рисуется оверлей. */
        pivot: ImagePoint = bounds.center,
    ): TransformState = when (mode) {
        TransformMode.MOVE -> original.copy(
            translateX = original.translateX + (current.x - start.x),
            translateY = original.translateY + (current.y - start.y),
        )

        TransformMode.SCALE -> scale(
            original = original,
            handle = handle,
            deltaX = current.x - start.x,
            deltaY = current.y - start.y,
            bounds = bounds,
            uniform = uniformShift,
            pivot = pivot,
        )

        TransformMode.ROTATE -> rotate(
            original = original,
            pivot = pivot,
            start = start,
            current = current,
            snap = uniformShift,
        )
    }

    /**
     * Точка, которая **не двигается**, когда тянут за [handle].
     *
     * Спринт 34: масштаб за ручку обязан держать противоположный угол/сторону на месте — как в
     * графических пакетах. Без этого «тяну за левый верх» растягивал картинку вокруг центра:
     * ручка уезжала от курсора, и жест выглядел сломанным.
     */
    fun anchorFor(handle: TransformHandle, bounds: SelectionBounds): ImagePoint? = when (handle) {
        TransformHandle.NW -> ImagePoint(bounds.right, bounds.bottom)
        TransformHandle.NE -> ImagePoint(bounds.left, bounds.bottom)
        TransformHandle.SW -> ImagePoint(bounds.right, bounds.top)
        TransformHandle.SE -> ImagePoint(bounds.left, bounds.top)
        TransformHandle.N -> ImagePoint(bounds.center.x, bounds.bottom)
        TransformHandle.S -> ImagePoint(bounds.center.x, bounds.top)
        TransformHandle.W -> ImagePoint(bounds.right, bounds.center.y)
        TransformHandle.E -> ImagePoint(bounds.left, bounds.center.y)
        else -> null
    }

    /**
     * Поворот: угол считается от центра рамки к курсору, поэтому ручка «следует за мышью», а не
     * за горизонталью экрана. Shift привязывает угол к [SNAP_DEGREES].
     */
    fun rotate(
        original: TransformState,
        pivot: ImagePoint,
        start: ImagePoint,
        current: ImagePoint,
        snap: Boolean,
    ): TransformState {
        val delta = normalizeDegrees(angleDegrees(current, pivot) - angleDegrees(start, pivot))
        val raw = original.rotationDeg + delta
        val snapped = if (snap) round(raw / SNAP_DEGREES) * SNAP_DEGREES else raw
        return original.copy(rotationDeg = normalizeDegrees(snapped))
    }

    /** Угол вектора «центр → точка» в градусах: 0° — вправо, 90° — вниз (экранные оси). */
    fun angleDegrees(point: ImagePoint, pivot: ImagePoint): Float =
        Math.toDegrees(kotlin.math.atan2((point.y - pivot.y).toDouble(), (point.x - pivot.x).toDouble())).toFloat()

    private fun scale(
        original: TransformState,
        handle: TransformHandle,
        deltaX: Float,
        deltaY: Float,
        bounds: SelectionBounds,
        uniform: Boolean,
        pivot: ImagePoint,
    ): TransformState {
        if (handle == TransformHandle.NONE || handle == TransformHandle.MOVE) return original
        if (!deltaX.isFinite() || !deltaY.isFinite()) return original
        val width = bounds.width.coerceAtLeast(1f)
        val height = bounds.height.coerceAtLeast(1f)
        // Знак зависит от того, тянем ли ручку вправо/влево и вниз/вверх.
        val horizontal = when (handle) {
            TransformHandle.E, TransformHandle.NE, TransformHandle.SE -> 1f
            TransformHandle.W, TransformHandle.NW, TransformHandle.SW -> -1f
            else -> 0f
        }
        val vertical = when (handle) {
            TransformHandle.S, TransformHandle.SE, TransformHandle.SW -> 1f
            TransformHandle.N, TransformHandle.NE, TransformHandle.NW -> -1f
            else -> 0f
        }
        // Масштаб только положительный: вырождение и «переворот» оси отсекаются здесь, а не
        // в растеризаторе (иначе слой зеркалился на полпути жеста).
        val rawX = if (horizontal == 0f) original.scaleX else original.scaleX + horizontal * deltaX / width
        val rawY = if (vertical == 0f) original.scaleY else original.scaleY + vertical * deltaY / height
        var scaleX = rawX.coerceIn(TransformState.MIN_SCALE, TransformState.MAX_SCALE)
        var scaleY = rawY.coerceIn(TransformState.MIN_SCALE, TransformState.MAX_SCALE)
        if (uniform) {
            // Shift: одинаковый масштаб по обеим осям — ведёт та, которую тянет ручка.
            val driven = when {
                handle.isCorner -> (scaleX + scaleY) * 0.5f
                horizontal != 0f -> scaleX
                else -> scaleY
            }
            val unified = driven.coerceIn(TransformState.MIN_SCALE, TransformState.MAX_SCALE)
            scaleX = unified
            scaleY = unified
        }
        val scaled = original.copy(scaleX = scaleX, scaleY = scaleY)
        // Закреплённая точка: противоположный угол/сторона остаётся на месте, компенсируем сдвигом.
        val anchor = anchorFor(handle, bounds) ?: return scaled
        val moved = scaled.transform(anchor, pivot)
        return scaled.copy(
            translateX = scaled.translateX + (anchor.x - moved.x),
            translateY = scaled.translateY + (anchor.y - moved.y),
        )
    }

    /** Углы живут в (-180, 180]: ключи не «наматывают» тысячи градусов. */
    fun normalizeDegrees(degrees: Float): Float {
        if (!degrees.isFinite()) return 0f
        var value = degrees % 360f
        if (value <= -180f) value += 360f
        if (value > 180f) value -= 360f
        return value
    }

    /** Подпись для статуса/журнала: одна строка, без «умных» сокращений. */
    fun describe(state: TransformState): String {
        val move = "${state.translateX.toInt()},${state.translateY.toInt()}"
        val scale = "${(state.scaleX * 100f).toInt()}%×${(state.scaleY * 100f).toInt()}%"
        return "Move $move · Scale $scale · Rotate ${state.rotationDeg.toInt()}°"
    }
}
