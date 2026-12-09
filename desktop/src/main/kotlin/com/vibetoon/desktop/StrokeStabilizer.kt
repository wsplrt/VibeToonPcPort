package com.vibetoon.desktop

/**
 * Сглаживание координат пера (стабилизатор).
 *
 * Требования эталона `VibeToon_app`:
 * * точка касания проходит **без** фильтрации — штрих начинается там, куда поставили перо,
 *   без задержки старта;
 * * после касания вес фильтра нарастает плавно ([WARMUP_SAMPLES] шагов), поэтому нет
 *   «отскока» и рывка в первые миллисекунды;
 * * EMA никогда не выходит за отрезок между сглаженной и сырой точкой — мазок не заворачивает;
 * * горячий путь не аллоцирует: результат отдаётся полями [outX]/[outY], а [begin],
 *   [filterMove] и [finish] оставлены обёртками для читаемых тестов.
 *
 * Поток: только EDT. Раньше здесь возвращался `Pair`, то есть на каждый сэмпл стилуса
 * (до 1000 Гц) создавался объект.
 */
internal class StrokeStabilizer {
    /** Результат последнего вызова — вместо аллокации `Pair`. */
    var outX = 0f
        private set
    var outY = 0f
        private set

    private var active = false
    private var smoothX = 0f
    private var smoothY = 0f
    private var warmup = 0

    fun reset() {
        active = false
        smoothX = 0f
        smoothY = 0f
        warmup = 0
        outX = 0f
        outY = 0f
    }

    /** Begins a new stroke at raw layer-space point (x, y); the point passes through unfiltered. */
    fun beginPoint(x: Float, y: Float) {
        outX = x
        outY = y
        if (!x.isFinite() || !y.isFinite()) {
            active = false
            return
        }
        active = true
        smoothX = x
        smoothY = y
        warmup = 0
    }

    /**
     * Filters an incoming MOVE point when [enabled] is true and [strength] in 0..1.
     * Higher [strength] increases stabilization (lower EMA alpha); the first samples after
     * the touch use a larger alpha, so the stroke follows the pen immediately.
     */
    fun filterPoint(x: Float, y: Float, enabled: Boolean, strength: Float = 0.65f) {
        if (!x.isFinite() || !y.isFinite()) {
            outX = x
            outY = y
            return
        }
        if (!active) {
            beginPoint(x, y)
            return
        }
        if (!enabled || !strength.isFinite() || strength <= 0.01f) {
            smoothX = x
            smoothY = y
            outX = x
            outY = y
            return
        }
        val clamped = strength.coerceIn(0f, 0.92f)
        val target = (1f - clamped).coerceIn(0.08f, 1f)
        // Разгон: alpha = 1 - (1 - target) * k / (k + 2). При k = 1 фильтр почти прозрачен,
        // к k = 8 вес выходит на целевой — штрих не «догоняет» перо рывком.
        warmup++
        val ramp = warmup.toFloat() / (warmup + 2f)
        val alpha = (1f - (1f - target) * ramp).coerceIn(0.08f, 1f)
        val nx = smoothX + (x - smoothX) * alpha
        val ny = smoothY + (y - smoothY) * alpha
        if (!nx.isFinite() || !ny.isFinite()) {
            outX = x
            outY = y
            return
        }
        smoothX = nx
        smoothY = ny
        outX = nx
        outY = ny
    }

    /** Finishes the stroke cleanly with a gentle catch-up step if stabilized. */
    fun finishPoint(x: Float, y: Float, enabled: Boolean, strength: Float = 0.65f) {
        if (active && enabled && x.isFinite() && y.isFinite()) {
            filterPoint(x, y, enabled = true, strength = (strength * 0.5f).coerceIn(0f, 0.6f))
        } else {
            outX = x
            outY = y
        }
    }

    /** Begins a new stroke at raw layer-space point (x, y). */
    fun begin(x: Float, y: Float): Pair<Float, Float> {
        beginPoint(x, y)
        return outX to outY
    }

    /** Фильтр MOVE-точки; обёртка над [filterPoint] для тестов. */
    fun filterMove(x: Float, y: Float, enabled: Boolean, strength: Float = 0.65f): Pair<Float, Float> {
        filterPoint(x, y, enabled, strength)
        return outX to outY
    }

    /** Завершение штриха; обёртка над [finishPoint] для тестов. */
    fun finish(x: Float, y: Float, enabled: Boolean, strength: Float = 0.65f): Pair<Float, Float> {
        finishPoint(x, y, enabled, strength)
        return outX to outY
    }

    companion object {
        /** Сколько первых сэмплов фильтр разгоняется до целевого веса. */
        const val WARMUP_SAMPLES = 8
    }
}
