package com.vibetoon.desktop

import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.min

/**
 * Интерполяция сэмплов между событиями пера.
 *
 * Эталон — `StudioToolBox.kt` в Android-приложении `VibeToon_app`: студия предлагает три режима.
 * События мыши приходят редко (60–120 Гц), стилус — 240–1000 Гц, поэтому между соседними точками
 * достраивается дуга квадратичного B-сплайна: она проходит через середины отрезков и скругляет
 * углы, не выходя за пределы входа (кривая лежит в выпуклой оболочке точек).
 */
internal enum class StrokeInterpolation(val label: String) {
    /** Без достройки: нативная пачка штампов сама шагает по прямой между сэмплами. */
    OFF("Off"),

    /** Мягкое скругление: одна квадратичная цепочка, шаг ~1.5 px. */
    SOFT("Soft"),

    /** Сильное скругление: две цепочки подряд (двойное B-сглаживание), шаг ~0.75 px. */
    STRONG("Strong"),
}

/**
 * Сужение мазка на входе и выходе (Taper).
 *
 * Длина — в пикселях слоя, сила 0..1: 0 — без сужения, 1 — оттиск уходит к минимальному радиусу.
 * Выходной хвост придерживается на [exitLength] пикселей, поэтому сужение конца мазка
 * получается честным, без «отскока» уже поставленных штампов.
 */
internal data class StrokeTaper(
    val enabled: Boolean = true,
    val entryLength: Float = 18f,
    val exitLength: Float = 26f,
    val strength: Float = 0.7f,
) {
    fun sanitized(): StrokeTaper = copy(
        entryLength = if (entryLength.isFinite()) entryLength.coerceIn(0f, MAX_LENGTH) else 0f,
        exitLength = if (exitLength.isFinite()) exitLength.coerceIn(0f, MAX_LENGTH) else 0f,
        strength = if (strength.isFinite()) strength.coerceIn(0f, 1f) else 0f,
    )

    companion object {
        const val MAX_LENGTH = 512f
        /** Минимальная доля радиуса на кончике: 0 в радиусе дал бы разрыв мазка. */
        const val MIN_SCALE = 0.12f
    }
}

/**
 * Движок штриха между UI-потоком и нативной пачкой штампов.
 *
 * Три стадии, все без аллокаций в горячем пути:
 * 1. интерполяция [StrokeInterpolation] — достройка дуг между событиями пера;
 * 2. Taper — радиус оттиска на входе/выходе, хвост мазка придерживается до [StrokeTaper.exitLength];
 * 3. выдача в [samples] четверками (x, y, давление, абсолютный радиус) — ровно в том виде,
 *    в котором их принимает `penMoveBatch`/`penEvent`.
 *
 * Стабилизация координат живёт отдельно ([StrokeStabilizer]): она работает на сырых точках,
 * поэтому режимы интерполяции и Taper меняются на лету и не влияют на историю штриха.
 */
internal class StrokeEngine(private val capacity: Int = DEFAULT_CAPACITY) {
    /** Готовая выдача: x, y, давление, радиус (4 float на сэмпл). */
    val samples = FloatArray(capacity * STRIDE)
    var count = 0
        private set

    /** Радиус кисти в пикселях слоя — база, к которой применяется Taper. */
    var brushRadius = 8f
        set(value) {
            field = if (value.isFinite()) value.coerceIn(0.5f, 1024f) else 8f
        }

    // По умолчанию движок нейтрален: прежнее поведение сохраняется, пока UI не включит
    // интерполяцию и Taper (эталон Android включает их для кистей).
    var interpolation = StrokeInterpolation.OFF
    var taper = StrokeTaper(enabled = false)
        set(value) {
            field = value.sanitized()
        }

    var active = false
        private set

    // Стадия 1–2: цепочки квадратичного сглаживания.
    private val chain1 = QuadChain(MAX_CHAIN_POINTS)
    private val chain2 = QuadChain(MAX_CHAIN_POINTS)

    // Стадия 3: хвост мазка, который ещё не отправлен (x, y, давление, длина от начала).
    private val tail = FloatArray(MAX_TAIL_POINTS * 4)
    private var tailHead = 0
    private var tailCount = 0

    private var totalLength = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastPressure = 1f

    fun begin(x: Float, y: Float, pressure: Float): Int {
        reset()
        if (!x.isFinite() || !y.isFinite()) return 0
        active = true
        lastX = x
        lastY = y
        lastPressure = sanitizePressure(pressure)
        chain1.begin(x, y)
        chain2.begin(x, y)
        // Точка касания отдаётся сразу: её рисует событие DOWN, и она уже сужена по входу.
        pushTapered(x, y, lastPressure, totalLength, immediate = true)
        return count
    }

    fun move(x: Float, y: Float, pressure: Float): Int {
        if (!active) return begin(x, y, pressure)
        count = 0
        if (!x.isFinite() || !y.isFinite()) return 0
        lastPressure = sanitizePressure(pressure)
        when (interpolation) {
            StrokeInterpolation.OFF -> pushTapered(x, y, lastPressure, advance(x, y), immediate = false)
            StrokeInterpolation.SOFT -> {
                chain1.push(x, y, SOFT_SPACING)
                drainChain1()
            }
            StrokeInterpolation.STRONG -> {
                chain1.push(x, y, STRONG_SPACING)
                drainChain1()
            }
        }
        return count
    }

    fun end(x: Float, y: Float, pressure: Float): Int {
        if (!active) return 0
        count = 0
        if (x.isFinite() && y.isFinite()) lastPressure = sanitizePressure(pressure)
        // Завершающая точка закрывает последнюю дугу, затем хвост уходит с сужением.
        val moves = x.isFinite() && y.isFinite() && hypot(x - lastX, y - lastY) > MIN_STEP
        if (moves) {
            when (interpolation) {
                StrokeInterpolation.OFF -> pushTapered(x, y, lastPressure, advance(x, y), immediate = false)
                StrokeInterpolation.SOFT -> closeChain(x, y, SOFT_SPACING)
                StrokeInterpolation.STRONG -> closeChain(x, y, STRONG_SPACING)
            }
        }
        flushTail(releasing = true)
        active = false
        return count
    }

    fun reset() {
        count = 0
        active = false
        chain1.reset()
        chain2.reset()
        tailHead = 0
        tailCount = 0
        totalLength = 0f
        lastPressure = 1f
    }

    /** Сколько пикселей хвоста придержано: нужно тестам и диагностике лага мазка. */
    val retainedLength: Float
        get() {
            if (tailCount == 0) return 0f
            val last = tailHead + tailCount - 1
            return tail[last * 4 + 3].coerceAtMost(totalLength) - tail[tailHead * 4 + 3]
        }

    /**
     * Дуга квадратичного сплайна заканчивается в середине последнего отрезка, поэтому в конце
     * штриха кривая «догоняется» повторным push той же точки: мазок доходит ровно до пера.
     */
    private fun closeChain(x: Float, y: Float, spacing: Float) {
        chain1.push(x, y, spacing)
        drainChain1()
        chain1.push(x, y, spacing)
        drainChain1()
    }

    private fun drainChain1() {
        var i = 0
        while (i < chain1.count) {
            val px = chain1.out[i]
            val py = chain1.out[i + 1]
            i += 2
            if (interpolation == StrokeInterpolation.STRONG) {
                chain2.push(px, py, STRONG_SPACING)
                var j = 0
                while (j < chain2.count) {
                    val qx = chain2.out[j]
                    val qy = chain2.out[j + 1]
                    j += 2
                    pushTapered(qx, qy, lastPressure, advance(qx, qy), immediate = false)
                }
            } else {
                pushTapered(px, py, lastPressure, advance(px, py), immediate = false)
            }
        }
    }

    /** Накопленная длина мазка и новая «опорная» точка для шага. */
    private fun advance(x: Float, y: Float): Float {
        val dx = x - lastX
        val dy = y - lastY
        val step = hypot(dx, dy)
        if (step.isFinite() && step > MIN_STEP) {
            totalLength += step
            lastX = x
            lastY = y
        }
        return totalLength
    }

    private fun pushTapered(x: Float, y: Float, pressure: Float, dist: Float, immediate: Boolean) {
        if (immediate) {
            emitTapered(x, y, pressure, dist)
            return
        }
        if (tailHead + tailCount >= MAX_TAIL_POINTS) {
            // Хвост упёрся в конец массива: сдвигаем живые сэмплы к началу (редко, не в горячем пути).
            if (tailHead > 0) {
                System.arraycopy(tail, tailHead * 4, tail, 0, tailCount * 4)
                tailHead = 0
            }
            if (tailCount >= MAX_TAIL_POINTS) {
                // Полный хвост: отпускаем самый старый сэмпл, чтобы не терять весь штрих.
                System.arraycopy(tail, 4, tail, 0, (MAX_TAIL_POINTS - 1) * 4)
                tailCount = MAX_TAIL_POINTS - 1
            }
        }
        val base = (tailHead + tailCount) * 4
        tail[base] = x
        tail[base + 1] = y
        tail[base + 2] = pressure
        tail[base + 3] = dist
        tailCount++
        flushTail(releasing = false)
    }

    private fun flushTail(releasing: Boolean) {
        val retain = if (taper.enabled) taper.exitLength else 0f
        while (tailCount > 0) {
            val dist = tail[tailHead * 4 + 3]
            if (!releasing && dist > totalLength - retain) return
            emitTapered(tail[tailHead * 4], tail[tailHead * 4 + 1], tail[tailHead * 4 + 2], dist)
            tailHead++
            tailCount--
        }
        if (tailCount == 0) tailHead = 0
    }

    /** Доля радиуса на расстоянии [dist] от начала мазка: вход и выход сужаются симметрично. */
    private fun scaleAt(dist: Float): Float {
        if (!taper.enabled || taper.strength <= 0f) return 1f
        val minScale = 1f - taper.strength * (1f - StrokeTaper.MIN_SCALE)
        var scale = 1f
        if (taper.entryLength > 0f) {
            scale = min(scale, minScale + (1f - minScale) * (dist / taper.entryLength).coerceIn(0f, 1f))
        }
        if (taper.exitLength > 0f) {
            val tailLeft = (totalLength - dist) / taper.exitLength
            scale = min(scale, minScale + (1f - minScale) * tailLeft.coerceIn(0f, 1f))
        }
        return scale
    }

    /**
     * Отдаёт сэмпл с сужением: радиус и альфа (через давление) уходят в пачку штампов.
     * Нативная сторона интерполирует радиус между соседними сэмплами, поэтому кончик
     * мазка получается ровным, без ступенек.
     */
    private fun emitTapered(x: Float, y: Float, pressure: Float, dist: Float) {
        val scale = scaleAt(dist)
        val alpha = if (scale >= 1f) pressure else pressure * (1f - TAPER_ALPHA_FADE * (1f - scale))
        emit(x, y, alpha.coerceIn(0f, 1f), (brushRadius * scale).coerceAtLeast(MIN_RADIUS))
    }

    private fun emit(x: Float, y: Float, pressure: Float, radius: Float) {
        if (count >= capacity) return
        val base = count * STRIDE
        samples[base] = x
        samples[base + 1] = y
        samples[base + 2] = pressure
        samples[base + 3] = radius
        count++
    }

    private fun sanitizePressure(pressure: Float): Float =
        if (pressure.isFinite()) pressure.coerceIn(0f, 1f) else 1f

    /**
     * Квадратичная B-сплайн цепочка: дуга от предыдущей середины к новой середине
     * с управляющей точкой в предыдущем входном сэмпле. Кривая C1-непрерывна и
     * не выходит за выпуклую оболочку входа, поэтому «отскоков» не даёт.
     */
    private class QuadChain(private val capacity: Int) {
        val out = FloatArray(capacity * 2)
        var count = 0
            private set

        private var ax = 0f
        private var ay = 0f
        private var mx = 0f
        private var my = 0f
        private var started = false

        fun reset() {
            count = 0
            started = false
            ax = 0f
            ay = 0f
            mx = 0f
            my = 0f
        }

        fun begin(x: Float, y: Float) {
            count = 0
            ax = x
            ay = y
            mx = x
            my = y
            started = true
        }

        fun push(x: Float, y: Float, spacing: Float) {
            count = 0
            if (!started) {
                begin(x, y)
                return
            }
            val bx = ax
            val by = ay
            val nmx = (bx + x) * 0.5f
            val nmy = (by + y) * 0.5f
            val dist = hypot((nmx - mx).toDouble(), (nmy - my).toDouble()).toFloat()
            if (dist.isFinite() && dist > MIN_STEP) {
                val steps = ceil(dist / spacing).toInt().coerceIn(1, MAX_STEPS)
                for (i in 1..steps) {
                    val t = i.toFloat() / steps
                    val u = 1f - t
                    val px = u * u * mx + 2f * u * t * bx + t * t * nmx
                    val py = u * u * my + 2f * u * t * by + t * t * nmy
                    if (count + 2 > out.size) break
                    out[count] = px
                    out[count + 1] = py
                    count += 2
                }
            }
            ax = x
            ay = y
            mx = nmx
            my = nmy
        }
    }

    companion object {
        /** x, y, давление, радиус. */
        const val STRIDE = 4
        const val DEFAULT_CAPACITY = 8192
        private const val MAX_CHAIN_POINTS = 256
        private const val MAX_TAIL_POINTS = 4096
        private const val MAX_STEPS = 64
        private const val MIN_STEP = 0.02f
        private const val MIN_RADIUS = 0.35f
        /** Насколько тускнеет кончик: альфа = давление * (1 - fade * (1 - scale)). */
        private const val TAPER_ALPHA_FADE = 0.45f
        private const val SOFT_SPACING = 1.5f
        private const val STRONG_SPACING = 0.75f
    }
}
