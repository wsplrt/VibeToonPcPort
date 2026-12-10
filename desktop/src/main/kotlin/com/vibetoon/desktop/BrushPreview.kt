package com.vibetoon.desktop

import kotlin.math.sin

/**
 * Геометрия предпросмотра штриха в конструкторе кистей.
 *
 * Важно, что предпросмотр считается тем же [StrokeEngine] и с той же конфигурацией, что и
 * настоящий мазок: интерполяция, Taper, давление. Поэтому это не «картинка для красоты»,
 * а тот же поток сэмплов — расхождение предпросмотра с холстом означало бы баг в движке.
 * Логика вынесена из Compose-панели, чтобы её можно было проверить unit-тестами:
 * BrushPreviewTest держит совпадение предпросмотра с движком, плотность штампов (без стыков)
 * и поведение Taper/давления.
 */
internal object BrushPreview {
    /** Штампы в «единицах слоя»: x, y, радиус и альфа, плюс габариты для масштабирования. */
    internal class Stroke(
        val xs: FloatArray,
        val ys: FloatArray,
        val radii: FloatArray,
        val alphas: FloatArray,
        val count: Int,
    ) {
        val minX: Float = if (count == 0) 0f else (0 until count).minOf { xs[it] - radii[it] }
        val maxX: Float = if (count == 0) 1f else (0 until count).maxOf { xs[it] + radii[it] }
        val minY: Float = if (count == 0) 0f else (0 until count).minOf { ys[it] - radii[it] }
        val maxY: Float = if (count == 0) 1f else (0 until count).maxOf { ys[it] + radii[it] }
    }

    const val STEPS = 96

    /**
     * Прогон мазка по S-кривой: длина и амплитуда кратны диаметру, поэтому пресет на 4 px и
     * на 400 px выглядят одинаково читаемо, а давление меняется от 0.35 до 1.
     */
    fun build(preset: BrushPreset, capacity: Int = DEFAULT_CAPACITY): Stroke {
        val clean = preset.sanitized()
        val engine = StrokeEngine(capacity)
        engine.brushRadius = clean.radius
        engine.interpolation = clean.interpolation
        engine.taper = clean.taper

        val diameter = clean.diameter
        val length = diameter * 26f
        val amplitude = diameter * 3.2f
        val limit = capacity * StrokeEngine.STRIDE
        val xs = FloatArray(limit)
        val ys = FloatArray(limit)
        val radii = FloatArray(limit)
        val alphas = FloatArray(limit)
        var count = 0

        fun collect() {
            var i = 0
            while (i < engine.count * StrokeEngine.STRIDE && count < limit) {
                xs[count] = engine.samples[i]
                ys[count] = engine.samples[i + 1]
                alphas[count] = engine.samples[i + 2]
                radii[count] = engine.samples[i + 3]
                count++
                i += StrokeEngine.STRIDE
            }
        }

        fun pressureAt(t: Float): Float {
            val base = 1f - clean.pressureSize * 0.45f
            return (base * (0.7f + 0.3f * sin(t * TWO_PI))).coerceIn(0.05f, 1f)
        }

        fun yAt(t: Float): Float = amplitude * sin(t * TWO_PI * 1.15f) * (0.35f + 0.65f * t)

        engine.begin(0f, yAt(0f), pressureAt(0f))
        collect()
        for (step in 1..STEPS) {
            val t = step.toFloat() / STEPS
            engine.move(length * t, yAt(t), pressureAt(t))
            collect()
        }
        engine.end(length, yAt(1f), pressureAt(1f))
        collect()
        return Stroke(xs, ys, radii, alphas, count)
    }

    /** Максимальный шаг между соседними штампами: больше диаметра — на линии видны стыки. */
    fun maxGap(stroke: Stroke): Float {
        var gap = 0f
        for (i in 1 until stroke.count) {
            val dx = stroke.xs[i] - stroke.xs[i - 1]
            val dy = stroke.ys[i] - stroke.ys[i - 1]
            val distance = kotlin.math.hypot(dx, dy)
            if (distance > gap) gap = distance
        }
        return gap
    }

    /**
     * Альфа одного оттиска с поправкой на перекрытие — та же формула, что в шейдере
     * пакета оттисков (`dabAlpha` в VibeToonRendererD3D11.cpp). Без неё полупрозрачный
     * мазок распадался на «бусины»: k перекрывающихся оттисков давали 1-(1-a)^k вместо a.
     */
    fun accumulateAlpha(alpha: Float, spacingFraction: Float): Float {
        val single = alpha.coerceIn(0f, 1f)
        // spacingFraction = шаг / диаметр, поэтому точку перекрывают 1/spacingFraction оттисков.
        val overlap = (1f / spacingFraction.coerceIn(0.02f, 1f)).coerceIn(1f, 8f)
        if (overlap <= 1.0001f) return single
        return (1f - Math.pow((1f - single).toDouble(), 1.0 / overlap.toDouble())).toFloat().coerceIn(0f, 1f)
    }

    const val DEFAULT_CAPACITY = 2048
    private const val TWO_PI = 6.2831855f
}
