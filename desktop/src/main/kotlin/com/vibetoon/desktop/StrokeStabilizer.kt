package com.vibetoon.desktop

/** Forward-only stroke stabilizer (exponential moving average over incoming input coordinates).
 * Strictly affects only the active and subsequent strokes while enabled — never retroactively
 * alters previously committed strokes on any layer or frame. */
internal class StrokeStabilizer {
    private var active = false
    private var smoothX = 0f
    private var smoothY = 0f

    fun reset() {
        active = false
        smoothX = 0f
        smoothY = 0f
    }

    /** Begins a new stroke at raw layer-space point (x, y). */
    fun begin(x: Float, y: Float): Pair<Float, Float> {
        if (!x.isFinite() || !y.isFinite()) return x to y
        active = true
        smoothX = x
        smoothY = y
        return x to y
    }

    /** Filters an incoming MOVE point when [enabled] is true and [strength] in 0..1.
     * Higher [strength] increases stabilization (lower EMA alpha). */
    fun filterMove(x: Float, y: Float, enabled: Boolean, strength: Float = 0.65f): Pair<Float, Float> {
        if (!x.isFinite() || !y.isFinite()) return x to y
        if (!active) return begin(x, y)
        if (!enabled || !strength.isFinite() || strength <= 0.01f) {
            smoothX = x
            smoothY = y
            return x to y
        }
        val clamped = strength.coerceIn(0f, 0.92f)
        val alpha = (1f - clamped).coerceIn(0.08f, 1f)
        val nx = smoothX + (x - smoothX) * alpha
        val ny = smoothY + (y - smoothY) * alpha
        if (!nx.isFinite() || !ny.isFinite()) return x to y
        smoothX = nx
        smoothY = ny
        return nx to ny
    }

    /** Finishes the stroke cleanly with a gentle catch-up step if stabilized. */
    fun finish(x: Float, y: Float, enabled: Boolean, strength: Float = 0.65f): Pair<Float, Float> {
        val result = if (active && enabled && x.isFinite() && y.isFinite()) {
            filterMove(x, y, enabled = true, strength = (strength * 0.5f).coerceIn(0f, 0.6f))
        } else {
            x to y
        }
        reset()
        return result
    }
}
