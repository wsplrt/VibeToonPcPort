package com.vibetoon.desktop

import kotlin.math.abs
import kotlin.math.max

/** Пресеты кривой интерполяции (как cubic-bezier в CSS). */
internal enum class CurvePreset(val label: String) {
    LINEAR("Linear"),
    EASE_IN("Ease In"),
    EASE_OUT("Ease Out"),
    EASE_IN_OUT("Ease In-Out"),
    CUSTOM("Custom"),
}

/** Режим зацикливания кривой (Loop Curve). */
internal enum class CurveLoop(val label: String) {
    NONE("Once"),
    REPEAT("Loop"),
    PING_PONG("Ping-Pong"),
    OFFSET("Offset"),
}

/**
 * Ключевой кадр кривой: значение свойства на кадре [frame] и касательные сегмента справа
 * ([outTangent]) и слева ([inTangent]) для пользовательских кривых (0..1 по обеим осям).
 */
internal data class CurveKey(
    val frame: Int,
    val value: Float,
    val outTangent: Float = 0f,
    val inTangent: Float = 0f,
)

/**
 * Кривая интерполяции свойства: ключевые кадры, пресет формы сегмента и режим зацикливания.
 * [loopPeriod] > 0 задаёт длину цикла в кадрах, иначе цикл равен расстоянию между крайними
 * ключами; [loopOffset] — сдвиг значения за каждый цикл для режима [CurveLoop.OFFSET].
 */
internal data class AnimationCurve(
    val keys: List<CurveKey> = emptyList(),
    val preset: CurvePreset = CurvePreset.EASE_IN_OUT,
    val loop: CurveLoop = CurveLoop.NONE,
    val loopPeriod: Int = 0,
    val loopOffset: Float = 0f,
) {
    val sortedKeys: List<CurveKey> get() = keys.sortedBy { it.frame }
    val isLooping: Boolean get() = loop != CurveLoop.NONE && sortedKeys.size >= 2

    val valueRange: ClosedFloatingPointRange<Float>
        get() {
            val list = keys
            if (list.isEmpty()) return 0f..1f
            var low = list.first().value
            var high = low
            for (key in list) {
                if (key.value < low) low = key.value
                if (key.value > high) high = key.value
            }
            return low..high
        }

    val frameRange: IntRange
        get() {
            val list = sortedKeys
            if (list.isEmpty()) return 0..0
            return list.first().frame..list.last().frame
        }
}

/** Математика кривых: Безье, сэмплирование по кадрам и правка ключей. */
internal object CurveMath {
    /** Контрольные точки пресета в единичном квадрате (как cubic-bezier в CSS). */
    fun controlPoints(preset: CurvePreset): FloatArray = when (preset) {
        CurvePreset.LINEAR -> floatArrayOf(0f, 0f, 1f, 1f)
        CurvePreset.EASE_IN -> floatArrayOf(0.42f, 0f, 1f, 1f)
        CurvePreset.EASE_OUT -> floatArrayOf(0f, 0f, 0.58f, 1f)
        CurvePreset.EASE_IN_OUT -> floatArrayOf(0.42f, 0f, 0.58f, 1f)
        CurvePreset.CUSTOM -> floatArrayOf(0.42f, 0f, 0.58f, 1f)
    }

    private fun bezier(a: Float, b: Float, c: Float, t: Float): Float {
        val u = 1f - t
        return u * u * u * 0f + 3f * u * u * t * a + 3f * u * t * t * b + t * t * t * c
    }

    /** y по x для кривой, заданной контрольными точками (x1,y1,x2,y2), x в 0..1. */
    fun bezierEase(x: Float, p1x: Float, p1y: Float, p2x: Float, p2y: Float): Float {
        val target = x.coerceIn(0f, 1f)
        if (target <= 0f) return 0f
        if (target >= 1f) return 1f
        // Монотонная по x кривая: бисекция по параметру t, 24 итераций хватает до 1e-7.
        var low = 0f
        var high = 1f
        var t = target
        repeat(24) {
            val current = bezier(p1x, p2x, 1f, t)
            if (current < target) low = t else high = t
            t = (low + high) * 0.5f
        }
        return bezier(p1y, p2y, 1f, t)
    }

    /** Значение кривой между двумя ключами: ease по пресету или по касательным ключей. */
    fun segmentEase(curve: AnimationCurve, from: CurveKey, to: CurveKey, t: Float): Float {
        val p = controlPoints(curve.preset)
        val clampT = t.coerceIn(0f, 1f)
        return when (curve.preset) {
            CurvePreset.LINEAR -> clampT
            CurvePreset.EASE_IN, CurvePreset.EASE_OUT, CurvePreset.EASE_IN_OUT ->
                bezierEase(clampT, p[0], p[1], p[2], p[3])
            // Касательные ключей — вертикальные ручки Безье: outTangent тянет кривую вверх
            // сразу после ключа, inTangent — подводит её к следующему ключу.
            CurvePreset.CUSTOM -> bezierEase(
                clampT,
                0.42f,
                from.outTangent.coerceIn(0f, 1f),
                0.58f,
                1f - to.inTangent.coerceIn(0f, 1f),
            )
        }
    }

    /** Кадр внутри цикла и «зеркальность» для пинг-понга. */
    fun loopedFrame(curve: AnimationCurve, frame: Int): Pair<Int, Boolean> {
        val keys = curve.sortedKeys
        if (keys.size < 2 || !curve.isLooping) return frame to false
        val first = keys.first().frame
        val last = keys.last().frame
        val span = if (curve.loopPeriod > 0) curve.loopPeriod else (last - first).coerceAtLeast(1)
        if (frame < first) {
            val steps = ((first - frame) + span - 1) / span
            val shifted = frame + steps * span
            return if (curve.loop == CurveLoop.PING_PONG) {
                val mirror = (first - (shifted - first)).coerceAtLeast(first)
                mirror to true
            } else shifted to false
        }
        val local = (frame - first) % span
        return when (curve.loop) {
            CurveLoop.PING_PONG -> {
                val cycle = (frame - first) / span
                if (cycle % 2 == 0) first + local to false else last - local to true
            }
            else -> first + local to false
        }
    }

    /**
     * Значение кривой на кадре. Вне ключей возвращается крайнее значение (Once) либо
     * продолжение цикла (Loop/Ping-Pong/Offset).
     */
    fun sample(curve: AnimationCurve, frame: Int): Float {
        val keys = curve.sortedKeys
        if (keys.isEmpty()) return 1f
        if (keys.size == 1) return keys.first().value

        var target = frame
        var cycles = 0
        if (curve.isLooping) {
            val span = if (curve.loopPeriod > 0) {
                curve.loopPeriod
            } else {
                (keys.last().frame - keys.first().frame).coerceAtLeast(1)
            }
            // loopedFrame уже отражает кадр для пинг-понга: повторно зеркалить сегмент нельзя.
            target = loopedFrame(curve, frame).first
            cycles = if (frame >= keys.first().frame) (frame - keys.first().frame) / span else 0
        }
        target = target.coerceIn(keys.first().frame, keys.last().frame)

        val index = keys.indexOfLast { it.frame <= target }
        val from: CurveKey
        val to: CurveKey
        var t: Float
        if (index < 0) {
            from = keys.first()
            to = keys.first()
            t = 0f
        } else if (index >= keys.lastIndex) {
            from = keys.last()
            to = keys.last()
            t = 1f
        } else {
            from = keys[index]
            to = keys[index + 1]
            t = if (to.frame == from.frame) 0f else (target - from.frame).toFloat() / (to.frame - from.frame).toFloat()
        }
        val value = from.value + (to.value - from.value) * segmentEase(curve, from, to, t)
        if (curve.loop == CurveLoop.OFFSET && cycles > 0) return value + curve.loopOffset * cycles
        return value
    }

    /** Ключ, ближайший к кадру [frame] (для перетаскивания в редакторе). */
    fun nearestKey(curve: AnimationCurve, frame: Int): CurveKey? =
        curve.keys.minByOrNull { abs(it.frame - frame) }

    /** Кривая с добавленным/заменённым ключом на кадре [frame]; ключи с тем же кадром заменяются. */
    fun withKey(curve: AnimationCurve, key: CurveKey): AnimationCurve =
        curve.copy(keys = (curve.keys.filterNot { it.frame == key.frame } + key).sortedBy { it.frame })

    /** Кривая без ключа на кадре [frame] (последний ключ удалить нельзя). */
    fun withoutKey(curve: AnimationCurve, frame: Int): AnimationCurve {
        val remaining = curve.keys.filterNot { it.frame == frame }
        if (remaining.size == curve.keys.size) return curve
        if (remaining.isEmpty()) return curve
        return curve.copy(keys = remaining)
    }

    /** Единая кривая «непрозрачность слоя от 0 до 1» с двумя ключами по умолчанию. */
    fun defaultCurve(firstFrame: Int, lastFrame: Int, value: Float = 1f): AnimationCurve {
        val end = max(lastFrame, firstFrame + 1)
        return AnimationCurve(
            keys = listOf(CurveKey(firstFrame, value), CurveKey(end, value)),
            preset = CurvePreset.EASE_IN_OUT,
        )
    }
}
